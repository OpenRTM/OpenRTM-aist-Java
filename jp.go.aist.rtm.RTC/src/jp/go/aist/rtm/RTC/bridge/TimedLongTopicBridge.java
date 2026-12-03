package jp.go.aist.rtm.RTC.bridge;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import RTC.ReturnCode_t;
import RTC.Time;
import RTC.TimedLong;
import jp.go.aist.rtm.RTC.DataFlowComponentBase;
import jp.go.aist.rtm.RTC.Manager;
import jp.go.aist.rtm.RTC.log.Logbuf;
import jp.go.aist.rtm.RTC.port.InPort;
import jp.go.aist.rtm.RTC.port.OutPort;
import jp.go.aist.rtm.RTC.util.DataRef;
import jp.go.aist.rtm.RTC.util.Properties;
import jp.go.aist.rtm.RTC.util.StringHolder;

/** Bridges a TimedLong data port to one external ROS or DDS topic. */
public final class TimedLongTopicBridge extends DataFlowComponentBase {
    private static final String[] PROFILE = {
        "implementation_id", "TimedLongTopicBridge", "type_name", "TimedLongTopicBridge",
        "description", "TimedLong bridge for ROS 1, ROS 2 and Cyclone DDS",
        "version", "1.0", "vendor", "OpenRTM", "category", "transport",
        "activity_type", "DataFlowComponent", "max_instance", "0",
        "language", "Java", "lang_type", "compile",
        "conf.default.backend", "ros2", "conf.default.direction", "publish",
        "conf.default.topic", "/openrtm", "conf.default.python", "python3",
        "conf.default.helper", "", "conf.default.depth", "10",
        "conf.default.reliability", "reliable", "conf.default.domain", "0", ""
    };

    private final StringHolder backend = new StringHolder();
    private final StringHolder direction = new StringHolder();
    private final StringHolder topic = new StringHolder();
    private final StringHolder python = new StringHolder();
    private final StringHolder helper = new StringHolder();
    private final StringHolder depth = new StringHolder();
    private final StringHolder reliability = new StringHolder();
    private final StringHolder domain = new StringHolder();
    private final Logbuf log = new Logbuf("TimedLongTopicBridge");
    private final DataRef<TimedLong> input = new DataRef<>(new TimedLong(new Time(), 0));
    private final InPort<TimedLong> in = new InPort<>("in", input);
    private final OutPort<TimedLong> out = new OutPort<>("out", new DataRef<>(new TimedLong(new Time(), 0)));
    private TopicProcess transport;

    /**
     * {@.ja
     * マネージャーに所属するトピックブリッジ RTC を生成します。
     * }
     *
     * @param manager 対象の RTC マネージャー
     */
    public TimedLongTopicBridge(Manager manager) {
        super(manager);
    }

    /**
     * {@.ja
     * ブリッジの RTC ファクトリーをマネージャーに登録します。
     * }
     *
     * @param manager 対象の RTC マネージャー
     */
    public static void register(Manager manager) {
        manager.registerFactory(new Properties(PROFILE), TimedLongTopicBridge::new, rtc -> { });
    }

    /**
     * {@.ja
     * ブリッジを登録してマネージャーを起動します。
     * }
     *
     * @param args コマンドライン引数
     */
    public static void main(String[] args) {
        Manager manager = Manager.init(args);
        manager.setModuleInitProc(TimedLongTopicBridge::register);
        manager.activateManager();
        manager.runManager();
    }

