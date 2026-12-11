package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.api.EidosScope;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.engine.ScopedExecutor;
import me.stella.eidos.runtime.entity.AbstractVirtualEntity;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@link EidosScope} implementation. The scope object itself is the owner tag on its entities and component
 * registrations, compared by identity, so no Plugin reference is kept.
 * <p>
 * Closing is ordered so each step can still rely on the ones after it: hooks first (the scope's executor still
 * accepts work), then the executor (cancel, skip queued, wait for running), then entities, then components.
 * Registration methods claim first and check the state after, so anything registered while a close is in
 * progress is either seen by that close or undone by the registering call.
 */
public final class PluginScope implements EidosScope {

    private static final int OPEN = 0;
    private static final int CLOSING = 1;
    private static final int CLOSED = 2;

    private final String owner;
    private final ScopedExecutor executor;
    private final VirtualEntityManager entities;
    private final ComponentRegistry components;
    private final Logger logger;
    private final Duration closeWait;
    private final Consumer<PluginScope> onClosed;
    private final AtomicInteger state = new AtomicInteger(OPEN);
    private final Deque<Runnable> hooks = new ArrayDeque<>();

    PluginScope(String owner, EngineExecutor sharedExecutor, VirtualEntityManager entities, ComponentRegistry components,
                Logger logger, Duration closeWait, Consumer<PluginScope> onClosed) {
        this.owner = Objects.requireNonNull(owner, "owner cannot be null");
        this.executor = new ScopedExecutor(sharedExecutor, owner);
        this.entities = Objects.requireNonNull(entities, "entities cannot be null");
        this.components = Objects.requireNonNull(components, "components cannot be null");
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.closeWait = Objects.requireNonNull(closeWait, "closeWait cannot be null");
        this.onClosed = Objects.requireNonNull(onClosed, "onClosed cannot be null");
    }

    @Override
    public String owner() {
        return owner;
    }

    @Override
    public boolean isOpen() {
        return state.get() == OPEN;
    }

    @Override
    public EidosExecutor executor() {
        return executor;
    }

    @Override
    public <E extends AbstractVirtualEntity> E track(E entity) {
        Objects.requireNonNull(entity, "entity cannot be null");
        entities.claim(entity, this);
        if (!isOpen()) {
            entity.destroy();
            throw closed();
        }
        return entity;
    }

    @Override
    public <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key) {
        ComponentKey<T> registered = components.register(key, this);
        if (!isOpen()) {
            components.unregisterOwnedBy(this);
            throw closed();
        }
        return registered;
    }

    @Override
    public <T extends DataComponent> void registerProvider(ComponentProvider<T> provider) {
        components.registerProvider(provider, this);
        if (!isOpen()) {
            components.unregisterOwnedBy(this);
            throw closed();
        }
    }

    @Override
    public EidosScope onClose(Runnable hook) {
        Objects.requireNonNull(hook, "hook cannot be null");
        synchronized (hooks) {
            if (isOpen()) {
                hooks.push(hook);
                return this;
            }
        }
        runHook(hook);
        return this;
    }

    @Override
    public void close() {
        close(false);
    }

    /**
     * Closes this scope.
     *
     * @param immediate send entity removals on the calling thread instead of the viewers' pipelines; used when
     *                  the whole runtime is stopping and queued pipeline work may never run
     */
    void close(boolean immediate) {
        if (!state.compareAndSet(OPEN, CLOSING)) {
            return;
        }
        try {
            while (true) {
                Runnable hook;
                synchronized (hooks) {
                    hook = hooks.poll();
                }
                if (hook == null) {
                    break;
                }
                runHook(hook);
            }
            if (!executor.close(closeWait)) {
                logger.warning("Tasks of Eidos scope '" + owner + "' were still running " + closeWait.toMillis()
                        + " ms after it closed; they may fail once " + owner + " is unloaded");
            }
            entities.destroyOwnedBy(this, immediate);
            components.unregisterOwnedBy(this);
        } finally {
            state.set(CLOSED);
            onClosed.accept(this);
        }
    }

    private void runHook(Runnable hook) {
        try {
            hook.run();
        } catch (Throwable failure) {
            logger.log(Level.WARNING, "Close hook of Eidos scope '" + owner + "' failed", failure);
        }
    }

    private IllegalStateException closed() {
        return new IllegalStateException("Eidos scope '" + owner + "' is closed");
    }
}
