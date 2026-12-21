# Sound-vector matching: implementation spec

Status: offline prototypes only, no engine code has changed. Four blind listening rounds are done. The candidates are now good enough to build on. Choosing the right one automatically is not solved, and held instrument notes still fail. Background and baseline numbers are in [SFX_SYNTHESIS_ROADMAP.md](SFX_SYNTHESIS_ROADMAP.md) section 3.7.

## 1. Problem

`DictionarySfxCompiler` often misses a vanilla sound that is close to the target and layers several distant ones instead. The layers look plausible on a spectrogram and sound like unrelated little noises.

| Cause | Where | Evidence |
|---|---|---|
| The shortlist compares a 120 ms slice of the target with a summary of each whole vanilla sound | `DictionarySfxCompiler` Pass 1, `pitchInvariantDistance` | 240 pitch-shifted vanilla sounds compiled with the original still in the bank: the engine uses the original 40% of the time |
| An extra voice has no fixed cost. It only has to pass the conflict, pollution and minimum-gain checks | Pass 3 objective (`netGain`) | Corpus clips average 12 (combat) and 16 (instrument) voices |
| The final choice sees band power in 50 ms ticks only | `computeTickBandPower` | Pass 3 discards the order of events inside a tick |

## 2. Listening results

**Judge.** Codex (`gpt-6.3-astra`) listened to the WAV files through its audio input. Labels were shuffled and contained no sound names. A scan of the logs found no file opened outside the case folders. All clips were level-matched. Scores run from 0 to 5.

| Method | What it does |
|---|---|
| Engine | Current compiler |
| First prototype | Closest sound by the first distance (section 3), plus up to two layers |
| Metric pick | New candidates (section 4), first choice of the new distance |
| Ear pick | The same candidates, at most six per clip. The judge picks one in one session, and a fresh session scores it blind against the other methods |

**Rounds 1 and 2, 13 clips:** engine 1.34, first prototype 2.33.

**Rounds 3 and 4.** The engine was not judged again. Each clip was scored in two shuffled passes.

| Clips | First prototype | Metric pick | Ear pick |
|---|---:|---:|---:|
| 18 clips not used for tuning | 1.58 | 2.28 | **3.10** |
| of these, usable in both passes | 2 | 3 | 8 |
| All 28 clips, latest round each | 1.57 | 2.17 | 3.06 |

On the 18 untouched clips the ear pick beat the first prototype by 1.51 (95% interval 0.90 to 2.10; better on 15, worse on 3). The metric pick beat it by 0.69 (0.03 to 1.35; better on 11, worse on 4).

| Type, all 28 clips | Clips | First prototype | Metric pick | Ear pick | Usable (ear pick) |
|---|---:|---:|---:|---:|---:|
| Pitched and struck (bell, coin, marimba, sword clash) | 5 | 2.00 | 2.30 | 3.90 | 4 |
| Noisy (hits, swings, hi-hats, breath) | 13 | 2.02 | 2.25 | 3.17 | 5 |
| Pitched and held or moving (violin, trumpet, charge-up) | 10 | 0.78 | 2.00 | 2.50 | 1 |

**Limits.** One model judged, not people and not in game. The judge that picked is the same model that scored, so the ear-pick score partly measures agreement with itself. Level matching hides loudness problems. The first prototype scored only 1.58 on new clips against 2.33 on its own tuning clips, so small-sample averages move a lot.

## 3. What went wrong

1. **The first distance counted differences nobody can hear.** It worked in dB with a floor at -50. For most picks, 30 to 60% of the cost came from cells that are inaudible in both sounds. `block.bell.use` ranked 599th for the bell-like `sword_clash`. Inside a single clip its agreement with the ear was 0.11 (rank correlation), close to nothing. The earlier figure of -0.78 compared easy clips with hard ones and said little about choosing a sound.
2. **One sound cannot cover a clip with several hits, a held note or a glide.** Such clips need one source triggered several times, with its pitch following the target.
3. **Many pitched targets are stacks of overtones.** The `sword_clash` reference has about seven. A note-block bell is nearly a single tone.
4. **Unrelated layers are heard as separate events. Layers from the same clean family fuse** when they start together and move together. Stacked note blocks took `sword_clash` from 0.5 to 4.5 and `sword_hit_armor` from 2.5 to 4.25.
5. **The metric does not hear repeated triggering.** Retriggering every 100 to 400 ms turns one strike into an alarm bell and a held note into a flutter. This is the main complaint on every held instrument.
6. **The metric does not hear texture or source.** It prefers crunchy debris to smooth air for a sword swing, and a shulker box for a grunt.

