package com.trd.client.audio;

/**
 * Stateful, zero-allocation per-stream real-time PCM DSP processor for the Portable Radio.
 * <p>
 * Features:
 * <ul>
 *     <li>Compact portable speaker timbre: 2nd-order HPF (220 Hz, Q=0.707) + LPF (5500 Hz, Q=0.707)
 *         + mid-range peaking boost (1400 Hz, +2.5 dB, Q=0.9) + gentle tanh soft saturation + wet/dry mix.</li>
 *     <li>Progressive low-battery degradation (< 15% power, quantized 0..10): subtle bandpassed hiss,
 *         sparse organic micro-crackles routed through the speaker filter, and brief 8-18ms signal dips near 0%.</li>
 *     <li>300ms analog tuning static ("pshh-click") synthesizer (bandpassed 600 Hz - 4200 Hz) with smooth crossfade-in.</li>
 * </ul>
 */
public final class PortableRadioDsp {

    public static final int TUNING_STATIC_SAMPLE_RATE = 22050;
    public static final int TUNING_STATIC_DURATION_MS = 300;
    public static final int TUNING_STATIC_SAMPLES = (TUNING_STATIC_SAMPLE_RATE * TUNING_STATIC_DURATION_MS) / 1000;

    private static final double HPF_FREQ = 220.0;
    private static final double LPF_FREQ = 5500.0;
    private static final double MID_FREQ = 1400.0;
    private static final double MID_GAIN_DB = 2.5;
    private static final double MID_Q = 0.9;
    private static final double BUTTERWORTH_Q = 0.7071067811865476;

    private static final float SAT_DRIVE = 1.12f;
    private static final float SAT_TRIM = 0.94f;

    private final Biquad hpf = new Biquad();
    private final Biquad lpf = new Biquad();
    private final Biquad midPeak = new Biquad();

    private int configuredSampleRate = -1;

    // Fast zero-allocation PRNG (xorshift32)
    private int rngState = 0x6D2B79F5;

    // Low-battery noise/crackle/dropout filter state (zero heap allocations)
    private float hissHpPrevIn = 0.0f;
    private float hissHpState = 0.0f;
    private float hissLpState = 0.0f;
    private float crackleEnv = 0.0f;
    private float crackleDecay = 0.99f;
    private int dipSamplesRemaining = 0;
    private float dipGain = 1.0f;

    // Smooth fade-in ramp for the first incoming audio chunk after analog tuning static
    private int fadeInTotalSamples = 0;
    private int fadeInPos = 0;
    private boolean pendingFadeIn = false;
    private int pendingFadeInMs = 0;

    public PortableRadioDsp(int initialSeed) {
        this.rngState = initialSeed != 0 ? initialSeed : 0x6D2B79F5;
    }

    /** Resets all filter delay lines and dynamic effect state (call on new stream or sampleRate change). */
    public void reset() {
        hpf.reset();
        lpf.reset();
        midPeak.reset();
        hissHpPrevIn = 0.0f;
        hissHpState = 0.0f;
        hissLpState = 0.0f;
        crackleEnv = 0.0f;
        dipSamplesRemaining = 0;
        dipGain = 1.0f;
        fadeInTotalSamples = 0;
        fadeInPos = 0;
    }

    /** Arms a smooth fade-in ramp (ms) for the next incoming stream audio after tuning static. */
    public void armFadeIn(int durationMs) {
        this.pendingFadeIn = durationMs > 0;
        this.pendingFadeInMs = Math.max(0, durationMs);
    }

