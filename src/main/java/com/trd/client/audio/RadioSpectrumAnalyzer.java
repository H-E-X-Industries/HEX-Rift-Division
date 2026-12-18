package com.trd.client.audio;

/**
 * Pure-Java, zero-allocation 512-point radix-2 Cooley-Tukey FFT spectrum analyzer
 * for the Portable Radio GUI 7-band LED equalizer.
 * <p>
 * Maps Hann-windowed mono PCM samples into 7 perceptually spaced logarithmic frequency bands
 * (40 Hz – 14 kHz) with Parseval-calibrated dB compression (-55 dB .. -4 dB) and subtle
 * high-frequency tilt compensation.
 */
public final class RadioSpectrumAnalyzer {

    public static final int FFT_SIZE = 512;
    public static final int HALF_SIZE = FFT_SIZE / 2;
    public static final int BAND_COUNT = 7;
    public static final int FRAMES_PER_CHUNK = 8;

    private static final float[] BAND_LOW_HZ = {
            40.0f, 110.0f, 250.0f, 550.0f, 1200.0f, 2600.0f, 6000.0f
    };
    private static final float[] BAND_HIGH_HZ = {
            110.0f, 250.0f, 550.0f, 1200.0f, 2600.0f, 6000.0f, 14000.0f
    };
    // Subtle high-frequency tilt compensation (dB) for typical music / MP3 / AAC spectral roll-off
    private static final float[] BAND_TILT_DB = {
            -2.0f, -1.0f, 0.0f, 0.8f, 1.8f, 3.2f, 5.2f
    };

    private static final float MIN_DB = -55.0f;
    private static final float MAX_DB = -4.0f;
    private static final float INV_DB_SPAN = 1.0f / (MAX_DB - MIN_DB);
    private static final float INV_INT16 = 1.0f / 32768.0f;

    private static final float[] HANN_WINDOW = new float[FFT_SIZE];
    private static final float PARSEVAL_SCALE;
    private static final int[] BIT_REVERSE = new int[FFT_SIZE];
    private static final float[] TWIDDLE_COS = new float[HALF_SIZE];
    private static final float[] TWIDDLE_SIN = new float[HALF_SIZE];

