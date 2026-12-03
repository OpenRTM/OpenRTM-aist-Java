package jp.go.aist.rtm.RTC.port;

import org.omg.CORBA.SystemException;
import org.omg.PortableServer.Servant;

import CSP.InPortCsp;
import CSP.InPortCspHelper;
import CSP.InPortCspPOA;
import CSP.OutPortCsp;
import CSP.OutPortCspHelper;
import CSP.Readiness;
import RTC.OctetSeqHolder;
import RTC.PortStatus;
import _SDOPackage.NameValue;

/** A CSP input that exchanges serialized CDR frames with one peer. */
public class CSPInPort extends CSPPort {
    private CSPManager.Selection selection;
    private OutPortCsp readPeer;
    private InPortCsp readEndpoint;
    private boolean pushReserved;
    private InputMetadata metadata;

    /**
     * {@.ja
     * データ型を指定して CSP 入力ポートを作ります。
     * }
     *
     * @param name 対象を識別する名前
     * @param dataType ポートが扱うデータ型
     */
    public CSPInPort(String name, String dataType) {
        super(name, "inport", "outport", "DataInPort", dataType);
    }

    /**
     * {@.ja
     * 待ち合わせ中の送信を受け付ける CORBA 入力サーバントを作ります。
     * }
     *
     * @return 生成または取得した Servant オブジェクト
     */
    @Override
    Servant newEndpoint() {
        return new InPortCspPOA() {
            /**
             * {@.ja
             * 予約済みの受信操作を完了し、受け取ったフレームを選択結果に保存します。
             * }
             *
             * @param data 処理対象のデータ
             * @return 生成または取得した PortStatus オブジェクト
             */
            @Override
            public PortStatus put(byte[] data) {
                synchronized (CSPInPort.this) {
                    if (!isCurrentEndpoint(this) || !pushReserved || readPeer != peer()) {
                        return PortStatus.BUFFER_FULL;
                    }
                    pushReserved = false;
                    return selection.complete(CSPInPort.this, data.clone(), metadata)
                            ? PortStatus.PORT_OK : PortStatus.BUFFER_FULL;
                }
            }

            /**
             * {@.ja
             * 待ち合わせ中の受信操作を予約できるかを判定します。
             * }
             *
             * @param retry 保留した操作の再試行かどうか
             * @param options 処理に適用するオプション
             * @return 生成または取得した Readiness オブジェクト
             */
            @Override
            public Readiness is_writable(boolean retry, NameValue[] options) {
                synchronized (CSPInPort.this) {
                    if (!isCurrentEndpoint(this) || selection == null || readPeer != peer()
                            || !selection.claim(CSPInPort.this)) {
                        return Readiness.NOT_READY;
                    }
                    pushReserved = true;
                    return Readiness.READY;
                }
            }

            /**
             * {@.ja
             * 呼び出し元のエンドポイントが現在も接続されているかを判定します。
             * }
             *
             * @param options 処理に適用するオプション
             * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
             */
            @Override
            public boolean match_condition(NameValue[] options) {
                return isCurrentEndpoint(this);
            }
        };
    }

    /**
     * {@.ja
     * 相手の CORBA 参照を CSP 出力インターフェースに変換します。
     * }
     *
     * @param reference 対象のオブジェクト参照
     * @return 生成または取得した org.omg.CORBA.Object オブジェクト
     */
    @Override
    org.omg.CORBA.Object narrowPeer(org.omg.CORBA.Object reference) {
        return OutPortCspHelper.narrow(reference);
    }

    /**
     * Receives one frame. Returns null on timeout, disconnect or CORBA failure.
     * Only one read or selection may be active on this port at a time.
     */
    public byte[] readCdr(long timeoutMillis) throws InterruptedException {
        CSPManager.SelectedInput result = CSPManager.readOne(this, timeoutMillis);
        return result == null ? null : result.getFrame();
    }

    /**
     * {@.ja
     * 現在の接続とメタデータを保持して受信操作を登録します。
     * }
     *
     * @param requested 呼び出し元が選択を要求したポート
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    synchronized boolean beginRead(CSPManager.Selection requested) {
        if (selection != null) {
            throw new IllegalStateException("A CSP read is already active");
        }
        OutPortCsp remote = (OutPortCsp) peer();
        InputMetadata connection = inputMetadata();
        if (remote == null || !acceptEvent(connection.event)) {
            return false;
        }
        try {
            readEndpoint = InPortCspHelper.unchecked_narrow(localEndpoint());
        } catch (Exception e) {
            return false;
        }
        selection = requested;
        readPeer = remote;
        metadata = connection;
        return true;
    }

    /**
     * {@.ja
     * 相手の送信準備を確認し、準備済みなら CDR フレームを取得します。
     * }
     *
     * @param requested 呼び出し元が選択を要求したポート
     * @param retry 保留した操作の再試行かどうか
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    boolean probeRead(CSPManager.Selection requested, boolean retry) {
        OutPortCsp remote;
        InPortCsp local;
        InputMetadata connection;
        synchronized (this) {
            if (readPeer != peer()) {
                requested.release(this);
                return false;
            }
            if (!requested.claim(this)) {
                return true;
            }
            remote = readPeer;
            local = readEndpoint;
            connection = metadata;
        }
        boolean transferStarted = false;
        try {
            if (remote.is_readable(retry, local) == Readiness.READY) {
                OctetSeqHolder frame = new OctetSeqHolder();
                transferStarted = true;
                PortStatus status = remote.get(frame);
                if (status == PortStatus.PORT_OK) {
                    requested.complete(this, frame.value, connection);
                } else if (status == PortStatus.UNKNOWN_ERROR) {
                    requested.close();
                }
            }
            return true;
        } catch (SystemException e) {
            if (transferStarted) {
                requested.close();
            }
            return false;
        } finally {
            requested.release(this);
        }
    }

    /**
     * {@.ja
     * 対象の受信操作と未完了の予約を解除します。
     * }
     *
     * @param requested 呼び出し元が選択を要求したポート
     */
    synchronized void endRead(CSPManager.Selection requested) {
        if (selection == requested) {
            selection = null;
            readPeer = null;
            readEndpoint = null;
            pushReserved = false;
            metadata = null;
        }
    }

    /**
     * {@.ja
     * 通常の CSP 入力ではイベント名による絞り込みを行いません。
     * }
     *
     * @param event 処理対象のイベント
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    boolean acceptEvent(String event) {
        return true;
    }
}
