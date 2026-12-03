package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import jp.go.aist.rtm.RTC.util.Properties;

/** Probes an explicitly configured IPv4 search area using SNMP sysName. */
final class SnmpDiscovery {
    private static final int PROBE_WORKERS = 8;
    private static final long IPV4_MASK = 0xffffffffL;
    private final List<String> candidates;
    private final long intervalNanos;
    private boolean completed;
    private long lastCompleted;

    /**
     * {@.ja
     * 設定から探索対象と探索条件を初期化します。
     * }
     *
     * @param config 処理に使用する設定
     */
    SnmpDiscovery(Properties config) {
        int limit = Integer.parseInt(config.getProperty("snmp.discovery.max_candidates", "4096").trim());
        if (limit < 1) {
            throw new IllegalArgumentException("snmp.discovery.max_candidates must be positive");
        }
        Set<String> addresses = new LinkedHashSet<>();
        String ranges = config.getProperty("snmp.ip_ranges").trim();
        if (!ranges.isEmpty()) {
            for (String entry : ranges.split(",", -1)) {
                addRange(addresses, entry.trim(), limit);
            }
        } else {
            String prefix = config.getProperty("snmp.ip_mask").trim();
            if (prefix.isEmpty()) {
                throw new IllegalArgumentException("sysname discovery requires snmp.ip_ranges or snmp.ip_mask");
            }
            String first = config.getProperty("snmp.ip_range_min", "104").trim();
            String last = config.getProperty("snmp.ip_range_max", "123").trim();
            addRange(addresses, prefix + first + "-" + prefix + last, limit);
        }
        String own = config.getProperty("snmp.own_ip").trim();
        if (!own.isEmpty()) {
            addresses.remove(formatIpv4(ipv4(own)));
        }
        candidates = new ArrayList<>(addresses);

        double nanos = Double.parseDouble(config.getProperty("snmp.discovery_interval", "0").trim())
                * 1_000_000_000.0;
        if (!Double.isFinite(nanos) || nanos < 0 || nanos >= Long.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid snmp.discovery_interval");
        }
        intervalNanos = (long) nanos;
    }

    /**
     * {@.ja
     * 次の探索時刻に達していれば未登録の SNMP エージェントを探索します。
     * }
     *
     * @param client SNMP クライアント
     * @param port 対象ポートまたは通信ポート番号
     * @param known 登録済みの監視対象
     * @param limit 処理対象の上限または読み取り範囲の末尾
     * @return 処理結果を格納したコレクション
     */
    List<String> discoverIfDue(SnmpV2Client client, int port, Set<String> known, int limit) {
        long now = System.nanoTime();
        if (limit <= 0 || (completed && (intervalNanos == 0 || now - lastCompleted < intervalNanos))) {
            return Collections.emptyList();
        }

        List<String> found = new ArrayList<>();
        List<Callable<String>> batch = new ArrayList<>(PROBE_WORKERS);
        ExecutorService workers = Executors.newFixedThreadPool(PROBE_WORKERS, task -> {
            Thread thread = new Thread(task, "OpenRTM SNMP discovery");
            thread.setDaemon(true);
            return thread;
        });
        try {
            for (String address : candidates) {
                if (known.contains(address)) {
                    continue;
                }
                batch.add(() -> probe(client, port, address));
                if (batch.size() == PROBE_WORKERS) {
                    collect(workers, batch, found, limit);
                    batch.clear();
                    if (found.size() == limit) {
                        break;
                    }
                }
            }
            if (!batch.isEmpty()) {
                collect(workers, batch, found, limit);
            }
            completed = true;
            lastCompleted = System.nanoTime();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            workers.shutdownNow();
        }
        return found;
    }

