package me.stella.eidos.platform.lifecycle;

import me.stella.eidos.api.EidosScope;
import me.stella.eidos.api.ScopeEntities;
import me.stella.eidos.api.ScopeId;
import me.stella.eidos.api.ScopeSfx;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.data.registry.ComponentRegistry;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxLoadReport;
import me.stella.eidos.effects.sfx.SfxRequest;
import me.stella.eidos.effects.sfx.runtime.PacketSfxDispatcher;
import me.stella.eidos.effects.sfx.runtime.SfxRegistry;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.engine.ScopedExecutor;
import me.stella.eidos.runtime.entity.AbstractVirtualEntity;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.entity.VirtualDisplayEntity;
import me.stella.eidos.runtime.entity.VirtualEntity;
import me.stella.eidos.runtime.entity.VirtualItemEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.DisplayAppearance;
import me.stella.eidos.runtime.model.EntityPosition;
import me.stella.eidos.runtime.model.TextAppearance;
import me.stella.eidos.runtime.model.Transform;
import me.stella.eidos.runtime.tracking.VirtualEntityManager;
import org.bukkit.Material;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@link EidosScope} implementation. Its {@link ScopeId} is the owner tag on its entities and component
 * registrations, compared by identity, so no Plugin reference is kept.
 * <p>
 * Closing is ordered so each step can still rely on the ones after it: hooks first (the scope's executor still
 * accepts work), then the executor (cancel, skip queued, wait for running), then entities, then components.
 * <p>
 * Creation and registration claim first and check the state after. {@link #close} moves the state to
 * {@code CLOSING} before it scans for owned entities, so an entity registered after that scan passed it
 * necessarily reads {@code CLOSING} in the creator's own check, which runs after the registration, and is
 * destroyed there. Retiring an entity is idempotent, so a scan and a creator that both reach it never send two
 * removals.
 */
public final class PluginScope implements EidosScope {

    private static final int OPEN = 0;
    private static final int CLOSING = 1;
    private static final int CLOSED = 2;

    /** Extra time a waiting second closer gives the first one beyond the executor wait. */
    private static final Duration CLOSE_WAIT_MARGIN = Duration.ofSeconds(1);

    private final ScopeId id;
    private final ScopedExecutor executor;
    private final VirtualEntityManager entities;
    private final ComponentRegistry components;
    private final @Nullable SfxRegistry sfxRegistry;
    private final @Nullable PacketSfxDispatcher sfxDispatcher;
    private final Logger logger;
    private final Duration closeWait;
    private final Consumer<PluginScope> onClosed;
    private final AtomicInteger state = new AtomicInteger(OPEN);
    private final Deque<Runnable> hooks = new ArrayDeque<>();
    private final CountDownLatch closedLatch = new CountDownLatch(1);
    private final ScopeEntities scopeEntities = new Entities();
    private final ScopeSfx scopeSfx = new Sfx();
    private volatile @Nullable Thread closer;
    /** Test seam invoked after owner transfer succeeds and before target openness is checked; always {@code null} in production. */
    volatile @Nullable Runnable transferHook;

    PluginScope(String owner, EngineExecutor sharedExecutor, VirtualEntityManager entities, ComponentRegistry components,
                Logger logger, Duration closeWait, Consumer<PluginScope> onClosed) {
        this(owner, sharedExecutor, entities, components, null, null, logger, closeWait, onClosed);
    }

    PluginScope(String owner, EngineExecutor sharedExecutor, VirtualEntityManager entities, ComponentRegistry components,
                @Nullable SfxRegistry sfxRegistry, @Nullable PacketSfxDispatcher sfxDispatcher,
                Logger logger, Duration closeWait, Consumer<PluginScope> onClosed) {
        this.id = ScopeId.next(owner);
        this.executor = new ScopedExecutor(sharedExecutor, owner);
        this.entities = Objects.requireNonNull(entities, "entities cannot be null");
        this.components = Objects.requireNonNull(components, "components cannot be null");
        this.sfxRegistry = sfxRegistry;
        this.sfxDispatcher = sfxDispatcher;
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.closeWait = Objects.requireNonNull(closeWait, "closeWait cannot be null");
        this.onClosed = Objects.requireNonNull(onClosed, "onClosed cannot be null");
    }

    @Override
    public ScopeId id() {
        return id;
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
    public ScopeEntities entities() {
        return scopeEntities;
    }

    @Override
    public ScopeSfx sfx() {
        return scopeSfx;
    }

    @Override
    public <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key) {
        Objects.requireNonNull(key, "key cannot be null");
        if (!isOpen()) {
            throw closed();
        }
        ComponentKey<T> registered = components.register(key, id);
        if (!isOpen()) {
            components.unregisterOwnedBy(id);
            throw closed();
        }
        return registered;
    }

    @Override
    public <T extends DataComponent> void registerProvider(ComponentProvider<T> provider) {
        Objects.requireNonNull(provider, "provider cannot be null");
        if (!isOpen()) {
            throw closed();
        }
        components.registerProvider(provider, id);
        if (!isOpen()) {
            components.unregisterOwnedBy(id);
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
     * Closes this scope. The first caller does the work. A concurrent caller on another thread waits until it
     * has finished, for at most the executor wait plus a margin; a call from inside a close hook (the closing
     * thread itself) returns at once.
     *
     * @param immediate send entity removals on the calling thread instead of the viewers' pipelines; used when
     *                  the whole runtime is stopping and queued pipeline work may never run
     */
    void close(boolean immediate) {
        if (!state.compareAndSet(OPEN, CLOSING)) {
            awaitClosed();
            return;
        }
        closer = Thread.currentThread();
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
                logger.warning("Tasks of Eidos scope '" + id.name() + "' were still running " + closeWait.toMillis()
                        + " ms after it closed; they may fail once " + id.name() + " is unloaded");
            }
            if (sfxDispatcher != null) {
                sfxDispatcher.cancelOwnedBy(id);
            }
            if (sfxRegistry != null) {
                sfxRegistry.unregisterOwnedBy(id);
            }
            entities.destroyOwnedBy(id, immediate);
            components.unregisterOwnedBy(id);
        } finally {
            state.set(CLOSED);
            try {
                onClosed.accept(this);
            } finally {
                closedLatch.countDown();
            }
        }
    }

    /**
     * Waits for the thread that is closing this scope; returns at once when the scope is closed or the caller
     * is that thread (a close hook closing its own scope).
     *
     * @return whether the scope is closed when this returns
     */
    boolean awaitClosed() {
        if (state.get() == CLOSED) {
            return true;
        }
        if (closer == Thread.currentThread()) {
            return false;
        }
        try {
            return closedLatch.await(closeWait.plus(CLOSE_WAIT_MARGIN).toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    boolean isClosing() {
        return state.get() == CLOSING;
    }

    private void runHook(Runnable hook) {
        try {
            hook.run();
        } catch (Throwable failure) {
            logger.log(Level.WARNING, "Close hook of Eidos scope '" + id.name() + "' failed", failure);
        }
    }

    private IllegalStateException closed() {
        return new IllegalStateException("Eidos scope '" + id.name() + "' is closed");
    }

    /**
     * Entities were registered with the manager owned by this scope already; if the scope is no longer open the
     * close scan may have missed them, so they are destroyed here.
     */
    private <E extends AbstractVirtualEntity> E checked(E entity) {
        if (!isOpen()) {
            entity.destroy();
            throw closed();
        }
        return entity;
    }

    private final class Entities implements ScopeEntities {

        private void requireOpen() {
            if (!isOpen()) {
                throw closed();
            }
        }

        @Override
        public VirtualArmorStandEntity createArmorStand(EntityPosition position, ArmorStandState state) {
            Objects.requireNonNull(position, "position cannot be null");
            Objects.requireNonNull(state, "state cannot be null");
            requireOpen();
            return checked(entities.createArmorStand(id, position, state));
        }

        @Override
        public VirtualDisplayEntity createTextDisplay(EntityPosition position, TextAppearance text) {
            Objects.requireNonNull(position, "position cannot be null");
            return display(position, VirtualDisplayEntity.Content.text(text));
        }

        @Override
        public VirtualDisplayEntity createBlockDisplay(EntityPosition position, Material block,
                                                       @Nullable String blockData) {
            Objects.requireNonNull(position, "position cannot be null");
            return display(position, VirtualDisplayEntity.Content.block(block, blockData));
        }

        @Override
        public VirtualDisplayEntity createItemDisplay(EntityPosition position, ItemStack item,
                                                      ItemDisplay.ItemDisplayTransform transform) {
            Objects.requireNonNull(position, "position cannot be null");
            return display(position, VirtualDisplayEntity.Content.item(item, transform));
        }

        private VirtualDisplayEntity display(EntityPosition position, VirtualDisplayEntity.Content content) {
            requireOpen();
            return checked(entities.createDisplay(id, position, content, Transform.IDENTITY, DisplayAppearance.DEFAULT));
        }

        @Override
        public VirtualItemEntity createItem(EntityPosition position, ItemStack item, boolean gravity) {
            Objects.requireNonNull(position, "position cannot be null");
            Objects.requireNonNull(item, "item cannot be null");
            requireOpen();
            return checked(entities.createItem(id, position, item, gravity));
        }

        @Override
        public <E extends VirtualEntity> E adopt(E entity) {
            Objects.requireNonNull(entity, "entity cannot be null");
            if (!(entity instanceof AbstractVirtualEntity virtual)) {
                throw new IllegalArgumentException("Not an Eidos virtual entity: " + entity.getClass().getName());
            }
            if (virtual.owner() == id) {
                if (virtual.isDestroyed()) {
                    throw new IllegalStateException("Virtual entity " + virtual.entityId() + " is destroyed");
                }
                return entity;
            }
            if (virtual.isDestroyed()) {
                throw new IllegalStateException("Virtual entity " + virtual.entityId() + " is destroyed");
            }
            if (!virtual.transferOwner(ScopeId.RUNTIME, id)) {
                throw new IllegalArgumentException("Virtual entity " + virtual.entityId()
                        + " is owned by " + virtual.owner() + ", not by Eidos itself");
            }
            if (!isOpen()) {
                // Claimed first, checked after, like creation: a close that scanned before the claim did not see
                // the entity, so the claim is undone and the entity stays with its previous owner.
                virtual.transferOwner(id, ScopeId.RUNTIME);
                throw closed();
            }
            return entity;
        }

        @Override
        public <E extends VirtualEntity> E transfer(E entity, EidosScope target) {
            Objects.requireNonNull(entity, "entity cannot be null");
            Objects.requireNonNull(target, "target cannot be null");
            if (!(entity instanceof AbstractVirtualEntity virtual)) {
                throw new IllegalArgumentException("Not an Eidos virtual entity: " + entity.getClass().getName());
            }
            if (!(target instanceof PluginScope to)) {
                throw new IllegalArgumentException("Not an Eidos scope: " + target.getClass().getName());
            }
            if (virtual.owner() != id) {
                throw new IllegalArgumentException("Virtual entity " + virtual.entityId()
                        + " is owned by " + virtual.owner() + ", not by " + id);
            }
            requireAlive(virtual);
            if (to == PluginScope.this) {
                return entity;
            }
            if (!virtual.transferOwner(id, to.id)) {
                throw new IllegalArgumentException("Virtual entity " + virtual.entityId()
                        + " changed owner during the transfer; it is now owned by " + virtual.owner());
            }
            Runnable hook = transferHook;
            if (hook != null) {
                hook.run();
            }
            // Same claim-then-check order as creation. If the target is still open here, its close (CAS to
            // CLOSING, then the owner scan) has not started, so that scan will see the new owner. Otherwise its
            // scan may already have passed: hand the entity back, and destroy it if this scope closed meanwhile,
            // since this scope's scan may have skipped it while it was owned by the target.
            if (!to.isOpen()) {
                if (virtual.transferOwner(to.id, id) && !isOpen()) {
                    virtual.destroy();
                }
                throw new IllegalStateException("Eidos scope '" + to.id.name() + "' is closed");
            }
            // This scope's close may have destroyed the entity before the owner changed.
            requireAlive(virtual);
            return entity;
        }

        private void requireAlive(AbstractVirtualEntity virtual) {
            if (virtual.isDestroyed()) {
                throw new IllegalStateException("Virtual entity " + virtual.entityId() + " is destroyed");
            }
        }

        @Override
        public int destroyAll() {
            return entities.destroyOwnedBy(id);
        }

        @Override
        public int count() {
            return entities.countOwnedBy(id);
        }
    }

    private final class Sfx implements ScopeSfx {

        private void requireOpen() {
            if (!isOpen()) {
                throw closed();
            }
        }

        private PacketSfxDispatcher requireSfxDispatcher() {
            if (sfxDispatcher == null) {
                throw new IllegalStateException("SFX service is not attached to Eidos scope '" + id.name() + "'");
            }
            return sfxDispatcher;
        }

        @Override
        public SfxId id(String relativePath) {
            Objects.requireNonNull(relativePath, "relativePath cannot be null");
            return SfxId.of(id.name(), relativePath);
        }

        @Override
        public CompletableFuture<SfxLoadReport> loadDirectory(Path directory) {
            Objects.requireNonNull(directory, "directory cannot be null");
            requireOpen();
            return requireSfxDispatcher().loadDirectory(id, this::isScopeOpen, directory);
        }

        @Override
        public CompletableFuture<SfxLoadReport> loadNew(Path directory) {
            Objects.requireNonNull(directory, "directory cannot be null");
            requireOpen();
            return requireSfxDispatcher().loadNew(id, this::isScopeOpen, directory);
        }

        @Override
        public CompletableFuture<SfxId> loadFile(Path file) {
            Objects.requireNonNull(file, "file cannot be null");
            requireOpen();
            return requireSfxDispatcher().loadFile(id, this::isScopeOpen, file, null);
        }

        @Override
        public CompletableFuture<SfxId> loadFile(Path file, String relativeName) {
            Objects.requireNonNull(file, "file cannot be null");
            Objects.requireNonNull(relativeName, "relativeName cannot be null");
            if (relativeName.isBlank()) {
                throw new IllegalArgumentException("relativeName cannot be blank");
            }
            requireOpen();
            return requireSfxDispatcher().loadFile(id, this::isScopeOpen, file, relativeName);
        }

        @Override
        public boolean unregister(SfxId sfxId) {
            Objects.requireNonNull(sfxId, "id cannot be null");
            return sfxRegistry != null && sfxRegistry.unregister(sfxId, id);
        }

        @Override
        public int unregisterAll() {
            return sfxRegistry == null ? 0 : sfxRegistry.unregisterEntriesOwnedBy(id);
        }

        @Override
        public int count() {
            return sfxRegistry == null ? 0 : sfxRegistry.countOwnedBy(id);
        }

        @Override
        public void dispense(UUID worldId, double x, double y, double z, SfxRequest request, double range) {
            requireOpen();
            requireSfxDispatcher().dispense(id, this::isScopeOpen, worldId, x, y, z, request, range);
        }

        @Override
        public CompletableFuture<Integer> dispenseTo(Collection<UUID> players, UUID worldId,
                                                     double x, double y, double z, SfxRequest request) {
            requireOpen();
            return requireSfxDispatcher().dispenseTo(id, this::isScopeOpen, players, worldId, x, y, z, request);
        }

        @Override
        public CompletableFuture<Integer> dispenseTo(Collection<UUID> players, SfxRequest request) {
            requireOpen();
            return requireSfxDispatcher().dispenseTo(id, this::isScopeOpen, players, request);
        }

        @Override
        public boolean isScopeOpen() {
            return PluginScope.this.isOpen();
        }
    }
}
