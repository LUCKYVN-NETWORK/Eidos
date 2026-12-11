package me.stella.eidos.execution.flow;

import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.contract.ExecutionMode;
import me.stella.eidos.execution.contract.TaskHandle;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * An immutable, reusable chain of work items, each pinned to an {@link ExecutionMode} lane, that passes one
 * value from item to item. Method names mirror {@link java.util.concurrent.CompletableFuture}.
 *
 * <pre>{@code
 * LaneFlow<Void, Void> refresh = LaneFlow
 *         .supply(ExecutionMode.SYNC, this::captureOnlineSnapshot)
 *         .thenApply(ExecutionMode.VIRTUAL, WorldSpatialSnapshot::fromMap)
 *         .thenAccept(ExecutionMode.ASYNC, snapshot -> current = snapshot);
 *
 * TaskHandle<Void> handle = executor.start(refresh);
 * }</pre>
 *
 * <h2>Execution</h2>
 * <ul>
 *     <li>Consecutive items on the same lane run back-to-back on the same thread; a lane change costs one
 *     dispatch. A {@code SYNC} item reached on the main thread runs in place.</li>
 *     <li>{@link #thenCompose} waits for the returned {@link CompletionStage} without blocking any thread, then dispatches the
 *     next item to its lane.</li>
 *     <li>The first failure skips the remaining items up to the next {@link #exceptionally} handler; without
 *     one, the run completes exceptionally.</li>
 *     <li>{@link TaskHandle#cancel(boolean)} stops the run before its next item and cancels a completion it is
 *     waiting on. An item already running is not interrupted.</li>
 *     <li>If a lane rejects work (engine closed or shutting down, main thread unavailable) the run completes
 *     exceptionally instead of waiting forever.</li>
 *     <li>The caller's context class loader is captured once per run and installed around every item.</li>
 * </ul>
 * Building a flow allocates; running a pre-built flow allocates one run object, its result future, and the
 * values the items return. {@link EidosExecutor#fire} skips the result future for runs nobody waits on.
 * Build flows once and keep them in fields on hot paths.
 *
 * @param <I> input value type ({@code Void} for flows started without input)
 * @param <O> output value type
 */
public final class LaneFlow<I, O> {

    enum Kind {
        APPLY,
        COMPOSE,
        RECOVER
    }

    record Node(Kind kind, ExecutionMode lane, Function<Object, Object> fn) {
    }

    private static final Node[] NO_NODES = new Node[0];
    private static final LaneFlow<Object, Object> INPUT = new LaneFlow<>(NO_NODES);

    private final Node[] nodes;

    private LaneFlow(Node[] nodes) {
        this.nodes = nodes;
    }

    // ------------------------------------------------------------------ entry points

    /**
     * A flow that starts from an input value and passes it on unchanged; append items to it.
     *
     * @param <T> type of the input value
     * @return an empty flow; it has no items until you append some
     */
    @SuppressWarnings("unchecked")
    public static <T> LaneFlow<T, T> input() {
        return (LaneFlow<T, T>) (LaneFlow<?, ?>) INPUT;
    }

    /**
     * A flow whose first item produces a value on {@code lane}. A checked exception thrown by {@code task}
     * fails the run with that exception.
     *
     * @param lane lane the task runs on, not null
     * @param task the work, not null
     * @param <O>  result type
     * @return a flow with one item, started without input
     */
    public static <O> LaneFlow<Void, O> supply(ExecutionMode lane, Callable<? extends O> task) {
        Objects.requireNonNull(task, "task");
        return LaneFlow.<Void>input().append(Kind.APPLY, lane, ignored -> {
            try {
                return task.call();
            } catch (RuntimeException | Error ex) {
                throw ex;
            } catch (Exception ex) {
                throw new LaneFlowException(ex);
            }
        });
    }

    /**
     * A flow whose first item runs {@code task} on {@code lane}.
     *
     * @param lane lane the task runs on, not null
     * @param task the work, not null
     * @return a flow with one item and no result, started without input
     */
    public static LaneFlow<Void, Void> run(ExecutionMode lane, Runnable task) {
        Objects.requireNonNull(task, "task");
        return LaneFlow.<Void>input().append(Kind.APPLY, lane, ignored -> {
            task.run();
            return null;
        });
    }

    // ------------------------------------------------------------------ chaining

    /**
     * Appends an item that transforms the previous value on {@code lane}.
     *
     * @param lane lane {@code fn} runs on, not null
     * @param fn   transformation, not null
     * @param <R>  new value type
     * @return a new flow; this flow is unchanged
     */
    public <R> LaneFlow<I, R> thenApply(ExecutionMode lane, Function<? super O, ? extends R> fn) {
        Objects.requireNonNull(fn, "fn");
        return append(Kind.APPLY, lane, erase(fn));
    }

    /**
     * Appends an item that consumes the previous value on {@code lane}; the flow's value becomes {@code null}.
     *
     * @param lane   lane {@code action} runs on, not null
     * @param action consumer, not null
     * @return a new flow; this flow is unchanged
     */
    public LaneFlow<I, Void> thenAccept(ExecutionMode lane, Consumer<? super O> action) {
        Objects.requireNonNull(action, "action");
        return append(Kind.APPLY, lane, value -> {
            action.accept(cast(value));
            return null;
        });
    }

    /**
     * Appends an item that runs {@code action} on {@code lane}, ignoring the previous value; the flow's value
     * becomes {@code null}.
     *
     * @param lane   lane {@code action} runs on, not null
     * @param action the work, not null
     * @return a new flow; this flow is unchanged
     */
    public LaneFlow<I, Void> thenRun(ExecutionMode lane, Runnable action) {
        Objects.requireNonNull(action, "action");
        return append(Kind.APPLY, lane, ignored -> {
            action.run();
            return null;
        });
    }

    /**
     * Runs {@code fn} on {@code lane}; the flow continues when the returned {@link CompletionStage} completes, without blocking.
     * A {@code null} result continues with {@code null}.
     *
     * @param lane lane {@code fn} runs on, not null; the continuation after the completion runs on the next item's lane
     * @param fn   returns the completion to wait for, not null
     * @param <R>  new value type
     * @return a new flow; this flow is unchanged
     */
    public <R> LaneFlow<I, R> thenCompose(ExecutionMode lane, Function<? super O, ? extends CompletionStage<R>> fn) {
        Objects.requireNonNull(fn, "fn");
        return append(Kind.COMPOSE, lane, erase(fn));
    }

    /**
     * Handles a failure from any earlier item on {@code lane} and continues with the returned value.
     * Skipped when no failure occurred.
     *
     * @param lane lane {@code fn} runs on, not null
     * @param fn   maps the failure to a replacement value, not null
     * @return a new flow; this flow is unchanged
     */
    public LaneFlow<I, O> exceptionally(ExecutionMode lane, Function<Throwable, ? extends O> fn) {
        Objects.requireNonNull(fn, "fn");
        return append(Kind.RECOVER, lane, erase(fn));
    }

    /**
     * Appends every item of {@code next}, feeding it this flow's output.
     *
     * @param next the flow to append, not null
     * @param <R>  its output type
     * @return a new flow; both inputs are unchanged
     */
    public <R> LaneFlow<I, R> thenFlow(LaneFlow<? super O, R> next) {
        Objects.requireNonNull(next, "next");
        if (next.nodes.length == 0) {
            return cast(this);
        }
        Node[] merged = Arrays.copyOf(nodes, nodes.length + next.nodes.length);
        System.arraycopy(next.nodes, 0, merged, nodes.length, next.nodes.length);
        return new LaneFlow<>(merged);
    }

    // ------------------------------------------------------------------ running

    /**
     * Starts this flow on {@code executor} with {@code input}. Equivalent to {@link EidosExecutor#start}; plugins
     * use that, since only the engine side holds an {@code EngineExecutor}.
     *
     * @param executor the engine to run on
     * @param input    the value given to the first item
     * @return a handle whose status completes with the last item's value
     */
    @ApiStatus.Internal
    public TaskHandle<O> startOn(EngineExecutor executor, I input) {
        return LaneFlowRun.start(executor, nodes, input);
    }

    /**
     * Starts this flow on {@code executor} with the value of {@code source} once it completes, without
     * blocking. A failed or cancelled source counts as a failure before the first item, so only
     * {@link #exceptionally} handlers run.
     *
     * @param executor the engine to run on
     * @param source   completion providing the input
     * @return a handle whose status completes with the last item's value
     */
    @ApiStatus.Internal
    public TaskHandle<O> startAfter(EngineExecutor executor, CompletionStage<? extends I> source) {
        return LaneFlowRun.startAfter(executor, nodes, source);
    }

    /**
     * Runs this flow on {@code executor} with {@code input} without a result future or handle. The run
     * cannot be cancelled. A failure no {@link #exceptionally} item handles, including a rejecting lane or
     * an engine closing while the run is queued, goes to {@code onFailure} if given, otherwise to
     * {@link EngineExecutor#reportUnhandled}. {@code onFailure} runs on whichever thread ends the run and
     * must not block.
     *
     * @param executor  the engine to run on, not null
     * @param input     the value given to the first item
     * @param onFailure receives unhandled failures, or {@code null} to log them
     */
    @ApiStatus.Internal
    public void fireOn(EngineExecutor executor, I input, @Nullable Consumer<? super Throwable> onFailure) {
        LaneFlowRun.fire(Objects.requireNonNull(executor, "executor"), nodes, input, onFailure);
    }

    /**
     * Number of items in the chain.
     *
     * @return the item count
     */
    public int size() {
        return nodes.length;
    }

    /**
     * Lane of the item at {@code index}, in chain order.
     *
     * @param index zero-based item position
     * @return the item's lane
     * @throws ArrayIndexOutOfBoundsException if {@code index} is out of range
     */
    public ExecutionMode lane(int index) {
        return nodes[index].lane();
    }

    @Override
    public String toString() {
        StringBuilder out = new StringBuilder("LaneFlow[");
        for (int i = 0; i < nodes.length; i++) {
            if (i > 0) {
                out.append(" -> ");
            }
            out.append(nodes[i].kind().name().toLowerCase()).append('@').append(nodes[i].lane());
        }
        return out.append(']').toString();
    }

    // ------------------------------------------------------------------ internals

    private <R> LaneFlow<I, R> append(Kind kind, ExecutionMode lane, Function<Object, Object> fn) {
        Objects.requireNonNull(lane, "lane");
        Node[] next = Arrays.copyOf(nodes, nodes.length + 1);
        next[nodes.length] = new Node(kind, lane, fn);
        return new LaneFlow<>(next);
    }

    @SuppressWarnings("unchecked")
    private static Function<Object, Object> erase(Function<?, ?> fn) {
        return (Function<Object, Object>) fn;
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object value) {
        return (T) value;
    }
}
