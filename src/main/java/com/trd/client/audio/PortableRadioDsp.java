package com.trd.client.audio;

/**
 * Stateful, zero-allocation per-stream real-time PCM DSP processor for the Portable Radio.
 * <p>
 * Features:
 * <ul>
 *     <li>Compact portable speaker timbre: 2nd-order HPF (220 Hz, Q=0.707) + LPF (5500 Hz, Q=0.707)
 *         + mid-range peaking boost (1400 Hz, +2.5 dB, Q=0.9) + gentle tanh soft saturation + wet/dry mix.</li>
 *     <li>Real recorded low-battery radio interference (< 15% power, quantized 0..10): mixes in the cached
 *         STBVorbis-decoded {@code interference_loop.ogg} sample via linear interpolation (sample-rate matched,
 *         randomized per-radio start phase) routed through the speaker EQ, plus brief 8-18ms signal dips near 0%.</li>
 *     <li>Smooth 80ms cosine fade-in after real recorded {@code tuning_static.ogg} playback.</li>
 * </ul>
 */
public final class PortableRadioDsp {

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

    // Fast zero-allocation PRNG (xorshift32) used only for randomized phase start & near-0% power micro-dips
    private int rngState;

    // Real recorded interference_loop.ogg fractional playback cursor (randomized per radio so radios never phase-sync)
    private double interferencePhase = 0.0;
    private boolean interferencePhaseSeeded = false;

    // Near-0% power micro-dropout state (zero allocations)
    private int dipSamplesRemaining = 0;
    private float dipGain = 1.0f;

    // Smooth fade-in ramp for the first incoming audio chunk after tuning static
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
     * Applies portable speaker timbre, real recorded low-battery radio interference/dips,
     * and optional post-static fade-in directly in-place on 16-bit mono PCM samples (strictly zero heap allocations).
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

        float[] loopPcm = null;
        int loopLen = 0;
        double phaseStep = 1.0;
        float noiseGain = 0.0f;
        float dipProb = 0.0f;
        float dipRampStep = 1.0f;

        if (doCrackle) {
            float intensity = clampedLow * 0.1f; // 0.1 .. 1.0
            loopPcm = PortableRadioSoundBank.getInterferenceLoopPcm();
            loopLen = loopPcm.length;
            if (loopLen > 1) {
                if (!interferencePhaseSeeded) {
                    interferencePhase = nextFloat01() * (loopLen - 1);
                    interferencePhaseSeeded = true;
                }
                phaseStep = (double) PortableRadioSoundBank.getInterferenceSampleRate() / (double) sampleRate;
                // Progressive blend of recorded radio static/crackle (subtle at 14%, pronounced near 1%)
                noiseGain = 0.055f * intensity + 0.245f * intensity * intensity;
            }

            float invSr = 1.0f / sampleRate;
            // Near-empty (level >= 8, <= 3% power): occasional brief 8-18ms power dips
            if (clampedLow >= 8) {
                dipProb = (0.7f + (clampedLow - 8) * 0.75f) * invSr;
            }
            dipRampStep = 1.0f / Math.max(1.0f, sampleRate * 0.002f); // 2ms smooth ramp
        }

        double phase = interferencePhase;

        for (int i = 0; i < n; i++) {
            float dry = mono[i] * (1.0f / 32768.0f);
            float signal = dry;
            float addedStatic = 0.0f;

            if (doCrackle) {
                // Occasional brief power micro-dips near 0% FE
                if (dipSamplesRemaining > 0) {
                    dipSamplesRemaining--;
                    dipGain = Math.max(0.14f, dipGain - dipRampStep);
                } else {
                    if (dipProb > 0.0f && nextFloat01() < dipProb) {
                        int minDip = Math.max(1, (sampleRate * 8) / 1000);
                        int spanDip = Math.max(1, (sampleRate * 10) / 1000);
                        dipSamplesRemaining = minDip + (int) (nextFloat01() * spanDip);
                    }
                    dipGain = Math.min(1.0f, dipGain + dipRampStep);
                }
                signal *= dipGain;

                // Sample real recorded interference_loop.ogg with fractional linear interpolation
                if (loopLen > 1) {
                    int idx0 = (int) phase;
                    if (idx0 >= loopLen) idx0 -= loopLen;
                    float frac = (float) (phase - idx0);
                    int idx1 = idx0 + 1;
                    if (idx1 >= loopLen) idx1 = 0;
                    float sample = loopPcm[idx0] + (loopPcm[idx1] - loopPcm[idx0]) * frac;
                    addedStatic = sample * noiseGain;

                    phase += phaseStep;
                    if (phase >= loopLen) {
                        phase -= loopLen;
                    }
                }
            }

            // Inject interference BEFORE compact speaker EQ so static inherits speaker coloration
            float inSample = signal + addedStatic;
            float out;

            if (doFilter) {
                float y = hpf.process(inSample);
                y = lpf.process(y);
                y = midPeak.process(y);
                float wet = (float) Math.tanh(y * SAT_DRIVE) * SAT_TRIM;
                out = inSample + mix * (wet - inSample);
            } else {
                out = inSample;
            }

            // Smooth cosine crossfade-in right after tuning static
            if (fadeInPos < fadeInTotalSamples) {
                float t = (float) fadeInPos / (float) fadeInTotalSamples;
                float fadeGain = 0.5f - 0.5f * (float) Math.cos(Math.PI * t);
                out *= fadeGain;
                fadeInPos++;
            }

            if (out > 0.9999f) out = 0.9999f;
            else if (out < -0.9999f) out = -0.9999f;
            mono[i] = (short) (out * 32767.0f);
        }

        interferencePhase = phase;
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
