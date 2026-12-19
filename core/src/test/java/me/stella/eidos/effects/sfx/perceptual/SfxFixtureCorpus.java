package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.codec.PcmAudio;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static me.stella.eidos.effects.sfx.perceptual.FixtureSynth.hit;
import static me.stella.eidos.effects.sfx.perceptual.FixtureSynth.hold;
import static me.stella.eidos.effects.sfx.perceptual.FixtureSynth.midiHz;
import static me.stella.eidos.effects.sfx.perceptual.FixtureSynth.swell;

/**
 * Evaluation corpus for the SFX compiler: 72 musical-instrument clips and 72 RPG combat clips, synthesized
 * offline so no recorded or licensed audio is involved.
 */
final class SfxFixtureCorpus {

    enum Group { INSTRUMENT, COMBAT }

    /**
     * One evaluation clip.
     *
     * @param notesHz fundamentals a listener should hear, empty when the clip has no definite pitch
     */
    record Clip(String name, Group group, String family, double[] notesHz, PcmAudio audio) {

        boolean pitched() {
            return notesHz.length > 0;
        }

        double seconds() {
            return audio.samples().length / (double) audio.sampleRate();
        }
    }

    static final double[] BOWED = {1.0, 0.62, 0.48, 0.36, 0.30, 0.20, 0.15, 0.10, 0.07};
    static final double[] BRASS = {0.8, 1.0, 0.85, 0.65, 0.48, 0.34, 0.22, 0.14, 0.08};
    static final double[] FLUTE = {1.0, 0.32, 0.12, 0.04};
    private static final double[] CLARINET = {1.0, 0.05, 0.62, 0.05, 0.36, 0.04, 0.20, 0.03, 0.10};
    private static final double[] OBOE = {0.55, 0.90, 1.0, 0.65, 0.45, 0.32, 0.20, 0.12};
    private static final double[] ORGAN = {1.0, 0.75, 0.30, 0.50, 0.0, 0.18, 0.0, 0.24};
    private static final double[] PIANO = {1.0, 0.55, 0.36, 0.24, 0.16, 0.11, 0.07, 0.04};
    private static final double[] FUZZ = {1.0, 0.7, 0.85, 0.5, 0.6, 0.35, 0.42, 0.25, 0.3, 0.18, 0.2};
    private static final double[] PURE = {1.0};
    private static final double[] SPARKLE = {1.0, 0.0, 0.28, 0.0, 0.12};

    private static volatile List<Clip> cached;

    private final List<Clip> clips = new ArrayList<>();

    private SfxFixtureCorpus() {
    }

    /** All clips in a stable order; audio is synthesized once per JVM and must not be modified. */
    static List<Clip> clips() {
        List<Clip> local = cached;
        if (local == null) {
            local = synthesize();
            cached = local;
        }
        return local;
    }

    /** Builds the corpus afresh, bypassing the shared copy. */
    static List<Clip> synthesize() {
        SfxFixtureCorpus c = new SfxFixtureCorpus();
        c.keys();
        c.plucked();
        c.bowed();
        c.winds();
        c.brass();
        c.mallets();
        c.drums();
        c.blades();
        c.blunt();
        c.ranged();
        c.magic();
        c.creatures();
        c.status();
        return List.copyOf(c.clips);
    }

    static Map<String, List<Clip>> byFamily() {
        Map<String, List<Clip>> families = new LinkedHashMap<>();
        for (Clip clip : clips()) {
            families.computeIfAbsent(clip.family(), k -> new ArrayList<>()).add(clip);
        }
        return families;
    }

    private void instrument(String family, String name, double seconds, int[] notes, Consumer<FixtureSynth> score) {
        add(Group.INSTRUMENT, family, name, seconds, notes, score);
    }

    private void combat(String family, String name, double seconds, int[] notes, Consumer<FixtureSynth> score) {
        add(Group.COMBAT, family, name, seconds, notes, score);
    }

    private void add(Group group, String family, String name, double seconds, int[] notes, Consumer<FixtureSynth> score) {
        double[] hz = new double[notes.length];
        for (int i = 0; i < notes.length; i++) {
            hz[i] = midiHz(notes[i]);
        }
        FixtureSynth synth = new FixtureSynth(name, seconds);
        score.accept(synth);
        clips.add(new Clip(name, group, family, hz, synth.render()));
    }

    private static int[] midi(int... notes) {
        return notes;
    }

    // ---------------------------------------------------------------- instrument building blocks

    private static void piano(FixtureSynth s, double start, int midi, double amp) {
        double f = midiHz(midi);
        double ring = Math.min(1.6d, 1.1d * Math.pow(261.63d / f, 0.6d));
        s.struck(start, f, amp, 0.002d, ring, 0.45d, 0.00035d, PIANO)
                .noise(start, 0.03d, 1800d, 900d, 0.8d, amp * 0.25d, hit(0.0008d, 0.006d));
    }

    static void bow(FixtureSynth s, double start, int midi, double length, double amp, double attack, double vibrato) {
        double f = midiHz(midi);
        s.voiced(start, length, f, f, amp, hold(attack, length, 0.10d), 5.6d, vibrato, BOWED)
                .noise(start, length, 2600d, 2600d, 0.7d, amp * 0.05d, hold(attack, length, 0.10d));
    }

    static void blow(FixtureSynth s, double start, int midi, double length, double amp, double breath, double... partials) {
        double f = midiHz(midi);
        s.voiced(start, length, f, f, amp, hold(0.035d, length, 0.07d), 5.0d, 9.0d, partials)
                .noise(start, length, f * 2.0d, f * 2.0d, 1.5d, amp * breath, hold(0.015d, length, 0.06d));
    }

    static void brassNote(FixtureSynth s, double start, int midi, double length, double amp) {
        double f = midiHz(midi);
        s.voiced(start, 0.04d, f * 0.985d, f, amp, hold(0.03d, length, 0.06d), 5.2d, 6.0d, BRASS)
                .glide(start, 1.0d, f, f, amp * 0.5d, hit(0.02d, 0.09d), 0.0, 0.3, 0.6, 0.8, 0.8, 0.6, 0.4);
    }

    static void snareHit(FixtureSynth s, double start, double amp) {
        s.drum(start, 185d, 60d, 0.012d, amp * 0.55d, 0.07d)
                .hiss(start, amp * 0.55d, true, hit(0.0008d, 0.085d))
                .noise(start, 0.25d, 3200d, 2400d, 0.6d, amp * 0.5d, hit(0.0008d, 0.06d));
    }

    static void taiko(FixtureSynth s, double start, double amp) {
        s.drum(start, 68d, 45d, 0.04d, amp, 0.30d)
                .drum(start, 124d, 40d, 0.03d, amp * 0.4d, 0.14d)
                .noise(start, 0.08d, 1100d, 500d, 0.8d, amp * 0.6d, hit(0.0008d, 0.018d));
    }

    // ---------------------------------------------------------------- instruments

