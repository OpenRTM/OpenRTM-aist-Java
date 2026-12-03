package jp.go.aist.rtm.RTC.executionContext;

import RTC.ReturnCode_t;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class RTPreemptECTest extends TestCase {
    public void testRejectsInvalidSchedulerConfigurationBeforeStarting() {
        assertInvalid("policy", "other");
        assertInvalid("priority", "normal");
        assertInvalid("wait_offset", "1ms");
        assertInvalid("lock_memory", "maybe");
    }

    private void assertInvalid(String key, String value) {
        RTPreemptEC context = new RTPreemptEC();
        Properties settings = new Properties();
        settings.setProperty(key, value);
        context.init(settings);
        assertEquals(key, ReturnCode_t.BAD_PARAMETER, context.onStarting());
        assertFalse(context.is_running());
    }
}