    static {
        double energySum = 0.0;
        for (int i = 0; i < FFT_SIZE; i++) {
            float w = (float) (0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (FFT_SIZE - 1))));
            HANN_WINDOW[i] = w;
            energySum += (double) w * w;
        }
        PARSEVAL_SCALE = (float) (2.0 / (FFT_SIZE * energySum));

        int bits = Integer.numberOfTrailingZeros(FFT_SIZE);
        for (int i = 0; i < FFT_SIZE; i++) {
            BIT_REVERSE[i] = Integer.reverse(i) >>> (32 - bits);
        }

        for (int k = 0; k < HALF_SIZE; k++) {
            double angle = -2.0 * Math.PI * k / FFT_SIZE;
            TWIDDLE_COS[k] = (float) Math.cos(angle);
            TWIDDLE_SIN[k] = (float) Math.sin(angle);
        }
    }

    // Pre-allocated per-instance scratch buffers (zero heap allocations on hot path)
    private final float[] real = new float[FFT_SIZE];
    private final float[] imag = new float[FFT_SIZE];
    private final float[] power = new float[HALF_SIZE];
    private final int[] bandStartBin = new int[BAND_COUNT];
    private final int[] bandEndBin = new int[BAND_COUNT];
    private int cachedSampleRate = -1;

    /**
     * Analyzes a mono 16-bit PCM chunk (~100 ms) into {@code outFrames.length} evenly spaced
     * 512-point FFT spectrum snapshots, each containing 7 normalized band amplitudes in [0.0f .. 1.0f].
     */
    public void analyzeChunkFrames(short[] mono, int sampleRate, float[][] outFrames) {
        int frameCount = outFrames.length;
        if (frameCount == 0) return;
        if (mono == null || mono.length == 0 || sampleRate <= 0) {
            for (int f = 0; f < frameCount; f++) {
                float[] dst = outFrames[f];
                for (int b = 0; b < BAND_COUNT; b++) dst[b] = 0.0f;
            }
            return;
        }

        int n = mono.length;
        if (n <= FFT_SIZE) {
            analyzeWindow(mono, 0, n, sampleRate, outFrames[0]);
            for (int f = 1; f < frameCount; f++) {
                System.arraycopy(outFrames[0], 0, outFrames[f], 0, BAND_COUNT);
            }
            return;
        }

        int maxStart = n - FFT_SIZE;
        for (int f = 0; f < frameCount; f++) {
            int start = (frameCount == 1) ? (maxStart >> 1) : (f * maxStart) / (frameCount - 1);
            analyzeWindow(mono, start, FFT_SIZE, sampleRate, outFrames[f]);
        }
    }

    /**
     * Runs a Hann-windowed 512-point FFT on {@code mono[offset .. offset + length)} and maps
     * the magnitude spectrum into 7 logarithmic frequency bands in [0.0f .. 1.0f].
     */
    public void analyzeWindow(short[] mono, int offset, int length, int sampleRate, float[] out7) {
        if (mono == null || length <= 0 || sampleRate <= 0) {
            for (int b = 0; b < BAND_COUNT; b++) out7[b] = 0.0f;
            return;
        }

        if (sampleRate != cachedSampleRate) {
            updateBandBins(sampleRate);
        }

        int count = Math.min(FFT_SIZE, Math.min(length, mono.length - offset));
        if (count <= 0) {
            for (int b = 0; b < BAND_COUNT; b++) out7[b] = 0.0f;
            return;
        }

        // Remove window DC mean so DC offset never leaks into Band 0 (sub-bass)
        float sum = 0.0f;
        for (int i = 0; i < count; i++) {
            sum += mono[offset + i];
        }
        float mean = sum / count;

        // Bit-reversed copy with Hann windowing and [-1, 1] normalization (zero-pad tail if < 512)
        for (int i = 0; i < count; i++) {
            float sample = (mono[offset + i] - mean) * INV_INT16;
            int rev = BIT_REVERSE[i];
            real[rev] = sample * HANN_WINDOW[i];
            imag[rev] = 0.0f;
        }
        for (int i = count; i < FFT_SIZE; i++) {
            int rev = BIT_REVERSE[i];
            real[rev] = 0.0f;
            imag[rev] = 0.0f;
        }

        // In-place iterative radix-2 Cooley-Tukey FFT using precomputed twiddle tables
        for (int len = 2; len <= FFT_SIZE; len <<= 1) {
            int halfLen = len >> 1;
            int twiddleStride = FFT_SIZE / len;
            for (int i = 0; i < FFT_SIZE; i += len) {
                for (int j = 0; j < halfLen; j++) {
                    int twIdx = j * twiddleStride;
                    float wr = TWIDDLE_COS[twIdx];
                    float wi = TWIDDLE_SIN[twIdx];

                    int idxEven = i + j;
                    int idxOdd = idxEven + halfLen;
                    float oddR = real[idxOdd];
                    float oddI = imag[idxOdd];

                    float tr = oddR * wr - oddI * wi;
                    float ti = oddR * wi + oddI * wr;

                    float evenR = real[idxEven];
                    float evenI = imag[idxEven];

                    real[idxEven] = evenR + tr;
                    imag[idxEven] = evenI + ti;
                    real[idxOdd] = evenR - tr;
                    imag[idxOdd] = evenI - ti;
                }
            }
        }

        // Single-sided Parseval-normalized power spectrum (bins 1 .. HALF_SIZE - 1)
        power[0] = 0.0f;
        for (int k = 1; k < HALF_SIZE; k++) {
            float r = real[k];
            float im = imag[k];
            power[k] = (r * r + im * im) * PARSEVAL_SCALE;
        }

        // Integrate per-band RMS power, apply dB compression + subtle high-frequency tilt
        for (int b = 0; b < BAND_COUNT; b++) {
            int k0 = bandStartBin[b];
            int k1 = bandEndBin[b];
            float bandPower = 0.0f;
            for (int k = k0; k <= k1; k++) {
                bandPower += power[k];
            }
            if (bandPower <= 1.0e-12f) {
                out7[b] = 0.0f;
                continue;
            }
            float rms = (float) Math.sqrt(bandPower);
            float db = (float) (20.0 * Math.log10(rms + 1.0e-7)) + BAND_TILT_DB[b];
            float norm = (db - MIN_DB) * INV_DB_SPAN;
            out7[b] = norm <= 0.0f ? 0.0f : (norm >= 1.0f ? 1.0f : norm);
        }
    }

    private void updateBandBins(int sampleRate) {
        cachedSampleRate = sampleRate;
        float binHz = (float) sampleRate / (float) FFT_SIZE;
        int maxBin = HALF_SIZE - 1;

        for (int b = 0; b < BAND_COUNT; b++) {
            float lo = BAND_LOW_HZ[b];
            float hi = BAND_HIGH_HZ[b];
            int first = -1;
            int last = -1;
            for (int k = 1; k <= maxBin; k++) {
                float freq = k * binHz;
                boolean inBand = (b == BAND_COUNT - 1) ? (freq >= lo && freq <= hi) : (freq >= lo && freq < hi);
                if (inBand) {
                    if (first < 0) first = k;
                    last = k;
                }
            }
            if (first < 0) {
                int nearest = Math.round(0.5f * (lo + hi) / binHz);
                nearest = Math.max(1, Math.min(maxBin, nearest));
                first = nearest;
                last = nearest;
            }
            bandStartBin[b] = first;
            bandEndBin[b] = last;
        }
    }
}
