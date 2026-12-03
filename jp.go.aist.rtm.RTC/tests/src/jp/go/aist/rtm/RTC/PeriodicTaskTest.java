package jp.go.aist.rtm.RTC;

import junit.framework.TestCase;

import java.util.Vector;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.lang.Thread;
import jp.go.aist.rtm.RTC.util.TimeValue;
import jp.go.aist.rtm.RTC.TimeMeasure;

public class PeriodicTaskTest extends TestCase {
    /**
     * <p> Test initialization </p>
     */
    protected void setUp() throws Exception {
        super.setUp();
    }
    /**
     * <p> Test finalization </p>
     */
    protected void tearDown() throws Exception {
        super.tearDown();
    }
    /**
     * <p> </p>
     * 
     */
    public void test_case0() {
    }
    /**
     * <p>signal(),suspend(),resume(),finalize() </p>
     * 
     */
    public void test_signal() {
        MySvc mysvc = new MySvc();
        PeriodicTask p = new PeriodicTask();

        Logger logger = new Logger();
        mysvc.setLogger(logger);

        p.setTask(mysvc, "mysvc2");
        p.setPeriod(0.05);

        assertEquals("1:",0, logger.countLog("mysvc2"));
        p.activate();
        try {
            Thread.sleep(200);
        }
        catch(java.lang.InterruptedException e) {
        }
        p._suspend();

        int count;
        count = logger.countLog("mysvc2");
        try {
            Thread.sleep(200);
        }
        catch(java.lang.InterruptedException e) {
        }
        assertTrue("2:",count == logger.countLog("mysvc2"));

        p.signal();
        try {
            Thread.sleep(200);
        }
        catch(java.lang.InterruptedException e) {
        }
        assertEquals("3:",count+1 , logger.countLog("mysvc2"));
        p.signal();
        try {
            Thread.sleep(200);
        }
        catch(java.lang.InterruptedException e) {
        }
        assertTrue("4:",count+2 == logger.countLog("mysvc2"));

        logger.clearLog();
        p._resume();
        try {
            Thread.sleep(200);
        }
        catch(java.lang.InterruptedException e) {
        }
        p._suspend();
        try {
            Thread.sleep(200);
        }
        catch(java.lang.InterruptedException e) {
        }
        assertTrue("5:",6>logger.countLog("mysvc2"));
        assertTrue("6:"+logger.countLog("mysvc2"),2<logger.countLog("mysvc2"));

        p._finalize();
        try {
            Thread.sleep(200);
        }
        catch(java.lang.InterruptedException e) {
        }
    }
    /**
     * <p> setTask() </p>
     * 
     */
    public void test_setTask() throws InterruptedException {
        PeriodicTask task = new PeriodicTask();
        PeriodProbe probe = new PeriodProbe();
        assertTrue(task.setTask(probe, "sample"));
        assertEquals(0, probe.invocations.get());
        task.setPeriod(0.01);
        task.activate();
        try {
            assertTrue("Task callback was not invoked", probe.complete.await(4, TimeUnit.SECONDS));
        } finally {
            task._finalize();
        }
    }
    /**
     * <p> setPeriod()  </p>
     * 
     */
    public void test_setPeriod() throws InterruptedException {
        for (boolean useTimeValue : new boolean[]{false, true}) {
            PeriodicTask task = new PeriodicTask();
            PeriodProbe probe = new PeriodProbe();
            task.setTask(probe, "sample");
            if (useTimeValue) {
                task.setPeriod(new TimeValue(0.050));
            } else {
                task.setPeriod(0.050);
            }

            task.activate();
            try {
                assertTrue("Periodic callback stalled", probe.complete.await(4, TimeUnit.SECONDS));
                assertTrue("Three periods must take at least 120 ms",
                        TimeUnit.NANOSECONDS.toMillis(probe.last - probe.first) >= 120);
            } finally {
                task._finalize();
            }
        }
    }

    public static final class PeriodProbe {
        final CountDownLatch complete = new CountDownLatch(1);
        final AtomicInteger invocations = new AtomicInteger();
        long first;
        long last;

