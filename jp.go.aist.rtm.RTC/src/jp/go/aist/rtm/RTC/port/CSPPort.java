package jp.go.aist.rtm.RTC.port;

import java.util.concurrent.TimeUnit;
import org.omg.CORBA.Any;
import org.omg.CORBA.SystemException;
import org.omg.PortableServer.Servant;

import jp.go.aist.rtm.Constants;
import RTC.ConnectorProfile;
import RTC.ConnectorProfileHolder;
import RTC.ReturnCode_t;
import _SDOPackage.NVListHolder;
import _SDOPackage.NameValue;
import jp.go.aist.rtm.RTC.util.CORBA_SeqUtil;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.ORBUtil;
import jp.go.aist.rtm.RTC.util.POAUtil;

/** Common connector negotiation and lifetime for CSP channel ports. */
abstract class CSPPort extends PortBase {
    private static final String PREFIX = "dataport.csp_channel.";
    private final String localRole;
    private final String peerRole;
    private String connectorId;
    private org.omg.CORBA.Object peer;
    private Servant servant;
    private InputMetadata inputMetadata;

    /**
     * {@.ja
     * CSP フレームをイベントに変換するための接続情報を保持します。
     * }
     */
    static final class InputMetadata {
        final String event;
        final boolean littleEndian;

        /**
         * {@.ja
         * コネクタ設定からイベント名と CDR のバイト順を取得します。
         * }
         *
         * @param properties 参照するプロパティ
         */
        InputMetadata(NVListHolder properties) {
            String name = NVUtil.toString(properties, "dataport.fsm_event_name");
            event = name.isEmpty() ? NVUtil.toString(properties, "fsm_event_name") : name;
            String endian = NVUtil.toString(properties, "dataport.serializer.cdr.endian");
            String selected = endian.split(",", -1)[0].trim();
            littleEndian = selected.isEmpty() ? !Constants.JACORB : "little".equalsIgnoreCase(selected);
        }
    }

    /**
     * {@.ja
     * 方向とデータ型を指定し、CSP ポートの接続情報を初期化します。
     * }
     *
     * @param name 対象を識別する名前
     * @param localRole 自側の接続ロール
     * @param peerRole 通信相手の接続ロール
     * @param portType ポートの種別
     * @param dataType ポートが扱うデータ型
     */
    CSPPort(String name, String localRole, String peerRole, String portType, String dataType) {
        super(name);
        this.localRole = localRole;
        this.peerRole = peerRole;
        appendProperty("port.port_type", portType);
        appendProperty("dataport.interface_type", "csp_channel");
        appendProperty("dataport.dataflow_type", "duplex");
        appendProperty("dataport.marshaling_type", "cdr");
        appendProperty("dataport.data_type", dataType);
    }

    /**
     * {@.ja
     * このポートの方向に対応する CORBA サーバントを作ります。
     * }
     *
     * @return 生成または取得した Servant オブジェクト
     */
    abstract Servant newEndpoint();
    /**
     * {@.ja
     * 相手の CORBA 参照をポートの方向に対応する型に変換します。
     * }
     *
     * @param reference 対象のオブジェクト参照
     * @return 生成または取得した org.omg.CORBA.Object オブジェクト
     */
    abstract org.omg.CORBA.Object narrowPeer(org.omg.CORBA.Object reference);

