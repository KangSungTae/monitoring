import java.awt.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import java.util.concurrent.ThreadLocalRandom;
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

    Properties config;   // 상단 콤보에서 선택한 DB 의 접속 정보 (바꿀 때는 새 객체로 교체)
    final List<Def> defs = new ArrayList<>();
    final Map<String, QueryPanel> panels = new HashMap<>();
    JTabbedPane tabs;

    final Map<String, Properties> dbs;   // 콤보에 보일 DB 별 접속 정보

    Monitor(Properties base) {
        dbs = profiles(base);
        config = dbs.getOrDefault("개발", base);   // 시작할 때 기본 DB 는 개발
    }

    public static void main(String[] args) throws Exception {
        Properties config = new Properties();
        try (Reader in = Files.newBufferedReader(Paths.get("db.properties"), StandardCharsets.UTF_8)) {
            config.load(in);
        }
        Monitor monitor = new Monitor(config);
        monitor.load();
        if (args.length > 0 && args[0].equals("--once")) {   // 창 없이 첫 SQL 1회 실행 (접속/쿼리 점검용)
            Result r = query(monitor.config, monitor.defs.get(0).sql, LocalDate.now().format(YYMMDD));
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
        OrderPanel order = new OrderPanel(config);
        tabs.addTab("주문생성하기", order);
        for (Def d : defs) addPanel(d);
        frame.add(dbHeader(order), BorderLayout.NORTH);
        frame.add(tabs);
        frame.setSize(1400, 750);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);

        new javax.swing.Timer(1000, e -> { for (QueryPanel qp : new ArrayList<>(panels.values())) qp.tick(); }).start();
        if (tabs.getTabCount() > 2) tabs.setSelectedIndex(2);   // 첫 번째 SQL 결과 탭
    }

    /** db.properties 의 기본 접속(검증)과 dev.* 접속(개발) */
    static Map<String, Properties> profiles(Properties base) {
        Map<String, Properties> result = new LinkedHashMap<>();
        result.put("검증", base);
        if (base.getProperty("dev.url") != null) {
            Properties dev = new Properties();
            dev.putAll(base);
            for (String key : new String[] {"url", "username", "password"})
                dev.setProperty(key, base.getProperty("dev." + key, ""));
            result.put("개발", dev);
        }
        return result;
    }

    /** 모든 탭에 공통으로 적용되는 DB 선택 머리글 */
    private JPanel dbHeader(OrderPanel order) {
        JComboBox<String> box = new JComboBox<>(dbs.keySet().toArray(new String[0]));
        if (dbs.containsKey("개발")) box.setSelectedItem("개발");
        JLabel url = new JLabel(config.getProperty("url"));
        order.useDb((String) box.getSelectedItem(), config);
        box.addActionListener(e -> {
            String name = (String) box.getSelectedItem();
            Properties selected = dbs.get(name);
            if (selected == config) return;
            config = selected;
            url.setText(config.getProperty("url"));
            order.useDb(name, config);
            for (QueryPanel qp : panels.values()) qp.dbChanged();
        });
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        header.add(new JLabel("DB"));
        header.add(OrderPanel.roomy(box));
        header.add(url);
        return header;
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

        try (Connection con = connect(config);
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

    static Connection connect(Properties config) throws Exception {
        Class.forName(config.getProperty("driver", "com.tmax.tibero.jdbc.TbDriver").trim());
        DriverManager.setLoginTimeout(10);
        // log4jdbc 는 로깅용 래퍼이므로 제거하고 실제 드라이버로 직접 접속한다.
        String url = config.getProperty("url").trim().replace("jdbc:log4jdbc:", "jdbc:");
        return DriverManager.getConnection(url, config.getProperty("username"), config.getProperty("password"));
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

    // ---------------------------------------------------------------- 주문생성하기 탭

    /** 주문 생성 결과. refNo 는 입고 ISS_NO, 출고 INDI_NO */
    record Order(String wrkId, String refNo) {}

    /** 입고예정/출고 주문을 M/D 테이블에 만들고, 만든 WRK_ID 를 연계 서버로 전송한다. */
    static final class OrderPanel extends JPanel {
        /** 6자리 센터코드 -> {REPPART_CD, CST_NM}. 샘플 쿼리의 OWNER/ISSPART 가 맞는 센터만 등록. */
        static final Map<String, String[]> CENTERS = Map.of(
                "000003", new String[] {"V0000003", "센터C"},
                "000002", new String[] {"V0000002", "센터B"});
        /** 출고의 출발·도착: 6자리 센터코드 -> {거래처코드, 거래처명} */
        static final Map<String, String[]> CENTER_CODES = Map.of(
                "000001", new String[] {"V0000001", "센터A"},
                "000002", new String[] {"V0000002", "센터B"},
                "000003", new String[] {"V0000003", "센터C"});
        static final Map<String, String> SERVERS = Map.of(
                "DEV", "https://dev.example.com",
                "TEST", "https://test.example.com");
        static final String API_PATH = "/api/order/interface.api";

        private Properties config;
        private final JRadioButton inbound = new JRadioButton("입고", true);
        private final JRadioButton outbound = new JRadioButton("출고");
        private final JComboBox<String> centerBox = new JComboBox<>(new String[] {
                "000001 센터A", "000002 센터B", "000003 센터C"});
        private final JTextField itemField = new JTextField(16);
        private final JTextField qtyField = new JTextField(16);
        private final JTextField prodDateField = new JTextField(16);
        private final JComboBox<String> toBox = new JComboBox<>(new String[] {
                "000001 센터A", "000002 센터B", "000003 센터C"});
        private final JTextField outDateField = new JTextField(16);
        private final JButton createButton = new JButton("주문 생성");
        private final JComboBox<String> serverBox = new JComboBox<>(new String[] {"DEV", "TEST"});
        private final JComboBox<String> sendKindBox = new JComboBox<>(new String[] {"입고", "출고"});
        private final JTextField wrkIdField = new JTextField(22);
        private final JButton sendButton = new JButton("전송하기");
        private final JTextArea log = new JTextArea();

        OrderPanel(Properties config) {
            super(new BorderLayout(0, 8));
            this.config = config;
            setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            ButtonGroup group = new ButtonGroup();
            group.add(inbound);
            group.add(outbound);
            JPanel kind = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            kind.add(roomy(inbound));
            kind.add(Box.createHorizontalStrut(12));
            kind.add(roomy(outbound));

            centerBox.setSelectedIndex(2);   // 기본 출발: 센터C
            toBox.setSelectedIndex(1);       // 기본 도착: 센터B
            outDateField.setText(LocalDate.now().plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE));
            inbound.addActionListener(e -> kindChanged());
            outbound.addActionListener(e -> kindChanged());
            kindChanged();
            createButton.addActionListener(e -> onCreate());
            sendButton.addActionListener(e -> onSend());
            itemField.addActionListener(e -> qtyField.requestFocusInWindow());
            qtyField.addActionListener(e -> prodDateField.requestFocusInWindow());

            JPanel create = section("1. 주문 생성");
            addRow(create, 0, "구분", kind);
            addRow(create, 1, "센터코드(FROM)", roomy(centerBox));
            addRow(create, 2, "도착센터(TO)", roomy(toBox));
            addRow(create, 3, "상품코드", itemField);
            addRow(create, 4, "주문수량(BOX)", qtyField);
            addRow(create, 5, "제조일자(YYYYMMDD)", prodDateField);
            addRow(create, 6, "출고일자(YYYYMMDD)", outDateField);
            addRow(create, 7, "", roomy(createButton));

            JPanel send = section("2. 전송");
            addRow(send, 0, "서버", roomy(serverBox));
            addRow(send, 1, "구분", roomy(sendKindBox));
            addRow(send, 2, "WRK_ID", wrkIdField);
            addRow(send, 3, "", roomy(sendButton));

            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            row.add(create);
            row.add(send);
            add(row, BorderLayout.NORTH);

            log.setEditable(false);
            log.setLineWrap(true);
            JScrollPane scroll = new JScrollPane(log);
            scroll.setBorder(BorderFactory.createTitledBorder("처리 결과"));
            add(scroll, BorderLayout.CENTER);
        }

        /** DB 를 바꾸면 다른 DB 에서 만든 WRK_ID 를 지우고, 전송 서버를 같은 환경으로 맞춘다. */
        void useDb(String name, Properties db) {
            config = db;
            wrkIdField.setText("");
            serverBox.setSelectedItem(name.equals("개발") ? "DEV" : "TEST");
            say("DB 선택: " + name);
        }

        private static JPanel section(String title) {
            JPanel p = new JPanel(new GridBagLayout());
            p.setBorder(BorderFactory.createTitledBorder(title));
            return p;
        }

        /** 화면 배율에 따라 글자가 '...' 으로 잘리지 않도록 너비에 여유를 준다. */
        private static <T extends JComponent> T roomy(T c) {
            Dimension d = c.getPreferredSize();
            d.width += 24;
            c.setPreferredSize(d);
            c.setMinimumSize(d);
            return c;
        }

        private static void addRow(JPanel form, int row, String label, JComponent field) {
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = row;
            c.insets = new Insets(4, 4, 4, 8);
            c.anchor = GridBagConstraints.WEST;
            form.add(roomy(new JLabel(label)), c);
            c.gridx = 1;
            form.add(field, c);
        }

        private void say(String text) {
            log.append(LocalDateTime.now().format(CLOCK) + "  " + text + "\n");
            log.setCaretPosition(log.getDocument().getLength());
        }

        private boolean reject(String text, JComponent focus) {
            say(text);
            if (focus != null) focus.requestFocusInWindow();
            return false;
        }

        static boolean validDate(String text) {
            try {
                LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE);
                return text.matches("\\d{8}");
            } catch (java.time.format.DateTimeParseException e) {
                return false;
            }
        }

        /** 입고/출고에 따라 쓰는 입력란만 활성화한다. */
        private void kindChanged() {
            boolean out = outbound.isSelected();
            toBox.setEnabled(out);
            outDateField.setEnabled(out);
            prodDateField.setEnabled(!out);
        }

        private boolean validInput(boolean out, String center, String to, String item, String qty, String date) {
            if (!out && !CENTERS.containsKey(center))
                return reject("센터A 입고는 소유자·발행처 샘플 값이 없어 아직 생성할 수 없습니다.", centerBox);
            if (out && center.equals(to)) return reject("출발 센터와 도착 센터가 같습니다.", toBox);
            if (item.isEmpty()) return reject("상품코드를 입력하세요.", itemField);
            if (!qty.matches("[1-9]\\d{0,8}")) return reject("주문수량은 1 이상의 숫자로 입력하세요.", qtyField);
            if (!validDate(date))
                return reject((out ? "출고일자" : "제조일자") + "는 YYYYMMDD 8자리 날짜로 입력하세요.",
                        out ? outDateField : prodDateField);
            return true;
        }

        /** 1단계: 입수를 조회해 확인창을 띄우고, 확인하면 INSERT 한다. */
        private void onCreate() {
            boolean out = outbound.isSelected();
            String kind = out ? "출고" : "입고";
            String center = ((String) centerBox.getSelectedItem()).substring(0, 6);
            String to = ((String) toBox.getSelectedItem()).substring(0, 6);
            String item = itemField.getText().trim();
            String qty = qtyField.getText().trim();
            String date = (out ? outDateField : prodDateField).getText().trim();   // 출고일자 또는 제조일자
            if (!validInput(out, center, to, item, qty, date)) return;
            Properties db = config;   // 확인창과 INSERT 가 같은 DB 를 쓰도록 고정

            createButton.setEnabled(false);
            run(() -> {
                try (Connection con = connect(db)) { return boxEaQty(con, center, item, out); }
            }, eaQty -> {
                BigDecimal eaTotal = eaQty.multiply(new BigDecimal(qty));
                String route = out ? "FROM " + center + " " + CENTER_CODES.get(center)[1] + "\nTO " + to + " " + CENTER_CODES.get(to)[1]
                        : "센터 " + center + " " + CENTERS.get(center)[1];
                String summary = route + "\n상품 " + item
                        + "\n수량 " + qty + " BOX x " + eaQty.toPlainString() + " = " + eaTotal.toPlainString() + " EA"
                        + "\n" + (out ? "출고일자 " : "제조일자 ") + date;
                if (JOptionPane.showConfirmDialog(this, summary + "\n\nDB " + db.getProperty("url")
                                + "\n에 " + kind + " 주문을 생성할까요?", "주문 생성 확인",
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) {
                    say("주문 생성을 취소했습니다.");
                    createButton.setEnabled(true);
                    return;
                }
                run(() -> {
                    try (Connection con = connect(db)) {
                        return out ? insertOutbound(con, center, to, item, new BigDecimal(qty), eaTotal, date)
                                : insertInbound(con, center, item, new BigDecimal(qty), eaTotal, date);
                    }
                }, order -> {
                    if (db == config) {   // 그 사이 DB 를 바꿨으면 채우지 않는다
                        wrkIdField.setText(order.wrkId());
                        sendKindBox.setSelectedItem(kind);
                    }
                    say(kind + " 생성 완료  DB " + db.getProperty("url") + "  WRK_ID " + order.wrkId()
                            + (out ? "  INDI_NO " : "  ISS_NO ") + order.refNo() + "  |  " + summary.replace("\n", " / "));
                    createButton.setEnabled(true);
                }, "주문 생성 실패: ", createButton);
            }, "생성 준비 실패: ", createButton);
        }

        /** 2단계: 화면의 WRK_ID 를 선택한 서버로 전송한다. */
        private void onSend() {
            String server = (String) serverBox.getSelectedItem();
            String kind = (String) sendKindBox.getSelectedItem();
            String wrkId = wrkIdField.getText().trim();
            if (!wrkId.matches("[0-9A-Za-z]{1,50}")) { reject("전송할 WRK_ID 를 입력하세요.", wrkIdField); return; }
            String url = SERVERS.get(server) + API_PATH;
            sendButton.setEnabled(false);
            String body = requestBody(wrkId, kind.equals("출고"));
            say(server + " " + kind + " 전송 중  " + body);
            run(() -> post(url, body), response -> {
                say(server + " 응답  " + response);
                sendButton.setEnabled(true);
            }, server + " 전송 실패: ", sendButton);
        }

        /** 화면이 멈추지 않도록 별도 스레드에서 실행한다. 실패하면 메시지를 남기고 버튼을 다시 켠다. */
        private <T> void run(java.util.concurrent.Callable<T> task, java.util.function.Consumer<T> then,
                             String failure, JButton button) {
            new SwingWorker<T, Void>() {
                @Override protected T doInBackground() throws Exception { return task.call(); }

                @Override protected void done() {
                    try {
                        then.accept(get());
                    } catch (Exception ex) {
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        say(failure + cause.getMessage());
                        cause.printStackTrace();
                        button.setEnabled(true);
                    }
                }
            }.execute();
        }

        /** 입고는 IO_DVSN_CD 01 / IF-IN, 출고는 02 / IF-OUT */
        static String requestBody(String wrkId, boolean out) {
            return "{\"HEADER\": {}, \"BODY\": {\"COMPANY_CD\": \"0000000\", \"IO_DVSN_CD\": \"" + (out ? "02" : "01") + "\", "
                    + "\"IFID\": \"" + (out ? "IF-OUT" : "IF-IN") + "\", \"WRK_ID\": \"" + wrkId + "\"}}";
        }

        static String post(String url, String body) throws IOException {
            HttpURLConnection con = (HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
            try {
                con.setRequestMethod("POST");
                con.setConnectTimeout(30000);
                con.setReadTimeout(30000);
                con.setRequestProperty("Content-Type", "application/json");
                con.setRequestProperty("Accept", "application/json");
                con.setDoOutput(true);
                try (OutputStream out = con.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
                int status = con.getResponseCode();
                InputStream in = status < 400 ? con.getInputStream() : con.getErrorStream();
                String text = "";
                if (in != null) try (in) { text = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
                if (status >= 400) throw new IOException("HTTP " + status + " " + text);
                return "HTTP " + status + " " + text;
            } finally {
                con.disconnect();
            }
        }

        /** 상품 1BOX 의 EA 수량. ISSCNV_QTY = 주문수량(BOX) x 이 값. center 는 6자리 LGIST_CENT_CD. */
        static BigDecimal boxEaQty(Connection con, String center, String item, boolean out) throws SQLException {
            String sql = "SELECT EA_QTY FROM MDSCHEMA.TB_PRODUCT_UNIT"
                    + " WHERE LGIST_CENT_CD = ? AND PROD_CD = ? AND PROD_UCD = 'BOX'"
                    + (out ? " AND DAT_ST_CD = '01' AND COMPANY_CD = '0000000'" : "");   // 출고 샘플 쿼리의 추가 조건
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setQueryTimeout(60);
                ps.setString(1, center);
                ps.setString(2, item);
                try (ResultSet rs = ps.executeQuery()) {
                    BigDecimal eaQty = rs.next() ? rs.getBigDecimal(1) : null;
                    if (eaQty == null || eaQty.signum() <= 0)
                        throw new SQLException("BOX 입수가 없습니다. 센터코드와 상품코드를 확인하세요: " + center + " / " + item);
                    return eaQty;
                }
            }
        }

        /** 일시(밀리초까지 17자리) + 난수 2자리 = 19자리. IF_GLBID(NUMBER(19)) 와 WRK_ID 에 쓴다. */
        static String newId() {
            return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS"))
                    + String.format("%02d", ThreadLocalRandom.current().nextInt(100));
        }

        /**
         * 입고 M, D 테이블 어디에도 없는 WRK_ID 를 만든다.
         * 주문 1건에 한 번만 호출해 M 과 D 에 같은 값을 넣는다. IF_GLBID 는 행마다 newId() 로 따로 만든다.
         */
        static String newInboundWrkId(Connection con) throws SQLException {
            String sql = "SELECT (SELECT COUNT(*) FROM IFSCHEMA.TIF_INBOUND_M WHERE WRK_ID = ?)"
                    + " + (SELECT COUNT(*) FROM IFSCHEMA.TIF_INBOUND_D WHERE WRK_ID = ?) FROM DUAL";
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setQueryTimeout(60);
                for (int attempt = 0; attempt < 10; attempt++) {
                    String id = newId();
                    ps.setString(1, id);
                    ps.setString(2, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) == 0) return id;
                    }
                }
            }
            throw new SQLException("WRK_ID 채번에 실패했습니다. 다시 시도하세요.");
        }

        /** 입고 ISS_NO 앞 10자리: yyMMdd + 공장코드 F00 + 주야구분(10~18시 A, 18~02시 B, 02~10시 C) */
        static String issNoPrefix(LocalDateTime time) {
            int hour = time.getHour();
            String shift = hour >= 10 && hour < 18 ? "A" : hour >= 2 && hour < 10 ? "C" : "B";
            return time.format(YYMMDD) + "F00" + shift;
        }

        /** 앞 10자리가 같은 ISS_NO 중 가장 큰 생산SEQ 다음 번호(00001 부터)를 붙인다. */
        static String newInboundIssNo(Connection con, LocalDateTime time) throws SQLException {
            String prefix = issNoPrefix(time);
            String sql = "SELECT ISS_NO FROM IFSCHEMA.TIF_INBOUND_M WHERE ISS_NO LIKE ?"
                    + " UNION ALL SELECT ISS_NO FROM IFSCHEMA.TIF_INBOUND_D WHERE ISS_NO LIKE ?";
            int max = 0;
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setQueryTimeout(60);
                ps.setString(1, prefix + "%");
                ps.setString(2, prefix + "%");
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String issNo = rs.getString(1).trim();
                        if (issNo.length() == 15 && issNo.substring(10).matches("\\d{5}"))
                            max = Math.max(max, Integer.parseInt(issNo.substring(10)));
                    }
                }
            }
            if (max >= 99999) throw new SQLException("생산SEQ 가 99999 를 넘었습니다: " + prefix);
            return prefix + String.format("%05d", max + 1);
        }

        /** M 1건과 D 1건을 한 트랜잭션으로 넣는다. 입고예정일은 오늘. */
        static Order insertInbound(Connection con, String center, String item, BigDecimal boxQty,
                                   BigDecimal eaQty, String prodDate) throws SQLException {
            String[] c = CENTERS.get(center);
            String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
            con.setAutoCommit(false);
            try {
                String wrkId = newInboundWrkId(con);
                String issNo = newInboundIssNo(con, LocalDateTime.now());
                execute(con, "INSERT INTO IFSCHEMA.TIF_INBOUND_M"
                        + " (IF_GLBID, WRK_ID, IF_PROC_REQ_CD, IF_PROC_CD, REPPART_CD, OWNER_ID, ISSPART_CD,"
                        + " ISS_DATE, ISS_NO, CST_NM, PA_TYP, EDIT_DATE, DAT_ST_CD,"
                        + " REGR_ID, REG_PGM_ID, REG_DT, REG_IP, UPDR_ID, UPD_PGM_ID, UPD_DT, UPD_IP,"
                        + " IF_TRSF_CD, IF_LGCY_PROC_CD)"
                        + " VALUES (?, ?, '02', 'R', ?, 'OWNER1', 'ISSUER01', ?, ?, ?, 'PA01', ?, '01',"
                        + " 'SYS', 'SYS', SYSDATE, '127.0.0.1', 'SYS', 'SYS', SYSDATE, '127.0.0.1', 'R', 'R')",
                        new BigDecimal(newId()), wrkId, c[0], today, issNo, c[1], today);
                execute(con, "INSERT INTO IFSCHEMA.TIF_INBOUND_D"
                        + " (IF_GLBID, WRK_ID, IF_PROC_REQ_CD, IF_PROC_CD, REPPART_CD, OWNER_ID, ISSPART_CD,"
                        + " ISS_DATE, ISS_NO, ISS_SEQ, ITEM_CD, ITM_SHP_TYP, ITM_QLT_TYP, ISS_QTY, ISSCNV_QTY,"
                        + " USE_UNIT, PA_UNIT_PRICE, EDIT_DATE, PRODN_DE, DAT_ST_CD,"
                        + " REGR_ID, REG_PGM_ID, REG_DT, REG_IP, UPDR_ID, UPD_PGM_ID, UPD_DT, UPD_IP,"
                        + " IF_TRSF_CD, SALES_UNIT, IF_LGCY_PROC_CD)"
                        + " VALUES (?, ?, '02', 'R', ?, 'OWNER1', 'ISSUER01', ?, ?, 1, ?, 'SHPTYPE01', 'QLT01', ?, ?,"
                        + " 'EA', 0, '00000000', ?, '01',"
                        + " 'SYS', 'SYS', SYSDATE, '127.0.0.1', 'SYS', 'SYS', SYSDATE, '127.0.0.1', 'R', 'BOX', 'R')",
                        new BigDecimal(newId()), wrkId, c[0], today, issNo, item, boxQty, eaQty, prodDate);
                con.commit();
                return new Order(wrkId, issNo);
            } catch (SQLException | RuntimeException ex) {
                con.rollback();
                throw ex;
            }
        }

        /** 출고 KEY: yyMMddHHmmssSSS 15자리 (INDI_NO 가 15자리). 출고 M/D 에 없는 값을 쓴다. */
        static String newOutboundKey(Connection con) throws SQLException {
            String sql = "SELECT (SELECT COUNT(*) FROM IFSCHEMA.TIF_OUTBOUND_M WHERE WRK_ID = ?)"
                    + " + (SELECT COUNT(*) FROM IFSCHEMA.TIF_OUTBOUND_D WHERE WRK_ID = ?) FROM DUAL";
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setQueryTimeout(60);
                for (int attempt = 0; attempt < 10; attempt++) {
                    String key = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMddHHmmssSSS"));
                    ps.setString(1, key);
                    ps.setString(2, key);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) == 0) return key;
                    }
                }
            }
            throw new SQLException("WRK_ID 채번에 실패했습니다. 다시 시도하세요.");
        }

        /** 출고(센터이고 PK01) M 1건과 D 1건을 한 트랜잭션으로 넣는다. WRK_ID 와 INDI_NO 는 같은 KEY. */
        static Order insertOutbound(Connection con, String from, String to, String item, BigDecimal boxQty,
                                    BigDecimal eaQty, String outDate) throws SQLException {
            String fromCode = CENTER_CODES.get(from)[0];
            String[] dest = CENTER_CODES.get(to);
            con.setAutoCommit(false);
            try {
                String key = newOutboundKey(con);
                execute(con, "INSERT INTO IFSCHEMA.TIF_OUTBOUND_M"
                        + " (IF_GLBID, WRK_ID, INDI_DATE, INDI_NO, PK_TYP, INDIPART_CD, REPPART_CD, SCUST_CD,"
                        + " BILL_CST_NM, SHIP_CST_NM, IF_PROC_REQ_CD, IF_PROC_CD, OWNER_ID, SALES_MAN, EDIT_DATE,"
                        + " DATA_GB1, DAT_ST_CD, REGR_ID, REG_PGM_ID, REG_DT, REG_IP, UPDR_ID, UPD_PGM_ID, UPD_DT, UPD_IP)"
                        + " VALUES (?, ?, ?, ?, 'PK01', ?, ?, ?, ?, ?, '02', 'R', '0000000', '담당자', '00000000',"
                        + " '1', '01', 'IF', 'IF', SYSDATE, '127.0.0.1', 'IF', 'IF', SYSDATE, '127.0.0.1')",
                        new BigDecimal(key), key, outDate, key, fromCode, dest[0], dest[0], dest[1], dest[1]);
                execute(con, "INSERT INTO IFSCHEMA.TIF_OUTBOUND_D"
                        + " (IF_GLBID, WRK_ID, INDI_DATE, INDI_NO, INDI_SEQ, INDIPART_CD, ITEM_CD, INDI_QTY, INDICNV_QTY,"
                        + " USE_UNIT, IF_PROC_REQ_CD, IF_PROC_CD, OWNER_ID, ADJ_UCOST, INDI_AMT, ADD_AMT, DAT_TO, DAT_ST_CD,"
                        + " REGR_ID, REG_PGM_ID, REG_DT, REG_IP, UPDR_ID, UPD_PGM_ID, UPD_DT, UPD_IP, SALES_UNIT)"
                        + " VALUES (?, ?, ?, ?, 1, ?, ?, ?, ?, 'EA', '02', 'R', '0000000', 0, 0, 0, 0, '01',"
                        + " 'IF', 'IF', SYSDATE, '127.0.0.1', 'IF', 'IF', SYSDATE, '127.0.0.1', 'BOX')",
                        new BigDecimal(key + "001"), key, outDate, new BigDecimal(key), fromCode, item, boxQty, eaQty);
                con.commit();
                return new Order(key, key);
            } catch (SQLException | RuntimeException ex) {
                con.rollback();
                throw ex;
            }
        }

        private static void execute(Connection con, String sql, Object... values) throws SQLException {
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setQueryTimeout(60);
                for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
                ps.executeUpdate();
            }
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
        private boolean filterClick;   // 헤더의 ▼ 를 누른 클릭은 정렬하지 않는다
        private final TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(model) {
            @Override public void toggleSortOrder(int column) { if (!filterClick) super.toggleSortOrder(column); }
        };
        private final Map<Integer, Set<String>> headerFilters = new HashMap<>();   // 컬럼 -> 보여 줄 값
        private final JComboBox<String> copyMode = new JComboBox<>(new String[] {"행 전체 복사", "선택 셀 복사"});
        private final JComboBox<String> filterColumn = new JComboBox<>(new String[] {"전체"});
        private final JTextField filterField = new JTextField(18);
        private final JLabel filterCount = new JLabel();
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
            top.add(OrderPanel.roomy(new JLabel("조회일자(YYMMDD)")));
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
            table.setRowSorter(sorter);
            installHeaderFilter();
            installCopy();
            table.setRowHeight(22);
            status.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));

            JPanel north = new JPanel(new BorderLayout());
            north.add(top, BorderLayout.NORTH);
            north.add(filterBar(), BorderLayout.SOUTH);
            add(north, BorderLayout.NORTH);
            add(new JScrollPane(table), BorderLayout.CENTER);
            add(status, BorderLayout.SOUTH);
            resetTimer();
        }

        private JPanel filterBar() {
            JButton clear = new JButton("초기화");
            clear.addActionListener(e -> {
                headerFilters.clear();
                filterColumn.setSelectedIndex(0);
                filterField.setText("");
                applyFilter();
                table.getTableHeader().repaint();
            });
            filterColumn.addActionListener(e -> applyFilter());
            filterField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilter(); }
            });
            filterColumn.setPrototypeDisplayValue("XXXXXXXXXXXXXXXXXX");
            JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
            bar.add(OrderPanel.roomy(new JLabel("필터")));
            bar.add(filterColumn);
            bar.add(filterField);
            bar.add(clear);
            bar.add(Box.createHorizontalStrut(16));
            bar.add(OrderPanel.roomy(new JLabel("Ctrl+C")));
            bar.add(OrderPanel.roomy(copyMode));
            bar.add(filterCount);
            return bar;
        }

        /** 검색어 필터와 헤더 필터를 모두 만족하는 행만 보인다. 화면에 조회된 데이터 안에서만 거른다. */
        private void applyFilter() {
            String text = filterField.getText().trim().toLowerCase();
            int column = filterColumn.getSelectedIndex() - 1;   // -1 은 전체
            boolean search = !text.isEmpty() && column < model.getColumnCount();
            if (!search && headerFilters.isEmpty()) {
                sorter.setRowFilter(null);
                filterCount.setText("");
                return;
            }
            sorter.setRowFilter(new RowFilter<DefaultTableModel, Integer>() {
                @Override public boolean include(Entry<? extends DefaultTableModel, ? extends Integer> row) {
                    for (Map.Entry<Integer, Set<String>> f : headerFilters.entrySet())
                        if (!f.getValue().contains(row.getStringValue(f.getKey()))) return false;
                    if (!search) return true;
                    int from = column < 0 ? 0 : column;
                    int to = column < 0 ? row.getValueCount() : column + 1;
                    for (int i = from; i < to; i++)
                        if (row.getStringValue(i).toLowerCase().contains(text)) return true;
                    return false;
                }
            });
            filterCount.setText(table.getRowCount() + " / " + model.getRowCount() + "건 표시   ");   // 뒤 공백: 끝 글자 잘림 방지
        }

        /** 헤더 오른쪽에 ▼ 를 그리고, 누르면 값 선택 창을 연다. 필터가 걸린 컬럼은 파란 ▼ 로 표시한다. */
        private void installHeaderFilter() {
            JTableHeader header = table.getTableHeader();
            TableCellRenderer base = header.getDefaultRenderer();
            header.setDefaultRenderer((t, value, selected, focus, row, col) -> {
                Component title = base.getTableCellRendererComponent(t, value, selected, focus, row, col);
                boolean on = headerFilters.containsKey(t.convertColumnIndexToModel(col));
                JLabel arrow = new JLabel("▼ ");
                arrow.setForeground(on ? new Color(0, 90, 220) : Color.GRAY);
                JPanel cell = new JPanel(new BorderLayout());
                cell.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 1, Color.LIGHT_GRAY));
                cell.setBackground(on ? new Color(220, 235, 255) : title.getBackground());
                if (title instanceof JComponent c) c.setOpaque(false);
                cell.add(title, BorderLayout.CENTER);
                cell.add(arrow, BorderLayout.EAST);
                return cell;
            });
            header.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mousePressed(java.awt.event.MouseEvent e) {
                    int col = header.columnAtPoint(e.getPoint());
                    filterClick = false;
                    if (col < 0 || !SwingUtilities.isLeftMouseButton(e)) return;
                    Rectangle r = header.getHeaderRect(col);
                    int fromRight = r.x + r.width - e.getX();
                    filterClick = fromRight > 3 && fromRight <= 22;   // 가장자리 3px 은 너비 조절용
                }

                @Override public void mouseReleased(java.awt.event.MouseEvent e) {
                    int col = header.columnAtPoint(e.getPoint());
                    if (col < 0 || !(filterClick || SwingUtilities.isRightMouseButton(e))) return;
                    Rectangle r = header.getHeaderRect(col);
                    filterPopup(table.convertColumnIndexToModel(col)).show(header, r.x, r.height);
                }
            });
        }

        /** 한 컬럼의 값 목록. 체크한 값만 남긴다. */
        private JPopupMenu filterPopup(int column) {
            Set<String> values = new TreeSet<>();
            for (int i = 0; i < model.getRowCount(); i++) values.add(Objects.toString(model.getValueAt(i, column), ""));
            Set<String> current = headerFilters.get(column);
            Map<String, JCheckBox> boxes = new LinkedHashMap<>();
            for (String v : values)
                boxes.put(v, new JCheckBox(v.isEmpty() ? "(빈 값)" : v, current == null || current.contains(v)));

            JPanel list = new JPanel();
            list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
            boxes.values().forEach(list::add);
            JScrollPane scroll = new JScrollPane(list);
            scroll.setPreferredSize(new Dimension(260, 260));
            scroll.getVerticalScrollBar().setUnitIncrement(16);

            JTextField search = new JTextField();
            Runnable narrow = () -> {   // 검색어에 맞는 값만 목록에 남긴다
                String text = search.getText().trim().toLowerCase();
                boxes.forEach((v, box) -> box.setVisible(box.getText().toLowerCase().contains(text)));
                list.revalidate();
                list.repaint();
            };
            search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { narrow.run(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { narrow.run(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { narrow.run(); }
            });

            JPopupMenu popup = new JPopupMenu();
            JButton all = new JButton("전체 선택");
            JButton none = new JButton("전체 해제");
            JButton apply = new JButton("적용");
            JButton off = new JButton("필터 해제");
            all.addActionListener(e -> boxes.values().forEach(b -> { if (b.isVisible()) b.setSelected(true); }));
            none.addActionListener(e -> boxes.values().forEach(b -> { if (b.isVisible()) b.setSelected(false); }));
            apply.addActionListener(e -> {   // 검색 중이면 검색 결과 안에서 체크한 값만 남긴다
                Set<String> picked = new HashSet<>();
                boxes.forEach((v, box) -> { if (box.isVisible() && box.isSelected()) picked.add(v); });
                setHeaderFilter(column, picked.size() == boxes.size() ? null : picked);
                popup.setVisible(false);
            });
            off.addActionListener(e -> { setHeaderFilter(column, null); popup.setVisible(false); });

            JPanel buttons = new JPanel(new GridLayout(2, 2, 4, 4));
            buttons.add(all); buttons.add(none); buttons.add(apply); buttons.add(off);
            JPanel body = new JPanel(new BorderLayout(4, 4));
            body.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
            body.add(search, BorderLayout.NORTH);
            body.add(scroll, BorderLayout.CENTER);
            body.add(buttons, BorderLayout.SOUTH);
            popup.add(body);
            return popup;
        }

        private void setHeaderFilter(int column, Set<String> picked) {
            if (picked == null) headerFilters.remove(column);
            else headerFilters.put(column, picked);
            applyFilter();
            table.getTableHeader().repaint();
        }

        /** Ctrl+C: 선택한 방식에 따라 행 전체 또는 선택한 셀만 복사한다. */
        private void installCopy() {
            table.getActionMap().put("copy", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                    String text = copyText();
                    if (!text.isEmpty())
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(text), null);
                }
            });
            copyMode.addActionListener(e -> {
                boolean cells = copyMode.getSelectedIndex() == 1;
                table.clearSelection();
                table.setColumnSelectionAllowed(cells);   // 셀 복사일 때는 드래그한 범위만 선택된다
            });
        }

        /** 복사할 내용. 화면에 보이는 순서대로, 칸은 탭·행은 줄바꿈으로 구분한다. */
        private String copyText() {
            boolean cells = copyMode.getSelectedIndex() == 1;
            int[] columns = cells ? table.getSelectedColumns()
                    : java.util.stream.IntStream.range(0, table.getColumnCount()).toArray();
            StringJoiner lines = new StringJoiner("\n");
            for (int row : table.getSelectedRows()) {
                StringJoiner line = new StringJoiner("\t");
                for (int col : columns) line.add(Objects.toString(table.getValueAt(row, col), "").replaceAll("[\\t\\r\\n]+", " "));
                lines.add(line.toString());
            }
            return lines.toString();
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

        /** 이전 DB 의 결과가 남아 섞이지 않게 비우고 다시 조회한다. */
        void dbChanged() {
            model.setRowCount(0);
            filterCount.setText("");
            status.setForeground(Color.BLACK);
            status.setText("DB 변경, 다시 조회합니다.");
            refresh();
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
            Properties db = owner.config;

            new SwingWorker<Result, Void>() {
                @Override protected Result doInBackground() throws Exception {
                    return query(db, sql, date);
                }

                @Override protected void done() {
                    if (db != owner.config) {   // 조회 중에 DB 를 바꿨으면 결과를 버리고 새 DB 로 다시 조회
                        running = false;
                        runButton.setEnabled(true);
                        refresh();
                        return;
                    }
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
                sorter.setRowFilter(null);   // 없어진 컬럼을 가리키는 필터가 남지 않게 잠시 해제
                headerFilters.clear();
                filterColumn.removeAllItems();
                filterColumn.addItem("전체");
                r.columns.forEach(filterColumn::addItem);
                model.setColumnIdentifiers(r.columns.toArray());
                for (int i = 0; i < r.columns.size(); i++) {
                    int width = r.columns.get(i).length() * 10 + 40;   // 헤더의 ▼ 자리 포함
                    for (Object[] row : r.rows.subList(0, Math.min(100, r.rows.size()))) {
                        if (row[i] == null) continue;
                        width = Math.max(width, table.getFontMetrics(table.getFont()).stringWidth(row[i].toString()) + 20);
                    }
                    table.getColumnModel().getColumn(i).setPreferredWidth(Math.min(width, 350));
                }
            }
            model.setRowCount(0);   // 컬럼 너비를 유지한 채 행만 교체
            for (Object[] row : r.rows) model.addRow(row);
            applyFilter();
        }
    }
}
