package me.stella.eidos.execution.primitive;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Lock-free atomic slot replacing non-atomic check-then-act reference holders.
 */
public final class AtomicSlot<T> {

    private final AtomicReference<T> ref = new AtomicReference<>();

    public AtomicSlot(@Nullable T initial) {
        this.ref.set(initial);
    }

    public static <T> AtomicSlot<T> empty() {
        return new AtomicSlot<>(null);
    }

    public static <T> AtomicSlot<T> of(@Nullable T value) {
        return new AtomicSlot<>(value);
    }

    public boolean isSet() {
        return ref.get() != null;
    }

    @Nullable
    public T get() {
        return ref.get();
    }

    public void set(@Nullable T value) {
        ref.set(value);
    }

    public T provide(Supplier<T> provider) {
        Objects.requireNonNull(provider, "provider cannot be null");
        T existing = ref.get();
        if (existing != null) {
            return existing;
        }
        T created = provider.get();
        if (ref.compareAndSet(null, created)) {
            return created;
        }
        T winner = ref.get();
        return winner != null ? winner : created;
    }

    public Optional<T> asOptional() {
        return Optional.ofNullable(ref.get());
    }

    public void clear() {
        ref.set(null);
    }

    public boolean clearIfSame(@Nullable T expected) {
        return ref.compareAndSet(expected, null);
    }

    public void cleanupAndClear(Consumer<T> cleanup) {
        Objects.requireNonNull(cleanup, "cleanup cannot be null");
        T previous = ref.getAndSet(null);
        if (previous != null) {
            cleanup.accept(previous);
        }
    }
}
