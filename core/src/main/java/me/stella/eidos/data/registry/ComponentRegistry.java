package me.stella.eidos.data.registry;

import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry for {@link ComponentKey}s and optional {@link ComponentProvider}s.
 * Rejects duplicate IDs and duplicate component types at registration time.
 */
public final class ComponentRegistry {

    private final Map<String, ComponentKey<?>> byId = new ConcurrentHashMap<>();
    private final Map<Class<?>, ComponentKey<?>> byType = new ConcurrentHashMap<>();
    private final Map<String, ComponentProvider<?>> providers = new ConcurrentHashMap<>();

    public <T extends DataComponent> ComponentKey<T> register(ComponentKey<T> key) {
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
            return key;
        }
    }

    public <T extends DataComponent> void registerProvider(ComponentProvider<T> provider) {
        Objects.requireNonNull(provider, "provider cannot be null");
        ComponentKey<T> key = provider.key();
        synchronized (this) {
            ComponentKey<?> existing = byId.get(key.id());
            if (existing == null) {
                register(key);
            } else if (!existing.equals(key)) {
                throw new IllegalArgumentException("Provider key mismatch for id: " + key.id());
            }
            if (providers.containsKey(key.id())) {
                throw new IllegalArgumentException("Duplicate provider for component: " + key.id());
            }
            providers.put(key.id(), provider);
        }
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
