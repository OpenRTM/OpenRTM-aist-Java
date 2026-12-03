package jp.go.aist.rtm.RTC.port;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import RTC.PortStatus;

/** Selects one send or receive operation from a group of CSP ports. */
public final class CSPManager {
    private final List<CSPInPort> inputs;
    private boolean selecting;
    private int nextIndex;

    /**
     * {@.ja
     * 受信対象のポート群を検証して選択器を作ります。
     * }
     *
     * @param inputs 選択対象の入力ポート一覧
     */
    public CSPManager(Collection<CSPInPort> inputs) {
        this.inputs = copyInputs(inputs);
        if (this.inputs.isEmpty()) {
            throw new IllegalArgumentException("Provide at least one CSP input");
        }
    }

    /**
     * {@.ja
     * 完了した CSP 受信のポート、フレーム、接続情報を保持します。
     * }
     */
    public static final class SelectedInput {
        private final CSPInPort port;
        private final byte[] frame;
        private final CSPPort.InputMetadata metadata;

        /**
         * {@.ja
         * 受信操作の結果を保存します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @param frame 転送対象の CDR フレーム
         * @param metadata データに付随する補足情報
         */
        private SelectedInput(CSPInPort port, byte[] frame, CSPPort.InputMetadata metadata) {
            this.port = port;
            this.frame = frame;
            this.metadata = metadata;
        }

        /**
         * {@.ja
         * フレームを受信した入力ポートを取得します。
         * }
         *
         * @return 生成または取得した CSPInPort オブジェクト
         */
        public CSPInPort getPort() {
            return port;
        }

        /**
         * {@.ja
         * 受信した CDR フレームを取得します。
         * }
         *
         * @return 取得または符号化したバイト列
         */
        public byte[] getFrame() {
            return frame;
        }

        /**
         * {@.ja
         * 受信側がイベントポートなら、受け取ったフレームをイベントとして処理します。
         * }
         *
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        public boolean dispatchEvent() {
            return port instanceof CSPEventPort && ((CSPEventPort) port).dispatch(metadata, frame);
        }
    }

    /** The completed operation. A send has an output port and no received frame. */
    public static final class SelectedOperation {
        private final CSPPort port;
        private final byte[] frame;
        private final CSPPort.InputMetadata metadata;

        /**
         * {@.ja
         * 完了した送受信の内容を保存します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @param frame 転送対象の CDR フレーム
         * @param metadata データに付随する補足情報
         */
        private SelectedOperation(CSPPort port, byte[] frame, CSPPort.InputMetadata metadata) {
            this.port = port;
            this.frame = frame;
            this.metadata = metadata;
        }

        /**
         * {@.ja
         * 選択された入力ポートを取得します。
         * }
         *
         * @return 生成または取得した CSPInPort オブジェクト
         */
        public CSPInPort getInputPort() {
            return port instanceof CSPInPort ? (CSPInPort) port : null;
        }

        /**
         * {@.ja
         * 選択された出力ポートを取得します。
         * }
         *
         * @return 生成または取得した CSPOutPort オブジェクト
         */
        public CSPOutPort getOutputPort() {
            return port instanceof CSPOutPort ? (CSPOutPort) port : null;
        }

        /**
         * {@.ja
         * 受信した CDR フレームを取得します。
         * }
         *
         * @return 取得または符号化したバイト列
         */
        public byte[] getFrame() {
            return frame;
        }

        /**
         * {@.ja
         * 選択された受信がイベントポートの入力ならイベントを呼び出します。
         * }
         *
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        public boolean dispatchEvent() {
            return port instanceof CSPEventPort && ((CSPEventPort) port).dispatch(metadata, frame);
        }
    }

    /**
     * Waits for one receive or one send. Each output has its own CDR frame.
     * An empty read or write collection may be used for a one-direction selection.
     * Returns null on timeout or when no candidate remains available.
     */
    public static SelectedOperation select(Collection<CSPInPort> inputs,
                                           Map<CSPOutPort, byte[]> outputs,
                                           long timeoutMillis) throws InterruptedException {
        List<CSPInPort> readCandidates = copyInputs(inputs);
        Map<CSPOutPort, byte[]> writeCandidates =
                new LinkedHashMap<>(Objects.requireNonNull(outputs, "outputs"));
        for (Map.Entry<CSPOutPort, byte[]> output : writeCandidates.entrySet()) {
            Objects.requireNonNull(output.getKey(), "output port");
            Objects.requireNonNull(output.getValue(), "output frame");
        }
        if (readCandidates.isEmpty() && writeCandidates.isEmpty()) {
            throw new IllegalArgumentException("Provide at least one CSP input or output");
        }
        return runSelection(readCandidates, 0, writeCandidates, timeoutMillis);
    }

