package com.trd.client.audio;

import com.trd.main.MainRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Optional;

/**
 * Lazy client-side cache that decodes real recorded CC0 OGG Vorbis radio samples
 * (tuning_static.ogg and interference_loop.ogg) once via LWJGL STBVorbis from Minecraft's ResourceManager.
 * <p>
 * Uses {@code stb_vorbis_open_memory} + {@code stb_vorbis_get_samples_short_interleaved} + {@code stb_vorbis_close}
 * so STB manages its own C-stdlib allocations internally while the encoded input ByteBuffer is allocated/freed
 * exclusively with matched {@code MemoryUtil.memAlloc} / {@code MemoryUtil.memFree} pairs (avoiding any
 * jemalloc vs. C-stdlib allocator mismatch).
 */
public final class PortableRadioSoundBank {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-PortableRadio");

    private static final ResourceLocation TUNING_STATIC_RL =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "sounds/block/radio/tuning_static.ogg");
    private static final ResourceLocation INTERFERENCE_LOOP_RL =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "sounds/block/radio/interference_loop.ogg");

    private static final short[] EMPTY_SHORT = new short[0];
    private static final float[] EMPTY_FLOAT = new float[0];
    private static final int MAX_DECODE_FRAMES = 44100 * 30; // 30s safety cap

    private static volatile boolean loaded = false;
    private static short[] tuningStaticPcm = EMPTY_SHORT;
    private static int tuningStaticSampleRate = 44100;
    private static float[] interferenceLoopPcm = EMPTY_FLOAT;
    private static int interferenceSampleRate = 44100;

    private PortableRadioSoundBank() {}

    public static void ensureLoaded() {
        if (loaded) return;
        synchronized (PortableRadioSoundBank.class) {
            if (loaded) return;
            DecodedMono tuning = decodeOggResource(TUNING_STATIC_RL);
            if (tuning != null && tuning.pcm.length > 0 && tuning.sampleRate > 0) {
                tuningStaticPcm = tuning.pcm;
                tuningStaticSampleRate = tuning.sampleRate;
            } else {
                tuningStaticPcm = EMPTY_SHORT;
                tuningStaticSampleRate = 44100;
            }

            DecodedMono interference = decodeOggResource(INTERFERENCE_LOOP_RL);
            if (interference != null && interference.pcm.length > 0 && interference.sampleRate > 0) {
                float[] flt = new float[interference.pcm.length];
                for (int i = 0; i < interference.pcm.length; i++) {
                    flt[i] = interference.pcm[i] * (1.0f / 32768.0f);
                }
                interferenceLoopPcm = flt;
                interferenceSampleRate = interference.sampleRate;
            } else {
                interferenceLoopPcm = EMPTY_FLOAT;
                interferenceSampleRate = 44100;
            }

            loaded = true;
            LOGGER.info("Loaded PortableRadio OGG samples via STBVorbis: tuning_static={} samples @ {} Hz, interference_loop={} samples @ {} Hz",
                    tuningStaticPcm.length, tuningStaticSampleRate,
                    interferenceLoopPcm.length, interferenceSampleRate);
        }
    }

    public static short[] getTuningStaticPcm() {
        ensureLoaded();
        return tuningStaticPcm;
    }

    public static int getTuningStaticSampleRate() {
        ensureLoaded();
        return tuningStaticSampleRate;
    }

    public static float[] getInterferenceLoopPcm() {
        ensureLoaded();
        return interferenceLoopPcm;
    }

    public static int getInterferenceSampleRate() {
        ensureLoaded();
        return interferenceSampleRate;
    }

    private record DecodedMono(short[] pcm, int sampleRate) {}

    private static DecodedMono decodeOggResource(ResourceLocation rl) {
        ByteBuffer encoded = null;
        long decoder = 0L;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getResourceManager() == null) {
                return null;
            }
            Optional<Resource> resOpt = mc.getResourceManager().getResource(rl);
            if (resOpt.isEmpty()) {
                LOGGER.warn("PortableRadio audio resource not found: {}", rl);
                return null;
            }
            byte[] rawBytes;
            try (InputStream in = resOpt.get().open()) {
                rawBytes = in.readAllBytes();
            }
            if (rawBytes.length < 16) {
                LOGGER.warn("PortableRadio audio resource too small: {}", rl);
                return null;
            }

            encoded = MemoryUtil.memAlloc(rawBytes.length);
            encoded.put(rawBytes).flip();

            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer errorBuf = stack.mallocInt(1);
                decoder = STBVorbis.stb_vorbis_open_memory(encoded, errorBuf, null);
                if (decoder == 0L) {
                    LOGGER.warn("STBVorbis failed to open {} (error={})", rl, errorBuf.get(0));
                    return null;
                }

                STBVorbisInfo info = STBVorbisInfo.malloc(stack);
                STBVorbis.stb_vorbis_get_info(decoder, info);
                int channels = Math.max(1, info.channels());
                int sampleRate = info.sample_rate();
                int totalFrames = STBVorbis.stb_vorbis_stream_length_in_samples(decoder);
                if (sampleRate <= 0 || totalFrames <= 0 || totalFrames > MAX_DECODE_FRAMES) {
                    LOGGER.warn("Invalid OGG metadata for {}: sr={}, ch={}, frames={}", rl, sampleRate, channels, totalFrames);
                    return null;
                }

                short[] interleaved = new short[totalFrames * channels];
                int framesDecoded = STBVorbis.stb_vorbis_get_samples_short_interleaved(decoder, channels, interleaved);
                if (framesDecoded <= 0) {
                    LOGGER.warn("STBVorbis decoded 0 frames from {}", rl);
                    return null;
                }

                short[] mono = new short[framesDecoded];
                if (channels == 1) {
                    System.arraycopy(interleaved, 0, mono, 0, framesDecoded);
                } else {
                    for (int i = 0; i < framesDecoded; i++) {
                        int sum = 0;
                        int base = i * channels;
                        for (int c = 0; c < channels; c++) {
                            sum += interleaved[base + c];
                        }
                        mono[i] = (short) (sum / channels);
                    }
                }
                return new DecodedMono(mono, sampleRate);
            }
        } catch (Throwable t) {
            LOGGER.warn("Failed to decode PortableRadio sample {}: {}", rl, t.toString());
            return null;
        } finally {
            if (decoder != 0L) {
                STBVorbis.stb_vorbis_close(decoder);
            }
            if (encoded != null) {
                MemoryUtil.memFree(encoded);
            }
        }
    }
}
