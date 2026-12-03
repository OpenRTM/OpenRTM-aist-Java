package jp.go.aist.rtm.RTC.executionContext;

import java.util.concurrent.TimeUnit;

import RTC.LifeCycleState;
import RTC.LightweightRTObject;
import RTC.ReturnCode_t;
import jp.go.aist.rtm.RTC.RTObject_impl;
import jp.go.aist.rtm.RTC.RTObjectStateMachineHolder;

/** A synchronous external tick context with immediate lifecycle transitions. */
public final class SimulatorExecutionContext extends ExtTrigExecutionContext {
    private final Object tickLock = new Object();

    /**
     * {@.ja
     * 短い型名と完全修飾クラス名でシミュレーター用コンテキストを登録します。
     * }
     */
    public static void register() {
        ExecutionContextFactory<ExecutionContextBase, String> factory = ExecutionContextFactory.instance();
        factory.addFactory("SimulatorExecutionContext", SimulatorExecutionContext::new, unused -> { });
        factory.addFactory(SimulatorExecutionContext.class.getName(), SimulatorExecutionContext::new, unused -> { });
    }

    /**
     * {@.ja
     * バックグラウンドスレッドを作らずに外部トリガーを受け付けます。
     * }
     *
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t onStarted() {
        return ReturnCode_t.RTC_OK;
    }

    /**
     * {@.ja
     * 実行状態のときに 1 周期を同期実行し、周期の残り時間を待ちます。
     * }
     */
    @Override
    public void tick() {
        synchronized (tickLock) {
            if (m_worker.isRunning()) {
                long started = System.nanoTime();
                m_worker.invokeWorkerPreDo();
                m_worker.invokeWorkerDo();
                m_worker.invokeWorkerPostDo();
                long period = (long) (getPeriod().toDouble() * 1_000_000_000);
                long remaining = period - (System.nanoTime() - started);
                if (remaining > 0) {
                    try {
                        TimeUnit.NANOSECONDS.sleep(remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
    }

    /**
     * {@.ja
     * 外部ステップと直列化して実行コンテキストを開始します。
     * }
     *
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t start() {
        synchronized (tickLock) {
            return super.start();
        }
    }

    /**
     * {@.ja
     * 実行中の外部ステップと直列化して実行コンテキストを停止します。
     * }
     *
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t stop() {
        synchronized (tickLock) {
            return super.stop();
        }
    }

    /**
     * {@.ja
     * 外部ステップと直列化して RTC をこのコンテキストにバインドします。
     * }
     *
     * @param rtc 対象 RTC
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t bindComponent(RTObject_impl rtc) {
        synchronized (tickLock) {
            return super.bindComponent(rtc);
        }
    }

    /**
     * {@.ja
     * RTC を追加して直ちにワーカーの参加者リストに反映します。
     * }
     *
     * @param rtc 対象 RTC
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t add_component(LightweightRTObject rtc) {
        synchronized (tickLock) {
            ReturnCode_t result = super.add_component(rtc);
            m_worker.updateComponentList();
            return result;
        }
    }

    /**
     * {@.ja
     * RTC を削除して直ちにワーカーの参加者リストに反映します。
     * }
     *
     * @param rtc 対象 RTC
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t remove_component(LightweightRTObject rtc) {
        synchronized (tickLock) {
            ReturnCode_t result = super.remove_component(rtc);
            m_worker.updateComponentList();
            return result;
        }
    }

    /**
     * {@.ja
     * 次の外部ステップを待たずに RTC をアクティブ化します。
     * }
     *
     * @param rtc 対象 RTC
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t activateComponent(LightweightRTObject rtc) {
        return transition(rtc, LifeCycleState.ACTIVE_STATE, m_worker::activateComponent);
    }

    /**
     * {@.ja
     * 次の外部ステップを待たずに RTC を非アクティブ化します。
     * }
     *
     * @param rtc 対象 RTC
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t deactivateComponent(LightweightRTObject rtc) {
        return transition(rtc, LifeCycleState.INACTIVE_STATE, m_worker::deactivateComponent);
    }

    /**
     * {@.ja
     * 次の外部ステップを待たずにエラー状態の RTC をリセットします。
     * }
     *
     * @param rtc 対象 RTC
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t resetComponent(LightweightRTObject rtc) {
        return transition(rtc, LifeCycleState.INACTIVE_STATE, m_worker::resetComponent);
    }

    /**
     * {@.ja
     * 状態遷移を要求して必要なワーカーフェーズを実行し、遷移先を確認します。
     * }
     *
     * @param rtc 対象 RTC
     * @param expected 照合に使う期待値
     * @param request 実行する要求
     * @return RTC の処理結果を示す戻りコード
     */
    private ReturnCode_t transition(LightweightRTObject rtc, LifeCycleState expected, Transition request) {
        synchronized (tickLock) {
            if (rtc == null) {
                return ReturnCode_t.BAD_PARAMETER;
            }
            RTObjectStateMachineHolder state = new RTObjectStateMachineHolder();
            ReturnCode_t result = request.apply(rtc, state);
            if (result != ReturnCode_t.RTC_OK) {
                return result;
            }
            m_worker.invokeWorkerPreDo();
            if (expected == LifeCycleState.INACTIVE_STATE) {
                m_worker.invokeWorkerDo();
                m_worker.invokeWorkerPostDo();
            }
            return state.rtobjsm.isCurrentState(expected) && state.rtobjsm.isNextState(expected)
                    ? ReturnCode_t.RTC_OK : ReturnCode_t.RTC_ERROR;
        }
    }

    /**
     * {@.ja
     * RTC の状態遷移をワーカーへ要求する処理を表します。
     * }
     */
    private interface Transition {
        /**
         * {@.ja
         * ワーカーに状態遷移を要求し、対象の状態機械を受け取ります。
         * }
         *
         * @param rtc 対象 RTC
         * @param state 処理対象の状態
         * @return RTC の処理結果を示す戻りコード
         */
        ReturnCode_t apply(LightweightRTObject rtc, RTObjectStateMachineHolder state);
    }
}
