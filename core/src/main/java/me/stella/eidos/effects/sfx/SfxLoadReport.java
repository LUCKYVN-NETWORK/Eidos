package me.stella.eidos.effects.sfx;

import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Summary returned after an asynchronous SFX directory scan completes.
 *
 * @param loaded    number of sequences compiled and registered
 * @param failed    number of candidate files that failed to decode, compile, or register
 * @param loadedIds identifiers registered by this load operation, in deterministic order
 * @param failures  relative file paths mapped to failure descriptions
 */
@ApiStatus.Experimental
public record SfxLoadReport(
        int loaded,
        int failed,
        List<SfxId> loadedIds,
        Map<String, String> failures
) {

    public SfxLoadReport {
        loaded = Math.max(0, loaded);
        failed = Math.max(0, failed);
        loadedIds = List.copyOf(Objects.requireNonNull(loadedIds, "loadedIds cannot be null"));
        failures = Map.copyOf(Objects.requireNonNull(failures, "failures cannot be null"));
    }

    /** @return an empty load report with zero loaded or failed files */
    public static SfxLoadReport empty() {
        return new SfxLoadReport(0, 0, List.of(), Map.of());
    }
}
