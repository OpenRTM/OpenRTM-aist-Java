package jp.go.aist.rtm.RTC.snmp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;

import jp.go.aist.rtm.RTC.util.Properties;

/** Imports local slave measurement snapshots as SQLite time-series rows. */
final class RtcMeasurementCollector {
    private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final String RECEIPTS = "java_rtc_snapshot_receipts";
    static final String RUNS = "java_rtc_placement_runs";
    private static final String COMPONENTS = "WITH snapshot(doc) AS (VALUES (?)),"
            + " components AS (SELECT snapshot.doc AS snapshot,"
            + " CASE WHEN component.type='object' THEN component.value ELSE '{}' END AS rtc"
            + " FROM snapshot, json_each(snapshot.doc,'$.components') AS component)";
    private static final String VALID_RTC = " FROM components WHERE json_type(rtc,'$.instance')='text'"
            + " AND length(trim(json_extract(rtc,'$.instance')))>0"
            + " AND json_type(rtc,'$.type')='text'";
    private static final String LANGUAGE = "COALESCE(NULLIF(json_extract(rtc,'$.language'),''),"
            + "NULLIF(json_extract(snapshot,'$.language'),''),'Python')";
    private static final String PORTS = "CASE WHEN json_type(rtc,'$.ports')='object'"
            + " THEN json_extract(rtc,'$.ports') ELSE '{}' END";
    private final Path directory;
    private final long intervalNanos;
    private final MessageDigest digest;
    private long lastCollection;
    private boolean collected;

    /**
     * {@.ja
     * 計測ファイルの探索先と収集間隔を設定します。
     * }
     *
     * @param directory 対象ディレクトリ
     * @param intervalNanos 実行間隔（ナノ秒）
     */
    private RtcMeasurementCollector(Path directory, long intervalNanos) {
        this.directory = directory;
        this.intervalNanos = intervalNanos;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@.ja
     * 設定を読み、計測スナップショットの収集器を作ります。
     * }
     *
     * @param config 処理に使用する設定
     * @return 生成または取得した RtcMeasurementCollector オブジェクト
     */
    static RtcMeasurementCollector configure(Properties config) {
        if (!"YES".equalsIgnoreCase(config.getProperty("snmp.measure.enabled", "NO").trim())) {
            return null;
        }
        double seconds = Double.parseDouble(config.getProperty("snmp.measure.save_interval", "10").trim());
        double nanos = seconds * TimeUnit.SECONDS.toNanos(1);
        if (!Double.isFinite(nanos) || nanos < 1 || nanos >= Long.MAX_VALUE) {
            throw new IllegalArgumentException("snmp.measure.save_interval is outside the supported time range");
        }
        Path directory = Paths.get(config.getProperty("snmp.measure.runtime_dir", "/run/rtm/measure"));
        return new RtcMeasurementCollector(directory, (long) nanos);
    }

    /**
     * {@.ja
     * RTC 計測の格納に必要な SQLite スキーマを準備します。
     * }
     *
     * @param db データベース接続
     * @throws SQLException データベースの操作に失敗した場合
     */
    void initialize(Connection db) throws SQLException {
        try (Statement statement = db.createStatement()) {
            statement.executeQuery("SELECT json_valid('{}')").close();
            statement.execute("CREATE TABLE IF NOT EXISTS " + RECEIPTS
                    + " (observer TEXT NOT NULL, digest BLOB NOT NULL, ts REAL NOT NULL,"
                    + " PRIMARY KEY (observer, digest))");
            statement.execute("CREATE TABLE IF NOT EXISTS " + RUNS + " ("
                    + "observer TEXT NOT NULL, manager TEXT NOT NULL, instance TEXT NOT NULL, created REAL NOT NULL,"
                    + " ts REAL NOT NULL, type TEXT NOT NULL, language TEXT NOT NULL, impl TEXT NOT NULL,"
                    + " interval REAL, baseline REAL, samples INTEGER, cpu_avg REAL, cpu_max REAL, cpu_p95 REAL,"
                    + " mem_avg REAL, mem_max REAL, ports TEXT NOT NULL,"
                    + " PRIMARY KEY(observer, manager, instance, created, type, language))");
        }
    }