    /**
     * Applies portable speaker timbre, low-battery crackling/dips, and optional post-static fade-in
     * directly in-place on 16-bit mono PCM samples (strictly zero heap allocations).
     */
    public void processInPlace(
            short[] mono,
            int sampleRate,
            boolean enableSpeakerFilter,
            float speakerMix,
            boolean enableLowBatteryCrackle,
            int lowPowerLevel
    ) {
        int n = mono.length;
        if (n == 0 || sampleRate <= 0) return;

        if (sampleRate != configuredSampleRate) {
            configureFilters(sampleRate);
            reset();
        }

        if (pendingFadeIn) {
            pendingFadeIn = false;
            fadeInTotalSamples = Math.max(1, (sampleRate * pendingFadeInMs) / 1000);
            fadeInPos = 0;
        }

        float mix = enableSpeakerFilter ? clamp01(speakerMix) : 0.0f;
        boolean doFilter = mix > 0.001f;
        int clampedLow = enableLowBatteryCrackle ? Math.max(0, Math.min(10, lowPowerLevel)) : 0;
        boolean doCrackle = clampedLow > 0;

        if (!doFilter && !doCrackle && fadeInPos >= fadeInTotalSamples) {
            return;
        }

        float intensity = clampedLow * 0.1f; // 0.1 .. 1.0
        float invSr = 1.0f / sampleRate;

        // Low-battery noise/crackle parameters scaled smoothly with intensity
        float hissLevel = doCrackle ? (0.010f * intensity + 0.024f * intensity * intensity) : 0.0f;
        // ~1.5 pops/sec at level 1 up to ~12 pops/sec at level 10
        float crackleProb = doCrackle ? ((1.5f + 10.5f * intensity * intensity) * invSr) : 0.0f;
        // Near-empty (level >= 8, <= 3% power): occasional brief 8-18ms dips (~0.8 .. 2.2 dips/sec)
        float dipProb = (doCrackle && clampedLow >= 8)
                ? ((0.7f + (clampedLow - 8) * 0.75f) * invSr)
                : 0.0f;
        float dipRampStep = 1.0f / Math.max(1.0f, sampleRate * 0.002f); // 2ms smooth ramp

        // 1-pole bandpass coeffs for hiss (approx 700 Hz .. 4500 Hz)
        float hissHpAlpha = (float) Math.exp(-2.0 * Math.PI * 700.0 * invSr);
        float hissLpAlpha = 1.0f - (float) Math.exp(-2.0 * Math.PI * 4500.0 * invSr);

        for (int i = 0; i < n; i++) {
            float dry = mono[i] * (1.0f / 32768.0f);

            // 1. Optional low-battery micro-dip and crackle injection BEFORE speaker filter
            //    so static/crackles inherit authentic compact speaker coloration.
            float signal = dry;
            float addedStatic = 0.0f;

            if (doCrackle) {
                // Micro-dropout near 0% power (level >= 8)
                if (dipSamplesRemaining > 0) {
                    dipSamplesRemaining--;
                    dipGain = Math.max(0.14f, dipGain - dipRampStep);
                } else {
                    if (dipProb > 0.0f && nextFloat01() < dipProb) {
                        // 8ms .. 18ms dip duration
                        int minDip = Math.max(1, (sampleRate * 8) / 1000);
                        int spanDip = Math.max(1, (sampleRate * 10) / 1000);
                        dipSamplesRemaining = minDip + (int) (nextFloat01() * spanDip);
                    }
                    dipGain = Math.min(1.0f, dipGain + dipRampStep);
                }
                signal *= dipGain;

                // Subtle bandpassed hiss
                float white = nextFloatSigned();
                float hp = hissHpAlpha * (hissHpState + white - hissHpPrevIn);
                hissHpPrevIn = white;
                hissHpState = hp;
                hissLpState += hissLpAlpha * (hp - hissLpState);
                addedStatic += hissLpState * hissLevel;

                // Sparse organic micro-crackle burst
                if (crackleEnv < 0.002f && nextFloat01() < crackleProb) {
                    // Peak amplitude kept gentle (0.06 .. 0.22) so it never sounds piercing
                    crackleEnv = (0.06f + 0.16f * intensity) * (0.55f + 0.45f * nextFloat01());
                    // 1.5ms .. 4.0ms exponential decay
                    float decaySec = 0.0015f + 0.0025f * nextFloat01();
                    crackleDecay = (float) Math.exp(-invSr / decaySec);
                }
                if (crackleEnv > 0.0005f) {
                    addedStatic += nextFloatSigned() * crackleEnv;
                    crackleEnv *= crackleDecay;
                }
            }

            float inSample = signal + addedStatic;
            float out;

            if (doFilter) {
                float y = hpf.process(inSample);
                y = lpf.process(y);
                y = midPeak.process(y);
                // Very gentle soft saturation + loudness compensation
                float wet = (float) Math.tanh(y * SAT_DRIVE) * SAT_TRIM;
                out = inSample + mix * (wet - inSample);
            } else {
                out = inSample;
            }

            // Smooth crossfade-in right after tuning static
            if (fadeInPos < fadeInTotalSamples) {
                float t = (float) fadeInPos / (float) fadeInTotalSamples;
                // Smooth half-cosine fade-in
                float fadeGain = 0.5f - 0.5f * (float) Math.cos(Math.PI * t);
                out *= fadeGain;
                fadeInPos++;
            }

            // Hard-clamp cleanly to 16-bit PCM range
            if (out > 0.9999f) out = 0.9999f;
            else if (out < -0.9999f) out = -0.9999f;
            mono[i] = (short) (out * 32767.0f);
        }
    }