    private void keys() {
        instrument("keys", "piano_low_c2", 1.6d, midi(36), s -> piano(s, 0d, 36, 1d));
        instrument("keys", "piano_c4", 1.4d, midi(60), s -> piano(s, 0d, 60, 1d));
        instrument("keys", "piano_high_c6", 0.9d, midi(84), s -> piano(s, 0d, 84, 1d));
        instrument("keys", "piano_cmaj_chord", 1.5d, midi(48, 60, 64, 67), s -> {
            piano(s, 0d, 48, 0.8d);
            piano(s, 0d, 60, 0.6d);
            piano(s, 0d, 64, 0.6d);
            piano(s, 0d, 67, 0.6d);
        });
        instrument("keys", "electric_piano_a3", 1.3d, midi(57), s -> s
                .fm(0d, midiHz(57), 1d, 1.6d, 0.35d, 0.8d, hit(0.002d, 0.7d))
                .fm(0d, midiHz(57), 14d, 0.5d, 0.05d, 0.18d, hit(0.001d, 0.10d)));
        instrument("keys", "organ_sustain_c4", 1.5d, midi(60), s -> s
                .voiced(0d, 1.5d, midiHz(60), midiHz(60), 0.7d, hold(0.02d, 1.5d, 0.08d), 6.5d, 5d, ORGAN));
        instrument("keys", "harpsichord_g4", 1.0d, midi(67), s -> s
                .pluck(0d, midiHz(67), 0.9d, 1.0d, 0.45d)
                .pluck(0.002d, midiHz(79), 0.4d, 1.0d, 0.30d));
        instrument("keys", "celesta_e6", 1.0d, midi(88), s -> s
                .modes(0d, midiHz(88), 1d, 1, 1.0, 0.45, 2.76, 0.18, 0.12, 4.07, 0.10, 0.05));
    }

    private void plucked() {
        instrument("plucked", "nylon_guitar_e3", 1.3d, midi(52), s -> s.pluck(0d, midiHz(52), 1d, 0.30d, 0.9d));
        instrument("plucked", "steel_guitar_a3", 1.4d, midi(57), s -> s.pluck(0d, midiHz(57), 1d, 0.85d, 1.2d));
        instrument("plucked", "guitar_strum_g", 1.6d, midi(43, 47, 50, 55, 59, 67), s -> {
            int[] chord = {43, 47, 50, 55, 59, 67};
            for (int i = 0; i < chord.length; i++) {
                s.pluck(i * 0.014d, midiHz(chord[i]), 0.55d, 0.7d, 1.0d);
            }
        });
        instrument("plucked", "guitar_palm_mute_e2", 0.8d, midi(40), s -> {
            for (int i = 0; i < 4; i++) {
                s.pluck(i * 0.18d, midiHz(40), i % 2 == 0 ? 1d : 0.8d, 0.35d, 0.05d);
            }
        });
        instrument("plucked", "electric_power_chord_e2", 1.4d, midi(40, 47, 52), s -> s
                .pluck(0d, midiHz(40), 0.9d, 0.9d, 2.2d)
                .pluck(0d, midiHz(47), 0.8d, 0.9d, 2.0d)
                .pluck(0d, midiHz(52), 0.7d, 0.9d, 1.8d)
                .drive(5d).darken(4200d));
        instrument("plucked", "finger_bass_e1", 1.2d, midi(28), s -> s
                .pluck(0d, midiHz(28), 1d, 0.22d, 0.8d)
                .tone(0d, midiHz(28), 0.5d, hit(0.004d, 0.5d)));
        instrument("plucked", "slap_bass_a1", 0.9d, midi(33), s -> s
                .pluck(0d, midiHz(33), 1d, 0.95d, 0.5d)
                .noise(0d, 0.05d, 3200d, 2000d, 1.2d, 0.5d, hit(0.0006d, 0.010d))
                .drive(1.6d));
        instrument("plucked", "harp_c5", 1.3d, midi(72), s -> s
                .struck(0d, midiHz(72), 0.9d, 0.002d, 0.7d, 0.9d, 0.0001d, 1.0, 0.32, 0.14, 0.06, 0.03));
        instrument("plucked", "harp_glissando", 1.5d, midi(60, 62, 64, 67, 69, 72, 74, 76, 79, 81, 84), s -> {
            int[] run = {60, 62, 64, 67, 69, 72, 74, 76, 79, 81, 84};
            for (int i = 0; i < run.length; i++) {
                s.struck(i * 0.075d, midiHz(run[i]), 0.6d, 0.002d, 0.45d, 0.9d, 0.0001d, 1.0, 0.32, 0.14, 0.06);
            }
        });
        instrument("plucked", "banjo_d4", 0.8d, midi(62), s -> s
                .pluck(0d, midiHz(62), 1d, 1.0d, 0.20d)
                .noise(0d, 0.06d, 900d, 700d, 2d, 0.35d, hit(0.0008d, 0.014d)));
        instrument("plucked", "lute_arpeggio_dm", 1.5d, midi(50, 57, 62, 65, 69), s -> {
            int[] notes = {50, 57, 62, 65, 69};
            for (int i = 0; i < notes.length; i++) {
                s.pluck(i * 0.17d, midiHz(notes[i]), 0.8d, 0.5d, 0.6d);
            }
        });
        instrument("plucked", "koto_d4", 1.2d, midi(62), s -> s
                .struck(0d, midiHz(62), 0.5d, 0.001d, 0.5d, 0.35d, 0.0004d, 1.0, 0.8, 0.55, 0.45, 0.3, 0.2, 0.12)
                .pluck(0d, midiHz(62), 0.6d, 0.9d, 0.6d));
        instrument("plucked", "sitar_c3", 1.6d, midi(48), s -> s
                .pluck(0d, midiHz(48), 0.9d, 1.0d, 1.1d)
                .glide(0d, 1d, midiHz(48), midiHz(48), 0.16d, hit(0.08d, 0.6d), 0, 0, 0.2, 0.4, 0.7, 1.0, 0.9, 0.8, 0.6, 0.5)
                .drive(1.8d));
        instrument("plucked", "violin_pizzicato_g4", 0.5d, midi(67), s -> s
                .struck(0d, midiHz(67), 1d, 0.0015d, 0.11d, 0.6d, 0.0001d, 1.0, 0.5, 0.35, 0.2, 0.1)
                .noise(0d, 0.05d, 600d, 500d, 2d, 0.25d, hit(0.0008d, 0.012d)));
    }

    private void bowed() {
        instrument("bowed", "violin_sustain_a4", 1.6d, midi(69), s -> bow(s, 0d, 69, 1.6d, 1d, 0.07d, 14d));
        instrument("bowed", "violin_vibrato_e5", 1.5d, midi(76), s -> bow(s, 0d, 76, 1.5d, 1d, 0.06d, 34d));
        instrument("bowed", "viola_c4", 1.5d, midi(60), s -> bow(s, 0d, 60, 1.5d, 1d, 0.09d, 12d));
        instrument("bowed", "cello_c3", 1.7d, midi(48), s -> bow(s, 0d, 48, 1.7d, 1d, 0.11d, 12d));
        instrument("bowed", "cello_staccato_g2", 1.1d, midi(43), s -> {
            for (int i = 0; i < 4; i++) {
                bow(s, i * 0.27d, 43, 0.15d, i == 0 ? 1d : 0.8d, 0.018d, 0d);
            }
        });
        instrument("bowed", "contrabass_e1", 1.6d, midi(28), s -> bow(s, 0d, 28, 1.6d, 1d, 0.14d, 6d));
        instrument("bowed", "string_ensemble_am", 2.2d, midi(45, 57, 60, 64, 69), s -> {
            for (int note : new int[]{45, 57, 60, 64, 69}) {
                for (double detune : new double[]{0.9965d, 1.0d, 1.0035d}) {
                    double f = midiHz(note) * detune;
                    s.voiced(0d, 2.2d, f, f, 0.16d, hold(0.35d, 2.2d, 0.35d), 5.1d, 9d, BOWED);
                }
            }
        });
        instrument("bowed", "tremolo_strings_d4", 1.6d, midi(62, 65), s -> {
            for (int i = 0; i < 20; i++) {
                double level = 0.35d + 0.65d * i / 19d;
                bow(s, i * 0.078d, 62, 0.075d, level * 0.6d, 0.012d, 0d);
                bow(s, i * 0.078d, 65, 0.075d, level * 0.5d, 0.012d, 0d);
            }
        });
    }

