package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

import jp.go.aist.rtm.RTC.util.Properties;

/** Exports aggregate runtime profiles in the OpenRTM placement XML format. */
final class RtcPlacementProfiles {
    private static final String NAMESPACE = "urn:snmpmanager:placement:1";
    private static final String RECENT_RUNS = "WITH ranked AS (SELECT *, row_number() OVER ("
            + "PARTITION BY language,type ORDER BY ts DESC,manager,instance,created DESC) AS recency"
            + " FROM " + RtcMeasurementCollector.RUNS
            + " WHERE observer=? AND ts>=? AND samples>=? AND cpu_max>=0),"
            + " selected AS (SELECT * FROM ranked WHERE recency<=?)";
    private static final String GROUPS = RECENT_RUNS
            + " SELECT language,type,MAX(CASE WHEN recency=1 THEN impl END),MAX(ts),COUNT(*),SUM(samples),"
            + " MAX(CASE WHEN recency=1 THEN interval END), MAX(baseline),"
            + weighted("cpu_avg") + ",MAX(cpu_max),MAX(cpu_p95),"
            + weighted("mem_avg") + ",MAX(mem_max)"
            + " FROM selected GROUP BY language,type ORDER BY language,type";
    private static final String PORTS = RECENT_RUNS
            + " SELECT port.key, MAX(json_extract(port.value,'$.direction')),"
            + " SUM(" + portNumber("msgs") + "),SUM(" + portNumber("bytes") + "),"
            + " MAX(" + portNumber("bytes_max") + "),MAX(" + portNumber("hz") + ")"
            + " FROM selected, json_each(selected.ports) AS port"
            + " WHERE selected.language=? AND selected.type=? AND port.type='object'"
            + " GROUP BY port.key ORDER BY port.key";

    private final Path output;
    private final String environment;
    private final int minSamples;
    private final int maxRuns;
    private final String cpuStat;

    /**
     * {@.ja
     * 配置プロファイルの集計と出力を設定します。
     * }
     *
     * @param config 処理に使用する設定
     */
    RtcPlacementProfiles(Properties config) {
        output = Paths.get(config.getProperty("snmp.measure.dir", "measured"));
        environment = config.getProperty("snmp.placement.environment");
        minSamples = Integer.parseInt(config.getProperty("snmp.measure.min_samples", "10").trim());
        maxRuns = Integer.parseInt(config.getProperty("snmp.measure.max_runs", "20").trim());
        cpuStat = config.getProperty("snmp.measure.cpu_stat", "max").trim();
        if (minSamples < 1 || maxRuns < 1) {
            throw new IllegalArgumentException("snmp.measure.min_samples and max_runs must be positive");
        }
        if (!"avg".equals(cpuStat) && !"max".equals(cpuStat) && !"p95".equals(cpuStat)) {
            throw new IllegalArgumentException("snmp.measure.cpu_stat must be avg, max or p95");
        }
    }

