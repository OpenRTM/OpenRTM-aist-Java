package jp.go.aist.rtm.RTC;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import junit.framework.TestCase;

public class ManagerShutdownTest extends TestCase {
    public void testShutdownReleasesJoinAndOnlyRunsOnce() throws InterruptedException {
        TestManager manager = new TestManager();
        CountDownLatch joining = new CountDownLatch(1);
        CountDownLatch joined = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            joining.countDown();
            manager.join();
            joined.countDown();
        });
        waiter.setDaemon(true);
        waiter.start();
        try {
            assertTrue(joining.await(2, TimeUnit.SECONDS));
            assertFalse(joined.await(50, TimeUnit.MILLISECONDS));
            manager.shutdown();
            assertTrue(joined.await(2, TimeUnit.SECONDS));
            manager.shutdown();
            assertEquals(1, manager.orbShutdowns);
        } finally {
            waiter.interrupt();
        }
    }

    public void testShutdownReturnsWithBackgroundRunner() throws InterruptedException {
        TestManager manager = new TestManager();
        manager.runManager(true);
        Thread shutdown = new Thread(manager::shutdown);
        shutdown.setDaemon(true);
        shutdown.start();
        shutdown.join(2000);
        assertFalse(shutdown.isAlive());
        assertEquals(1, manager.orbShutdowns);
    }

    private static final class TestManager extends Manager {
        int orbShutdowns;
        @Override protected void shutdownComponents() { }
        @Override protected void shutdownNaming() { }
        @Override protected void shutdownORB() { orbShutdowns++; }
    }
}