    private void winds() {
        instrument("winds", "flute_g5", 1.3d, midi(79), s -> blow(s, 0d, 79, 1.3d, 1d, 0.10d, FLUTE));
        instrument("winds", "flute_trill_d5", 1.2d, midi(74, 76), s -> {
            for (int i = 0; i < 12; i++) {
                blow(s, i * 0.095d, i % 2 == 0 ? 74 : 76, 0.12d, 0.9d, 0.06d, FLUTE);
            }
        });
        instrument("winds", "recorder_c5", 1.1d, midi(72), s -> blow(s, 0d, 72, 1.1d, 1d, 0.05d, 1.0, 0.10, 0.18, 0.03));
        instrument("winds", "pan_flute_e5", 1.2d, midi(76), s -> blow(s, 0d, 76, 1.2d, 0.8d, 0.35d, 1.0, 0.06, 0.14));
        instrument("winds", "ocarina_a5", 1.0d, midi(81), s -> blow(s, 0d, 81, 1.0d, 1d, 0.06d, 1.0, 0.04));
        instrument("winds", "clarinet_d4", 1.3d, midi(62), s -> blow(s, 0d, 62, 1.3d, 1d, 0.02d, CLARINET));
        instrument("winds", "oboe_a4", 1.2d, midi(69), s -> blow(s, 0d, 69, 1.2d, 1d, 0.02d, OBOE));
        instrument("winds", "bassoon_c3", 1.3d, midi(48), s -> blow(s, 0d, 48, 1.3d, 1d, 0.02d, 0.5, 0.8, 1.0, 0.7, 0.4, 0.25, 0.15));
        instrument("winds", "bagpipe_drone_a3", 1.8d, midi(45, 57, 64), s -> s
                .voiced(0d, 1.8d, midiHz(45), midiHz(45), 0.35d, hold(0.05d, 1.8d, 0.08d), 5d, 0d, FUZZ)
                .voiced(0d, 1.8d, midiHz(57), midiHz(57), 0.30d, hold(0.05d, 1.8d, 0.08d), 5d, 0d, FUZZ)
                .voiced(0.2d, 1.6d, midiHz(64), midiHz(64), 0.40d, hold(0.03d, 1.6d, 0.08d), 6d, 12d, OBOE));
        instrument("winds", "shakuhachi_d4", 1.5d, midi(62), s -> s
                .noise(0d, 0.12d, 1400d, 700d, 1.2d, 0.6d, hit(0.004d, 0.04d))
                .voiced(0.01d, 0.12d, midiHz(62) * 0.94d, midiHz(62), 0.9d, hold(0.06d, 1.45d, 0.25d), 4.4d, 28d, FLUTE)
                .noise(0d, 1.5d, 1180d, 1180d, 1.5d, 0.16d, hold(0.04d, 1.5d, 0.25d)));
    }

    private void brass() {
        instrument("brass", "trumpet_c5", 1.1d, midi(72), s -> brassNote(s, 0d, 72, 1.1d, 1d));
        instrument("brass", "trumpet_fanfare", 1.5d, midi(67, 72, 76, 79), s -> {
            brassNote(s, 0d, 67, 0.16d, 0.8d);
            brassNote(s, 0.18d, 72, 0.16d, 0.8d);
            brassNote(s, 0.36d, 76, 0.16d, 0.85d);
            brassNote(s, 0.54d, 79, 0.92d, 1d);
        });
        instrument("brass", "french_horn_f3", 1.5d, midi(53), s -> s
                .voiced(0d, 0.06d, midiHz(53) * 0.98d, midiHz(53), 1d, hold(0.07d, 1.5d, 0.12d), 4.8d, 5d,
                        1.0, 0.7, 0.4, 0.2, 0.1, 0.05));
        instrument("brass", "trombone_slide_bb2", 1.2d, midi(46), s -> s
                .glide(0d, 0.45d, midiHz(41), midiHz(46), 1d, hold(0.04d, 1.2d, 0.08d), BRASS));
        instrument("brass", "tuba_f1", 1.2d, midi(29), s -> s
                .voiced(0d, 0.05d, midiHz(29) * 0.97d, midiHz(29), 1d, hold(0.05d, 1.2d, 0.10d), 4.5d, 4d,
                        1.0, 0.9, 0.6, 0.35, 0.2, 0.1));
        instrument("brass", "brass_stab_cm", 0.6d, midi(48, 55, 60, 63), s -> {
            for (int note : new int[]{48, 55, 60, 63}) {
                brassNote(s, 0d, note, 0.28d, 0.5d);
            }
            s.room(0.5d, 0.4d);
        });
        instrument("brass", "war_horn_d2", 2.2d, midi(38), s -> s
                .glide(0d, 0.30d, midiHz(36), midiHz(38), 1d, swell(2.2d, 0.35d), BRASS)
                .glide(0d, 0.30d, midiHz(36) * 1.006d, midiHz(38) * 1.006d, 0.6d, swell(2.2d, 0.40d), BRASS)
                .drive(1.5d).room(0.5d, 0.8d));
        instrument("brass", "muted_trumpet_g4", 1.0d, midi(67), s -> s
                .voiced(0d, 1.0d, midiHz(67), midiHz(67), 1d, hold(0.025d, 1.0d, 0.06d), 5.8d, 14d,
                        0.35, 0.4, 0.6, 0.9, 1.0, 0.9, 0.7, 0.5, 0.3));
    }