**Rejected:** blocking creature voices (mean fell from 2.04 to 1.25, vanilla often has nothing better), and tuning the metric further on these ratings. Ten clips with about ten attempts each are too few: adding flutter, overhang and voice terms did not improve agreement on held-out clips (0.36 without them, 0.25 with all).

## 4. Candidates

Reference implementation: `p3.py`, `stack.py`, `rules.py` and `gen3.py` in `sfx_lab/consultations/listening-02/scripts/` (local, not in git).

1. **Describe the target.** Struck means the level peaks in the first 25% of the sound, is at least 4.5 dB down halfway through the decay, and rises less than 4 dB in total after the peak. Tonal means a peaky quarter-tone spectrum (tonality of at least 2).
2. **Choose trigger plans** on the 50 ms grid: one trigger, one per detected hit, or one every 100, 200 or 400 ms. **Struck and tonal targets get a single trigger only.** Clips with several triggers get a smoothed pitch path.
3. **Build candidates:**
   - **Single:** one sound, one trigger.
   - **Stream:** one sound on a multi-trigger plan, with gains fitted to the target level curve.
   - **Stack:** up to six clean note-block tones at the target's overtones, sharing every trigger and the pitch path. Tonal targets only. Also try stacks limited to one instrument.
4. **Keep at most six** of different kinds and sources, ranked by the distance below.

### Distance

Canonical 24 kHz mono, 10 ms hop. Power relative to the peak, minus a floor at -45 dB, raised to 0.3 to approximate loudness. Map A has 44 bands at 1/6 octave (512-point window). Map B has 184 quarter-tone bands (2,048-point window, 4,096-point FFT).

| Part | Definition | Weight |
|---|---|---:|
| Envelope | cosine distance of the level curve | 2.0 |
| Pitch | cosine distance of map B | 1.5 |
| Flutter | extra level wobble faster than about 6 Hz | 0.8 |
| Time and bands | cosine distance of map A | 0.7 |
| Overhang | log ratio of effective lengths | 0.6 |
| Extra onsets | number of added attacks | 0.5 |
| Tonality | log ratio of tonality | 0.4 |
| Attack | cosine distance of the first 100 ms of map A | 0.3 |
| Spectrum | cosine distance of the summed map B | 0.3 |
| Creature voice | fixed cost | 0.15 |

The weights were set by judgement after seeing the round 2 ratings. Treat the distance as a **shortlist filter, not a judge**. Over 32 shortlists, its first choice scored 2.38, a random entry 1.91 and the best entry 3.20. It put the best entry first in 9 of 32.

The compact table tested earlier (32 components, 13 pitches, 1.7 MB) used the first distance. Its size and recall figures do not carry over and must be measured again.

## 5. Choosing between candidates

This is the largest remaining loss: 0.8 points on the untouched clips. Two ways forward:

1. **Choose by ear when the sound is authored (recommended first).** Produce the candidates, let a person or an audio model pick, and store the choice with the sound. This is what the ear-pick column measures. It needs a tool that exports previews and a way to pin a choice.
2. **A better automatic judge.** Needs many more ratings, including from people, before any weight is fitted. Until then the metric pick is the automatic fallback.

## 6. Open problems

