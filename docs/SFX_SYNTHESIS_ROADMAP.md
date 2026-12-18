# Eidos Fourier Transform SFX Synthesis — Technical Roadmap

This internal architectural document captures the multi-phase technical design, acoustic constraints, and engineering invariants for Eidos's Fourier Transform Minecraft SFX synthesis subsystem (`me.stella.eidos.effects.sfx`). Per `AGENTS.md` §1, internal planning vocabulary (`phase`, `roadmap`, `milestone`, `stage`) stays strictly inside `docs/`.

---

## 1. Acoustic & Minecraft Platform Constraints

1. **Client Playback Envelope (`ClientboundSoundPacket`):**
   - Pitch multiplier is clamped client-side to `[0.5, 2.0]` and acts as **resampling speed**: pitch `2.0` doubles playback rate, halves wall-clock sample duration, and shifts formants. Prefer instruments whose native base frequency places the target note near `1.0` (`bass` / `guitar` / `harp` / `bit` / `flute` / `chime`, spanning ~`46.25 Hz` to `2959.96 Hz`).
   - Gain is clamped to `[0.0, 1.0]`; values `> 1.0` extend the audible attenuation radius (`16 * max(1, volume)` blocks) rather than boosting loudness, which flattens clip-level dynamics above 16 blocks in positional playback.
   - OpenAL caps concurrent static sources at ~247 client-wide (shared with ambient Minecraft audio). Unbounded multi-voice streaming exhausts sources and causes silent drops.
2. **Packet & Scheduler Guardrails:**
   - `PacketSoundDispatcher` is unsuitable for synthesized chords/sequences because its cooldown keys on `identityKey()` alone (dropping concurrent chord notes on the same instrument), quantizes pitch/volume to `0.1`, enforces a 20-token/s scalar bucket, and randomizes seeds.
   - `PacketSfxDispatcher` must emit **at most 1 coalesced bundle per viewer per tick** across all simultaneous SFX playbacks, keeping voices per viewer per tick well below `max-bundle-packets` (`128`) so `ConnectionTrafficShaper` never enters inter-chunk `Thread.sleep` pacing on a shared drain thread.
   - `ConnectionTrafficShaper.tryDeliverPreCoalesced(...)` performs single-pass admission and single-pass byte accounting (avoiding the double-byte charge of `allowCosmetic` + `deliverPreCoalesced`).
3. **API Evolution Note (`SfxRequest`):**
   - Unlike simpler value records in `AGENTS.md` §5, `SfxRequest` and `SfxConfig` are implemented as final immutable classes with static `of(...)` factories and `withX(...)` / `Builder` methods so future DSP or playback options can be added without breaking canonical record constructors.
