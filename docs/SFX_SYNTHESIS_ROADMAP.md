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

| Fixture | Voices (`02->03`) | LSD dB (`02->03`) | Tail (`02->03`) | Band Corr (`02->03`) | Chroma (`02->03`) | Centroid Hz (`Orig / 02 -> 03`) | Judge (`02 -> 03`) |
|---|---:|---:|---:|---:|---:|---:|---:|
| `steady_440hz_2s` | `7 -> 8` | `26.09 -> 24.44` | `5.0% -> 0.8%` | `0.6933 -> 0.7168` | `0.8834 -> 0.9955` | `441 / 912 -> 846` | `2.5 -> 3.0` |
| `square_440hz` | `4 -> 4` | `26.25 -> 26.21` | `1.9% -> 1.9%` | `0.6157 -> 0.6167` | `0.9993 -> 0.9993` | `3,870 / 1,370 -> 1,371` | `3.0 -> 3.0` |
| `chord_cmaj_triad` | `6 -> 4` | `31.84 -> 30.42` | `4.9% -> 5.0%` | `0.6221 -> 0.6586` | `0.8887 -> 0.9923` | `329 / 594 -> 442` | `3.0 -> 3.0` |
| `octave_chord_c4_c5` | `3 -> 5` | `29.76 -> 27.80` | `13.1% -> 6.3%` | `0.6433 -> 0.6738` | `0.9000 -> 0.9972` | `394 / 736 -> 543` | `2.5 -> 3.0` |
| `rising_chirp_220_to_880` | `12 -> 7` | `36.12 -> 31.87` | `5.0% -> 0.3%` | `0.5501 -> 0.6378` | `0.9248 -> 0.8387` | `487 / 1,265 -> 543` | `2.5 -> 2.5` |
| `white_noise_burst` | `12 -> 5` | `25.58 -> 31.15` | `0.3% -> 1.0%` | `0.8001 -> 0.6262` | `0.9522 -> 0.9316` | `5,991 / 7,469 -> 7,202` | `3.0 -> 2.5` |
| `drum_kick` | `4 -> 2` | `30.54 -> 23.75` | `1.0% -> 0.2%` | `0.6708 -> 0.8648` | `0.9944 -> 0.9792` | `116 / 3,568 -> 495` | `2.5 -> 3.5 PASS` |
| `drum_snare` | `8 -> 5` | `14.72 -> 13.97` | `0.0% -> 0.0%` | `0.8560 -> 0.8574` | `0.9975 -> 0.9969` | `6,288 / 5,534 -> 5,902` | `4.0 -> 4.0 PASS` |
| `ui_chime_arpeggio` | `3 -> 3` | `23.92 -> 23.96` | `0.5% -> 0.6%` | `0.7055 -> 0.7213` | `0.7096 -> 0.9892` | `1,575 / 2,203 -> 1,983` | `3.5 -> 4.0 PASS` |
| `sword_impact` | `5 -> 3` | `19.95 -> 24.12` | `0.2% -> 0.2%` | `0.8117 -> 0.7117` | `0.8489 -> 0.9929` | `4,581 / 4,281 -> 1,674` | `3.5 -> 3.0` |
| `magic_sweep` | `11 -> 9` | `25.97 -> 25.08` | `2.7% -> 0.5%` | `0.4913 -> 0.5608` | `0.7874 -> 0.8718` | `4,197 / 1,711 -> 1,293` | `2.0 -> 2.0` |
| **Aggregate (11 fixtures)** | **`75 -> 55`** | **`26.43 -> 25.71`** | **`3.15% -> 1.52%`** | **`0.6782 -> 0.6951`** | **`0.8987 -> 0.9622`** | — | **`2.91 -> 3.05`** |

