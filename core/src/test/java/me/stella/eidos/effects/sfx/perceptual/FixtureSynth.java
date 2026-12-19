package me.stella.eidos.effects.sfx.perceptual;

import me.stella.eidos.effects.sfx.codec.PcmAudio;

import java.util.SplittableRandom;

/**
 * Deterministic offline synthesizer for evaluation clips. Every call mixes one layer into the clip; all
 * randomness derives from the clip name, so editing one clip never changes another.
 * <p>
 * Times are in seconds, frequencies in Hz, {@code decay} values are exponential time constants.
 */
final class FixtureSynth {

    static final int SR = DictionaryPerceptualArtifactWriter.SAMPLE_RATE;
    private static final double TAU = 2.0d * Math.PI;
    private static final double MAX_PARTIAL_HZ = SR * 0.46d;

    /** Amplitude as a function of seconds since the layer started. */
    @FunctionalInterface
    interface Env {
        double at(double t);
    }

    private final double[] mix;
    private final SplittableRandom rng;

    FixtureSynth(String name, double seconds) {
        this.mix = new double[(int) Math.round(seconds * SR)];
        long seed = 0xCBF29CE484222325L;
        for (int i = 0; i < name.length(); i++) {
            seed = (seed ^ name.charAt(i)) * 0x100000001B3L;
        }
        this.rng = new SplittableRandom(seed);
    }

    static double midiHz(double midi) {
        return 440.0d * Math.pow(2.0d, (midi - 69.0d) / 12.0d);
    }

    /** Linear attack into an exponential decay. */
    static Env hit(double attack, double decay) {
        return t -> t < attack ? t / attack : Math.exp(-(t - attack) / decay);
    }

    /** Linear attack, flat sustain, linear release ending at {@code length}. */
    static Env hold(double attack, double length, double release) {
        return t -> Math.max(0.0d, Math.min(1.0d, Math.min(t / attack, (length - t) / release)));
    }

    /** Raised half-sine swell peaking at {@code peakAt} of {@code length}. */
    static Env swell(double length, double peakAt) {
        return t -> {
            double x = t / length;
            if (x <= 0.0d || x >= 1.0d) {
                return 0.0d;
            }
            return x < peakAt
                    ? Math.pow(Math.sin(0.5d * Math.PI * x / peakAt), 2.0d)
                    : Math.pow(Math.cos(0.5d * Math.PI * (x - peakAt) / (1.0d - peakAt)), 2.0d);
        };
    }

    private int index(double seconds) {
        return (int) Math.round(seconds * SR);
    }

    private double white() {
        return rng.nextDouble() * 2.0d - 1.0d;
    }

    /** Uniform random value, for scattering grains deterministically. */
    double random(double lo, double hi) {
        return lo + (hi - lo) * rng.nextDouble();
    }

    /** Harmonic tone whose upper partials decay faster; {@code stretch} adds string inharmonicity. */
    FixtureSynth struck(double start, double f0, double amp, double attack, double decay,
                        double damping, double stretch, double... partials) {
        for (int p = 0; p < partials.length; p++) {
            int n = p + 1;
            double f = f0 * n * Math.sqrt(1.0d + stretch * n * n);
            tone(start, f, amp * partials[p], hit(attack, decay / (1.0d + damping * p)));
        }
        return this;
    }

    /** Bank of free modes given as {@code ratio, amplitude, decay} triples. */
    FixtureSynth modes(double start, double f0, double amp, double... triples) {
        for (int i = 0; i + 2 < triples.length; i += 3) {
            tone(start, f0 * triples[i], amp * triples[i + 1], hit(0.0015d, triples[i + 2]));
        }
        return this;
    }

    FixtureSynth tone(double start, double freq, double amp, Env env) {
        return glide(start, Double.POSITIVE_INFINITY, freq, freq, amp, env, 1.0d);
    }

    /** Exponential frequency glide with the given harmonic amplitudes; holds {@code to} after {@code length}. */
    FixtureSynth glide(double start, double length, double from, double to, double amp, Env env, double... partials) {
        return voiced(start, length, from, to, amp, env, 0.0d, 0.0d, partials);
    }

    /** {@link #glide} with sinusoidal vibrato that fades in over the first 150 ms. */
    FixtureSynth voiced(double start, double length, double from, double to, double amp, Env env,
                        double vibratoHz, double vibratoCents, double... partials) {
        double phase = 0.0d;
        double ratio = to / from;
        for (int i = index(start); i < mix.length; i++) {
            double t = i / (double) SR - start;
            if (t < 0.0d) {
                continue;
            }
            double f = length == Double.POSITIVE_INFINITY ? from : from * Math.pow(ratio, Math.min(1.0d, t / length));
            if (vibratoCents > 0.0d) {
                f *= Math.pow(2.0d, vibratoCents * Math.min(1.0d, t / 0.15d) * Math.sin(TAU * vibratoHz * t) / 1200.0d);
            }
            phase += TAU * f / SR;
            double e = env.at(t);
            if (e <= 0.0d) {
                continue;
            }
            double s = 0.0d;
            for (int p = 0; p < partials.length && f * (p + 1) < MAX_PARTIAL_HZ; p++) {
                s += partials[p] * Math.sin(phase * (p + 1));
            }
            mix[i] += amp * e * s;
        }
        return this;
    }

