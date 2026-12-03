package jp.go.aist.rtm.RTC.executionContext;

import RTC.ExecutionKind;
import RTC.LightweightRTObject;
import RTC.ReturnCode_t;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.DataFlowComponentBase;
import jp.go.aist.rtm.RTC.Manager;

public class EventDrivenExecutionContextTest extends TestCase {
    public void testProfileAndRateRoundTrip() {
        EventDrivenExecutionContext context = new EventDrivenExecutionContext();
        assertEquals(ExecutionKind.EVENT_DRIVEN, context.get_kind());
        assertNotNull(context.getRef());
        assertEquals(ReturnCode_t.RTC_OK, context.set_rate(250.0));
        assertEquals(250.0, context.get_rate(), 0.0);
        assertEquals(250.0, context.get_profile().rate, 0.0);
    }

    public void testRejectsZeroRateAndStoppingBeforeStart() {
        EventDrivenExecutionContext context = new EventDrivenExecutionContext();
        double initial = context.get_rate();
        assertEquals(ReturnCode_t.BAD_PARAMETER, context.set_rate(0.0));
        assertEquals(initial, context.get_rate(), 0.0);
        assertFalse(context.is_running());
        assertEquals(ReturnCode_t.PRECONDITION_NOT_MET, context.stop());
    }

    public void testStartAndStopHooksAndDuplicateTransitions() {
        EventDrivenExecutionContext context = new EventDrivenExecutionContext() {
            @Override
            public int open() {
                // Verify transitions without creating a background worker.
                return 0;
            }
        };
        assertEquals(ReturnCode_t.RTC_OK, context.start());
        try {
            assertTrue(context.is_running());
            assertEquals(ReturnCode_t.PRECONDITION_NOT_MET, context.start());
        } finally {
            assertEquals(ReturnCode_t.RTC_OK, context.stop());
        }
        assertFalse(context.is_running());
    }

    public void testVetoedStartLeavesContextStopped() {
        EventDrivenExecutionContext context = new EventDrivenExecutionContext() {
            @Override
            public ReturnCode_t onStarting() {
                return ReturnCode_t.RTC_ERROR;
            }
        };
        assertEquals(ReturnCode_t.RTC_ERROR, context.start());
        assertFalse(context.is_running());
    }

    public void testRateChangePropagatesHookFailure() {
        EventDrivenExecutionContext context = new EventDrivenExecutionContext() {
            @Override
            public ReturnCode_t onSetRate(double rate) {
                return ReturnCode_t.RTC_ERROR;
            }
        };
        assertEquals(ReturnCode_t.RTC_ERROR, context.set_rate(100.0));
    }

    public void testAttachRemoveAndRollBackRejectedComponent() {
        Manager manager = Manager.init(new String[]{"-o", "naming.enable:NO",
                "-o", "manager.corba_servant:NO", "-o", "logger.enable:NO"});
        assertNotNull(manager);
        try {
            assertTrue(manager.activateManager());
            LightweightRTObject ref = new DataFlowComponentBase(manager).getObjRef();
            EventDrivenExecutionContext context = new EventDrivenExecutionContext();
            assertEquals(ReturnCode_t.BAD_PARAMETER, context.add_component(null));
            assertEquals(ReturnCode_t.RTC_OK, context.add_component(ref));
            assertEquals(1, context.get_profile().participants.length);
            assertEquals(ReturnCode_t.RTC_OK, context.remove_component(ref));
            assertEquals(0, context.get_profile().participants.length);

            EventDrivenExecutionContext rejecting = new EventDrivenExecutionContext() {
                @Override
                public ReturnCode_t onAddedComponent(LightweightRTObject component) {
                    return ReturnCode_t.RTC_ERROR;
                }
            };
            assertEquals(ReturnCode_t.RTC_ERROR, rejecting.add_component(ref));
            assertEquals(0, rejecting.get_profile().participants.length);
        } finally {
            manager.shutdown();
        }
    }
}