- **`gpt-6.3-astra (reasoning_effort=high)` Axis Breakdown (`iter-02 -> iter-03`, `sfx_lab/iterations/iter-03-p0-fixes/summary_codex_grade.json`):**
  - **Pitch Accuracy:** `3.59 -> 4.05` (`+0.46`; `square_440hz`, `drum_snare`, `sword_impact` at `5.0`, `chord_cmaj_triad`, `octave_chord_c4_c5`, `ui_chime_arpeggio`, `white_noise_burst` at `4.5`).
  - **Rhythm & Envelope Timing:** `3.14 -> 2.95` (`-0.19`; mean tail halved `3.15% -> 1.52%`, while sustained-envelope decay pulsation and delayed G4 entry on `chord_cmaj_triad` kept rhythm bounded).
  - **Timbre Plausibility:** `2.27 -> 2.73` (`+0.46`; `chord_cmaj_triad` `2.0 -> 3.5` harp-only, `drum_kick` `1.5 -> 3.5` snare-free, `octave_chord_c4_c5` `2.0 -> 3.5`).
  - **Anti-Buzz / Retrigger Cleanliness:** `3.14 -> 3.27` (`+0.13`; total voices cut `75 -> 55`, zero same-tick broadband pileups).
  - **Polyphonic & Hybrid Balance:** `3.36 -> 3.14` (`-0.22`; `sword_impact` dropped broadband strike after snare/kick removal, trading centroid brightness for pure tonal resonance).
  - **Overall:** `2.91 -> 3.05` (`+0.14`; `3/11 PASS`: `drum_snare` `4.0`, `ui_chime_arpeggio` `4.0`, `drum_kick` `3.5`).

---

### 3.6 Real 1.21.11 Vanilla Catalog Cook & Validation (`iter-04-vanilla-1_21_11-full` / `-desc`)

Cooked locally from pinned Mojang `1.21.11` assets via `cook-sfx` (`--version 1.21.11`, `--fetch`, `--bundle-audio`, `--force`) and verified via `RealVanillaDictionaryValidationTest` (offline-safe via `Assumptions.assumeTrue` when local cooked artifacts are absent).

1. **Cook Report, Determinism & Packaging Hygiene:**
   - **Catalog coverage:** `1,837` defined sound events -> `1,746` cataloged events, `7,060` flattened leaves, `4,076` unique mono non-streaming waves, `maxSeedAttempt = 316`, `7,060 / 7,060` (`100%`) leaf seed reachability (`314` single-leaf exact matches).
   - **Skips:** `empty = 7`, `zeroWeight = 0`, `stream = 322`, `music = 2`, `missing = 0`, `tooLong = 243`, `unreachable = 0`, `decodeError = 0`.
   - **Artifact sizes & SHA-256 determinism (2 consecutive `force=true` cooks, byte-identical):**
     - `vanilla.esdx`: `2,114,540` bytes (`2.11 MB`), SHA-256 `632341668339B684243254CA61923AFA13A5BC11F42B7A3EEC229F5F9C2A2B36`.
     - `vanilla.eswb`: `52,101,836` bytes (`52.10 MB`), SHA-256 `B4290D000C680D13AF89C6A232904E0B5AF29E664C3B869C13B1B2A9B0459BD8` (retained locally in gitignored `sfx_lab/cooked-1.21.11/`, deleted from `cook-sfx/out/` before JAR packaging).
   - **Shaded JAR (`global/target/Eidos.jar`):** `2,270,855` bytes, bundles `me/stella/eidos/nms/v1_21_11/sfx/vanilla.esdx` only (`0` `.eswb`, `0` `.ogg`, `0` `me/stella/eidos/cook/*`, `0` leaked externals).

