package jp.go.aist.rtm.RTC.snmp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import jp.go.aist.rtm.RTC.util.Properties;

/** Builds a first-fit allocation plan from measured RTC profiles and target capacities. */
public final class RtcPlacementPlanner {
    private static final String CONFIG = "snmp.placement.";
    private static final String NAMESPACE = "urn:snmpmanager:placement:1";
    private static final double EPSILON = 1e-9;

    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private RtcPlacementPlanner() {
    }

    /**
     * {@.ja
     * 配置先と予約容量を含む 1 件の RTC 割り当てを表します。
     * }
     */
    public static final class Assignment {
        public final String instance;
        public final String type;
        public final String language;
        public final String implementation;
        public final String manager;
        public final double cpuPercent;
        public final double memoryMiB;

        /**
         * {@.ja
         * 計測プロファイルと配置先から割り当て結果を作ります。
         * }
         *
         * @param instance 対象インスタンス
         * @param profile 処理対象のプロファイル
         * @param target 処理対象
         * @param memory メモリーの計測値
         */
        private Assignment(String instance, Profile profile, String target, double memory) {
            this.instance = instance;
            type = profile.type;
            language = profile.language;
            implementation = profile.implementation;
            manager = target;
            cpuPercent = profile.cpu;
            memoryMiB = memory;
        }
    }

    /**
     * Returns a complete allocation, or throws if a requested RTC cannot be placed.
     * Targets with snmp_host configured are sampled before allocating RTCs.
     */
    public static List<Assignment> plan(Properties config) throws IOException {
        return plan(config, null);
    }

    /**
     * {@.ja
     * 配置プロファイルと空き容量に基づいて RTC の配置先を決定します。
     * }
     *
     * @param config 処理に使用する設定
     * @param liveCandidates 稼働中の配置先候補
     * @return 処理結果を格納したコレクション
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static List<Assignment> plan(Properties config, Map<String, String> liveCandidates) throws IOException {
        String environment = config.getProperty(CONFIG + "environment").trim();
        Map<String, Profile> profiles = loadProfiles(config, environment);
        List<Target> targets = new ArrayList<>();
        Set<String> names = liveCandidates == null ? requiredList(config, CONFIG + "targets") : liveCandidates.keySet();
        for (String name : names) {
            targets.add(new Target(config, name, liveCandidates == null ? null : liveCandidates.get(name)));
        }

        Map<String, Request> requests = new LinkedHashMap<>();
        for (String instance : requiredList(config, CONFIG + "rtcs")) {
            String prefix = CONFIG + "rtcs." + instance + ".";
            String type = required(config, prefix + "type");
            String language = config.getProperty(prefix + "language", "Java").trim();
            Profile profile = profiles.get(profileKey(language, type));
            if (profile == null) {
                throw new IllegalArgumentException("No usable placement profile for " + language + "/" + type);
            }
            requests.put(instance, new Request(instance, profile, config.getProperty(prefix + "target").trim()));
        }

        sampleCapacities(config, targets, liveCandidates != null);

        // Reserve capacity for fixed placements before considering movable RTCs.
        List<Request> order = new ArrayList<>(requests.values());
        order.sort(Comparator.comparing(request -> request.fixedTarget.isEmpty()));
        Map<String, Assignment> assignments = new LinkedHashMap<>();
        for (Request request : order) {
            assignments.put(request.instance, assign(request, targets));
        }
        return requests.keySet().stream().map(assignments::get).collect(Collectors.toList());
    }

    /**
     * {@.ja
     * SNMP の CPU とメモリの測定値から配置先の空き容量を更新します。
     * }
     *
     * @param config 処理に使用する設定
     * @param targets 処理対象の一覧
     * @param skipUnavailable 利用できない対象をスキップするかどうか
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void sampleCapacities(Properties config, List<Target> targets, boolean skipUnavailable)
            throws IOException {
        Set<String> hosts = new LinkedHashSet<>();
        for (Target target : targets) {
            if (!target.snmpHost.isEmpty() && !hosts.add(target.snmpHost)) {
                throw new IllegalArgumentException("Duplicate placement SNMP host: " + target.snmpHost);
            }
        }
        if (hosts.isEmpty()) {
            return;
        }
        String intervalKey = CONFIG + "sample_interval_ms";
        int interval = Integer.parseInt(config.getProperty(intervalKey, "1000").trim());
        if (interval <= 0) {
            throw new IllegalArgumentException(intervalKey + " must be positive");
        }
        Map<String, SNMPManager.Sample> samples = new LinkedHashMap<>();
        try (SNMPManager monitor = capacityMonitor(config, hosts)) {
            monitor.poll();
            Thread.sleep(interval);
            for (SNMPManager.Sample sample : monitor.poll()) {
                samples.put(sample.target, sample);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while sampling placement targets", e);
        }
        Iterator<Target> iterator = targets.iterator();
        while (iterator.hasNext()) {
            Target target = iterator.next();
            if (target.snmpHost.isEmpty()) {
                continue;
            }
            SNMPManager.Sample sample = samples.get(target.snmpHost);
            if (sample == null || sample.error != null || sample.cpuPercent == null
                    || sample.availableMemoryMiB == null) {
                if (skipUnavailable) {
                    iterator.remove();
                    continue;
                }
                String reason = sample != null && sample.error != null ? sample.error
                        : "CPU or available memory measurement missing";
                throw new IOException("Cannot measure capacity for " + target.name
                        + " (" + target.snmpHost + "): " + reason);
            }
            target.cpuFree = (100.0 - sample.cpuPercent) * target.cpuCores;
            target.memoryFree = sample.availableMemoryMiB;
        }
    }

    /**
     * {@.ja
     * 配置先のポーリングに使用する SNMP マネージャーを作成します。
     * }
     *
     * @param config 処理に使用する設定
     * @param hosts 対象ホストの一覧
     * @return 生成または取得した SNMPManager オブジェクト
     */
    static SNMPManager capacityMonitor(Properties config, Set<String> hosts) {
        Properties polling = new Properties();
        polling.setProperty("snmp.targets", String.join(",", hosts));
        for (String setting : new String[]{"port", "community", "timeout"}) {
            String key = "snmp." + setting;
            String value = config.getProperty(key, null);
            if (value != null) {
                polling.setProperty(key, value);
            }
        }
        return new SNMPManager(polling);
    }

