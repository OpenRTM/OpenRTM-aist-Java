package jp.go.aist.rtm.RTC;

import java.util.Arrays;
import junit.framework.TestCase;
import OpenRTM.InPortCdrHelper;
import OpenRTM.InPortCdrPOA;
import OpenRTM.PortStatus;
import org.omg.CORBA.ORB;
import org.omg.PortableServer.POA;
import org.omg.PortableServer.POAHelper;
import jp.go.aist.rtm.RTC.port.EncapsOutputStreamExt;

/** Exercises an IDL data-port call between independent ORB instances. */
public class OrbInteroperabilityTest extends TestCase {

    /** Verifies the requested implementation and a CDR payload over IIOP. */
    public void testCorbaCdrOverIiop() throws Exception {
        ORB server = ORB.init(new String[0], null);
        ORB client = null;
        Thread dispatcher = null;
        try {
            client = ORB.init(new String[0], null);
            String expectedClass = System.getProperty("org.omg.CORBA.ORBClass");
            if (expectedClass != null) {
                assertEquals(expectedClass, server.getClass().getName());
            }
            String expectedJar = System.getProperty("openrtm.test.orb.jar");
            if (expectedJar != null) {
                assertTrue(server.getClass().getResource("ORBImpl.class").toString()
                                 .contains(expectedJar));
            }

            EncapsOutputStreamExt stream = new EncapsOutputStreamExt(client, false);
            stream.write_long(0x12345678);
            final byte[] expected = {0x12, 0x34, 0x56, 0x78};
            assertTrue(Arrays.equals(expected, stream.getByteArray()));

            POA root = POAHelper.narrow(server.resolve_initial_references("RootPOA"));
            InPortCdrPOA endpoint = new InPortCdrPOA() {
                @Override
                public PortStatus put(byte[] value) {
                    return Arrays.equals(expected, value) ? PortStatus.PORT_OK : PortStatus.PORT_ERROR;
                }
            };
            root.the_POAManager().activate();
            String ior = server.object_to_string(root.servant_to_reference(endpoint));
            dispatcher = new Thread(server::run, "orb-compatibility-server");
            dispatcher.setDaemon(true);
            dispatcher.start();

            OpenRTM.InPortCdr remote = InPortCdrHelper.narrow(client.string_to_object(ior));
            assertEquals(PortStatus.PORT_OK, remote.put(stream.getByteArray()));
            assertEquals(PortStatus.PORT_ERROR, remote.put(new byte[] {0}));
        } finally {
            try {
                if (client != null) {
                    client.destroy();
                }
            } finally {
                server.destroy();
                if (dispatcher != null) {
                    dispatcher.join(5000);
                }
            }
        }
    }
}