2. **Note-Block F0 Calibration (`minecraft:block.note_block.*`, all 16 instruments, `leafPitch = 1.00`):**

   | Instrument | Extracted `F0` (Hz) | Centroid (Hz) | `f0Conf` | Error vs Theoretical `F#` | Notes |
   |---|---:|---:|---:|---:|---|
   | `bass` | `92.21` | `102.3` | `0.545` | `5.3c` | `F#2` (`92.50 Hz`) |
   | `harp` | `369.31` | `375.6` | `0.451` | `3.2c` | `F#4` (`369.99 Hz`) |
   | `flute` | `740.54` | `746.4` | `0.576` | `1.3c` | `F#5` (`739.99 Hz`) |
   | `bell` | `1479.19` | `1641.9` | `0.576` | `0.9c` | `F#6` (`1479.98 Hz`) |
   | `guitar` | `185.08` | `235.5` | `0.553` | `0.8c` | `F#3` (`185.00 Hz`) |
   | `xylophone` | `1479.35` | `1787.0` | `0.306` | `0.7c` | `F#6` (`1479.98 Hz`) |
   | `iron_xylophone` | `370.02` | `420.4` | `0.490` | `0.1c` | `F#4` (`369.99 Hz`) |
   | `cow_bell` | `741.76` | `745.3` | `0.353` | `4.1c` | `F#5` (`739.99 Hz`) |
   | `didgeridoo` | `92.40` | `127.9` | `0.561` | `1.9c` | `F#2` (`92.50 Hz`) |
   | `bit` | `369.94` | `481.8` | `0.475` | `0.2c` | `F#4` (`369.99 Hz`) |
   | `banjo` | `737.97` | `839.4` | `0.333` | `4.7c` | `F#5` (`739.99 Hz`) |
   | `pling` | `370.04` | `466.9` | `0.522` | `0.2c` | `F#4` (`369.99 Hz`) |
   | `chime` | `3951.99` | `3601.5` | `0.471` | `500.4c` | Real `icechime.ogg` metallic bar overtone at `B7` |
   | `basedrum` | `80.0` | — | `0.333` | n/a | Unpitched low drum (`f0Conf < 0.35`) |
   | `snare` | — | `2786.0` | `0.039` | n/a | Broadband (`flat = 0.251`) |
   | `hat` | — | `3098.0` | `0.031` | n/a | Broadband (`flat = 0.188`) |

3. **Self-Match Identity & Full-Catalog Compile Latency (`4,076` waves):**
   - **Self-match (`5/5` exact out of `4,076` waves):** `harp` (`1v`, `p=1.000`, `v=1.000`), `bass` (`1v`, `p=1.000`, `v=0.980`), `chime` (`1v`, `p=1.000`, `v=1.000`), `flute` (`1v`, `p=1.002`, `v=0.990`), `snare` (`1v`, `p=1.002`, `v=1.000`).
   - **Compile latency (`8.05 s` 11-fixture corpus):** Full bank (cold L2) `6,649.1 ms` (**`826.0 ms/s`**); descriptor-only (`bankStore = null`) `343.6 ms` (**`42.7 ms/s`**).

