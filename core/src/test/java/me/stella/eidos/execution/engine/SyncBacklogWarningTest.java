package me.stella.eidos.execution.engine;

import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The SYNC drain warns when the queue stays deep across consecutive drains, rate-limited, on a manually driven
 * main thread and a logical clock.
 */
class SyncBacklogWarningTest {

    private static final int DEPTH = 5;
    private static final int DRAINS = 3;

    private final List<String> warnings = new ArrayList<>();
    private final AtomicLong nanos = new AtomicLong();
    private Runnable scheduledDrain;
    private BukkitSyncDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        BukkitSyncDispatcher.MainThreadHost host = new BukkitSyncDispatcher.MainThreadHost() {
            @Override
            public boolean isPrimaryThread() {
                return false;
            }

            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public String name() {
                return "TestPlugin";
            }

            @Override
            public BukkitTask runTask(Runnable task) {
                scheduledDrain = task;
                return (BukkitTask) Proxy.newProxyInstance(BukkitTask.class.getClassLoader(),
                        new Class<?>[]{BukkitTask.class}, (proxy, method, args) -> null);
            }

            @Override
            public BukkitTask runTaskLater(Runnable task, long delayTicks) {
                throw new UnsupportedOperationException();
            }

            @Override
            public BukkitTask runTaskTimer(Runnable task, long delayTicks, long periodTicks) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void warn(String message, Throwable failure) {
                warnings.add(message);
            }
        };
        dispatcher = new BukkitSyncDispatcher(host, DEPTH, DRAINS, TimeUnit.MINUTES.toNanos(1), nanos::get);
    }

    /** Queues {@code items} off-thread hops, then runs the scheduled drain as one main-thread tick. */
    private void tick(int items) {
        for (int i = 0; i < items; i++) {
            dispatcher.runSync(() -> { });
        }
        Runnable drain = scheduledDrain;
        scheduledDrain = null;
        drain.run();
    }

    @Test
    void warnsAfterConsecutiveDeepDrainsAndThenOncePerInterval() {
        tick(DEPTH + 1);
        tick(DEPTH + 1);
        assertTrue(warnings.isEmpty(), "two deep drains are below the streak");

        tick(DEPTH + 1);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("TestPlugin") && warnings.get(0).contains("6 tasks"), warnings.get(0));

        for (int i = 0; i < 10; i++) {
            tick(DEPTH + 1);
        }
        assertEquals(1, warnings.size(), "rate-limited within the interval");

        nanos.addAndGet(TimeUnit.SECONDS.toNanos(61));
        tick(DEPTH + 1);
        assertEquals(2, warnings.size(), "warns again once the interval passed");
    }

    @Test
    void aShallowDrainResetsTheStreakAndNormalLoadNeverWarns() {
        for (int round = 0; round < 20; round++) {
            tick(DEPTH + 1);
            tick(DEPTH + 1);
            tick(1);
        }
        assertTrue(warnings.isEmpty(), "streak broken by a shallow drain every third tick");

        for (int round = 0; round < 100; round++) {
            tick(DEPTH);
        }
        assertTrue(warnings.isEmpty(), "depth at the threshold is not a backlog");
    }
}
