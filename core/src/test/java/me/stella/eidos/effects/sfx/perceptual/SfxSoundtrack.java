package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.codec.PcmAudio;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static me.stella.eidos.effects.sfx.perceptual.FixtureSynth.hit;
import static me.stella.eidos.effects.sfx.perceptual.FixtureSynth.hold;
import static me.stella.eidos.effects.sfx.perceptual.FixtureSynth.midiHz;

/**
 * Renders the 40-second loopable "Hollow Keep" dungeon track from its note list ({@code /sfx/dungeon_loop.csv})
 * as a long-sequence benchmark. Note tails wrap past the last beat onto the first, so playback loops cleanly.
 */
final class SfxSoundtrack {

    static final String NAME = "dungeon_loop";
    private static final int SR = FixtureSynth.SR;

    record Note(double beat, double duration, String instrument, int midi, double velocity) {
    }

    record Section(String name, double fromSeconds, double toSeconds) {
    }

    record Score(double bpm, int beats, List<Note> notes) {

        double seconds() {
            return beats * 60.0d / bpm;
        }

        double secondsAt(double beat) {
            return beat * 60.0d / bpm;
        }

        List<Section> sections() {
            return List.of(
                    new Section("opening", secondsAt(0), secondsAt(16)),
                    new Section("theme", secondsAt(16), secondsAt(32)),
                    new Section("battle", secondsAt(32), secondsAt(48)),
                    new Section("wind_down", secondsAt(48), secondsAt(64)));
        }
    }

    private SfxSoundtrack() {
    }

    static Score loadScore() {
        try (InputStream in = SfxSoundtrack.class.getResourceAsStream("/sfx/dungeon_loop.csv")) {
            if (in == null) {
                throw new IllegalStateException("Missing test resource /sfx/dungeon_loop.csv");
            }
            List<String> lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            String[] head = lines.get(0).substring(1).split(";");
            double bpm = Double.parseDouble(head[0].split("=")[1]);
            int beats = Integer.parseInt(head[1].split("=")[1]);
            List<Note> notes = new ArrayList<>();
            for (String line : lines.subList(2, lines.size())) {
                if (!line.isBlank()) {
                    String[] f = line.split(",");
                    notes.add(new Note(Double.parseDouble(f[0]), Double.parseDouble(f[1]), f[2],
                            Integer.parseInt(f[3]), Double.parseDouble(f[4])));
                }
            }
            return new Score(bpm, beats, List.copyOf(notes));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    static PcmAudio render(Score score) {
        double[] loop = new double[(int) Math.round(score.seconds() * SR)];
        for (int i = 0; i < score.notes().size(); i++) {
            Note n = score.notes().get(i);
            double held = score.secondsAt(n.duration());
            FixtureSynth s = new FixtureSynth(NAME + "#" + i, held + ringSeconds(n.instrument()));
            double gain = play(s, n, held);
            s.mixInto(loop, (int) Math.round(score.secondsAt(n.beat()) * SR), gain * n.velocity());
        }
        return new PcmAudio(FixtureSynth.normalize(loop), SR);
    }

    private static double ringSeconds(String instrument) {
        return switch (instrument) {
            case "bell" -> 2.0d;
            case "taiko" -> 1.2d;
            case "harp" -> 0.9d;
            case "bass" -> 0.5d;
            default -> 0.4d;
        };
    }

    /** Synthesizes one note at time zero and returns its mix level. */
    private static double play(FixtureSynth s, Note n, double held) {
        double f = midiHz(n.midi());
        switch (n.instrument()) {
            case "bass" -> {
                s.pluck(0d, f, 1d, 0.3d, 0.3d + held).tone(0d, f, 0.5d, hit(0.004d, 0.2d + 0.5d * held));
                return 0.55d;
            }
            case "strings" -> {
                double length = held + 0.35d;
                for (double detune : new double[]{0.997d, 1.003d}) {
                    s.voiced(0d, length, f * detune, f * detune, 0.5d,
                            hold(Math.min(0.30d, 0.4d * held), length, 0.35d), 5.1d, 9d, SfxFixtureCorpus.BOWED);
                }
                return 0.30d;
            }
            case "harp" -> {
                s.struck(0d, f, 1d, 0.002d, 0.6d, 0.9d, 0.0001d, 1.0, 0.32, 0.14, 0.06);
                return 0.42d;
            }
            case "flute" -> {
                SfxFixtureCorpus.blow(s, 0d, n.midi(), held + 0.05d, 1d, 0.08d, SfxFixtureCorpus.FLUTE);
                return 0.42d;
            }
            case "horn" -> {
                SfxFixtureCorpus.brassNote(s, 0d, n.midi(), held + 0.05d, 1d);
                return 0.24d;
            }
            case "bell" -> {
                s.modes(0d, f, 1d, 1, 1.0, 0.8, 2.76, 0.3, 0.3, 5.4, 0.1, 0.1);
                return 0.30d;
            }
            case "kick" -> {
                s.drum(0d, 50d, 95d, 0.022d, 1d, 0.12d);
                return 0.80d;
            }
            case "taiko" -> {
                SfxFixtureCorpus.taiko(s, 0d, 1d);
                return 0.60d;
            }
            case "snare" -> {
                SfxFixtureCorpus.snareHit(s, 0d, 1d);
                return 0.50d;
            }
            case "hat" -> {
                s.noise(0d, 0.2d, 8200d, 8200d, 1.5d, 1d, hit(0.0006d, 0.026d));
                return 0.25d;
            }
            default -> throw new IllegalArgumentException("Unknown instrument " + n.instrument());
        }
    }
}
