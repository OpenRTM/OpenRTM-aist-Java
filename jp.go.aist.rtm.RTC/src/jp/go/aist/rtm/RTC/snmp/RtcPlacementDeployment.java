package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.omg.CORBA.ORB;
import org.omg.CORBA.SystemException;

import RTC.ComponentProfile;
import RTC.ExecutionContext;
import RTC.LifeCycleState;
import RTC.ReturnCode_t;
import RTC.RTObject;
import RTM.Manager;
import RTM.ManagerHelper;
import _SDOPackage.NameValue;
import jp.go.aist.rtm.RTC.util.Properties;

/** Applies an explicitly approved placement plan to existing CORBA slave managers. */
final class RtcPlacementDeployment {
    private static final String CONFIG = "snmp.placement.";

    /**
     * {@.ja
     * インスタンス化を禁止します。
     * }
     */
    private RtcPlacementDeployment() {
    }

    /**
     * {@.ja
     * 生成引数と接続設定を検証し、適用時は RTC を生成して接続します。
     * }
     *
     * @param config 処理に使用する設定
     * @param assignments RTC の配置割り当て
     * @param apply 変更を実際に適用するかどうか
     * @param activate 起動または活性化を行うかどうか
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static void deploy(Properties config, List<RtcPlacementPlanner.Assignment> assignments, boolean apply,
                       boolean activate) throws IOException {
        List<String> arguments = new ArrayList<>(assignments.size());
        for (RtcPlacementPlanner.Assignment assignment : assignments) {
            arguments.add(createArgument(config, assignment));
        }
        List<RtcPlacementLink> links = RtcPlacementLink.read(config, assignments);
        if (!apply) {
            return;
        }

        ORB orb = ORB.init(new String[0], null);
        try {
            Map<String, Manager> targets = resolveTargets(orb, config, assignments);
            checkCollisions(targets, assignments);

            List<String> created = new ArrayList<>();
            Map<String, RTObject> components = new LinkedHashMap<>();
            for (int i = 0; i < assignments.size(); ++i) {
                RtcPlacementPlanner.Assignment assignment = assignments.get(i);
                Manager manager = targets.get(assignment.manager);
                try {
                    RTObject rtc = manager.create_component(arguments.get(i));
                    if (rtc == null) {
                        throw failure(assignment, created, "manager rejected creation");
                    }
                    ComponentProfile profile = rtc.get_component_profile();
                    if (profile == null || !assignment.instance.equals(profile.instance_name)
                            || !assignment.type.equals(profile.type_name)) {
                        throw failure(assignment, created, "returned RTC did not match the plan; check the target");
                    }
                    created.add(assignment.instance + "@" + assignment.manager);
                    components.put(assignment.instance, rtc);
                } catch (SystemException e) {
                    IOException failure = failure(assignment, created, "CORBA call failed; creation result is unknown");
                    failure.initCause(e);
                    throw failure;
                }
            }
            RtcPlacementLink.connect(links, components, created);
            if (activate) {
                activateComponents(new ArrayList<>(components.values()), created);
            }
        } finally {
            orb.destroy();
        }
    }

    /**
     * {@.ja
     * すべての対象で実行コンテキストを確認してから順にアクティブ化します。
     * }
     *
     * @param components 対象 RTC の一覧
     * @param created 新たに生成した RTC またはその一覧
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void activateComponents(List<RTObject> components, List<String> created) throws IOException {
        List<ExecutionContext> contexts = new ArrayList<>(components.size());
        List<String> accepted = new ArrayList<>();
        for (int i = 0; i < components.size(); ++i) {
            ExecutionContext[] owned;
            try {
                owned = components.get(i).get_owned_contexts();
            } catch (SystemException e) {
                throw activationFailure(created, accepted, i, "could not read owned execution contexts", e);
            }
            if (owned == null || owned.length == 0 || owned[0] == null) {
                throw activationFailure(created, accepted, i, "first owned execution context is unavailable", null);
            }
            contexts.add(owned[0]);
        }
        for (int i = 0; i < components.size(); ++i) {
            ReturnCode_t result;
            try {
                result = contexts.get(i).activate_component(components.get(i));
            } catch (SystemException e) {
                throw activationFailure(created, accepted, i, "CORBA call failed; activation result is unknown", e);
            }
            if (result != ReturnCode_t.RTC_OK) {
                throw activationFailure(created, accepted, i, "execution context returned " + result, null);
            }
            LifeCycleState state;
            try {
                state = contexts.get(i).get_component_state(components.get(i));
            } catch (SystemException e) {
                throw activationFailure(created, accepted, i, "activation accepted; could not read RTC state", e);
            }
            if (state == LifeCycleState.ERROR_STATE) {
                throw activationFailure(created, accepted, i, "RTC entered ERROR_STATE during activation", null);
            }
            accepted.add(created.get(i));
        }
    }

    /**
     * {@.ja
     * 生成済み・要求済みの RTC を含むアクティブ化エラーを作ります。
     * }
     *
     * @param created 新たに生成した RTC またはその一覧
     * @param accepted 処理または接続が受け付けられたかどうか
     * @param index 対象要素のインデックス
     * @param detail 結果またはエラーの詳細
     * @param cause 原因となった例外
     * @return 生成または取得した IOException オブジェクト
     */
    private static IOException activationFailure(List<String> created, List<String> accepted, int index,
                                                 String detail, SystemException cause) {
        return new IOException(created.get(index) + ": " + detail + ". RTCs created: " + String.join(", ", created)
                + ". Activation requests accepted: " + (accepted.isEmpty() ? "none" : String.join(", ", accepted)),
                cause);
    }

