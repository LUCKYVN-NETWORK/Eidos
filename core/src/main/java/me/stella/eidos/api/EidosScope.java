package me.stella.eidos.api;

import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.execution.contract.EidosExecutor;

/**
 * Everything one plugin owns inside a shared Eidos runtime, so it can be torn down together when that plugin
 * is disabled or reloaded.
 * <p>
 * Obtain it with {@link EidosService#scope(org.bukkit.plugin.Plugin)}; one scope exists per plugin until it
 * closes. Work done through the scope is owned by it:
 * <ul>
 *     <li>{@link #executor()} tasks: delayed and periodic tasks are cancelled at close, queued tasks are
 *     skipped, and close waits (up to a limit) for running ones;</li>
 *     <li>entities from {@link #entities()}, created there or adopted: despawned for every viewer at close;</li>
 *     <li>components from {@link #register} / {@link #registerProvider}: unregistered at close, so the
 *     reloaded plugin can register the same ids again;</li>
 *     <li>{@link #onClose} hooks: run first at close, last registered first.</li>
 * </ul>
 * The scope closes by itself as soon as its plugin starts disabling (before the plugin's {@code onDisable}
 * runs, while its classes can still load), and when Eidos itself shuts down. Put Eidos-related teardown in
 * {@link #onClose} hooks; by the time {@code onDisable} runs, the scope refuses new work, and asking Eidos
 * for the plugin's scope again then fails. Closing is idempotent: a concurrent {@link #close()} waits for the
 * first one (for a bounded time), and a call from inside a close hook returns at once.
 */
public interface EidosScope extends AutoCloseable {

    /** Identity Eidos assigned to this scope; its {@link ScopeId#name()} is the owning plugin's name. */
    ScopeId id();

    /** False once closing has started. */
    boolean isOpen();

    /** Executor whose work belongs to this scope. It stops with the scope; it has no close of its own. */
    EidosExecutor executor();

    /** Creates virtual entities owned by this scope, and adopts ones Eidos created; see {@link ScopeEntities}. */
    ScopeEntities entities();

    /**
     * Registers a component key owned by this scope.
     *
     * @throws IllegalStateException if the scope is closed
     */
    <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key);

    /**
     * Registers a component provider owned by this scope.
     *
     * @throws IllegalStateException if the scope is closed
     */
    <T extends DataComponent> void registerProvider(ComponentProvider<T> provider);

    /**
     * Adds a hook run when this scope closes, while Eidos and the owning plugin are still loaded. Hooks run
     * last registered first; a failing hook is logged and the rest still run. Added to a closed scope, the
     * hook runs at once.
     */
    EidosScope onClose(Runnable hook);

    /** Closes this scope; see the class description. */
    @Override
    void close();
}
