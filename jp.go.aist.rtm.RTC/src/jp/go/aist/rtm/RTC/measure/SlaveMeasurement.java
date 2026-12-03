package jp.go.aist.rtm.RTC.measure;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.omg.CORBA.portable.OutputStream;

import RTC.ReturnCode_t;
import jp.go.aist.rtm.RTC.PostComponentActionListener;
import jp.go.aist.rtm.RTC.PostComponentActionListenerType;
import jp.go.aist.rtm.RTC.PreComponentActionListener;
import jp.go.aist.rtm.RTC.PreComponentActionListenerType;
import jp.go.aist.rtm.RTC.RTObject_impl;
import jp.go.aist.rtm.RTC.connectorListener.ReturnCode;
import jp.go.aist.rtm.RTC.log.Logbuf;
import jp.go.aist.rtm.RTC.port.ConnectorBase;
import jp.go.aist.rtm.RTC.port.ConnectorDataListener;
import jp.go.aist.rtm.RTC.port.ConnectorDataListenerType;
import jp.go.aist.rtm.RTC.port.EncapsOutputStreamExt;
import jp.go.aist.rtm.RTC.port.InPortBase;
import jp.go.aist.rtm.RTC.port.OutPortBase;
import jp.go.aist.rtm.RTC.util.Properties;

/** Writes slave measurement snapshots for the OpenRTM SNMP Manager collector. */
public final class SlaveMeasurement implements AutoCloseable {
    private static final int MAX_SAMPLES = 3600;
    private static final int MAX_RETIRED = 512;

    private final Map<RTObject_impl, ComponentMeasurement> active = new IdentityHashMap<>();
    private final Deque<ComponentMeasurement> retired = new ArrayDeque<>();
    private final ScheduledExecutorService executor;
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final Logbuf log = new Logbuf("SlaveMeasurement");
    private final String name;
    private final long pid;
    private final Path output;
    private final double interval;
    private final long warmupNanos;
    private final long writeIntervalNanos;
    private long lastSample = System.nanoTime();
    private long lastWrite = lastSample;
    private long lastProcessCpu = processCpu();
    private Double processUsage;
    private Double baselineMemory;
    private Double processMemory;
    private boolean closed;
    private long retirementSequence;

    /**
     * {@.ja
     * 計測設定を読み取り、定期サンプリングを開始します。
     * }
     *
     * @param config 処理に使用する設定
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    public SlaveMeasurement(Properties config) throws IOException {
        String process = ManagementFactory.getRuntimeMXBean().getName().split("@", 2)[0];
        pid = Long.parseLong(process);
        name = config.getProperty("manager.instance_name", "manager_" + pid);
        Path directory = Paths.get(config.getProperty("snmp.measure.runtime_dir", "/run/rtm/measure"));
        Files.createDirectories(directory);
        output = directory.resolve(name.replaceAll("[^A-Za-z0-9_.-]", "_") + ".json");
        interval = seconds(config, "interval", "1", false);
        warmupNanos = nanos(seconds(config, "warmup", "3", true));
        writeIntervalNanos = nanos(seconds(config, "write_interval", "5", false));
        baselineMemory = ProcessMemory.readMiB();
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread worker = new Thread(task, "OpenRTM slave measurement");
            worker.setDaemon(true);
            return worker;
        });
        long period = Math.max(1, nanos(interval));
        executor.scheduleWithFixedDelay(this::samplePeriodically, period, period, TimeUnit.NANOSECONDS);
    }

    /**
     * {@.ja
     * 秒単位の設定値が指定範囲内にあることを確認します。
     * }
     *
     * @param config 処理に使用する設定
     * @param key 設定またはデータを検索するキー
     * @param fallback 設定値を取得できない場合に使う既定値
     * @param allowZero ゼロを許可するかどうか
     * @return 取得または計算した値
     */
    private static double seconds(Properties config, String key, String fallback, boolean allowZero) {
        double value = Double.parseDouble(config.getProperty("snmp.measure." + key, fallback));
        if (!Double.isFinite(value) || value < 0 || (!allowZero && value == 0)) {
            throw new IllegalArgumentException("Invalid snmp.measure." + key);
        }
        return value;
    }

    /**
     * {@.ja
     * 秒をナノ秒に変換します。
     * }
     *
     * @param seconds 時間（秒）
     * @return 取得または計算した値
     */
    private static long nanos(double seconds) {
        return (long) (seconds * 1_000_000_000);
    }