    /**
     * {@.ja
     * 配置先の参照を解決し、異なる名前で同じマネージャーが指定されていないことを確認します。
     * }
     *
     * @param orb CORBA オブジェクトを扱う ORB
     * @param config 処理に使用する設定
     * @param assignments RTC の配置割り当て
     * @return キーと対応する値のマッピング
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static Map<String, Manager> resolveTargets(ORB orb, Properties config,
                                                       List<RtcPlacementPlanner.Assignment> assignments)
            throws IOException {
        Map<String, Manager> targets = new LinkedHashMap<>();
        for (RtcPlacementPlanner.Assignment item : assignments) {
            if (targets.containsKey(item.manager)) {
                continue;
            }
            Manager manager = resolveManager(orb, config, item.manager);
            for (Manager other : targets.values()) {
                if (manager._is_equivalent(other)) {
                    throw new IOException("More than one configured target resolves to the same CORBA manager");
                }
            }
            targets.put(item.manager, manager);
        }
        return targets;
    }

    /**
     * {@.ja
     * 設定された CORBA 参照からスレーブマネージャーを取得します。
     * }
     *
     * @param orb CORBA オブジェクトを扱う ORB
     * @param config 処理に使用する設定
     * @param target 処理対象
     * @return 生成または取得した Manager オブジェクト
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    static Manager resolveManager(ORB orb, Properties config, String target) throws IOException {
        String key = CONFIG + "targets." + target + ".manager_ref";
        String reference = config.getProperty(key).trim();
        if (reference.isEmpty()) {
            throw new IllegalArgumentException(key + " is required for --apply");
        }
        try {
            Manager manager = ManagerHelper.narrow(orb.string_to_object(reference));
            if (manager == null || !isSlave(manager)) {
                throw new IOException("Placement target " + target + " must be a CORBA slave manager");
            }
            return manager;
        } catch (SystemException e) {
            throw new IOException("Could not resolve placement target " + target, e);
        }
    }

    /**
     * {@.ja
     * マネージャーの構成からスレーブかどうかを判定します。
     * }
     *
     * @param manager 対象の RTC マネージャー
     * @return 条件を満たすか処理が成功した場合は {@code true}、それ以外の場合は {@code false}
     */
    private static boolean isSlave(Manager manager) {
        for (NameValue property : manager.get_configuration()) {
            if ("manager.is_master".equals(property.name)) {
                return "NO".equalsIgnoreCase(property.value.extract_string().trim());
            }
        }
        return false;
    }

