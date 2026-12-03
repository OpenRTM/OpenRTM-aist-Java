package jp.go.aist.rtm.RTC;

import RTC.ReturnCode_t;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class ComponentServantLifecycleTest extends TestCase {
    private Manager manager;

    @Override
    protected void setUp() {
        manager = Manager.init(new String[]{"-o", "naming.enable:NO",
                "-o", "manager.corba_servant:NO", "-o", "logger.enable:NO"});
        assertNotNull(manager);
        assertTrue(manager.activateManager());
    }

    @Override
    protected void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    public void testDataFlowCallbacksPropagateResults() {
        Flow flow = new Flow(manager);
        assertNotNull(flow._this());
        assertEquals(ReturnCode_t.RTC_OK, flow.on_initialize());
        assertEquals(ReturnCode_t.RTC_OK, flow.on_startup(0));
        assertEquals(ReturnCode_t.RTC_OK, flow.on_activated(0));
        assertEquals(ReturnCode_t.RTC_OK, flow.on_execute(2));
        assertEquals(2, flow.lastContext);
        flow.failExecution = true;
        assertEquals(ReturnCode_t.RTC_ERROR, flow.on_execute(3));
        assertEquals(3, flow.lastContext);
        assertEquals(ReturnCode_t.RTC_OK, flow.on_state_update(0));
        assertEquals(ReturnCode_t.RTC_OK, flow.on_rate_changed(0));
        assertEquals(ReturnCode_t.RTC_OK, flow.on_deactivated(0));
        assertEquals(ReturnCode_t.RTC_OK, flow.on_shutdown(0));
        assertEquals(ReturnCode_t.RTC_OK, flow.on_finalize());
    }

    public void testFsmProfileAndLifecycleCallbacks() {
        FiniteStateMachineComponent_impl fsm = new FiniteStateMachineComponent_impl(manager);
        Properties properties = new Properties();
        properties.setProperty("type_name", "TestMachine");
        properties.setProperty("category", "test");
        fsm.setProperties(properties);
        fsm.setInstanceName("machine0");
        assertNotNull(fsm._this());
        assertEquals("machine0", fsm.get_component_profile().instance_name);
        assertEquals("TestMachine", fsm.getTypeName());
        assertEquals("test", fsm.getCategory());
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_initialize());
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_activated(0));
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_action(0));
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_aborting(0));
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_error(0));
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_reset(0));
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_deactivated(0));
        assertEquals(ReturnCode_t.RTC_OK, fsm.on_finalize());
    }

    public void testUnattachedServantsRejectInvalidExecutionContexts() {
        DataFlowComponent_impl flow = new DataFlowComponent_impl(manager);
        FiniteStateMachineComponent_impl fsm = new FiniteStateMachineComponent_impl(manager);
        assertEquals(0, flow.get_owned_contexts().length);
        assertEquals(0, fsm.get_participating_contexts().length);
        assertNull(flow.get_context(9999));
        assertNull(fsm.get_context(9999));
        assertEquals(ReturnCode_t.BAD_PARAMETER, flow.detach_context(9999));
        assertEquals(ReturnCode_t.BAD_PARAMETER, fsm.detach_context(9999));
    }

    public void testDataFlowSdoExposesIdentityAndConfiguration() throws Exception {
        DataFlowComponent_impl flow = new DataFlowComponent_impl(manager);
        Properties properties = new Properties();
        properties.setProperty("description", "filter");
        flow.setProperties(properties);
        flow.setInstanceName("filter0");
        assertEquals("filter0", flow.get_sdo_id());
        assertEquals("filter", flow.get_sdo_type());
        assertNotNull(flow.get_configuration());

        DataFlowComponentBase rtc = new DataFlowComponentBase(manager);
        assertEquals(0, rtc.get_service_profiles().length);
    }

    public void testServantsRejectEmptyServiceIds() throws Exception {
        DataFlowComponent_impl flow = new DataFlowComponent_impl(manager);
        FiniteStateMachineComponent_impl fsm = new FiniteStateMachineComponent_impl(manager);
        for (String id : new String[]{null, ""}) {
            try {
                flow.get_service_profile(id);
                fail("DataFlow servant accepted " + id);
            } catch (_SDOPackage.InvalidParameter expected) {
                assertNotNull(expected.getMessage());
            }
            try {
                fsm.get_service_profile(id);
                fail("FSM servant accepted " + id);
            } catch (_SDOPackage.InvalidParameter expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    public void testRtcRejectsUnknownServiceId() throws Exception {
        DataFlowComponentBase rtc = new DataFlowComponentBase(manager);
        try {
            rtc.get_service_profile("unregistered");
            fail("Unknown SDO service ID was accepted");
        } catch (_SDOPackage.InvalidParameter expected) {
            assertNotNull(expected.getMessage());
        }
    }

    public void testLegacyServantsReuseDetachedContextHandles() {
        jp.go.aist.rtm.RTC.executionContext.PeriodicExecutionContext context =
                new jp.go.aist.rtm.RTC.executionContext.PeriodicExecutionContext();
        RTC.ExecutionContext ref = context.getObjRef();
        DataFlowComponent_impl flow = new DataFlowComponent_impl(manager);
        FiniteStateMachineComponent_impl fsm = new FiniteStateMachineComponent_impl(manager);
        assertNull(flow.get_context(-1));
        assertNull(fsm.get_context(-1));
        int flowHandle = flow.attach_context(ref);
        int fsmHandle = fsm.attach_context(ref);
        assertTrue(flow.get_context(flowHandle)._is_equivalent(ref));
        assertTrue(fsm.get_context(fsmHandle)._is_equivalent(ref));
        assertEquals(ReturnCode_t.BAD_PARAMETER, flow.detach_context(flowHandle + 1));
        assertEquals(ReturnCode_t.BAD_PARAMETER, fsm.detach_context(fsmHandle + 1));
        assertEquals(ReturnCode_t.RTC_OK, flow.detach_context(flowHandle));
        assertEquals(ReturnCode_t.RTC_OK, fsm.detach_context(fsmHandle));
        assertNull(flow.get_context(flowHandle));
        assertNull(fsm.get_context(fsmHandle));
        assertEquals(flowHandle, flow.attach_context(ref));
        assertEquals(fsmHandle, fsm.attach_context(ref));
    }

    private static final class Flow extends DataFlowComponent_impl {
        int lastContext;
        boolean failExecution;

        Flow(Manager manager) {
            super(manager);
        }

        @Override
        protected ReturnCode_t onExecute(int id) {
            lastContext = id;
            return failExecution ? ReturnCode_t.RTC_ERROR : ReturnCode_t.RTC_OK;
        }
    }
}