    /** Two-operator FM with a modulation index that follows {@code indexDecay}. */
    FixtureSynth fm(double start, double carrier, double ratio, double index, double indexDecay, double amp, Env env) {
        for (int i = index(start); i < mix.length; i++) {
            double t = i / (double) SR - start;
            double depth = index * Math.exp(-Math.max(0.0d, t) / indexDecay);
            mix[i] += amp * env.at(Math.max(0.0d, t))
                    * Math.sin(TAU * carrier * t + depth * Math.sin(TAU * carrier * ratio * t));
        }
        return this;
    }

    /** Karplus-Strong string; {@code brightness} in 0..1 sets the pick spectrum, {@code decay} the ring time. */
    FixtureSynth pluck(double start, double f0, double amp, double brightness, double decay) {
        double period = SR / f0 - 0.5d;
        int size = (int) Math.floor(period - 0.1d);
        double frac = period - size;
        double allpass = (1.0d - frac) / (1.0d + frac);
        double[] line = new double[size];
        double lp = 0.0d;
        double mean = 0.0d;
        for (int i = 0; i < size; i++) {
            lp += (0.08d + 0.92d * brightness) * (white() - lp);
            line[i] = lp;
            mean += lp / size;
        }
        double peak = 1e-9d;
        for (int i = 0; i < size; i++) {
            line[i] -= mean;
            peak = Math.max(peak, Math.abs(line[i]));
        }
        double loss = Math.exp(-1.0d / (f0 * decay));
        double prev = 0.0d;
        double apIn = 0.0d;
        double apOut = 0.0d;
        int pos = 0;
        for (int i = index(start); i < mix.length; i++) {
            double out = line[pos];
            mix[i] += amp * out / peak;
            double avg = 0.5d * (out + prev) * loss;
            prev = out;
            double tuned = allpass * avg + apIn - allpass * apOut;
            apIn = avg;
            apOut = tuned;
            line[pos] = tuned;
            pos = (pos + 1) % size;
        }
        return this;
    }

    /** Band-pass noise whose centre glides from {@code fromHz} to {@code toHz}; low {@code q} is airy, high whistles. */
    FixtureSynth noise(double start, double length, double fromHz, double toHz, double q, double amp, Env env) {
        double low = 0.0d;
        double band = 0.0d;
        double norm = Math.sqrt(q) * 1.6d;
        int end = Math.min(mix.length, index(start + length));
        for (int i = index(start); i < end; i++) {
            double t = Math.max(0.0d, i / (double) SR - start);
            double fc = Math.min(SR * 0.40d, fromHz * Math.pow(toHz / fromHz, t / length));
            double g = Math.tan(Math.PI * fc / SR);
            double k = 1.0d / q;
            double a1 = 1.0d / (1.0d + g * (g + k));
            double v3 = white() - low;
            double v1 = a1 * band + g * a1 * v3;
            double v2 = low + g * v1;
            band = 2.0d * v1 - band;
            low = 2.0d * v2 - low;
            mix[i] += amp * env.at(t) * norm * k * v1;
        }
        return this;
    }

    /** Full-spectrum noise, optionally differentiated ({@code bright}) to push energy upwards. */
    FixtureSynth hiss(double start, double amp, boolean bright, Env env) {
        double prev = 0.0d;
        for (int i = index(start); i < mix.length; i++) {
            double w = white();
            mix[i] += amp * env.at(Math.max(0.0d, i / (double) SR - start)) * (bright ? 0.6d * (w - prev) : w);
            prev = w;
        }
        return this;
    }

    /** Pitched drum head: exponential pitch drop from {@code f0 + drop} to {@code f0}. */
    FixtureSynth drum(double start, double f0, double drop, double dropTime, double amp, double decay) {
        double phase = 0.0d;
        for (int i = index(start); i < mix.length; i++) {
            double t = Math.max(0.0d, i / (double) SR - start);
            phase += TAU * (f0 + drop * Math.exp(-t / dropTime)) / SR;
            mix[i] += amp * Math.min(1.0d, t / 0.001d) * Math.exp(-t / decay) * Math.sin(phase);
        }
        return this;
    }

