package jp.go.aist.rtm.RTC;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import junit.framework.TestCase;
import jp.go.aist.rtm.RTC.util.Properties;

public class ModuleProfilerTest extends TestCase {
    public void testReadsProfileEvenWhenProfilerFillsAnOutputPipe() throws Exception {
        boolean windows = java.io.File.separatorChar == '\\';
        Path directory = Files.createTempDirectory("openrtm-profiler-");
        Path script = directory.resolve(windows ? "profiler.cmd" : "profiler.sh");
        Path payload = directory.resolve("payload.txt");
        Manager manager = null;
        try {
            StringBuilder output = new StringBuilder();
            for (int i = 0; i < 4096; i++) {
                output.append("profiler diagnostic padding\n");
            }
            output.append("implementation_id: Test:Module\n");
            Files.write(payload, output.toString().getBytes(StandardCharsets.US_ASCII));
            String contents = windows
                    ? "@echo off\r\ntype \"%~dp0payload.txt\"\r\n"
                    : "#!/bin/sh\ncat \"$(dirname \"$0\")/payload.txt\"\n";
            Files.write(script, contents.getBytes(StandardCharsets.US_ASCII));
            if (!windows) {
                assertTrue(script.toFile().setExecutable(true));
            }
            manager = Manager.init(new String[]{"-o", "naming.enable:NO",
                    "-o", "manager.corba_servant:NO", "-o", "logger.enable:NO"});
            assertNotNull(manager);
            manager.getConfig().setProperty("manager.modules.Test.profile_cmd", script.toString());
            ArrayList<Properties> profiles = new ArrayList<>();
            new ModuleManager(manager.getConfig()).getModuleProfiles("Test",
                    new ArrayList<>(Collections.singletonList("fixture")), profiles);
            assertEquals(1, profiles.size());
            assertEquals("Test:Module", profiles.get(0).getProperty("implementation_id"));
            assertEquals("fixture", profiles.get(0).getProperty("module_file_path"));
        } finally {
            if (manager != null) {
                manager.shutdown();
            }
            Files.deleteIfExists(script);
            Files.deleteIfExists(payload);
            Files.deleteIfExists(directory);
        }
    }
}