    /**
     * {@.ja
     * 入力候補を検証し、順序を保って重複を取り除きます。
     * }
     *
     * @param inputs 選択対象の入力ポート一覧
     * @return 処理結果を格納したコレクション
     */
    private static List<CSPInPort> copyInputs(Collection<CSPInPort> inputs) {
        List<CSPInPort> result = new ArrayList<>(new LinkedHashSet<>(Objects.requireNonNull(inputs, "inputs")));
        if (result.contains(null)) {
            throw new IllegalArgumentException("CSP input ports cannot be null");
        }
        return result;
    }

    /**
     * Returns the selected port and frame, or null if no input completes.
     * Only one call may be active on this manager.
     */
    public SelectedInput selectRead(long timeoutMillis) throws InterruptedException {
        synchronized (this) {
            if (selecting) {
                throw new IllegalStateException("A CSP selection is already active");
            }
            selecting = true;
        }
        try {
            SelectedInput result = readInputs(inputs, nextIndex, timeoutMillis);
            if (result != null) {
                nextIndex = (inputs.indexOf(result.getPort()) + 1) % inputs.size();
            }
            return result;
        } finally {
            synchronized (this) {
                selecting = false;
            }
        }
    }

    /**
     * {@.ja
     * 指定した CSP ポートから 1 フレームの受信を待ちます。
     * }
     *
     * @param input 処理対象の入力
     * @param timeoutMillis 待機時間（ミリ秒）
     * @return 生成または取得した SelectedInput オブジェクト
     * @throws InterruptedException 待機中にスレッドが割り込まれた場合
     */
    static SelectedInput readOne(CSPInPort input, long timeoutMillis) throws InterruptedException {
        return readInputs(Collections.singletonList(input), 0, timeoutMillis);
    }

    /**
     * {@.ja
     * 指定位置から入力候補を調べ、完了した受信を返します。
     * }
     *
     * @param inputs 選択対象の入力ポート一覧
     * @param start 計測の開始時刻
     * @param timeoutMillis 待機時間（ミリ秒）
     * @return 生成または取得した SelectedInput オブジェクト
     * @throws InterruptedException 待機中にスレッドが割り込まれた場合
     */
    private static SelectedInput readInputs(List<CSPInPort> inputs, int start, long timeoutMillis)
            throws InterruptedException {
        SelectedOperation result = runSelection(inputs, start, Collections.emptyMap(), timeoutMillis);
        return result == null ? null : new SelectedInput(result.getInputPort(), result.getFrame(), result.metadata);
    }

