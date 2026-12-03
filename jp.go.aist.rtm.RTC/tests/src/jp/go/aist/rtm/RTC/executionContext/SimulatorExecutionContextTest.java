package jp.go.aist.rtm.RTC.executionContext;

import RTC.ReturnCode_t;
import junit.framework.TestCase;

public class SimulatorExecutionContextTest extends TestCase {
    public void testSynchronousStartTickAndStop() {
        SimulatorExecutionContext context = new SimulatorExecutionContext();
        context.tick();
        assertFalse(context.is_running());
        assertEquals(ReturnCode_t.RTC_OK, context.start());
        try {
            assertTrue(context.is_running());
            assertEquals(ReturnCode_t.PRECONDITION_NOT_MET, context.start());
            context.tick();
        } finally {
            assertEquals(ReturnCode_t.RTC_OK, context.stop());
        }
        assertFalse(context.is_running());
        assertEquals(ReturnCode_t.PRECONDITION_NOT_MET, context.stop());
    }
}
