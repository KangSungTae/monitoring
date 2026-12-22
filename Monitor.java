import java.awt.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.regex.*;
import javax.swing.*;
import javax.swing.table.*;

/**
 * 등록된 SQL 을 각자의 주기(분)로 실행해 탭별로 표시한다.
 * SQL 목록/주기는 queries.properties 에 저장하며 'SQL 관리' 탭에서 등록·수정·삭제한다.
 */
public class Monitor {
    static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");
    static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** SQL 의 TO_CHAR(REG_DT, 'YYMMDD') = '......' 조건에 조회일자를 반영한다. */
    static final Pattern DATE_COND = Pattern.compile(
            "(TO_CHAR\\s*\\(\\s*REG_DT\\s*,\\s*'YYMMDD'\\s*\\)\\s*=\\s*')\\d{6}(')",
            Pattern.CASE_INSENSITIVE);
    static final Path STORE = Paths.get("queries.properties");

    /** 등록된 SQL 한 건 */
    static final class Def {
        String key;       // 내부 식별자 (변경되지 않음)
        String name;      // 사용자가 지정한 SQL ID 이름
        int minutes;      // 실행주기(분)
        String sql;
        @Override public String toString() { return name; }
    }

    final Properties config;
    final List<Def> defs = new ArrayList<>();
    final Map<String, QueryPanel> panels = new HashMap<>();
    JTabbedPane tabs;

    Monitor(Properties config) { this.config = config; }

    public static void main(String[] args) throws Exception {
        Properties config = new Properties();
        try (Reader in = Files.newBufferedReader(Paths.get("db.properties"), StandardCharsets.UTF_8)) {
            config.load(in);
        }
        Monitor monitor = new Monitor(config);
        monitor.load();
        if (args.length > 0 && args[0].equals("--once")) {   // 창 없이 첫 SQL 1회 실행 (접속/쿼리 점검용)
            Result r = query(config, monitor.defs.get(0).sql, LocalDate.now().format(YYMMDD));
            System.out.println("columns: " + r.columns);
            System.out.println("rows: " + r.rows.size());
            return;
        }
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        SwingUtilities.invokeLater(monitor::show);
    }

    // ---------------------------------------------------------------- 저장/로드

