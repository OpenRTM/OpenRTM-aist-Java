package jp.go.aist.rtm.RTC;

import RTC.ConnectorProfile;
import RTC.PortService;
import RTC.ReturnCode_t;
import RTC.TimedLong;
import RTC.Time;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.port.InPort;
import jp.go.aist.rtm.RTC.port.OutPort;
import jp.go.aist.rtm.RTC.util.DataRef;
import jp.go.aist.rtm.RTC.util.Properties;

public class ManagerStartupContractTest extends TestCase {
    private Manager manager;

    @Override
    protected void setUp() {
        manager = Manager.init(new String[]{"-o", "naming.enable:NO", "-o", "logger.enable:NO",
                "-o", "manager.corba_servant:NO", "-o", "manager.is_master:NO",
                "-o", "manager.supported_languages:Java",
                "-o", "corba.master_manager:127.0.0.1:unconfigured"});
        assertNotNull(manager);
    }

    @Override
    protected void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    public void testStartupConnectsLocalPortsAndSkipsInvalidEntries() {
        manager.getConfig().setProperty("manager.components.preconnect",
                "malformed,source.out?,source.out?subscription_type=flush,"
                + "unknown.out?port=sink.in,source.absent?port=sink.in,"
                + "source.out?port=unknown.in,source.out?port=sink.absent,"
                + "source.out?port=sink.in&subscription_type=flush");
        manager.getConfig().setProperty("manager.components.preactivation", "unknown, source");
        manager.setModuleInitProc(m -> {
            registerFactory();
            assertNotNull(m.createComponent("ContractRtc?instance_name=source"));
            assertNotNull(m.createComponent("ContractRtc?instance_name=sink"));
        });

        assertTrue(manager.activateManager());
        RTObject_impl source = manager.getComponent("source");
        PortService out = port(source, "source.out");
        ConnectorProfile[] connections = out.get_connector_profiles();
        assertEquals(1, connections.length);
        assertEquals(connections[0].connector_id,
                port(manager.getComponent("sink"), "sink.in").get_connector_profiles()[0].connector_id);
        assertEquals(RTC.LifeCycleState.ACTIVE_STATE,
                source.get_owned_contexts()[0].get_component_state(source.getObjRef()));
    }

    public void testInstanceConfigurationOverridesTypeConfiguration() throws IOException {
        Path type = Files.createTempFile("openrtm-type-", ".conf");
        Path instance = Files.createTempFile("openrtm-instance-", ".conf");
        try {
            Files.write(type, Arrays.asList("conf.default.gain: 10", "conf.default.units: volts"),
                        StandardCharsets.UTF_8);
            Files.write(instance, Arrays.asList("conf.default.gain: 20"), StandardCharsets.UTF_8);
            manager.getConfig().setProperty("test.ContractRtc.config_file", type.toString());
            manager.getConfig().setProperty("test.sensor.config_file", instance.toString());
            assertTrue(manager.activateManager());
            registerFactory();
            RTObject_impl rtc = manager.createComponent("ContractRtc?instance_name=sensor");
            assertNotNull(rtc);
            assertEquals("20", rtc.getProperties().getProperty("conf.default.gain"));
            assertEquals("volts", rtc.getProperties().getProperty("conf.default.units"));
            assertSame(rtc, manager.createComponent("ContractRtc?instance_name=sensor"));
        } finally {
            Files.deleteIfExists(instance);
            Files.deleteIfExists(type);
        }
    }

    public void testRejectsMalformedRtcIds() {
        for (String input : new String[]{null, "", "RTC:contract:short",
                "OTHER:vendor:test:ContractRtc:Java:1.0", "ContractRtc?one=1?two=2"}) {
            assertNull(String.valueOf(input), manager.createComponent(input));
        }
        assertTrue(manager.getComponents().isEmpty());
    }

    public void testParsesContextOptionsWithEmptyAndCompoundValues() {
        StringBuffer type = new StringBuffer();
        Properties options = new Properties();
        options.setProperty("unchanged", "keep");
        assertTrue(manager.procContextArgs(" PeriodicEC ? rate=20&empty=&expression=a=b", type, options));
        assertEquals("PeriodicEC", type.toString());
        assertEquals("20", options.getProperty("rate"));
        assertNotNull(options.findNode("empty"));
        assertEquals("", options.getProperty("empty"));
        assertEquals("a=b", options.getProperty("expression"));
        assertEquals("keep", options.getProperty("unchanged"));
        assertTrue(manager.procContextArgs("PeriodicEC", new StringBuffer(), new Properties()));
    }

    public void testRejectsMalformedContextOptionsWithoutPartialUpdates() {
        for (String input : new String[]{null, "", "?rate=20", "PeriodicEC?rate=20&broken",
                "PeriodicEC?=20", "PeriodicEC?rate=20&&name=ec", "PeriodicEC?rate=20?name=ec"}) {
            StringBuffer type = new StringBuffer("original");
            Properties options = new Properties();
            options.setProperty("rate", "10");
            assertFalse(String.valueOf(input), manager.procContextArgs(input, type, options));
            assertEquals("original", type.toString());
            assertEquals("10", options.getProperty("rate"));
            assertEquals(1, options.propertyNames().size());
        }
    }

    public void testServantFindsComponentsByNameAndCategory() throws Exception {
        assertTrue(manager.activateManager());
        registerFactory();
        RTObject_impl component = manager.createComponent("ContractRtc?instance_name=sensor");
        assertNotNull(component);
        ManagerServant servant = new ManagerServant();
        for (String name : new String[]{"sensor", " test/sensor ", "*/sensor"}) {
            RTC.RTObject[] found = servant.get_components_by_name(name);
            assertEquals(name, 1, found.length);
            assertTrue(found[0]._is_equivalent(component.getObjRef()));
        }
        for (String name : new String[]{"missing", "other/sensor", "test/missing"}) {
            assertEquals(name, 0, servant.get_components_by_name(name).length);
        }
        assertEquals(ReturnCode_t.BAD_PARAMETER, servant.delete_component("missing"));
    }

    private void registerFactory() {
        Properties profile = new Properties(new String[]{"implementation_id", "ContractRtc",
                "type_name", "ContractRtc", "category", "test", "language", "Java", ""});
        assertTrue(manager.registerFactory(profile, PortComponent::new, component -> { }));
    }

    private PortService port(RTObject_impl component, String name) {
        PortService result = jp.go.aist.rtm.RTC.util.CORBA_RTCUtil.get_port_by_name(component.getObjRef(), name);
        assertNotNull(name, result);
        return result;
    }

    private static final class PortComponent extends DataFlowComponentBase {
        PortComponent(Manager manager) {
            super(manager);
        }

        @Override
        protected ReturnCode_t onInitialize() {
            addInPort("in", new InPort<>("in", new DataRef<>(new TimedLong(new Time(0, 0), 0))));
            addOutPort("out", new OutPort<>("out", new DataRef<>(new TimedLong(new Time(0, 0), 0))));
            return ReturnCode_t.RTC_OK;
        }
    }
}
