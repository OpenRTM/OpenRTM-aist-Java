package jp.go.aist.rtm.RTC.executionContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import RTC.LightweightRTObject;
import RTC.LifeCycleState;
import RTC.ReturnCode_t;
import RTC.RTObject;
import RTC.RTObjectHelper;
import _SDOPackage.Organization;
import _SDOPackage.SDO;
import _SDOPackage.NotAvailable;
import _SDOPackage.InternalError;
import jp.go.aist.rtm.RTC.Manager;
import jp.go.aist.rtm.RTC.RTObject_impl;
import jp.go.aist.rtm.RTC.RTObjectStateMachine;
import jp.go.aist.rtm.RTC.log.Logbuf;

/** Runs configured participant groups in parallel within a shared periodic cycle. */
public final class MultilayerCompositeEC extends PeriodicExecutionContext {
    private final List<Group> groups = new ArrayList<>();

    /**
     * {@.ja
     * 短い型名と完全修飾クラス名で実行コンテキストを登録します。
     * }
     */
    public static void register() {
        ExecutionContextFactory<ExecutionContextBase, String> factory = ExecutionContextFactory.instance();
        factory.addFactory("MultilayerCompositeEC", MultilayerCompositeEC::new,
                object -> ((MultilayerCompositeEC) object).destructor_(object));
        factory.addFactory(MultilayerCompositeEC.class.getName(), MultilayerCompositeEC::new,
                object -> ((MultilayerCompositeEC) object).destructor_(object));
    }

    /**
     * {@.ja
     * 所有 RTC のメンバー設定を読み、実行グループを構成してバインドします。
     * }
     *
     * @param owner 対象を所有するオブジェクト
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t bindComponent(RTObject_impl owner) {
        List<Group> configured = new ArrayList<>();
        Set<String> assigned = new HashSet<>();
        for (String entry : owner.getProperties().getProperty("conf.default.members").split("\\|")) {
            List<LightweightRTObject> members = new ArrayList<>();
            for (String item : entry.split(",")) {
                String name = item.trim();
                if (name.isEmpty()) {
                    continue;
                }
                RTObject_impl member = Manager.instance().getComponent(name);
                if (member == null) {
                    rtcout.println(Logbuf.WARN, "Ignoring missing composite member " + name);
                    continue;
                }
                expand(member.getObjRef(), owner.getObjRef(), assigned, members);
            }
            if (!members.isEmpty()) {
                configured.add(new Group(members, groups.size() + configured.size()));
            }
        }
        ReturnCode_t status = super.bindComponent(owner);
        if (status == ReturnCode_t.RTC_OK) {
            synchronized (groups) {
                groups.addAll(configured);
            }
        } else {
            configured.forEach(group -> group.executor.shutdown());
        }
        return status;
    }

    /**
     * {@.ja
     * 所有組織を再帰的に展開し、重複や循環を除いて末端 RTC を追加します。
     * }
     *
     * @param member グループに所属する RTC
     * @param owner 対象を所有するオブジェクト
     * @param assigned 割り当て済みの情報
     * @param members グループに所属する RTC の一覧
     */
    private void expand(RTObject member, RTObject owner, Set<String> assigned, List<LightweightRTObject> members) {
        if (member == null || member._is_equivalent(owner)) {
            return;
        }
        String identity = jp.go.aist.rtm.RTC.util.ORBUtil.getOrb().object_to_string(member);
        if (!assigned.add(identity)) {
            return;
        }
        try {
            Organization[] organizations = member.get_owned_organizations();
            if (organizations.length == 0) {
                members.add(member);
            } else {
                for (Organization organization : organizations) {
                    for (SDO child : organization.get_members()) {
                        if (child != null && child._is_a(RTObjectHelper.id())) {
                            expand(RTObjectHelper.narrow(child), owner, assigned, members);
                        }
                    }
                }
            }
        } catch (NotAvailable | InternalError | org.omg.CORBA.SystemException e) {
            rtcout.println(Logbuf.WARN, "Could not enumerate composite member organizations: " + e);
        }
    }