1. **Held instrument notes.** No method tried so far makes violin, trumpet, clarinet or bassoon usable (1.5 to 2.5). Every repeated note-block trigger has its own attack. Still untested: sources with long steady sections, crossfaded overlaps, and slower triggers hidden by staggering two voices. If none works, document held notes as unsupported or recommend a resource pack.
2. **Glides.** Switching instruments along a long glide is heard as a scale. A noisy creature source was smoother but rattles.
3. **Loudness.** Client gain stops at 1.0. In rounds 1 and 2 the chosen sounds were 5.7 to 11.5 dB quieter than the source on 8 of 13 clips. All listening was level-matched, so this is unresolved.
4. **The test clips.** The judge hears many references as something else: `violin_sustain_a4` as a brass horn, `hurt_grunt` as a punch, `slime_squish` as a laser, `bone_crack` as a water drop. Tuning against them optimizes the wrong sounds.
5. **Compile time.** Building the candidates took 2 to 55 seconds per clip in the Python prototype, with two processes running. Not measured in Java.
6. **Controls.** The true-source controls of rounds 1 and 2 were half a semitone off the reference. Fix this before reusing them.
7. **Recipe clipping and discarded stack envelopes.** Summing overlapping triggers without a headroom guard clipped 6 of 120 renders (including `revive` stacks), and converting layered stacks without per-trigger fitted gains re-stamped every layer at every tick. The offline `gen5` prototype enforces uniform peak-safe scaling (`headroom=0.90`, floored to 4-decimal export precision) with zero clipping, preserves fitted temporal gains (keeping secondary layers at tick 0 on held plans), and validates `<= 36` triggers, `<= 6` per tick, and `<= 64` live voices.
8. **Texture, motion, and quiet-span repeat scoring.** Name-hinted air retrieval previously bypassed texture filters and leaked `wind_charge.wind_burst` into `slime_squish`. Adding descriptor-gated 3-branch retrieval (spectral, material, natural pitch slide), attack/body/release 4–10 kHz energy-fraction mismatch (without `hf_crest_excess`, which dulls metallic hits), stabilized conditional roughness, octave-folded confidence-gated motion, and level-invariant unmatched strike mass `U` (against a reference sustain mask with dropout protection) lifted frozen-120 reranking from `59.7` to `61.4` (`sword_swing_heavy` `45` to `84`, `bow_draw` `48` to `58`, zero regression on all five sharp controls) and passed all 20 offline checks with `0` clipped samples and `0` illegal triggers. In the [fresh listening comparison](SFX_GEN5_LISTENING.md), the default rose from 59.7 to 62.1 while the best of six fell from 74.15 to 70.70. Dragon breath still has audible restarts at U = 0.00.

## 7. Code changes

| Change | Location |
|---|---|
| Loudness maps and distance (section 4), sequential `double` math so the cooker and the server agree | new, `effects.sfx.dictionary` |
| Target description, trigger plans and candidate building in their own classes. `DictionarySfxCompiler` is already 1,552 lines | new, called from `DictionarySfxCompiler.compile` |
| Candidate export and a pinned choice per sound | new, design needed |
| Optional compact table section in `.esdx`, CRC-checked. `EsdxReader` already skips unknown sections; a missing section means current behaviour | `EsdxFormat`, `EsdxReader`, `EsdxWriter`, `EsdxIndex`, `VersionCookPipeline` |
| Treat an index without the section as out of date; the analyzer version alone would not trigger a recook | `VersionCookPipeline.isOutputUpToDate` |
| Config switch, included in `compilationOptionsHash()` | `SfxConfig` |
| Raise `CompiledSfx.ANALYZER_VERSION`. This is separate from `EsdxFormat.ANALYZER_VERSION` and does not affect cooking | `CompiledSfx` |

Descriptor-only mode cannot decode candidates, so it stays on the current compiler. Cancellation is checked once per tick today; the candidate loops need their own checks.

Unchanged: main-thread rules, seed and leaf selection (`pickBestLeafForPitch`), gameplay-denied sounds and the subtitle penalty.

## 8. Order of work and gates

Stop if a gate fails.

1. **People listen.** Two or three people score the round 3 and 4 clips blind. Gate: they also prefer the ear pick to the first prototype.
2. **Fix the references** that are not recognized by name, preferably with independent recordings licensed for this use.
3. **Port candidates for struck and noisy sounds** with a pinned choice. Gate: same candidates as the prototype on the 28 clips, playable gains, and a listening check in game.
4. **Held notes and glides,** still outside the engine, using the untested ideas in section 6. Gate: at least half of the held instruments are usable in both passes. Otherwise they stay unsupported.
5. **Automatic choice,** once there are ratings for at least 100 clips. Gate: within 0.3 points of the ear pick on clips not used for fitting.
6. **Full corpus and soundtrack,** with compile time measured on an idle machine.