    /**
     * {@.ja
     * 設定パラメーターをバインドして入出力ポートを登録します。
     * }
     *
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    protected ReturnCode_t onInitialize() {
        bindParameter("backend", backend, "ros2");
        bindParameter("direction", direction, "publish");
        bindParameter("topic", topic, "/openrtm");
        bindParameter("python", python, "python3");
        bindParameter("helper", helper, "");
        bindParameter("depth", depth, "10");
        bindParameter("reliability", reliability, "reliable");
        bindParameter("domain", domain, "0");
        return addInPort("in", in) && addOutPort("out", out) ? ReturnCode_t.RTC_OK : ReturnCode_t.RTC_ERROR;
    }

    /**
     * {@.ja
     * 設定を検証し、指定した送受信方向のヘルパーを起動します。
     * }
     *
     * @param ecId 実行コンテキストの ID
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    protected ReturnCode_t onActivated(int ecId) {
        try {
            String selected = backend.value;
            String mode = direction.value;
            int queueSize = Integer.parseInt(depth.value);
            int domainId = Integer.parseInt(domain.value);
            if (!Arrays.asList("ros1", "ros2", "dds").contains(selected)
                    || !Arrays.asList("publish", "subscribe").contains(mode)
                    || !Arrays.asList("reliable", "best_effort").contains(reliability.value)
                    || ("ros1".equals(selected) && !"reliable".equals(reliability.value))
                    || topic.value.trim().isEmpty() || helper.value.trim().isEmpty()
                    || queueSize < 1 || queueSize > 4096 || domainId < 0 || domainId > 232) {
                throw new IllegalArgumentException("Invalid topic bridge configuration");
            }
            transport = new TopicProcess("publish".equals(mode), queueSize, new ProcessBuilder(
                    python.value, "-u", helper.value, "--backend", selected, "--direction", mode,
                    "--topic", topic.value, "--depth", Integer.toString(queueSize),
                    "--reliability", reliability.value, "--domain", Integer.toString(domainId)));
            return ReturnCode_t.RTC_OK;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ReturnCode_t.RTC_ERROR;
        } catch (IOException | IllegalArgumentException e) {
            log.println(Logbuf.ERROR, e.toString());
            return ReturnCode_t.RTC_ERROR;
        }
    }

    /**
     * {@.ja
     * 1 周期分のデータを RTC ポートとヘルパーの間で転送します。
     * }
     *
     * @param ecId 実行コンテキストの ID
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    protected ReturnCode_t onExecute(int ecId) {
        TopicProcess current = transport;
        if (current == null || !current.healthy()) {
            return ReturnCode_t.RTC_ERROR;
        }
        if (current.publishing) {
            if (in.isNew() && in.read()) {
                TimedLong item = input.v;
                current.offer(Integer.toUnsignedString(item.tm.sec) + "\t" + item.tm.nsec + "\t" + item.data);
            }
        } else {
            String line = current.queue.poll();
            if (line != null) {
                try {
                    String[] fields = line.split("\\t", -1);
                    if (fields.length != 3) {
                        return ReturnCode_t.RTC_ERROR;
                    }
                    int sec = Integer.parseUnsignedInt(fields[0]);
                    int nsec = Integer.parseInt(fields[1]);
                    if (nsec < 0 || nsec >= 1_000_000_000) {
                        return ReturnCode_t.RTC_ERROR;
                    }
                    out.write(new TimedLong(new Time(sec, nsec), Integer.parseInt(fields[2])));
                } catch (NumberFormatException e) {
                    return ReturnCode_t.RTC_ERROR;
                }
            }
        }
        return ReturnCode_t.RTC_OK;
    }

    /**
     * {@.ja
     * 非アクティブ化に伴ってヘルパーを停止します。
     * }
     *
     * @param ecId 実行コンテキストの ID
     * @return RTC の処理結果を示す戻りコード
     */
    @Override protected ReturnCode_t onDeactivated(int ecId) { return stop(); }
    /**
     * {@.ja
     * エラー状態への遷移に伴ってヘルパーを停止します。
     * }
     *
     * @param ecId 実行コンテキストの ID
     * @return RTC の処理結果を示す戻りコード
     */
    @Override protected ReturnCode_t onAborting(int ecId) { return stop(); }
    /**
     * {@.ja
     * RTC の終了に伴ってヘルパーを停止します。
     * }
     *
     * @return RTC の処理結果を示す戻りコード
     */
    @Override protected ReturnCode_t onFinalize() { return stop(); }

