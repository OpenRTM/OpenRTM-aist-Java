package jp.go.aist.rtm.RTC.snmp;

import java.io.IOException;
import java.util.Arrays;
import junit.framework.TestCase;

public class SnmpV2ClientTest extends TestCase {
    private final SnmpV2Client client = new SnmpV2Client("test-community", 250);

    public void testRegistrationReplyPreservesNotificationAndName() throws IOException {
        String name = "manager-\u6e2c\u5b9a";
        byte[] packet = client.registrationReply(name, 0xffffffffL);
        SnmpV2Client.TrapPayload payload = client.decodeTrap(packet);

        assertEquals("1.3.6.1.6.3.1.1.5.1", payload.notificationOid);
        assertEquals("Register Device Reply", payload.message);
        assertEquals(name, payload.device);
    }

    public void testRejectsEveryTruncatedPacket() {
        byte[] packet = client.registrationReply("manager", 1);
        for (int length = 0; length < packet.length; length++) {
            assertRejected(client, Arrays.copyOf(packet, length));
        }
    }

    public void testRejectsWrongCommunityAndTrailingBytes() {
        byte[] packet = client.registrationReply("manager", 1);
        assertRejected(new SnmpV2Client("wrong-community", 250), packet);
        assertRejected(client, Arrays.copyOf(packet, packet.length + 1));
    }

    private void assertRejected(SnmpV2Client decoder, byte[] packet) {
        try {
            decoder.decodeTrap(packet);
            fail("Accepted invalid packet of length " + packet.length);
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