    /**
     * {@.ja
     * 実行グループで参照できるように追加待ち RTC を反映します。
     * }
     *
     * @param component 対象 RTC
     * @return RTC の処理結果を示す戻りコード
     */
    @Override
    public ReturnCode_t onAddedComponent(LightweightRTObject component) {
        m_worker.updateAddedComponents();
        return ReturnCode_t.RTC_OK;
    }

    /**
     * {@.ja
     * グループ側で全フェーズを実行するため、この段階では処理しません。
     * }
     */
    @Override
    public void invokeWorkerPreDo() {
        // Each group runs all three phases on its own thread.
    }

    /**
     * {@.ja
     * 未割り当て RTC を実行した後、各グループを並列に実行して完了を待ちます。
     * }
     */
    @Override
    public void invokeWorkerDo() {
        List<RTObjectStateMachine> ungrouped = m_worker.snapshotComponents();
        List<Group> current;
        synchronized (groups) {
            current = new ArrayList<>(groups);
        }
        List<List<RTObjectStateMachine>> scheduled = new ArrayList<>(current.size());
        for (Group group : current) {
            List<RTObjectStateMachine> members = new ArrayList<>();
            for (LightweightRTObject reference : group.members) {
                Iterator<RTObjectStateMachine> candidates = ungrouped.iterator();
                while (candidates.hasNext()) {
                    RTObjectStateMachine candidate = candidates.next();
                    if (candidate.isEquivalent(reference)) {
                        members.add(candidate);
                        candidates.remove();
                        break;
                    }
                }
            }
            scheduled.add(members);
        }
        runCycle(ungrouped);
        List<Future<?>> pending = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) {
            List<RTObjectStateMachine> members = scheduled.get(i);
            if (!members.isEmpty()) {
                pending.add(current.get(i).executor.submit(() -> runCycle(members)));
            }
        }
        boolean interrupted = false;
        for (Future<?> work : pending) {
            for (;;) {
                try {
                    work.get();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    rtcout.println(Logbuf.ERROR, "Composite group cycle failed: " + e.getCause());
                    break;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * {@.ja
     * グループ内の RTC に対し前処理・実行・後処理を順次呼び出します。
     * }
     *
     * @param members グループに所属する RTC の一覧
     */
    private void runCycle(List<RTObjectStateMachine> members) {
        for (RTObjectStateMachine member : members) {
            try {
                member.workerPreDo();
                member.workerDo();
                member.workerPostDo();
            } catch (RuntimeException e) {
                member.goTo(LifeCycleState.ERROR_STATE);
                rtcout.println(Logbuf.ERROR, "Composite RTC cycle failed: " + e);
            }
        }
    }

    /**
     * {@.ja
     * 周期終了時に保留中の RTC リスト変更を反映します。
     * }
     */
    @Override
    public void invokeWorkerPostDo() {
        m_worker.updateComponentList();
    }

    /**
     * {@.ja
     * 実行コンテキストを停止し、専用のグループスレッドを終了します。
     * }
     *
     * @param object 処理対象のオブジェクト
     */
    @Override
    public void destructor_(Object object) {
        super.destructor_(object);
        synchronized (groups) {
            groups.forEach(group -> group.executor.shutdown());
            groups.clear();
        }
    }

    /**
     * {@.ja
     * 順次実行する RTC 群と専用の単一スレッド実行器を保持します。
     * }
     */
    private static final class Group {
        final List<LightweightRTObject> members;
        final ExecutorService executor;

        /**
         * {@.ja
         * グループの RTC と専用実行器を設定します。
         * }
         *
         * @param members グループに所属する RTC の一覧
         * @param index 対象要素のインデックス
         */
        Group(List<LightweightRTObject> members, int index) {
            this.members = members;
            executor = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "multilayer-ec-" + index);
                thread.setDaemon(true);
                return thread;
            });
        }
    }
}
