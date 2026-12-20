# Configuration & Server Setup

## Server Requirements

* **Java:** Java 21 or newer
* **Server software:** Paper or Leaf **`1.21.4`** or **`1.21.11+`** (Folia is **not** supported)
* **Optional:** ProtocolLib — only used to check whether a joining player's client is `1.19.4+` so display entities are not sent to older clients

To install, place `Eidos.jar` in your `plugins/` directory and start the server once to generate `plugins/Eidos/config.yml`.

---

## Everyday Settings (`config.yml`)

Out of the box, Eidos uses **vanilla-matching defaults** for visibility and particle behavior. Here are the settings server owners adjust most often:

| Setting | Default | Plain-English Meaning |
|---|---|---|
| `virtual-entities.render-range` | `vanilla` | How far away (horizontal blocks) players see virtual entities. `vanilla` matches each entity type's tracking range in `spigot.yml` (capped by the player's send view distance). A number (like `48`) sets a fixed block distance; `0` means unlimited. |
| `virtual-entities.client-view-limit` | `0` | Maximum non-pinned virtual entities shown to one player at the same time (nearest first). `0` means no limit (vanilla behavior). Setting a cap (e.g., `64`) helps on crowded lobbies. |
| `spatial-index.snapshot-period-millis` | `100` | How often player positions are refreshed in milliseconds (minimum `50`). Lower values react faster to movement; `100` is a good balance for most servers. |
| `reload-guard.enabled` | `true` | Prevents plugin managers from reloading, disabling, or restarting Eidos while other plugins still depend on it. Keep `true` in production. |

---

## Workload & Connection Tuning

These defaults work well for most Paper/Leaf servers, and only need tuning on very high-player-count or heavy-effect networks:

| Setting | Default | What it controls |
|---|---|---|
| `execution.async-threads` | `0` | Worker pool size for `ExecutionMode.ASYNC`. `0` picks automatically from CPU cores (between 4 and 32); explicit numbers are clamped between 2 and 32. |
| `execution.effect-mode` | `VIRTUAL` | Which lane builds and dispatches sounds and particles: `SYNC`, `ASYNC`, or `VIRTUAL`. |
| `effects.sound.max-per-tick` | `500` | Maximum aggregated area sounds sent per 50 ms across the server; quieter/ambient sounds are dropped first above this cap. |
| `network.max-bundle-packets` | `128` | Maximum packets placed in a single bundle; larger bursts are split into chunks. |
| `network.max-bytes-per-viewer-per-tick` | `24576` | Soft byte budget per player per 50 ms tick (24 KiB, with 2x burst capacity). |
| `network.max-cosmetic-packets-per-viewer-per-tick` | `48` | Maximum cosmetic packets (particles and ambient sounds) sent to one player per 50 ms tick. |
| `network.max-chunks-per-viewer-per-tick` | `2` | How many bundle chunks send immediately before Eidos pauses briefly between chunks. |
| `network.pacing-delay-millis` | `25` | Pause in milliseconds between extra paced chunks on a player's queue. |
| `network.decimate-entity-updates` | `false` | Keep `false` for vanilla behavior. When `true`, players with a backed-up connection skip intermediate entity updates and resync once their connection catches up. |

---

## Synthesized SFX *(Experimental)*

Eidos can compile `.wav`, `.ogg` (Vorbis), and `.mp3` files into vanilla sound sequences with dynamic runtime loading and a compressed `.esfx` disk cache. See [Synthesized SFX](Synthesized-SFX) for the full configuration reference and developer guide.

| Setting | Default | What it controls |
|---|---|---|
| `effects.sfx.enabled` | `true` | Enables synthesized SFX loading and playback. |
| `effects.sfx.directory` | `"sfx"` | Folder under `plugins/Eidos/` scanned for shared audio files. |
| `effects.sfx.cache.enabled` | `true` | Stores compiled sequences in compressed `.esfx` files so unchanged audio compiles once. |
| `effects.sfx.dynamic-load.enabled` | `true` | Automatically polls the shared folder newest-first for new files at runtime (no restart required). |
| `effects.sfx.dictionary.enabled` | `true` | Uses the version-matched vanilla SFX dictionary (falls back to the note-block palette when unavailable). |

---

## Upgrading an Existing Server

* **Eidos never overwrites an existing `config.yml`** on startup.
* If your server was configured on an older version, check `virtual-entities.client-view-limit` (now `0` by default) and `spatial-index.snapshot-period-millis` (now `100`) by hand if you want the current defaults.
* `execution.entity-mode` remains in `config.yml` so older configs load cleanly, but it currently has no effect (entity updates always flush in one bundle per viewer through the shared drain).
