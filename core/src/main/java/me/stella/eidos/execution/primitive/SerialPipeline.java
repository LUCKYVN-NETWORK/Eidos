package me.stella.eidos.execution.primitive;

import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;

import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Lock-free MPSC FIFO actor guaranteeing strict per-key task ordering on a configured {@link ExecutionMode}.
 */
public final class SerialPipeline {

    private final EngineExecutor executor;
    private final ExecutionMode executionMode;
    private final Logger logger;
    private final Queue<Runnable> queue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean processing = new AtomicBoolean(false);
    private final LongAdder dispatched = new LongAdder();
    private final boolean discarding;

    /**
     * A pipeline that accepts and silently drops every task. Safe to share across keys.
     */
    public static SerialPipeline discarding(EngineExecutor executor, ExecutionMode executionMode, Logger logger) {
        return new SerialPipeline(executor, executionMode, logger, true);
    }

    public SerialPipeline(EngineExecutor executor, ExecutionMode executionMode, Logger logger) {
        this(executor, executionMode, logger, false);
    }

    private SerialPipeline(EngineExecutor executor, ExecutionMode executionMode, Logger logger, boolean discarding) {
        this.discarding = discarding;
        this.executor = Objects.requireNonNull(executor, "executor cannot be null");
        this.executionMode = Objects.requireNonNull(executionMode, "executionMode cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
    }

    public void schedule(Runnable task) {
        Objects.requireNonNull(task, "task cannot be null");
        if (discarding) {
            return;
        }
        queue.offer(task);
        tryProcess();
    }

    public int pendingCount() {
        return queue.size();
    }

    public long dispatchedCount() {
        return dispatched.sum();
    }

    public void clear() {
        queue.clear();
    }

    private void tryProcess() {
        if (!executor.isClosed() && processing.compareAndSet(false, true)) {
            executor.execute(executionMode, this::drain);
        }
    }

    private void drain() {
        try {
            Runnable task;
            while ((task = queue.poll()) != null) {
                try {
                    task.run();
                    dispatched.increment();
                } catch (Throwable t) {
                    logger.log(Level.WARNING, "SerialPipeline task failure", t);
                }
            }
        } finally {
            processing.set(false);
            if (!queue.isEmpty() && !executor.isClosed()) {
                tryProcess();
            }
        }
    }
}