    /**
     * {@.ja
     * 生成前に配置先を照会し、既に存在する RTC 名との衝突を検出します。
     * }
     *
     * @param targets 処理対象の一覧
     * @param assignments RTC の配置割り当て
     * @throws IOException 通信または入出力の処理に失敗した場合
     */
    private static void checkCollisions(Map<String, Manager> targets,
                                        List<RtcPlacementPlanner.Assignment> assignments) throws IOException {
        Map<String, Set<String>> inventory = new LinkedHashMap<>();
        for (Map.Entry<String, Manager> target : targets.entrySet()) {
            Set<String> instances = new HashSet<>();
            try {
                for (ComponentProfile profile : target.getValue().get_component_profiles()) {
                    instances.add(profile.instance_name);
                }
            } catch (SystemException e) {
                throw new IOException("Could not read inventory from " + target.getKey(), e);
            }
            inventory.put(target.getKey(), instances);
        }
        for (RtcPlacementPlanner.Assignment item : assignments) {
            if (inventory.get(item.manager).contains(item.instance)) {
                throw new IOException("RTC already exists: " + item.instance + "@" + item.manager);
            }
        }
    }

    /**
     * {@.ja
     * 型とインスタンス名、初期設定から RTC 生成引数を組み立てます。
     * }
     *
     * @param config 処理に使用する設定
     * @param item 処理対象の項目
     * @return 生成または取得した文字列
     */
    static String createArgument(Properties config, RtcPlacementPlanner.Assignment item) {
        if (!item.instance.matches("[A-Za-z0-9_.-]+")) {
            throw new IllegalArgumentException("Invalid RTC instance name for --apply: " + item.instance);
        }
        String module = config.getProperty(CONFIG + "rtcs." + item.instance + ".module", item.implementation).trim();
        String[] fields = module.indexOf(':') < 0
                ? new String[]{"RTC", "", "", module, item.language, ""} : module.split(":", -1);
        if (fields.length != 6 || !"RTC".equals(fields[0]) || fields[3].isEmpty()
                || (!fields[4].isEmpty() && !item.language.equals(fields[4]))) {
            throw new IllegalArgumentException("Invalid or mismatched module ID for " + item.instance);
        }
        fields[4] = item.language;
        for (String field : fields) {
            if (!field.matches("[^?&=:\\p{Cntrl}]*")) {
                throw new IllegalArgumentException("Invalid module ID for " + item.instance);
            }
        }
        StringBuilder argument = new StringBuilder(String.join(":", fields))
                .append("?instance_name=").append(item.instance);
        String prefix = CONFIG + "rtcs." + item.instance + ".parameters.";
        for (String key : config.propertyNames()) {
            if (!key.startsWith(prefix)) {
                continue;
            }
            String parameter = key.substring(prefix.length());
            String value = config.getProperty(key);
            if (!parameter.matches("[A-Za-z0-9_-]+") || !value.matches("[^?&=\\p{Cntrl}]*")) {
                throw new IllegalArgumentException("Invalid RTC configuration parameter: " + key);
            }
            argument.append("&conf.default.").append(parameter).append('=').append(value);
        }
        return argument.toString();
    }

    /**
     * {@.ja
     * 生成失敗の内容を確認済みの RTC 一覧とともに返します。
     * }
     *
     * @param item 処理対象の項目
     * @param created 新たに生成した RTC またはその一覧
     * @param detail 結果またはエラーの詳細
     * @return 生成または取得した IOException オブジェクト
     */
    private static IOException failure(RtcPlacementPlanner.Assignment item, List<String> created, String detail) {
        return new IOException(item.instance + "@" + item.manager + ": " + detail
                + ". RTCs confirmed before the failure: " + (created.isEmpty() ? "none" : String.join(", ", created)));
    }
}