    private void mallets() {
        instrument("mallets", "glockenspiel_c7", 1.1d, midi(96), s -> s
                .modes(0d, midiHz(96), 1d, 1, 1.0, 0.55, 2.76, 0.35, 0.18, 5.40, 0.12, 0.06));
        instrument("mallets", "xylophone_c5", 0.5d, midi(72), s -> s
                .modes(0d, midiHz(72), 1d, 1, 1.0, 0.10, 3.0, 0.5, 0.05, 6.1, 0.2, 0.02)
                .noise(0d, 0.03d, 2500d, 2000d, 1d, 0.3d, hit(0.0005d, 0.005d)));
        instrument("mallets", "marimba_c3", 0.8d, midi(48), s -> s
                .modes(0d, midiHz(48), 1d, 1, 1.0, 0.26, 3.93, 0.3, 0.07, 9.5, 0.08, 0.02));
        instrument("mallets", "vibraphone_f4", 1.8d, midi(65), s -> s
                .modes(0d, midiHz(65), 1d, 1, 1.0, 1.2, 4.0, 0.22, 0.35, 10.1, 0.05, 0.08)
                .tremolo(5.5d, 0.45d));
        instrument("mallets", "tubular_bell_c4", 2.2d, midi(60), s -> s
                .modes(0d, midiHz(60), 1d, 1, 0.7, 1.4, 2, 1.0, 1.1, 2.99, 0.7, 0.8,
                        4.17, 0.5, 0.5, 5.43, 0.35, 0.3, 6.8, 0.2, 0.2));
        instrument("mallets", "church_bell_g3", 2.4d, midi(55), s -> s
                .modes(0d, midiHz(55), 1d, 0.5, 0.6, 2.0, 1, 0.9, 1.4, 1.19, 0.7, 1.1, 1.5, 0.35, 0.8,
                        2, 0.8, 0.9, 2.74, 0.35, 0.4, 3.76, 0.25, 0.25)
                .noise(0d, 0.04d, 3000d, 2000d, 1d, 0.3d, hit(0.0005d, 0.008d)));
        instrument("mallets", "music_box_melody", 1.8d, midi(84, 88, 91, 96), s -> {
            int[] tune = {84, 91, 88, 96, 91, 88, 84};
            for (int i = 0; i < tune.length; i++) {
                s.modes(i * 0.2d, midiHz(tune[i]), 0.7d, 1, 1.0, 0.35, 3.0, 0.15, 0.10, 5.1, 0.05, 0.04);
            }
        });
        instrument("mallets", "kalimba_a4", 0.9d, midi(69), s -> s
                .modes(0d, midiHz(69), 1d, 1, 1.0, 0.35, 5.4, 0.25, 0.04, 6.3, 0.12, 0.03)
                .noise(0d, 0.04d, 400d, 300d, 1.5d, 0.25d, hit(0.001d, 0.010d)));
        instrument("mallets", "steel_drum_g4", 1.1d, midi(67), s -> s
                .modes(0d, midiHz(67), 1d, 1, 1.0, 0.45, 2.0, 0.8, 0.32, 3.01, 0.45, 0.2, 4.02, 0.2, 0.12)
                .voiced(0d, 0.05d, midiHz(67) * 1.02d, midiHz(67), 0.4d, hit(0.004d, 0.3d), 7d, 10d, PURE));
        instrument("mallets", "triangle_ding", 1.5d, midi(), s -> s
                .modes(0d, 1650d, 1d, 1, 0.4, 0.9, 2.41, 1.0, 0.8, 3.23, 0.8, 0.6, 4.57, 0.7, 0.5, 5.86, 0.4, 0.3));
    }

    private void drums() {
        instrument("drums", "kick_acoustic", 0.45d, midi(), s -> s
                .drum(0d, 52d, 95d, 0.022d, 1d, 0.11d)
                .noise(0d, 0.03d, 3500d, 2000d, 0.8d, 0.35d, hit(0.0005d, 0.005d)));
        instrument("drums", "kick_deep", 0.9d, midi(), s -> s.drum(0d, 44d, 130d, 0.035d, 1d, 0.32d).drive(1.5d));
        instrument("drums", "snare_acoustic", 0.4d, midi(), s -> snareHit(s, 0d, 1d));
        instrument("drums", "snare_rimshot", 0.3d, midi(), s -> {
            snareHit(s, 0d, 0.7d);
            s.modes(0d, 820d, 0.8d, 1, 1.0, 0.025, 1.72, 0.7, 0.018, 2.9, 0.4, 0.012);
        });
        instrument("drums", "snare_roll", 1.5d, midi(), s -> {
            for (int i = 0; i < 26; i++) {
                snareHit(s, i * 0.052d, i == 25 ? 1d : 0.25d + 0.45d * i / 25d);
            }
        });
        instrument("drums", "tom_fill", 1.1d, midi(), s -> {
            double[] heads = {210d, 210d, 160d, 160d, 115d, 85d};
            for (int i = 0; i < heads.length; i++) {
                s.drum(i * 0.13d, heads[i], heads[i] * 0.5d, 0.02d, 0.9d, i == 5 ? 0.22d : 0.12d)
                        .noise(i * 0.13d, 0.03d, 1800d, 900d, 1d, 0.25d, hit(0.0006d, 0.006d));
            }
        });
        instrument("drums", "hihat_closed", 0.2d, midi(), s -> s
                .hiss(0d, 0.8d, true, hit(0.0006d, 0.022d))
                .noise(0d, 0.2d, 8200d, 8200d, 1.5d, 0.8d, hit(0.0006d, 0.026d)));
        instrument("drums", "hihat_open", 0.8d, midi(), s -> s
                .hiss(0d, 0.7d, true, hit(0.001d, 0.20d))
                .noise(0d, 0.8d, 8000d, 7600d, 1.5d, 0.8d, hit(0.001d, 0.24d)));
        instrument("drums", "crash_cymbal", 2.0d, midi(), s -> s
                .hiss(0d, 0.6d, true, hit(0.002d, 0.50d))
                .noise(0d, 2.0d, 5200d, 4200d, 0.7d, 0.7d, hit(0.003d, 0.65d))
                .modes(0d, 410d, 0.02d, 1, 1.0, 0.7, 2.31, 0.9, 0.8, 4.7, 0.8, 0.9, 7.9, 0.7, 0.9, 11.3, 0.6, 0.7));
        instrument("drums", "timpani_d2", 1.5d, midi(38), s -> s
                .modes(0d, midiHz(38), 1d, 1, 1.0, 0.7, 1.5, 0.55, 0.5, 1.99, 0.35, 0.35, 2.44, 0.2, 0.25)
                .noise(0d, 0.06d, 500d, 250d, 1d, 0.5d, hit(0.001d, 0.015d)));
        instrument("drums", "taiko_hit", 1.2d, midi(), s -> {
            taiko(s, 0d, 1d);
            s.room(0.5d, 0.6d);
        });
        instrument("drums", "bongo_pair", 0.6d, midi(), s -> s
                .drum(0d, 390d, 70d, 0.01d, 0.9d, 0.06d)
                .drum(0.16d, 290d, 60d, 0.01d, 0.9d, 0.08d)
                .drum(0.32d, 390d, 70d, 0.01d, 0.7d, 0.06d));
        instrument("drums", "tambourine_shake", 0.8d, midi(), s -> {
            for (int i = 0; i < 6; i++) {
                s.noise(i * 0.12d, 0.12d, 7800d, 8600d, 2.5d, i % 2 == 0 ? 0.9d : 0.5d, hit(0.006d, 0.035d));
            }
        });
        instrument("drums", "woodblock_pair", 0.4d, midi(), s -> s
                .modes(0d, 980d, 1d, 1, 1.0, 0.035, 2.4, 0.4, 0.015)
                .modes(0.16d, 720d, 1d, 1, 1.0, 0.045, 2.4, 0.4, 0.018));
    }

    // ---------------------------------------------------------------- combat building blocks

    private static void swish(FixtureSynth s, double start, double length, double lowHz, double highHz, double amp) {
        double half = 0.5d * length;
        s.noise(start, half, lowHz, highHz, 2.2d, amp, t -> Math.pow(Math.sin(0.5d * Math.PI * Math.min(1d, t / half)), 2d))
                .noise(start + half, half, highHz, lowHz * 1.3d, 2.2d, amp,
                        t -> Math.pow(Math.cos(0.5d * Math.PI * Math.min(1d, t / half)), 2d));
    }