    /**
     * Synthesizes a 300ms bandpassed (600 Hz - 4200 Hz) analog FM tuning static burst ("pshh-click")
     * with a 15ms rise, 2-3 soft analog tuning ticks, and an 80ms smooth fade-out (~36% peak amplitude).
     * Writes into caller-supplied buffer (zero per-trigger heap allocation when reused).
     */
    public static void synthesizeTuningStatic(short[] outBuf, int sampleRate, int seed) {
        int n = outBuf.length;
        if (n == 0 || sampleRate <= 0) return;

        Biquad staticHpf = new Biquad();
        Biquad staticLpf = new Biquad();
        staticHpf.setHighPass(sampleRate, Math.min(600.0, sampleRate * 0.40), BUTTERWORTH_Q);
        staticLpf.setLowPass(sampleRate, Math.min(4200.0, sampleRate * 0.45), BUTTERWORTH_Q);

        int rng = seed != 0 ? seed : 0x51F3A9C7;

        int attackSamples = Math.max(1, (sampleRate * 15) / 1000);   // 15ms smooth attack
        int fadeOutSamples = Math.max(1, (sampleRate * 80) / 1000);  // 80ms smooth tail fade-out
        int fadeStart = Math.max(attackSamples, n - fadeOutSamples);

        // 3 soft analog tuning ticks (at ~55ms, ~135ms, ~195ms, slight seed jitter)
        int tickLen = Math.max(1, (sampleRate * 3) / 1000); // ~3ms blip
        int t1 = (sampleRate * (50 + (Math.abs(rng) % 18))) / 1000;
        int t2 = (sampleRate * (128 + (Math.abs(rng >>> 7) % 22))) / 1000;
        int t3 = (sampleRate * (188 + (Math.abs(rng >>> 13) % 20))) / 1000;

        for (int i = 0; i < n; i++) {
            // xorshift32 white noise in [-1, 1]
            rng ^= rng << 13;
            rng ^= rng >>> 17;
            rng ^= rng << 5;
            float white = ((rng & 0xFFFF) * (2.0f / 65535.0f)) - 1.0f;

            // Bandpass 600 Hz .. 4200 Hz
            float noise = staticLpf.process(staticHpf.process(white));

            // Envelope: 15ms cosine attack -> steady warm hiss -> 80ms cosine fade-out
            float env;
            if (i < attackSamples) {
                float u = (float) i / (float) attackSamples;
                env = 0.5f - 0.5f * (float) Math.cos(Math.PI * u);
            } else if (i >= fadeStart) {
                float u = (float) (i - fadeStart) / (float) Math.max(1, n - fadeStart);
                env = 0.5f + 0.5f * (float) Math.cos(Math.PI * u);
            } else {
                env = 1.0f;
            }

            // Gentle analog dial sweep modulation (subtle shimmer)
            float shimmer = 0.85f + 0.15f * (float) Math.sin(2.0 * Math.PI * 11.0 * i / sampleRate);

            // Soft muted tuning detent ticks
            float tick = 0.0f;
            if ((i >= t1 && i < t1 + tickLen) || (i >= t2 && i < t2 + tickLen) || (i >= t3 && i < t3 + tickLen)) {
                int local = (i >= t3) ? (i - t3) : (i >= t2 ? (i - t2) : (i - t1));
                float tu = (float) local / (float) tickLen;
                float tickEnv = (float) Math.sin(Math.PI * tu);
                tick = tickEnv * (0.28f * noise + 0.14f * (float) Math.sin(2.0 * Math.PI * 1150.0 * i / sampleRate));
            }

            // Comfortable, non-piercing peak (~36% full scale)
            float sample = (noise * 0.42f * shimmer + tick) * env;
            sample = (float) Math.tanh(sample * 1.15) * 0.36f;

            if (sample > 0.9999f) sample = 0.9999f;
            else if (sample < -0.9999f) sample = -0.9999f;
            outBuf[i] = (short) (sample * 32767.0f);
        }
    }

