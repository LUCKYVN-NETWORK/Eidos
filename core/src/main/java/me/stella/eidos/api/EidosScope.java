package me.stella.eidos.api;

import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.execution.contract.EidosExecutor;
import org.jetbrains.annotations.ApiStatus;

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
 *     <li>synthesized SFX from {@link #sfx()}: in-flight compilations cancelled, owned sequences unregistered,
 *     and active playbacks stopped at close;</li>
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

    /**
     * Identity Eidos assigned to this scope; its {@link ScopeId#name()} is the owning plugin's name.
     *
     * @return the id, unique for this scope
     */
    ScopeId id();

    /**
     * Whether this scope still accepts work.
     *
     * @return {@code false} once closing has started (including while it is still running its hooks)
     */
    boolean isOpen();

    /**
     * Executor whose work belongs to this scope. It stops with the scope and has no close of its own.
     * <p>
     * Lifecycle: after the scope closes, {@code submit} and {@code schedule*} return an
     * already-failed handle ({@link java.util.concurrent.RejectedExecutionException}) and {@code execute}
     * throws {@code RejectedExecutionException}.
     *
     * @return this scope's executor
     */
    EidosExecutor executor();

    /**
     * Creates virtual entities owned by this scope and adopts ones Eidos created; see {@link ScopeEntities}.
     *
     * @return the entity factory of this scope
     */
    ScopeEntities entities();

    /**
     * Loads and plays synthesized SFX sequences owned by this scope; see {@link ScopeSfx}.
     * <p>
     * <b>Experimental:</b> synthesized SFX APIs and behavior may change in future releases.
     * <p>
     * Threading: any thread; never blocks. Lifecycle: sequences loaded and playbacks started through this
     * accessor are cancelled and unregistered when this scope closes.
     *
     * @return the SFX service of this scope
     */
    @ApiStatus.Experimental
    ScopeSfx sfx();

    /**
     * Registers a component key owned by this scope. Only the definition is stored; see
     * {@link me.stella.eidos.data.contract} for what Eidos does and does not do with components.
     * <p>
     * Threading: any thread.
     * <p>
     * Lifecycle: unregistered when the scope closes, so a reloaded plugin can register the same id again.
     *
     * @param key the key to register, not null
     * @return {@code key}
     * @throws IllegalStateException    if the scope is closed (nothing stays registered)
     * @throws IllegalArgumentException if the id or the component type is already registered
     */
    <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key);

    /**
     * Registers a component provider owned by this scope. If the provider's key is not registered yet it is
     * registered too, owned by this scope. Eidos stores the provider and returns it from
     * {@link me.stella.eidos.data.contract.ComponentLookup#providerFor}; it never calls it.
     * <p>
     * Threading: any thread.
     * <p>
     * Lifecycle: unregistered when the scope closes.
     *
     * @param provider the provider to register, not null
     * @throws IllegalStateException    if the scope is closed (nothing stays registered)
     * @throws IllegalArgumentException if the key is registered with a different definition or a provider for
     *                                  it already exists
     */
    <T extends DataComponent> void registerProvider(ComponentProvider<T> provider);

    /**
     * Adds a hook run when this scope closes, while Eidos and the owning plugin are still loaded. Hooks run
     * last registered first, on the thread that closes the scope; a failing hook is logged and the rest still
     * run. The scope's executor still accepts work while hooks run. Added to a closed or closing scope, the
     * hook runs at once on the calling thread.
     * <p>
     * Threading: any thread.
     * <p>
     * Lifecycle: the hook is released after it ran.
     *
     * @param hook what to run, not null
     * @return this scope
     * @throws NullPointerException if {@code hook} is null
     */
    EidosScope onClose(Runnable hook);

    /**
     * Closes this scope: runs the {@link #onClose} hooks (last registered first), then stops the executor
     * (cancels delayed and periodic tasks, skips queued ones, waits for running ones up to the configured
     * wait, 2 seconds), then destroys the scope's entities for all viewers, then unregisters its components.
     * <p>
     * Threading: runs on the calling thread and blocks for up to the executor wait; Eidos calls it on the
     * thread that fires {@code PluginDisableEvent} (normally the main thread). A second concurrent call from
     * another thread waits for the first, bounded (executor wait plus one second); a call from inside a hook
     * returns at once.
     * <p>
     * Lifecycle: idempotent. Normally Eidos closes the scope itself when the plugin disables, so plugins
     * rarely call this.
     */
    @Override
    void close();
}
