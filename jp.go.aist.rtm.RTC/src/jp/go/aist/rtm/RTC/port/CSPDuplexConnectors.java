package jp.go.aist.rtm.RTC.port;

import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.function.Supplier;

import RTC.ConnectorProfile;
import RTC.ConnectorProfileHolder;
import RTC.ReturnCode_t;
import _SDOPackage.NVListHolder;
import jp.go.aist.rtm.RTC.util.NVUtil;

/** Holds CSP endpoints associated with a regular data port's connector IDs. */
final class CSPDuplexConnectors<P extends CSPPort> {
    private final Map<String, P> endpoints = new ConcurrentHashMap<>();

    /**
     * {@.ja
     * コネクタが CSP の双方向接続を要求しているか判定します。
     * }
     *
     * @param profile 処理対象のプロファイル
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    static boolean matches(ConnectorProfile profile) {
        NVListHolder values = new NVListHolder(profile.properties);
        return "duplex".equals(NVUtil.toString(values, "dataport.dataflow_type"))
                && "csp_channel".equals(NVUtil.toString(values, "dataport.interface_type"));
    }

    /**
     * {@.ja
     * コネクタ用の CSP エンドポイントを作成して接続プロファイルに公開します。
     * }
     *
     * @param profile 処理対象のプロファイル
     * @param factory オブジェクトの生成を担当するファクトリー
     * @return RTC の処理結果を示す戻りコード
     */
    ReturnCode_t publish(ConnectorProfileHolder profile, Supplier<P> factory) {
        P endpoint = factory.get();
        if (endpoints.putIfAbsent(profile.value.connector_id, endpoint) != null) {
            endpoint.closeDelegate();
            return ReturnCode_t.PRECONDITION_NOT_MET;
        }
        ReturnCode_t result = endpoint.publishInterfaces(profile);
        if (result != ReturnCode_t.RTC_OK) {
            close(profile.value);
        }
        return result;
    }

    /**
     * {@.ja
     * 公開された相手側エンドポイントを取得して接続します。
     * }
     *
     * @param profile 処理対象のプロファイル
     * @return RTC の処理結果を示す戻りコード
     */
    ReturnCode_t subscribe(ConnectorProfileHolder profile) {
        P endpoint = find(profile.value.connector_id);
        if (endpoint == null) {
            return ReturnCode_t.PRECONDITION_NOT_MET;
        }
        ReturnCode_t result = endpoint.subscribeInterfaces(profile);
        if (result != ReturnCode_t.RTC_OK) {
            close(profile.value);
        }
        return result;
    }

    /**
     * {@.ja
     * コネクタ ID に対応するエンドポイントを取得します。
     * }
     *
     * @param id 照合または識別に使う ID
     * @return 生成または取得した P オブジェクト
     */
    P find(String id) {
        return endpoints.get(id);
    }

    /**
     * {@.ja
     * コネクタに関連付けたエンドポイントを解除して解放します。
     * }
     *
     * @param profile 処理対象のプロファイル
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    boolean close(ConnectorProfile profile) {
        P endpoint = endpoints.remove(profile.connector_id);
        if (endpoint == null) {
            return false;
        }
        endpoint.unsubscribeInterfaces(profile);
        endpoint.closeDelegate();
        return true;
    }
}
