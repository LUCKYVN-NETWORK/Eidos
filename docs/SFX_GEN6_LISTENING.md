# Gen 6 listening review · 2026-12-21

**Same-session blind comparisons vs Gen 5 default yielded 5 wins, 2 losses, and 13 ties (`44.40 → 44.55`, best-of-six `63.85` on a stricter 7-batch scale).** All 20 clips passed legality and peak-safety checks (`0` clipped samples, `0` illegal triggers, `0` over 64 live voices, `0` over 36 triggers, `<= 6` triggers/tick, max peak `0.90`). The main remaining gap is slot-0 selection: strong recovered previews already sit in slots 1–4 scoring `+26` to `+47` points above slot 0.

## Changes evaluated

- **3-mode plateau continuity** (`discrete`, `sustained`, `short`) with a `< 12 dB` plateau guard to remove decay-tail dropout (flipped `neg_drop` within-clip `ρ` from `-0.147` to `+0.083`; zeroed `tom_fill` slot 1 false dropout so `bass/pling/bell` beat `guitar/harp/chime` directly on `rank6`).
- **Multiband chop gate (`X >= 3`)** over `wide`/`mid`/`hi` plateau peaks (blocks choppy burst streams from slots 0–1; `0` false positives across all 120 frozen Gen 5 renders).
- **Tone-gated motion** (`tone >= 1.50`, `voiced_frac >= 0.60`, jump fraction `<= 0.25`) to prevent broadband fire/whoosh noise from triggering false pitch-motion penalties.
- **Ultra-dark low-HF ratio (`< 0.003`)** for genuinely HF-absent bass/low-mid bodies (leaves `slime_squish` and all bright/sharp controls unchanged).
- **Protected gesture role allocation & provenance-preserving dedup** (`transition`, `air`, `glide`, `bend`, `wet` roles exempt from the 2-per-family cap; `tail_trim` excluded from `event_template`; `U >= 2.2` candidates routed to slot 5 exploration instead of hard-dropped).
- **Protected-default parity vs Gen 5 slot 0:** `6/7` exact trigger matches (`crossbow_reload`, `snare_acoustic`, `sword_swing_heavy`, `sword_clash`, `sword_hit_armor`, `hihat_closed`); `hihat_open` shifted from `held2 fade-last1 nether_sprouts.fall` to `held2 nether_sprouts.fall` (`rk6 = 0.52` vs `0.53`).

## Standalone missing-template blind check

Before the full Gen 6 run, three anonymized 6-candidate cases (`REF` + `A..F`, level-matched 24 kHz mono) were scored by ear on Codex (`gpt-6.3-astra`, `medium`; integrity check clean: `listened=true` on all 3 cases, `0` DSP hits, `0` outside-folder refs):

- **`coin_pickup` (medium confidence):** `gen5_transition_nb_bell` (**85**, usable), `gen4_slot3_transition_bell` (**84**, usable), and `gen5_transition8bit_nb_bell` (**73**, usable) beat `gen5_slot1_bell_flute_chime` (**47**, not usable) and `gen5_slot0_flute_chime` (**42**, not usable). Promoted `transition` into protected slot 1.
- **`revive` (high confidence):** `swell_run_3` (**33**) beat `swell_run_4` (**30**), `swell_run_5` (**26**), `body_sparkle_top` (**23**), `gen5_slot1_pling_hits` (**18**), and `gen5_slot0_armadillo` (**8**), but all six were marked not usable because current `amethyst`/`conduit` bodies leave a gap or bubble/rattle. Kept experimental.
- **`slime_squish` (medium confidence):** `gen5_slot0_llama_eat` (**54**, not usable) beat every `dip_pair` (**40**, **34**, **32**), `gen4_best_slot5_shulker_hurt` (**27**), and `gen5_slot3_nb_guitar_rebound` (**12**). Multi-trigger `dip_pair` builders were deprioritized in favor of single-source intrinsic glide retrieval.

## Full 20-clip blind comparison (vs Gen 5)

Seven isolated batches (`batch1`–`batch7`, 10 level-matched WAVs per clip) were evaluated by Codex (`gpt-6.3-astra`, `medium`; integrity check clean: `20/20` `listened=true`, `412` audio references, `0` DSP hits, `0` outside-folder refs). Because the isolated batch evaluator scores strictly in absolute terms (e.g., identical `sword_swing_heavy` scored `57` here vs `84` in the single-session Gen 5 review), compare **within the same blind session** (`G5d` vs `G6d`).

| Metric (20 clips, 0–100) | Gen 5 (same-session blind) | Gen 6 (same-session blind) | Delta |
|---|---:|---:|---:|
| Default (blind A/B/C) | 44.40 | **44.55** | +0.15 |
| Default (slot 0) | — | **44.30** | — |
| Best of six by ear | — | **63.85** | — |
| Blind wins / losses / ties vs G5 default | — | **5 / 2 / 13** | — |

