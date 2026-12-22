# SFX Synthesis Research

Everything learned about making vanilla sounds imitate an audio file: what works, what does not, how it was tested and what to do next. The shipped Java engine is described in [ARCHITECTURE.md, section 7](ARCHITECTURE.md#7-sfx-engine-experimental).

**Status, 2026-12-22.** The Java engine ships as experimental. Better results exist only as Python prototypes in `sfx_lab/` (git-ignored, one machine). Nothing from the prototypes has been ported.

| Part | State | Next |
|---|---|---|
| Java engine | Works, moderate quality on the real catalog | Port the candidate builder (section 3) |
| Six candidates per sound ("Gen 7") | Good previews for short and noisy sounds; the automatic first choice is often not the best | Let the author pick |
| Note composer | Much better on some musical sounds, worse on others | Offer it as an extra preview |
| `revive` | Recipe chosen by a human listener (section 5) | Use it when recipes can be pinned |
| Held notes and glides | Unsolved | Section 7 |

---

## 1. Decisions

1. **A person chooses, the software proposes.** Every automatic ranking tried so far loses clearly to picking by ear. Store the pick with the sound.
2. **A recipe picked by a person is never replaced because of a model score.** The model rates closeness to the reference; the person judges whether it works in a game. For `revive` they disagreed completely.
3. **Always offer an arpeggio variant** for musical sounds.
4. **Do not tune further on the clips already used.** 68 development clips are open. 37 validation and 39 sealed clips have not been listened to and are reserved for one final check of an automatic rule.

## 2. What is wrong with the shipped compiler

`DictionarySfxCompiler` often misses a vanilla sound that is close to the target and layers several distant ones, which sound like unrelated little noises.

| Cause | Where | Evidence |
|---|---|---|
| It compares a 120 ms slice of the target with a summary of each whole sound | Pass 1, `pitchInvariantDistance` | With the original sound in the bank, it was used only 40% of the time (240 pitch-shifted sounds) |
| An extra voice has no fixed cost | Pass 3, `netGain` | 12 voices on average for combat clips, 16 for instruments |
| The final choice sees 50 ms band power only | `computeTickBandPower` | Order of events inside a tick is lost |

Baseline on the 144-clip corpus against the real 1.21.11 catalog (coverage is the share of audible ticks rendered within 12 dB of the source; LSD is spectral distance, lower is better):

| Set | With wave bank: coverage / LSD / chroma | Descriptors only (default) |
|---|---:|---:|
| Instruments (72 clips and the soundtrack) | 0.91 / 18.3 dB / 0.913 | 0.81 / 20.7 dB / 0.853 |
| Combat (72 clips) | 0.86 / 17.4 dB / 0.899 | 0.81 / 18.4 dB / 0.857 |

Descriptor-only mode produces nothing at all for `flute_g5`, `ocarina_a5` and `oboe_a4`. The weakest clips with the bank are percussive and metallic hits (`snare_rimshot` 0.20, `sword_clash` 0.41 coverage). 52 of 58 pitched clips already use a note block, so reserving slots for instruments would not fix the worst results.

## 3. Candidate builder (prototype)

One sound is described, several complete recipes are built, and the best six of different kinds are offered.

1. **Describe the target.** Struck or sustained, tonal or noisy.
2. **Plan triggers** on the 50 ms grid: once, once per detected hit, or repeated every 100, 200 or 400 ms. Struck tonal sounds get a single trigger.
3. **Build** a *single* (one sound once), a *stream* (one sound repeated, gains fitted to the level curve) or a *stack* (up to six clean note-block tones on the target's overtones, moving together).
4. **Rank** by a loudness-weighted distance and keep six from different sources. Limits: 36 triggers, 6 per tick, 64 live voices, output scaled to 0.90 of full scale.

**Distance.** 24 kHz mono, 10 ms hop. Power relative to the peak, floor at -45 dB, raised to 0.3. Map A: 44 bands at 1/6 octave (512-point window). Map B: 184 quarter-tone bands (2,048-point window).

| Part | Weight | Part | Weight |
|---|---:|---|---:|
| Level curve | 2.0 | Added attacks | 0.5 |
| Pitch (map B) | 1.5 | Tonality | 0.4 |
| Flutter above 6 Hz | 0.8 | First 100 ms of map A | 0.3 |
| Time and bands (map A) | 0.7 | Summed spectrum | 0.3 |
| Effective length | 0.6 | Creature voice | 0.15 |

The weights were set by judgement. Treat the distance as a filter for the shortlist, not as a judge: its first choice was the best of the shortlist in only 9 of 32 cases. Later versions added penalties for choppy repeats, dull or splashy texture and wrong pitch motion.

**Progress by blind listening** (0 to 100, 20 clips, default pick). Scores from different sessions cannot be compared, so read each row alone.

| Comparison | Before | After | Won / lost / tied | Best of six |
|---|---:|---:|---|---:|
| Gen 5 against Gen 4 | 59.7 | 62.1 | 3 / 4 / 13 | 74.2 before, 70.7 after |
| Gen 6 against Gen 5 | 44.4 | 44.6 | 5 / 2 / 13 | 63.9 |
| Gen 7 against Gen 6 | 43.5 | 50.2 | 8 / 0 / 12 | 62.8 |

Gen 7 won most on `fireball_cast` (+43), `dragon_breath` (+36) and `sitar_c3` (+20). Its strict pass rule still failed on one point: two identical copies of `hihat_closed` were scored 14 points apart. A repeat of that batch was consistent.

The gap between the default pick and the best of six (about 13 points) is the largest loss left. Decision 1 removes it.

## 4. Note composer (prototype)

Some sounds are short pieces of music. The composer transcribes them into notes and plays those on note blocks.

1. **Gate:** several stable, independent pitches. Fires on 9 of the 68 development clips, all tonal, and misses `boss_intro_sting`.
2. **Transcribe** sustained voices and short upper notes, dropping overtones that start with a chord. `revive` becomes A3 E4 A4 C#5 E5 with A5 C#6 E6 A6 played three times.
3. **Fit gains** by bounded least squares per semitone band, so a launch is paid only for its own pitch.
4. **Play** harp and flute for the voices and bell for the upper notes: at most 64 launches, 6 per tick, 64 live voices.

| Clip | Gen 7 | Composer | Human verdict |
|---|---:|---:|---|
| `revive` | 5–16 | 63–85 | Prefers the arpeggio (section 5) |
| `holy_heal` | 3–5 | 82–86 | Acceptable |
| `trumpet_fanfare` | 8–14 | 55–73 | Acceptable |
| `level_up`, `string_ensemble_am` | 3–12 | 19–29 | Not reviewed |
| `holy_smite` | 65–72 | 39–46 | Acceptable |
| `guitar_strum_g` | 56–71 | 21–37 | Acceptable |

The last three rows were scored with an earlier `pling` recipe; the human heard the final harp and flute one. No measurement separates the clips where the composer wins from those where it loses, so it must not be selected automatically. Fitting `revive` takes about 45 s offline, so a port needs a faster solver.

## 5. Chosen recipe: `revive`

An ascending A-major arpeggio, 18 launches on 50 ms ticks. The model listener rated the arpeggio 19 to 29 for closeness and the human listener preferred it to the sustained version rated 63 to 85. Four notes of the first arpeggio were outside the chord (G#6, B6, A#7, D#7, a transcription error). They now sit on A6, C#7, A7 and E7 with the same timing and gain; the human listener chose this version over the first arpeggio and over one that plays the original's own four-note run three times.

| Tick | Event | Note | Pitch | Gain |
|---:|---|---|---:|---:|
| 0 | `block.note_block.guitar` | A3 | 1.1892 | 0.5860 |
| 3 | `block.note_block.pling` | E4 | 0.8909 | 0.6028 |
| 6 | `block.note_block.pling` | A4 | 1.1892 | 0.6621 |
| 9 | `block.note_block.pling` | C#5 | 1.4983 | 0.7355 |
| 12 | `block.note_block.flute` | A4 | 0.5946 | 0.5407 |
| 12 | `block.note_block.pling` | E5 | 1.7818 | 0.8109 |
| 14 | `block.note_block.flute` | E5 | 0.8909 | 0.5675 |
| 16 | `block.note_block.flute` | A5 | 1.1892 | 0.5929 |
| 17 | `block.note_block.bell` | A5 | 0.5946 | 0.4932 |
| 17 | `block.note_block.bell` | C#6 | 0.7492 | 0.5406 |
| 18 | `block.note_block.bell` | E6 | 0.8909 | 0.6500 |
| 18 | `block.note_block.bell` | A6 | 1.1892 | 0.3949 |
| 18 | `block.note_block.flute` | C#5 | 0.7492 | 0.6134 |
| 19 | `block.note_block.bell` | C#7 | 1.4983 | 0.3964 |
| 20 | `block.note_block.chime` | A7 | 0.8909 | 0.4142 |
| 20 | `block.note_block.flute` | E5 | 0.8909 | 0.6314 |
| 21 | `block.note_block.bell` | A6 | 1.1892 | 0.6140 |
| 23 | `block.note_block.bell` | E7 | 1.7818 | 0.4166 |

## 6. How far to trust the listening scores

The listener was Codex (`gpt-6.3-astra`) hearing level-matched, relabelled files.

- **It cannot judge harmony.** Against an A-major reference it gave the correct chord 99 and a minor chord 99. A chord one semitone too high still got 89.
- **It does hear the audio:** it identified sweeps, beeps and noise in anonymous files.
- **One round proves little.** The same `pling` recipe was rated usable 3 of 3 times, then 0 of 3 after relabelling.
- **Scores depend on the other files in the session.** An unchanged sound scored 84 in one session and 57 in another.
- **Loudness was hidden by level matching.** 8 of the first 13 clips came out 5.7 to 11.5 dB quieter than the source, because client gain stops at 1.0.
- **Nothing has been checked in a real client.** Timing drift of up to 12 ms was simulated, not measured.
- **Some synthetic references are poor.** `violin_sustain_a4` was heard as a horn, `slime_squish` as a laser.

## 7. Tried and rejected

| Idea | Result |
|---|---|
| Layering unrelated sounds to fill the spectrum | Heard as separate events. Tones from one clean family that start and move together do fuse: `sword_clash` rose from 0.5 to 4.5 out of 5 |
| Repeating one sound to hold a note | Alarm-bell or flutter effect; the main complaint on held instruments |
| Long vanilla samples as a chord bed | None of 3,587 samples has a smooth sustained tone. The least rippled are repeated animal calls |
| Playing decaying notes only once | Worse: `holy_heal` 83 to 47, `guitar_strum_g` 34 to 14. The repeats also carry the sustain |
| Banning creature voices | Mean fell from 2.04 to 1.25 out of 5; often nothing better exists |
| Fitting distance weights to the ratings | Too few ratings; no gain on held-out clips |
| Two-hit recipes for `slime_squish` | Scored 32 to 40 against 54 for a single source |
| The composer's own acceptance check as a router | Rejects `trumpet_fanfare`, accepts `guitar_strum_g` |

**Still open:** violin, trumpet, clarinet and bassoon notes, and long glides, where switching instruments is heard as a scale. Untested: crossfading overlapping copies, and hiding slow retriggers by staggering two voices. If those fail, document held notes as unsupported and recommend a resource pack.

## 8. Next work, in order

1. **Pinned recipes.** A way to store a chosen recipe with a sound and have the engine play it, plus an export of the previews to listen to. `revive` is the first user. This needs a design; nothing exists yet.
2. **Port the candidate builder** for struck and noisy sounds into its own classes in `effects.sfx.dictionary`, called from `DictionarySfxCompiler`, which is already 1,552 lines. Check it produces the prototype's candidates, then listen in game.
   - Poll cancellation inside the candidate loops, not only once per tick.
   - Raise `CompiledSfx.ANALYZER_VERSION`, and add new options to `SfxConfig.compilationOptionsHash()`, or old cache entries will be reused.
   - Candidates need decoded audio, so descriptor-only mode stays on the current compiler unless a compact table is added to `.esdx` (`EsdxReader` skips unknown sections). `VersionCookPipeline.isOutputUpToDate` must then treat files without it as stale.
   - Compile time was 2 to 55 s per clip in Python and is unmeasured in Java.
3. **Composer as an extra preview** beside the six when its gate fires, including an arpeggio.
4. **Held notes,** using the untested ideas above. Continue only if at least half of the held instruments become usable.
5. **Automatic choice** only with ratings for at least 100 clips, confirmed once on the reserved clips.

## 9. Reproducing

- **Corpus:** `SfxFixtureCorpus` synthesizes 144 clips in code (72 instruments, 72 combat sounds). `SfxSoundtrack` renders a 40-second loop from `core/src/test/resources/sfx/dungeon_loop.csv`.
- **Run against the real catalog** (takes minutes; needs the cooked files in `sfx_lab/cooked-1.21.11/`; skipped otherwise). It writes to `sfx_lab/iterations/` and refuses a folder that already holds grades:

  ```powershell
  mvn -B -o "-Dcook.skip=true" -pl core test "-Dtest=RealVanillaDictionaryValidationTest" "-Deidos.sfx.iteration=<name>"
  ```
- **Prototypes:** `sfx_lab/consultations/listening-02/workspace/`. Candidate builder `gen7.py` with `metrics7.py` and `retrieval7.py`; composer `composition11.py`, which needs `composition8`, `9`, `10` and `composition9_gate`. Its tests give 35 passes and 2 failures that are expected (stricter on `level_up` and `string_ensemble_am`, higher voice error on four clips).
- **Clip partitions:** `sfx_lab/consultations/listening-03/partitions.json`. Do not open the `val` or `sealed_test` audio.
- **Listening packs:** `sfx_lab/consultations/listening-04` to `-07`. The `revive` recipe and its audio are in `listening-07/final_review/`.
- **Lab diary:** `sfx_lab/HANDOFF_AGY.md`.
- **Older write-ups** with per-clip grades and the early synthetic-bank scores were merged into this file. Read them with `git show 6fa9107:docs/<file>`: `SFX_SYNTHESIS_ROADMAP.md`, `SFX_SOUND_VECTOR_SPEC.md`, `SFX_GEN5_LISTENING.md`, `SFX_GEN6_LISTENING.md`, `SFX_NOTE_COMPOSITION.md`.
