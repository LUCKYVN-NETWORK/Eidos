package me.stella.eidos.effects.sfx.runtime;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.effects.sfx.SfxId;
import me.stella.eidos.effects.sfx.SfxInfo;
import me.stella.eidos.effects.sfx.dsp.CompiledSfx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Engine-only registry mapping {@link SfxId} to compiled sequences tagged by owning {@link ScopeId}.
 * <p>
 * Supports cooperative cancellation tokens for asynchronous compilation and claim-then-check publication so
 * closing a plugin scope or superseding a shared reload never leaves stale or orphaned entries.
 */
@ApiStatus.Internal
public final class SfxRegistry {

    /**
     * Compiled entry bound to the scope that loaded it and the generation in which it was published.
     */
    public record RegisteredSfx(ScopeId owner, CompiledSfx compiled, long generation) {
        public RegisteredSfx {
            Objects.requireNonNull(owner, "owner cannot be null");
            Objects.requireNonNull(compiled, "compiled cannot be null");
        }
    }

    /**
     * Generation-tagged cooperative cancellation token for an in-flight decode/compile operation.
     */
    public record LoadToken(ScopeId owner, AtomicBoolean cancelled, long generation) {
        public LoadToken {
            Objects.requireNonNull(owner, "owner cannot be null");
            Objects.requireNonNull(cancelled, "cancelled cannot be null");
        }

        public LoadToken(ScopeId owner, AtomicBoolean cancelled) {
            this(owner, cancelled, 0L);
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        public void cancel() {
            cancelled.set(true);
        }
    }

    private final ConcurrentHashMap<SfxId, RegisteredSfx> entries = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ScopeId, Set<LoadToken>> inFlightTokens = new ConcurrentHashMap<>();
    private final AtomicLong generationCounter = new AtomicLong();
    private final Object runtimeUpdateLock = new Object();

    /** Begins tracking an in-flight load for {@code owner}. */
    public LoadToken beginLoad(ScopeId owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        LoadToken token = new LoadToken(owner, new AtomicBoolean(false), generationCounter.incrementAndGet());
        inFlightTokens.compute(owner, (k, existing) -> {
            Set<LoadToken> set = existing != null ? existing : ConcurrentHashMap.newKeySet();
            set.add(token);
            return set;
        });
        return token;
    }

    /**
     * Begins a shared runtime reload token, cancelling any earlier in-flight runtime reload so stale
     * compilations stop early and cannot overwrite newer reloads.
     */
    public LoadToken beginRuntimeLoad() {
        synchronized (runtimeUpdateLock) {
            Set<LoadToken> prior = inFlightTokens.remove(ScopeId.RUNTIME);
            if (prior != null) {
                for (LoadToken old : prior) {
                    old.cancel();
                }
            }
            return beginLoad(ScopeId.RUNTIME);
        }
    }

    /** Stops tracking {@code token} once its load operation finishes. */
    public void endLoad(LoadToken token) {
        if (token == null) {
            return;
        }
        inFlightTokens.computeIfPresent(token.owner(), (k, set) -> {
            set.remove(token);
            return set.isEmpty() ? null : set;
        });
    }

    /**
     * Publishes {@code compiled} under {@code token}'s owner using claim-then-check ordering against
     * concurrent cancellation.
     *
     * @return {@code true} if the sequence is now published under {@code token}
     */
    public boolean publish(LoadToken token, CompiledSfx compiled) {
        Objects.requireNonNull(token, "token cannot be null");
        Objects.requireNonNull(compiled, "compiled cannot be null");
        if (token.isCancelled()) {
            return false;
        }
        RegisteredSfx candidate = new RegisteredSfx(token.owner(), compiled, token.generation());
        RegisteredSfx[] published = {null};
        entries.compute(compiled.id(), (id, existing) -> {
            if (token.isCancelled()) {
                return existing;
            }
            if (existing != null && existing.owner().equals(token.owner())
                    && existing.generation() > token.generation()) {
                return existing;
            }
            published[0] = candidate;
            return candidate;
        });
        if (published[0] == null) {
            return false;
        }
        if (token.isCancelled()) {
            entries.remove(compiled.id(), candidate);
            return false;
        }
        return true;
    }

    /**
     * Publishes {@code compiled} under {@code token}'s owner only when its id is not already registered,
     * using claim-then-check ordering against concurrent cancellation.
     *
     * @return {@code true} if the sequence was newly published under {@code token}
     */
    public boolean publishIfAbsent(LoadToken token, CompiledSfx compiled) {
        Objects.requireNonNull(token, "token cannot be null");
        Objects.requireNonNull(compiled, "compiled cannot be null");
        if (token.isCancelled()) {
            return false;
        }
        RegisteredSfx candidate = new RegisteredSfx(token.owner(), compiled, token.generation());
        RegisteredSfx[] published = {null};
        entries.compute(compiled.id(), (id, existing) -> {
            if (existing != null || token.isCancelled()) {
                return existing;
            }
            published[0] = candidate;
            return candidate;
        });
        if (published[0] == null) {
            return false;
        }
        if (token.isCancelled()) {
            entries.remove(compiled.id(), candidate);
            return false;
        }
        return true;
    }

