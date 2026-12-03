package jp.go.aist.rtm.RTC.port;

import RTC.ConnectorProfile;
import RTC.ConnectorProfileHolder;
import RTC.PortProfile;
import RTC.PortService;
import RTC.ReturnCode_t;
import RTC.TimedFloat;
import RTC.TimedFloatHelper;
import _SDOPackage.NVListHolder;
import java.util.Arrays;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.Manager;
import jp.go.aist.rtm.RTC.util.DataRef;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.Properties;
import jp.go.aist.rtm.RTC.util.TimedFloatFactory;

public class DataOutPortTest extends TestCase {
    private OutPort<TimedFloat> port;

    private Manager manager;

    @Override
    protected void setUp() {
        manager = Manager.init(new String[]{"-o", "naming.enable:NO",
                "-o", "manager.corba_servant:NO", "-o", "logger.enable:NO"});
        assertNotNull(manager);
        port = new OutPort<>("sample", new DataRef<>(TimedFloatFactory.create()));
        port.init(new Properties());
    }

    @Override
    protected void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    public void testProfileAdvertisesCurrentPortTypeAndTransports() {
        PortProfile profile = port.get_port_profile();
        NVListHolder values = new NVListHolder(profile.properties);
        assertEquals("unknown.sample", profile.name);
        assertEquals("DataOutPort", NVUtil.toString(values, "port.port_type"));
        assertEquals(TimedFloatHelper.id(), NVUtil.toString(values, "dataport.data_type"));
        assertTrue(Arrays.asList(NVUtil.toString(values, "dataport.interface_type").split(","))
                .containsAll(Arrays.asList("corba_cdr", "csp_channel")));
    }

    public void testRejectsFormerAnyTransportNames() {
        for (String transport : new String[]{"CORBA_Any", "TCP_Any"}) {
            Properties options = new Properties();
            options.setProperty("dataport.interface_type", transport);
            options.setProperty("dataport.dataflow_type", "push");
            options.setProperty("dataport.subscription_type", "flush");
            NVListHolder values = new NVListHolder();
            NVUtil.copyFromProperties(values, options);
            ConnectorProfileHolder profile = new ConnectorProfileHolder(
                    new ConnectorProfile("legacy", "id", new PortService[0], values.value));
            assertEquals(transport, ReturnCode_t.BAD_PARAMETER, port.subscribeInterfaces(profile));
            assertEquals(0, port.get_connector_profiles().length);
        }
    }

    public void testWriteWithoutConnectionReportsFailure() {
        assertFalse(port.write());
    }
}
