package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import jp.go.aist.rtm.RTC.util.Properties;

/** Waits for sustained host pressure and selects a destination using fresh SNMP readings. */
final class RtcPlacementWatch {
    private static final String CONFIG = "snmp.placement.";
    private static final String WATCH = CONFIG + "watch.";

    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private RtcPlacementWatch() {
    }

    /**
     * {@.ja
     * 移行元の高負荷を継続監視し、条件を満たした場合に配置計画を返します。
     * }
     *
     * @param config 処理に使用する設定
     * @param source 処理対象データの取得元
     * @return 処理結果を格納したコレクション
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static List<RtcPlacementPlanner.Assignment> awaitPlan(Properties config, String source) throws IOException {
        return awaitPlan(config, source, false);
    }

    /**
     * {@.ja
     * 移行元の高負荷を継続監視し、条件を満たした場合に配置計画を返します。
     * }
     *
     * @param config 処理に使用する設定
     * @param source 処理対象データの取得元
     * @param colocate 同じ配置先にまとめる条件
     * @return 処理結果を格納したコレクション
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static List<RtcPlacementPlanner.Assignment> awaitPlan(Properties config, String source, boolean colocate)
            throws IOException {
        List<String> origins = RtcPlacementMigration.origins(source);
        String manager = origins.get(0).split("/", 2)[0];
        Set<String> rtcs = RtcPlacementPlanner.requiredList(config, CONFIG + "rtcs");
        if (origins.size() != rtcs.size()) {
            throw new IllegalArgumentException("The number of migration sources must match snmp.placement.rtcs");
        }
        for (String origin : origins) {
            String[] pair = origin.split("/", 2);
            if (!manager.equals(pair[0]) || rtcs.contains(pair[1])) {
                throw new IllegalArgumentException("--watch requires a single source manager and distinct RTC names");
            }
        }
        String sourceKey = CONFIG + "targets." + manager + ".snmp_host";
        String sourceHost = config.getProperty(sourceKey).trim();
        if (sourceHost.isEmpty() || sourceHost.contains(",")) {
            throw new IllegalArgumentException(sourceKey + " must name a single SNMP host");
        }
        InetAddress sourceAddress = InetAddress.getByName(sourceHost);
        Map<String, String> candidates = candidates(config, manager, sourceAddress, rtcs);
        Double cpuLimit = threshold(config, "cpu_pct");
        Double memoryLimit = threshold(config, "memory_pct");
        if (cpuLimit == null && memoryLimit == null) {
            throw new IllegalArgumentException("Set " + WATCH + "cpu_pct or " + WATCH + "memory_pct");
        }
        int interval = positiveInt(config, "interval_ms", "3000");
        int required = positiveInt(config, "samples", "3");
        int timeout = positiveInt(config, "timeout_ms", "300000");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        int consecutive = 0;
        String reason = "source load did not exceed the configured thresholds";
        try (SNMPManager monitor = RtcPlacementPlanner.capacityMonitor(config,
                Collections.singleton(sourceAddress.getHostAddress()))) {
            while (deadline - System.nanoTime() > 0) {
                List<SNMPManager.Sample> samples = monitor.poll();
                SNMPManager.Sample sample = samples.isEmpty() ? null : samples.get(0);
                if (sample == null || sample.error != null || (cpuLimit != null && sample.cpuPercent == null)
                        || (memoryLimit != null && sample.memoryPercent == null)) {
                    consecutive = 0;
                    reason = "source SNMP measurement unavailable";
                } else if ((cpuLimit != null && sample.cpuPercent >= cpuLimit)
                        || (memoryLimit != null && sample.memoryPercent >= memoryLimit)) {
                    if (++consecutive >= required && deadline - System.nanoTime() > 0) {
                        try {
                            List<RtcPlacementPlanner.Assignment> assignments = plan(config, candidates, colocate);
                            if (deadline - System.nanoTime() > 0) {
                                return assignments;
                            }
                            reason = "destination sampling did not finish before the deadline";
                            break;
                        } catch (RtcPlacementPlanner.NoCapacity e) {
                            reason = e.getMessage();
                            consecutive = 0;
                        }
                    } else {
                        reason = "source pressure has not reached the required number of samples";
                    }
                } else {
                    consecutive = 0;
                    reason = "source load did not exceed the configured thresholds";
                }
                long remaining = deadline - System.nanoTime();
                if (remaining > 0) {
                    TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(interval)));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while watching source load", e);
        }
        throw new WatchTimeout("Placement watch timed out: " + reason);
    }

    /**
     * {@.ja
     * 利用できる候補の空き容量を取得して移行計画を作ります。
     * }
     *
     * @param config 処理に使用する設定
     * @param candidates 割り当てまたは探索の候補
     * @param colocate 同じ配置先にまとめる条件
     * @return 処理結果を格納したコレクション
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static List<RtcPlacementPlanner.Assignment> plan(Properties config, Map<String, String> candidates,
                                                              boolean colocate) throws IOException {
        if (!colocate) {
            return RtcPlacementPlanner.plan(config, candidates);
        }
        for (Map.Entry<String, String> candidate : candidates.entrySet()) {
            try {
                return RtcPlacementPlanner.plan(config, Collections.singletonMap(candidate.getKey(), candidate.getValue()));
            } catch (RtcPlacementPlanner.NoCapacity e) {
                // The whole batch must fit on one host before any RTC is moved.
            }
        }
        throw new RtcPlacementPlanner.NoCapacity("No eligible target with enough capacity for the entire batch");
    }

    /**
     * {@.ja
     * 監視期限内に有効な移行計画を作成できなかったことを示します。
     * }
     */
    static final class WatchTimeout extends IOException {
        /**
         * {@.ja
         * 監視が終了した理由を保持します。
         * }
         *
         * @param message 通知またはエラーのメッセージ
         */
        WatchTimeout(String message) {
            super(message);
        }
    }