    private static void clang(FixtureSynth s, double start, double f0, double amp, double ring) {
        s.modes(start, f0, amp * 0.5d, 1, 1.0, ring, 1.47, 0.8, ring * 0.8, 2.09, 0.9, ring * 0.7,
                        2.83, 0.6, ring * 0.5, 4.16, 0.5, ring * 0.35, 5.91, 0.35, ring * 0.2)
                .hiss(start, amp * 0.5d, true, hit(0.0005d, 0.012d));
    }

    private static void thud(FixtureSynth s, double start, double f0, double amp, double decay) {
        s.drum(start, f0, f0 * 0.9d, 0.015d, amp, decay)
                .noise(start, 0.12d, 700d, 250d, 0.8d, amp * 0.7d, hit(0.001d, 0.022d));
    }

    private static void squelch(FixtureSynth s, double start, double amp) {
        s.noise(start, 0.16d, 1900d, 420d, 3d, amp * 0.8d, hit(0.004d, 0.045d))
                .grains(start + 0.01d, 0.10d, 12, 500d, 2200d, 0.006d, 5d, amp * 0.7d, hit(0.002d, 0.06d));
    }

    private static void boom(FixtureSynth s, double start, double amp, double decay) {
        s.drum(start, 38d, 90d, 0.06d, amp, decay)
                .noise(start, decay * 5d, 900d, 120d, 0.6d, amp * 1.1d, hit(0.002d, decay * 0.7d))
                .hiss(start, amp * 0.45d, false, hit(0.001d, 0.05d));
    }

    private static void shimmer(FixtureSynth s, double start, double length, int count, int[] scale, double amp) {
        for (int i = 0; i < count; i++) {
            s.modes(start + length * i / count + s.random(0d, 0.02d), midiHz(scale[i % scale.length]),
                    amp * s.random(0.4d, 1d), 1, 1.0, 0.16, 2.76, 0.25, 0.06);
        }
    }

    // ---------------------------------------------------------------- combat

    private void blades() {
        combat("blades", "sword_swing_light", 0.35d, midi(), s -> swish(s, 0d, 0.30d, 900d, 4200d, 1d));
        combat("blades", "sword_swing_heavy", 0.60d, midi(), s -> {
            swish(s, 0d, 0.55d, 320d, 1900d, 1d);
            swish(s, 0.05d, 0.45d, 150d, 600d, 0.7d);
        });
        combat("blades", "sword_hit_flesh", 0.45d, midi(), s -> {
            swish(s, 0d, 0.12d, 1200d, 4000d, 0.4d);
            squelch(s, 0.07d, 1d);
            thud(s, 0.07d, 95d, 0.8d, 0.07d);
        });
        combat("blades", "sword_hit_armor", 0.80d, midi(), s -> {
            clang(s, 0d, 1150d, 1d, 0.22d);
            thud(s, 0d, 140d, 0.6d, 0.06d);
            s.noise(0.02d, 0.18d, 5200d, 3000d, 1.2d, 0.3d, hit(0.01d, 0.06d));
        });
        combat("blades", "sword_clash", 1.1d, midi(), s -> {
            clang(s, 0d, 1480d, 1d, 0.38d);
            clang(s, 0.004d, 1930d, 0.7d, 0.30d);
        });
        combat("blades", "sword_parry", 0.9d, midi(), s -> {
            clang(s, 0d, 2100d, 1d, 0.20d);
            s.noise(0.03d, 0.35d, 3200d, 7200d, 6d, 0.45d, swell(0.35d, 0.3d));
        });
        combat("blades", "sword_unsheathe", 0.85d, midi(), s -> s
                .noise(0d, 0.40d, 2200d, 7000d, 3d, 0.8d, swell(0.40d, 0.75d))
                .modes(0.36d, 2350d, 0.45d, 1, 1.0, 0.22, 1.52, 0.7, 0.18, 2.31, 0.5, 0.12));
        combat("blades", "sword_sheathe", 0.55d, midi(), s -> {
            s.noise(0d, 0.36d, 6000d, 1800d, 3d, 0.7d, swell(0.36d, 0.3d));
            s.modes(0.37d, 640d, 0.8d, 1, 1.0, 0.03, 2.7, 0.6, 0.02);
            thud(s, 0.37d, 170d, 0.5d, 0.03d);
        });
        combat("blades", "dagger_stab", 0.30d, midi(), s -> {
            s.noise(0d, 0.06d, 3000d, 6500d, 2d, 0.5d, swell(0.06d, 0.7d));
            squelch(s, 0.05d, 1d);
        });
        combat("blades", "greatsword_slam", 1.2d, midi(), s -> {
            swish(s, 0d, 0.28d, 200d, 1400d, 0.6d);
            boom(s, 0.22d, 0.9d, 0.18d);
            clang(s, 0.22d, 620d, 0.7d, 0.30d);
            s.grains(0.26d, 0.6d, 40, 400d, 2600d, 0.008d, 3d, 0.4d, hit(0.01d, 0.22d));
        });
        combat("blades", "axe_chop_wood", 0.45d, midi(), s -> {
            s.modes(0d, 310d, 0.9d, 1, 1.0, 0.05, 2.1, 0.7, 0.03, 3.6, 0.5, 0.02);
            s.grains(0.005d, 0.14d, 24, 1200d, 5000d, 0.004d, 3d, 0.6d, hit(0.001d, 0.05d));
            thud(s, 0d, 110d, 0.8d, 0.05d);
        });
        combat("blades", "blade_combo_three", 1.3d, midi(), s -> {
            for (int i = 0; i < 3; i++) {
                double at = i * 0.36d;
                swish(s, at, 0.16d, 800d, 3800d, 0.6d);
                clang(s, at + 0.11d, 1250d + 230d * i, 0.7d + 0.15d * i, i == 2 ? 0.28d : 0.10d);
            }
        });
    }

