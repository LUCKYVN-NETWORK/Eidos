package me.stella.eidos.execution.flow;

import me.stella.eidos.execution.contract.AbandonableTask;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;
import me.stella.eidos.execution.flow.LaneFlow.Kind;
import me.stella.eidos.execution.flow.LaneFlow.Node;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * One run of a {@link LaneFlow}.
 * <p>
 * Exactly one thread advances a run at a time: the starting thread, a lane thread after a dispatch, or the
 * thread completing an awaited future. Ownership moves only through {@link EngineExecutor#tryExecute} or a
 * future completion, both of which publish the plain fields below. After handing ownership off, the
 * advancing thread returns without touching the run again.
 * <p>
 * A run started with {@link #fire} has no result future: it cannot be cancelled, and a failure no
 * {@code exceptionally} item handles goes to its failure sink instead.
 */
final class LaneFlowRun<O> implements TaskHandle<O>, AbandonableTask {

    private final EngineExecutor executor;
    private final Node[] nodes;
    /** {@code null} for fire-and-forget runs. */
    private final @Nullable CompletableFuture<O> result;
    private final @Nullable Consumer<? super Throwable> failureSink;
    private final @Nullable ClassLoader loader;

    /** Fire-and-forget runs only; touched solely by the thread that owns the run. */
    private boolean finished;

    private int index;
    private @Nullable Object value;
    private @Nullable Throwable failure;
    /** Lane of the thread currently advancing this run; {@code null} when it is not a known lane thread. */
    private @Nullable ExecutionMode currentLane;
    private @Nullable ExecutionMode pendingLane;
    private volatile @Nullable CompletableFuture<?> awaiting;

    private LaneFlowRun(EngineExecutor executor, Node[] nodes, boolean tracked,
                        @Nullable Consumer<? super Throwable> failureSink) {
        this.executor = executor;
        this.nodes = nodes;
        this.result = tracked ? new CompletableFuture<>() : null;
        this.failureSink = failureSink;
        this.loader = Thread.currentThread().getContextClassLoader();
    }

    static <O> TaskHandle<O> start(EngineExecutor executor, Node[] nodes, @Nullable Object input) {
        LaneFlowRun<O> run = new LaneFlowRun<>(executor, nodes, true, null);
        run.value = input;
        run.advance();
        return run;
    }

    static <O> TaskHandle<O> startAfter(EngineExecutor executor, Node[] nodes, CompletionStage<?> source) {
        LaneFlowRun<O> run = new LaneFlowRun<>(executor, nodes, true, null);
        run.await(source.toCompletableFuture());
        return run;
    }

    static void fire(EngineExecutor executor, Node[] nodes, @Nullable Object input,
                     @Nullable Consumer<? super Throwable> failureSink) {
        LaneFlowRun<Object> run = new LaneFlowRun<>(executor, nodes, false, failureSink);
        run.value = input;
        run.advance();
    }

    // ------------------------------------------------------------------ TaskHandle

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
        if (result == null) {
            return false;
        }
        boolean cancelled = result.cancel(mayInterruptIfRunning);
        CompletableFuture<?> pending = awaiting;
        if (cancelled && pending != null) {
            pending.cancel(mayInterruptIfRunning);
        }
        return cancelled;
    }

    @Override
    public CompletableFuture<O> status() {
        if (result == null) {
            throw new IllegalStateException("fire-and-forget runs have no status");
        }
        return result;
    }

    // ------------------------------------------------------------------ lane entry

    @Override
    public void run() {
        currentLane = pendingLane;
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        boolean swap = loader != null && previous != loader;
        if (swap) {
            thread.setContextClassLoader(loader);
        }
        try {
            advance();
        } finally {
            if (swap) {
                thread.setContextClassLoader(previous);
            }
        }
    }

    @Override
    public void abandoned(Throwable reason) {
        settleFailure(reason);
    }

    // ------------------------------------------------------------------ state machine

    private void advance() {
        try {
            while (!isDone()) {
                int next = nextApplicable();
                if (next >= nodes.length) {
                    finish();
                    return;
                }
                Node node = nodes[next];
                if (node.lane() != currentLane) {
                    index = next;
                    dispatch(node.lane());
                    return;
                }
                index = next + 1;
                Object in;
                if (node.kind() == Kind.RECOVER) {
                    in = failure;
                    failure = null;
                } else {
                    in = value;
                }
                Object out;
                try {
                    out = node.fn().apply(in);
                } catch (Throwable t) {
                    fail(t);
                    continue;
                }
                if (node.kind() != Kind.COMPOSE) {
                    value = out;
                } else if (out == null) {
                    value = null;
                } else {
                    CompletableFuture<?> pending = ((CompletionStage<?>) out).toCompletableFuture();
                    if (!pending.isDone()) {
                        await(pending);
                        return;
                    }
                    take(pending);
                }
            }
        } catch (Throwable unexpected) {
            settleFailure(unexpected);
        }
    }

    /**
     * Index of the next item to run: handlers are skipped on success, other items while a failure is pending.
     */
    private int nextApplicable() {
        int i = index;
        boolean failing = failure != null;
        while (i < nodes.length && failing != (nodes[i].kind() == Kind.RECOVER)) {
            i++;
        }
        return i;
    }

    private void dispatch(ExecutionMode lane) {
        pendingLane = lane;
        currentLane = null;
        if (!executor.tryExecute(lane, this)) {
            settleFailure(new RejectedExecutionException(
                    "Lane " + lane + " rejected work: execution engine closed or main thread unavailable"));
        }
    }

    private void await(CompletableFuture<?> pending) {
        currentLane = null;
        awaiting = pending;
        if (isDone()) {
            pending.cancel(false);
        }
        pending.whenComplete((ignoredValue, ignoredError) -> {
            awaiting = null;
            take(pending);
            advance();
        });
    }

    private void take(CompletableFuture<?> done) {
        try {
            value = done.join();
        } catch (CompletionException | CancellationException ex) {
            fail(ex);
        }
    }

    private void fail(Throwable t) {
        failure = unwrap(t);
        value = null;
    }

    @SuppressWarnings("unchecked")
    private void finish() {
        if (failure != null) {
            settleFailure(failure);
        } else if (result != null) {
            result.complete((O) value);
        } else {
            finished = true;
        }
    }

    private boolean isDone() {
        return result != null ? result.isDone() : finished;
    }

    private void settleFailure(Throwable t) {
        if (result != null) {
            result.completeExceptionally(t);
            return;
        }
        if (finished) {
            return;
        }
        finished = true;
        try {
            if (failureSink != null) {
                failureSink.accept(t);
            } else {
                executor.reportUnhandled("LaneFlow", t);
            }
        } catch (Throwable sinkFailure) {
            sinkFailure.addSuppressed(t);
            executor.reportUnhandled("LaneFlow failure sink", sinkFailure);
        }
    }

    private static Throwable unwrap(Throwable t) {
        Throwable current = t;
        while ((current instanceof CompletionException
                || current instanceof ExecutionException
                || current instanceof LaneFlowException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