4. **Controlled Comparison (`iter-02` vs `iter-03` vs `iter-04` Full & Descriptor-Only, `gpt-6.3-astra` High):**

   | Fixture | `iter-02` (`LSD / Tail / Chroma / Judge`) | `iter-03` (`LSD / Tail / Chroma / Judge`) | `iter-04-full` (`V / LSD / Tail / Corr / Chroma / Judge`) | `iter-04-desc` (`V / LSD / Tail / Corr / Chroma`) |
   |---|---:|---:|---:|---:|
   | `steady_440hz_2s` | `26.09 / 5.0% / 0.8834 / 2.5` | `24.44 / 0.8% / 0.9955 / 3.0` | `25v / 24.27 / 0.2% / 0.6897 / 0.9898 / 2.5` | `8v / 20.92 / 0.0% / 0.7711 / 1.0000` |
   | `square_440hz` | `26.25 / 1.9% / 0.9993 / 3.0` | `26.21 / 1.9% / 0.9993 / 3.0` | `9v / 24.97 / 1.2% / 0.6581 / 0.9802 / 2.0` | `4v / 25.30 / 0.6% / 0.6425 / 0.9732` |
   | `chord_cmaj_triad` | `31.84 / 4.9% / 0.8887 / 3.0` | `30.42 / 5.0% / 0.9923 / 3.0` | `2v / 30.71 / 0.0% / 0.5867 / 0.6877 / 1.0` | `3v / 27.23 / 0.3% / 0.6814 / 0.5667` |
   | `octave_chord_c4_c5` | `29.76 / 13.1% / 0.9000 / 2.5` | `27.80 / 6.3% / 0.9972 / 3.0` | `6v / 23.75 / 1.6% / 0.7067 / 0.9936 / 2.5` | `9v / 30.51 / 1.1% / 0.6389 / 0.9342` |
   | `rising_chirp_220_to_880` | `36.12 / 5.0% / 0.9248 / 2.5` | `31.87 / 0.3% / 0.8387 / 2.5` | `1v / 33.51 / 0.0% / 0.5044 / 0.3911 / 1.5` | `2v / 33.42 / 0.0% / 0.4807 / 0.5601` |
   | `white_noise_burst` | `25.58 / 0.3% / 0.9522 / 3.0` | `31.15 / 1.0% / 0.9316 / 2.5` | `6v / 31.80 / 0.1% / 0.7072 / 0.9830 / 2.0` | `16v / 21.57 / 0.1% / 0.8919 / 0.9858` |
   | `drum_kick` | `30.54 / 1.0% / 0.9944 / 2.5` | `23.75 / 0.2% / 0.9792 / 3.5` | `1v / 26.98 / 0.0% / 0.6881 / 0.8977 / 2.5` | `2v / 27.34 / 0.1% / 0.6906 / 0.9935` |
   | `drum_snare` | `14.72 / 0.0% / 0.9975 / 4.0` | `13.97 / 0.0% / 0.9969 / 4.0` | `3v / 14.12 / 0.0% / 0.8369 / 0.8846 / 3.0` | `3v / 13.18 / 0.0% / 0.8509 / 0.8932` |
   | `ui_chime_arpeggio` | `23.92 / 0.5% / 0.7096 / 3.5` | `23.96 / 0.6% / 0.9892 / 4.0` | `2v / 31.75 / 0.0% / 0.4564 / 0.8153 / 2.5` | `1v / 34.87 / 0.0% / 0.4152 / 0.5702` |
   | `sword_impact` | `19.95 / 0.2% / 0.8489 / 3.5` | `24.12 / 0.2% / 0.9929 / 3.0` | `1v / 23.28 / 0.0% / 0.7934 / 0.3506 / 2.0` | `1v / 23.28 / 0.0% / 0.7934 / 0.3506` |
   | `magic_sweep` | `25.97 / 2.7% / 0.7874 / 2.0` | `25.08 / 0.5% / 0.8718 / 2.0` | `1v / 31.53 / 0.0% / 0.3935 / 0.7966 / 1.5` | `1v / 31.53 / 0.0% / 0.3935 / 0.7966` |
   | **Aggregate (11 fixtures)** | **`26.43 / 3.15% / 0.8987 / 2.91`** | **`25.71 / 1.52% / 0.9622 / 3.05`** | **`57v / 26.97 / 0.28% / 0.6383 / 0.7973 / 2.09`** | **`50v / 26.29 / 0.19% / 0.6591 / 0.7840`** |

   - **`iter-04-vanilla-1_21_11-full` Judge Axis Scores (`sfx_lab/iterations/iter-04-vanilla-1_21_11-full/summary_codex_grade.json`):** `pitch = 2.59`, `rhythm = 2.09`, `timbre = 1.91`, `antibuzz = 3.68` (`+0.41` over `iter-03`), `balance = 1.91`, **`overall = 2.09`** (`0/11 PASS`).
   - **Actionable Full-Catalog Tuning Signals Surfaced by `iter-04`:**
     1. **Pass 1 KNN Crowding by 4,076 Non-Musical Foley/Mob Waves:** At 4,076 waves, top-64 pitch-invariant KNN lets Foley/mob events (`item.honey_bottle.drink` + `entity.player.attack.sweep` on `chord_cmaj_triad`, `entity.hoglin.step` on `drum_kick`, `entity.generic.death` on `sword_impact`, `entity.cod.flop` on `white_noise_burst`) crowd out cleaner `block.note_block.*` / tuned-instrument candidates. Reserving a Pass 1 tonal/instrument candidate quota (or weighting high-`f0Conf`/low-flatness musical instruments ahead of Foley on tonal targets) directly addresses this.
     2. **Multi-Segment Under-Emission on Dynamic Targets:** `rising_chirp_220_to_880` (`1v`, `-17.9 dB`), `magic_sweep` (`1v`, `-17.7 dB`), `sword_impact` (`1v`, `-6.5 dB`), and `ui_chime_arpeggio` (`2v`, missing the `300 ms` `1568 Hz` G6 note) drop subsequent segments because Pass 1/Pass 2 top-K is flooded by mismatched waves that fail Pass 3's acceptance veto.
     3. **Steady-Tone Over-Stacking in Full Bank vs Descriptor-Only:** Full-bank `steady_440hz_2s` emitted `25` voices (`12` flute + `13` cow_bell at `150 ms` intervals, creating `6.67 Hz` sidebands), whereas descriptor-only on the exact same `4,076`-wave catalog emitted `8` pure `block.note_block.flute` voices (`LSD = 20.92 dB`, `tail = 0.0%`, `corr = 0.7711`, `chroma = 1.0000`), pointing to Pass 3 gain/overshoot calibration between short-decay cowbell vs sustained flute STFT atoms.

