package jp.go.aist.rtm.RTC.port;

import junit.framework.TestCase;
import RTC.ConnectorProfile;
import RTC.PortService;
import RTC.ReturnCode_t;
import RTC.TimedFloat;
import jp.go.aist.rtm.RTC.Manager;
import jp.go.aist.rtm.RTC.util.CORBA_RTCUtil;
import jp.go.aist.rtm.RTC.util.DataRef;
import jp.go.aist.rtm.RTC.util.Properties;
import jp.go.aist.rtm.RTC.util.TimedFloatFactory;

public class DataInOutPortTest extends TestCase {
    private Manager manager;

    @Override
    protected void setUp() {
        manager = Manager.init(new String[]{"-o", "naming.enable:NO",
                "-o", "manager.corba_servant:NO", "-o", "logger.enable:NO"});
        assertNotNull(manager);
        assertTrue(manager.activateManager());
    }

    @Override
    protected void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
    }

    public void testCdrTransferWithOverwritePolicy() {
        assertTransfer("overwrite");
    }

    public void testCdrTransferWithBlockingPolicy() {
        assertTransfer("block");
    }

    private void assertTransfer(String fullPolicy) {
        DataRef<TimedFloat> incoming = new DataRef<>(TimedFloatFactory.create());
        DataRef<TimedFloat> outgoing = new DataRef<>(TimedFloatFactory.create());
        InPort<TimedFloat> in = new InPort<>("input", incoming);
        OutPort<TimedFloat> out = new OutPort<>("output", outgoing);
        in.init(new Properties());
        out.init(new Properties());
        PortService input = in.getPortRef();
        PortService output = out.getPortRef();

        Properties connection = new Properties();
        connection.setProperty("dataport.interface_type", "corba_cdr");
        connection.setProperty("dataport.dataflow_type", "push");
        connection.setProperty("dataport.subscription_type", "flush");
        connection.setProperty("dataport.inport.buffer.write.full_policy", fullPolicy);

        assertEquals(ReturnCode_t.RTC_OK, CORBA_RTCUtil.connect("cdr", connection, output, input));
        try {
            ConnectorProfile[] profiles = input.get_connector_profiles();
            assertEquals(1, profiles.length);
            assertEquals(profiles[0].connector_id, output.get_connector_profiles()[0].connector_id);
            for (float sample : new float[]{0, 3.5f, -12.75f}) {
                outgoing.v.data = sample;
                assertTrue(out.write());
                assertTrue(in.read());
                assertEquals(sample, incoming.v.data, 0.0f);
            }
            assertEquals(ReturnCode_t.RTC_OK, output.disconnect(profiles[0].connector_id));
            assertEquals(0, input.get_connector_profiles().length);
        } finally {
            output.disconnect_all();
        }
    }
}
