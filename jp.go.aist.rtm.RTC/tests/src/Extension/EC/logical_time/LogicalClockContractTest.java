package Extension.EC.logical_time;

import RTC.ReturnCode_t;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.TimeValue;
import jp.go.aist.rtm.RTC.util.clock.ClockManager;
import jp.go.aist.rtm.RTC.util.clock.IClock;

public class LogicalClockContractTest extends TestCase {
    public void testTickUpdatesLogicalClockEvenWhileStopped() {
        LogicalTimeTriggeredEC context = new LogicalTimeTriggeredEC();
        IClock clock = ClockManager.getInstance().getClock("logical");
        TimeValue previous = clock.getTime();
        try {
            assertFalse(context.is_running());
            context.tick(123, 987);
            assertEquals(123L, clock.getTime().sec());
            assertEquals(987L, clock.getTime().usec());
        } finally {
            clock.setTime(previous);
        }
    }

    public void testRateRejectsNegativeValueAndPropagatesCallbackFailure() {
        LogicalTimeTriggeredEC context = new LogicalTimeTriggeredEC() {
            @Override
            public ReturnCode_t onSetRate(double rate) {
                return rate == 100.0 ? ReturnCode_t.RTC_ERROR : ReturnCode_t.RTC_OK;
            }
        };
        assertEquals(ReturnCode_t.RTC_OK, context.set_rate(50.0));
        assertEquals(50.0, context.get_rate(), 0.0);
        assertEquals(ReturnCode_t.BAD_PARAMETER, context.set_rate(-1.0));
        assertEquals(50.0, context.get_rate(), 0.0);
        assertEquals(ReturnCode_t.RTC_ERROR, context.set_rate(100.0));
    }

    public void testRejectsStoppingAnInactiveContext() {
        LogicalTimeTriggeredEC context = new LogicalTimeTriggeredEC();
        assertEquals(ReturnCode_t.PRECONDITION_NOT_MET, context.stop());
        assertFalse(context.is_running());
    }
}
