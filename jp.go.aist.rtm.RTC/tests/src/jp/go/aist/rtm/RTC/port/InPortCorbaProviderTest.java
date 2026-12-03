package jp.go.aist.rtm.RTC.port;

import java.util.Vector;
import org.omg.CORBA.portable.OutputStream;
import junit.framework.TestCase;
import RTC.Time;
import RTC.TimedFloat;
import RTC.TimedFloatHelper;
import _SDOPackage.NVListHolder;
import jp.go.aist.rtm.RTC.buffer.RingBuffer;
import jp.go.aist.rtm.RTC.util.DataRef;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.ORBUtil;
import jp.go.aist.rtm.RTC.util.Properties;

public class InPortCorbaProviderTest extends TestCase {
    public void testPublishesCdrReferenceOnlyForMatchingInterface() throws Exception {
        InPortCorbaCdrProvider provider = new InPortCorbaCdrProvider();
        NVListHolder properties = new NVListHolder();
        NVUtil.appendStringValue(properties, "dataport.interface_type", "corba_any");
        assertFalse(provider.publishInterface(properties));
        assertEquals(-1, NVUtil.find_index(properties, "dataport.corba_cdr.inport_ref"));

        properties = new NVListHolder();
        NVUtil.appendStringValue(properties, "dataport.interface_type", "corba_cdr");
        assertTrue(provider.publishInterface(properties));
        assertNotNull(OpenRTM.InPortCdrHelper.narrow(
                NVUtil.find(properties, "dataport.corba_cdr.inport_ref").extract_Object()));
    }

    public void testRejectsWritesBeforeConnectorIsBound() {
        InPortCorbaCdrProvider provider = new InPortCorbaCdrProvider();
        assertEquals(OpenRTM.PortStatus.PORT_ERROR, provider.put(new byte[0]));
    }

    public void testPutWritesCdrToConnectorBuffer() throws Exception {
        InPortCorbaCdrProvider provider = new InPortCorbaCdrProvider();
        RingBuffer<OutputStream> buffer = new RingBuffer<>(8);
        ConnectorBase.ConnectorInfo profile = new ConnectorBase.ConnectorInfo(
                "test", "id", new Vector<String>(), new Properties());
        InPortPushConnector connector = new InPortPushConnector(
                profile, provider, new ConnectorListeners(), buffer);
        connector.setEndian(false);
        provider.setConnector(connector);

        TimedFloat sample = new TimedFloat(new Time(9, 20), 3.5f);
        EncapsOutputStreamExt cdr = new EncapsOutputStreamExt(ORBUtil.getOrb(), false);
        TimedFloatHelper.write(cdr, sample);
        assertEquals(OpenRTM.PortStatus.PORT_OK, provider.put(cdr.getByteArray()));

        DataRef<OutputStream> output = new DataRef<>(null);
        assertEquals(jp.go.aist.rtm.RTC.buffer.ReturnCode.BUFFER_OK, buffer.read(output));
        TimedFloat actual = TimedFloatHelper.read(output.v.create_input_stream());
        assertEquals(sample.data, actual.data, 0.0f);
        assertEquals(sample.tm.sec, actual.tm.sec);
        assertEquals(sample.tm.nsec, actual.tm.nsec);
    }
}
