package jp.go.aist.rtm.RTC.bridge;

import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class TopicPortTransportTest extends TestCase {
    private Properties settings() {
        Properties settings = new Properties();
        settings.setProperty("dataport.dataflow_type", "push");
        settings.setProperty("dataport.topic.name", "/samples");
        return settings;
    }

    public void testRecognizesSupportedTransports() {
        for (String name : new String[]{"ros1", "ros2", "dds", "opendds"}) {
            assertTrue(name, TopicPortTransport.isTopicTransport(name));
        }
        assertFalse(TopicPortTransport.isTopicTransport("corba_cdr"));
        assertFalse(TopicPortTransport.isTopicTransport(null));
    }

    public void testRos2AcceptsQosBounds() {
        Properties settings = settings();
        settings.setProperty("dataport.topic.depth", "4096");
        settings.setProperty("dataport.topic.domain", "232");
        settings.setProperty("dataport.topic.reliability", "best_effort");
        settings.setProperty("dataport.topic.durability", "transient_local");
        TopicPortTransport.validateOptions("ros2", settings);
    }

    public void testRejectsInvalidTransportOptions() {
        assertRejected("ros2", "dataport.topic.depth", "0");
        assertRejected("ros2", "dataport.topic.depth", "4097");
        assertRejected("dds", "dataport.topic.domain", "233");
        assertRejected("dds", "dataport.topic.name", "  ");
        assertRejected("opendds", "dataport.topic.durability", "persistent");
        assertRejected("ros1", "dataport.topic.reliability", "best_effort");
        assertRejected("ros2", "dataport.dataflow_type", "pull");
    }

    private void assertRejected(String transport, String key, String value) {
        Properties settings = settings();
        settings.setProperty(key, value);
        try {
            TopicPortTransport.validateOptions(transport, settings);
            fail("Accepted invalid " + key + "=" + value);
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains(transport));
        }
    }
}
