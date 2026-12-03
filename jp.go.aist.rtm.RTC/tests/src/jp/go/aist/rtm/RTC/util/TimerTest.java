package jp.go.aist.rtm.RTC.util;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import junit.framework.TestCase;

public class TimerTest extends TestCase {
    private static final int TICKS = 10;

    public void test_registerListener() throws InterruptedException {
        assertReceivesTicks(createTimer(), new Listener());
    }

    public void test_activate_multi_timers_continuously() throws InterruptedException {
        assertReceivesTicks(createTimer(), new Listener());
        assertReceivesTicks(createTimer(), new Listener());
    }

    public void test_activate_multi_timers_concurrently() throws InterruptedException {
        Timer first = createTimer();
        Timer second = createTimer();
        Listener firstListener = new Listener();
        Listener secondListener = new Listener();
        first.registerListener(firstListener, new TimeValue(0, 100_000));
        second.registerListener(secondListener, new TimeValue(0, 100_000));
        first.start();
        second.start();
        try {
            assertTrue("First timer did not invoke its listener", firstListener.awaitTicks());
            assertTrue("Second timer did not invoke its listener", secondListener.awaitTicks());
        } finally {
            first.stop();
            second.stop();
        }
    }

    public void test_regist_unregist() {
        Timer timer = createTimer();
        Listener registered = new Listener();
        timer.registerListener(registered, new TimeValue(1, 0));
        assertTrue(timer.unregisterListener(registered));
        assertFalse(timer.unregisterListener(registered));
        assertFalse(timer.unregisterListener(new Listener()));
    }

    private Timer createTimer() {
        return new Timer(new TimeValue(0, 50_000));
    }

    private void assertReceivesTicks(Timer timer, Listener listener) throws InterruptedException {
        timer.registerListener(listener, new TimeValue(0, 100_000));
        timer.start();
        try {
            assertTrue("Listener did not receive ten callbacks", listener.awaitTicks());
        } finally {
            timer.stop();
        }
    }

    private static final class Listener implements ListenerBase {
        private final CountDownLatch ticks = new CountDownLatch(TICKS);
        private long firstTick;
        private long tenthTick;

        @Override
        public void invoke() {
            if (ticks.getCount() == TICKS) {
                firstTick = System.nanoTime();
            } else if (ticks.getCount() == 1) {
                tenthTick = System.nanoTime();
            }
            ticks.countDown();
        }

        boolean awaitTicks() throws InterruptedException {
            if (!ticks.await(5, TimeUnit.SECONDS)) {
                return false;
            }
            assertTrue("The 100 ms listener fired too frequently",
                    tenthTick - firstTick >= TimeUnit.MILLISECONDS.toNanos(700));
            return true;
        }
    }
}