    /** Scatters short resonant clicks: fire crackle, rubble, rattling bones, sparks. */
    FixtureSynth grains(double start, double length, int count, double loHz, double hiHz,
                        double decay, double q, double amp, Env density) {
        for (int g = 0; g < count; g++) {
            double at = random(0.0d, length);
            double level = density.at(at) * random(0.3d, 1.0d);
            double f = loHz * Math.pow(hiHz / loHz, rng.nextDouble());
            if (level > 0.02d) {
                noise(start + at, decay * 6.0d, f, f, q, amp * level, hit(0.0008d, decay));
            }
        }
        return this;
    }

    /**
     * Creature or human voice: a rough glottal source through three formants.
     *
     * @param rough 0 for a clean voice, towards 1 for a growl
     */
    FixtureSynth voice(double start, double length, double fromHz, double toHz, double rough, double amp, Env env,
                       double formant1, double formant2, double formant3) {
        int from = index(start);
        int end = Math.min(mix.length, index(start + length));
        double[] centres = {formant1, formant2, formant3};
        double[] gains = {1.0d, 0.6d, 0.3d};
        double[] low = new double[3];
        double[] band = new double[3];
        double phase = 0.0d;
        double jitter = 0.0d;
        for (int i = from; i < end; i++) {
            double t = Math.max(0.0d, i / (double) SR - start);
            jitter += 0.004d * (white() - jitter);
            double f = fromHz * Math.pow(toHz / fromHz, t / length) * (1.0d + rough * 9.0d * jitter);
            phase = (phase + Math.max(10.0d, f) / SR) % 1.0d;
            double source = (1.0d - 2.0d * phase) + rough * 0.8d * white();
            source *= 1.0d - rough * 0.5d * (0.5d + 0.5d * Math.sin(TAU * phase * 0.5d));
            double out = 0.0d;
            for (int k = 0; k < 3; k++) {
                double g = Math.tan(Math.PI * centres[k] / SR);
                double damp = 1.0d / (5.0d + 2.0d * k);
                double a1 = 1.0d / (1.0d + g * (g + damp));
                double v3 = source - low[k];
                double v1 = a1 * band[k] + g * a1 * v3;
                double v2 = low[k] + g * v1;
                band[k] = 2.0d * v1 - band[k];
                low[k] = 2.0d * v2 - low[k];
                out += gains[k] * damp * v1 * 2.0d;
            }
            mix[i] += amp * env.at(t) * (out + 0.12d * source);
        }
        return this;
    }

    /** Soft saturation across everything mixed so far. */
    FixtureSynth drive(double amount) {
        for (int i = 0; i < mix.length; i++) {
            mix[i] = Math.tanh(mix[i] * amount);
        }
        return this;
    }

    /** One-pole low-pass across everything mixed so far. */
    FixtureSynth darken(double cutoffHz) {
        double a = 1.0d - Math.exp(-TAU * cutoffHz / SR);
        double y = 0.0d;
        for (int i = 0; i < mix.length; i++) {
            y += a * (mix[i] - y);
            mix[i] = y;
        }
        return this;
    }

    /** Amplitude modulation across everything mixed so far. */
    FixtureSynth tremolo(double hz, double depth) {
        for (int i = 0; i < mix.length; i++) {
            mix[i] *= 1.0d - depth * (0.5d + 0.5d * Math.sin(TAU * hz * i / SR));
        }
        return this;
    }

    /** Small diffuse room built from four damped combs. */
    FixtureSynth room(double wet, double seconds) {
        double[] dry = mix.clone();
        double[] delays = {0.0297d, 0.0371d, 0.0411d, 0.0437d};
        for (double delay : delays) {
            int d = index(delay);
            double feedback = Math.pow(10.0d, -3.0d * delay / seconds);
            double[] line = new double[d];
            double lp = 0.0d;
            for (int i = 0; i < mix.length; i++) {
                double out = line[i % d];
                lp += 0.45d * (out - lp);
                line[i % d] = dry[i] + feedback * lp;
                mix[i] += 0.25d * wet * out;
            }
        }
        return this;
    }

    /** Adds this clip to a circular loop buffer, wrapping its tail past the end back to the start. */
    void mixInto(double[] loop, int offset, double gain) {
        fadeOut();
        for (int i = 0; i < mix.length; i++) {
            loop[(offset + i) % loop.length] += gain * mix[i];
        }
    }

    /** Peak-normalizes to 0.85 and fades the final 8 ms so truncated tails never click. */
    PcmAudio render() {
        fadeOut();
        return new PcmAudio(normalize(mix), SR);
    }

    private void fadeOut() {
        int fade = index(0.008d);
        for (int i = 0; i < fade && i < mix.length; i++) {
            mix[mix.length - 1 - i] *= i / (double) fade;
        }
    }

    static float[] normalize(double[] in) {
        double peak = 1e-9d;
        for (double v : in) {
            peak = Math.max(peak, Math.abs(v));
        }
        float[] out = new float[in.length];
        for (int i = 0; i < in.length; i++) {
            out[i] = (float) (0.85d * in[i] / peak);
        }
        return out;
    }
}