    private void blunt() {
        combat("blunt", "mace_hit_armor", 0.70d, midi(), s -> {
            clang(s, 0d, 480d, 1d, 0.16d);
            thud(s, 0d, 90d, 1d, 0.10d);
        });
        combat("blunt", "hammer_ground_slam", 1.4d, midi(), s -> {
            boom(s, 0d, 1d, 0.24d);
            s.grains(0.04d, 0.9d, 70, 250d, 1800d, 0.010d, 3d, 0.5d, hit(0.01d, 0.30d)).drive(1.4d);
        });
        combat("blunt", "punch_light", 0.25d, midi(), s -> {
            thud(s, 0d, 130d, 0.9d, 0.035d);
            s.noise(0d, 0.08d, 1800d, 900d, 1d, 0.6d, hit(0.0008d, 0.012d));
        });
        combat("blunt", "punch_heavy", 0.50d, midi(), s -> {
            swish(s, 0d, 0.14d, 250d, 1100d, 0.4d);
            thud(s, 0.10d, 75d, 1d, 0.09d);
            s.noise(0.10d, 0.10d, 1500d, 600d, 0.9d, 0.8d, hit(0.0008d, 0.02d)).drive(1.6d);
        });
        combat("blunt", "staff_bonk", 0.40d, midi(), s -> s
                .modes(0d, 430d, 1d, 1, 1.0, 0.07, 2.62, 0.5, 0.035, 5.1, 0.25, 0.015)
                .noise(0d, 0.04d, 1600d, 1000d, 1d, 0.35d, hit(0.0006d, 0.006d)));
        combat("blunt", "shield_block_wood", 0.50d, midi(), s -> {
            s.modes(0d, 195d, 1d, 1, 1.0, 0.09, 1.83, 0.7, 0.06, 3.1, 0.45, 0.035, 4.8, 0.25, 0.02);
            thud(s, 0d, 105d, 0.7d, 0.05d);
        });
        combat("blunt", "shield_block_metal", 0.95d, midi(), s -> {
            clang(s, 0d, 720d, 1d, 0.30d);
            thud(s, 0d, 120d, 0.7d, 0.07d);
        });
        combat("blunt", "bone_crack", 0.40d, midi(), s -> s
                .grains(0d, 0.12d, 16, 900d, 3600d, 0.004d, 4d, 1d, hit(0.001d, 0.07d))
                .modes(0.02d, 1250d, 0.8d, 1, 1.0, 0.012, 1.9, 0.6, 0.008)
                .modes(0.09d, 900d, 0.6d, 1, 1.0, 0.015, 2.2, 0.5, 0.008)
                .drum(0d, 160d, 80d, 0.01d, 0.4d, 0.03d));
        combat("blunt", "whip_crack", 0.50d, midi(), s -> s
                .noise(0d, 0.20d, 600d, 5200d, 3d, 0.35d, t -> Math.pow(t / 0.20d, 2d))
                .hiss(0.20d, 1d, true, hit(0.0004d, 0.012d))
                .noise(0.20d, 0.25d, 3800d, 1600d, 1d, 0.5d, hit(0.0006d, 0.04d)));
    }

    private void ranged() {
        combat("ranged", "bow_draw", 0.90d, midi(), s -> s
                .grains(0d, 0.85d, 60, 350d, 1500d, 0.006d, 6d, 0.8d, t -> 0.35d + 0.65d * t / 0.85d)
                .glide(0d, 0.85d, 120d, 210d, 0.18d, swell(0.9d, 0.8d), 1.0, 0.6, 0.5, 0.3));
        combat("ranged", "bow_release", 0.45d, midi(), s -> s
                .pluck(0d, 145d, 1d, 0.6d, 0.07d)
                .noise(0.01d, 0.25d, 2600d, 900d, 2d, 0.5d, hit(0.01d, 0.06d)));
        combat("ranged", "arrow_flyby", 0.55d, midi(), s -> s
                .noise(0d, 0.55d, 4600d, 1900d, 5d, 0.8d, swell(0.55d, 0.45d))
                .glide(0d, 0.55d, 1300d, 780d, 0.15d, swell(0.55d, 0.45d), PURE));
        combat("ranged", "arrow_hit_wood", 0.50d, midi(), s -> s
                .modes(0d, 360d, 1d, 1, 1.0, 0.04, 2.3, 0.6, 0.02)
                .voiced(0.01d, 0.4d, 92d, 92d, 0.5d, hit(0.004d, 0.12d), 24d, 60d, 1.0, 0.7, 0.4));
        combat("ranged", "arrow_hit_flesh", 0.30d, midi(), s -> {
            thud(s, 0d, 150d, 0.7d, 0.04d);
            squelch(s, 0.004d, 0.8d);
        });
        combat("ranged", "crossbow_fire", 0.50d, midi(), s -> s
                .modes(0d, 520d, 0.8d, 1, 1.0, 0.02, 2.8, 0.6, 0.012)
                .pluck(0.004d, 98d, 1d, 0.8d, 0.09d)
                .noise(0.02d, 0.22d, 3400d, 1300d, 2d, 0.45d, hit(0.008d, 0.05d)));
        combat("ranged", "crossbow_reload", 1.1d, midi(), s -> {
            for (int i = 0; i < 6; i++) {
                s.modes(i * 0.12d, 1500d + 90d * i, 0.5d, 1, 1.0, 0.012, 2.1, 0.6, 0.008);
            }
            s.modes(0.84d, 420d, 1d, 1, 1.0, 0.035, 2.6, 0.7, 0.02, 5.3, 0.4, 0.01);
        });
        combat("ranged", "musket_shot", 1.2d, midi(), s -> s
                .hiss(0d, 1d, false, hit(0.0005d, 0.03d))
                .drum(0d, 60d, 160d, 0.015d, 0.9d, 0.07d)
                .noise(0d, 1.1d, 1600d, 260d, 0.6d, 0.8d, hit(0.001d, 0.16d))
                .drive(2.0d).room(0.6d, 0.7d));
        combat("ranged", "cannon_fire", 1.8d, midi(), s -> {
            boom(s, 0d, 1d, 0.34d);
            s.drive(2.2d).room(0.6d, 1.0d);
        });
    }