    /**
     * {@.ja
     * 現在のスレッドの累積 CPU 時間を取得します。
     * }
     *
     * @return 取得または計算した値
     */
    private long threadCpu() {
        return threads.isCurrentThreadCpuTimeSupported() && threads.isThreadCpuTimeEnabled()
                ? threads.getCurrentThreadCpuTime() : -1;
    }

    /**
     * {@.ja
     * 現在のプロセスの累積 CPU 時間を取得します。
     * }
     *
     * @return 取得または計算した値
     */
    private static long processCpu() {
        java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        return os instanceof com.sun.management.OperatingSystemMXBean
                ? ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuTime() : -1;
    }

    /** Captures process memory immediately before the component factory executes. */
    public synchronized Double memoryBeforeCreation() {
        if (closed) {
            return null;
        }
        Double before = ProcessMemory.readMiB();
        if (before != null && active.isEmpty() && retired.isEmpty()) {
            baselineMemory = before;
        }
        return before;
    }

    /**
     * {@.ja
     * RTC 生成前後のメモリ差を配分の重みとして記録します。
     * }
     *
     * @param component 対象 RTC
     * @param before 処理前の計測値または状態
     */
    public synchronized void recordCreation(RTObject_impl component, Double before) {
        ComponentMeasurement measurement = active.get(component);
        if (measurement != null && before != null) {
            Double after = ProcessMemory.readMiB();
            if (after != null) {
                measurement.memoryIncrement = Math.max(0, after - before);
            }
        }
    }

    /**
     * {@.ja
     * RTC の実行とデータポートの計測を登録します。
     * }
     *
     * @param component 対象 RTC
     */
    public synchronized void register(RTObject_impl component) {
        if (!closed && !active.containsKey(component)) {
            ComponentMeasurement measurement = new ComponentMeasurement(component);
            active.put(component, measurement);
        }
    }

    /**
     * {@.ja
     * RTC の計測を確定し、リスナーを登録解除します。
     * }
     *
     * @param component 対象 RTC
     */
    public synchronized void unregister(RTObject_impl component) {
        ComponentMeasurement measurement = active.get(component);
        if (measurement != null) {
            measurement.detach(component);
            long now = System.nanoTime();
            long elapsed = now - lastSample;
            if (elapsed > 0) {
                measurement.sample(now, elapsed, memoryShare(measurement, memoryWeightTotal()));
            }
            active.remove(component);
            measurement.removed = wallSeconds();
            measurement.retirementKey = measurement.instance + "#" + (++retirementSequence);
            retired.addLast(measurement);
            if (retired.size() > MAX_RETIRED) {
                retired.removeFirst();
            }
        }
    }

    /**
     * {@.ja
     * 定期実行の時点で計測し、必要なスナップショットを更新します。
     * }
     */
    private synchronized void samplePeriodically() {
        if (closed) {
            return;
        }
        long now = System.nanoTime();
        try {
            sample(now);
            if (now - lastWrite >= writeIntervalNanos) {
                writeSnapshot();
                lastWrite = now;
            }
        } catch (IOException | RuntimeException e) {
            log.println(Logbuf.WARN, "Could not collect slave measurements: " + e.getMessage());
        }
    }

    /**
     * {@.ja
     * 経過時間と CPU・メモリの変化を RTC ごとの計測に反映します。
     * }
     *
     * @param now 現在の時刻
     */
    private void sample(long now) {
        long elapsed = now - lastSample;
        if (elapsed <= 0) {
            return;
        }
        processMemory = ProcessMemory.readMiB();
        double memoryWeight = memoryWeightTotal();
        for (Map.Entry<RTObject_impl, ComponentMeasurement> component : active.entrySet()) {
            ComponentMeasurement measurement = component.getValue();
            measurement.attachPorts(component.getKey());
            measurement.sample(now, elapsed, memoryShare(measurement, memoryWeight));
        }
        long cpu = processCpu();
        if (lastProcessCpu >= 0 && cpu >= lastProcessCpu) {
            processUsage = rounded(100.0 * (cpu - lastProcessCpu) / elapsed, 1000);
        }
        lastProcessCpu = cpu;
        lastSample = now;
    }

