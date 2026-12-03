package jp.go.aist.rtm.RTC.snmp;

import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import jp.go.aist.rtm.RTC.util.Properties;

/** Polls configured SNMP agents for host metrics. */
public final class SNMPManager implements AutoCloseable {
    private static final String SYS_NAME = SnmpV2Client.NAME_OID;
    private static final int MAX_PENDING_TRAPS = 256;
    private static final String UPTIME = "1.3.6.1.2.1.1.3.0";
    private static final String MEM_TOTAL = "1.3.6.1.4.1.2021.4.5.0";
    private static final String MEM_AVAILABLE = "1.3.6.1.4.1.2021.4.6.0";
    private static final String CPU_PREFIX = "1.3.6.1.4.1.2021.11.";
    private static final int CPU_COUNTERS = 7;
    private static final List<String> OIDS = metricsOids();

    private final Set<String> targets;
    private final Set<String> discovered = new LinkedHashSet<>();
    private final Deque<Trap> traps = new ArrayDeque<>();
    private final boolean trapDiscovery;
    private final SnmpDiscovery activeDiscovery;
    private final int trapPort;
    private final int maxDiscovered;
    private final String trapAddress;
    private final String managerName;
    private SnmpTrapListener trapListener;
    private boolean closed;
    private final int port;
    private final long intervalMillis;
    private final SnmpV2Client client;
    private final Map<String, PreviousCpu> previousCpu = new LinkedHashMap<>();

    /**
     * {@.ja
     * 設定から監視先、ポーリング周期、トラップ受信を初期化します。
     * }
     *
     * @param config 処理に使用する設定
     */
    public SNMPManager(Properties config) {
        Set<String> hosts = new LinkedHashSet<>();
        for (String entry : config.getProperty("snmp.targets").split(",")) {
            String host = entry.trim();
            if (!host.isEmpty()) {
                hosts.add(host);
            }
        }
        String discoveryMode = config.getProperty("snmp.discovery_mode", "manual").trim();
        trapDiscovery = "trap".equalsIgnoreCase(discoveryMode);
        activeDiscovery = "sysname".equalsIgnoreCase(discoveryMode) ? new SnmpDiscovery(config) : null;
        if (!trapDiscovery && activeDiscovery == null && !"manual".equalsIgnoreCase(discoveryMode)) {
            throw new IllegalArgumentException("snmp.discovery_mode must be manual, trap or sysname");
        }
        if (hosts.isEmpty() && !trapDiscovery && activeDiscovery == null) {
            throw new IllegalArgumentException("snmp.targets must list at least one host");
        }
        targets = hosts;
        port = parsePort(config, "snmp.port", "161");
        trapPort = trapDiscovery ? parsePort(config, "snmp.trap_port", "162") : 0;
        maxDiscovered = trapDiscovery || activeDiscovery != null
                ? Integer.parseInt(config.getProperty("snmp.discovery.max_targets", "256").trim()) : 0;
        if ((trapDiscovery || activeDiscovery != null) && maxDiscovered < 1) {
            throw new IllegalArgumentException("snmp.discovery.max_targets must be positive");
        }
        trapAddress = config.getProperty("snmp.trap_address", config.getProperty("snmp.own_ip")).trim();
        managerName = config.getProperty("manager.instance_name", "openrtm-java").trim();
        intervalMillis = millis(config, "snmp.get_interval", "3");
        client = new SnmpV2Client(config.getProperty("snmp.community", "public"),
                millis(config, "snmp.timeout", "1"));
    }