    /**
     * {@.ja
     * 送受信候補を登録して 1 操作の完了を待ち、終了時に予約を解除します。
     * }
     *
     * @param inputs 選択対象の入力ポート一覧
     * @param start 計測の開始時刻
     * @param outputs 選択対象の出力ポート一覧
     * @param timeoutMillis 待機時間（ミリ秒）
     * @return 生成または取得した SelectedOperation オブジェクト
     * @throws InterruptedException 待機中にスレッドが割り込まれた場合
     */
    private static SelectedOperation runSelection(List<CSPInPort> inputs, int start,
                                                  Map<CSPOutPort, byte[]> outputs, long timeoutMillis)
            throws InterruptedException {
        long deadline = CSPPort.deadline(timeoutMillis);
        Selection selection = new Selection();
        List<CSPInPort> attached = new ArrayList<>(inputs.size());
        List<CSPOutPort> attachedOutputs = new ArrayList<>(outputs.size());
        try {
            for (int i = 0; i < inputs.size(); ++i) {
                CSPInPort port = inputs.get((start + i) % inputs.size());
                if (port.beginRead(selection)) {
                    attached.add(port);
                }
            }

            for (Map.Entry<CSPOutPort, byte[]> candidate : outputs.entrySet()) {
                if (candidate.getKey().beginWrite(selection, candidate.getValue())) {
                    attachedOutputs.add(candidate.getKey());
                }
            }
            List<CSPOutPort> availableOutputs = new ArrayList<>(attachedOutputs);
            // Attach all ports before allowing a peer to reserve the selection.
            selection.open();
            boolean retry = false;
            while (true) {
                boolean connected = false;
                for (CSPInPort port : attached) {
                    connected |= port.probeRead(selection, retry);
                    if (selection.hasResult()) {
                        break;
                    }
                }
                Iterator<CSPOutPort> iterator = availableOutputs.iterator();
                while (!selection.hasResult() && iterator.hasNext()) {
                    CSPOutPort port = iterator.next();
                    PortStatus status = port.probeWrite(selection, retry);
                    if (status == PortStatus.UNKNOWN_ERROR) {
                        // The remote side may have received the frame before its reply was lost.
                        return selection.close();
                    }
                    if (status != null && status != PortStatus.PORT_OK) {
                        port.endWrite(selection);
                        iterator.remove();
                    }
                }
                connected |= !availableOutputs.isEmpty();
                if (!connected || !selection.awaitChange(deadline)) {
                    return selection.close();
                }
                retry = true;
            }
        } catch (InterruptedException e) {
            SelectedOperation result = selection.close();
            if (result == null) {
                throw e;
            }
            Thread.currentThread().interrupt();
            return result;
        } finally {
            selection.close();
            for (CSPInPort port : attached) {
                port.endRead(selection);
            }
            for (CSPOutPort port : attachedOutputs) {
                port.endWrite(selection);
            }
        }
    }

    /** Owns the single reservation and result for one operation. */
    static final class Selection {
        private boolean open;
        private CSPPort reservation;
        private SelectedOperation result;

        /**
         * {@.ja
         * 候補の登録完了後に相手からの予約を受け付けます。
         * }
         */
        synchronized void open() {
            open = true;
        }

        /**
         * {@.ja
         * 他に予約や完了結果がなければ、このポートの操作を予約します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        synchronized boolean claim(CSPPort port) {
            if (!open || reservation != null || result != null) {
                return false;
            }
            reservation = port;
            return true;
        }

        /**
         * {@.ja
         * 対象ポートの予約を解除し、待機中のスレッドへ通知します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         */
        synchronized void release(CSPPort port) {
            if (reservation == port) {
                reservation = null;
                notifyAll();
            }
        }

        /**
         * {@.ja
         * 予約済みのポートについて選択結果を確定します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @param frame 転送対象の CDR フレーム
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        synchronized boolean complete(CSPPort port, byte[] frame) {
            return complete(port, frame, null);
        }

        /**
         * {@.ja
         * 予約済みのポートについて選択結果を確定します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @param frame 転送対象の CDR フレーム
         * @param metadata データに付随する補足情報
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        synchronized boolean complete(CSPPort port, byte[] frame, CSPPort.InputMetadata metadata) {
            if (!open || reservation != port || result != null) {
                return false;
            }
            result = new SelectedOperation(port, frame, metadata);
            reservation = null;
            notifyAll();
            return true;
        }

        /**
         * {@.ja
         * 確定した選択結果があるかを返します。
         * }
         *
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        synchronized boolean hasResult() {
            return result != null;
        }

        /**
         * {@.ja
         * 完了通知または再試行の時刻まで待機します。
         * }
         *
         * @param deadline 待機を終了する期限
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         * @throws InterruptedException 待機中にスレッドが割り込まれた場合
         */
        synchronized boolean awaitChange(long deadline) throws InterruptedException {
            if (!open || result != null) {
                return false;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.timedWait(this, Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(10)));
            return true;
        }

        /**
         * {@.ja
         * 新しい予約を停止し、確定済みの結果があれば取得します。
         * }
         *
         * @return 生成または取得した SelectedOperation オブジェクト
         */
        synchronized SelectedOperation close() {
            open = false;
            reservation = null;
            return result;
        }
    }
}