    /**
     * {@.ja
     * 必要な空き容量を持つ配置先が見つからなかったことを示します。
     * }
     */
    static final class NoCapacity extends IllegalArgumentException {
        /**
         * {@.ja
         * 配置できなかった理由を保持します。
         * }
         *
         * @param message 通知またはエラーのメッセージ
         */
        NoCapacity(String message) {
            super(message);
        }
    }

    /**
     * {@.ja
     * タグ、固定配置、必要容量を満たす最初の候補へ RTC を割り当てます。
     * }
     *
     * @param request 実行する要求
     * @param targets 処理対象の一覧
     * @return 生成または取得した Assignment オブジェクト
     */
    private static Assignment assign(Request request, List<Target> targets) {
        Profile profile = request.profile;
        for (Target target : targets) {
            if ((!request.fixedTarget.isEmpty() && !request.fixedTarget.equals(target.name))
                    || !target.tags.containsAll(profile.tags)
                    || (!target.modules.isEmpty() && !target.modules.contains(profile.type)
                        && !target.modules.contains(profile.language + "/" + profile.type))) {
                continue;
            }
            double memory = profile.memory + (target.runningLanguages.contains(profile.language)
                    ? 0 : profile.overhead);
            if (profile.cpu <= target.cpuFree + EPSILON && memory <= target.memoryFree + EPSILON) {
                target.cpuFree -= profile.cpu;
                target.memoryFree -= memory;
                target.runningLanguages.add(profile.language);
                return new Assignment(request.instance, profile, target.name, memory);
            }
        }
        throw new NoCapacity("No eligible target with enough capacity for " + request.instance
                + " (" + profile.language + "/" + profile.type + ")");
    }