        public int sample() {
            int count = invocations.incrementAndGet();
            if (count == 1) {
                first = System.nanoTime();
            } else if (count == 4) {
                last = System.nanoTime();
                complete.countDown();
            }
            return 0;
        }
    }

    /**
     * <p> executionMeasure </p>
     * The execution cycle is 50ms. The execution time of svc is 30ms. 
     * 
     */
    public void test_executionMeasure() throws InterruptedException {
        PeriodicTask task = new PeriodicTask();
        MySvc service = new MySvc();
        service.setLogger(new Logger());
        assertTrue(task.setTask(service, "mysvc3"));
        task.setPeriod(0.05);
        task.executionMeasure(true);
        task.executionMeasureCount(2);
        task.activate();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            TimeMeasure.Statistics sample = task.getExecStat();
            while (sample.mean_interval == 0.0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
                sample = task.getExecStat();
            }
            assertTrue("Execution time must include the 30 ms callback", sample.mean_interval >= 0.015);
            assertTrue(sample.min_interval <= sample.mean_interval);
            assertTrue(sample.mean_interval <= sample.max_interval);
            assertTrue(sample.std_deviation >= 0.0);
        } finally {
            task._finalize();
        }
    }
    /**
     * <p> executionMeasure </p>
     * The execution cycle is 50ms. The execution time of svc is 30ms. 
     * 
     */
    public void test_periodicMeasure() throws InterruptedException {
        PeriodicTask task = new PeriodicTask();
        assertTrue(task.setTask(new PeriodProbe(), "sample"));
        task.setPeriod(0.05);
        task.periodicMeasure(true);
        task.periodicMeasureCount(2);
        task.activate();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            TimeMeasure.Statistics sample = task.getPeriodStat();
            while (sample.mean_interval == 0.0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
                sample = task.getPeriodStat();
            }
            assertTrue("Periodic statistics were not published", sample.mean_interval >= 0.025);
            assertTrue(sample.min_interval <= sample.mean_interval);
            assertTrue(sample.mean_interval <= sample.max_interval);
            assertTrue(sample.std_deviation >= 0.0);
        } finally {
            task._finalize();
        }

        PeriodicTask incomplete = new PeriodicTask();
        PeriodProbe probe = new PeriodProbe();
        assertTrue(incomplete.setTask(probe, "sample"));
        incomplete.setPeriod(0.05);
        incomplete.periodicMeasure(true);
        incomplete.periodicMeasureCount(100);
        incomplete.activate();
        try {
            assertTrue("Periodic callbacks stalled", probe.complete.await(4, TimeUnit.SECONDS));
            assertEquals(0.0, incomplete.getPeriodStat().mean_interval, 0.0);
        } finally {
            incomplete._finalize();
        }
    }

}

/**
 * <p>  </p>
 */
class MySvc {
    public int mysvc() {
//        static int cnt;
        System.out.println("mysvc(): " + cnt);
        ++cnt;
        try {
            Thread.sleep(10);
        }
        catch(java.lang.InterruptedException e) {
        }
        return 0;
    }

    public int mysvc2() {
        if (m_logger != null) {
            m_logger.log("mysvc2");
        } 
        return 0;
    }

    public int mysvc3() {
        if (m_logger != null) {
            m_logger.log("mysvc3");
        }
        try {
            Thread.sleep(30);
        }
        catch(java.lang.InterruptedException e) {
        }
        return 0;
    }

    public static void setLogger(Logger logger) {
        m_logger = logger;
    }

    static int cnt;
    private static Logger m_logger;
}
/**
 * <p>  </p>
 */
class Logger {
    public void log(final String msg) {
        m_log.add(msg);
    }
		
    public int countLog(final String msg) {
        int count = 0;
        for (int i = 0; i < (int) m_log.size(); ++i) {
            if (m_log.elementAt(i) == msg) {
                ++count;
             }
        }
        return count;
    }

    public void clearLog() {
        m_log.clear();
    }
    private Vector<String> m_log = new Vector<String>();
};

