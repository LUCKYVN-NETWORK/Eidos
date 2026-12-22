# Synthesized SFX *(Experimental)*

> [!WARNING]
> **This module is experimental (`@ApiStatus.Experimental`).** Public APIs, synthesis quality, cache format, and configuration defaults may change in future releases. Test on a staging server before relying on it in production.

Eidos can take ordinary audio files — **`.wav`**, **`.ogg`** (Vorbis; Opus is rejected), and **`.mp3`** — and compile them off the main thread into sequences of **vanilla Minecraft sound events**. No resource pack is required: clients hear the result using sounds already built into Minecraft.

When the version-matched vanilla SFX dictionary is available, Eidos matches against that version's catalog of non-streaming, non-music vanilla sound events; otherwise it falls back to the built-in note-block palette.

---

## Shared vs. Scoped SFX

There are two ways to load and play synthesized sequences:

| Mode | Accessor | Namespace | Ownership & Cleanup |
|---|---|---|---|
| **Shared** | `eidos.sfx()` | `eidos:<relative/path>` | Loaded from `plugins/Eidos/sfx/`. Survives plugin reloads; replaced only by `reload()` or server shutdown. |
| **Scoped** | `scope.sfx()` | `<plugin>:<relative/path>` | Loaded by a plugin from any folder or file. In-flight compiles cancel, owned ids unregister, and active playbacks stop automatically when the scope closes. |

* Extension priority when two files map to the same id: **`.wav` > `.ogg` > `.mp3`** (collisions are logged).
* Subdirectories become slash-separated paths, e.g. `combat/sword_slash.wav` becomes `eidos:combat/sword_slash` (or `myplugin:combat/sword_slash`).

---

## Dynamic Runtime Loading (No Restart Needed)

Drop new audio files into `plugins/Eidos/sfx/` while the server is running and Eidos picks them up automatically — no server restart or full reload required:

1. A single background task on virtual threads polls `plugins/Eidos/sfx/` every `effects.sfx.dynamic-load.poll-interval-millis` (default **`2000 ms`**).
2. Discovered files are **sorted newest-modified first** (`lastModifiedMillis` descending, tie-broken deterministically by id and relative path).
3. Any `SfxId` already present in the internal registry is **skipped** without re-reading or recompiling it.
4. Files inside `cache/` are always excluded from scanning.
5. Files newer than `debounce-millis` (default **`500 ms`**) wait until the next poll so copies finish writing before decoding.
6. Failed files back off automatically while their size and timestamp stay unchanged, and retry automatically if replaced or updated (or on an explicit `loadNew()` / `reload()`).
7. Each newly compiled sequence is published as soon as it finishes, so it is playable right away.

You can also trigger loading from code:

```java
// Shared folder: scan newest-first and queue only ids not already registered
CompletableFuture<SfxLoadReport> added = eidos.sfx().loadNew();

// Shared folder: full atomic rescan and replace (leaves plugin-scoped ids untouched)
CompletableFuture<SfxLoadReport> reloaded = eidos.sfx().reload();

// Plugin scope: load all files, or only ids not yet in the registry
CompletableFuture<SfxLoadReport> all = scope.sfx().loadDirectory(sfxDir);
CompletableFuture<SfxLoadReport> onlyNew = scope.sfx().loadNew(sfxDir);
CompletableFuture<SfxId> one = scope.sfx().loadFile(sfxDir.resolve("hit.wav"), "combat/hit");
```

---

## Compressed Compute Cache (`.esfx`)

Compiling audio takes CPU time, so Eidos stores every compiled sequence once in a compact, compressed disk cache under `plugins/Eidos/sfx/cache/compiled/` using the `.esfx` format:

* **Content-addressed key:** hashes the format version, analyzer version, source file SHA-256, compilation options hash, dictionary SHA-256, and which vanilla recordings are available. `SfxId` is **excluded**, so identical audio bytes are compiled once even across renames or different plugin scopes.
* **Follows `fetch-vanilla-audio`:** turning it on compiles your files again with the real recordings. If some recordings cannot be downloaded, the sound still plays at reduced quality, a warning is logged, and it is compiled again on the next load.
* **Compact & checked:** zlib-compressed binary payload with a deduplicated sound-key table, delta-encoded tick offsets, zigzag varints, a `16 MiB` uncompressed safety cap, and CRC-32 verification.
* **Safe writes:** written to a temp file and moved into place atomically (never memory-mapped). Corrupt or outdated entries are deleted and recompiled automatically.
* **Bounded size:** oldest-modified entries are pruned when count or bytes exceed `cache.max-entries` / `cache.max-mb`.

Cache hits bypass audio decoding, FFT/dictionary compilation, and the CPU compilation gate completely.

---

## Playing & Inspecting Sequences

Every playback call follows the same parameter order as [Sounds & Particles](Sounds-and-Particles): **target first, then `SfxRequest`, then `range`**.

```java
SfxId slashId = scope.sfx().id("combat/sword_slash");

if (eidos.sfx().has(slashId)) {
    SfxRequest slash = SfxRequest.of(slashId)
            .withVolume(0.9f)
            .withPitchShift(2.0f)                 // or .withPitchScale(1.12f)
            .withCategory(SoundCategory.PLAYERS)
            .withPriority(SoundPriority.IMPORTANT);

    // Area playback (fire-and-forget, 3D radius in blocks)
    scope.sfx().dispense(worldId, x, y, z, slash, 24.0);

    // Targeted playback following one player (completes with 1 if started, 0 otherwise)
    CompletableFuture<Integer> started = scope.sfx().dispenseTo(playerId, slash);

    // Inspect duration, tick count, voice count, and loudness reference without exposing internals
    Optional<SfxInfo> meta = eidos.sfx().info(slashId);
}
```