    /** Unregisters {@code id} only if it is currently owned by {@code owner}. */
    public boolean unregister(SfxId id, ScopeId owner) {
        Objects.requireNonNull(id, "id cannot be null");
        Objects.requireNonNull(owner, "owner cannot be null");
        boolean[] removed = {false};
        entries.computeIfPresent(id, (k, existing) -> {
            if (existing.owner().equals(owner)) {
                removed[0] = true;
                return null;
            }
            return existing;
        });
        return removed[0];
    }

    /**
     * Cancels all in-flight loads for {@code owner} and removes every entry owned by {@code owner}.
     *
     * @return number of registered entries removed
     */
    public int unregisterOwnedBy(ScopeId owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Set<LoadToken> tokens = inFlightTokens.remove(owner);
        if (tokens != null) {
            for (LoadToken token : tokens) {
                token.cancel();
            }
        }
        return unregisterEntriesOwnedBy(owner);
    }

    /** Removes every currently registered entry owned by {@code owner} without cancelling in-flight loads. */
    public int unregisterEntriesOwnedBy(ScopeId owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        int removed = 0;
        for (Map.Entry<SfxId, RegisteredSfx> entry : entries.entrySet()) {
            if (entry.getValue().owner().equals(owner)
                    && entries.remove(entry.getKey(), entry.getValue())) {
                removed++;
            }
        }
        return removed;
    }

    /**
     * Atomically replaces all {@link ScopeId#RUNTIME} entries with {@code nextEntries} while preserving
     * plugin-scoped entries.
     */
    public void replaceRuntimeEntries(Map<SfxId, CompiledSfx> nextEntries) {
        Objects.requireNonNull(nextEntries, "nextEntries cannot be null");
        replaceRuntimeEntriesInternal(null, nextEntries);
    }

    /**
     * Atomically replaces all {@link ScopeId#RUNTIME} entries if {@code token} has not been cancelled.
     *
     * @return {@code true} if the replacement took effect
     */
    public boolean replaceRuntimeEntries(LoadToken token, Map<SfxId, CompiledSfx> nextEntries) {
        Objects.requireNonNull(token, "token cannot be null");
        Objects.requireNonNull(nextEntries, "nextEntries cannot be null");
        return replaceRuntimeEntriesInternal(token, nextEntries);
    }

    private boolean replaceRuntimeEntriesInternal(@Nullable LoadToken token, Map<SfxId, CompiledSfx> nextEntries) {
        synchronized (runtimeUpdateLock) {
            if (token != null && token.isCancelled()) {
                return false;
            }
            long gen = generationCounter.incrementAndGet();
            for (Map.Entry<SfxId, CompiledSfx> entry : nextEntries.entrySet()) {
                SfxId id = Objects.requireNonNull(entry.getKey(), "id cannot be null");
                CompiledSfx compiled = Objects.requireNonNull(entry.getValue(), "compiled cannot be null");
                entries.compute(id, (k, existing) -> {
                    if (existing != null && !ScopeId.RUNTIME.equals(existing.owner())) {
                        return existing;
                    }
                    return new RegisteredSfx(ScopeId.RUNTIME, compiled, gen);
                });
            }
            entries.entrySet().removeIf(e ->
                    ScopeId.RUNTIME.equals(e.getValue().owner()) && !nextEntries.containsKey(e.getKey()));
            return true;
        }
    }

    public @Nullable CompiledSfx get(SfxId id) {
        Objects.requireNonNull(id, "id cannot be null");
        RegisteredSfx reg = entries.get(id);
        return reg != null ? reg.compiled() : null;
    }

    public @Nullable RegisteredSfx getRegistered(SfxId id) {
        Objects.requireNonNull(id, "id cannot be null");
        return entries.get(id);
    }

    public boolean has(SfxId id) {
        Objects.requireNonNull(id, "id cannot be null");
        return entries.containsKey(id);
    }

    public Optional<SfxInfo> info(SfxId id) {
        Objects.requireNonNull(id, "id cannot be null");
        RegisteredSfx reg = entries.get(id);
        return reg != null ? Optional.of(reg.compiled().toInfo()) : Optional.empty();
    }

    public Set<SfxId> ids() {
        return Collections.unmodifiableSet(new TreeSet<>(entries.keySet()));
    }

    public int countOwnedBy(ScopeId owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        int count = 0;
        for (RegisteredSfx reg : entries.values()) {
            if (reg.owner().equals(owner)) {
                count++;
            }
        }
        return count;
    }

    public int size() {
        return entries.size();
    }

    public int inFlightCount(ScopeId owner) {
        Objects.requireNonNull(owner, "owner cannot be null");
        Set<LoadToken> tokens = inFlightTokens.get(owner);
        return tokens != null ? tokens.size() : 0;
    }

    /** Cancels all in-flight tokens and clears every registered sequence. */
    public void clear() {
        synchronized (runtimeUpdateLock) {
            for (Set<LoadToken> tokens : inFlightTokens.values()) {
                for (LoadToken token : tokens) {
                    token.cancel();
                }
            }
            inFlightTokens.clear();
            entries.clear();
        }
    }
}
