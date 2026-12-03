package jp.go.aist.rtm.RTC.snmp;

import java.util.Arrays;
import java.util.HashSet;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class SnmpDiscoveryTest extends TestCase {
    public void testAcceptsOverlappingRangesAndSkipsKnownAddresses() {
        Properties config = ranges("127.0.0.0/30,127.0.0.2-127.0.0.4");
        config.setProperty("snmp.own_ip", "127.0.0.2");
        SnmpDiscovery discovery = new SnmpDiscovery(config);
        SnmpV2Client client = new SnmpV2Client("test", 100);
        assertTrue(discovery.discoverIfDue(client, 0, new HashSet<>(Arrays.asList(
                "127.0.0.0", "127.0.0.1", "127.0.0.3", "127.0.0.4")), 5).isEmpty());
        assertTrue(discovery.discoverIfDue(client, 0, java.util.Collections.emptySet(), 5).isEmpty());
    }

    public void testRejectsInvalidRangesAndDiscoverySettings() {
        assertInvalid(ranges("192.0.2.4-192.0.2.1"));
        assertInvalid(ranges("192.0.2.256"));
        assertInvalid(ranges("192.0.2.0/33"));
        Properties capped = ranges("192.0.2.0/24");
        capped.setProperty("snmp.discovery.max_candidates", "2");
        assertInvalid(capped);
        Properties interval = ranges("192.0.2.1");
        interval.setProperty("snmp.discovery_interval", "NaN");
        assertInvalid(interval);
        assertInvalid(new Properties());
    }

    private Properties ranges(String ranges) {
        Properties config = new Properties();
        config.setProperty("snmp.ip_ranges", ranges);
        return config;
    }

    private void assertInvalid(Properties config) {
        try {
            new SnmpDiscovery(config);
            fail("Expected invalid discovery configuration");
        } catch (IllegalArgumentException expected) {
            assertFalse(expected.getMessage().isEmpty());
        }
    }
}
