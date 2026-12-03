package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;

import jp.go.aist.rtm.RTC.util.Properties;

/** Stores monitoring data in the OpenRTM SNMP Manager SQLite schema. */
final class MonitoringStore implements AutoCloseable {
    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS metrics ("
            + "ts REAL NOT NULL, observer TEXT NOT NULL, robot TEXT NOT NULL, ip TEXT, status TEXT,"
            + "cpu_usage REAL, memory_usage REAL, network_in REAL, network_out REAL, wifi_signal_dbm REAL,"
            + "latency_ms REAL, jitter_ms REAL, packet_loss REAL,"
            + "cg_cpu_usage REAL, cg_cpu_limit REAL, cg_mem_usage_mb REAL, cg_mem_limit_mb REAL)",
        "CREATE INDEX IF NOT EXISTS metrics_robot_ts ON metrics (robot, ts)",
        "CREATE TABLE IF NOT EXISTS events ("
            + "ts REAL NOT NULL, observer TEXT NOT NULL, robot TEXT, kind TEXT NOT NULL, detail TEXT)",
        "CREATE INDEX IF NOT EXISTS events_ts ON events (ts)",
        "CREATE TABLE IF NOT EXISTS rtc_measurements ("
            + "ts REAL NOT NULL, observer TEXT NOT NULL, robot TEXT, manager TEXT, instance TEXT,"
            + "type TEXT, language TEXT, samples INTEGER, cpu_avg REAL, cpu_max REAL, cpu_p95 REAL,"
            + "mem_avg_mb REAL, mem_max_mb REAL, ports TEXT)",
        "CREATE INDEX IF NOT EXISTS rtc_measurements_type ON rtc_measurements (type, ts)",
        "CREATE TABLE IF NOT EXISTS custom_metrics ("
            + "ts REAL NOT NULL, observer TEXT NOT NULL, robot TEXT NOT NULL, name TEXT NOT NULL, value REAL)",
        "CREATE INDEX IF NOT EXISTS custom_metrics_robot_ts ON custom_metrics (robot, name, ts)"
    };
    private static final String[] TABLES = {"metrics", "events", "rtc_measurements", "custom_metrics"};

    private final Connection db;
    private final String observer;
    private final double retentionSeconds;
    private final RtcMeasurementCollector rtcCollector;
    private final RtcPlacementProfiles profiles;
    private final Map<String, String> robotNames = new HashMap<>();
    private double lastCleanup = Double.NEGATIVE_INFINITY;

    /**
     * {@.ja
     * データベース接続と記録・保持設定を保持します。
     * }
     *
     * @param db データベース接続
     * @param observer 状態の変化を受け取るオブザーバー
     * @param retentionSeconds 記録の保持時間（秒）
     * @param rtcCollector RTC の計測情報を収集するオブジェクト
     * @param profiles 処理対象のプロファイル一覧
     */
    private MonitoringStore(Connection db, String observer, double retentionSeconds,
                            RtcMeasurementCollector rtcCollector, RtcPlacementProfiles profiles) {
        this.db = db;
        this.observer = observer;
        this.retentionSeconds = retentionSeconds;
        this.rtcCollector = rtcCollector;
        this.profiles = profiles;
    }

    /**
     * {@.ja
     * 監視設定を読み、必要に応じて SQLite を開いてスキーマを準備します。
     * }
     *
     * @param config 処理に使用する設定
     * @return 生成または取得した MonitoringStore オブジェクト
     * @throws IOException 通信または入出力の処理に失敗した場合
     * @throws SQLException データベースの操作に失敗した場合
     */
    static MonitoringStore open(Properties config) throws IOException, SQLException {
        if (!"YES".equalsIgnoreCase(config.getProperty("snmp.db.enabled", "NO").trim())) {
            return null;
        }
        double hours = Double.parseDouble(config.getProperty("snmp.db.retention_hours", "24").trim());
        double retentionSeconds = hours * 3600;
        if (!Double.isFinite(retentionSeconds) || retentionSeconds < 0) {
            throw new IllegalArgumentException("snmp.db.retention_hours must be nonnegative and finite");
        }
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException | LinkageError e) {
            throw new SQLException("SQLite storage requires sqlite-jdbc and its runtime dependencies on the classpath", e);
        }

