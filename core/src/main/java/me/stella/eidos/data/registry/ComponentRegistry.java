package me.stella.eidos.data.registry;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentLookup;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;

import org.jetbrains.annotations.ApiStatus;

import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry for {@link ComponentKey}s and optional {@link ComponentProvider}s.
 * Rejects duplicate IDs and duplicate component types at registration time.
 *
 * <p>Every registration belongs to a {@link ScopeId}, so everything one scope registered can be removed again
 * with {@link #unregisterOwnedBy(ScopeId)}. Consumers register through {@link me.stella.eidos.api.EidosScope}
 * and see this registry only as a {@link ComponentLookup}. Owner bookkeeping is dropped together with the
 * registrations.</p>
 *
 * <p>The registry stores definitions and providers only. It does not load, save or instantiate components,
 * and it does not call {@link me.stella.eidos.data.contract.DataComponent#onAttach} or enforce a
 * {@link me.stella.eidos.data.contract.ThreadPolicy}.</p>
 */
public final class ComponentRegistry implements ComponentLookup {

    private final Map<String, ComponentKey<?>> byId = new ConcurrentHashMap<>();
    private final Map<Class<?>, ComponentKey<?>> byType = new ConcurrentHashMap<>();
    private final Map<String, ComponentProvider<?>> providers = new ConcurrentHashMap<>();

    private final Map<String, ScopeId> keyOwners = new ConcurrentHashMap<>();
    private final Map<String, ScopeId> providerOwners = new ConcurrentHashMap<>();

    /**
     * Registers {@code key} on behalf of {@code owner}.
     */
    @ApiStatus.Internal
    public <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key, ScopeId owner) {
        Objects.requireNonNull(key, "key cannot be null");
        Objects.requireNonNull(owner, "owner cannot be null");
        synchronized (this) {
            if (byId.containsKey(key.id())) {
                throw new IllegalArgumentException("Duplicate component id: " + key.id());
            }
            if (byType.containsKey(key.type())) {
                throw new IllegalArgumentException("Duplicate component type: " + key.type().getName());
            }
            byId.put(key.id(), key);
            byType.put(key.type(), key);
            keyOwners.put(key.id(), owner);
            return key;
        }
    }

    /**
     * Registers {@code provider} on behalf of {@code owner}. When the provider's key is not yet
     * registered it is registered with the same owner. When the key already exists (possibly owned by
     * someone else) only the provider is attributed to {@code owner}.
     */
    @ApiStatus.Internal
    public <T extends DataComponent> void registerProvider(ComponentProvider<T> provider, ScopeId owner) {
        Objects.requireNonNull(provider, "provider cannot be null");
        Objects.requireNonNull(owner, "owner cannot be null");
        ComponentKey<T> key = Objects.requireNonNull(provider.key(), "provider.key() cannot be null");
        synchronized (this) {
            ComponentKey<?> existing = byId.get(key.id());
            if (existing == null) {
                register(key, owner);
            } else if (!existing.equals(key)) {
                throw new IllegalArgumentException("Provider key mismatch for id: " + key.id());
            }
            if (providers.containsKey(key.id())) {
                throw new IllegalArgumentException("Duplicate provider for component: " + key.id());
            }
            providers.put(key.id(), provider);
            providerOwners.put(key.id(), owner);
        }
    }

    /**
     * Removes everything registered with {@code owner} so the same ids and types can be registered again. A
     * key removed here takes any provider for it along, whoever registered that provider. A provider
     * registered by {@code owner} for a key owned by someone else is removed alone and leaves the key in
     * place.
     *
     * @return number of component ids removed; {@code 0} for a repeated call or an unknown owner
     */
    @ApiStatus.Internal
    public int unregisterOwnedBy(ScopeId owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        int removed = 0;
        synchronized (this) {
            Iterator<Map.Entry<String, ScopeId>> keys = keyOwners.entrySet().iterator();
            while (keys.hasNext()) {
                Map.Entry<String, ScopeId> entry = keys.next();
                if (entry.getValue() != owner) {
                    continue;
                }
                String id = entry.getKey();
                keys.remove();
                ComponentKey<?> key = byId.remove(id);
                if (key != null) {
                    byType.remove(key.type(), key);
                    removed++;
                }
                providers.remove(id);
                providerOwners.remove(id);
            }
            Iterator<Map.Entry<String, ScopeId>> owned = providerOwners.entrySet().iterator();
            while (owned.hasNext()) {
                Map.Entry<String, ScopeId> entry = owned.next();
                if (entry.getValue() == owner) {
                    providers.remove(entry.getKey());
                    owned.remove();
                }
            }
        }
        return removed;
    }

    @Override
    public Optional<ComponentKey<?>> findById(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends DataComponent> Optional<ComponentKey<T>> findByType(Class<T> type) {
        return type == null ? Optional.empty() : Optional.ofNullable((ComponentKey<T>) byType.get(type));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends DataComponent> Optional<ComponentProvider<T>> providerFor(ComponentKey<T> key) {
        if (key == null) {
            return Optional.empty();
        }
        ComponentProvider<?> provider = providers.get(key.id());
        if (provider == null || !key.equals(provider.key())) {
            return Optional.empty();
        }
        return Optional.of((ComponentProvider<T>) provider);
    }

    @Override
    public Collection<ComponentKey<?>> keys() {
        return java.util.List.copyOf(byId.values());
    }

    @Override
    public int size() {
        return byId.size();
    }
}
