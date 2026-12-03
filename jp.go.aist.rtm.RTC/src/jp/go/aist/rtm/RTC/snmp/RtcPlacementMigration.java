package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.omg.CORBA.ORB;
import org.omg.CORBA.SystemException;

import RTC.ComponentProfile;
import RTC.ConnectorProfile;
import RTC.ConnectorProfileHolder;
import RTC.ExecutionContext;
import RTC.LifeCycleState;
import RTC.PortService;
import RTC.ReturnCode_t;
import RTC.RTObject;
import RTM.Manager;
import _SDOPackage.Configuration;
import _SDOPackage.ConfigurationSet;
import _SDOPackage.InterfaceNotImplemented;
import _SDOPackage.InternalError;
import _SDOPackage.InvalidParameter;
import _SDOPackage.NVListHolder;
import _SDOPackage.NameValue;
import _SDOPackage.NotAvailable;
import jp.go.aist.rtm.RTC.util.CORBA_RTCUtil;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.Properties;

/** Replaces one active RTC and keeps the old instance available for recovery. */
final class RtcPlacementMigration {
    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private RtcPlacementMigration() {
    }

    /**
     * {@.ja
     * 移行元マネージャーと RTC の組を読み取り、形式と重複を検証します。
     * }
     *
     * @param sources 処理対象データの取得元一覧
     * @return 処理結果を格納したコレクション
     */
    static List<String> origins(String sources) {
        List<String> origins = new ArrayList<>();
        Set<String> unique = new HashSet<>();
        for (String entry : sources.split(",", -1)) {
            String origin = entry.trim();
            if (!origin.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+") || !unique.add(origin)) {
                throw new IllegalArgumentException("Invalid or duplicate migration source: " + origin);
            }
            origins.add(origin);
        }
        return origins;
    }

