package me.stella.eidos.api;

import org.jetbrains.annotations.ApiStatus;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Identity of one {@link EidosScope}: the plugin name plus a generation that is unique across the runtime, so a
 * reloaded plugin never shares an id with its predecessor. Instances compare by identity.
 * <p>
 * Eidos assigns the id when the scope is created; consumers never choose or construct one.
 */
public final class ScopeId {

    /** Owner of everything Eidos itself creates: it is never closed by a plugin scope. */
    public static final ScopeId RUNTIME = new ScopeId("eidos", 0L);

    private static final AtomicLong GENERATIONS = new AtomicLong();

    private final String name;
    private final long generation;

    private ScopeId(String name, long generation) {
        this.name = name;
        this.generation = generation;
    }

    /** Creates the id of a new scope of {@code pluginName}; called by Eidos when it creates the scope. */
    @ApiStatus.Internal
    public static ScopeId next(String pluginName) {
        return new ScopeId(Objects.requireNonNull(pluginName, "pluginName cannot be null"),
                GENERATIONS.incrementAndGet());
    }

    /** Name of the plugin this scope belongs to. */
    public String name() {
        return name;
    }

    /** Position of this scope in creation order; {@code 0} for {@link #RUNTIME}. */
    public long generation() {
        return generation;
    }

    @Override
    public String toString() {
        return name + '#' + generation;
    }
}