    private void magic() {
        combat("magic", "fireball_cast", 0.70d, midi(), s -> s
                .noise(0d, 0.70d, 260d, 1900d, 0.9d, 1d, swell(0.70d, 0.6d))
                .grains(0.15d, 0.5d, 30, 700d, 3200d, 0.005d, 3d, 0.4d, swell(0.5d, 0.5d)));
        combat("magic", "fireball_flight", 1.1d, midi(), s -> s
                .noise(0d, 1.1d, 420d, 620d, 0.7d, 1d, swell(1.1d, 0.5d)).tremolo(17d, 0.45d)
                .grains(0d, 1.0d, 60, 900d, 4000d, 0.004d, 3d, 0.5d, swell(1.1d, 0.5d)));
        combat("magic", "fire_explosion", 1.5d, midi(), s -> {
            boom(s, 0d, 1d, 0.26d);
            s.drive(1.8d).grains(0.1d, 1.2d, 90, 500d, 3600d, 0.005d, 3d, 0.35d, hit(0.02d, 0.5d));
        });
        combat("magic", "flame_loop", 1.8d, midi(), s -> s
                .noise(0d, 1.8d, 380d, 380d, 0.6d, 0.7d, hold(0.10d, 1.8d, 0.10d)).tremolo(6.5d, 0.35d)
                .grains(0d, 1.75d, 130, 800d, 4500d, 0.004d, 3d, 0.6d, t -> 1d));
        combat("magic", "ice_cast", 1.0d, midi(86, 93, 98), s -> {
            shimmer(s, 0d, 0.65d, 14, midi(86, 93, 98), 0.7d);
            s.noise(0d, 0.9d, 5200d, 8200d, 2d, 0.25d, swell(0.9d, 0.4d));
        });
        combat("magic", "ice_shatter", 0.90d, midi(), s -> s
                .hiss(0d, 0.6d, true, hit(0.0005d, 0.02d))
                .grains(0d, 0.6d, 80, 2200d, 9000d, 0.012d, 14d, 1d, hit(0.001d, 0.16d)));
        combat("magic", "frost_nova", 1.4d, midi(), s -> {
            boom(s, 0d, 0.5d, 0.12d);
            s.noise(0d, 1.3d, 7800d, 1500d, 1.2d, 0.9d, hit(0.01d, 0.32d))
                    .grains(0.1d, 1.0d, 60, 2600d, 8200d, 0.010d, 14d, 0.6d, hit(0.05d, 0.4d));
        });
        combat("magic", "lightning_strike", 1.3d, midi(), s -> {
            s.hiss(0d, 1d, true, hit(0.0004d, 0.025d))
                    .grains(0d, 0.28d, 70, 1200d, 8500d, 0.003d, 1.5d, 1d, hit(0.001d, 0.14d));
            boom(s, 0.05d, 0.8d, 0.26d);
            s.drive(1.8d);
        });
        combat("magic", "chain_lightning", 1.2d, midi(), s -> {
            for (int i = 0; i < 4; i++) {
                double at = i * 0.23d;
                s.grains(at, 0.16d, 40, 1500d + 400d * i, 9000d, 0.003d, 1.5d, 0.9d - 0.12d * i, hit(0.001d, 0.06d))
                        .glide(at, 0.12d, 2600d, 700d, 0.3d, hit(0.001d, 0.05d), FUZZ);
            }
        });
        combat("magic", "thunder_rumble", 2.4d, midi(), s -> {
            FixtureSynth.Env roll = swell(2.4d, 0.25d);
            s.noise(0d, 2.4d, 160d, 75d, 0.7d, 1d,
                            t -> roll.at(t) * (0.65d + 0.35d * Math.sin(19d * t + 3d * Math.sin(5d * t))))
                    .noise(0.1d, 1.2d, 500d, 140d, 0.6d, 0.5d, hit(0.08d, 0.3d));
        });
        combat("magic", "arcane_missile", 0.55d, midi(), s -> s
                .glide(0d, 0.45d, 1500d, 420d, 0.8d, hit(0.004d, 0.20d), SPARKLE)
                .fm(0d, 620d, 1.41d, 4d, 0.15d, 0.4d, hit(0.004d, 0.14d)));
        combat("magic", "arcane_charge", 1.6d, midi(), s -> s
                .glide(0d, 1.5d, 130d, 1040d, 0.6d, t -> Math.pow(Math.min(1d, t / 1.5d), 1.4d), 1.0, 0.5, 0.35, 0.2)
                .glide(0d, 1.5d, 195d, 1560d, 0.35d, t -> Math.pow(Math.min(1d, t / 1.5d), 1.8d), PURE)
                .noise(0d, 1.55d, 600d, 5200d, 2d, 0.3d, t -> Math.pow(t / 1.55d, 2d))
                .tremolo(13d, 0.35d));
        combat("magic", "arcane_beam", 1.5d, midi(45), s -> s
                .voiced(0d, 1.5d, 110d, 110d, 0.7d, hold(0.04d, 1.5d, 0.10d), 9d, 10d, FUZZ)
                .fm(0d, 440d, 0.5d, 2.5d, 60d, 0.3d, hold(0.04d, 1.5d, 0.10d))
                .tremolo(22d, 0.3d));
        combat("magic", "holy_heal", 1.6d, midi(72, 76, 79, 84), s -> {
            int[] notes = {72, 76, 79, 84};
            for (int i = 0; i < notes.length; i++) {
                double f = midiHz(notes[i]);
                s.voiced(i * 0.12d, 1.2d, f, f, 0.45d, hit(0.03d, 0.5d), 5d, 8d, SPARKLE);
            }
            s.noise(0d, 1.5d, 4200d, 7600d, 2d, 0.10d, swell(1.5d, 0.4d));
        });
        combat("magic", "holy_smite", 1.4d, midi(60, 67, 72, 76), s -> {
            boom(s, 0d, 0.7d, 0.12d);
            for (int note : midi(60, 67, 72, 76)) {
                double f = midiHz(note);
                s.voiced(0d, 1.3d, f, f, 0.4d, hit(0.008d, 0.45d), 5d, 6d, 1.0, 0.5, 0.35, 0.2, 0.1);
            }
        });
        combat("magic", "shadow_curse", 1.5d, midi(), s -> s
                .glide(0d, 1.4d, 233d, 110d, 0.6d, swell(1.5d, 0.3d), FUZZ)
                .glide(0d, 1.4d, 247d, 104d, 0.5d, swell(1.5d, 0.35d), FUZZ)
                .noise(0d, 1.5d, 900d, 260d, 1.5d, 0.5d, swell(1.5d, 0.4d))
                .darken(2600d).tremolo(7d, 0.4d));
        combat("magic", "life_drain", 1.4d, midi(), s -> s
                .voiced(0d, 1.4d, 520d, 190d, 0.6d, swell(1.4d, 0.35d), 8d, 90d, 1.0, 0.4, 0.3)
                .noise(0d, 1.4d, 2200d, 500d, 3d, 0.5d, swell(1.4d, 0.5d))
                .tremolo(9d, 0.5d));
        combat("magic", "poison_bubbles", 1.3d, midi(), s -> {
            for (int i = 0; i < 16; i++) {
                double f = s.random(260d, 780d);
                s.glide(i * 0.075d + s.random(0d, 0.03d), 0.06d, f, f * 1.9d, s.random(0.4d, 1d), swell(0.07d, 0.4d), PURE);
            }
            s.noise(0d, 1.3d, 3200d, 2600d, 1.5d, 0.10d, hold(0.05d, 1.3d, 0.2d));
        });
        combat("magic", "wind_gust", 1.8d, midi(), s -> s
                .noise(0d, 1.8d, 420d, 980d, 2.5d, 0.9d, swell(1.8d, 0.5d))
                .noise(0.2d, 1.5d, 1500d, 800d, 4d, 0.4d, swell(1.5d, 0.4d)));
        combat("magic", "earth_spike", 1.0d, midi(), s -> {
            s.noise(0d, 0.25d, 120d, 260d, 1d, 0.7d, swell(0.25d, 0.9d));
            boom(s, 0.2d, 0.8d, 0.12d);
            s.grains(0.2d, 0.6d, 60, 300d, 2400d, 0.008d, 3d, 0.8d, hit(0.002d, 0.18d));
        });
        combat("magic", "water_splash", 1.0d, midi(), s -> {
            s.noise(0d, 0.9d, 2600d, 1100d, 0.7d, 1d, hit(0.012d, 0.16d));
            for (int i = 0; i < 12; i++) {
                double f = s.random(700d, 1900d);
                s.glide(0.12d + s.random(0d, 0.6d), 0.03d, f, f * 1.6d, 0.3d, swell(0.04d, 0.4d), PURE);
            }
        });
        combat("magic", "teleport_blink", 0.70d, midi(), s -> s
                .glide(0d, 0.22d, 320d, 2600d, 0.7d, swell(0.24d, 0.8d), SPARKLE)
                .glide(0.24d, 0.35d, 2600d, 500d, 0.6d, hit(0.002d, 0.12d), SPARKLE)
                .noise(0.20d, 0.4d, 6500d, 1800d, 1.5d, 0.5d, hit(0.004d, 0.09d)));
    }

