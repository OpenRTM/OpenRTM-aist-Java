package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.omg.CORBA.SystemException;

import RTC.PortService;
import RTC.ReturnCode_t;
import RTC.RTObject;
import _SDOPackage.NVListHolder;
import jp.go.aist.rtm.RTC.bridge.TopicPortTransport;
import jp.go.aist.rtm.RTC.util.CORBA_RTCUtil;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.Properties;

/** Connects data ports on RTCs created by one placement plan. */
final class RtcPlacementLink {
    private static final String CONFIG = "snmp.placement.connections";
    private static final List<String> SETTINGS = Arrays.asList("from", "to", "dataflow_type", "interface_type",
            "subscription_type", "publisher.push_rate", "publisher.push_policy", "publisher.skip_count",
            "buffer.length", "inport.buffer.length", "outport.buffer.length",
            "topic.name", "topic.depth", "topic.domain", "topic.reliability", "topic.durability");

    private final String name;
    private final String[] from;
    private final String[] to;
    private final Properties options;

    /**
     * {@.ja
     * コネクタ名、両端の指定、転送オプションを保持します。
     * }
     *
     * @param name 対象を識別する名前
     * @param from 変更または接続の起点
     * @param to 変更または接続の終点
     * @param options 処理に適用するオプション
     */
    private RtcPlacementLink(String name, String[] from, String[] to, Properties options) {
        this.name = name;
        this.from = from;
        this.to = to;
        this.options = options;
    }

    /**
     * {@.ja
     * 配置設定から接続を読み取り、対象 RTC と接続オプションを検証します。
     * }
     *
     * @param config 処理に使用する設定
     * @param assignments RTC の配置割り当て
     * @return 処理結果を格納したコレクション
     */
    static List<RtcPlacementLink> read(Properties config, List<RtcPlacementPlanner.Assignment> assignments) {
        List<RtcPlacementLink> links = new ArrayList<>();
        String names = config.getProperty(CONFIG).trim();
        Map<String, String> managers = new HashMap<>();
        for (RtcPlacementPlanner.Assignment assignment : assignments) {
            managers.put(assignment.instance, assignment.manager);
        }
        Set<String> identifiers = new HashSet<>();
        Set<String> pairs = new HashSet<>();
        for (String entry : names.isEmpty() ? new String[0] : names.split(",", -1)) {
            String name = entry.trim();
            if (!name.matches("[A-Za-z0-9_-]+") || !identifiers.add(name)) {
                throw new IllegalArgumentException("Invalid or duplicate connection name: " + name);
            }
            String prefix = CONFIG + "." + name + ".";
            Properties options = options(config, prefix);
            String backend = options.getProperty("dataport.interface_type");
            boolean isTopic = TopicPortTransport.isTopicTransport(backend);
            String[] from = endpoint(config, prefix + "from", managers.keySet(), isTopic);
            String[] to = endpoint(config, prefix + "to", managers.keySet(), isTopic);
            if (isTopic && (from == null) == (to == null)) {
                throw new IllegalArgumentException(prefix + "must specify only from (publish) or to (subscribe)");
            }
            String pair = (from == null ? "" : String.join("/", from)) + "," + (to == null ? "" : String.join("/", to))
                    + (isTopic ? "," + backend + "," + options.getProperty("dataport.topic.name") : "");
            if (!pairs.add(pair)) {
                throw new IllegalArgumentException("Duplicate placement connection: " + name);
            }
            if ("direct".equals(backend)
                    && !managers.get(from[0]).equals(managers.get(to[0]))) {
                throw new IllegalArgumentException(prefix + "interface_type direct requires the same manager");
            }
            links.add(new RtcPlacementLink(name, from, to, options));
        }
        for (String key : config.propertyNames()) {
            if (!key.startsWith(CONFIG + ".")) {
                continue;
            }
            String[] setting = key.substring(CONFIG.length() + 1).split("\\.", 2);
            if (setting.length != 2 || !identifiers.contains(setting[0]) || !SETTINGS.contains(setting[1])) {
                throw new IllegalArgumentException("Unknown placement connection setting: " + key);
            }
        }
        return links;
    }