    /**
     * {@.ja
     * 移行元と計画の対応を検証し、適用時は複数 RTC を順に移行します。
     * }
     *
     * @param config 処理に使用する設定
     * @param assignments RTC の配置割り当て
     * @param sources 処理対象データの取得元一覧
     * @param apply 変更を実際に適用するかどうか
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static void moveBatch(Properties config, List<RtcPlacementPlanner.Assignment> assignments,
                          String sources, boolean apply) throws IOException {
        List<String> origins = origins(sources);
        if (origins.size() != assignments.size()) {
            throw new IllegalArgumentException("The number of migration sources must match snmp.placement.rtcs");
        }
        Set<String> sourceNames = new HashSet<>();
        for (String origin : origins) {
            sourceNames.add(origin.substring(origin.indexOf('/') + 1));
        }
        for (int i = 0; i < assignments.size(); i++) {
            if (sourceNames.contains(assignments.get(i).instance)) {
                throw new IllegalArgumentException("Destination RTC names must differ from all migration source names");
            }
            move(config, Collections.singletonList(assignments.get(i)), origins.get(i), false);
        }
        if (!apply) {
            return;
        }
        List<String> completed = new ArrayList<>();
        for (int i = 0; i < assignments.size(); i++) {
            try {
                move(config, Collections.singletonList(assignments.get(i)), origins.get(i), true);
                RtcPlacementPlanner.Assignment item = assignments.get(i);
                completed.add(origins.get(i) + " -> " + item.manager + "/" + item.instance);
            } catch (IOException e) {
                if (completed.isEmpty()) {
                    throw e;
                }
                throw new IOException(e.getMessage() + ". Completed moves: " + String.join(", ", completed), e);
            }
        }
    }

    /**
     * {@.ja
     * 移行先の準備を行い、設定と接続を引き継いで 1 台の RTC を切り替えます。
     * }
     *
     * @param config 処理に使用する設定
     * @param assignments RTC の配置割り当て
     * @param source 処理対象データの取得元
     * @param apply 変更を実際に適用するかどうか
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void move(Properties config, List<RtcPlacementPlanner.Assignment> assignments,
                     String source, boolean apply) throws IOException {
        String[] origin = source.split("/", -1);
        if (origin.length != 2 || !origin[0].matches("[A-Za-z0-9_.-]+")
                || !origin[1].matches("[A-Za-z0-9_.-]+") || assignments.size() != 1) {
            throw new IllegalArgumentException("--move-from requires manager/instance and exactly one destination RTC");
        }
        RtcPlacementPlanner.Assignment item = assignments.get(0);
        if (origin[0].equals(item.manager) || origin[1].equals(item.instance)) {
            throw new IllegalArgumentException("Migration requires a different manager and destination instance name");
        }
        if (!RtcPlacementLink.read(config, assignments).isEmpty()) {
            throw new IllegalArgumentException("Migration uses the source RTC's existing connections");
        }
        String argument = RtcPlacementDeployment.createArgument(config, item);
        if (!apply) {
            return;
        }
        String destination = item.manager + "/" + item.instance;
        ORB orb = ORB.init(new String[0], null);
        try {
            Manager originManager = RtcPlacementDeployment.resolveManager(orb, config, origin[0]);
            Manager targetManager = RtcPlacementDeployment.resolveManager(orb, config, item.manager);
            if (originManager._is_equivalent(targetManager)) {
                throw new IOException("Migration requires two distinct CORBA managers");
            }
            RTObject previous = find(originManager, origin[1]);
            requireType(previous, origin[1], item.type);
            ExecutionContext previousContext = context(previous, LifeCycleState.ACTIVE_STATE);
            ConfigurationSet active = previous.get_configuration().get_active_configuration_set();
            List<Connection> links = connections(previous, origin[1]);
            if (find(targetManager, item.instance) != null) {
                throw new IOException("Destination RTC already exists");
            }

            RTObject replacement = targetManager.create_component(argument);
            requireType(replacement, item.instance, item.type);
            ExecutionContext replacementContext = context(replacement, LifeCycleState.INACTIVE_STATE);
            copyConfiguration(active, replacement.get_configuration());
            for (Connection link : links) {
                link.prepare(replacement, item.instance);
            }
            cutOver(previous, previousContext, replacement, replacementContext, links);
        } catch (SystemException | InterfaceNotImplemented | NotAvailable | InternalError | InvalidParameter e) {
            throw new IOException(source + " -> " + destination + ": CORBA or configuration operation failed ("
                    + e.getClass().getSimpleName() + "); inspect both managers", e);
        } catch (IOException e) {
            throw new IOException(source + " -> " + destination + ": " + e.getMessage(), e);
        } finally {
            orb.destroy();
        }
    }

    /**
     * {@.ja
     * 移行元を停止して接続を切り替え、失敗時に移行元の復旧を試みます。
     * }
     *
     * @param previous 前回の状態または計測値
     * @param previousContext 変更前の実行コンテキスト
     * @param replacement 置き換えに使用する対象
     * @param replacementContext 置換後の実行コンテキスト
     * @param links 対象の RTC 間接続一覧
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void cutOver(RTObject previous, ExecutionContext previousContext, RTObject replacement,
                                ExecutionContext replacementContext, List<Connection> links) throws IOException {
        List<Connection> attempted = new ArrayList<>();
        boolean startAttempted = false;
        boolean startRejected = false;
        boolean sourceStopped = false;
        try {
            transition(previous, previousContext, false);
            sourceStopped = true;
            for (Connection link : links) {
                attempted.add(link);
                check(link.oldPorts[0].disconnect(link.oldId), "disconnect " + link.name);
                link.connect(link.newPorts, link.newId);
            }
            startAttempted = true;
            ReturnCode_t status = replacementContext.activate_component(replacement);
            startRejected = status != ReturnCode_t.RTC_OK;
            check(status, "activate RTC");
            awaitState(replacement, replacementContext, true);
        } catch (IOException | SystemException failure) {
            try {
                if (startAttempted) {
                    LifeCycleState state = replacementContext.get_component_state(replacement);
                    if (state == LifeCycleState.ACTIVE_STATE) {
                        transition(replacement, replacementContext, false);
                    } else if (state != LifeCycleState.ERROR_STATE
                            && !(startRejected && state == LifeCycleState.INACTIVE_STATE)) {
                        // An asynchronous activation may still be pending.
                        throw new IOException("replacement activation state is uncertain");
                    }
                }
                for (int i = attempted.size() - 1; i >= 0; --i) {
                    attempted.get(i).restore();
                }
                LifeCycleState state = previousContext.get_component_state(previous);
                if (state == LifeCycleState.INACTIVE_STATE) {
                    transition(previous, previousContext, true);
                } else if (state != LifeCycleState.ACTIVE_STATE) {
                    throw new IOException("source RTC is not in a recoverable lifecycle state");
                } else if (!sourceStopped) {
                    throw new IOException("source deactivation could still be pending; its connections were untouched");
                }
            } catch (IOException | SystemException recovery) {
                IOException error = new IOException("cutover failed; automatic recovery incomplete: "
                        + recovery.getMessage(), failure);
                error.addSuppressed(recovery);
                throw error;
            }
            throw new IOException("cutover failed; source RTC and its connections restored: " + failure.getMessage(),
                    failure);
        }
    }

    /**
     * {@.ja
     * 状態遷移を要求し、実行コンテキストを照会して結果を確認します。
     * }
     *
     * @param rtc 対象 RTC
     * @param context 対象の実行コンテキスト
     * @param activate 起動または活性化を行うかどうか
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void transition(RTObject rtc, ExecutionContext context, boolean activate) throws IOException {
        check(activate ? context.activate_component(rtc) : context.deactivate_component(rtc),
                activate ? "activate RTC" : "deactivate RTC");
        awaitState(rtc, context, activate);
    }

    /**
     * {@.ja
     * 実行コンテキストが目標状態を返すまで期限付きで待機します。
     * }
     *
     * @param rtc 対象 RTC
     * @param context 対象の実行コンテキスト
     * @param activate 起動または活性化を行うかどうか
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void awaitState(RTObject rtc, ExecutionContext context, boolean activate) throws IOException {
        LifeCycleState expected = activate ? LifeCycleState.ACTIVE_STATE : LifeCycleState.INACTIVE_STATE;
        String action = activate ? "activate RTC" : "deactivate RTC";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (;;) {
            LifeCycleState state = context.get_component_state(rtc);
            if (state == expected) {
                return;
            }
            if (state == LifeCycleState.ERROR_STATE || System.nanoTime() - deadline >= 0) {
                throw new IOException(action + " did not reach the expected lifecycle state");
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(action + " interrupted", e);
            }
        }
    }

    /**
     * {@.ja
     * 移行に使用できる所有実行コンテキストと RTC の状態を検証します。
     * }
     *
     * @param rtc 対象 RTC
     * @param state 処理対象の状態
     * @return 生成または取得した ExecutionContext オブジェクト
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static ExecutionContext context(RTObject rtc, LifeCycleState state) throws IOException {
        ExecutionContext[] owned = rtc.get_owned_contexts();
        if (owned.length != 1 || owned[0] == null || rtc.get_participating_contexts().length != 0
                || owned[0].get_component_state(rtc) != state) {
            throw new IOException(rtc.get_component_profile().instance_name
                    + " must have one owned execution context in the expected state and no participating contexts");
        }
        return owned[0];
    }

    /**
     * {@.ja
     * マネージャーから指定インスタンス名の RTC を検索します。
     * }
     *
     * @param manager 対象の RTC マネージャー
     * @param name 対象を識別する名前
     * @return 生成または取得した RTObject オブジェクト
     */
    private static RTObject find(Manager manager, String name) {
        for (RTObject rtc : manager.get_components()) {
            if (name.equals(rtc.get_component_profile().instance_name)) {
                return rtc;
            }
        }
        return null;
    }