### Next experiments

1. **Promote winning slot 1–3 candidates to slot 0.** `coin_pickup` s1 (`protected_transition`, `nb.bell`) scored **80** vs s0 **41** (`+39`); `dragon_breath` s1 (`protected_glide`, `breeze.slide`, `X=0`) scored **68** vs s0 **21** (`+47`); `fireball_cast` s3 (`best_material`, `panda`) scored **84** vs s0 **43** (`+41`); `sword_swing_light` s1 (`protected_air`, `breeze.idle_air`) scored **78** vs s0 **50** (`+28`); `bow_draw` s3 (`best_material`) scored **57** vs s0 **18** (`+39`); `arcane_charge` s2 (`best_d`, `panda.hurt`) scored **54** vs s0 **26** (`+28`); `shadow_curse` s4 scored **51** vs s0 **23** (`+28`).
2. **Keep `sitar_c3` single-shot.** `sitar_c3` was one of only two blind default losses (`56 → 39`, `-17`) because `held4(cap2) block.bell.use` added an audible second strike compared to the single-trigger bell.
3. **Tighten `dragon_breath` chop screening.** Slot 0 (`held4 sculk_shrieker.break`, `X=2`) accounted for the second blind loss (`29 → 21`, `-8`), while `breeze.slide` (`X=0`) sat in slot 1 at **68**.
4. **Source smoother sustained/gliding material for `revive` and `slime_squish`.** `revive` improved from **10** (s0) to **36** (s1) but still lacks a continuous harmonic swell; `slime_squish` stayed at **43** and still needs a smoother single-source downward bend.

## Grades

Use the local pack under `sfx_lab/consultations/listening-05/audio/`. Blind columns show unblinded `G5d / G5b / G6d`. Gen 6 slot numbers run `0`–`5`.

