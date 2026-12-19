# Sound-vector matching: implementation spec

Status: design backed by small offline tests and revised after a Codex review (verdict: go with changes). No engine code has changed. Background and baseline numbers are in [SFX_SYNTHESIS_ROADMAP.md](SFX_SYNTHESIS_ROADMAP.md) section 3.7.

## 1. Problem

`DictionarySfxCompiler` often misses a vanilla sound that is close to the target and layers several distant ones instead. The layers look plausible on a spectrogram and sound like unrelated little noises.

| Cause | Where | Evidence |
|---|---|---|
| The shortlist compares a 120 ms slice of the target with a summary of each whole vanilla sound | `DictionarySfxCompiler` Pass 1, `pitchInvariantDistance` | 240 pitch-shifted vanilla sounds compiled with the original still in the bank: the engine uses the original 40% of the time. Ranked by Pass 1 distance alone, it lands in the top 64 59% of the time (a proxy: the tonal filters and subtitle adjustment were not applied) |
| An extra voice has no fixed cost. It only has to pass the conflict, pollution and minimum-gain checks | Pass 3 objective (`netGain`) | Corpus clips average 12 (combat) and 16 (instrument) voices |
| The final choice sees band power in 50 ms ticks only | `computeTickBandPower` | Pass 2 compares a 10 ms head envelope, but Pass 3 discards the order of events inside a tick |

## 2. Evidence from small cases

**Judge.** Codex (`gpt-6.3-astra`) listened to the WAV files through its audio input. A spoken test phrase was transcribed correctly first. Labels were shuffled, contained no sound names, and were reshuffled for a second pass. Logs show it opened no file outside the case folders. All clips were level-matched.

**Controls.** In 5 cases the true source sound was one of the candidates. It was rated usable 10 times out of 10 and ranked first 8 times out of 10. Both misses were the same case, a wool fall against a wool break, where all candidates scored 3.5 to 4.5. The true-source candidates were half a semitone off the reference by mistake; fix this before reusing the controls.

**Results, 13 clips** (two clips were judged in both rounds; scores 0 to 5):

| Candidate | Mean overall | Clips rated usable in both passes |
|---|---:|---|
| Current engine | 1.34 | none |
| Anchored: closest sound plus up to two layers | 2.33 | `kick_acoustic`, `hammer_ground_slam`, `arrow_hit_wood` |

- Anchored scored higher on 11 of 13 clips. The engine scored higher on `violin_sustain_a4` and `tom_fill`.
- One sound alone and the anchored version were about equal on the 9 clips of round 1 (2.14 and 2.22). Layers helped the slam and hurt when they added a second recognizable source (`sword_clash`, `hurt_grunt`).
- **Vector distance predicts the listening score:** Spearman -0.78 over vector-chosen candidates, -0.65 including engine renders. The sample is small (45 attempts, 38 distinct renders, 13 clips), and the candidates were chosen by this same distance.

| Vector distance | Attempts | Mean overall | Usable |
|---|---:|---:|---:|
| under 3.5 | 7 | 3.11 | 50% |
| 3.5 to 4.5 | 11 | 2.32 | 0% |
| 4.5 to 7 | 4 | 1.06 | 0% |
| over 7 | 23 | 1.18 | 0% |

**Rejected: blocking creature voices.** Animal voices were the most common complaint, so round 2 blocked 1,191 voice-like sounds. The mean fell from 2.04 to 1.25 over 6 clips. Vanilla often has no better replacement. Do not add a blanket ban.

**The distance cannot choose between the old and new method.** It preferred the anchored render in all 15 comparisons, including the violin and tom fill where the engine sounded better.

**Limits.** One model judged, not people and not in game. Single sounds and layers were picked by the same distance reported above. Level matching hides loudness problems (section 6).

## 3. The vector

Computed from canonical 24 kHz mono. Reference implementation: `vec.py` in `sfx_lab/consultations/listening-01/scripts/` (local, not in git).

