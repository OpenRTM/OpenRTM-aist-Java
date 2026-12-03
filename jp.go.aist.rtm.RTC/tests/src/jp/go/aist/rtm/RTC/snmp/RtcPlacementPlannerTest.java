package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class RtcPlacementPlannerTest extends TestCase {
    private static final String PREFIX = "snmp.placement.";
    private Path directory;
    private Path document;
    private Properties config;

    @Override
    protected void setUp() throws IOException {
        directory = Files.createTempDirectory("placement-test-");
        document = directory.resolve("placement.xml");
        write("<RtcPlacement rtc='Filter' language='Java' rtcId='ExampleFilter' origin='runtime'>"
                + "<Tag name='vision'/><Measurement status='ok' environment='test' samples='10'>"
                + "<Resources cpu='30' memoryMb='20'/><Memory><Uss baseline='5'/></Memory>"
                + "</Measurement></RtcPlacement>");
        config = new Properties();
        set("profile_dir", directory.toString());
        set("environment", "test");
        set("targets", "first,second");
        set("rtcs", "movable,fixed");
        set("rtcs.movable.type", "Filter");
        set("rtcs.fixed.type", "Filter");
        set("rtcs.fixed.target", "first");
        target("first", "30", "25", "vision");
        target("second", "60", "50", "vision");
    }

    @Override
    protected void tearDown() throws IOException {
        Files.deleteIfExists(document);
        Files.deleteIfExists(directory);
    }

    public void testReservesFixedCapacityAndReturnsRequestedOrder() throws IOException {
        List<RtcPlacementPlanner.Assignment> plan = RtcPlacementPlanner.plan(config);
        assertEquals(2, plan.size());
        assertEquals("movable", plan.get(0).instance);
        assertEquals("second", plan.get(0).manager);
        assertEquals("fixed", plan.get(1).instance);
        assertEquals("first", plan.get(1).manager);
        assertEquals("ExampleFilter", plan.get(1).implementation);
        assertEquals(30.0, plan.get(1).cpuPercent, 0.0);
    }

    public void testRejectsTargetsWithoutRequiredTagOrMemory() throws IOException {
        target("second", "80", "100", "audio");
        reject("movable");
        target("second", "80", "19", "vision");
        reject("movable");
    }

    public void testChargesLanguageOverheadOnlyForFirstRtcOnTarget() throws IOException {
        target("first", "60", "45", "vision");
        List<RtcPlacementPlanner.Assignment> plan = RtcPlacementPlanner.plan(config);
        assertEquals("first", plan.get(0).manager);
        assertEquals(20.0, plan.get(0).memoryMiB, 0.0);
        assertEquals(25.0, plan.get(1).memoryMiB, 0.0);
    }

    public void testModuleAllowListCanUseLanguageQualifiedType() throws IOException {
        set("targets.second.modules", "Other");
        reject("movable");
        set("targets.second.modules", "Java/Filter");
        assertEquals("second", RtcPlacementPlanner.plan(config).get(0).manager);
    }

    public void testRejectsUnusableProfileAndEmptyTargetList() throws IOException {
        set("environment", "other");
        reject("profile");
        set("environment", "test");
        set("targets", ", ,");
        reject("targets");
    }

    public void testRejectsMalformedXmlWithoutReadingExternalEntities() throws IOException {
        write("<!DOCTYPE RtcPlacement [<!ENTITY text 'unexpected'>]><RtcPlacement>&text;</RtcPlacement>");
        try {
            RtcPlacementPlanner.plan(config);
            fail("DOCTYPE must be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("placement.xml"));
        }
    }

    public void testValidatesPlacementLinksAndRejectsCrossManagerDirectLinks() throws IOException {
        List<RtcPlacementPlanner.Assignment> plan = RtcPlacementPlanner.plan(config);
        set("connections", "frames");
        set("connections.frames.from", "fixed/out");
        set("connections.frames.to", "movable/in");
        assertEquals(1, RtcPlacementLink.read(config, plan).size());
        set("connections.frames.interface_type", "direct");
        try {
            RtcPlacementLink.read(config, plan);
            fail("Direct link crosses managers");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("same manager"));
        }
        set("connections.frames.interface_type", "ros2");
        set("connections.frames.topic.name", "/frames");
        set("connections.frames.to", "");
        assertEquals(1, RtcPlacementLink.read(config, plan).size());
    }

    public void testMigrationDryRunValidatesAllMappingsWithoutConnecting() throws IOException {
        List<RtcPlacementPlanner.Assignment> plan = RtcPlacementPlanner.plan(config);
        RtcPlacementMigration.moveBatch(config, plan, "oldA/in0, oldB/in1", false);
    }

    public void testMigrationRejectsInvalidOrRepeatedSources() throws IOException {
        rejectMigration("oldA/in0,oldA/in0", "duplicate");
        rejectMigration("oldA,oldB/in1", "source");
        rejectMigration("oldA/in0", "number");
    }

    public void testMigrationRejectsCollisionsWithDestinationNames() throws IOException {
        rejectMigration("oldA/fixed,oldB/in1", "names must differ");
        rejectMigration("second/in0,oldB/in1", "different manager");
    }

    public void testDeploymentPreservesModuleFieldsAndConfigurationParameters() throws IOException {
        RtcPlacementPlanner.Assignment item = RtcPlacementPlanner.plan(config).get(0);
        set("rtcs.movable.module", "RTC:Example:Vision:FrameFilter:Java:1.0");
        set("rtcs.movable.parameters.window", "12");
        assertEquals("RTC:Example:Vision:FrameFilter:Java:1.0?instance_name=movable&conf.default.window=12",
                RtcPlacementDeployment.createArgument(config, item));
    }

    public void testDeploymentRejectsWrongLanguageAndParameterSeparators() throws IOException {
        set("rtcs.movable.module", "RTC:Example:Vision:FrameFilter:Python:1.0");
        rejectMigration("oldA/in0,oldB/in1", "mismatched module");
        set("rtcs.movable.module", "FrameFilter");
        set("rtcs.movable.parameters.window", "12&13");
        rejectMigration("oldA/in0,oldB/in1", "configuration parameter");
    }

    private void rejectMigration(String sources, String message) throws IOException {
        try {
            RtcPlacementMigration.moveBatch(config, RtcPlacementPlanner.plan(config), sources, false);
            fail("Expected migration validation to fail");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(message));
        }
    }

    private void target(String name, String cpu, String memory, String tags) {
        set("targets." + name + ".cpu_free", cpu);
        set("targets." + name + ".mem_free_mb", memory);
        set("targets." + name + ".tags", tags);
    }

    private void set(String key, String value) {
        config.setProperty(PREFIX + key, value);
    }

    private void write(String xml) throws IOException {
        Files.write(document, xml.getBytes(StandardCharsets.UTF_8));
    }

    private void reject(String message) throws IOException {
        try {
            RtcPlacementPlanner.plan(config);
            fail("Expected invalid placement");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(message));
        }
    }
}