    /**
     * {@.ja
     * 設定されたディレクトリから配置プロファイルを収集します。
     * }
     *
     * @param config 処理に使用する設定
     * @param environment 対象の実行環境
     * @return キーと対応する値のマッピング
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static Map<String, Profile> loadProfiles(Properties config, String environment) throws IOException {
        String roots = config.getProperty(CONFIG + "profile_dir",
                "placement," + config.getProperty("snmp.measure.dir", "measured"));
        Map<String, Profile> profiles = new LinkedHashMap<>();
        DocumentBuilder builder = xmlBuilder();
        for (String entry : split(roots)) {
            Path directory = Paths.get(entry);
            if (!Files.isDirectory(directory)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> paths = Files.walk(directory)) {
                files = paths.filter(Files::isRegularFile)
                        .filter(path -> "placement.xml".equals(path.getFileName().toString()))
                        .sorted().collect(Collectors.toList());
            }
            for (Path path : files) {
                readProfiles(builder, path, environment, profiles);
            }
        }
        return profiles;
    }

    /**
     * {@.ja
     * 外部実体の参照を禁止した配置 XML パーサーを作ります。
     * }
     *
     * @return 生成または取得した DocumentBuilder オブジェクト
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static DocumentBuilder xmlBuilder() throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder;
        } catch (ParserConfigurationException e) {
            throw new IOException("Could not initialize placement XML reader", e);
        }
    }

    /**
     * {@.ja
     * 配置 XML から利用できるプロファイルを読み取り、候補を更新します。
     * }
     *
     * @param builder 結果を組み立てるオブジェクト
     * @param path 対象ファイルのパス
     * @param environment 対象の実行環境
     * @param profiles 処理対象のプロファイル一覧
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void readProfiles(DocumentBuilder builder, Path path, String environment,
                                     Map<String, Profile> profiles) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            Element root = builder.parse(input).getDocumentElement();
            String type = attribute(root, "rtc");
            String language = attribute(root, "language");
            String implementation = attribute(root, "rtcId");
            if (implementation.isEmpty()) {
                implementation = type;
            }
            if (!"RtcPlacement".equals(root.getLocalName()) || type.isEmpty() || language.isEmpty()) {
                return;
            }

            Set<String> tags = new LinkedHashSet<>();
            for (Element tag : elements(root, "Tag")) {
                String name = attribute(tag, "name");
                if (!name.isEmpty()) {
                    tags.add(name);
                }
            }
            boolean measured = "runtime".equals(attribute(root, "origin"));
            for (Element measurement : elements(root, "Measurement")) {
                Element resources = child(measurement, "Resources");
                if (!"ok".equals(attribute(measurement, "status")) || resources == null) {
                    continue;
                }
                String measuredEnvironment = attribute(measurement, "environment");
                if (!measuredEnvironment.isEmpty() && !environment.isEmpty()
                        && !measuredEnvironment.equals(environment)) {
                    continue;
                }

                double cpu = nonnegative(attribute(resources, "cpu"), "cpu");
                double memory = nonnegative(attribute(resources, "memoryMb"), "memoryMb");
                Element memoryElement = child(measurement, "Memory");
                Element uss = memoryElement == null ? null : child(memoryElement, "Uss");
                double overhead = optionalNumber(uss, "baseline");
                Profile candidate = new Profile(type, language, implementation, cpu, memory, overhead, tags,
                        !environment.isEmpty() && environment.equals(measuredEnvironment),
                        measured, optionalNumber(measurement, "samples"));
                String key = profileKey(language, type);
                Profile previous = profiles.get(key);
                if (previous == null || candidate.preferredTo(previous)) {
                    profiles.put(key, candidate);
                }
            }
        } catch (SAXException | IllegalArgumentException e) {
            throw new IOException("Invalid placement profile " + path + ": " + e.getMessage(), e);
        }
    }

    /**
     * {@.ja
     * 配置 XML の直下から指定名の子要素を列挙します。
     * }
     *
     * @param parent 子要素の取得元となる親要素
     * @param name 対象を識別する名前
     * @return 処理結果を格納したコレクション
     */
    private static List<Element> elements(Element parent, String name) {
        NodeList nodes = parent.getElementsByTagNameNS("*", name);
        List<Element> matches = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); ++i) {
            matches.add((Element) nodes.item(i));
        }
        return matches;
    }

    /**
     * {@.ja
     * 配置 XML の直下から指定名の最初の子要素を取得します。
     * }
     *
     * @param parent 子要素の取得元となる親要素
     * @param name 対象を識別する名前
     * @return 生成または取得した Element オブジェクト
     */
    private static Element child(Element parent, String name) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element && name.equals(node.getLocalName())) {
                return (Element) node;
            }
        }
        return null;
    }

    /**
     * {@.ja
     * 配置 XML の名前空間付き属性を取得します。
     * }
     *
     * @param element 処理対象の XML 要素
     * @param name 対象を識別する名前
     * @return 生成または取得した文字列
     */
    private static String attribute(Element element, String name) {
        String value = element.getAttributeNS(NAMESPACE, name);
        return (value.isEmpty() ? element.getAttribute(name) : value).trim();
    }

    /**
     * {@.ja
     * 配置 XML の数値属性を読み取ります。
     * }
     *
     * @param element 処理対象の XML 要素
     * @param name 対象を識別する名前
     * @return 取得または計算した値
     */
    private static double optionalNumber(Element element, String name) {
        String value = element == null ? "" : attribute(element, name);
        return value.isEmpty() ? 0 : nonnegative(value, name);
    }

    /**
     * {@.ja
     * 言語と RTC 型を組み合わせたプロファイル検索キーを作ります。
     * }
     *
     * @param language RTC の実装言語
     * @param type 対象を識別する型または種別
     * @return 生成または取得した文字列
     */
    private static String profileKey(String language, String type) {
        return language + "\u0000" + type;
    }

    /**
     * {@.ja
     * 設定の数値が有限かつ非負であることを確認します。
     * }
     *
     * @param value 設定、転送または変換の対象となる値
     * @param key 設定またはデータを検索するキー
     * @return 取得または計算した値
     */
    private static double nonnegative(String value, String key) {
        double result = Double.parseDouble(value);
        if (!Double.isFinite(result) || result < 0) {
            throw new IllegalArgumentException(key + " must be finite and nonnegative");
        }
        return result;
    }

    /**
     * {@.ja
     * 空欄を許容しない配置設定を読み取ります。
     * }
     *
     * @param config 処理に使用する設定
     * @param key 設定またはデータを検索するキー
     * @return 生成または取得した文字列
     */
    private static String required(Properties config, String key) {
        String value = config.getProperty(key).trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    /**
     * {@.ja
     * 空でないリスト設定を読み取り、順序を保って重複を除きます。
     * }
     *
     * @param config 処理に使用する設定
     * @param key 設定またはデータを検索するキー
     * @return 処理結果を格納したコレクション
     */
    static Set<String> requiredList(Properties config, String key) {
        Set<String> values = split(required(config, key));
        if (values.isEmpty()) {
            throw new IllegalArgumentException(key + " must contain at least one name");
        }
        return values;
    }

    /**
     * {@.ja
     * カンマ区切りの設定を順序付き集合に変換します。
     * }
     *
     * @param values 設定、転送または変換の対象となる値の一覧
     * @return 処理結果を格納したコレクション
     */
    private static Set<String> split(String values) {
        Set<String> result = new LinkedHashSet<>();
        for (String value : values.split(",")) {
            if (!value.trim().isEmpty()) {
                result.add(value.trim());
            }
        }
        return result;
    }

    /**
     * {@.ja
     * インスタンス名、実行プロファイル、固定配置先の要求を保持します。
     * }
     */
    private static final class Request {
        final String instance;
        final Profile profile;
        final String fixedTarget;

        /**
         * {@.ja
         * 1 件の RTC 配置要求を作ります。
         * }
         *
         * @param instance 対象インスタンス
         * @param profile 処理対象のプロファイル
         * @param fixedTarget 配置先として固定する対象
         */
        Request(String instance, Profile profile, String fixedTarget) {
            this.instance = instance;
            this.profile = profile;
            this.fixedTarget = fixedTarget;
        }
    }

    /**
     * {@.ja
     * 配置候補のタグ、対応モジュール、残容量を管理します。
     * }
     */
    private static final class Target {
        final String name;
        final Set<String> tags;
        final Set<String> modules;
        final Set<String> runningLanguages;
        final String snmpHost;
        final int cpuCores;
        double cpuFree;
        double memoryFree;

        /**
         * {@.ja
         * 静的設定または SNMP の監視先で配置候補を初期化します。
         * }
         *
         * @param config 処理に使用する設定
         * @param name 対象を識別する名前
         * @param liveHost 稼働中のホスト
         */
        Target(Properties config, String name, String liveHost) {
            this.name = name;
            String prefix = CONFIG + "targets." + name + ".";
            snmpHost = liveHost == null ? config.getProperty(prefix + "snmp_host").trim() : liveHost;
            if (snmpHost.isEmpty()) {
                cpuFree = nonnegative(required(config, prefix + "cpu_free"), prefix + "cpu_free");
                memoryFree = nonnegative(required(config, prefix + "mem_free_mb"), prefix + "mem_free_mb");
                cpuCores = 0;
            } else {
                cpuCores = Integer.parseInt(required(config, prefix + "cpu_cores"));
                if (cpuCores <= 0 || snmpHost.contains(",")) {
                    throw new IllegalArgumentException(prefix + "cpu_cores must be positive and snmp_host a single host");
                }
            }
            tags = split(config.getProperty(prefix + "tags"));
            modules = split(config.getProperty(prefix + "modules"));
            runningLanguages = split(config.getProperty(prefix + "running_languages"));
        }
    }

    /**
     * {@.ja
     * 配置に使用する RTC の CPU、メモリ、必要タグを保持します。
     * }
     */
    private static final class Profile {
        final String type;
        final String language;
        final String implementation;
        final double cpu;
        final double memory;
        final double overhead;
        final Set<String> tags;
        final boolean exactEnvironment;
        final boolean measured;
        final double samples;

        /**
         * {@.ja
         * XML から読み取った RTC の配置見積もりを保持します。
         * }
         *
         * @param type 対象を識別する型または種別
         * @param language RTC の実装言語
         * @param implementation RTC の実装情報
         * @param cpu CPU に関する計測値
         * @param memory メモリーの計測値
         * @param overhead 計測または実行に伴う追加負荷
         * @param tags 対象に関連付けるタグ一覧
         * @param exactEnvironment 実行環境の完全一致を要求するかどうか
         * @param measured 取得した計測結果
         * @param samples 記録対象の計測サンプル
         */
        Profile(String type, String language, String implementation, double cpu, double memory, double overhead,
                Set<String> tags, boolean exactEnvironment, boolean measured, double samples) {
            this.type = type;
            this.language = language;
            this.implementation = implementation;
            this.cpu = cpu;
            this.memory = memory;
            this.overhead = overhead;
            this.tags = tags;
            this.exactEnvironment = exactEnvironment;
            this.measured = measured;
            this.samples = samples;
        }

        /**
         * {@.ja
         * 実行環境の一致、計測の有無、サンプル数から候補プロファイルを比較します。
         * }
         *
         * @param other 比較または関連付けの相手
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        boolean preferredTo(Profile other) {
            if (exactEnvironment != other.exactEnvironment) {
                return exactEnvironment;
            }
            if (measured != other.measured) {
                return measured;
            }
            return samples > other.samples;
        }
    }

    /**
     * {@.ja
     * 配置のプレビュー、適用、移行または継続監視を実行します。
     * }
     *
     * @param args コマンドライン引数
     */
    public static void main(String[] args) {
        try {
            Path path = Paths.get("rtc.conf");
            boolean apply = false;
            boolean activate = false;
            String moveFrom = null;
            boolean watch = false;
            boolean follow = false;
            for (int i = 0; i < args.length; i++) {
                if ("--apply".equals(args[i])) {
                    apply = true;
                } else if ("--activate".equals(args[i])) {
                    activate = true;
                } else if ("--move-from".equals(args[i]) && i + 1 < args.length) {
                    moveFrom = args[++i];
                } else if ("--watch".equals(args[i])) {
                    watch = true;
                } else if ("--follow".equals(args[i])) {
                    follow = true;
                } else if ("-f".equals(args[i]) && i + 1 < args.length) {
                    path = Paths.get(args[++i]);
                } else {
                    throw new IllegalArgumentException("Usage: RtcPlacementPlanner [-f rtc.conf]"
                            + " [--apply [--activate] | [--apply] --move-from manager/instance [--watch [--follow]]]");
                }
            }
            if (activate && !apply) {
                throw new IllegalArgumentException("--activate requires --apply");
            }
            if (activate && moveFrom != null) {
                throw new IllegalArgumentException("--move-from controls activation and cannot be used with --activate");
            }
            if (watch && moveFrom == null) {
                throw new IllegalArgumentException("--watch requires --move-from");
            }
            if (follow && (!watch || !apply)) {
                throw new IllegalArgumentException("--follow requires --watch and --apply");
            }
            Properties config = new Properties();
            try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                config.load(reader);
            }
            if (follow) {
                RtcPlacementFollow.run(config, moveFrom);
                return;
            }
            List<Assignment> assignments = watch ? RtcPlacementWatch.awaitPlan(config, moveFrom) : plan(config);
            if (moveFrom == null) {
                RtcPlacementDeployment.deploy(config, assignments, apply, activate);
            } else {
                RtcPlacementMigration.moveBatch(config, assignments, moveFrom, apply);
            }
            printPlan(assignments);
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("RTC placement: " + e.getMessage());
            System.exit(1);
        }
    }

    /**
     * {@.ja
     * 配置計画を TSV として標準出力に書き込みます。
     * }
     *
     * @param assignments RTC の配置割り当て
     */
    static void printPlan(List<Assignment> assignments) {
        System.out.println("instance\ttype\tlanguage\tmanager\tcpu_pct\tmemory_mib");
        for (Assignment item : assignments) {
            System.out.println(String.join("\t", clean(item.instance), clean(item.type), clean(item.language),
                    clean(item.manager), Double.toString(item.cpuPercent), Double.toString(item.memoryMiB)));
        }
    }

    /**
     * {@.ja
     * TSV のフィールド内にある制御文字を空白に置き換えます。
     * }
     *
     * @param text 解析または変換の対象となるテキスト
     * @return 生成または取得した文字列
     */
    private static String clean(String text) {
        return text.replaceAll("[\\p{Cntrl}]", " ");
    }
}
