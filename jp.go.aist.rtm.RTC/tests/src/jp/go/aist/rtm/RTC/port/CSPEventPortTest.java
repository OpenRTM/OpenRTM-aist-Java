package jp.go.aist.rtm.RTC.port;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;
import _SDOPackage.NVListHolder;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.NVUtil;
import jp.go.aist.rtm.RTC.util.Properties;

public class CSPEventPortTest extends TestCase {
    public void testRecognizesBoundEvents() {
        CSPEventPort port = new CSPEventPort("events");
        port.bindEvent0("start", () -> { });
        port.bindEvent1("speed", value -> { }, input -> input.read_long());
        assertTrue(port.acceptEvent("start"));
        assertTrue(port.acceptEvent("speed"));
        assertFalse(port.acceptEvent("unknown"));
    }

    public void testRejectsBlankEventName() {
        CSPEventPort port = new CSPEventPort("events");
        try {
            port.bindEvent0("  ", () -> { });
            fail("Accepted a blank event name");
        } catch (IllegalArgumentException expected) {
            assertFalse(port.acceptEvent("  "));
        }
    }

    public void testUnconnectedPortHasNoEvent() throws InterruptedException {
        assertFalse(new CSPEventPort("events").readEvent(0));
    }

    public void testDispatchDecodesBothByteOrders() {
        CSPEventPort port = new CSPEventPort("events");
        AtomicInteger value = new AtomicInteger();
        port.bindEvent1("speed", value::set, input -> input.read_long());
        int expected = 0x12345678;
        for (ByteOrder order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            value.set(0);
            byte[] bytes = ByteBuffer.allocate(4).order(order).putInt(expected).array();
            assertTrue(port.dispatch(metadata("speed", order), bytes));
            assertEquals(expected, value.get());
        }
    }

    public void testDispatchRejectsUnknownEventAndTruncatedData() {
        CSPEventPort port = new CSPEventPort("events");
        port.bindEvent1("speed", value -> fail("Unexpected event delivery"), input -> input.read_long());
        assertFalse(port.dispatch(metadata("unknown", ByteOrder.BIG_ENDIAN), new byte[4]));
        assertFalse(port.dispatch(metadata("speed", ByteOrder.BIG_ENDIAN), new byte[1]));
    }

    private CSPPort.InputMetadata metadata(String event, ByteOrder order) {
        Properties settings = new Properties();
        settings.setProperty("dataport.fsm_event_name", event);
        settings.setProperty("dataport.serializer.cdr.endian", order == ByteOrder.BIG_ENDIAN ? "big" : "little");
        NVListHolder values = new NVListHolder();
        NVUtil.copyFromProperties(values, settings);
        return new CSPPort.InputMetadata(values);
    }
}