    /**
     * {@.ja
     * 配置設定の転送方式と QoS をコネクタのプロパティに変換します。
     * }
     *
     * @param config 処理に使用する設定
     * @param prefix 照合に使う接頭辞
     * @return 生成または取得した Properties オブジェクト
     */
    private static Properties options(Properties config, String prefix) {
        String flow = config.getProperty(prefix + "dataflow_type", "push").trim().toLowerCase(Locale.ROOT);
        String subscription = config.getProperty(prefix + "subscription_type").trim().toLowerCase(Locale.ROOT);
        String pushRate = config.getProperty(prefix + "publisher.push_rate").trim();
        if (!"push".equals(flow) && !"pull".equals(flow)) {
            throw new IllegalArgumentException(prefix + "dataflow_type must be push or pull");
        }
        if (!subscription.isEmpty() && (!"push".equals(flow)
                || !("flush".equals(subscription) || "new".equals(subscription) || "periodic".equals(subscription)))) {
            throw new IllegalArgumentException(prefix + "subscription_type must be flush, new or periodic for push");
        }
        Properties options = new Properties();
        options.setProperty("dataport.dataflow_type", flow);
        String interfaceType = config.getProperty(prefix + "interface_type", "corba_cdr").trim();
        if (!interfaceType.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException(prefix + "interface_type must be a single interface name");
        }
        options.setProperty("dataport.interface_type", interfaceType);
        if (!subscription.isEmpty()) {
            options.setProperty("dataport.subscription_type", subscription);
        }
        String rateKey = prefix + "publisher.push_rate";
        if ("periodic".equals(subscription)) {
            double rate;
            try {
                rate = Double.parseDouble(pushRate);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(rateKey + " must be a positive rate in Hz", e);
            }
            if (!Double.isFinite(rate) || rate <= 0) {
                throw new IllegalArgumentException(rateKey + " must be a positive rate in Hz");
            }
            options.setProperty("dataport.publisher.push_rate", Double.toString(rate));
        } else if (!pushRate.isEmpty()) {
            throw new IllegalArgumentException(rateKey + " requires periodic subscription");
        }
        String policy = config.getProperty(prefix + "publisher.push_policy").trim().toLowerCase(Locale.ROOT);
        if (!policy.isEmpty()) {
            if (!("new".equals(subscription) || "periodic".equals(subscription))
                    || !Arrays.asList("all", "fifo", "skip", "new").contains(policy)) {
                throw new IllegalArgumentException(prefix
                        + "publisher.push_policy requires new or periodic and must be all, fifo, skip or new");
            }
            options.setProperty("dataport.publisher.push_policy", policy);
        }
        String skip = config.getProperty(prefix + "publisher.skip_count").trim();
        if ("skip".equals(policy)) {
            options.setProperty("dataport.publisher.skip_count",
                    Integer.toString(integerOption(skip, prefix + "publisher.skip_count", 0)));
        } else if (!skip.isEmpty()) {
            throw new IllegalArgumentException(prefix + "publisher.skip_count requires the skip policy");
        }
        for (String key : Arrays.asList("buffer.length", "inport.buffer.length", "outport.buffer.length")) {
            String value = config.getProperty(prefix + key).trim();
            if (!value.isEmpty()) {
                options.setProperty("dataport." + key, Integer.toString(integerOption(value, prefix + key, 1)));
            }
        }
        boolean topic = TopicPortTransport.isTopicTransport(interfaceType);
        if (topic && (!"push".equals(flow) || config.getProperty(prefix + "topic.name").trim().isEmpty())) {
            throw new IllegalArgumentException(prefix + "topic transport requires push and topic.name");
        }
        for (String key : Arrays.asList("topic.name", "topic.depth", "topic.domain", "topic.reliability",
                "topic.durability")) {
            String value = config.getProperty(prefix + key).trim();
            if (!value.isEmpty()) {
                if (!topic) {
                    throw new IllegalArgumentException(prefix + key + " requires ros1, ros2, dds or opendds");
                }
                options.setProperty("dataport." + key, value);
            }
        }
        if (topic) {
            try {
                TopicPortTransport.validateOptions(interfaceType, options);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(prefix + e.getMessage(), e);
            }
        }
        return options;
    }