    /**
     * {@.ja
     * 移行対象の RTC が存在し、インスタンス名と型が一致することを確認します。
     * }
     *
     * @param rtc 対象 RTC
     * @param name 対象を識別する名前
     * @param type 対象を識別する型または種別
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void requireType(RTObject rtc, String name, String type) throws IOException {
        ComponentProfile profile = rtc == null ? null : rtc.get_component_profile();
        if (profile == null || !name.equals(profile.instance_name) || !type.equals(profile.type_name)) {
            throw new IOException(name + " is unavailable or does not match RTC type " + type);
        }
    }

    /**
     * {@.ja
     * 移行元のアクティブな設定セットを移行先で作成または更新して選択します。
     * }
     *
     * @param active 活性化状態
     * @param target 処理対象
     * @throws IOException 通信または入出力の処理に失敗した場合
     * @throws NotAvailable 対象の実行コンテキストを利用できない場合
     * @throws InternalError 実行コンテキストの内部処理に失敗した場合
     * @throws InvalidParameter 指定したパラメーターが無効な場合
     */
    private static void copyConfiguration(ConfigurationSet active, Configuration target)
            throws IOException, NotAvailable, InternalError, InvalidParameter {
        boolean exists = false;
        for (ConfigurationSet set : target.get_configuration_sets()) {
            exists |= active.id.equals(set.id);
        }
        boolean written = exists ? target.set_configuration_set_values(active) : target.add_configuration_set(active);
        if (!written || !target.activate_configuration_set(active.id)) {
            throw new IOException("Destination rejected the source configuration set " + active.id);
        }
    }

