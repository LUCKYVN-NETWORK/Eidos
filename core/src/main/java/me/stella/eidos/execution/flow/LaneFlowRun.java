package me.stella.eidos.execution.flow;

import me.stella.eidos.execution.contract.AbandonableTask;
import me.stella.eidos.execution.contract.EidosExecutor;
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

/**
 * One run of a {@link LaneFlow}.
 * <p>
 * Exactly one thread advances a run at a time: the starting thread, a lane thread after a dispatch, or the
 * thread completing an awaited stage. Ownership moves only through {@link EidosExecutor#tryExecute} or a
 * future completion, both of which publish the plain fields below. After handing ownership off, the
 * advancing thread returns without touching the run again.
 */
final class LaneFlowRun<O> implements TaskHandle<O>, AbandonableTask {

    private final EidosExecutor executor;
    private final Node[] nodes;
    private final CompletableFuture<O> result = new CompletableFuture<>();
    private final @Nullable ClassLoader loader;

    private int index;
    private @Nullable Object value;
    private @Nullable Throwable failure;
    /** Lane of the thread currently advancing this run; {@code null} when it is not a known lane thread. */
    private @Nullable ExecutionMode currentLane;
    private @Nullable ExecutionMode pendingLane;
    private volatile @Nullable CompletableFuture<?> awaiting;

    private LaneFlowRun(EidosExecutor executor, Node[] nodes) {
        this.executor = executor;
        this.nodes = nodes;
        this.loader = Thread.currentThread().getContextClassLoader();
    }

    static <O> TaskHandle<O> start(EidosExecutor executor, Node[] nodes, @Nullable Object input) {
        LaneFlowRun<O> run = new LaneFlowRun<>(executor, nodes);
        run.value = input;
        run.advance();
        return run;
    }

    static <O> TaskHandle<O> startAfter(EidosExecutor executor, Node[] nodes, CompletionStage<?> source) {
        LaneFlowRun<O> run = new LaneFlowRun<>(executor, nodes);
        run.await(source.toCompletableFuture());
        return run;
    }

    // ------------------------------------------------------------------ TaskHandle

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
        boolean cancelled = result.cancel(mayInterruptIfRunning);
        CompletableFuture<?> pending = awaiting;
        if (cancelled && pending != null) {
            pending.cancel(mayInterruptIfRunning);
        }
        return cancelled;
    }

    @Override
    public CompletableFuture<O> status() {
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
        result.completeExceptionally(reason);
    }

    // ------------------------------------------------------------------ state machine

    private void advance() {
        try {
            while (!result.isDone()) {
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
                    CompletableFuture<?> stage = ((CompletionStage<?>) out).toCompletableFuture();
                    if (!stage.isDone()) {
                        await(stage);
                        return;
                    }
                    take(stage);
                }
            }
        } catch (Throwable unexpected) {
            result.completeExceptionally(unexpected);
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
            result.completeExceptionally(new RejectedExecutionException(
                    "Lane " + lane + " rejected work: execution engine closed or main thread unavailable"));
        }
    }

    private void await(CompletableFuture<?> stage) {
        currentLane = null;
        awaiting = stage;
        if (result.isDone()) {
            stage.cancel(false);
        }
        stage.whenComplete((ignoredValue, ignoredError) -> {
            awaiting = null;
            take(stage);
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
            result.completeExceptionally(failure);
        } else {
            result.complete((O) value);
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
