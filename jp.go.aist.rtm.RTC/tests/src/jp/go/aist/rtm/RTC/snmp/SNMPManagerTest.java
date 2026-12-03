package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.List;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class SNMPManagerTest extends TestCase {
    public void testManualModeKeepsTrapLifecycleIdempotent() throws IOException {
        Properties config = new Properties();
        config.setProperty("snmp.targets", "127.0.0.1");
        SNMPManager monitor = new SNMPManager(config);
        try {
            monitor.startTrapListener();
            monitor.startTrapListener();
            assertTrue(monitor.drainTraps().isEmpty());
            Thread.currentThread().interrupt();
            try {
                assertTrue(monitor.poll().isEmpty());
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        } finally {
            monitor.close();
            monitor.close();
        }
        try {
            monitor.startTrapListener();
            fail("Closed manager must reject listener startup");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("closed"));
        }
    }

    public void testRejectsInvalidConfiguration() {
        reject("snmp.targets", "", "targets");
        reject("snmp.port", "65536", "port");
        reject("snmp.timeout", "0", "timeout");
        reject("snmp.discovery_mode", "unknown", "discovery_mode");
    }

    public void testUnresponsiveAgentProducesOneFailedSample() throws IOException {
        try (DatagramSocket agent = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            Properties config = new Properties();
            config.setProperty("snmp.targets", "127.0.0.1,127.0.0.1");
            config.setProperty("snmp.port", Integer.toString(agent.getLocalPort()));
            config.setProperty("snmp.timeout", "0.05");
            try (SNMPManager monitor = new SNMPManager(config)) {
                List<SNMPManager.Sample> samples = monitor.poll();
                assertEquals(1, samples.size());
                SNMPManager.Sample sample = samples.get(0);
                assertEquals("127.0.0.1", sample.target);
                assertNotNull(sample.error);
                assertNull(sample.cpuPercent);
            }
        }
    }

    private void reject(String key, String value, String message) {
        Properties config = new Properties();
        config.setProperty("snmp.targets", "127.0.0.1");
        config.setProperty(key, value);
        try (SNMPManager monitor = new SNMPManager(config)) {
            fail("Accepted " + key + "=" + value);
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(message));
        }
    }
}