1. Trim to 48 samples before the first sample above 3% of peak. Keep at most 440 hops (2.2 s).
2. STFT: 512-point Hann, 120-sample hop (21 ms window, 5 ms hop).
3. 32 triangular mel bands, 60 Hz to 11.5 kHz. An empty band takes the nearest bin.
4. Average power into 12 time pools with hop edges `0 2 4 8 14 22 34 52 80 124 190 290 440`: 10 ms resolution in the attack, 750 ms in the tail. Time past the end of the sound counts as silence.
5. Convert to dB relative to the loudest cell, floor at -50, add 50. Range 0 to 50.
6. Append one roughness value per pool: mean absolute change of broadband level between hops in dB, capped at 12, times 4.

Result: 12 x 32 + 12 = **396 values**. Distance is the RMS difference with each squared error weighted by `sqrt(pool length in hops)`, so a cell in the last pool counts 8.7 times as much as one in the first. The unit is roughly dB, so the thresholds in section 2 apply only to this exact definition.

Pitch changes both speed and spectrum, so each vanilla sound is embedded after real resampling at each pitch step. Shifting one vector is not equivalent.

To test before freezing the definition, one change at a time:

- Uniform and attack-heavy weights. The current weights favour the tail.
- A second, longer FFT for low bands. 512 points gives 47 Hz bins, too coarse for bass and pitch.
- Floors of -35 and -65 dB.
- Removing the roughness values. They measure level changes, which is not the same as perceived roughness.
- Finer late pools. The last one spans 750 ms and hides rhythm.

### Shipping size

Raw storage for 3,587 eligible sounds at 25 pitches is 35 MB. Projection to principal components with 8-bit values, tested on 384 queries (240 shifted vanilla sounds, 144 corpus clips):

| Components x pitches | Size (4,076 sounds) | Closest sound kept in top 64 | Worst rank |
|---|---:|---:|---:|
| 16 x 7 | 0.5 MB | 100% | 27 |
| **32 x 13 (every 2 semitones)** | **1.7 MB** | **100%** | **15** |
| 64 x 25 | 6.5 MB | 100% | not measured |

A control with mismatched queries found the target in the top 64 2% of the time, as chance predicts. Use 32 x 13.

## 4. Algorithm

1. **Split** the source into events at onsets. Keep overlapping decays, and define how onsets snap to the 50 ms playback grid. Untested: every case so far was treated as one event, and `tom_fill` (several hits) is where that failed.
2. **Describe** each event on two separate scales: onset structure (single, multiple, none) and tonality (F0 confidence). A pitched drum or a plucked string is both a hit and tonal, so one hit-or-sustained switch is not enough. Only clear single hits use the new path at first. Everything else stays on the current compiler.
3. **Shortlist** 64 sounds from the compact table.
4. **Refine:** decode the shortlist, embed at pitch offsets -1, -0.5, 0, +0.5 and +1 semitone, and rank by exact distance plus the pitch term below and the playback costs in section 6. The winner is the anchor.
5. **Layer:** subtract the anchor from the target in aligned, absolute linear power, `R = max(0, P_target - g^2 * P_anchor)`, and query the compact table with the remainder. Render anchor plus candidate with gains that the client can play, and embed the real mix. At most two layers.
6. **Report the final distance** as a match-quality hint. Do not use it to choose between the two compilers (section 2).

The prototype for step 5 subtracted peak-normalized power, which is only approximate. Even so, on 22 clips it came close to a brute-force search: the anchor was equally good (mean 6.31 against 6.29), the layered result averaged 5.58 against 5.30, and the worst case was 26% higher.

**Pitch term** (proposed by Codex, constants provisional, untested). When the target F0 confidence is at least 0.6:

`D' = D + 3 * min(1, |1200 * (log2 fC - log2 fT)| / 200)`

`fC` is the candidate F0 after resampling. A candidate without a reliable F0 is charged the full 3. The term is off for unpitched targets. It reuses the F0 and confidence that `WaveDescriptorExtractor` already computes.

**Provisional numbers:** 3.5 as a good match, 7 as a poor one, and the 10% minimum gain per layer come from 13 clips. Only 3 of the 7 attempts under 3.5 were usable in both passes, and `hurt_grunt` sounded worse after its distance improved from 3.04 to 2.57.

