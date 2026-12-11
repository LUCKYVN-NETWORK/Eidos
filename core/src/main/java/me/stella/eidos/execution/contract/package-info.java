/**
 * Running work on the right thread: {@link me.stella.eidos.execution.contract.EidosExecutor} and the types
 * around it. You get an executor from {@code EidosScope#executor()}; it belongs to your scope, so its delayed and
 * periodic tasks stop when the scope closes.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * Three lanes ({@link me.stella.eidos.execution.contract.ExecutionMode}): {@code SYNC} is the main thread,
 * {@code ASYNC} a bounded pool, {@code VIRTUAL} virtual threads. Never block one lane waiting for another; hop
 * with {@code switchLane} (one hop) or a prebuilt {@link me.stella.eidos.execution.flow.LaneFlow} (several).
 *
 * <h2>Example: load off the main thread, apply on it</h2>
 * <pre>{@code
 * EidosExecutor executor = scope.executor();
 *
 * CompletableFuture<String> loaded =
 *         executor.supply(ExecutionMode.VIRTUAL, () -> loadGreeting(playerId));    // off the main thread
 * return executor.switchLane(loaded, ExecutionMode.SYNC, greeting -> {             // back on the main thread
 *     applyOnMainThread(executor, greeting);
 *     return null;
 * });
 * }</pre>
 *
 * <p>The same as a prebuilt flow, for several hops or hot paths:
 * <pre>{@code
 * private static final LaneFlow<UUID, Void> GREET = LaneFlow
 *         .<UUID>input()
 *         .thenApply(ExecutionMode.VIRTUAL, id -> loadGreeting(id))
 *         .thenAccept(ExecutionMode.SYNC, greeting -> APPLIED.set(greeting));
 *
 * scope.executor().start(GREET, playerId);   // or executor.fire(GREET, playerId) when nobody waits
 * }</pre>
 */
package me.stella.eidos.execution.contract;
