package me.stella.eidos.execution.engine;

import me.stella.eidos.execution.contract.AbandonableTask;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.contract.TaskMetrics;

import org.jetbrains.annotations.ApiStatus;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * A revocable view of a shared {@link EngineExecutor}: everything submitted through it can be stopped at once
 * without touching work submitted by anyone else.
 * <p>
 * {@link #close()} refuses new work, cancels this view's delayed and periodic tasks, skips its queued tasks
 * that have not started, and waits (up to a limit) for those still running. Afterwards none of the code
 * handed to this view runs again, which is what an unloading plugin needs before its jar closes.
 * {@link #markShuttingDown()} and {@link #close()} act on this view only; the shared executor keeps running.
 */
@ApiStatus.Internal
public final class ScopedExecutor implements EngineExecutor {

    private final EngineExecutor delegate;
    private final String name;
    private final Set<TaskHandle<?>> scheduled = ConcurrentHashMap.newKeySet();
    private final Object quiet = new Object();
    /** Tasks of this view currently running; guarded by {@link #quiet} for waiting. */
    private int running;
    private volatile boolean closed;

    public ScopedExecutor(EngineExecutor delegate, String name) {
        this.delegate = Objects.requireNonNull(delegate, "delegate cannot be null");
        this.name = Objects.requireNonNull(name, "name cannot be null");
    }

    // ------------------------------------------------------------------ immediate work

    @Override
    public boolean isMainThread() {
        return delegate.isMainThread();
    }

    @Override
    public TaskHandle<Void> submit(ExecutionMode mode, Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (closed) {
            return refused();
        }
        return delegate.submit(mode, guard(() -> {
            task.run();
            return null;
        }));
    }

    @Override
    public <T> TaskHandle<T> submit(ExecutionMode mode, Callable<T> task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (closed) {
            return refused();
        }
        return delegate.submit(mode, guard(task));
    }

    @Override
    public void execute(ExecutionMode mode, Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (closed) {
            throw closedException();
        }
        delegate.execute(mode, new ScopedTask(task));
    }

    @Override
    public boolean tryExecute(ExecutionMode mode, Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        return !closed && delegate.tryExecute(mode, new ScopedTask(task));
    }

    @Override
    public void reportUnhandled(String source, Throwable failure) {
        delegate.reportUnhandled(source, failure);
    }

    // ------------------------------------------------------------------ scheduled work

    @Override
    public TaskHandle<Void> schedule(ExecutionMode mode, Duration delay, Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (closed) {
            return refused();
        }
        return track(delegate.schedule(mode, delay, guardRunnable(task)));
    }

    @Override
    public <T> TaskHandle<T> schedule(ExecutionMode mode, Duration delay, Callable<T> task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (closed) {
            return refused();
        }
        return track(delegate.schedule(mode, delay, guard(task)));
    }

    @Override
    public TaskHandle<Void> scheduleAtFixedRate(ExecutionMode mode, Duration initialDelay, Duration period, Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (closed) {
            return refused();
        }
        return track(delegate.scheduleAtFixedRate(mode, initialDelay, period, guardRunnable(task)));
    }

    @Override
    public TaskHandle<Void> scheduleWithFixedDelay(ExecutionMode mode, Duration initialDelay, Duration delay, Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (closed) {
            return refused();
        }
        return track(delegate.scheduleWithFixedDelay(mode, initialDelay, delay, guardRunnable(task)));
    }

    private <T> TaskHandle<T> track(TaskHandle<T> handle) {
        scheduled.add(handle);
        handle.status().whenComplete((ignoredValue, ignoredError) -> scheduled.remove(handle));
        if (closed) {
            // Raced close(): it may have swept the set before this handle joined it.
            handle.cancel(false);
        }
        return handle;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public TaskMetrics metrics() {
        return delegate.metrics();
    }

    /** True once this view is closed, or when the shared executor is. */
    @Override
    public boolean isClosed() {
        return closed || delegate.isClosed();
    }

    /** Refuses new work through this view; the shared executor is unaffected. */
    @Override
    public void markShuttingDown() {
        closed = true;
    }

    /** Closes this view, waiting up to 2 seconds for its running tasks. The shared executor is unaffected. */
    @Override
    public void close() {
        close(Duration.ofSeconds(2));
    }

    /**
     * Closes this view: refuses new work, cancels its delayed and periodic tasks, and waits up to
     * {@code wait} for its running tasks to return.
     *
     * @return {@code true} if no task of this view is still running
     */
    public boolean close(Duration wait) {
        closed = true;
        for (TaskHandle<?> handle : scheduled.toArray(TaskHandle<?>[]::new)) {
            handle.cancel(false);
            scheduled.remove(handle);
        }
        // A task of this view that closes it waits only for the others (awaitQuiet discounts its own depth).
        // On the main thread a running task blocked on a SYNC hop cannot finish; the wait limit bounds that.
        return awaitQuiet(wait);
    }

    /** Number of tasks of this view currently running. */
    public int running() {
        synchronized (quiet) {
            return running;
        }
    }

    public String name() {
        return name;
    }

    private boolean awaitQuiet(Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        synchronized (quiet) {
            while (running > currentThreadRunning()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(quiet, remaining);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ task wrapping

    /** Whether the current thread is running a task of this view (and how many, for nested inline runs). */
    private final ThreadLocal<int[]> depth = new ThreadLocal<>();

    private int currentThreadRunning() {
        int[] mine = depth.get();
        return mine == null ? 0 : mine[0];
    }

    private boolean enter() {
        synchronized (quiet) {
            if (closed) {
                return false;
            }
            running++;
        }
        int[] mine = depth.get();
        if (mine == null) {
            mine = new int[1];
            depth.set(mine);
        }
        mine[0]++;
        return true;
    }

    private void exit() {
        int[] mine = depth.get();
        if (mine != null && --mine[0] == 0) {
            depth.remove();
        }
        synchronized (quiet) {
            if (--running == 0) {
                quiet.notifyAll();
            }
        }
    }

    private <T> Callable<T> guard(Callable<T> task) {
        return () -> {
            if (!enter()) {
                throw closedException();
            }
            try {
                return task.call();
            } finally {
                exit();
            }
        };
    }

    private Runnable guardRunnable(Runnable task) {
        return () -> {
            if (!enter()) {
                return;
            }
            try {
                task.run();
            } finally {
                exit();
            }
        };
    }

    private RejectedExecutionException closedException() {
        return new RejectedExecutionException("Eidos scope '" + name + "' is closed");
    }

    private <T> TaskHandle<T> refused() {
        return TaskHandle.completed(CompletableFuture.failedFuture(closedException()));
    }

    /**
     * Fire-and-forget task of this view. Keeps the {@link AbandonableTask} contract of the wrapped task, so a
     * LaneFlow run whose next hop is dropped still settles; if this view closed before the task started, the
     * task does not run and is abandoned instead.
     */
    private final class ScopedTask implements AbandonableTask {

        private final Runnable task;

        private ScopedTask(Runnable task) {
            this.task = task;
        }

        @Override
        public void run() {
            if (!enter()) {
                abandoned(closedException());
                return;
            }
            try {
                task.run();
            } finally {
                exit();
            }
        }

        @Override
        public void abandoned(Throwable reason) {
            if (task instanceof AbandonableTask abandonable) {
                abandonable.abandoned(reason);
            }
        }
    }
}
