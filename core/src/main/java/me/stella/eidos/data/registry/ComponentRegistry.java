package me.stella.eidos.data.registry;

import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;

import org.jetbrains.annotations.Nullable;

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
 * <p>Registrations may carry an opaque owner, compared by identity, so everything one owner
 * registered can be removed again with {@link #unregisterOwnedBy(Object)}. Registrations without
 * an owner are never removed by owner. Owner bookkeeping only holds entries for owned
 * registrations and is dropped together with them.</p>
 */
public final class ComponentRegistry {

    private final Map<String, ComponentKey<?>> byId = new ConcurrentHashMap<>();
    private final Map<Class<?>, ComponentKey<?>> byType = new ConcurrentHashMap<>();
    private final Map<String, ComponentProvider<?>> providers = new ConcurrentHashMap<>();

    private final Map<String, Object> keyOwners = new ConcurrentHashMap<>();
    private final Map<String, Object> providerOwners = new ConcurrentHashMap<>();

    public <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key) {
        return register(key, null);
    }

    /**
     * Registers {@code key} on behalf of {@code owner} ({@code null} means never removed by owner).
     */
    public <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key, @Nullable Object owner) {
        Objects.requireNonNull(key, "key cannot be null");
        synchronized (this) {
            if (byId.containsKey(key.id())) {
                throw new IllegalArgumentException("Duplicate component id: " + key.id());
            }
            if (byType.containsKey(key.type())) {
                throw new IllegalArgumentException("Duplicate component type: " + key.type().getName());
            }
            byId.put(key.id(), key);
            byType.put(key.type(), key);
            if (owner != null) {
                keyOwners.put(key.id(), owner);
            }
            return key;
        }
    }

    public <T extends DataComponent> void registerProvider(ComponentProvider<T> provider) {
        registerProvider(provider, null);
    }

    /**
     * Registers {@code provider} on behalf of {@code owner}. When the provider's key is not yet
     * registered it is registered with the same owner. When the key already exists (possibly owned by
     * someone else) only the provider is attributed to {@code owner}.
     */
    public <T extends DataComponent> void registerProvider(ComponentProvider<T> provider, @Nullable Object owner) {
        Objects.requireNonNull(provider, "provider cannot be null");
        ComponentKey<T> key = provider.key();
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
            if (owner != null) {
                providerOwners.put(key.id(), owner);
            }
        }
    }

    /**
     * Removes everything registered with {@code owner} (compared by identity) so the same ids and
     * types can be registered again. A key removed here takes any provider for it along, whoever
     * registered that provider. A provider registered by {@code owner} for a key owned by someone
     * else (or by nobody) is removed alone and leaves the key in place.
     *
     * @return number of component ids removed; {@code 0} for a repeated call or an unknown owner
     */
    public int unregisterOwnedBy(Object owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        int removed = 0;
        synchronized (this) {
            Iterator<Map.Entry<String, Object>> keys = keyOwners.entrySet().iterator();
            while (keys.hasNext()) {
                Map.Entry<String, Object> entry = keys.next();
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
            Iterator<Map.Entry<String, Object>> owned = providerOwners.entrySet().iterator();
            while (owned.hasNext()) {
                Map.Entry<String, Object> entry = owned.next();
                if (entry.getValue() == owner) {
                    providers.remove(entry.getKey());
                    owned.remove();
                }
            }
        }
        return removed;
    }

    public Optional<ComponentKey<?>> findById(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    @SuppressWarnings("unchecked")
    public <T extends DataComponent> Optional<ComponentKey<T>> findByType(Class<T> type) {
        return type == null ? Optional.empty() : Optional.ofNullable((ComponentKey<T>) byType.get(type));
    }

    @SuppressWarnings("unchecked")
    public <T extends DataComponent> Optional<ComponentProvider<T>> providerFor(ComponentKey<T> key) {
        return key == null ? Optional.empty() : Optional.ofNullable((ComponentProvider<T>) providers.get(key.id()));
    }

    public Collection<ComponentKey<?>> keys() {
        return java.util.List.copyOf(byId.values());
    }

    public int size() {
        return byId.size();
    }
}