## 5. Code changes

| Change | Location |
|---|---|
| `SoundVector`: section 3, sequential `double` math like `WaveDescriptorExtractor`, so the cooker and the server agree | new, `effects.sfx.dictionary` |
| `SoundVectorTable`: mean, basis, scale, signed 8-bit table, top-K search | new, `effects.sfx.dictionary` |
| Optional `SVEC` section in `.esdx`, CRC-checked. `EsdxReader` already skips unknown sections, so old servers can read new files; a missing section means current behaviour | `EsdxFormat`, `EsdxReader`, `EsdxWriter`, `EsdxIndex` |
| Fit the projection and write the table after descriptors are extracted | `VersionCookPipeline` |
| Treat an index without the section as out of date; the analyzer version alone would not trigger a recook | `VersionCookPipeline.isOutputUpToDate` |
| Event splitting and steps 2 to 6 in their own class. `DictionarySfxCompiler` is already 1,552 lines | new, called from `DictionarySfxCompiler.compile` |
| Config switch, included in `compilationOptionsHash()` | `SfxConfig` |
| Raise `CompiledSfx.ANALYZER_VERSION`. This is separate from `EsdxFormat.ANALYZER_VERSION` and does not affect cooking | `CompiledSfx` |

Descriptor-only mode cannot decode the shortlist, so it stops after step 3 and has no layers. The compact table alone picks the true closest sound 78% of the time.

Cancellation is currently checked once per tick only. The new candidate loops decode and resample far more per event, so they need their own checks.

Unchanged: main-thread rules, seed and leaf selection (`pickBestLeafForPitch`), gameplay-denied sounds and the subtitle penalty.

## 6. Open problems

1. **Loudness.** Client gain stops at 1.0. At full gain the chosen sounds were 5.7 to 11.5 dB quieter than the source on 8 of 13 clips. Some layer gains also exceeded 1.0 relative to the anchor, which forces the anchor down. Fit playable gains before ranking, and charge for the remaining loudness error, a tail that outlasts the source, and client attenuation.
2. **Pitch.** The distance is weak on clear pitch: it prefers a goat scream to a note block for a sustained violin. The pitch term in section 4 is the proposed fix.
3. **Leading silence.** The vector ignores it but playback does not. Penalize or compensate sounds with a late onset.
4. **The test clips.** The judge heard `sword_clash` as a bell, `violin_sustain_a4` as a brass horn, `arrow_hit_wood` as an electronic boop, `bow_draw` as a creature or motor, `tom_fill` as electronic bloops and `shadow_curse` as a moo. Tuning against these references would optimize the wrong sounds.
5. **Compile time** has not been measured. Refinement costs about 320 resample-and-embed operations per event before layering.

## 7. Order of work and gates

**Main measure: recognition.** The listener names each render before hearing the reference. Similarity to the reference is a second, separate score. Use the blind method of section 2 with corrected controls, report uncertainty per clip, and include people as well as Codex before judging the final result. Stop if a gate fails.

1. **Fix the references.** Have the listener name every corpus reference without seeing its name. Replace the ones it cannot recognize, preferably with independent recordings that are licensed for this use.
2. **Small pitch and gain test, still outside the engine.** Compare engine, single sound, gain-limited layers and pitch-aware selection on violin A4, flute A4, bass A2, a pitched tom, the slam and the sword. Include distractors off by 50 cents, 200 cents and an octave. Gate: pitched clips improve and hits do not get worse.
3. **Freeze the vector** after the variants in section 3, then port it to Java. Gate: within 0.1 distance of the reference implementation on the 144 clips, and identical bytes on repeat runs.
4. **Anchor only, clear single hits only.** Gate: the 240 known-sound test uses the right sound at least 90% of the time (now 40%), and 12 clips not used so far are recognized more often than with the engine.
5. **Layers.** Gate: recognition improves over the anchor alone, and no clip scores more than 0.5 lower.
6. **Event splitting and pitched events.** Gate: `tom_fill`, `snare_roll` and the sustained instruments beat the engine.
7. **Full corpus and soundtrack,** with compile time measured on an idle machine, then a listening check in game.
