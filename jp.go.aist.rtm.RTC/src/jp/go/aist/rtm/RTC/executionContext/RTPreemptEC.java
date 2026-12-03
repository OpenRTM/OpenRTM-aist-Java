package jp.go.aist.rtm.RTC.executionContext;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.ptr.IntByReference;

import RTC.ReturnCode_t;
import jp.go.aist.rtm.RTC.log.Logbuf;
import jp.go.aist.rtm.RTC.util.Libc;
import jp.go.aist.rtm.RTC.util.Properties;
import jp.go.aist.rtm.RTC.util.TimeValue;

/** Periodic execution using Linux real-time scheduling on the EC worker. */
public class RTPreemptEC extends PeriodicExecutionContext {
    private static final int SCHED_FIFO = 1;
    private static final int SCHED_RR = 2;
    private static final int MCL_CURRENT = 1;
    private static final int MCL_FUTURE = 2;

    private int policy = SCHED_FIFO;
    private int priority = 1;
    private int waitOffsetNanos;
    private boolean lockMemory;
    private String configurationError;

    /**
     * {@.ja
     * リアルタイム設定に対応した周期実行コンテキストを生成します。
     * }
     */
    public RTPreemptEC() {
        rtcout = new Logbuf("RTPreemptEC");
    }

    /**
     * {@.ja
     * RTPreemptEC を実行コンテキストファクトリーに登録します。
     * }
     */
    public static void registerFactory() {
        ExecutionContextFactory<ExecutionContextBase, String> factory =
                ExecutionContextFactory.instance();
        RTPreemptEC prototype = new RTPreemptEC();
        factory.addFactory("RTPreemptEC", prototype, prototype);
        factory.addFactory(RTPreemptEC.class.getName(), prototype, prototype);
    }

    /**
     * {@.ja
     * ファクトリーから新しい RTPreemptEC インスタンスを生成します。
     * }
     *
     * @return 生成または取得した ExecutionContextBase オブジェクト
     */
    @Override
    public ExecutionContextBase creator_() {
        return new RTPreemptEC();
    }

    /**
     * {@.ja
     * 実行周期とリアルタイムスケジューリングの設定を読み取ります。
     * }
     *
     * @param properties 参照するプロパティ
     */
    @Override
    public void init(Properties properties) {
        super.init(properties);
        configurationError = null;
        String configuredPolicy = properties.getProperty("policy", "fifo").trim();
        if ("fifo".equalsIgnoreCase(configuredPolicy)) {
            policy = SCHED_FIFO;
        } else if ("rr".equalsIgnoreCase(configuredPolicy)) {
            policy = SCHED_RR;
        } else {
            configurationError = "policy must be fifo or rr";
            return;
        }

        try {
            priority = Integer.parseInt(properties.getProperty("priority", "1").trim());
            waitOffsetNanos = Integer.parseInt(properties.getProperty("wait_offset", "0").trim());
        } catch (NumberFormatException e) {
            configurationError = "priority and wait_offset must be integers";
            return;
        }

        String configuredLock = properties.getProperty("lock_memory", "NO").trim();
        lockMemory = "YES".equalsIgnoreCase(configuredLock);
        if (!lockMemory && !"NO".equalsIgnoreCase(configuredLock)) {
            configurationError = "lock_memory must be YES or NO";
        }
    }

    /**
     * {@.ja
     * 親の起動処理に先立ってワーカースレッドの設定を確認します。
     * }
     *
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t onStarting() {
        if (configurationError != null) {
            rtcout.println(Logbuf.ERROR, configurationError);
            return ReturnCode_t.BAD_PARAMETER;
        }
        if (!Platform.isLinux()) {
            rtcout.println(Logbuf.ERROR, "RTPreemptEC requires Linux");
            return ReturnCode_t.UNSUPPORTED;
        }
        if (priority < 1 || priority > 99) {
            rtcout.println(Logbuf.ERROR, "priority must be in the Linux range 1 through 99");
            return ReturnCode_t.BAD_PARAMETER;
        }
        return super.onStarting();
    }

    /**
     * {@.ja
     * ワーカースレッドを起動するためのリアルタイム設定を準備します。
     * }
     *
     * @return 取得または計算した値
     */
    @Override
    public int open() {
        if (m_thread != null) {
            return 0;
        }

        FutureTask<Boolean> setup = new FutureTask<>(this::prepareWorker);
        Thread worker = new Thread(() -> {
            setup.run();
            if (awaitSetup(setup)) {
                run();
            }
        }, "RTPreemptEC");
        worker.start();
        if (!awaitSetup(setup)) {
            return -1;
        }
        m_thread = worker;
        return 0;
    }

    /**
     * {@.ja
     * ワーカー側がリアルタイム設定を終えるまで待機します。
     * }
     *
     * @param setup 初期化に使用する情報
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    private boolean awaitSetup(FutureTask<Boolean> setup) {
        boolean interrupted = false;
        try {
            for (;;) {
                try {
                    return setup.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    rtcout.println(Logbuf.ERROR, "Real-time worker setup failed: " + e.getCause());
                    return false;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * {@.ja
     * ワーカースレッドにスケジューリングと CPU アフィニティを適用します。
     * }
     *
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    private boolean prepareWorker() {
        Libc libc = Libc.INSTANCE;
        // pid 0 changes the Linux scheduling attributes of the calling thread.
        if (libc.sched_setscheduler(0, policy, new IntByReference(priority)) != 0) {
            rtcout.println(Logbuf.ERROR, "sched_setscheduler failed (errno " + Native.getLastError() + ")");
            return false;
        }
        if (lockMemory && libc.mlockall(MCL_CURRENT | MCL_FUTURE) != 0) {
            rtcout.println(Logbuf.ERROR, "mlockall failed (errno " + Native.getLastError() + ")");
            return false;
        }
        return true;
    }

    /**
     * {@.ja
     * ワーカーループの待機に使う周期を取得します。
     * }
     *
     * @return 生成または取得した TimeValue オブジェクト
     */
    @Override
    protected TimeValue getWorkerPeriod() {
        return getPeriod().plus(new TimeValue((long) waitOffsetNanos));
    }
}