    /**
     * {@.ja
     * 収集間隔に達した場合に新しい計測ファイルを読み込みます。
     * }
     *
     * @param db データベース接続
     * @param observer 状態の変化を受け取るオブザーバー
     * @param cutoff 保持対象を判定する基準時刻
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     * @throws SQLException データベースの操作に失敗した場合
     */
    boolean collectIfDue(Connection db, String observer, double cutoff) throws SQLException {
        long now = System.nanoTime();
        if (collected && now - lastCollection < intervalNanos) {
            return false;
        }

        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "*.json");
             PreparedStatement metadata = db.prepareStatement(
                 "WITH snapshot(doc) AS (VALUES (?)) SELECT CASE WHEN json_valid(doc) THEN"
                 + " CASE WHEN json_type(doc,'$.manager')='text' AND length(trim(json_extract(doc,'$.manager')))>0"
                 + " AND json_type(doc,'$.components')='object'"
                 + " AND json_type(doc,'$.updated') IN ('integer','real')"
                 + " THEN json_extract(doc,'$.updated') END END FROM snapshot");
             PreparedStatement receipt = db.prepareStatement(
                 "INSERT OR IGNORE INTO " + RECEIPTS + " (observer,digest,ts) VALUES (?,?,?)");
             PreparedStatement insert = db.prepareStatement(insertSql());
             PreparedStatement runs = db.prepareStatement(upsertRunsSql())) {
            for (Path path : entries) {
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    importSnapshot(path, observer, cutoff, metadata, receipt, insert, runs);
                }
            }
        } catch (NoSuchFileException e) {
            // The writer may not have created its runtime directory yet.
        } catch (IOException | java.nio.file.DirectoryIteratorException e) {
            System.err.println("RTC measurement directory: " + e.getMessage());
        }
        return true;
    }

    /**
     * {@.ja
     * 取り込み済みのファイル状態をコミット済みとして確定します。
     * }
     */
    void markCommitted() {
        collected = true;
        lastCollection = System.nanoTime();
    }

    /**
     * {@.ja
     * 計測 JSON を読み、実行履歴とメトリクスを SQLite に取り込みます。
     * }
     *
     * @param path 対象ファイルのパス
     * @param observer 状態の変化を受け取るオブザーバー
     * @param cutoff 保持対象を判定する基準時刻
     * @param metadata データに付随する補足情報
     * @param receipt 適用済みの操作を記録した情報
     * @param insert 登録に使用する SQL 文
     * @param runs 収集した実行履歴
     * @throws SQLException データベースの操作に失敗した場合
     */
    private void importSnapshot(Path path, String observer, double cutoff, PreparedStatement metadata,
                                PreparedStatement receipt, PreparedStatement insert,
                                PreparedStatement runs) throws SQLException {
        byte[] bytes;
        String json;
        try {
            bytes = readBounded(path);
            json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (NoSuchFileException e) {
            return;
        } catch (IOException e) {
            System.err.println("RTC measurement file " + path.getFileName() + ": " + e.getMessage());
            return;
        }

        metadata.setString(1, json);
        double timestamp;
        try (ResultSet row = metadata.executeQuery()) {
            if (!row.next()) {
                return;
            }
            timestamp = row.getDouble(1);
            if (row.wasNull() || !Double.isFinite(timestamp) || timestamp <= 0 || timestamp < cutoff) {
                return;
            }
        }

        receipt.setString(1, observer);
        receipt.setBytes(2, digest.digest(bytes));
        receipt.setDouble(3, timestamp);
        if (receipt.executeUpdate() != 0) {
            insert.setString(1, json);
            insert.setDouble(2, timestamp);
            insert.setString(3, observer);
            insert.setString(4, observer);
            insert.executeUpdate();
        }

        // Also backfill run metadata when the snapshot was imported by an older Java manager.
        runs.setString(1, json);
        runs.setString(2, observer);
        runs.setDouble(3, timestamp);
        runs.executeUpdate();
    }

    /**
     * {@.ja
     * 保持期限を過ぎた RTC 計測レコードを削除します。
     * }
     *
     * @param db データベース接続
     * @param cutoff 保持対象を判定する基準時刻
     * @throws SQLException データベースの操作に失敗した場合
     */
    void deleteExpired(Connection db, double cutoff) throws SQLException {
        for (String table : new String[]{RECEIPTS, RUNS}) {
            try (PreparedStatement cleanup = db.prepareStatement("DELETE FROM " + table + " WHERE ts < ?")) {
                cleanup.setDouble(1, cutoff);
                cleanup.executeUpdate();
            }
        }
    }

    /**
     * {@.ja
     * 上限サイズを超えない範囲で計測ファイルを読み込みます。
     * }
     *
     * @param path 対象ファイルのパス
     * @return 取得または符号化したバイト列
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static byte[] readBounded(Path path) throws IOException {
        try (InputStream stream = Files.newInputStream(path)) {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                if (result.size() > MAX_FILE_BYTES - count) {
                    throw new IOException("Snapshot exceeds 16 MiB");
                }
                result.write(buffer, 0, count);
            }
            return result.toByteArray();
        }
    }

    /**
     * {@.ja
     * RTC 計測データを取り込む SQL を組み立てます。
     * }
     *
     * @return 生成または取得した文字列
     */
    private static String insertSql() {
        return COMPONENTS
            + " INSERT INTO rtc_measurements (ts,observer,robot,manager,instance,type,language,"
            + " samples,cpu_avg,cpu_max,cpu_p95,mem_avg_mb,mem_max_mb,ports)"
            + " SELECT ?,?,COALESCE(NULLIF(json_extract(snapshot,'$.robot'),''),?),"
            + " json_extract(snapshot,'$.manager'),json_extract(rtc,'$.instance'),json_extract(rtc,'$.type'),"
            + " " + LANGUAGE + ","
            + numeric("$.samples") + "," + numeric("$.cpu.avg") + "," + numeric("$.cpu.max") + ","
            + numeric("$.cpu.p95") + "," + numeric("$.memory_mb.avg") + "," + numeric("$.memory_mb.max")
            + "," + PORTS + VALID_RTC;
    }

    /**
     * {@.ja
     * RTC の実行単位の集計情報を挿入または更新する SQL を組み立てます。
     * }
     *
     * @return 生成または取得した文字列
     */
    private static String upsertRunsSql() {
        return COMPONENTS + " INSERT INTO " + RUNS
            + " (observer,manager,instance,created,ts,type,language,impl,interval,baseline,"
            + " samples,cpu_avg,cpu_max,cpu_p95,mem_avg,mem_max,ports)"
            + " SELECT ?,json_extract(snapshot,'$.manager'),json_extract(rtc,'$.instance'),"
            + " COALESCE(" + numeric("$.created") + ",0),?,json_extract(rtc,'$.type')," + LANGUAGE + ","
            + " COALESCE(NULLIF(json_extract(rtc,'$.impl'),''),json_extract(rtc,'$.type')),"
            + numeric("$.interval") + ","
            + " CASE WHEN json_type(snapshot,'$.baseline_uss_mb') IN ('integer','real')"
            + " THEN json_extract(snapshot,'$.baseline_uss_mb') END,"
            + numeric("$.samples") + "," + numeric("$.cpu.avg") + "," + numeric("$.cpu.max") + ","
            + numeric("$.cpu.p95") + "," + numeric("$.memory_mb.avg") + "," + numeric("$.memory_mb.max")
            + "," + PORTS + VALID_RTC
            + " ON CONFLICT(observer,manager,instance,created,type,language) DO UPDATE SET"
            + " ts=excluded.ts,impl=excluded.impl,interval=excluded.interval,baseline=excluded.baseline,"
            + " samples=excluded.samples,cpu_avg=excluded.cpu_avg,cpu_max=excluded.cpu_max,"
            + " cpu_p95=excluded.cpu_p95,mem_avg=excluded.mem_avg,mem_max=excluded.mem_max,ports=excluded.ports"
            + " WHERE excluded.ts>" + RUNS + ".ts";
    }

    /**
     * {@.ja
     * JSON の指定パスから数値を取り出す SQL 式を組み立てます。
     * }
     *
     * @param path 対象ファイルのパス
     * @return 生成または取得した文字列
     */
    private static String numeric(String path) {
        return "CASE WHEN json_type(rtc,'" + path + "') IN ('integer','real')"
                + " THEN json_extract(rtc,'" + path + "') END";
    }
}
