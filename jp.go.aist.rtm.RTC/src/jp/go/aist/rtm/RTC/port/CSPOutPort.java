package jp.go.aist.rtm.RTC.port;

import java.util.Objects;
import org.omg.CORBA.SystemException;
import org.omg.PortableServer.Servant;

import CSP.InPortCsp;
import CSP.InPortCspHelper;
import CSP.OutPortCspPOA;
import CSP.Readiness;
import RTC.OctetSeqHolder;
import RTC.PortStatus;
import _SDOPackage.NameValue;

/** A CSP output that exchanges serialized CDR frames with one peer. */
public final class CSPOutPort extends CSPPort {
    private static final NameValue[] NO_OPTIONS = new NameValue[0];
    private CSPManager.Selection selection;
    private InPortCsp writePeer;
    private boolean pullReserved;
    private byte[] pending;

    /**
     * {@.ja
     * データ型を指定して CSP 出力ポートを作ります。
     * }
     *
     * @param name 対象を識別する名前
     * @param dataType ポートが扱うデータ型
     */
    public CSPOutPort(String name, String dataType) {
        super(name, "outport", "inport", "DataOutPort", dataType);
    }

    /**
     * {@.ja
     * 待ち合わせ中の受信から読み出せる CORBA 出力サーバントを作ります。
     * }
     *
     * @return 生成または取得した Servant オブジェクト
     */
    @Override
    Servant newEndpoint() {
        return new OutPortCspPOA() {
            /**
             * {@.ja
             * 予約済みの送信フレームを呼び出し元へ返します。
             * }
             *
             * @param data 処理対象のデータ
             * @return 生成または取得した PortStatus オブジェクト
             */
            @Override
            public PortStatus get(OctetSeqHolder data) {
                synchronized (CSPOutPort.this) {
                    data.value = new byte[0];
                    if (!isCurrentEndpoint(this) || !pullReserved || writePeer != peer()) {
                        return PortStatus.BUFFER_EMPTY;
                    }
                    pullReserved = false;
                    if (!selection.complete(CSPOutPort.this, null)) {
                        return PortStatus.BUFFER_EMPTY;
                    }
                    data.value = pending;
                    return PortStatus.PORT_OK;
                }
            }

            /**
             * {@.ja
             * 相手の受信に対して現在の送信フレームを予約できるかを判定します。
             * }
             *
             * @param retry 保留した操作の再試行かどうか
             * @param provider エンドポイントを公開するプロバイダー
             * @return 生成または取得した Readiness オブジェクト
             */
            @Override
            public Readiness is_readable(boolean retry, InPortCsp provider) {
                synchronized (CSPOutPort.this) {
                    if (!isCurrentEndpoint(this) || selection == null || writePeer != peer()
                            || !selection.claim(CSPOutPort.this)) {
                        return Readiness.NOT_READY;
                    }
                    pullReserved = true;
                    return Readiness.READY;
                }
            }
        };
    }

    /**
     * {@.ja
     * 相手の CORBA 参照を CSP 入力インターフェースに変換します。
     * }
     *
     * @param reference 対象のオブジェクト参照
     * @return 生成または取得した org.omg.CORBA.Object オブジェクト
     */
    @Override
    org.omg.CORBA.Object narrowPeer(org.omg.CORBA.Object reference) {
        return InPortCspHelper.narrow(reference);
    }

    /** Sends one frame. Only one write or selection may be active on this port. */
    public PortStatus writeCdr(byte[] frame, long timeoutMillis) throws InterruptedException {
        long deadline = deadline(timeoutMillis);
        CSPManager.Selection requested = new CSPManager.Selection();
        if (!beginWrite(requested, frame)) {
            return PortStatus.PORT_ERROR;
        }
        try {
            requested.open();
            boolean retry = false;
            PortStatus status;
            do {
                status = probeWrite(requested, retry);
                retry = true;
            } while (status == null && requested.awaitChange(deadline));
            if (requested.close() != null) {
                return PortStatus.PORT_OK;
            }
            return status == null ? PortStatus.BUFFER_TIMEOUT : status;
        } catch (InterruptedException e) {
            if (requested.close() == null) {
                throw e;
            }
            Thread.currentThread().interrupt();
            return PortStatus.PORT_OK;
        } finally {
            requested.close();
            endWrite(requested);
        }
    }

    /**
     * {@.ja
     * 現在の接続に対して選択候補の送信フレームを登録します。
     * }
     *
     * @param requested 呼び出し元が選択を要求したポート
     * @param frame 転送対象の CDR フレーム
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    synchronized boolean beginWrite(CSPManager.Selection requested, byte[] frame) {
        Objects.requireNonNull(frame, "frame");
        if (selection != null) {
            throw new IllegalStateException("A CSP write is already active");
        }
        InPortCsp remote = (InPortCsp) peer();
        if (remote == null) {
            return false;
        }
        pending = frame.clone();
        writePeer = remote;
        selection = requested;
        return true;
    }

    /** A null status means the candidate is still waiting. */
    PortStatus probeWrite(CSPManager.Selection requested, boolean retry) {
        InPortCsp remote;
        byte[] frame;
        synchronized (this) {
            if (writePeer != peer()) {
                requested.release(this);
                return PortStatus.PORT_ERROR;
            }
            if (!requested.claim(this)) {
                return null;
            }
            remote = writePeer;
            frame = pending;
        }
        boolean transferStarted = false;
        try {
            if (remote.is_writable(retry, NO_OPTIONS) != Readiness.READY) {
                return null;
            }
            transferStarted = true;
            PortStatus status = remote.put(frame);
            if (status == PortStatus.PORT_OK) {
                requested.complete(this, null);
            } else if (status == PortStatus.UNKNOWN_ERROR) {
                requested.close();
            }
            return status;
        } catch (SystemException e) {
            if (transferStarted) {
                requested.close();
                return PortStatus.UNKNOWN_ERROR;
            }
            return PortStatus.PORT_ERROR;
        } finally {
            requested.release(this);
        }
    }

    /**
     * {@.ja
     * 対象の送信操作と未完了の予約を解除します。
     * }
     *
     * @param requested 呼び出し元が選択を要求したポート
     */
    synchronized void endWrite(CSPManager.Selection requested) {
        if (selection == requested) {
            requested.release(this);
            selection = null;
            writePeer = null;
            pullReserved = false;
            pending = null;
        }
    }
}
