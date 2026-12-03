package jp.go.aist.rtm.RTC.measure;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import junit.framework.TestCase;

public class ProcessMemoryTest extends TestCase {
    public void testSumsPrivatePagesAcrossMappings() throws IOException {
        assertEquals(2.0, parse("Shared_Clean: 100 kB\nPrivate_Clean: 512 kB\n"
                + "Private_Dirty: 512 kB\nPrivate_Dirty: 1024 kB\n"), 0.0);
        assertEquals(0.0, parse("Private_Clean: 0 kB\nPrivate_Dirty: 0 kB\n"), 0.0);
    }

    public void testRejectsMissingOrInvalidPrivatePageCounters() throws IOException {
        assertNull(parse("Private_Clean: 42 kB\n"));
        assertNull(parse("Private_Clean: 42 B\nPrivate_Dirty: 4 kB\n"));
        assertNull(parse("Private_Clean: -1 kB\nPrivate_Dirty: 0 kB\n"));
        assertNull(parse("Private_Clean: invalid kB\nPrivate_Dirty: 0 kB\n"));
        assertNull(parse("Private_Clean: 9223372036854775807 kB\nPrivate_Dirty: 1 kB\n"));
    }

    private Double parse(String text) throws IOException {
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            return ProcessMemory.readPrivatePages(reader);
        }
    }
}
