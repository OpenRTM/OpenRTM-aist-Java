package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import jp.go.aist.rtm.RTC.util.Properties;

/** Keeps monitoring a batch after a successful move to another host. */
final class RtcPlacementFollow {
    private static final String CONFIG = "snmp.placement.";

    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private RtcPlacementFollow() {
    }

    /**
     * {@.ja
     * 配置先を次の監視対象に設定しながら、一括移行を繰り返します。
     * }
     *
     * @param original 変更前の対象
     * @param sources 処理対象データの取得元一覧
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static void run(Properties original, String sources) throws IOException {
        Set<String> templates = RtcPlacementPlanner.requiredList(original, CONFIG + "rtcs");
        Set<String> targets = RtcPlacementPlanner.requiredList(original, CONFIG + "targets");
        if (targets.size() < 2) {
            throw new IllegalArgumentException("--follow requires at least two candidate managers");
        }
        for (String scope : targets) {
            for (String key : new String[]{"snmp_host", "cpu_cores", "manager_ref"}) {
                if (original.getProperty(CONFIG + "targets." + scope + "." + key).trim().isEmpty()) {
                    throw new IllegalArgumentException("--follow requires " + key + " for " + scope);
                }
            }
        }
        for (String origin : RtcPlacementMigration.origins(sources)) {
            if (!targets.contains(origin.split("/", 2)[0])) {
                throw new IllegalArgumentException("--follow source managers must be listed in snmp.placement.targets");
            }
        }
        for (String template : templates) {
            if (!template.matches("[A-Za-z0-9_.-]+")
                    || !original.getProperty(CONFIG + "rtcs." + template + ".target").trim().isEmpty()) {
                throw new IllegalArgumentException("--follow requires valid RTC names and no fixed target");
            }
        }
        int limit = number(original, "max_batches", "0", 0);
        int cooldown = number(original, "cooldown_ms", "60000", 1);
        try {
            Properties config = original;
            for (int done = 0; limit == 0 || done < limit; ) {
                List<RtcPlacementPlanner.Assignment> assignments;
                try {
                    assignments = RtcPlacementWatch.awaitPlan(config, sources, true);
                } catch (RtcPlacementWatch.WatchTimeout e) {
                    System.err.println(e.getMessage());
                    continue;
                }
                RtcPlacementMigration.moveBatch(config, assignments, sources, true);
                RtcPlacementPlanner.printPlan(assignments);
                if (++done == limit) {
                    break;
                }
                sources = assignments.stream().map(item -> item.manager + "/" + item.instance)
                        .collect(Collectors.joining(","));
                config = nextConfig(original, templates, targets);
                Thread.sleep(cooldown);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Continuous placement monitoring interrupted", e);
        }
    }

    /**
     * {@.ja
     * 次回の移行先インスタンス名を生成し、現在の配置設定から次の計画用設定を作ります。
     * }
     *
     * @param original 変更前の対象
     * @param templates 配置や起動に使用するテンプレート
     * @param targets 処理対象の一覧
     * @return 生成または取得した Properties オブジェクト
     */
    private static Properties nextConfig(Properties original, Set<String> templates, Set<String> targets) {
        Properties next = new Properties(original);
        next.setProperty(CONFIG + "targets", String.join(",", targets));
        List<String> names = new ArrayList<>();
        String suffix = "-" + UUID.randomUUID().toString().substring(0, 8);
        for (String template : templates) {
            String name = template + suffix;
            names.add(name);
            String source = CONFIG + "rtcs." + template + ".";
            String destination = CONFIG + "rtcs." + name + ".";
            for (String key : original.propertyNames()) {
                if (key.startsWith(source)) {
                    next.setProperty(destination + key.substring(source.length()), original.getProperty(key));
                }
            }
        }
        next.setProperty(CONFIG + "rtcs", String.join(",", names));
        return next;
    }

    /**
     * {@.ja
     * 連続移行の整数設定が下限以上か確認します。
     * }
     *
     * @param config 処理に使用する設定
     * @param key 設定またはデータを検索するキー
     * @param fallback 設定値を取得できない場合に使う既定値
     * @param minimum 許容する最小値
     * @return 取得または計算した値
     */
    private static int number(Properties config, String key, String fallback, int minimum) {
        String property = CONFIG + "follow." + key;
        int value = Integer.parseInt(config.getProperty(property, fallback).trim());
        if (value < minimum) {
            throw new IllegalArgumentException(property + " must be >= " + minimum);
        }
        return value;
    }
}
