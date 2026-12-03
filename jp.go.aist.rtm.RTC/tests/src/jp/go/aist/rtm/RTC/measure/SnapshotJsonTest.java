package jp.go.aist.rtm.RTC.measure;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import junit.framework.TestCase;

public class SnapshotJsonTest extends TestCase {
    public void testEncodesEmptySnapshot() {
        assertEquals("{}", SnapshotJson.encode(Collections.emptyMap()));
    }

    public void testEncodesNestedValuesAndEscapesStrings() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("rtc\"name", "A\\B\n\t");
        snapshot.put("cpu", 2.5);
        snapshot.put("unavailable", null);
        snapshot.put("ports", Collections.singletonMap("input", 3));

        assertEquals("{\"rtc\\\"name\":\"A\\\\B\\u000a\\u0009\","
                + "\"cpu\":2.5,\"unavailable\":null,\"ports\":{\"input\":3}}",
                SnapshotJson.encode(snapshot));
    }
}