### 3.7 Instrument & Combat Corpus and Long-Sequence Benchmark (`baseline-corpus144`)

The 11 clips above were mostly laboratory signals. They are replaced by `SfxFixtureCorpus`: 144 clips synthesized in code, 72 instruments (keys, plucked, bowed, winds, brass, mallets, drums) and 72 RPG combat sounds (blades, blunt, ranged, magic, creatures, status). Scores from `iter-01` to `iter-04` use the old clips and cannot be compared with anything below.

- **Soundtrack:** `SfxSoundtrack` renders a 40-second, 500-note loop from `core/src/test/resources/sfx/dungeon_loop.csv`. The default `max-duration-millis` (30 s) silently cuts longer audio, so this run raises it.
- **Coverage:** share of audible 50 ms source ticks whose rendered level is no more than 12 dB below the source. It makes dropped notes visible, which spectral averages hide.
- **Output:** tests write to `core/target/sfx-dictionary/`. `-Deidos.sfx.iteration=<name>` writes to `sfx_lab/iterations/<name>-<run>/` instead, enables the real-bank corpus run (minutes), and refuses a folder that already holds grades:
  `mvn -B -o "-Dcook.skip=true" -pl core test "-Dtest=RealVanillaDictionaryValidationTest" "-Deidos.sfx.iteration=<name>"`

Baseline against the real `1.21.11` bank, before any tuning:

| Set | Full: coverage / LSD / chroma | Descriptor-only: coverage / LSD / chroma |
|---|---:|---:|
| Instruments (72 clips + soundtrack) | `0.91 / 18.3 dB / 0.913` | `0.81 / 20.7 dB / 0.853` |
| Combat (72) | `0.86 / 17.4 dB / 0.899` | `0.81 / 18.4 dB / 0.857` |
| Soundtrack alone | `0.95 / 13.2 dB / 0.914` | `0.92 / 14.3 dB / 0.890` |

What it shows:
1. **Descriptor-only mode drops plain high sustained tones entirely:** `flute_g5`, `ocarina_a5` and `oboe_a4` compile to zero voices.
2. **Percussive and metallic hits are the weakest full-bank clips:** `snare_rimshot` (`0.20`), `skeleton_rattle` (`0.31`), `snare_acoustic` (`0.33`), `bone_crack` (`0.33`) and `sword_clash` (`0.41`). Both snares were built from spit and drip sounds instead of the snare note block.
3. **Pitched instruments mostly do reach note blocks:** 52 of 58 clips use at least one, so a tonal quota alone would not address the weakest results.
4. **Long audio costs more per second:** full-bank compilation took about `750 ms` per second of short clips but `1,650–1,720 ms` per second of soundtrack, in two runs on a busy machine (descriptor-only: about `55` and `70 ms`). Re-measure on an idle machine before optimizing.
