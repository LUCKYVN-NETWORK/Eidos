# Gen 5 listening review · 2026-12-21

**The default gained 2.4 points, but the best available preview lost 3.45 points on average.** Keep the heavy swing and crossbow improvements. Revisit sustained sounds and candidate selection before porting.

| Mean fidelity out of 100 | Gen 4 | Gen 5 |
|---|---:|---:|
| Default | 59.7 | 62.1 |
| Best of six by ear | 74.15 | 70.70 |
| Defaults scoring at least 80 | 4/20 | 5/20 |

One model listener heard each original followed by A, B and C before opening the key. These were the Gen 4 default, Gen 4 listening pick and Gen 5 default in random order. Prior familiarity with Gen 4 makes some recognizable. The listener then heard all six Gen 5 previews with labels visible. Grades reflect resemblance to the original, including material, pitch movement, timing and decay. Small differences are subjective. Actual gain is excluded. The 120 Gen 5 actual-gain candidates peaked at 29,489 in absolute 16-bit PCM units.

Default comparisons yielded 3 wins, 4 losses and 13 ties. The frozen Gen 4 reranking experiment is separate from this fresh render comparison. For example, bow draw scored 58 in the frozen rerank and 44 in the new default.

## What to change next

1. **Continuity first.** Compare dragon breath slots 0 and 3. Both report U = 0.00, yet slot 0 breaks into separate bursts and slot 3 flows. Check the sustain mask through the rising noise and compare repeated attack patterns inside it. Preserve intentional hits in crossbow reload and tom fill. Revive scores U = 1.00 but the eight-trigger armadillo stream still wins. Inspect why the repeat cost loses to spectral similarity.
2. **Preserve soft pitch movement.** Slime improved from 29 to 49. The llama chewing sound still has a hard edge and lacks the second springy dip. Compare the attack and pitch movement of each impact separately. The guitar rebound in slot 3 gets the gesture across with the wrong material.
3. **Trace missing choices.** Compare the candidate lists before and after deduplication and slot selection. Neither the revive swell-and-run nor the coin transition appears by name in the six reported recipes. Export both separately for listening before adjusting their weights. Keep the old light swing and arcane glide as comparison candidates. Fireball slot 4 and tom slot 1 already outperform the defaults.

## Grades

Use the local pack under `sfx_lab/consultations/listening-04/audio/`. The blind order is REF, A, B, C. Gen 5 slot numbers run from 0 through 5. The pick column gives the closest Gen 5 slot, including ties.

| Sound | Blind A / B / C | G4 default | G4 best | G5 slots 0–5 | Pick | Listening notes |
|---|---|---:|---:|---|---|---|
| arcane_charge | 74 / 56 / 56 | 56 | 74 | 56 / 28 / 40 / 14 / 27 / 42 | 0 | Fizzy climb with a sharp squeal. The smoother Gen 4 glide is missing. |
| bow_draw | 48 / 58 / 44 | 48 | 58 | 44 / 44 / 49 / 48 / 58 / 47 | 4 | New default climbs in plucked steps. Slot 4 builds tension but rattles. |
| coin_pickup | 62 / 62 / 86 | 62 | 86 | 62 / 68 / 65 / 48 / 42 / 26 | 1 | A flute flutter replaces the two clear beeps. Restore the Gen 4 transition for comparison. |
| crossbow_reload | 56 / 77 / 77 | 56 | 77 | 77 / 56 / 54 / 45 / 37 / 23 | 0 | Much closer ticking run, still two low knocks at the end. |
| dragon_breath | 72 / 72 / 60 | 72 | 72 | 60 / 47 / 44 / 76 / 53 / 40 | 3 | Separate bursts interrupt the roar. Slot 3 gives one broad swell with a slightly splashy tail. |
| fireball_cast | 61 / 68 / 88 | 68 | 88 | 61 / 45 / 62 / 17 / 88 / 68 | 4 | Harsh rasp on the default. Slot 4 keeps the clean air rush. |
| hihat_closed | 93 / 93 / 93 | 93 | 93 | 93 / 89 / 68 / 76 / 42 / 46 | 0 | Crisp, short metallic tick. Check level in game. |
| hihat_open | 88 / 88 / 88 | 88 | 88 | 88 / 62 / 75 / 58 / 41 / 49 | 0 | Good sustained hiss. Slightly splashy attack. |
| marimba_c3 | 53 / 76 / 53 | 53 | 76 | 53 / 52 / 76 / 7 / 9 / 10 | 2 | Guitar attack dominates. Slot 2 has the rounded low body. |
| revive | 49 / 13 / 13 | 13 | 49 | 13 / 43 / 12 / 26 / 37 / 12 | 1 | Repeated vocal grunt through the swell. Slot 1 separates the later hits but leaves a gap. |
| shadow_curse | 54 / 43 / 43 | 43 | 54 | 43 / 36 / 36 / 24 / 39 / 22 | 0 | Repeated throaty attacks break the downward bend. |
| sitar_c3 | 55 / 55 / 55 | 55 | 55 | 55 / 44 / 45 / 42 / 11 / 11 | 0 | Gong resonance replaces the nasal string buzz. |
| slime_squish | 55 / 29 / 49 | 29 | 55 | 49 / 34 / 12 / 36 / 39 / 49 | 0, 5 | Wetter than the old blast, still two chews. Neither slides into the small high rebound. |
| snare_acoustic | 78 / 78 / 78 | 78 | 78 | 78 / 63 / 59 / 65 / 67 / 58 | 0 | Snap survives, still more clap than drum. |
| sword_clash | 88 / 88 / 88 | 88 | 88 | 88 / 79 / 21 / 24 / 32 / 26 | 0 | Bright metal attack and a lingering bell tail. |
| sword_hit_armor | 89 / 89 / 89 | 89 | 89 | 89 / 78 / 59 / 64 / 71 / 49 | 0 | Convincing knock with a thinner trailing ping. |
| sword_swing_heavy | 45 / 84 / 84 | 45 | 84 | 84 / 45 / 59 / 80 / 65 / 65 | 0 | Broad continuous swish. The old crack is still audible in slot 1. |
| sword_swing_light | 82 / 58 / 49 | 58 | 82 | 49 / 58 / 16 / 48 / 68 / 33 | 4 | Squeaky hiss loses the fast pitch turn. Slot 4 brings some motion back. |
| tom_fill | 72 / 47 / 47 | 47 | 72 | 47 / 72 / 69 / 39 / 39 / 56 | 1 | Guitar dominates. Slot 1 keeps the rounded descending hits. |
| tubular_bell_c4 | 53 / 65 / 53 | 53 | 65 | 53 / 29 / 41 / 46 / 61 / 65 | 5 | Gong-like default. Slot 5 gets the note color but decays too soon. |