    void load() throws IOException {
        if (!Files.exists(STORE)) {   // 최초 실행: 기존 단일 SQL 파일을 첫 항목으로 등록
            Path legacy = Paths.get(config.getProperty("sql.file", "모니터링쿼리.SQL"));
            Def d = new Def();
            d.key = "1";
            d.name = "인터페이스 모니터링";
            d.minutes = Math.max(1, Integer.parseInt(config.getProperty("interval.seconds", "300").trim()) / 60);
            d.sql = Files.exists(legacy) ? Files.readString(legacy, StandardCharsets.UTF_8).replace("\uFEFF", "").trim() : "";
            defs.add(d);
            save();
            return;
        }
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(STORE, StandardCharsets.UTF_8)) { p.load(in); }
        String ids = p.getProperty("ids", "").trim();
        if (ids.isEmpty()) return;
        for (String key : ids.split(",")) {
            Def d = new Def();
            d.key = key;
            d.name = p.getProperty("q." + key + ".name", key);
            d.minutes = Math.max(1, Integer.parseInt(p.getProperty("q." + key + ".minutes", "5").trim()));
            d.sql = p.getProperty("q." + key + ".sql", "");
            defs.add(d);
        }
    }

    void save() throws IOException {
        Properties p = new Properties();
        StringJoiner ids = new StringJoiner(",");
        for (Def d : defs) {
            ids.add(d.key);
            p.setProperty("q." + d.key + ".name", d.name);
            p.setProperty("q." + d.key + ".minutes", String.valueOf(d.minutes));
            p.setProperty("q." + d.key + ".sql", d.sql);
        }
        p.setProperty("ids", ids.toString());
        try (Writer out = Files.newBufferedWriter(STORE, StandardCharsets.UTF_8)) {
            p.store(out, "SQL 목록 (SQL 관리 탭에서 편집)");
        }
    }

    String newKey() {
        int max = 0;
        for (Def d : defs) try { max = Math.max(max, Integer.parseInt(d.key)); } catch (NumberFormatException ignore) { }
        return String.valueOf(max + 1);
    }

    // ---------------------------------------------------------------- 화면

    void show() {
        JFrame frame = new JFrame(config.getProperty("title", "실적 모니터링"));
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        tabs = new JTabbedPane();
        tabs.addTab("SQL 관리", new ManagePanel());
        for (Def d : defs) addPanel(d);
        frame.add(tabs);
        frame.setSize(1400, 750);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);

        new javax.swing.Timer(1000, e -> { for (QueryPanel qp : new ArrayList<>(panels.values())) qp.tick(); }).start();
        if (tabs.getTabCount() > 1) tabs.setSelectedIndex(1);
    }

    void addPanel(Def d) {
        QueryPanel qp = new QueryPanel(this, d);
        panels.put(d.key, qp);
        tabs.addTab(d.name, qp);
        qp.refresh();
    }

    int tabIndexOf(QueryPanel qp) { return tabs.indexOfComponent(qp); }

    static Result query(Properties config, String sqlText, String date) throws Exception {
        String sql = sqlText.replace("\uFEFF", "").trim().replaceAll(";\\s*$", "");
        sql = DATE_COND.matcher(sql).replaceAll("$1" + date + "$2");

        Class.forName(config.getProperty("driver", "com.tmax.tibero.jdbc.TbDriver").trim());
        DriverManager.setLoginTimeout(10);
        // log4jdbc 는 로깅용 래퍼이므로 제거하고 실제 드라이버로 직접 접속한다.
        String url = config.getProperty("url").trim().replace("jdbc:log4jdbc:", "jdbc:");

        try (Connection con = DriverManager.getConnection(
                     url, config.getProperty("username"), config.getProperty("password"));
             Statement st = con.createStatement()) {
            st.setQueryTimeout(60);
            try (ResultSet rs = st.executeQuery(sql)) {
                ResultSetMetaData md = rs.getMetaData();
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= md.getColumnCount(); i++) columns.add(md.getColumnLabel(i));
                List<Object[]> rows = new ArrayList<>();
                while (rs.next()) {
                    Object[] row = new Object[columns.size()];
                    for (int i = 0; i < row.length; i++) row[i] = rs.getString(i + 1);
                    rows.add(row);
                }
                return new Result(columns, rows);
            }
        }
    }

    record Result(List<String> columns, List<Object[]> rows) {}

    // ---------------------------------------------------------------- SQL 관리 탭

    final class ManagePanel extends JPanel {
        private final DefaultListModel<Def> listModel = new DefaultListModel<>();
        private final JList<Def> list = new JList<>(listModel);
        private final JTextField nameField = new JTextField();
        private final JSpinner minutesSpin = new JSpinner(new SpinnerNumberModel(5, 1, 1440, 1));
        private final JTextArea sqlArea = new JTextArea();
        private final JLabel msg = new JLabel(" ");

        ManagePanel() {
            super(new BorderLayout(8, 8));
            setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            defs.forEach(listModel::addElement);

            list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            list.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) fillForm(list.getSelectedValue()); });
            JScrollPane left = new JScrollPane(list);
            left.setBorder(BorderFactory.createTitledBorder("등록된 SQL"));
            left.setPreferredSize(new Dimension(240, 0));

            JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
            head.add(new JLabel("SQL ID 이름"));
            nameField.setColumns(28);
            head.add(nameField);
            head.add(new JLabel("실행주기"));
            head.add(minutesSpin);
            head.add(new JLabel("분"));

            sqlArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
            sqlArea.setTabSize(4);

            JButton newBtn = new JButton("신규");
            JButton saveBtn = new JButton("저장");
            JButton delBtn = new JButton("삭제");
            newBtn.addActionListener(e -> { list.clearSelection(); fillForm(null); nameField.requestFocus(); });
            saveBtn.addActionListener(e -> onSave());
            delBtn.addActionListener(e -> onDelete());
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
            buttons.add(newBtn); buttons.add(saveBtn); buttons.add(delBtn); buttons.add(msg);

            JPanel right = new JPanel(new BorderLayout(4, 4));
            right.add(head, BorderLayout.NORTH);
            right.add(new JScrollPane(sqlArea), BorderLayout.CENTER);
            right.add(buttons, BorderLayout.SOUTH);

            add(left, BorderLayout.WEST);
            add(right, BorderLayout.CENTER);
            if (!listModel.isEmpty()) list.setSelectedIndex(0);
        }

        private void fillForm(Def d) {
            nameField.setText(d == null ? "" : d.name);
            minutesSpin.setValue(d == null ? 5 : d.minutes);
            sqlArea.setText(d == null ? "" : d.sql);
            sqlArea.setCaretPosition(0);
            say(" ", false);
        }

        private void say(String text, boolean error) {
            msg.setForeground(error ? Color.RED : new Color(0, 110, 0));
            msg.setText(text);
        }

        private void onSave() {
            String name = nameField.getText().trim();
            String sql = sqlArea.getText().trim();
            int minutes = (Integer) minutesSpin.getValue();
            if (name.isEmpty()) { say("SQL ID 이름을 입력하세요.", true); return; }
            if (sql.isEmpty()) { say("SQL 을 입력하세요.", true); return; }
            Def cur = list.getSelectedValue();
            for (Def d : defs) {
                if (d != cur && d.name.equals(name)) { say("이미 사용 중인 이름입니다.", true); return; }
            }
            boolean created = cur == null;
            if (created) { cur = new Def(); cur.key = newKey(); }
            String oldName = cur.name; int oldMin = cur.minutes; String oldSql = cur.sql;
            cur.name = name; cur.minutes = minutes; cur.sql = sql;
            if (created) defs.add(cur);
            try {
                save();
            } catch (IOException ex) {
                if (created) defs.remove(cur); else { cur.name = oldName; cur.minutes = oldMin; cur.sql = oldSql; }
                say("저장 실패: " + ex.getMessage(), true);
                return;
            }
            if (created) {
                listModel.addElement(cur);
                addPanel(cur);
                list.setSelectedValue(cur, true);
            } else {
                list.repaint();
                QueryPanel qp = panels.get(cur.key);
                qp.update();
                if (!sql.equals(oldSql)) qp.refresh();
            }
            say("저장되었습니다.", false);
        }

        private void onDelete() {
            Def cur = list.getSelectedValue();
            if (cur == null) { say("삭제할 SQL 을 선택하세요.", true); return; }
            if (JOptionPane.showConfirmDialog(this, "'" + cur.name + "' 을(를) 삭제할까요?", "삭제 확인",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            int idx = defs.indexOf(cur);
            defs.remove(cur);
            try {
                save();
            } catch (IOException ex) {
                defs.add(idx, cur);
                say("저장 실패: " + ex.getMessage(), true);
                return;
            }
            QueryPanel qp = panels.remove(cur.key);
            tabs.remove(qp);
            listModel.removeElement(cur);
            if (listModel.isEmpty()) fillForm(null);
            else list.setSelectedIndex(Math.min(idx, listModel.size() - 1));
            say("삭제되었습니다.", false);
        }
    }

    // ---------------------------------------------------------------- SQL 별 결과 탭

    static final class QueryPanel extends JPanel {
        private final Monitor owner;
        private final Def def;
        private final DefaultTableModel model = new DefaultTableModel() {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        private final JTable table = new JTable(model);
        private final JTextField dateField = new JTextField(7);
        private final JCheckBox todayBox = new JCheckBox("오늘", true);
        private final JButton runButton = new JButton("수동 실행");
        private final JLabel status = new JLabel("대기 중");
        private final JLabel countdown = new JLabel();
        private long nextRunAt;
        private boolean running;

        QueryPanel(Monitor owner, Def def) {
            super(new BorderLayout());
            this.owner = owner;
            this.def = def;

            JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
            top.add(new JLabel("조회일자(YYMMDD)"));
            top.add(dateField);
            top.add(todayBox);
            top.add(runButton);
            top.add(countdown);

            dateField.setText(LocalDate.now().format(YYMMDD));
            dateField.setEnabled(false);
            todayBox.addActionListener(e -> {
                dateField.setEnabled(!todayBox.isSelected());
                if (todayBox.isSelected()) dateField.setText(LocalDate.now().format(YYMMDD));
            });
            runButton.addActionListener(e -> refresh());
            dateField.addActionListener(e -> refresh());

            table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
            table.setAutoCreateRowSorter(true);
            table.setRowHeight(22);
            status.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));

            add(top, BorderLayout.NORTH);
            add(new JScrollPane(table), BorderLayout.CENTER);
            add(status, BorderLayout.SOUTH);
            resetTimer();
        }

        /** 이름/주기 변경 반영 */
        void update() {
            int i = owner.tabIndexOf(this);
            if (i >= 0) owner.tabs.setTitleAt(i, def.name);
            if (!running) resetTimer();
        }

        private void resetTimer() { nextRunAt = System.currentTimeMillis() + def.minutes * 60_000L; }

        void tick() {
            if (running) return;
            long remain = (nextRunAt - System.currentTimeMillis() + 999) / 1000;
            if (remain <= 0) refresh();
            else countdown.setText(String.format("실행주기 %d분  |  다음 자동 실행까지 %d:%02d", def.minutes, remain / 60, remain % 60));
        }

        /** 자동/수동 실행 공통. 화면이 멈추지 않도록 별도 스레드에서 조회한다. */
        void refresh() {
            if (running) return;
            if (todayBox.isSelected()) dateField.setText(LocalDate.now().format(YYMMDD));
            String date = dateField.getText().trim();
            if (!date.matches("\\d{6}")) {
                status.setForeground(Color.RED);
                status.setText("조회일자는 YYMMDD 6자리로 입력하세요.");
                resetTimer();
                return;
            }
            running = true;
            runButton.setEnabled(false);
            countdown.setText("조회 중...");
            String sql = def.sql;

            new SwingWorker<Result, Void>() {
                @Override protected Result doInBackground() throws Exception {
                    return query(owner.config, sql, date);
                }

                @Override protected void done() {
                    String now = LocalDateTime.now().format(CLOCK);
                    try {
                        Result r = get();
                        display(r);
                        status.setForeground(Color.BLACK);
                        status.setText("마지막 실행 " + now + "  |  조회일자 " + date + "  |  " + r.rows.size() + "건");
                    } catch (Exception ex) {
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        status.setForeground(Color.RED);
                        status.setText("실행 실패 " + now + " (이전 결과 유지): " + cause.getMessage());
                        cause.printStackTrace();
                    } finally {
                        running = false;
                        runButton.setEnabled(true);
                        resetTimer();
                    }
                }
            }.execute();
        }

        private void display(Result r) {
            List<String> shown = new ArrayList<>();
            for (int i = 0; i < model.getColumnCount(); i++) shown.add(model.getColumnName(i));
            if (!shown.equals(r.columns)) {   // SQL 변경으로 컬럼이 바뀌면 다시 구성
                model.setColumnIdentifiers(r.columns.toArray());
                for (int i = 0; i < r.columns.size(); i++) {
                    int width = r.columns.get(i).length() * 10 + 20;
                    for (Object[] row : r.rows.subList(0, Math.min(100, r.rows.size()))) {
                        if (row[i] == null) continue;
                        width = Math.max(width, table.getFontMetrics(table.getFont()).stringWidth(row[i].toString()) + 20);
                    }
                    table.getColumnModel().getColumn(i).setPreferredWidth(Math.min(width, 350));
                }
            }
            model.setRowCount(0);   // 컬럼 너비를 유지한 채 행만 교체
            for (Object[] row : r.rows) model.addRow(row);
        }
    }
}
