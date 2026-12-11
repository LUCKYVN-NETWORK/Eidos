package me.stella.eidos.data;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.data.contract.ComponentKey;
import me.stella.eidos.data.contract.ComponentProvider;
import me.stella.eidos.data.contract.DataComponent;
import me.stella.eidos.data.contract.ThreadPolicy;
import me.stella.eidos.data.registry.ComponentRegistry;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ComponentRegistryOwnerTest {

    private record CompA() implements DataComponent {
        @Override
        public ComponentKey<?> key() {
            return null;
        }
    }

    private record CompB() implements DataComponent {
        @Override
        public ComponentKey<?> key() {
            return null;
        }
    }

    private record CompC() implements DataComponent {
        @Override
        public ComponentKey<?> key() {
            return null;
        }
    }

    private static final ThreadPolicy POLICY = ThreadPolicy.values()[0];

    private static <T extends DataComponent> ComponentKey<T> key(String id, Class<T> type) {
        return ComponentKey.of(id, type, POLICY);
    }

    private static <T extends DataComponent> ComponentProvider<T> provider(ComponentKey<T> key) {
        return new ComponentProvider<>() {
            @Override
            public ComponentKey<T> key() {
                return key;
            }

            @Override
            public CompletableFuture<T> load(UUID ownerId) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletableFuture<Void> save(UUID ownerId, T component) {
                return CompletableFuture.completedFuture(null);
            }
        };
    }

    @Test
    void ownerCanRegisterAgainAfterUnregister() {
        ComponentRegistry registry = new ComponentRegistry();
        ScopeId owner = ScopeId.next("t");
        registry.register(key("a", CompA.class), owner);
        assertThrows(IllegalArgumentException.class, () -> registry.register(key("a", CompA.class), owner));

        assertEquals(1, registry.unregisterOwnedBy(owner));
        assertEquals(0, registry.size());
        assertTrue(registry.findById("a").isEmpty());
        assertTrue(registry.findByType(CompA.class).isEmpty());

        registry.register(key("a", CompA.class), ScopeId.next("t"));
        assertEquals(1, registry.size());
    }

    @Test
    void otherOwnersAndUnownedRegistrationsAreUntouched() {
        ComponentRegistry registry = new ComponentRegistry();
        ScopeId one = ScopeId.next("t");
        ScopeId two = ScopeId.next("t");
        registry.register(key("a", CompA.class), one);
        registry.register(key("b", CompB.class), two);
        registry.register(key("c", CompC.class), ScopeId.RUNTIME);

        assertEquals(1, registry.unregisterOwnedBy(one));
        assertTrue(registry.findById("a").isEmpty());
        assertTrue(registry.findById("b").isPresent());
        assertTrue(registry.findById("c").isPresent());
        assertEquals(0, registry.unregisterOwnedBy(ScopeId.next("t")));
        assertEquals(2, registry.size());
    }

    @Test
    void secondUnregisterReturnsZero() {
        ComponentRegistry registry = new ComponentRegistry();
        ScopeId owner = ScopeId.next("t");
        registry.register(key("a", CompA.class), owner);
        registry.register(key("b", CompB.class), owner);
        assertEquals(2, registry.unregisterOwnedBy(owner));
        assertEquals(0, registry.unregisterOwnedBy(owner));
    }

    @Test
    void providerRegisteredWithOwnerRegistersAndRemovesItsKey() {
        ComponentRegistry registry = new ComponentRegistry();
        ScopeId owner = ScopeId.next("t");
        ComponentKey<CompA> key = key("a", CompA.class);
        registry.registerProvider(provider(key), owner);
        assertTrue(registry.providerFor(key).isPresent());

        assertEquals(1, registry.unregisterOwnedBy(owner));
        assertTrue(registry.providerFor(key).isEmpty());
        assertTrue(registry.findById("a").isEmpty());

        registry.registerProvider(provider(key), owner);
        assertTrue(registry.providerFor(key).isPresent());
    }

    @Test
    void removingProviderOwnerKeepsForeignKey() {
        ComponentRegistry registry = new ComponentRegistry();
        ScopeId keyOwner = ScopeId.next("t");
        ScopeId providerOwner = ScopeId.next("t");
        ComponentKey<CompA> key = key("a", CompA.class);
        registry.register(key, keyOwner);
        registry.registerProvider(provider(key), providerOwner);

        assertEquals(0, registry.unregisterOwnedBy(providerOwner));
        assertTrue(registry.findById("a").isPresent());
        assertTrue(registry.providerFor(key).isEmpty());

        registry.registerProvider(provider(key), providerOwner);
        assertEquals(1, registry.unregisterOwnedBy(keyOwner));
        assertTrue(registry.providerFor(key).isEmpty());
        assertTrue(registry.findById("a").isEmpty());
        // providerOwner bookkeeping must be gone with the provider (re-registered under another owner below)
        registry.register(key, ScopeId.RUNTIME);
        registry.registerProvider(provider(key), ScopeId.RUNTIME);
        assertEquals(0, registry.unregisterOwnedBy(providerOwner));
        assertTrue(registry.providerFor(key).isPresent());
    }

    @Test
    void concurrentRegisterAndUnregisterStayConsistent() throws Exception {
        ComponentRegistry registry = new ComponentRegistry();
        ScopeId stable = ScopeId.next("t");
        registry.register(key("stable", CompC.class), stable);
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            java.util.List<Future<?>> futures = new java.util.ArrayList<>();
            for (int t = 0; t < threads; t++) {
                ScopeId owner = ScopeId.next("t");
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 2000; i++) {
                        try {
                            registry.register(key("a" + System.identityHashCode(owner), CompA.class), owner);
                        } catch (IllegalArgumentException competingOwnerHoldsType) {
                            // Owners legitimately collide on the single CompA type.
                        }
                        registry.unregisterOwnedBy(owner);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, registry.size());
        assertTrue(registry.findByType(CompA.class).isEmpty());
        assertTrue(registry.findById("stable").isPresent());
        assertEquals(1, registry.unregisterOwnedBy(stable));
        assertEquals(0, registry.size());
    }

    @Test
    void providerForChecksKeyEqualityAndNullProviderKeyThrows() {
        ComponentRegistry registry = new ComponentRegistry();
        ScopeId owner = ScopeId.next("t");
        ComponentKey<CompA> realKey = key("a", CompA.class);
        ComponentKey<CompB> mismatchKey = key("a", CompB.class);
        registry.registerProvider(provider(realKey), owner);

        assertTrue(registry.providerFor(realKey).isPresent());
        assertTrue(registry.providerFor(mismatchKey).isEmpty(), "mismatched key type must not match");
        assertThrows(NullPointerException.class, () -> registry.registerProvider(provider(null), owner));
    }
}