    /**
     * {@.ja
     * 移行対象 RTC の接続を列挙し、切り替えに必要な情報を保存します。
     * }
     *
     * @param previous 前回の状態または計測値
     * @param instance 対象インスタンス
     * @return 処理結果を格納したコレクション
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static List<Connection> connections(RTObject previous, String instance) throws IOException {
        Map<String, Connection> links = new LinkedHashMap<>();
        for (PortService port : previous.get_ports()) {
            for (ConnectorProfile profile : port.get_connector_profiles()) {
                if (!links.containsKey(profile.connector_id)) {
                    links.put(profile.connector_id, new Connection(profile, port, instance));
                }
            }
        }
        return new ArrayList<>(links.values());
    }

    /**
     * {@.ja
     * CORBA 操作の戻り値を確認し、失敗を例外として返します。
     * }
     *
     * @param status 操作が返したステータスコード
     * @param action 実行する操作
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void check(ReturnCode_t status, String action) throws IOException {
        if (status != ReturnCode_t.RTC_OK) {
            throw new IOException(action + " failed: " + status);
        }
    }

    /**
     * {@.ja
     * 切り替えと復旧に必要なコネクタ情報を保持します。
     * }
     */
    private static final class Connection {
        final String name;
        final String oldId;
        final String newId = UUID.randomUUID().toString();
        final PortService[] oldPorts;
        final NameValue[] properties;
        final int moving;
        final String localName;
        PortService[] newPorts;