4. **Concurrency & Lifecycle Safety:**
   - Audio decoding and FFT compilation run under a dedicated bounded CPU compilation gate on `ExecutionMode.ASYNC` (never on the main thread, and never on `scope.executor()` so slow decodes cannot stall plugin disable's 2-second close wait).
   - Cooperative cancellation flags (`AtomicBoolean`) are polled per decode frame and STFT hop; `ScopeId`-tagged registration tokens follow claim-then-check ordering so a scope closing mid-compile can never leak or resurrect entries.

---

## 2. Multi-Phase Technical Roadmap

### Phase 1 — Foundational Hybrid Compiler, Safe Playback & Offline Perceptual Harness
**Goal:** Stable, evolution-safe consumer API; reliable multi-format async decoding; recognizable hybrid tonal + percussive Fourier synthesis; production-safe bundled packet dispatch; deterministic & perceptual verification.

- **Codecs (`me.stella.eidos.effects.sfx.codec`):**
  - Magic-byte container detection (`RIFF/WAVE`, `ID3`/MPEG frame sync, `OggS` + `\x01vorbis` vs explicit rejection of `OpusHead` and unsupported Ogg payloads).
  - Pure-Java WAV (PCM 8/16/24/32-bit + IEEE float, flexible RIFF chunk scan), MP3 (`javazoom:jlayer:1.0.1` via Paper `libraries:` with lazy classpath probe & encoder-delay trim), Ogg Vorbis (`org.jcraft:jorbis:0.0.17` including `com.jcraft.jogg.*` with lazy classpath probe). Graceful fallback to WAV-only if optional codecs are absent on shaded/air-gapped hosts.
  - Canonical `24,000 Hz` mono float PCM normalization: anti-phase stereo protection, `20 Hz` DC-blocking high-pass filter, windowed-sinc anti-alias resampling, configurable size (`16 MiB`) and duration (`30 s`) caps.
- **Multi-Resolution Fourier Compiler (`me.stella.eidos.effects.sfx.dsp`):**
  - `10 ms` (`240`-sample) analysis hop aggregated to `50 ms` (`20 Hz`) playback ticks.
  - Three branches: `512`-point transient FFT (`21.3 ms`, `46.88 Hz` bins) for log-compressed per-band spectral flux and Wiener spectral flatness; `2048`-point tonal FFT (`85.3 ms`, `11.72 Hz` bins); decimated ×4 (`6 kHz`) `4096`-point bass FFT (`1.46 Hz` bins) enforcing bass polyphony `<= 1`.
  - Quadratic log-magnitude peak refinement, harmonic-sum salience ($S(f) = \sum_{h=1}^{6} M(hf)/h^{0.8}$), sub-octave check, and soft Klapuri harmonic subtraction so genuine chords/octaves survive while overtones do not trigger ghost voices.
  - Persistent logical voice tracking with hysteresis (`-30 dB` on / `-40 dB` off), pitch-scaled decay prediction (`1 / pitch`), and anti-buzz re-trigger suppression (`0` same-pitch re-triggers `< 150 ms`).
  - Hybrid percussive/noise routing (`basedrum`, `snare`, `hat`) excluding high-flatness broadband frames from tonal f0 extraction and applying cooldowns to sustained noise.
  - Clip-level 95th-percentile dB loudness reference, `-48 dB` gate, `1 / sqrt(N)` polyphony power scaling, packed immutable `CompiledSfx` with `sourceSha256`, `analyzerVersion`, and `optionsHash` fields ready for Phase 2 caching.
- **Public API & Runtime (`me.stella.eidos.effects.sfx`, `me.stella.eidos.api`):**
  - Namespaced `SfxId` (`eidos:<stem>` shared, `<plugin>:<stem>` scoped), `SfxRequest`, `SfxInfo`, `SfxLoadReport`, `SfxConfig`, `SfxDispatcher` (`eidos.sfx()`), and `ScopeSfx` (`scope.sfx()`).
  - Central single-flight drain triggered from `TickEndDrainTrigger` (with `50 ms` fallback for offline/embedded runtimes), monotonic wall-clock frame cursor dropping stale `> 2`-tick backlogs, per-viewer live-voice cap (`64`), range-clamped viewer skipping (`16 * max(1, maxVol)`), salience-ranked partial shedding before `ConnectionTrafficShaper`, shared `coalescedCache`, and `<= 1` single-chunk delivery per viewer per tick.
- **Offline Perceptual Harness & Tests:**
  - Deterministic Minecraft proxy sample renderer producing 24 kHz WAVs + aligned log-frequency spectrogram PNGs + `metrics.json` + `events.json`.
  - Unit, contract, lifecycle, race-stress, throughput, and perceptual corpus regression gates + `gpt-6.3-astra` perceptual judge review loop.

---

### Phase 2 — Per-Version Vanilla SFX Dictionary, Client Mirror & Perceptual OMP Fitting
**Goal:** Replace the 9-instrument heuristic palette with a version-isolated catalog of all non-streaming, non-music vanilla client SFX (~3,746 `.ogg` / `6,937` variant paths on 1.21.4; ~4,293 `.ogg` / `7,627` variant paths on 1.21.11) without breaking Phase 1 consumer APIs or leaking Mojang audio into Git/public JARs.

1. **Per-Version NMS Layering (`SoundAssetSource`):**
   - Core defines `me.stella.eidos.platform.bridge.SoundAssetSource` (`NONE`, `mcVersion()`, `openIndex()`, `@Nullable openBundledBank()`), wired through `VersionBindings` and `ComposedPlatformBridge.soundAssets()`.
   - Each NMS module (`v1_21_4`, `v1_21_11`) bundles only its own `me/stella/eidos/nms/<ver>/sfx/vanilla.esdx` (~3.5 MB derived index, non-reconstructable acoustic features); only the active bridge's source is ever opened.
2. **Offline Cook Pipeline (`cook-sfx`):**
   - Single-file Maven exec module (`cook-sfx/CookSfx.java`) mirroring `cook-nms/Cook.java` (`cook.sfx.skip=${cook.skip}`, local launcher assets first, `-Dcook.sfx.fetch=true` in CI, `-Dcook.sfx.bundle-audio=false` default).
   - Pins Mojang asset index IDs + SHA-1s (`cook-sfx/versions.properties`), recursively resolves nested `type:"event"` entries (`MultipliedFloats` volume/pitch, inner attenuation distance, OR'd stream), filters `stream:true` / `music.*` / `music_disc.*` / empty / zero-weight / `> 6 s` recordings, solves deterministic variant seeds (`attempt * 0x9E3779B97F4A7C15L`, 100% reachability), and builds reproducible fixed-order `vanilla.esdx`.
   - `verify-jar` fails if any `.ogg` or `.eswb` wave bank leaks into `Eidos.jar` unless `EIDOS_ALLOW_AUDIO_BANK=1`.
3. **Binary Format (`ESDX` + `ESWB`) & Disk/RAM Lifecycle:**
   - `ESDX` stores front-coded event keys (`STRS`), event flags (`EVNT`: subtitle/deny/stereo), flattened leaves (`LEAF`: waveId, vol/pitch multipliers, attenuation, seedAttempt), wave metadata (`WAVE`: SHA-1, bank offset/len, native rate, channels, EOS-trimmed frame count, peak/RMS), and deterministic `u8` descriptors (`DESC`: 32 B pitch-invariant vector, absolute scalars, 64-bin 1/6-octave log spectrum, 8×32 head envelope, 32-point full RMS envelope) + header `GainModel` (`CLAMP_PRODUCT` for `<= 1.21.8` MC-98200 vs `CLAMP_THEN_CATEGORY` for `>= 1.21.9`).
   - `ESWB` stores concatenated source-exact Ogg Vorbis assets (`59 MB` 1.21.4 / `71.2 MB` 1.21.11) in `plugins/Eidos/cache/sfx/<mc>-<esdxSha16>.eswb` with a `<mc>-<esdxSha16>.eswb.bits` availability sidecar. Read exclusively via `FileChannel.read(dst, pos)` (never `MappedByteBuffer`, avoiding Windows reload locks).
   - Supports lazy sparse Paperclip-style CDN fetch (`effects.sfx.dictionary.fetch-vanilla-audio`, bounded concurrency 8 on `VIRTUAL`, 5 s fail-soft timeout back to descriptor-domain fitting).
   - Resident heap SoA (~3.5 MB) + L1 `32 MB` byte-weighted LRU of native `short[]` `ClientDecodedWave`s (single-flight decoded) + L2 `16 MB` byte-weighted LRU of pitched 24 kHz STFT atoms + zero-timer idle eviction from `PacketSfxDispatcher` and clean close on `shutdown()`.
4. **Exact Client Wave Mirror (`ClientSoundMirror`) & Decay-Aware NN-OMP (`DictionarySfxCompiler`):**
   - Mirrors `JOrbisAudioStream` EOS `granulepos` trim + `ChunkedSampleByteBuf` int16 quantization, `LegacyRandomSource` variant selection, `packetPitch = desiredEffective / leafPitch` (`clamp(packetPitch * leafPitch, 0.5, 2.0)`), `GainModel`, OpenAL `AL_LINEAR_DISTANCE_CLAMPED`, `ALC_OUTPUT_LIMITER_SOFT`, and single-pass Kaiser-sinc (plus `CUBIC` A/B mode) resampling from native sample rate directly to 24 kHz.
   - Three-stage lookup per 50 ms segment: (1) pitch-invariant KNN across eligible non-denied non-stereo waves -> top 64 (applying curated gameplay-signal deny list + configurable subtitle penalty); (2) ±2-semitone 1/6-octave log-spectrum correlation + head-envelope correlation -> top 18; (3) decay-aware power-domain NN-OMP with future-tail penalty (`R <- max(0, R - g^2 A^2)`), emitting `(eventKey, solvedSeed, packetPitch, packetVol, attenuationDist, sourceDurationMs)`.
5. **Remaining Phase 2 Extensions (Post-Dictionary):**
   - Content-addressed compiled-sequence disk cache (`plugins/Eidos/cache/sfx/*.bin` keyed by `sourceSha256 + analyzerVer + optionsHash + esdxSha256 + bankComplete`), full 2D median-filter HPSS, per-viewer virtual-emitter distance attenuation (`> 16` blocks), and debounced `WatchService` hot-reload.

---

### Phase 3 — Extended Palette, Spatial Panning & Developer Tooling
**Goal:** Broaden timbral expressiveness and server-operator observability.

1. **Extended Version-Gated Vanilla Palette:** Add non-note-block vanilla textures (amethyst chime, anvil, XP orb, conduit, firework crackle, etc.) from offline spectral descriptors, gated per server version via `PlatformCapabilities`.
2. **Positional Stereo Panning & Entity-Attached Sounds:** Split stereo/wide voices into left/right listener-offset emitters and add `ClientboundSoundEntityPacket` facet to `PlatformBridge` for moving virtual-entity audio.
3. **Pure-Java Ogg Opus Support:** Optional Concentus decoding path behind `AudioFileDecoder` SPI for `.ogg` Opus assets.
4. **Operator & Creator Tooling:** `/eidos sfx preview|info|reload|export` diagnostics, standalone compilation CLI, and resource-pack passthrough manifest generation.

---

## 3. Perceptual Judge Findings & Phase 2 Adaptation Notes

Evaluated offline via `OfflineMinecraftSfxRenderer` (24 kHz mono proxy) and `SpectrogramAndMetricsWriter` across the 23-fixture deterministic corpus, with two formal perceptual review passes by `gpt-6.3-astra` (`reasoning_effort=high`) on 11 representative fixtures (`steady_440hz_2s`, `square_440hz`, `chord_cmaj_triad`, `octave_chord_c4_c5`, `rising_chirp_220_to_880`, `white_noise_burst`, `drum_kick`, `drum_snare`, `ui_chime_arpeggio`, `sword_impact`, `magic_sweep`).

### 3.1 Phase 1 Pre-Fix vs Post-Fix Perceptual Scores

**Verdict: PASS** — recommended to close Phase 1 perceptual work and proceed to Phase 2.

| Axis | Pre-Fix | Post-Fix | Verified Post-Fix Assessment |
|---|---:|---:|---|
| Pitch Accuracy | 4.5/5 | **4.5/5** | Exact stationary pitches (`440.00 Hz`, `261.63/329.63/392.00 Hz`), genuine octaves, clean ascending chirp (`11` events). |
| Rhythm & Envelope Timing | 3.0/5 | **3.5/5** | Clean attack scheduling and final-`160 ms` refresh suppression; accumulated proxy release tails remain (`48.69%` post-source energy on rising chirp, `40.79%` on magic sweep). |
| Timbre Plausibility | 3.0/5 | **3.0/5** | Recognizable vanilla palette substitutions (`square_440hz` chroma `0.9697`); harmonic and spectral-envelope mismatch remains without measured sample dictionaries (`magic_sweep` band correlation `0.1815`, `drum_kick` centroid `1545.90 Hz` vs `115.66 Hz`). |
| Anti-Buzz / Retrigger Cleanliness | 4.0/5 | **4.5/5** | `0` same-instrument same-semitone retriggers `< 150 ms` across all 67 compiled events; moving-ridge adjacent-semitone merging eliminated simultaneous chirp/sweep duplicates. |
| Polyphonic & Hybrid Balance | 3.5/5 | **4.0/5** | Genuine triad & octave survival, `0` tonal hallucinations on white noise, coherent hybrid impacts, and bounded sustain refreshes (`0.4303 -> 0.4185` on C4 triad, `0.8701 -> 0.8324` on steady 440 Hz). |
| **Overall** | **3.6/5** | **3.9/5** | **Phase 1 perceptual acceptance achieved.** |

### 3.2 Key Phase 1 Fixes Verified

1. **P1-A (Moving-Ridge Merging & 50 ms Step Suppression):** Cross-hop `tickTones` co-occurrence tracking merges moving ridges within `ratio < 1.14` and suppresses un-onsetted consecutive `50 ms` semitone steps (`ratio < 1.12`), reducing `rising_chirp_220_to_880` from `23` to `11` strictly ascending voices (`9` at `100 ms`, `1` at `50 ms`) and `magic_sweep` from `43` to `22` voices. *(Minor residual: `2`-semitone `50 ms` jumps at `ratio ~ 1.1225` intentionally bypass `< 1.12` so fast melodic runs stay intact.)*
2. **P1-B (Post-Polyphony Residual-Deficit Sustain Normalization):** `TrackedVoice` records post-`polyScale` amplitude and caps sustain refreshes at `initialAttackVol` via `sqrt(max(0, target^2 - residual^2))`, eliminating the `+4.8 dB` chord refresh jump (`C4` refresh now `0.4185` vs `0.4303` attack).
3. **P1-C (Release-Tail Suppression & Extended Harmonic Subtraction):** Suppressing sustain refreshes in the final `160 ms` or `> 6 dB` below peak plus extending harmonic subtraction to `8 kHz` trimmed `ui_chime_arpeggio` to its 3 exact notes (`C6 -> E6 -> G6`), `square_440hz` to 1 fundamental voice (`0.9697` chroma), and `steady_440hz_2s` to 6 evenly spaced `350 ms` harp pulses.

### 3.3 Phase 2 & Phase 3 Adaptation Notes

1. **Measured Sample Temporal + Spectral Dictionary (Phase 2):** Measure vanilla `.ogg` assets for attack duration/peak time, `T20/T40` decay curves, time-varying band energy, calibrated RMS offsets, HNR, harmonic distribution, and pitch drift/modulation. Temporal envelope descriptors deserve equal priority with spectral templates.
2. **Decay-Aware Non-Negative Fitting (`R_t(f)`) (Phase 2):** Subtract estimated residual spectral power `sum_{i<t} g_i^2 D_i(f, t-i)` from all still-ringing voices across pitch buckets, and add a short future-horizon penalty for post-source tail energy (targeting `>= 6 dB` reduction in post-source tail energy on chirps/sweeps and `magic_sweep` band correlation `>= 0.50`).
3. **Continuous Pitch-Track Modeling & HPSS Residual Noise (Phase 2):** Track unquantized frequency ridges before semitone snapping, prefer shorter-decay instruments on rapid sweeps, and route HPSS broadband residual energy into low-gain texture replenishment rather than fixed noise cooldowns. Also correct `2048`-FFT window onset lead (`ui_chime_arpeggio` 150/300 ms notes appeared 1 tick early at 100/250 ms).
4. **Extended Harness Metrics & Doc Alignment (Phase 2/3):** Add tail-energy ratio, pitch-track fragmentation, 10–50 ms envelope correlation, adjacent-pitch collision density, and separate active vs post-source LSD to `SpectrogramAndMetricsWriter`. Note for §2 doc alignment: `FourierSfxCompiler` uses `2048`-point decimated bass FFT (`2.93 Hz` bins) and `-32 dB` nominal onset threshold (`-40 dB` off threshold), and `Phase 3` live-client listening checks remain unverified offline.

### 3.4 Phase 2 Dictionary OMP Perceptual Iteration (`iter-02-dictionary-omp`)

Evaluated offline via `DictionaryPerceptualCorpusTest` + `DictionaryPerceptualArtifactWriter` (`ClientSoundMirror` Kaiser-sinc rendering + `ALC_OUTPUT_LIMITER_SOFT`) against a synthetic 9-sound Ogg Vorbis `EsdxIndex` + `WaveBankStore` (zero Mojang assets: `bass`, `harp`, `flute` 44.1 kHz, `chime`, `bit`, `kick`, `snare`, `hat`, `stereo_pad`) across the same 11 representative fixtures, with two `gpt-6.3-astra` (`reasoning_effort=high`) judging passes (`sfx_lab/iterations/iter-02-dictionary-omp/summary_codex_grade.json`).

| Axis | Initial OMP | Post-Fix OMP | Verified Post-Fix Assessment (9-Sound Synthetic Bank) |
|---|---:|---:|---|
| Pitch Accuracy | 2.95/5 | **3.59/5** | Parabolic F0/residual interpolation + multi-peak Pass 2 anchors lifted `chord_cmaj_triad` chroma `0.65 -> 0.89`, `octave_chord_c4_c5` `0.45 -> 0.90`, `square_440hz` `0.9993`, `ui_chime_arpeggio` to 3 exact chimes. |
| Rhythm & Envelope Timing | 3.09/5 | **3.14/5** | Decoupled `TAIL_PENALTY_LAMBDA = 6.0` (`10.0` late-clip) slashed post-source tails vs Phase 1: `rising_chirp` `48.69% -> 5.0%`, `magic_sweep` `40.79% -> 2.7%`, `sword_impact` `0.2%`, `drum_snare` `0.0%`. |
| Timbre Plausibility | 1.95/5 | **2.27/5** | Strong gains on `drum_snare` (`4.0/5 PASS`, LSD `14.72 dB`, corr `0.8560`), `sword_impact` (`3.5/5 PASS`, corr `0.8117`), `ui_chime_arpeggio` (`3.5/5 PASS`, corr `0.7055`). Score ceiling reflects the 9-sound synthetic bank lacking midrange broadband noise and short-decay sweep atoms (to be re-evaluated against cooked 4,293-sound `vanilla.esdx`/`vanilla.eswb`). |
| Anti-Buzz / Retrigger Cleanliness | 2.36/5 | **3.14/5** | Same-tick pitch/wave clustering guard + `< 150 ms` non-onset cooldown cut `octave_chord_c4_c5` `59 -> 3` voices, `steady_440hz_2s` `22 -> 7` voices, `rising_chirp` `47 -> 12` voices, `magic_sweep` `87 -> 11` voices. |
| Polyphonic & Hybrid Balance | 2.45/5 | **3.36/5** | Flatness exclusion + `overlapCosine >= 0.28` eliminated snare/hat leakage on `steady_440hz_2s` (`0` snares) and tonal hallucinations on `white_noise_burst` (`12/12` noise atoms, corr `0.8001`). |
| **Overall** | **2.45/5** | **2.91/5** | **3/11 fixtures PASS (`drum_snare` 4.0, `ui_chime_arpeggio` 3.5, `sword_impact` 3.5); remaining 8 constrained primarily by synthetic 9-sound palette coverage and residual long-sample tails/pitch calibration.** |

**Follow-up items for full-catalog Phase 2 tuning (cooked vanilla `vanilla.esdx` / `vanilla.eswb`):**
1. **Event Metadata `baseFreqHz`:** Report `2^descLogF0 * effectivePitch` (when `f0Confidence` is high) instead of `2^descLogCentroid * effectivePitch`, so harmonic voices (e.g. `bit`) report their fundamental rather than spectral centroid.
2. **Low-Energy Ramp & Short-Decay Selection:** Lower onset admission threshold on slow fade-in ramps (`magic_sweep` skipped `0..150 ms`) and prefer shorter-decay vanilla atoms from the full ~4,293-sound catalog on rapid glides and short `<= 500 ms` sustained chords.
3. **Kick Transient Isolation:** Tighten broadband exclusion on low-centroid transient attacks (`drum_kick` still admitted one `0 ms` snare atom).

### 3.5 Phase 2 P0 Compiler Hardening & Micro-Polish (`iter-03-p0-fixes`)

Compiled and rendered via `DictionaryPerceptualCorpusTest` (`ANALYZER_VERSION = 2`) against the same synthetic 9-sound Ogg Vorbis bank (`sfx_lab/iterations/iter-03-p0-fixes/`), verifying 100% leaf self-resolution via `ClientSoundMirror`, warm-vs-cold L2 cache bit-identity, and calibrated descriptor-only compilation.

- **Key Fixes Verified:**
  1. **Confidence-Gated Fundamental Reference & Sticky Exact Pitch:** `waveReferenceLog2` (`f0Conf >= 0.35 ? descLogF0 : descLogCentroid`) unified across Pass 2, `baseFreqHz`, and `revoice()`; exact anchors (`ds == 0`) evaluated first and preserved against non-exact dedup eviction, pulling tonal pitch errors within `<= 25` cents (`steady_440hz_2s`, `chord_cmaj_triad`, `ui_chime_arpeggio`, `octave_chord_c4_c5`).
  2. **Deterministic L2 Cache Pitch Quantization:** Snapped `canonicalPitch` shared across Pass 2, `obtainPitchedAtom`, `packetPitch`, `baseFreqHz`, and `playedDurMs`, with deterministic tie-breaking (warm vs cold cache bit-identical).
  3. **Pass 3 Local Overlap, Overshoot & Tail Penalty + Wave 1b Micro-Polish:** Local active-support overlap cosine, `alpha`-scaled overshoot with tick-0 timbral pollution weighting, quadratic + linear post-source tail cost, `sameWaveMinDelta = 1.8` semitones for same-instrument chords, tightened `segLowFlatness` exclusion (`wFlat > 0.14` / low-`f0Conf` veto on steady tonal targets), pitch-independent percussive/broadband cooldowns, and same-tick broadband wave dedup.
  4. **Calibrated Descriptor-Only Synthesis:** Linear-power spectral interpolation, Nyquist masking + pre-shift normalization, `fullEnv32` peak-to-RMS energy recovery, 5-hop tick integration, and Hann Parseval + per-band STFT bin-overcount parity bring descriptor atoms within `0.68–1.54×` of STFT atoms across waves 0–5 and pitches `0.75 / 1.0 / 1.45`. All 11 fixtures pass `descriptorOnlyCorpusRunProducesValidOutputForAllElevenFixtures` (`bankComplete = false`, `voiceCount >= 1`, finite rendered PCM, `rms > 0.003`).

| Fixture | Voices (`02->03`) | LSD dB (`02->03`) | Tail (`02->03`) | Band Corr (`02->03`) | Chroma (`02->03`) | Centroid Hz (`Orig / 02 -> 03`) |
|---|---:|---:|---:|---:|---:|---:|
| `steady_440hz_2s` | `7 -> 8` | `26.09 -> 24.44` | `5.0% -> 0.8%` | `0.6933 -> 0.7168` | `0.8834 -> 0.9955` | `441 / 912 -> 846` |
| `square_440hz` | `4 -> 4` | `26.25 -> 26.21` | `1.9% -> 1.9%` | `0.6157 -> 0.6167` | `0.9993 -> 0.9993` | `3,870 / 1,370 -> 1,371` |
| `chord_cmaj_triad` | `6 -> 4` | `31.84 -> 30.42` | `4.9% -> 5.0%` | `0.6221 -> 0.6586` | `0.8887 -> 0.9923` | `329 / 594 -> 442` |
| `octave_chord_c4_c5` | `3 -> 5` | `29.76 -> 27.80` | `13.1% -> 6.3%` | `0.6433 -> 0.6738` | `0.9000 -> 0.9972` | `394 / 736 -> 543` |
| `rising_chirp_220_to_880` | `12 -> 7` | `36.12 -> 31.87` | `5.0% -> 0.3%` | `0.5501 -> 0.6378` | `0.9248 -> 0.8387` | `487 / 1,265 -> 543` |
| `white_noise_burst` | `12 -> 5` | `25.58 -> 31.15` | `0.3% -> 1.0%` | `0.8001 -> 0.6262` | `0.9522 -> 0.9316` | `5,991 / 7,469 -> 7,202` |
| `drum_kick` | `4 -> 2` | `30.54 -> 23.75` | `1.0% -> 0.2%` | `0.6708 -> 0.8648` | `0.9944 -> 0.9792` | `116 / 3,568 -> 495` |
| `drum_snare` | `8 -> 5` | `14.72 -> 13.97` | `0.0% -> 0.0%` | `0.8560 -> 0.8574` | `0.9975 -> 0.9969` | `6,288 / 5,534 -> 5,902` |
| `ui_chime_arpeggio` | `3 -> 3` | `23.92 -> 23.96` | `0.5% -> 0.6%` | `0.7055 -> 0.7213` | `0.7096 -> 0.9892` | `1,575 / 2,203 -> 1,983` |
| `sword_impact` | `5 -> 3` | `19.95 -> 24.12` | `0.2% -> 0.2%` | `0.8117 -> 0.7117` | `0.8489 -> 0.9929` | `4,581 / 4,281 -> 1,674` |
| `magic_sweep` | `11 -> 9` | `25.97 -> 25.08` | `2.7% -> 0.5%` | `0.4913 -> 0.5608` | `0.7874 -> 0.8718` | `4,197 / 1,711 -> 1,293` |
| **Aggregate (11 fixtures)** | **`75 -> 55`** | **`26.43 -> 25.71`** | **`3.15% -> 1.52%`** | **`0.6782 -> 0.6951`** | **`0.8987 -> 0.9622`** | — |

- **Perceptual Judge Status:** Formal 11-fixture `gpt-6.3-astra (reasoning_effort=high)` grading (`codex_grade.json` + `summary_codex_grade.json`) is scheduled to run after the Codex account usage-limit reset (`03:01 AM` local); preliminary Wave 1 scores on 6 fixtures before Wave 1b already lifted `steady_440hz_2s`, `octave_chord_c4_c5`, and `rising_chirp_220_to_880` (`2.5 -> 3.0`) and directly motivated the Wave 1b chord/snare/hat fixes reflected above.
