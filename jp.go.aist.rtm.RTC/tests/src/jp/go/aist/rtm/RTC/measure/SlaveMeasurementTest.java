package jp.go.aist.rtm.RTC.measure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.DataFlowComponentBase;
import jp.go.aist.rtm.RTC.Manager;
import jp.go.aist.rtm.RTC.util.Properties;

public class SlaveMeasurementTest extends TestCase {
    private Path directory;
    private Path snapshot;
    private Properties settings;

    @Override
    protected void setUp() throws IOException {
        directory = Files.createTempDirectory("measurement-test-");
        snapshot = directory.resolve("test_manager.json");
        settings = new Properties();
        settings.setProperty("manager.instance_name", "test manager");
        settings.setProperty("snmp.measure.runtime_dir", directory.toString());
        settings.setProperty("snmp.measure.interval", "60");
        settings.setProperty("snmp.measure.warmup", "0");
    }

    @Override
    protected void tearDown() throws IOException {
        Files.deleteIfExists(snapshot);
        Files.deleteIfExists(directory);
    }

    public void testActiveAndRetiredComponentsAppearInFinalSnapshot() throws IOException {
        Manager manager = Manager.init(new String[]{"-o", "naming.enable:NO",
                "-o", "manager.corba_servant:NO", "-o", "logger.enable:NO"});
        assertNotNull(manager);
        try (SlaveMeasurement measurement = new SlaveMeasurement(settings)) {
            DataFlowComponentBase active = new DataFlowComponentBase(manager);
            active.setInstanceName("active0");
            DataFlowComponentBase retired = new DataFlowComponentBase(manager);
            retired.setInstanceName("retired0");
            measurement.register(active);
            measurement.register(active);
            measurement.register(retired);
            measurement.recordCreation(active, measurement.memoryBeforeCreation());
            measurement.unregister(retired);
            measurement.unregister(retired);
        } finally {
            manager.shutdown();
        }
        String json = new String(Files.readAllBytes(snapshot), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"manager\":\"test manager\""));
        assertTrue(json.contains("\"active0\":{"));
        assertTrue(json.contains("\"retired0#1\":{"));
        assertFalse(json.contains("\"retired0#2\""));
    }

    public void testEmptyMeasurementDoesNotPublishSnapshot() throws IOException {
        SlaveMeasurement measurement = new SlaveMeasurement(settings);
        measurement.close();
        measurement.close();
        assertFalse(Files.exists(snapshot));
    }

    public void testRejectsInvalidTimingSettings() throws IOException {
        for (String key : new String[]{"interval", "warmup", "write_interval"}) {
            Properties invalid = new Properties(settings);
            invalid.setProperty("snmp.measure." + key, "NaN");
            try (SlaveMeasurement measurement = new SlaveMeasurement(invalid)) {
                fail("Accepted non-finite " + key);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains(key));
            }
        }
    }
}