    /**
     * {@.ja
     * 移行元と同じホストを除き、移行先候補の SNMP アドレスを解決します。
     * }
     *
     * @param config 処理に使用する設定
     * @param source 処理対象データの取得元
     * @param address 通信に使用するアドレス
     * @param instances 対象インスタンスの一覧
     * @return キーと対応する値のマッピング
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static Map<String, String> candidates(Properties config, String source, InetAddress address,
                                                  Set<String> instances) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        for (String name : RtcPlacementPlanner.requiredList(config, CONFIG + "targets")) {
            String key = CONFIG + "targets." + name + ".snmp_host";
            String host = config.getProperty(key).trim();
            if (name.equals(source) || host.isEmpty()) {
                continue;
            }
            if (host.contains(",")) {
                throw new IllegalArgumentException(key + " must name a single SNMP host");
            }
            try {
                InetAddress candidate = InetAddress.getByName(host);
                if (!address.equals(candidate)) {
                    result.put(name, candidate.getHostAddress());
                }
            } catch (UnknownHostException e) {
                // Do not compare or select an address that could not be resolved.
            }
        }
        if (result.isEmpty()) {
            throw new IOException("Placement watch requires an eligible SNMP destination on another host");
        }
        for (String instance : instances) {
            String fixed = config.getProperty(CONFIG + "rtcs." + instance + ".target").trim();
            if (!fixed.isEmpty() && !result.containsKey(fixed)) {
                throw new IOException("Fixed target is not an eligible SNMP destination: " + fixed);
            }
        }
        return result;
    }

    /**
     * {@.ja
     * 監視しきい値を百分率として読み取り、範囲を検証します。
     * }
     *
     * @param config 処理に使用する設定
     * @param name 対象を識別する名前
     * @return 取得または計算した値
     */
    private static Double threshold(Properties config, String name) {
        String key = WATCH + name;
        String text = config.getProperty(key).trim();
        if (text.isEmpty()) {
            return null;
        }
        double value = Double.parseDouble(text);
        if (!Double.isFinite(value) || value <= 0 || value > 100) {
            throw new IllegalArgumentException(key + " must be greater than 0 and at most 100");
        }
        return value;
    }

    /**
     * {@.ja
     * 値が正の整数であることを確認して監視設定を読み取ります。
     * }
     *
     * @param config 処理に使用する設定
     * @param name 対象を識別する名前
     * @param fallback 設定値を取得できない場合に使う既定値
     * @return 取得または計算した値
     */
    private static int positiveInt(Properties config, String name, String fallback) {
        String key = WATCH + name;
        int value = Integer.parseInt(config.getProperty(key, fallback).trim());
        if (value <= 0) {
            throw new IllegalArgumentException(key + " must be positive");
        }
        return value;
    }
}