    /**
     * {@.ja
     * 指定アドレスから SNMP エージェントの情報を取得します。
     * }
     *
     * @param client SNMP クライアント
     * @param port 対象ポートまたは通信ポート番号
     * @param address 通信に使用するアドレス
     * @return 生成または取得した文字列
     */
    private static String probe(SnmpV2Client client, int port, String address) {
        try {
            Object name = client.get(new InetSocketAddress(address, port),
                    Collections.singletonList(SnmpV2Client.NAME_OID)).get(SnmpV2Client.NAME_OID);
            return name instanceof String && !((String) name).trim().isEmpty() ? address : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * {@.ja
     * 並列探索の結果を上限件数まで回収します。
     * }
     *
     * @param workers 並列処理を実行するワーカープール
     * @param batch まとめて処理する探索要求
     * @param found 探索で見つかった対象の格納先
     * @param limit 処理対象の上限または読み取り範囲の末尾
     * @throws InterruptedException 待機中にスレッドが割り込まれた場合
     */
    private static void collect(ExecutorService workers, List<Callable<String>> batch, List<String> found,
                                int limit) throws InterruptedException {
        for (Future<String> result : workers.invokeAll(batch)) {
            try {
                String address = result.get();
                if (address != null) {
                    found.add(address);
                    if (found.size() == limit) {
                        return;
                    }
                }
            } catch (ExecutionException e) {
                throw new IllegalStateException("SNMP discovery probe failed", e.getCause());
            }
        }
    }

    /**
     * {@.ja
     * アドレス範囲を展開し上限件数まで候補に追加します。
     * }
     *
     * @param addresses 探索対象または追加先のアドレス一覧
     * @param input 処理対象の入力
     * @param limit 処理対象の上限または読み取り範囲の末尾
     */
    private static void addRange(Set<String> addresses, String input, int limit) {
        long first;
        long last;
        int dash = input.indexOf('-');
        int slash = input.indexOf('/');
        if (dash >= 0) {
            first = ipv4(input.substring(0, dash).trim());
            last = ipv4(input.substring(dash + 1).trim());
        } else if (slash >= 0) {
            long base = ipv4(input.substring(0, slash).trim());
            int prefix = Integer.parseInt(input.substring(slash + 1).trim());
            if (prefix < 0 || prefix > 32) {
                throw new IllegalArgumentException("Invalid IPv4 prefix: " + input);
            }
            long hostMask = (1L << (32 - prefix)) - 1;
            first = base & (IPV4_MASK ^ hostMask);
            last = first | hostMask;
            if (prefix <= 30) {
                ++first;
                --last;
            }
        } else {
            first = ipv4(input);
            last = first;
        }

        if (last < first) {
            throw new IllegalArgumentException("Descending IPv4 range: " + input);
        }
        if (last - first + 1 > limit) {
            throw new IllegalArgumentException("An IPv4 range exceeds snmp.discovery.max_candidates");
        }
        for (long ip = first; ip <= last; ++ip) {
            addresses.add(formatIpv4(ip));
            if (addresses.size() > limit) {
                throw new IllegalArgumentException("Search area exceeds snmp.discovery.max_candidates");
            }
        }
    }

    /**
     * {@.ja
     * IPv4 アドレスの文字列を数値に変換します。
     * }
     *
     * @param input 処理対象の入力
     * @return 取得または計算した値
     */
    private static long ipv4(String input) {
        String[] parts = input.split("\\.", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("Expected an IPv4 literal: " + input);
        }
        long result = 0;
        for (String part : parts) {
            if (!part.matches("[0-9]{1,3}") || Integer.parseInt(part) > 255) {
                throw new IllegalArgumentException("Invalid IPv4 literal: " + input);
            }
            result = (result << 8) | Integer.parseInt(part);
        }
        return result;
    }

    /**
     * {@.ja
     * IPv4 アドレスの数値をドット区切りの文字列に変換します。
     * }
     *
     * @param ip 対象の IP アドレス
     * @return 生成または取得した文字列
     */
    private static String formatIpv4(long ip) {
        return (ip >>> 24) + "." + ((ip >>> 16) & 255) + "." + ((ip >>> 8) & 255) + "." + (ip & 255);
    }
}