        /**
         * {@.ja
         * 移行元のコネクタの互換性を確認し、エンドポイントと設定を保持します。
         * }
         *
         * @param profile 処理対象のプロファイル
         * @param source 処理対象データの取得元
         * @param instance 対象インスタンス
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        Connection(ConnectorProfile profile, PortService source, String instance) throws IOException {
            name = profile.name;
            oldId = profile.connector_id;
            oldPorts = profile.ports;
            NVListHolder values = new NVListHolder(profile.properties);
            String flow = NVUtil.toString(values, "dataport.dataflow_type");
            if (oldId.isEmpty() || oldPorts.length != 2 || !("push".equals(flow) || "pull".equals(flow))
                    || !"corba_cdr".equals(NVUtil.toString(values, "dataport.interface_type"))) {
                throw new IOException("Unsupported connection for migration: " + name);
            }
            moving = oldPorts[0]._is_equivalent(source) ? 0 : 1;
            String sourceName = source.get_port_profile().name;
            if (!oldPorts[moving]._is_equivalent(source) || !sourceName.startsWith(instance + ".")
                    || oldPorts[1 - moving].get_port_profile().owner._is_equivalent(source.get_port_profile().owner)) {
                throw new IOException("Migration requires connections to other RTCs: " + name);
            }
            localName = sourceName.substring(instance.length() + 1);
            List<NameValue> copy = new ArrayList<>();
            for (NameValue property : profile.properties) {
                if (!property.name.startsWith("dataport.corba_cdr.")) {
                    copy.add(property);
                }
            }
            properties = copy.toArray(new NameValue[0]);
        }

        /**
         * {@.ja
         * 移行先のポートの互換性を確認し、切り替え先のポート列を構成します。
         * }
         *
         * @param replacement 置き換えに使用する対象
         * @param instance 対象インスタンス
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        void prepare(RTObject replacement, String instance) throws IOException {
            PortService port = CORBA_RTCUtil.get_port_by_name(replacement, instance + "." + localName);
            if (port == null || port.get_connector_profiles().length != 0
                    || !portProperty(port, "port.port_type").equals(portProperty(oldPorts[moving], "port.port_type"))
                    || !portProperty(port, "dataport.data_type").equals(portProperty(oldPorts[moving], "dataport.data_type"))) {
                throw new IOException("Destination port is missing, already connected or incompatible: " + localName);
            }
            newPorts = oldPorts.clone();
            newPorts[moving] = port;
        }

        /**
         * {@.ja
         * 保存済みの設定を使用して指定のポート間に接続します。
         * }
         *
         * @param ports 処理対象のポート一覧
         * @param id 照合または識別に使う ID
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        void connect(PortService[] ports, String id) throws IOException {
            ConnectorProfileHolder profile = new ConnectorProfileHolder(
                    new ConnectorProfile(name, id, ports.clone(), properties.clone()));
            check(ports[0].connect(profile), "connect " + name);
        }

        /**
         * {@.ja
         * 移行先の接続を取り除き、必要なら移行元の接続を再作成します。
         * }
         *
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        void restore() throws IOException {
            removeIfPresent(newPorts[0], newId);
            removeIfPresent(newPorts[1], newId);
            boolean first = contains(oldPorts[0], oldId);
            boolean second = contains(oldPorts[1], oldId);
            if (!first || !second) {
                removeIfPresent(oldPorts[0], oldId);
                removeIfPresent(oldPorts[1], oldId);
                connect(oldPorts, oldId);
            }
        }

        /**
         * {@.ja
         * ポートプロファイルから指定した文字列プロパティを取得します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @param key 設定またはデータを検索するキー
         * @return 生成または取得した文字列
         */
        private static String portProperty(PortService port, String key) {
            return NVUtil.toString(new NVListHolder(port.get_port_profile().properties), key);
        }

        /**
         * {@.ja
         * 指定したコネクタが現在も存在する場合は切断します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @param id 照合または識別に使う ID
         * @throws IOException 通信または入出力の処理に失敗した場合
         */
        private static void removeIfPresent(PortService port, String id) throws IOException {
            if (contains(port, id)) {
                check(port.disconnect(id), "disconnect " + id);
            }
        }

        /**
         * {@.ja
         * 指定したコネクタ ID がポートに登録されているかを判定します。
         * }
         *
         * @param port 対象ポートまたは通信ポート番号
         * @param id 照合または識別に使う ID
         * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
         */
        private static boolean contains(PortService port, String id) {
            for (ConnectorProfile profile : port.get_connector_profiles()) {
                if (id.equals(profile.connector_id)) {
                    return true;
                }
            }
            return false;
        }
    }
}
