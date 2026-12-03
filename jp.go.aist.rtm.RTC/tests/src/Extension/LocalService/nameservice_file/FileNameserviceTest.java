package Extension.LocalService.nameservice_file;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class FileNameserviceTest extends TestCase {
    private FileNameservice service;
    private Path directory;

    @Override
    protected void setUp() throws IOException {
        directory = Files.createTempDirectory("file-naming-test-");
        service = new FileNameservice();
        Properties settings = new Properties();
        settings.setProperty("base_path", directory.toString());
        service.reinit(settings);
    }

    @Override
    protected void tearDown() throws IOException {
        service._finalize();
        Files.deleteIfExists(directory.resolve("system/node.rtc"));
        Files.deleteIfExists(directory.resolve("system"));
        Files.deleteIfExists(directory);
    }

    public void testRegistersUpdatesAndUnregistersTreeEntry() throws IOException {
        String[] names = {"system/node.rtc"};
        Path node = directory.resolve(names[0]);
        service.onRegisterNameservice(names, new String[]{"IOR:", "first"});
        assertEquals("IOR:first", new String(Files.readAllBytes(node), StandardCharsets.US_ASCII));
        service.onRegisterNameservice(names, new String[]{"IOR:second"});
        assertEquals("IOR:second", new String(Files.readAllBytes(node), StandardCharsets.US_ASCII));
        service.onUnregisterNameservice(names);
        assertFalse(Files.exists(node));
        service.onUnregisterNameservice(names);
    }

    public void testDirectoryObstructionLeavesExistingFileIntact() throws IOException {
        Path path = directory.resolve("system");
        Files.write(path, new byte[]{12});
        service.onRegisterNameservice(new String[]{"system/node.rtc"}, new String[]{"IOR:test"});
        assertFalse(Files.exists(path.resolve("node.rtc")));
        assertEquals(12, Files.readAllBytes(path)[0]);
    }
}