    /**
     * {@.ja
     * 稼働中のヘルパーを停止し参照を破棄します。
     * }
     *
     * @return RTC の処理結果を示す戻りコード
     */
    private ReturnCode_t stop() {
        if (transport != null) {
            transport.close();
            transport = null;
        }
        return ReturnCode_t.RTC_OK;
    }

    /**
     * {@.ja
     * 標準入出力と有限キューでトピックヘルパーを管理します。
     * }
     */
    static final class TopicProcess implements AutoCloseable {
        final boolean publishing;
        final ArrayBlockingQueue<String> queue;
        final Process child;
        final Thread reader;
        final Thread writer;
        final CountDownLatch started = new CountDownLatch(1);
        volatile boolean ready;
        volatile boolean failed;

        /**
         * {@.ja
         * ヘルパーを起動し、準備完了を確認して入出力スレッドを開始します。
         * }
         *
         * @param publishing 送信側として動作中かどうか
         * @param depth 履歴またはキューに保持する件数
         * @param command 実行するコマンドとその引数
         * @throws IOException 通信または入出力の処理に失敗した場合
         * @throws InterruptedException 待機中にスレッドが割り込まれた場合
         */
        TopicProcess(boolean publishing, int depth, ProcessBuilder command) throws IOException, InterruptedException {
            this.publishing = publishing;
            queue = new ArrayBlockingQueue<>(depth);
            child = command.redirectError(ProcessBuilder.Redirect.INHERIT).start();
            reader = new Thread(this::read, "topic-bridge-reader");
            reader.setDaemon(true);
            writer = new Thread(this::write, "topic-bridge-writer");
            writer.setDaemon(true);
            reader.start();
            try {
                if (!started.await(10, TimeUnit.SECONDS) || !healthy()) {
                    throw new IOException("Topic bridge helper did not start");
                }
                if (publishing) {
                    writer.start();
                }
            } catch (IOException | InterruptedException e) {
                close();
                throw e;
            }
        }

        /**
         * {@.ja
         * サンプルをキューに追加し、満杯なら最古のサンプルを破棄します。
         * }
         *
         * @param value 設定、転送または変換の対象となる値
         */
        void offer(String value) {
            if (!queue.offer(value)) {
                queue.poll();
                queue.offer(value);
            }
        }

        /**
         * {@.ja
         * 準備完了後もヘルパーが異常なく稼働しているかを返します。
         * }
         *
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        boolean healthy() {
            return ready && !failed && child.isAlive();
        }

        /**
         * {@.ja
         * 準備完了の通知を読み取り、以後の受信フレームをキューに入れます。
         * }
         */
        private void read() {
            try (BufferedReader stream = new BufferedReader(new InputStreamReader(
                    child.getInputStream(), StandardCharsets.US_ASCII))) {
                ready = "READY".equals(stream.readLine());
                started.countDown();
                if (!ready) {
                    return;
                }
                String line;
                while ((line = stream.readLine()) != null) {
                    if (publishing) {
                        throw new IOException("Invalid topic bridge message");
                    }
                    offer(line);
                }
            } catch (IOException e) {
                failed = true;
            } finally {
                failed = true;
                started.countDown();
            }
        }

        /**
         * {@.ja
         * 送信キューを読み取り、ヘルパーの標準入力へフレームを書き込みます。
         * }
         */
        private void write() {
            try (BufferedWriter stream = new BufferedWriter(new OutputStreamWriter(
                    child.getOutputStream(), StandardCharsets.US_ASCII))) {
                while (!Thread.currentThread().isInterrupted()) {
                    stream.write(queue.take());
                    stream.newLine();
                    stream.flush();
                }
            } catch (IOException e) {
                failed = true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        /**
         * {@.ja
         * ヘルパーを終了し、入出力スレッドに割り込みます。
         * }
         */
        @Override
        public void close() {
            child.destroyForcibly();
            writer.interrupt();
            reader.interrupt();
        }
    }
}