        RtcMeasurementCollector rtcCollector = RtcMeasurementCollector.configure(config);
        RtcPlacementProfiles profiles = rtcCollector == null ? null : new RtcPlacementProfiles(config);
        Path path = Paths.get(config.getProperty("snmp.db.path", "snmpmgr.db")).toAbsolutePath();
        Files.createDirectories(path.getParent());
        Connection db = DriverManager.getConnection("jdbc:sqlite:" + path);
        try {
            try (Statement statement = db.createStatement()) {
                statement.execute("PRAGMA busy_timeout = 5000");
                for (String sql : SCHEMA) {
                    statement.execute(sql);
                }
            }
            if (rtcCollector != null) {
                rtcCollector.initialize(db);
            }
            db.setAutoCommit(false);
            return new MonitoringStore(db, config.getProperty("manager.instance_name", "openrtm-java"),
                    retentionSeconds, rtcCollector, profiles);
        } catch (SQLException | RuntimeException failure) {
            try {
                db.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /**
     * {@.ja
     * 計測値とトラップを保存し、保持期限を過ぎた記録を整理します。
     * }
     *
     * @param samples 記録対象の計測サンプル
     * @param traps 処理対象の SNMP トラップ一覧
     * @throws SQLException データベースの操作に失敗した場合
     */
    void save(List<SNMPManager.Sample> samples, List<SNMPManager.Trap> traps) throws SQLException {
        double now = seconds(Instant.now());
        boolean cleanup = retentionSeconds > 0 && now - lastCleanup >= 600;
        double cutoff = retentionSeconds > 0 ? now - retentionSeconds : Double.NEGATIVE_INFINITY;
        boolean collected = false;
        try {
            saveTraps(traps);
            saveSamples(samples);
            if (rtcCollector != null) {
                collected = rtcCollector.collectIfDue(db, observer, cutoff);
            }
            if (cleanup) {
                deleteExpired(cutoff);
                if (rtcCollector != null) {
                    rtcCollector.deleteExpired(db, cutoff);
                }
            }
            db.commit();
        } catch (SQLException | RuntimeException failure) {
            try {
                db.rollback();
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
        if (collected) {
            rtcCollector.markCommitted();
            exportProfiles(cutoff);
        }
        if (cleanup) {
            lastCleanup = now;
        }
    }

    /**
     * {@.ja
     * 保存済みの実行履歴から RTC の配置プロファイルを出力します。
     * }
     *
     * @param cutoff 保持対象を判定する基準時刻
     * @throws SQLException データベースの操作に失敗した場合
     */
    private void exportProfiles(double cutoff) throws SQLException {
        try {
            profiles.export(db, observer, cutoff);
        } catch (IOException | ParserConfigurationException | TransformerException | SQLException e) {
            System.err.println("RTC placement profile export: " + e.getMessage());
        } finally {
            // Release the read transaction independently of the committed measurement batch.
            db.rollback();
        }
    }

    /**
     * {@.ja
     * ホスト別の SNMP 計測結果を書き込みます。
     * }
     *
     * @param samples 記録対象の計測サンプル
     * @throws SQLException データベースの操作に失敗した場合
     */
    private void saveSamples(List<SNMPManager.Sample> samples) throws SQLException {
        try (PreparedStatement metric = db.prepareStatement(
                 "INSERT INTO metrics (ts,observer,robot,ip,status,cpu_usage,memory_usage,latency_ms) "
                 + "VALUES (?,?,?,?,?,?,?,?)");
             PreparedStatement uptime = db.prepareStatement(
                 "INSERT INTO custom_metrics (ts,observer,robot,name,value) VALUES (?,?,?,?,?)")) {
            for (SNMPManager.Sample sample : samples) {
                String key = sample.ip == null ? sample.target : sample.ip;
                if (sample.sysName != null && !sample.sysName.trim().isEmpty()) {
                    robotNames.put(key, sample.sysName.trim());
                }
                String robot = robotNames.getOrDefault(key, sample.target);
                double timestamp = seconds(sample.timestamp);
                metric.setDouble(1, timestamp);
                metric.setString(2, observer);
                metric.setString(3, robot);
                metric.setString(4, sample.ip);
                metric.setString(5, sample.error == null ? "alive" : "dead");
                bindDouble(metric, 6, sample.cpuPercent);
                bindDouble(metric, 7, sample.memoryPercent);
                bindDouble(metric, 8, sample.latencyMillis);
                metric.addBatch();
                if (sample.uptimeCentiseconds != null) {
                    uptime.setDouble(1, timestamp);
                    uptime.setString(2, observer);
                    uptime.setString(3, robot);
                    uptime.setString(4, "sys_uptime_centiseconds");
                    uptime.setLong(5, sample.uptimeCentiseconds);
                    uptime.addBatch();
                }
            }
            metric.executeBatch();
            uptime.executeBatch();
        }
    }

    /**
     * {@.ja
     * 受信した SNMP トラップを書き込みます。
     * }
     *
     * @param traps 処理対象の SNMP トラップ一覧
     * @throws SQLException データベースの操作に失敗した場合
     */
    private void saveTraps(List<SNMPManager.Trap> traps) throws SQLException {
        try (PreparedStatement event = db.prepareStatement(
                "INSERT INTO events (ts,observer,robot,kind,detail) VALUES (?,?,?,?,?)")) {
            for (SNMPManager.Trap trap : traps) {
                String robot = trap.device == null || trap.device.trim().isEmpty()
                        ? robotNames.getOrDefault(trap.source, trap.source) : trap.device.trim();
                if ("Register Device".equals(trap.message) || "Register Device Reply".equals(trap.message)) {
                    robotNames.put(trap.source, robot);
                }
                event.setDouble(1, seconds(trap.timestamp));
                event.setString(2, observer);
                event.setString(3, robot);
                event.setString(4, "trap");
                event.setString(5, trap.message == null ? trap.notificationOid : trap.notificationOid + " " + trap.message);
                event.addBatch();
            }
            event.executeBatch();
        }
    }

    /**
     * {@.ja
     * 保持期限より古い監視レコードを削除します。
     * }
     *
     * @param cutoff 保持対象を判定する基準時刻
     * @throws SQLException データベースの操作に失敗した場合
     */
    private void deleteExpired(double cutoff) throws SQLException {
        for (String table : TABLES) {
            try (PreparedStatement cleanup = db.prepareStatement("DELETE FROM " + table + " WHERE ts < ?")) {
                cleanup.setDouble(1, cutoff);
                cleanup.executeUpdate();
            }
        }
    }

    /**
     * {@.ja
     * 値がなければ SQL NULL として、あれば数値としてバインドします。
     * }
     *
     * @param statement 値を設定する SQL 文
     * @param index 対象要素のインデックス
     * @param value 設定、転送または変換の対象となる値
     * @throws SQLException データベースの操作に失敗した場合
     */
    private static void bindDouble(PreparedStatement statement, int index, Double value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.REAL);
        } else {
            statement.setDouble(index, value);
        }
    }

    /**
     * {@.ja
     * 時刻を Unix エポックからの秒数に変換します。
     * }
     *
     * @param timestamp 記録に使用する時刻
     * @return 取得または計算した値
     */
    private static double seconds(Instant timestamp) {
        return timestamp.getEpochSecond() + timestamp.getNano() / 1_000_000_000.0;
    }

    /**
     * {@.ja
     * 監視記録用の SQLite 接続を閉じます。
     * }
     *
     * @throws SQLException データベースの操作に失敗した場合
     */
    @Override
    public void close() throws SQLException {
        db.close();
    }
}