    /**
     * {@.ja
     * SQLite で集計した計測結果を RTC の配置プロファイルとして出力します。
     * }
     *
     * @param db データベース接続
     * @param observer 状態の変化を受け取るオブザーバー
     * @param cutoff 保持対象を判定する基準時刻
     * @throws SQLException データベースの操作に失敗した場合
     * @throws IOException 通信または入出力の処理に失敗した場合
     * @throws ParserConfigurationException XML パーサーを構成できない場合
     * @throws TransformerException XML の変換または出力に失敗した場合
     */
    void export(Connection db, String observer, double cutoff)
            throws SQLException, IOException, ParserConfigurationException, TransformerException {
        List<Group> groups = new ArrayList<>();
        try (PreparedStatement query = db.prepareStatement(GROUPS)) {
            bind(query, observer, cutoff);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    groups.add(new Group(rows));
                }
            }
        }

        try (PreparedStatement query = db.prepareStatement(PORTS)) {
            bind(query, observer, cutoff);
            for (Group group : groups) {
                query.setString(5, group.language);
                query.setString(6, group.type);
                try (ResultSet ports = query.executeQuery()) {
                    write(group, ports, observer);
                }
            }
        }
    }

    /**
     * {@.ja
     * 計測の検索に使う監視元と対象期間を SQL に設定します。
     * }
     *
     * @param query 実行する検索条件または SQL
     * @param observer 状態の変化を受け取るオブザーバー
     * @param cutoff 保持対象を判定する基準時刻
     * @throws SQLException データベースの操作に失敗した場合
     */
    private void bind(PreparedStatement query, String observer, double cutoff) throws SQLException {
        query.setString(1, observer);
        query.setDouble(2, cutoff);
        query.setInt(3, minSamples);
        query.setInt(4, maxRuns);
    }

    /**
     * {@.ja
     * RTC とポートの集計結果を配置 XML に書き出します。
     * }
     *
     * @param group まとめて扱う RTC のグループ
     * @param portRows ポート情報を保持する行の一覧
     * @param observer 状態の変化を受け取るオブザーバー
     * @throws IOException 通信または入出力の処理に失敗した場合
     * @throws ParserConfigurationException XML パーサーを構成できない場合
     * @throws TransformerException XML の変換または出力に失敗した場合
     * @throws SQLException データベースの操作に失敗した場合
     */
    private void write(Group group, ResultSet portRows, String observer)
            throws IOException, ParserConfigurationException, TransformerException, SQLException {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Element root = doc.createElementNS(NAMESPACE, "plc:RtcPlacement");
        doc.appendChild(root);
        attributes(root, "rtc", group.type, "rtcId", group.impl, "language", group.language,
                "origin", "runtime", "robot", observer);

        Element measurement = add(add(root, "Measurements"), "Measurement");
        attributes(measurement, "environment", environment, "status",
                group.memoryMax == null || group.cpuMax == null ? "incomplete" : "ok",
                "date", Instant.ofEpochSecond((long) group.timestamp).toString(),
                "samples", group.samples, "runs", group.runs, "intervalSec", group.interval,
                "durationSec", group.interval == null ? null : round(group.samples * group.interval, 1));

        Double cpu = "avg".equals(cpuStat) ? group.cpuAverage : "p95".equals(cpuStat) ? group.cpuP95 : group.cpuMax;
        attributes(add(measurement, "Resources"), "cpu", round(cpu == null ? group.cpuMax : cpu, 2),
                "memoryMb", round(group.memoryMax, 2), "basis", "runtime measurements, cpu=" + cpuStat);
        attributes(add(measurement, "Cpu"), "avg", round(group.cpuAverage, 3), "max", round(group.cpuMax, 3),
                "p95", round(group.cpuP95, 3), "unit", "percent-of-one-core");
        if (group.memoryMax != null) {
            Element memory = add(measurement, "Memory");
            attributes(memory, "unit", "MB");
            attributes(add(memory, "Uss"), "avg", round(group.memoryAverage, 3),
                    "max", round(group.memoryMax, 3), "baseline", round(group.baseline, 2));
        }

        Element ports = add(root, "Ports");
        while (portRows.next()) {
            String name = portRows.getString(1);
            String direction = portRows.getString(2);
            long messages = portRows.getLong(3);
            long bytes = portRows.getLong(4);
            Double size = messages > 0 ? round((double) bytes / messages, 2) : null;
            if (messages > 0) {
                attributes(add(measurement, "PortObservation"), "name", name, "msgs", messages,
                        "bytesPerMsg", size, "bytesPerMsgMax", portRows.getLong(5), "hz", round(number(portRows, 6), 3));
            }
            attributes(add(ports, "Port"), "name", name, "direction", direction,
                    "basis", "measured", "bytesPerMsg", size);
        }

        Path folder = output.resolve(safeName(observer)).resolve(safeName(group.language)).resolve(safeName(group.type));
        Files.createDirectories(folder);
        Path temp = Files.createTempFile(folder, "placement-", ".tmp");
        Path target = folder.resolve("placement.xml");
        try {
            try (OutputStream stream = Files.newOutputStream(temp)) {
                javax.xml.transform.Transformer transformer = TransformerFactory.newInstance().newTransformer();
                transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
                transformer.setOutputProperty(OutputKeys.INDENT, "yes");
                transformer.transform(new DOMSource(doc), new StreamResult(stream));
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * {@.ja
     * 配置 XML の名前空間を使って子要素を追加します。
     * }
     *
     * @param parent 子要素の取得元となる親要素
     * @param name 対象を識別する名前
     * @return 生成または取得した Element オブジェクト
     */
    private static Element add(Element parent, String name) {
        Element child = parent.getOwnerDocument().createElementNS(NAMESPACE, "plc:" + name);
        parent.appendChild(child);
        return child;
    }

    /**
     * {@.ja
     * 名前と値の組を配置 XML の属性に設定します。
     * }
     *
     * @param element 処理対象の XML 要素
     * @param pairs 処理対象の組み合わせ
     */
    private static void attributes(Element element, Object... pairs) {
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                element.setAttributeNS(NAMESPACE, "plc:" + pairs[i], pairs[i + 1].toString());
            }
        }
    }

    /**
     * {@.ja
     * ファイル名の構成要素に使用できる文字へ置き換えます。
     * }
     *
     * @param name 対象を識別する名前
     * @return 生成または取得した文字列
     */
    private static String safeName(String name) {
        String safe = name.replaceAll("[^A-Za-z0-9_.-]", "_");
        return safe.isEmpty() || ".".equals(safe) || "..".equals(safe) ? "_" + safe : safe;
    }

    /**
     * {@.ja
     * サンプル数で加重した平均値を求める SQL 式を組み立てます。
     * }
     *
     * @param column 読み取り対象の列
     * @return 生成または取得した文字列
     */
    private static String weighted(String column) {
        return "SUM(" + column + "*samples)/SUM(CASE WHEN " + column + " IS NOT NULL THEN samples END)";
    }

    /**
     * {@.ja
     * ポート計測 JSON の値を数値として取得する SQL 式を組み立てます。
     * }
     *
     * @param key 設定またはデータを検索するキー
     * @return 生成または取得した文字列
     */
    private static String portNumber(String key) {
        return "CASE WHEN port.type='object' THEN COALESCE(json_extract(port.value,'$." + key + "'),0) ELSE 0 END";
    }

    /**
     * {@.ja
     * SQL NULL を保持して結果行から数値を取得します。
     * }
     *
     * @param row 読み取りまたは書き込み対象の行
     * @param column 読み取り対象の列
     * @return 取得または計算した値
     * @throws SQLException データベースの操作に失敗した場合
     */
    private static Double number(ResultSet row, int column) throws SQLException {
        double value = row.getDouble(column);
        return row.wasNull() || !Double.isFinite(value) ? null : value;
    }

    /**
     * {@.ja
     * 欠損を保持しながら指定した小数桁数に丸めます。
     * }
     *
     * @param value 設定、転送または変換の対象となる値
     * @param digits 表示する小数桁数
     * @return 取得または計算した値
     */
    private static Double round(Double value, int digits) {
        if (value == null) {
            return null;
        }
        double scale = Math.pow(10, digits);
        return Math.round(value * scale) / scale;
    }

    /**
     * {@.ja
     * 配置 XML 出力に使用する RTC 型ごとの集計行を保持します。
     * }
     */
    private static final class Group {
        final String language;
        final String type;
        final String impl;
        final double timestamp;
        final long runs;
        final long samples;
        final Double interval;
        final Double baseline;
        final Double cpuAverage;
        final Double cpuMax;
        final Double cpuP95;
        final Double memoryAverage;
        final Double memoryMax;

        /**
         * {@.ja
         * SQLite の結果行から RTC 型ごとの集計値を取得します。
         * }
         *
         * @param row 読み取りまたは書き込み対象の行
         * @throws SQLException データベースの操作に失敗した場合
         */
        Group(ResultSet row) throws SQLException {
            language = row.getString(1);
            type = row.getString(2);
            impl = row.getString(3);
            timestamp = row.getDouble(4);
            runs = row.getLong(5);
            samples = row.getLong(6);
            interval = number(row, 7);
            baseline = number(row, 8);
            cpuAverage = number(row, 9);
            cpuMax = number(row, 10);
            cpuP95 = number(row, 11);
            memoryAverage = number(row, 12);
            memoryMax = number(row, 13);
        }
    }
}