    /**
     * {@.ja
     * メモリ配分に使用する全 RTC の重みを合計します。
     * }
     *
     * @return 取得または計算した値
     */
    private double memoryWeightTotal() {
        double total = 0;
        for (ComponentMeasurement measurement : active.values()) {
            if (measurement.memoryIncrement == null) {
                return 0;  // Some components were registered outside the factory path.
            }
            total += measurement.memoryIncrement;
        }
        return total;
    }

    /**
     * {@.ja
     * 重みに応じてプロセスのメモリ計測値を RTC に配分します。
     * }
     *
     * @param measurement 記録または集計する計測結果
     * @param totalWeight 集計対象の重みの合計
     * @return 取得または計算した値
     */
    private Double memoryShare(ComponentMeasurement measurement, double totalWeight) {
        if (processMemory == null || baselineMemory == null) {
            return null;
        }
        double growth = Math.max(0, processMemory - baselineMemory);
        return totalWeight > 0 ? growth * measurement.memoryIncrement / totalWeight
                : growth / active.size();
    }

    /**
     * {@.ja
     * 計測結果を JSON のスナップショットとして書き込みます。
     * }
     *
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private void writeSnapshot() throws IOException {
        Map<String, Object> components = new LinkedHashMap<>();
        for (ComponentMeasurement item : retired) {
            components.put(item.retirementKey, item.snapshot());
        }
        for (ComponentMeasurement item : active.values()) {
            components.put(item.instance, item.snapshot());
        }
        if (components.isEmpty()) {
            return;
        }
        Map<String, Object> data = fields("manager", name, "pid", pid, "language", "Java",
                "updated", wallSeconds(), "baseline_uss_mb", roundedMemory(baselineMemory),
                "process", fields("proc_cpu", processUsage, "uss_mb", roundedMemory(processMemory)), "components", components);
        Path temp = Files.createTempFile(output.getParent(), "rtm-measure-", ".tmp");
        try {
            Files.write(temp, SnapshotJson.encode(data).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * {@.ja
     * 定期計測を停止し、最後の計測結果を確定します。
     * }
     */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        executor.shutdown();
        try {
            sample(System.nanoTime());
            writeSnapshot();
        } catch (IOException | RuntimeException e) {
            log.println(Logbuf.WARN, "Could not save final slave measurements: " + e.getMessage());
        } finally {
            active.forEach((component, measurement) -> measurement.detach(component));
            active.clear();
        }
    }

    /**
     * {@.ja
     * 1 台の RTC の実行時間、メモリ、ポート統計を保持します。
     * }
     */
    private final class ComponentMeasurement {
        final String instance;
        final String type;
        final String implementation;
        final double created = wallSeconds();
        long cpuNanos;
        long executions;
        long timedExecutions;
        final Deque<Double> cpuSamples = new ArrayDeque<>();
        final Deque<Double> memorySamples = new ArrayDeque<>();
        Double memoryIncrement;
        final Map<String, PortMeasurement> ports = new LinkedHashMap<>();
        final Map<Object, Runnable> removals = new IdentityHashMap<>();
        final ThreadLocal<Long> begin = new ThreadLocal<>();
        final PreComponentActionListener before = new PreComponentActionListener() {
            /**
             * {@.ja
             * 実行コールバックの前後で CPU 計測を更新します。
             * }
             *
             * @param handle 処理対象を識別するハンドル
             */
            @Override
            public void operator(int handle) {
                begin.set(threadCpu());
            }
        };
        final PostComponentActionListener after = new PostComponentActionListener() {
            /**
             * {@.ja
             * 実行コールバックの前後で CPU 計測を更新します。
             * }
             *
             * @param handle 処理対象を識別するハンドル
             * @param status 操作が返したステータスコード
             */
            @Override
            public void operator(int handle, ReturnCode_t status) {
                Long start = begin.get();
                begin.remove();
                long finish = threadCpu();
                recordExecution(start, finish);
            }
        };
        String retirementKey;
        double removed;
        double activeSeconds;
        long activeSince;

        /**
         * {@.ja
         * 対象 RTC の識別情報を取得し、実行コールバックを登録します。
         * }
         *
         * @param component 対象 RTC
         */
        ComponentMeasurement(RTObject_impl component) {
            instance = component.getInstanceName();
            type = component.getTypeName();
            implementation = component.getProperties().getProperty("implementation_id", type);
            component.addPreComponentActionListener(PreComponentActionListenerType.PRE_ON_EXECUTE, before);
            component.addPostComponentActionListener(PostComponentActionListenerType.POST_ON_EXECUTE, after);
            attachPorts(component);
        }

        /**
         * {@.ja
         * 入力ポートと出力ポートにデータ量計測用のリスナーを登録します。
         * }
         *
         * @param component 対象 RTC
         */
        void attachPorts(RTObject_impl component) {
            for (InPortBase input : component.getInPorts()) {
                if (!removals.containsKey(input)) {
                    PortMeasurement counter = port(input.getName(), "in");
                    int event = ConnectorDataListenerType.ON_RECEIVED;
                    input.addConnectorDataListener(event, counter);
                    removals.put(input, () -> input.removeConnectorDataListener(event, counter));
                }
            }
            for (OutPortBase output : component.getOutPorts()) {
                if (!removals.containsKey(output)) {
                    PortMeasurement counter = port(output.getName(), "out");
                    int event = ConnectorDataListenerType.ON_SEND;
                    output.addConnectorDataListener(event, counter);
                    removals.put(output, () -> output.removeConnectorDataListener(event, counter));
                }
            }
        }

        /**
         * {@.ja
         * ポート名と方向に対応する計測器を取得します。
         * }
         *
         * @param fullName RTC の完全名
         * @param direction 通信方向
         * @return 生成または取得した PortMeasurement オブジェクト
         */
        PortMeasurement port(String fullName, String direction) {
            String shortName = fullName.substring(fullName.lastIndexOf('.') + 1);
            return ports.computeIfAbsent(shortName, key -> new PortMeasurement(direction));
        }

        /**
         * {@.ja
         * 実行コールバックの開始時から終了時までの CPU 時間を加算します。
         * }
         *
         * @param start 計測の開始時刻
         * @param finish 計測の終了時刻
         */
        synchronized void recordExecution(Long start, long finish) {
            ++executions;
            if (start != null && start >= 0 && finish >= start) {
                cpuNanos += finish - start;
                ++timedExecutions;
            }
        }

        /**
         * {@.ja
         * RTC の CPU・メモリの計測値とポート統計を更新します。
         * }
         *
         * @param now 現在の時刻
         * @param elapsed 経過時間
         * @param memoryMiB メモリー量（MiB）
         */
        synchronized void sample(long now, long elapsed, Double memoryMiB) {
            long count = executions;
            long timing = timedExecutions;
            long cpu = cpuNanos;
            executions = 0;
            timedExecutions = 0;
            cpuNanos = 0;
            if (count == 0) {
                activeSince = 0;
                return;
            }
            if (activeSince == 0) {
                activeSince = now - elapsed;
            }
            activeSeconds += elapsed / 1_000_000_000.0;
            if (now - activeSince < warmupNanos) {
                return;
            }
            if (timing > 0) {
                addSample(cpuSamples, 100.0 * cpu / elapsed);
            }
            if (memoryMiB != null) {
                addSample(memorySamples, memoryMiB);
            }
        }

        /**
         * {@.ja
         * 対象 RTC に登録した実行・ポートの計測リスナーを取り外します。
         * }
         *
         * @param component 対象 RTC
         */
        void detach(RTObject_impl component) {
            component.removePreComponentActionListener(PreComponentActionListenerType.PRE_ON_EXECUTE, before);
            component.removePostComponentActionListener(PostComponentActionListenerType.POST_ON_EXECUTE, after);
            removals.values().forEach(Runnable::run);
            removals.clear();
        }

        /**
         * {@.ja
         * RTC の現在の計測結果をスナップショット用のフィールドにまとめます。
         * }
         *
         * @return キーと対応する値のマッピング
         */
        Map<String, Object> snapshot() {
            Map<String, Object> values = new LinkedHashMap<>();
            ports.forEach((port, counter) -> values.put(port, counter.snapshot()));
            return fields("instance", instance, "type", type, "impl", implementation, "language", "Java",
                    "created", created, "removed", removed, "samples", cpuSamples.size(), "interval", interval,
                    "active_seconds", rounded(activeSeconds, 100), "increment_mb", roundedMemory(memoryIncrement),
                    "cpu", summarize(cpuSamples), "memory_mb", summarize(memorySamples), "ports", values);
        }
    }

    /**
     * {@.ja
     * 1 ポートのトラフィックとサンプルの大きさを計測します。
     * }
     */
    private static final class PortMeasurement extends ConnectorDataListener {
        private final String direction;
        private final Set<String> connectors = new HashSet<>();
        private long messages;
        private long sizedMessages;
        private long bytes;
        private long max;
        private long first;
        private long last;

        /**
         * {@.ja
         * 指定した送受信方向のポート計測器を作ります。
         * }
         *
         * @param direction 通信方向
         */
        PortMeasurement(String direction) {
            this.direction = direction;
        }

        /**
         * {@.ja
         * コネクタ通知のメッセージ件数と CDR バイト数を集計します。
         * }
         *
         * @param info 対象から取得した情報
         * @param data 処理対象のデータ
         * @return 生成または取得した ReturnCode オブジェクト
         */
        @Override
        public synchronized ReturnCode operator(ConnectorBase.ConnectorInfo info, OutputStream data) {
            long now = System.nanoTime();
            if (messages == 0) {
                first = now;
            }
            last = now;
            ++messages;
            connectors.add(info.id.isEmpty() ? info.name : info.id);
            if (data instanceof EncapsOutputStreamExt) {
                int size = ((EncapsOutputStreamExt) data).getByteArray().length;
                ++sizedMessages;
                bytes += size;
                max = Math.max(max, size);
            }
            return ReturnCode.NO_CHANGE;
        }

        /**
         * {@.ja
         * ポートの累積計測結果をスナップショット用にまとめます。
         * }
         *
         * @return キーと対応する値のマッピング
         */
        synchronized Map<String, Object> snapshot() {
            double span = (last - first) / 1_000_000_000.0;
            return fields("direction", direction, "msgs", messages, "bytes", bytes, "bytes_max", max,
                    "bytes_per_msg", sizedMessages == 0 ? null : rounded((double) bytes / sizedMessages, 100),
                    "hz", span > 0 ? rounded((messages - 1) / span, 1000) : null,
                    "connectors", connectors.size());
        }
    }

    /**
     * {@.ja
     * 計測サンプルから統計値を計算します。
     * }
     *
     * @param values 設定、転送または変換の対象となる値の一覧
     * @return キーと対応する値のマッピング
     */
    private static Map<String, Object> summarize(java.util.Collection<Double> values) {
        if (values.isEmpty()) {
            return fields("avg", null, "max", null, "p95", null);
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        double mean = sorted.stream().mapToDouble(Double::doubleValue).average().getAsDouble();
        return fields("avg", rounded(mean, 1000), "max", rounded(sorted.get(sorted.size() - 1), 1000),
                "p95", rounded(sorted.get((int) Math.round(0.95 * (sorted.size() - 1))), 1000));
    }

    /**
     * {@.ja
     * 計測値を履歴に追加し、上限を超えた古い値を取り除きます。
     * }
     *
     * @param samples 記録対象の計測サンプル
     * @param value 設定、転送または変換の対象となる値
     */
    private static void addSample(Deque<Double> samples, double value) {
        samples.addLast(value);
        if (samples.size() > MAX_SAMPLES) {
            samples.removeFirst();
        }
    }

    /**
     * {@.ja
     * 欠損を保持しながらメモリの計測値を丸めます。
     * }
     *
     * @param value 設定、転送または変換の対象となる値
     * @return 取得または計算した値
     */
    private static Double roundedMemory(Double value) {
        return value == null ? null : rounded(value, 1000);
    }

    /**
     * {@.ja
     * 指定した小数桁数に値を丸めます。
     * }
     *
     * @param value 設定、転送または変換の対象となる値
     * @param scale 値の換算に用いる倍率
     * @return 取得または計算した値
     */
    private static double rounded(double value, int scale) {
        return Math.round(value * scale) / (double) scale;
    }

    /**
     * {@.ja
     * 現在の実時間を Unix エポックからの秒数として取得します。
     * }
     *
     * @return 取得または計算した値
     */
    private static double wallSeconds() {
        return System.currentTimeMillis() / 1000.0;
    }

    /**
     * {@.ja
     * キーと値の組から JSON に渡すフィールド表を作成します。
     * }
     *
     * @param entries 処理対象のエントリー一覧
     * @return キーと対応する値のマッピング
     */
    private static Map<String, Object> fields(Object... entries) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            data.put((String) entries[i], entries[i + 1]);
        }
        return data;
    }
}