    private void configureFilters(int sampleRate) {
        double maxFreq = sampleRate * 0.45;
        hpf.setHighPass(sampleRate, Math.min(HPF_FREQ, maxFreq * 0.5), BUTTERWORTH_Q);
        lpf.setLowPass(sampleRate, Math.min(LPF_FREQ, maxFreq), BUTTERWORTH_Q);
        midPeak.setPeakingEq(sampleRate, Math.min(MID_FREQ, maxFreq * 0.8), MID_Q, MID_GAIN_DB);
        configuredSampleRate = sampleRate;
    }

    private float nextFloat01() {
        int x = rngState;
        x ^= x << 13;
        x ^= x >>> 17;
        x ^= x << 5;
        rngState = x;
        return (x & 0x7FFFFFFF) * (1.0f / 2147483647.0f);
    }

    private float nextFloatSigned() {
        int x = rngState;
        x ^= x << 13;
        x ^= x >>> 17;
        x ^= x << 5;
        rngState = x;
        return ((x & 0xFFFF) * (2.0f / 65535.0f)) - 1.0f;
    }

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : Math.min(1.0f, v);
    }

    /**
     * Direct Form II Transposed 2nd-order Biquad filter (RBJ Audio EQ Cookbook).
     */
    private static final class Biquad {
        private float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
        private float a1 = 0.0f, a2 = 0.0f;
        private float z1 = 0.0f, z2 = 0.0f;

        void reset() {
            z1 = 0.0f;
            z2 = 0.0f;
        }

        float process(float x) {
            float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }

        void setHighPass(double sampleRate, double freq, double q) {
            double w0 = 2.0 * Math.PI * freq / sampleRate;
            double cosW0 = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            double a0 = 1.0 + alpha;
            this.b0 = (float) (((1.0 + cosW0) * 0.5) / a0);
            this.b1 = (float) (-(1.0 + cosW0) / a0);
            this.b2 = (float) (((1.0 + cosW0) * 0.5) / a0);
            this.a1 = (float) ((-2.0 * cosW0) / a0);
            this.a2 = (float) ((1.0 - alpha) / a0);
        }

        void setLowPass(double sampleRate, double freq, double q) {
            double w0 = 2.0 * Math.PI * freq / sampleRate;
            double cosW0 = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            double a0 = 1.0 + alpha;
            this.b0 = (float) (((1.0 - cosW0) * 0.5) / a0);
            this.b1 = (float) ((1.0 - cosW0) / a0);
            this.b2 = (float) (((1.0 - cosW0) * 0.5) / a0);
            this.a1 = (float) ((-2.0 * cosW0) / a0);
            this.a2 = (float) ((1.0 - alpha) / a0);
        }

        void setPeakingEq(double sampleRate, double freq, double q, double gainDb) {
            double a = Math.pow(10.0, gainDb / 40.0);
            double w0 = 2.0 * Math.PI * freq / sampleRate;
            double cosW0 = Math.cos(w0);
            double alpha = Math.sin(w0) / (2.0 * q);
            double a0 = 1.0 + alpha / a;
            this.b0 = (float) ((1.0 + alpha * a) / a0);
            this.b1 = (float) ((-2.0 * cosW0) / a0);
            this.b2 = (float) ((1.0 - alpha * a) / a0);
            this.a1 = (float) ((-2.0 * cosW0) / a0);
            this.a2 = (float) ((1.0 - alpha / a) / a0);
        }
    }
}
