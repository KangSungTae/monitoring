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

/** 모니터링 쿼리를 주기적으로 실행해 별도 창에 표시한다. */
public class Monitor {
    private static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** SQL 파일의 TO_CHAR(REG_DT, 'YYMMDD') = '......' 조건 */
    private static final Pattern DATE_COND = Pattern.compile(
            "(TO_CHAR\\s*\\(\\s*REG_DT\\s*,\\s*'YYMMDD'\\s*\\)\\s*=\\s*')\\d{6}(')",
            Pattern.CASE_INSENSITIVE);

    private final Properties config;
    private final Path sqlFile;
    private final int intervalSec;

    private final DefaultTableModel model = new DefaultTableModel() {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable table = new JTable(model);
    private final JTextField dateField = new JTextField(7);
    private final JCheckBox todayBox = new JCheckBox("오늘", true);
    private final JButton runButton = new JButton("수동 실행");
    private final JLabel status = new JLabel("대기 중");
    private final JLabel countdown = new JLabel();

    private javax.swing.Timer ticker;
    private long nextRunAt;
    private boolean running;

    private Monitor(Properties config) {
        this.config = config;
        this.sqlFile = Paths.get(config.getProperty("sql.file", "모니터링쿼리.SQL"));
        this.intervalSec = Integer.parseInt(config.getProperty("interval.seconds", "300").trim());
    }

    public static void main(String[] args) throws Exception {
        Properties config = new Properties();
        try (Reader in = Files.newBufferedReader(Paths.get("db.properties"), StandardCharsets.UTF_8)) {
            config.load(in);
        }
        Monitor monitor = new Monitor(config);
        if (args.length > 0 && args[0].equals("--once")) {   // 창 없이 1회 실행 (접속/쿼리 점검용)
            Result r = monitor.query(LocalDate.now().format(YYMMDD));
            System.out.println("columns: " + r.columns);
            System.out.println("rows: " + r.rows.size());
            return;
        }
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        SwingUtilities.invokeLater(monitor::show);
    }

    private void show() {
        JFrame frame = new JFrame(config.getProperty("title", "실적 모니터링"));
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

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
        frame.add(top, BorderLayout.NORTH);
        frame.add(new JScrollPane(table), BorderLayout.CENTER);
        frame.add(status, BorderLayout.SOUTH);
        frame.setSize(1400, 750);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);

        ticker = new javax.swing.Timer(1000, e -> tick());
        ticker.start();
        refresh();
    }

    private void tick() {
        if (running) return;
        long remain = (nextRunAt - System.currentTimeMillis() + 999) / 1000;
        if (remain <= 0) {
            refresh();
        } else {
            countdown.setText(String.format("다음 자동 실행까지 %d:%02d", remain / 60, remain % 60));
        }
    }

    /** 자동/수동 실행 공통. 화면이 멈추지 않도록 별도 스레드에서 조회한다. */
    private void refresh() {
        if (running) return;
        if (todayBox.isSelected()) dateField.setText(LocalDate.now().format(YYMMDD));
        String date = dateField.getText().trim();
        if (!date.matches("\\d{6}")) {
            status.setForeground(Color.RED);
            status.setText("조회일자는 YYMMDD 6자리로 입력하세요.");
            nextRunAt = System.currentTimeMillis() + intervalSec * 1000L;
            return;
        }
        running = true;
        runButton.setEnabled(false);
        countdown.setText("조회 중...");

        new SwingWorker<Result, Void>() {
            @Override protected Result doInBackground() throws Exception {
                return query(date);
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
                    nextRunAt = System.currentTimeMillis() + intervalSec * 1000L;
                }
            }
        }.execute();
    }

    private void display(Result r) {
        List<String> shown = new ArrayList<>();
        for (int i = 0; i < model.getColumnCount(); i++) shown.add(model.getColumnName(i));
        if (!shown.equals(r.columns)) {   // SQL 변경으로 컬럼 개수/이름/순서가 바뀌면 다시 구성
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

    private Result query(String date) throws Exception {
        String sql = Files.readString(sqlFile, StandardCharsets.UTF_8)
                .replace("\uFEFF", "")
                .trim()
                .replaceAll(";\\s*$", "");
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

    private record Result(List<String> columns, List<Object[]> rows) {}
}
