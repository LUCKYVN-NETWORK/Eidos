# Note-based SFX composition review · 2026-12-22

Some reference sounds are short pieces of music rather than single events. The stream-based engine rebuilds
them from animal calls and cave ambience, because those are the closest long samples in the vanilla bank. This
review covers an offline prototype that transcribes such a sound into notes and plays it with note blocks.

**Result: useful as an opt-in preview, not safe as an automatic choice.** Against the Gen 7 default it is much
better on `revive`, `holy_heal` and `trumpet_fanfare`, and clearly worse on `holy_smite` and `guitar_strum_g`.
Nothing measured offline separates the two groups yet. The Java engine is unchanged.

**Chosen recipe for `revive`: the ascending arpeggio**, picked by a human listener over the sustained version
that the blind listener preferred. See [Human listening](#human-listening).

## How it works

1. **Gate.** Checks for several stable, independent pitches. On the 68 development clips it fires on 9, all
   tonal, and misses one (`boss_intro_sting`).
2. **Transcription.** Recovers sustained voices with their start and end, plus short upper notes. Overtones that
   start with a chord are removed. `revive` comes out as A3 E4 A4 C#5 E5 with A5 C#6 E6 A6 played three times.
3. **Gain fit.** A bounded least-squares fit per semitone band and time frame, so each launch is paid only for
   its own pitch. The earlier three-band fit let one wrong bell reach full gain and scaled everything else down.
4. **Playback.** Harp and flute for the voices, bell for the upper notes, at most 64 launches, 6 per tick and
   64 live voices. The engine itself has no cap on total launches.

## Blind listening

Codex (`gpt-6.3-astra`, `medium`) scored level-matched files from 0 to 100 in isolated sessions. Scores move with
the surrounding files, so compare within a row.

| Clip | Gen 7 default | Note-based | Note-based rated usable |
|---|---|---|---:|
| `revive` | 6 / 6 / 5 / 9 / 16 / 12 | 68 / 76 / 63 / 85 / 77 / 78 / 82 / 70 / 83 | 7 of 9 |
| `holy_heal` | 3 / 3 / 4 / 5 / 5 / 4 | 84 / 86 / 84 / 83 / 83 / 82 | all |
| `trumpet_fanfare` | 12 / 14 / 13 / 12 / 12 / 8 | 73 / 72 / 67 / 60 / 55 / 61 | 2 of 6 |
| `string_ensemble_am` | 7 / 12 / 9 | 19 / 20 / 27 | none |
| `level_up` | 10 / 5 / 3 | 24 / 28 / 29 | none |
| `holy_smite` | 65 / 65 / 72 / 69 / 71 / 66 | 39 / 44 / 43 / 46 / 43 / 43 | none |
| `guitar_strum_g` | 56 / 57 / 56 / 69 / 65 / 71 | 22 / 21 / 24 / 34 / 32 / 37 | none |

The last four rows were heard with `pling` on the low voices at 48 launches. The final harp and flute recipe
differs slightly there and was not heard on those clips. The first three rows are the final recipes.

The routing rule written down before the first seven-clip comparison was not met: composition had to beat Gen 7
on two of `holy_heal`, `holy_smite` and `guitar_strum_g` without losing on any of them.

## Human listening

`revive`: the arpeggio wins and is kept as the recipe. The blind listener had ranked it below every other
note-based version (19 to 29, against 63 to 85 for the sustained one), because it was asked for closeness to the
reference. Closeness is therefore not enough to pick a default: an author may prefer a clear musical gesture.
`holy_heal`, `trumpet_fanfare`, `holy_smite` and `guitar_strum_g` were all judged acceptable, the last two
in the final harp and flute recipe. Gen 7 still scored higher in the blind sessions on those two.

The recipe is 18 launches on 50 ms ticks:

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

The first arpeggio had four sparkle notes outside the chord (G#6, B6, A#7, D#7), left over from a transcription
error. They now sit on the nearest suitable chord notes (A6, C#7, A7, E7) with the same timing and gain. The human
listener compared both versions and chose this one.

## How far to trust the scores

- **The listener cannot judge harmony.** Given an A-major reference it scored the exact chord 99 and the minor
  chord 99, and ranked the minor chord first in two of three sessions. A chord one semitone too high still got 89.
  Scores can reflect attack, envelope and timbre, but not wrong notes. This applies to earlier reviews by the
  same model as well.
- **It does hear the audio.** It identified sweeps, beeps and noise in anonymous files, but missed a 40 ms click
  at the end of a silent one.
- **Single rounds mislead.** `pling` at 48 launches was rated usable 3 of 3 times in one round and 0 of 3 in a
  relabelled repeat.
- **Hidden duplicates always tie,** and the listener says it recognises them, so they say nothing about noise.
- All of these clips were used while building the prototype. The held-out clips have not been listened to.

## Tried and rejected

- **Longer vanilla samples for the chord.** None of the 3,587 samples gives a smooth sustained tone. The ones
  with the lowest measured ripple are repeated cat, ocelot and sniffer calls.
- **Playing decaying notes once.** Expected to remove audible echoes, but it scored worse: `holy_heal` 83 to 47,
  `holy_smite` 43 to 32, `guitar_strum_g` 34 to 14. A note-block sample lasts about half a second and the notes
  ring for about 1.5 s, so the repeats also carry the sustain. The rule is kept as an option, off by default.
- **The current acceptance check as a router.** It rejects `trumpet_fanfare` and accepts `guitar_strum_g`, the
  opposite of what was heard.

## Known limits

- Two development checks fail on purpose: the final recipe is no longer accepted on `level_up` and
  `string_ensemble_am`, and voice error is higher than the `pling` recipe on four clips.
- The survey and the ripple figures assume launches drift by up to 12 ms. This was simulated, not measured in a
  client.
- Fitting `revive` takes about 45 s offline. A compiler port would need a faster solver.

## Next

1. Offer the composition as an extra preview beside the existing six when the gate fires, chosen by the author.
   Include an arpeggio variant.
2. Before any automatic choice, find a routing rule on development clips and confirm it once on held-out clips.