    /**
     * {@.ja
     * 接続条件を検証し、ローカルエンドポイントの参照を接続プロファイルに追加します。
     * }
     *
     * @param holder 値の受け渡しに用いるホルダー
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    protected synchronized ReturnCode_t publishInterfaces(ConnectorProfileHolder holder) {
        ConnectorProfile profile = holder.value;
        NVListHolder properties = new NVListHolder(profile.properties);
        try {
            if (profile.ports.length != 2
                    || !accept(properties, "dataport.interface_type", "csp_channel")
                    || !accept(properties, "dataport.dataflow_type", "duplex")
                    || !accept(properties, "dataport.marshaling_type", "cdr")) {
                return ReturnCode_t.BAD_PARAMETER;
            }
            if (connectorId != null) {
                return ReturnCode_t.PRECONDITION_NOT_MET;
            }
            servant = newEndpoint();
            org.omg.CORBA.Object reference = POAUtil.getRef(servant);
            String ior = ORBUtil.getOrb().object_to_string(reference);
            CORBA_SeqUtil.push_back(properties, NVUtil.newNVString(PREFIX + localRole + "_ior", ior));
            Any referenceValue = ORBUtil.getOrb().create_any();
            referenceValue.insert_Object(reference);
            CORBA_SeqUtil.push_back(properties, new NameValue(PREFIX + localRole + "_ref", referenceValue));
            profile.properties = properties.value;
            connectorId = profile.connector_id;
            return ReturnCode_t.RTC_OK;
        } catch (Exception e) {
            releaseEndpoint();
            return ReturnCode_t.RTC_ERROR;
        }
    }

    /**
     * {@.ja
     * 既存の接続設定を検証し、設定がなければ既定値を追加します。
     * }
     *
     * @param properties 参照するプロパティ
     * @param key 設定またはデータを検索するキー
     * @param expected 照合に使う期待値
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    private static boolean accept(NVListHolder properties, String key, String expected) {
        int index = NVUtil.find_index(properties, key);
        if (index < 0) {
            CORBA_SeqUtil.push_back(properties, NVUtil.newNVString(key, expected));
            return true;
        }
        return expected.equals(properties.value[index].value.extract_string());
    }

    /**
     * {@.ja
     * 接続プロファイルから相手のエンドポイントを取得します。
     * }
     *
     * @param holder 値の受け渡しに用いるホルダー
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    protected ReturnCode_t subscribeInterfaces(ConnectorProfileHolder holder) {
        ConnectorProfile profile = holder.value;
        NVListHolder properties = new NVListHolder(profile.properties);
        try {
            int index = NVUtil.find_index(properties, PREFIX + peerRole + "_ior");
            org.omg.CORBA.Object reference;
            if (index >= 0) {
                reference = ORBUtil.getOrb().string_to_object(properties.value[index].value.extract_string());
            } else {
                index = NVUtil.find_index(properties, PREFIX + peerRole + "_ref");
                if (index < 0) {
                    return ReturnCode_t.BAD_PARAMETER;
                }
                reference = properties.value[index].value.extract_Object();
            }
            org.omg.CORBA.Object endpoint = narrowPeer(reference);
            synchronized (this) {
                if (endpoint == null || !profile.connector_id.equals(connectorId)) {
                    return ReturnCode_t.PRECONDITION_NOT_MET;
                }
                peer = endpoint;
                inputMetadata = new InputMetadata(properties);
            }
            return ReturnCode_t.RTC_OK;
        } catch (SystemException e) {
            return ReturnCode_t.BAD_PARAMETER;
        }
    }

    /**
     * {@.ja
     * 該当する接続情報と CORBA エンドポイントを解放します。
     * }
     *
     * @param profile 処理対象のプロファイル
     */
    @Override
    protected synchronized void unsubscribeInterfaces(ConnectorProfile profile) {
        if (profile.connector_id.equals(connectorId)) {
            connectorId = null;
            peer = null;
            inputMetadata = null;
            releaseEndpoint();
            notifyAll();
        }
    }

    /**
     * {@.ja
     * 接続に使ったサーバントを POA から解除します。
     * }
     */
    private void releaseEndpoint() {
        if (servant != null) {
            try {
                org.omg.PortableServer.POA poa = servant._default_POA();
                poa.deactivate_object(poa.servant_to_id(servant));
            } catch (org.omg.PortableServer.POAPackage.ServantNotActive
                     | org.omg.PortableServer.POAPackage.ObjectNotActive
                     | org.omg.PortableServer.POAPackage.WrongPolicy ignored) {
                // A failed activation can leave no object to deactivate.
            } finally {
                servant = null;
            }
        }
    }

    /**
     * {@.ja
     * 現在接続している相手側の CORBA 参照を取得します。
     * }
     *
     * @return 生成または取得した org.omg.CORBA.Object オブジェクト
     */
    final synchronized org.omg.CORBA.Object peer() {
        return peer;
    }

    /**
     * {@.ja
     * 通常ポートの内部で使用した CSP ポートのサーバントを POA から解除します。
     * }
     */
    final void closeDelegate() {
        try {
            org.omg.PortableServer.POA poa = _default_POA();
            poa.deactivate_object(poa.servant_to_id(this));
        } catch (org.omg.PortableServer.POAPackage.ServantNotActive
                 | org.omg.PortableServer.POAPackage.ObjectNotActive
                 | org.omg.PortableServer.POAPackage.WrongPolicy ignored) {
            // A failed negotiation may already have removed the servant.
        }
    }

    /**
     * {@.ja
     * 現在の接続で使用するイベント名とバイト順を取得します。
     * }
     *
     * @return 生成または取得した InputMetadata オブジェクト
     */
    final synchronized InputMetadata inputMetadata() {
        return inputMetadata;
    }

    /**
     * {@.ja
     * 指定したサーバントが現在の有効なエンドポイントかを判定します。
     * }
     *
     * @param endpoint 接続先エンドポイント
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    final synchronized boolean isCurrentEndpoint(Servant endpoint) {
        return servant == endpoint && peer != null;
    }

    /**
     * {@.ja
     * 現在のローカルサーバントの CORBA 参照を取得します。
     * }
     *
     * @return 生成または取得した org.omg.CORBA.Object オブジェクト
     * @throws Exception 処理中にエラーが発生した場合
     */
    final synchronized org.omg.CORBA.Object localEndpoint() throws Exception {
        return servant == null ? null : servant._default_POA().servant_to_reference(servant);
    }

    /**
     * {@.ja
     * 待機時間から単調時計上の期限を計算します。
     * }
     *
     * @param timeoutMillis 待機時間（ミリ秒）
     * @return 取得または計算した値
     */
    static long deadline(long timeoutMillis) {
        if (timeoutMillis < 0) {
            throw new IllegalArgumentException("timeoutMillis must be nonnegative");
        }
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    }

    /**
     * {@.ja
     * CSP の待ち合わせはコネクタごとに行うため、ポートの有効化では操作しません。
     * }
     */
    @Override
    public void activateInterfaces() {
    }

    /**
     * {@.ja
     * CSP の待ち合わせはコネクタごとに行うため、ポートの無効化では操作しません。
     * }
     */
    @Override
    public void deactivateInterfaces() {
    }
}
