package jp.go.aist.rtm.RTC;

import RTC.ReturnCode_t;
import java.util.ArrayList;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class RtcContextOptionsTest extends TestCase {
    private Manager manager;
    private DataFlowComponentBase rtc;

    @Override
    protected void setUp() {
        manager = Manager.init(new String[]{"-o", "naming.enable:NO", "-o", "logger.enable:NO",
                "-o", "manager.corba_servant:NO"});
        assertNotNull(manager);
        assertTrue(manager.activateManager());
        rtc = new DataFlowComponentBase(manager);
    }

    @Override
    protected void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    public void testNamedContextOverridesTypeOptions() {
        Properties config = rtc.getProperties();
        config.setProperty("execution_contexts", "PeriodicEC(slow),PeriodicEC");
        config.setProperty("ec.PeriodicEC.rate", "100");
        config.setProperty("ec.PeriodicEC.sync_transition", "YES");
        config.setProperty("ec.slow.rate", "20");

        ArrayList<Properties> contexts = new ArrayList<>();
        assertEquals(ReturnCode_t.RTC_OK, rtc.getPrivateContextOptions(contexts));
        assertEquals(2, contexts.size());
        assertEquals("PeriodicEC", contexts.get(0).getProperty("type"));
        assertEquals("slow", contexts.get(0).getProperty("name"));
        assertEquals("20", contexts.get(0).getProperty("rate"));
        assertEquals("YES", contexts.get(0).getProperty("sync_transition"));
        assertEquals("100", contexts.get(1).getProperty("rate"));
        assertEquals("", contexts.get(1).getProperty("name"));
    }

    public void testMalformedContextEntriesLeaveValidEntryIntact() {
        rtc.getProperties().setProperty("execution_contexts",
                "Broken),Nested((x)),Empty( ),Truncated(x, ,SimulatorExecutionContext(fast)");
        ArrayList<Properties> contexts = new ArrayList<>();
        assertEquals(ReturnCode_t.RTC_OK, rtc.getPrivateContextOptions(contexts));
        assertEquals(1, contexts.size());
        assertEquals("SimulatorExecutionContext", contexts.get(0).getProperty("type"));
        assertEquals("fast", contexts.get(0).getProperty("name"));
    }

    public void testNoneClearsContextsAndAbsentOptionsReturnError() {
        ArrayList<Properties> contexts = new ArrayList<>();
        assertEquals(ReturnCode_t.RTC_ERROR, rtc.getPrivateContextOptions(contexts));
        assertTrue(contexts.isEmpty());
        rtc.getProperties().setProperty("execution_contexts", "PeriodicEC, none, ExtTrigEC");
        assertEquals(ReturnCode_t.RTC_OK, rtc.getPrivateContextOptions(contexts));
        assertTrue(contexts.isEmpty());
    }

    public void testUnknownContextHandlesAreRejected() {
        assertNull(rtc.get_context(-1));
        assertNull(rtc.get_context(9999));
        assertEquals(ReturnCode_t.BAD_PARAMETER, rtc.detach_context(9999));
        assertEquals(ReturnCode_t.RTC_ERROR, rtc.setExecutionRate(9999, 10.0));
    }

    public void testAttachedContextRateAndFirstOutOfBoundsHandle() {
        jp.go.aist.rtm.RTC.executionContext.PeriodicExecutionContext context =
                new jp.go.aist.rtm.RTC.executionContext.PeriodicExecutionContext();
        RTC.ExecutionContext ref = context.getObjRef();
        int handle = rtc.attach_context(ref);
        assertTrue(handle >= 0);
        assertTrue(rtc.get_context(handle)._is_equivalent(ref));
        assertEquals(ReturnCode_t.BAD_PARAMETER, rtc.detach_context(handle + 1));
        assertEquals(ReturnCode_t.RTC_OK, rtc.setExecutionRate(handle, 25.0));
        assertEquals(25.0, ref.get_rate(), 0.0);
        assertEquals(ReturnCode_t.BAD_PARAMETER, rtc.setExecutionRate(handle, -1.0));
        assertEquals(25.0, ref.get_rate(), 0.0);
        assertEquals(ReturnCode_t.RTC_OK, rtc.detach_context(handle));
        assertEquals(ReturnCode_t.BAD_PARAMETER, rtc.detach_context(handle));
    }
}