    /** Samples all configured targets once. A failed target does not interrupt the others. */
    public synchronized List<Sample> poll() {
        Set<String> hosts = new LinkedHashSet<>(targets);
        synchronized (discovered) {
            hosts.addAll(discovered);
        }
        if (activeDiscovery != null) {
            List<String> found = activeDiscovery.discoverIfDue(client, port, hosts,
                    maxDiscovered - (hosts.size() - targets.size()));
            synchronized (discovered) {
                discovered.addAll(found);
            }
            hosts.addAll(found);
        }
        List<Sample> results = new ArrayList<>(hosts.size());
        for (String host : hosts) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            results.add(pollHost(host));
        }
        return Collections.unmodifiableList(results);
    }

    /** Starts the optional SNMPv2c UDP listener. */
    public synchronized void startTrapListener() throws IOException {
        if (closed) {
            throw new IllegalStateException("SNMP Manager is closed");
        }
        if (trapDiscovery && trapListener == null) {
            InetSocketAddress address = trapAddress.isEmpty() ? new InetSocketAddress(trapPort)
                    : new InetSocketAddress(InetAddress.getByName(trapAddress), trapPort);
            trapListener = new SnmpTrapListener(address, client, managerName, this::registerTrap);
        }
    }

    /**
     * {@.ja
     * 受信したトラップを処理待ちキューへ追加します。
     * }
     *
     * @param trap 処理対象の SNMP トラップ
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    private boolean registerTrap(Trap trap) {
        boolean register = "Register Device".equals(trap.message);
        boolean accepted = false;
        if ((register || "Register Device Reply".equals(trap.message))
                && trap.device != null && !trap.device.trim().isEmpty()) {
            synchronized (discovered) {
                accepted = targets.contains(trap.source) || discovered.contains(trap.source);
                if (!accepted && discovered.size() < maxDiscovered) {
                    discovered.add(trap.source);
                    accepted = true;
                }
            }
        }
        synchronized (traps) {
            if (traps.size() == MAX_PENDING_TRAPS) {
                traps.removeFirst();
            }
            traps.addLast(trap);
        }
        return register && accepted;
    }

    /**
     * {@.ja
     * 保留中のトラップを取り出します。
     * }
     *
     * @return 処理結果を格納したコレクション
     */
    public List<Trap> drainTraps() {
        synchronized (traps) {
            List<Trap> result = new ArrayList<>(traps);
            traps.clear();
            return Collections.unmodifiableList(result);
        }
    }

    /**
     * {@.ja
     * トラップ受信と監視用のリソースを解放します。
     * }
     */
    @Override
    public synchronized void close() {
        closed = true;
        if (trapListener != null) {
            trapListener.close();
            trapListener = null;
        }
    }

    /**
     * {@.ja
     * 受信元と通知の内容を保持する SNMP トラップです。
     * }
     */
    public static final class Trap {
        public final Instant timestamp = Instant.now();
        public final String source;
        public final String notificationOid;
        public final String message;
        public final String device;

        /**
         * {@.ja
         * 送信元と通知データからトラップを生成します。
         * }
         *
         * @param source 処理対象データの取得元
         * @param payload メッセージまたは通知の内容
         */
        Trap(String source, SnmpV2Client.TrapPayload payload) {
            this.source = source;
            notificationOid = payload.notificationOid;
            message = payload.message;
            device = payload.device;
        }

        /**
         * {@.ja
         * トラップをログ用の文字列に整形します。
         * }
         *
         * @return 生成または取得した文字列
         */
        private String logLine() {
            return String.join("\t", timestamp.toString(), "trap", source, notificationOid,
                    Sample.cell(message), Sample.cell(device));
        }
    }

    /**
     * {@.ja
     * 指定ホストから SNMP メトリクスを取得します。
     * }
     *
     * @param host 対象ホスト
     * @return 生成または取得した Sample オブジェクト
     */
    private Sample pollHost(String host) {
        InetSocketAddress endpoint = new InetSocketAddress(host, port);
        if (endpoint.isUnresolved()) {
            return failed(host, null, "Could not resolve target");
        }
        String ip = endpoint.getAddress().getHostAddress();
        long start = System.nanoTime();
        try {
            Map<String, Object> values = client.get(endpoint, OIDS);
            double latencyMs = (System.nanoTime() - start) / 1_000_000.0;
            Object name = values.get(SYS_NAME);
            Long uptime = counter(values.get(UPTIME));
            Long total = counter(values.get(MEM_TOTAL));
            Long available = counter(values.get(MEM_AVAILABLE));
            Double memory = total != null && total > 0 && available != null && available <= total
                    ? 100.0 * (total - available) / total : null;
            return new Sample(host, ip, name instanceof String ? (String) name : null, uptime,
                    cpuPercent(host, uptime, values), memory, memory == null ? null : available / 1024.0,
                    latencyMs, null);
        } catch (IOException | RuntimeException e) {
            return failed(host, ip, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /**
     * {@.ja
     * ポーリング失敗を記録するサンプルを生成します。
     * }
     *
     * @param host 対象ホスト
     * @param ip 対象の IP アドレス
     * @param error エラーの内容
     * @return 生成または取得した Sample オブジェクト
     */
    private Sample failed(String host, String ip, String error) {
        previousCpu.remove(host);
        return new Sample(host, ip, null, null, null, null, null, null, error);
    }

    /**
     * {@.ja
     * 前回値と今回値の CPU カウンタの差から使用率を計算します。
     * }
     *
     * @param host 対象ホスト
     * @param uptime 対象の稼働時間
     * @param values 設定、転送または変換の対象となる値の一覧
     * @return 取得または計算した値
     */
    private Double cpuPercent(String host, Long uptime, Map<String, Object> values) {
        long[] counters = new long[CPU_COUNTERS];
        for (int i = 0; i < counters.length; ++i) {
            Long value = counter(values.get(cpuOid(i)));
            if (value == null || value > 0xffffffffL) {
                previousCpu.remove(host);
                return null;
            }
            counters[i] = value;
        }

        PreviousCpu previous = previousCpu.put(host, new PreviousCpu(uptime, counters));
        if (previous == null || (uptime != null && previous.uptime != null && uptime < previous.uptime)) {
            return null;
        }

        long total = 0;
        long idle = 0;
        for (int i = 0; i < counters.length; ++i) {
            long delta = counters[i] - previous.counters[i];
            if (delta < 0) {
                // Keep a fresh baseline after a counter reset or rollover.
                return null;
            }
            total += delta;
            if (i == 3 || i == 4) {
                idle += delta;
            }
        }
        return total == 0 ? null : 100.0 * (total - idle) / total;
    }

    /**
     * {@.ja
     * SNMP の CPU カウンタを数値として取得します。
     * }
     *
     * @param value 設定、転送または変換の対象となる値
     * @return 取得または計算した値
     */
    private static Long counter(Object value) {
        if (!(value instanceof BigInteger)) {
            return null;
        }
        BigInteger number = (BigInteger) value;
        return number.signum() < 0 || number.bitLength() > 63 ? null : number.longValue();
    }

    /**
     * {@.ja
     * 監視対象の OID 一覧を生成します。
     * }
     *
     * @return 処理結果を格納したコレクション
     */
    private static List<String> metricsOids() {
        List<String> oids = new ArrayList<>(Arrays.asList(SYS_NAME, UPTIME, MEM_TOTAL, MEM_AVAILABLE));
        for (int i = 0; i < CPU_COUNTERS; ++i) {
            oids.add(cpuOid(i));
        }
        return Collections.unmodifiableList(oids);
    }

    /**
     * {@.ja
     * 指定インデックスに対応する CPU カウンタの OID を生成します。
     * }
     *
     * @param index 対象要素のインデックス
     * @return 生成または取得した文字列
     */
    private static String cpuOid(int index) {
        return CPU_PREFIX + (50 + index) + ".0";
    }

    /**
     * {@.ja
     * 設定から SNMP ポートを読み取ります。
     * }
     *
     * @param config 処理に使用する設定
     * @param key 設定またはデータを検索するキー
     * @param fallback 設定値を取得できない場合に使う既定値
     * @return 取得または計算した値
     */
    private static int parsePort(Properties config, String key, String fallback) {
        int value = Integer.parseInt(config.getProperty(key, fallback).trim());
        if (value < 1 || value > 65535) {
            throw new IllegalArgumentException(key + " must be between 1 and 65535");
        }
        return value;
    }

    /**
     * {@.ja
     * 設定から時間をミリ秒単位で読み取ります。
     * }
     *
     * @param config 処理に使用する設定
     * @param key 設定またはデータを検索するキー
     * @param fallback 設定値を取得できない場合に使う既定値
     * @return 取得または計算した値
     */
    private static int millis(Properties config, String key, String fallback) {
        double value = Double.parseDouble(config.getProperty(key, fallback).trim()) * 1000;
        if (!Double.isFinite(value) || value < 1 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " is outside the supported time range");
        }
        return (int) Math.round(value);
    }

    /**
     * {@.ja
     * 前回取得した稼働時間と CPU カウンタを保持します。
     * }
     */
    private static final class PreviousCpu {
        final Long uptime;
        final long[] counters;

        /**
         * {@.ja
         * 比較に使う前回のカウンタ値を保持します。
         * }
         *
         * @param uptime 対象の稼働時間
         * @param counters 取得したカウンタ値
         */
        PreviousCpu(Long uptime, long[] counters) {
            this.uptime = uptime;
            this.counters = counters;
        }
    }

    /**
     * {@.ja
     * ホストの監視メトリクスまたは取得エラーを保持します。
     * }
     */
    public static final class Sample {
        public final Instant timestamp = Instant.now();
        public final String target;
        public final String ip;
        public final String sysName;
        public final Long uptimeCentiseconds;
        public final Double cpuPercent;
        public final Double memoryPercent;
        public final Double availableMemoryMiB;
        public final Double latencyMillis;
        public final String error;

        /**
         * {@.ja
         * 指定した監視結果を保持するサンプルを生成します。
         * }
         *
         * @param target 処理対象
         * @param ip 対象の IP アドレス
         * @param sysName SNMP エージェントが報告したシステム名
         * @param uptimeCentiseconds 対象の稼働時間（百分の一秒）
         * @param cpuPercent CPU 使用率
         * @param memoryPercent メモリー使用率
         * @param availableMemoryMiB 利用可能なメモリー量（MiB）
         * @param latencyMillis 取得に要した時間（ミリ秒）
         * @param error エラーの内容
         */
        private Sample(String target, String ip, String sysName, Long uptimeCentiseconds, Double cpuPercent,
                       Double memoryPercent, Double availableMemoryMiB, Double latencyMillis, String error) {
            this.target = target;
            this.ip = ip;
            this.sysName = sysName;
            this.uptimeCentiseconds = uptimeCentiseconds;
            this.cpuPercent = cpuPercent;
            this.memoryPercent = memoryPercent;
            this.availableMemoryMiB = availableMemoryMiB;
            this.latencyMillis = latencyMillis;
            this.error = error;
        }

        /**
         * {@.ja
         * 監視結果をタブ区切りの行に整形します。
         * }
         *
         * @return 生成または取得した文字列
         */
        private String tsv() {
            return String.join("\t", timestamp.toString(), cell(target), cell(sysName),
                    uptimeCentiseconds == null ? "" : uptimeCentiseconds.toString(),
                    format(cpuPercent), format(memoryPercent), format(latencyMillis), cell(error));
        }

        /**
         * {@.ja
         * タブ区切りで安全に出力できるようにセルの文字列を整形します。
         * }
         *
         * @param value 設定、転送または変換の対象となる値
         * @return 生成または取得した文字列
         */
        private static String cell(String value) {
            return value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ");
        }

        /**
         * {@.ja
         * 監視値を表示用の文字列に変換します。
         * }
         *
         * @param value 設定、転送または変換の対象となる値
         * @return 生成または取得した文字列
         */
        private static String format(Double value) {
            return value == null ? "" : String.format(Locale.ROOT, "%.3f", value);
        }
    }

    /**
     * {@.ja
     * コマンドラインから SNMP 監視を実行します。
     * }
     *
     * @param args コマンドライン引数
     */
    public static void main(String[] args) {
        try {
            Path path = Paths.get("rtc.conf");
            boolean once = false;
            for (int i = 0; i < args.length; ++i) {
                if ("--once".equals(args[i])) {
                    once = true;
                } else if ("-f".equals(args[i]) && i + 1 < args.length) {
                    path = Paths.get(args[++i]);
                } else {
                    throw new IllegalArgumentException("Usage: SNMPManager [-f rtc.conf] [--once]");
                }
            }
            Properties config = new Properties();
            try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                config.load(reader);
            }
            try (SNMPManager manager = new SNMPManager(config);
                 MonitoringStore store = MonitoringStore.open(config)) {
                manager.startTrapListener();
                System.out.println("timestamp\ttarget\tsys_name\tuptime_centiseconds\tcpu_pct\tmemory_pct\tlatency_ms\terror");
                do {
                    List<Sample> samples = manager.poll();
                    List<Trap> traps = manager.drainTraps();
                    if (store != null) {
                        store.save(samples, traps);
                    }
                    for (Sample sample : samples) {
                        System.out.println(sample.tsv());
                    }
                    for (Trap trap : traps) {
                        System.err.println(trap.logLine());
                    }
                    if (!once) {
                        Thread.sleep(manager.intervalMillis);
                    }
                } while (!once);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("SNMP Manager: " + e.getMessage());
            System.exit(1);
        }
    }
}