    /**
     * {@.ja
     * 接続用の整数オプションを読み取り、下限を検証します。
     * }
     *
     * @param value 設定、転送または変換の対象となる値
     * @param key 設定またはデータを検索するキー
     * @param minimum 許容する最小値
     * @return 取得または計算した値
     */
    private static int integerOption(String value, String key, int minimum) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed >= minimum) {
                return parsed;
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be an integer >= " + minimum, e);
        }
        throw new IllegalArgumentException(key + " must be an integer >= " + minimum);
    }

    /**
     * {@.ja
     * 設定値から RTC 名とポート名を取り出して検証します。
     * }
     *
     * @param config 処理に使用する設定
     * @param key 設定またはデータを検索するキー
     * @param instances 対象インスタンスの一覧
     * @param optional 対象の省略を許可するかどうか
     * @return 生成または取得した String[] オブジェクト
     */
    private static String[] endpoint(Properties config, String key, Set<String> instances, boolean optional) {
        String value = config.getProperty(key).trim();
        if (optional && value.isEmpty()) {
            return null;
        }
        String[] parts = value.split("/", -1);
        if (parts.length != 2 || !instances.contains(parts[0]) || !parts[1].matches("[^/,\\p{Cntrl}]+")) {
            throw new IllegalArgumentException(key + " must specify a planned RTC and a port (instance/port)");
        }
        return parts;
    }

    /**
     * {@.ja
     * すべてのポートを解決してから、指定順で計画内の接続を確立します。
     * }
     *
     * @param links 対象の RTC 間接続一覧
     * @param components 対象 RTC の一覧
     * @param created 新たに生成した RTC またはその一覧
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static void connect(List<RtcPlacementLink> links, Map<String, RTObject> components, List<String> created)
            throws IOException {
        List<PortService[]> ports = new ArrayList<>(links.size());
        List<String> connected = new ArrayList<>();
        for (RtcPlacementLink link : links) {
            try {
                ports.add(new PortService[]{
                    link.from == null ? null : resolve(components.get(link.from[0]), link.from, "DataOutPort"),
                    link.to == null ? null : resolve(components.get(link.to[0]), link.to, "DataInPort")
                });
            } catch (IOException | SystemException e) {
                throw failure(link.name, created, connected, "could not resolve data ports", e);
            }
        }
        for (int i = 0; i < links.size(); ++i) {
            RtcPlacementLink link = links.get(i);
            String name = link.name;
            PortService[] pair = ports.get(i);
            ReturnCode_t result;
            try {
                String backend = link.options.getProperty("dataport.interface_type");
                result = TopicPortTransport.isTopicTransport(backend)
                        ? TopicPortTransport.connect(pair[0] == null ? pair[1] : pair[0], name, backend, link.options)
                        : CORBA_RTCUtil.connect(name, link.options, pair[0], pair[1]);
            } catch (SystemException e) {
                throw failure(name, created, connected, "CORBA call failed; connection result is unknown", e);
            }
            if (result != ReturnCode_t.RTC_OK) {
                throw failure(name, created, connected, "port returned " + result, null);
            }
            connected.add(name);
        }
    }

    /**
     * {@.ja
     * RTC のポートを照会し、指定の入出力方向か確認します。
     * }
     *
     * @param rtc 対象 RTC
     * @param endpoint 接続先エンドポイント
     * @param type 対象を識別する型または種別
     * @return 生成または取得した PortService オブジェクト
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static PortService resolve(RTObject rtc, String[] endpoint, String type) throws IOException {
        String name = String.join(".", endpoint);
        PortService port = CORBA_RTCUtil.get_port_by_name(rtc, name);
        if (port == null || !type.equals(NVUtil.toString(new NVListHolder(port.get_port_profile().properties),
                "port.port_type"))) {
            throw new IOException(name + " must be a " + type);
        }
        return port;
    }

    /**
     * {@.ja
     * 失敗箇所・生成済み RTC・接続済みコネクタを示す例外を作ります。
     * }
     *
     * @param name 対象を識別する名前
     * @param created 新たに生成した RTC またはその一覧
     * @param connected 接続状態
     * @param reason 処理結果や判断の理由
     * @param cause 原因となった例外
     * @return 生成または取得した IOException オブジェクト
     */
    private static IOException failure(String name, List<String> created, List<String> connected, String reason,
                                       Exception cause) {
        String detail = cause instanceof IOException ? ": " + cause.getMessage() : "";
        return new IOException("Connection " + name + ": " + reason + detail + ". RTCs created: "
                + String.join(", ", created) + ". Connections confirmed: "
                + (connected.isEmpty() ? "none" : String.join(", ", connected)), cause);
    }
}