* `eidos.sfx().ids()` returns an immutable snapshot of all registered ids across shared and scoped owners.
* `scope.sfx().unregister(id)`, `scope.sfx().unregisterAll()`, and `scope.sfx().count()` manage only sequences owned by that scope.
* `SfxRequest.withPitchShift(semitones)` clamps to `[-24, +24]` semitones and re-voices notes into fitting vanilla instruments instead of flat-clamping client pitches.

---

## Configuration Reference (`effects.sfx.*`)

All keys live under `effects.sfx` in `plugins/Eidos/config.yml`:

### Core, Cache & Dynamic Loading

| Key | Default | What it does |
|---|---|---|
| `enabled` | `true` | Enables synthesized SFX loading and playback. |
| `directory` | `"sfx"` | Folder under `plugins/Eidos/` scanned for shared `.wav`, `.ogg`, and `.mp3` files. |
| `cache.enabled` | `true` | Persists compiled sequences in compressed `.esfx` files so audio compiles once. |
| `cache.max-entries` | `2048` | Maximum `.esfx` entries retained (clamped `16`–`100000`). |
| `cache.max-mb` | `64` | Maximum disk budget in MiB for compiled cache entries (clamped `1`–`2048`). |
| `dynamic-load.enabled` | `true` | Automatically polls the shared folder for newly added files at runtime. |
| `dynamic-load.poll-interval-millis` | `2000` | Interval between background scans in milliseconds (clamped `250`–`300000`). |
| `dynamic-load.debounce-millis` | `500` | Minimum quiet age before a newly written file is queued (clamped `0`–`30000`). |

### Limits & Synthesis

| Key | Default | What it does |
|---|---|---|
| `max-active-playbacks` | `128` | Global cap on concurrent active SFX playbacks across all callers. |
| `max-voices-per-viewer-per-tick` | `8` | Most synthesized sound packets delivered to one player per 50 ms tick. |
| `max-live-voices-per-viewer` | `64` | Estimated simultaneously ringing voices allowed per player before lower-salience shedding. |
| `max-concurrent-compilations` | `2` | Maximum parallel decode and compile jobs on the async pool. |
| `max-duration-millis` | `30000` | Maximum decoded clip duration in milliseconds (`500`–`180000`). |
| `max-file-bytes` | `16777216` | Maximum source file size in bytes (16 MiB). |
| `max-tonal-voices-per-tick` | `4` | Maximum tonal voices emitted per 50 ms tick. |
| `max-percussive-voices-per-tick` | `2` | Maximum percussive or broadband noise voices emitted per 50 ms tick. |
| `quantize-semitones` | `true` | Snap extracted fundamentals to 12-TET semitones. |
| `noise-floor-db` | `-48.0` | Relative dBFS floor below the clip loudness reference. |
| `transient-sensitivity` | `1.0` | Sensitivity multiplier for percussive/noise onsets (`0` disables). |

### Vanilla Dictionary (`effects.sfx.dictionary.*`)

| Key | Default | What it does |
|---|---|---|
| `enabled` | `true` | Uses the version-matched vanilla SFX dictionary (falls back to the note-block palette if unavailable). |
| `fetch-vanilla-audio` | `false` | Opt-in sparse download of missing vanilla `.ogg` assets into `plugins/Eidos/sfx/cache/`. |
| `fetch-mode` | `lazy` | `lazy` (on demand) or `eager` (background prefetch) when `fetch-vanilla-audio` is `true`. |
| `cdn-base-url` | `https://resources.download.minecraft.net` | Base URL for official Minecraft asset objects. |
| `subtitle-penalty` | `0.15` | Score penalty applied to vanilla sound events that show client subtitles. |
| `l1-cache-mb` | `32` | Memory LRU budget (MiB) for decoded native PCM waves. |
| `l2-cache-mb` | `16` | Memory LRU budget (MiB) for pitched 24 kHz analysis atoms. |
| `idle-evict-seconds` | `60` | Idle time before dictionary L1/L2 memory caches evict. |
| `resample-mode` | `kaiser_sinc` | Resampling mode: `kaiser_sinc` or `cubic`. |

---

## Going Deeper & Honest Limits

* **Zero main-thread blocking:** File I/O, decompression, audio decoding, and compilation run off the main thread on virtual threads. Active playbacks advance on a shared 50 ms cursor and send **at most one coalesced packet bundle per viewer per tick** across all simultaneous playbacks.
* **Congestion & voice safety:** Under connection congestion or OpenAL voice pressure (`max-live-voices-per-viewer`), lower-salience voices shed before higher-salience melody and impact voices. Area calls skip viewers outside the vanilla client audible limit for the sequence's peak volume.
* **Optional codec libraries:** MP3 (`javazoom:jlayer:1.0.1`) and Ogg Vorbis (`org.jcraft:jorbis:0.0.17`) are declared under `libraries:` in `plugin.yml`. If they are unavailable on an offline host, Eidos falls back gracefully to WAV decoding.
* **Vanilla client limits:** Client playback pitch is clamped to `[0.5, 2.0]` (resampling speed) and gain loudness stops at `1.0` (higher values only extend attenuation distance). Short cues, chimes, percussion, impacts, and stylized RPG effects work best; long sustained orchestral notes (such as violin, trumpet, clarinet, or bassoon) are best-effort and better served by a resource pack.