    private void creatures() {
        combat("creatures", "hurt_grunt", 0.40d, midi(), s -> s
                .voice(0d, 0.36d, 165d, 105d, 0.35d, 1d, hit(0.015d, 0.12d), 620d, 1150d, 2500d));
        combat("creatures", "death_cry", 1.2d, midi(), s -> s
                .voice(0d, 1.15d, 320d, 95d, 0.40d, 1d, swell(1.15d, 0.15d), 760d, 1250d, 2600d));
        combat("creatures", "monster_growl", 1.4d, midi(), s -> s
                .voice(0d, 1.4d, 62d, 54d, 0.85d, 1d, swell(1.4d, 0.45d), 320d, 780d, 1900d).tremolo(24d, 0.4d));
        combat("creatures", "monster_roar", 1.8d, midi(), s -> s
                .voice(0d, 1.8d, 115d, 62d, 0.90d, 1d, swell(1.8d, 0.22d), 520d, 1050d, 2300d)
                .voice(0.02d, 1.7d, 78d, 48d, 0.80d, 0.8d, swell(1.7d, 0.28d), 300d, 700d, 1700d)
                .drive(2.2d));
        combat("creatures", "dragon_breath", 2.2d, midi(), s -> s
                .voice(0d, 0.7d, 70d, 55d, 0.90d, 0.7d, swell(0.7d, 0.4d), 340d, 800d, 1800d)
                .noise(0.3d, 1.9d, 420d, 1300d, 0.6d, 1d, swell(1.9d, 0.4d))
                .grains(0.5d, 1.5d, 80, 700d, 3800d, 0.005d, 3d, 0.35d, swell(1.5d, 0.5d)));
        combat("creatures", "wing_flap", 1.1d, midi(), s -> {
            for (int i = 0; i < 3; i++) {
                s.noise(i * 0.34d, 0.26d, 160d, 520d, 0.8d, 1d, swell(0.26d, 0.35d))
                        .noise(i * 0.34d + 0.04d, 0.10d, 1600d, 900d, 1d, 0.25d, hit(0.01d, 0.03d));
            }
        });
        combat("creatures", "skeleton_rattle", 0.90d, midi(), s -> {
            for (int i = 0; i < 14; i++) {
                s.modes(i * 0.055d + s.random(0d, 0.02d), s.random(850d, 1900d), s.random(0.4d, 1d),
                        1, 1.0, 0.014, 2.35, 0.5, 0.008);
            }
        });
        combat("creatures", "slime_squish", 0.60d, midi(), s -> {
            squelch(s, 0d, 1d);
            s.glide(0d, 0.25d, 360d, 110d, 0.6d, hit(0.01d, 0.10d), 1.0, 0.3)
                    .glide(0.28d, 0.16d, 130d, 300d, 0.5d, swell(0.22d, 0.4d), 1.0, 0.3);
        });
        combat("creatures", "ghost_wail", 2.0d, midi(), s -> s
                .voiced(0d, 1.0d, 330d, 620d, 0.8d, swell(2.0d, 0.45d), 5.5d, 55d, 1.0, 0.25, 0.1)
                .voiced(0d, 1.0d, 333d, 590d, 0.4d, swell(2.0d, 0.5d), 4.7d, 70d, PURE)
                .noise(0d, 2.0d, 900d, 1500d, 4d, 0.25d, swell(2.0d, 0.5d))
                .room(0.6d, 1.0d));
    }

    private void status() {
        combat("status", "level_up", 1.6d, midi(60, 64, 67, 72, 76, 79), s -> {
            int[] run = {60, 64, 67, 72};
            for (int i = 0; i < run.length; i++) {
                brassNote(s, i * 0.11d, run[i], 0.14d, 0.7d);
            }
            for (int note : midi(60, 67, 72, 76, 79)) {
                brassNote(s, 0.46d, note, 1.1d, 0.4d);
            }
            shimmer(s, 0.5d, 0.8d, 10, midi(84, 88, 91, 96), 0.3d);
        });
        combat("status", "critical_hit", 0.70d, midi(), s -> {
            thud(s, 0d, 70d, 1d, 0.12d);
            clang(s, 0d, 1750d, 0.7d, 0.22d);
            s.glide(0d, 0.10d, 3200d, 900d, 0.3d, hit(0.001d, 0.04d), FUZZ).drive(1.5d);
        });
        combat("status", "buff_apply", 0.90d, midi(67, 71, 74, 79), s -> {
            int[] run = {67, 71, 74, 79};
            for (int i = 0; i < run.length; i++) {
                s.tone(i * 0.07d, midiHz(run[i]), 0.6d, hit(0.006d, 0.28d))
                        .tone(i * 0.07d, midiHz(run[i] + 12), 0.2d, hit(0.004d, 0.18d));
            }
        });
        combat("status", "debuff_apply", 0.90d, midi(63, 60, 57, 54), s -> {
            int[] run = {63, 60, 57, 54};
            for (int i = 0; i < run.length; i++) {
                double f = midiHz(run[i]);
                s.glide(i * 0.10d, 1d, f, f, 0.6d, hit(0.006d, 0.18d), 1.0, 0.2, 0.5, 0.1, 0.3);
            }
        });
        combat("status", "stun_stars", 1.4d, midi(88, 91, 95), s -> {
            int[] loop = {88, 91, 95, 91};
            for (int i = 0; i < 12; i++) {
                s.modes(i * 0.10d, midiHz(loop[i % 4]), 0.8d - 0.04d * i, 1, 1.0, 0.09, 2.76, 0.2, 0.03);
            }
        });
        combat("status", "coin_pickup", 0.60d, midi(83, 88), s -> s
                .glide(0d, 1d, midiHz(83), midiHz(83), 0.7d, hold(0.002d, 0.08d, 0.01d), SPARKLE)
                .glide(0.075d, 1d, midiHz(88), midiHz(88), 0.8d, hit(0.002d, 0.16d), SPARKLE));
        combat("status", "potion_drink", 1.1d, midi(), s -> {
            s.modes(0d, 900d, 0.5d, 1, 1.0, 0.02, 2.2, 0.5, 0.01);
            for (int i = 0; i < 4; i++) {
                double at = 0.15d + i * 0.22d;
                s.glide(at, 0.09d, 240d, 430d, 0.8d, swell(0.11d, 0.4d), 1.0, 0.4, 0.15)
                        .noise(at, 0.10d, 700d, 1300d, 2.5d, 0.4d, swell(0.10d, 0.5d));
            }
        });
        combat("status", "low_health_heartbeat", 1.6d, midi(), s -> {
            for (int i = 0; i < 2; i++) {
                s.drum(i * 0.80d, 48d, 30d, 0.03d, 1d, 0.09d).drum(i * 0.80d + 0.22d, 42d, 24d, 0.03d, 0.7d, 0.09d);
            }
        });
        combat("status", "revive", 2.0d, midi(57, 64, 69, 73, 76), s -> {
            for (int note : midi(57, 64, 69, 73, 76)) {
                double f = midiHz(note);
                s.voiced(0d, 2.0d, f, f, 0.3d, swell(2.0d, 0.6d), 5d, 8d, 1.0, 0.4, 0.2, 0.1);
            }
            shimmer(s, 0.9d, 0.8d, 12, midi(81, 85, 88, 93), 0.35d);
        });
        combat("status", "boss_intro_sting", 2.2d, midi(26, 38, 41, 44), s -> {
            boom(s, 0d, 0.8d, 0.28d);
            for (int note : midi(26, 38, 41, 44)) {
                brassNote(s, 0.02d, note, 1.5d, 0.45d);
            }
            s.drive(1.4d).room(0.6d, 1.0d);
        });
        combat("status", "cooldown_ready", 0.40d, midi(81), s -> s
                .tone(0d, midiHz(81), 0.8d, hit(0.003d, 0.09d))
                .tone(0d, midiHz(93), 0.25d, hit(0.002d, 0.05d)));
    }
}