| Sound | Blind (G5d / G5b / G6d) | G5 d/b | G6 slots 0–5 | Pick | Δ d | Δ b | Listening note |
|---|---|---:|---|---|---:|---:|---|
| `arcane_charge` | 26 / 26 / 26 | 56/56 | 26 / 35 / 54 / 21 / 9 / 6 | 2 | -30 | -2 | All three comparisons sound effectively tied, with excessive metallic flutter and a harsh finish. Slot 2 captures the rising pitch contour best, though its repeated pulses interrupt the smooth sweep. Slots 4 and 5 have conspicuous animal or vocal qualities. |
| `bow_draw` | 18 / 38 / 18 | 44/58 | 18 / 43 / 18 / 57 / 33 / 36 | 3 | -26 | -1 | B preserves more of the low register and timing, but rattles heavily. A and C sound like tied sequences of plucked musical notes. Slot 3 comes closest to the continuous accelerating sound, although it is breathier and less tonal than the reference. |
| `coin_pickup` | 41 / 65 / 41 | 62/68 | 41 / 80 / 41 / 80 / 35 / 17 | 1,3 | -21 | +12 | C captures the bright attack more closely but rings too long. A and B sound tied, with an extra melodic flourish and lingering decay. Slots 1 and 3 sound equally close in pitch movement and duration, with a slightly harder, more percussive attack than the reference. |
| `crossbow_reload` | 52 / 52 / 52 | 77/77 | 52 / 48 / 58 / 3 / 45 / 4 | 2 | -25 | -19 | The three comparisons sound indistinguishable to me. All have a harder, hollow percussion sound and an exaggerated low final note. Slot 2 captures the pitched sequence best, although it rings too brightly and loses some intermediate notes. |
| `dragon_breath` | 29 / 68 / 21 | 60/76 | 21 / 68 / 25 / 43 / 32 / 46 | 1 | -39 | -8 | B and slot 1 come closest to the continuous rising rush. They lack the distinctive low opening growl and have a rougher, longer release. The other attempts introduce obvious repeated impacts or rapid flutter. |
| `fireball_cast` | 37 / 84 / 43 | 61/88 | 43 / 37 / 45 / 84 / 23 / 22 | 3 | -18 | -4 | C and slot 3 reproduce the single sweeping gesture and its timing well, with slightly more low-end weight. A and B have a conspicuous pitched, mechanical rasp. Slot 2 adds a crashing tail, while slots 4 and 5 break into repeated bursts. |
| `hihat_closed` | 86 / 88 / 89 | 93/93 | 89 / 74 / 12 / 79 / 61 / 68 | 0 | -4 | -4 | The three comparisons sound extremely close. Slot 0 best preserves the little pitched attack and tail. Slot 2 introduces a conspicuous noisy splash. |
| `hihat_open` | 68 / 71 / 73 | 88/88 | 69 / 73 / 42 / 57 / 66 / 36 | 1 | -19 | -15 | The comparisons have a heavier, more explosive attack than the reference. Slot 1 retains the smoothest convincing decay. Slot 4 has appealing brightness but audible flutter, while slots 2 and 5 sound particularly fragmented. |
| `marimba_c3` | 31 / 54 / 32 | 53/76 | 31 / 33 / 62 / 9 / 54 / 12 | 2 | -22 | -14 | B comes closest among the comparisons, although it sounds like a plucked string. A and C have a pronounced guitar-like twang. Slot 2 captures the rounded electronic character best despite being too low and dark. Slots 3 and 5 have unrelated vocal or growling qualities. |
| `revive` | 10 / 32 / 10 | 13/43 | 10 / 36 / 32 / 12 / 6 / 15 | 1 | -3 | -7 | Slot 1 approximates the gradual swell but has conspicuous repeated plucks. Slot 2 captures some of the bright ending. B and C sound equally nasal and repetitive. None captures the continuous chord and sparkling finish. |
| `shadow_curse` | 23 / 23 / 23 | 43/43 | 23 / 46 / 32 / 34 / 51 / 5 | 4 | -20 | +8 | The three comparisons sound indistinguishable to me, with repeated coarse bursts interrupting the downward movement. Slot 4 comes closest to the sweeping pitch contour but adds a rough growl and extra tail. Slot 1 has a related resonance but sounds distinctly vocal. |
| `sitar_c3` | 56 / 56 / 39 | 55/55 | 39 / 42 / 35 / 48 / 9 / 7 | 3 | -16 | -7 | A and C sound equally close, although both ring much longer and have a more spacious metallic quality. B adds an obvious second strike. Slot 3 has the closest single attack and resonant body, with excessive ringing. Slots 4 and 5 sound like unrelated noisy impacts. |
| `slime_squish` | 43 / 43 / 43 | 49/49 | 43 / 17 / 24 / 19 / 12 / 32 | 0 | -6 | -6 | The three comparisons sound indistinguishable to me. They capture some of the initial punch but sound rough and crunchy, losing the smooth downward sweep. Slot 0 is closest. The other slots introduce distinct impacts or plucked musical notes. |
| `snare_acoustic` | 55 / 55 / 55 | 78/78 | 55 / 70 / 73 / 62 / 30 / 36 | 2 | -23 | -5 | The comparisons sound tied, with a heavier, more explosive crack than the reference. Slot 2 comes closest to the sustained noisy texture and decay. Slot 1 is slightly too abrupt, while slot 3 cuts off especially quickly. |
| `sword_clash` | 77 / 77 / 77 | 88/88 | 77 / 69 / 15 / 8 / 12 / 18 | 0 | -11 | -11 | The comparisons sound tied. They reproduce the bell character well but have a fuller, more layered resonance and a longer tail. Slot 0 is closest. Slot 1 sounds darker and more clangorous. Slots 2 through 5 introduce conspicuous squealing or vocal-like pitch movement. |
| `sword_hit_armor` | 79 / 79 / 79 | 89/89 | 79 / 85 / 42 / 56 / 69 / 35 | 1 | -10 | -4 | The three comparisons sounded effectively tied, with a longer, more pronounced bell-like tail than the reference. Slot 1 best captured the crisp attack and compact ring. |
| `sword_swing_heavy` | 57 / 57 / 57 | 84/84 | 57 / 24 / 63 / 76 / 19 / 74 | 3 | -27 | -8 | The comparisons sounded tied and considerably rougher than the reference. Slots 3 and 5 captured the pitch movement better, although both exaggerated the whistle. Slot 3 had the closer timing. |
| `sword_swing_light` | 50 / 62 / 50 | 49/68 | 50 / 78 / 22 / 65 / 62 / 40 | 1 | +1 | +10 | A retained more of the sweeping motion. B and C sounded equally clipped and squeaky. Slot 1 came closest to the airy movement and continuous decay, though slightly longer and sharper than the reference. |
| `tom_fill` | 21 / 34 / 34 | 47/72 | 34 / 21 / 16 / 25 / 39 / 29 | 4 | -13 | -33 | A and B sound indistinguishable to me. Both have a heavier plucked quality and miss the rapid succession of rounded pulses. C sounds distinctly string-like. Slot 4 comes closest to the rounded pitch movement, although its notes ring too long. Slots 3 and 5 are too buzzy. |
| `tubular_bell_c4` | 29 / 46 / 29 | 53/65 | 29 / 23 / 46 / 20 / 8 / 24 | 2 | -24 | -19 | B and slot 2 have the closest tonal character, but their plucked attack and short decay lose the sustained softness of the reference. A and C sound alike, with a conspicuous metallic gong resonance. Slot 1 introduces extra notes, slot 4 sounds vocal, and slots 3 and 5 have excessive reverberant tails. |
