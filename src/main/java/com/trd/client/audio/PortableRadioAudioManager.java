package com.trd.client.audio;

import com.trd.api.capabilities.config.ModClientConfig;
import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import com.trd.main.MainRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side 3D OpenAL streaming audio manager for Portable Radio blocks.
 * - Strictly 16-bit MONO PCM (AL_FORMAT_MONO16) for crisp OpenAL 3D directional panning.
 * - Max audible range = 20.0 blocks with smooth attenuation reaching true 0.0 gain at >= 20.0 blocks.
 * - Auto-attaches within 24 blocks, auto-releases beyond 32 blocks, and cleans up on stop/break/unload/disconnect.
 * - All OpenAL calls execute safely on the main client thread; network + decoding run on daemon worker threads.
 * - Computes real-time 3-band (Low / Mid / High) PCM visualizer energy for the GUI LED equalizer.
 */
@EventBusSubscriber(modid = MainRegistry.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class PortableRadioAudioManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-PortableRadio");

    public static final float MAX_AUDIBLE_DISTANCE = 20.0f;
    private static final float REF_DISTANCE = 2.0f;
    private static final double ATTACH_DISTANCE_SQ = 24.0 * 24.0;
    private static final double DETACH_DISTANCE_SQ = 32.0 * 32.0;
    private static final int AL_BUFFER_RING_SIZE = 8;
    private static final int PCM_QUEUE_CAPACITY = 12;

    private static final Set<BlockPos> TRACKED_RADIOS = ConcurrentHashMap.newKeySet();
    private static final Map<BlockPos, RadioSession> SESSIONS = new ConcurrentHashMap<>();
    private static final Map<BlockPos, PlaybackWatch> PLAYBACK_WATCH = new ConcurrentHashMap<>();

    // Shared client-thread scratch buffer for 300ms analog tuning static synthesis (zero per-trigger allocation)
    private static final short[] TUNING_STATIC_SCRATCH = new short[PortableRadioDsp.TUNING_STATIC_SAMPLES];

    private static final class PlaybackWatch {
        boolean wasPlaying;
        String lastUrl;

        PlaybackWatch(boolean wasPlaying, String lastUrl) {
            this.wasPlaying = wasPlaying;
            this.lastUrl = lastUrl;
        }
    }

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(PortableRadioAudioManager::shutdownWorkersOnly, "TRD-Radio-Shutdown"));
    }

    private PortableRadioAudioManager() {}

    /** Called by PortableRadioBlockEntity on client load / sync packet arrival. */
    public static void trackRadio(BlockPos pos) {
        TRACKED_RADIOS.add(pos.immutable());
    }

    /** Called by PortableRadioBlockEntity when removed or unloaded on client. */
    public static void untrackRadio(BlockPos pos) {
        TRACKED_RADIOS.remove(pos);
        PLAYBACK_WATCH.remove(pos);
        RadioSession session = SESSIONS.remove(pos);
        if (session != null) {
            session.stopWorker();
            Minecraft mc = Minecraft.getInstance();
            if (mc.isSameThread()) {
                session.releaseOpenAL();
            } else {
                mc.execute(session::releaseOpenAL);
            }
        }
    }

    /**
     * Live 3-band equalizer levels [low, mid, high] in [0.0f .. 1.0f] for the given radio block.
     * Writes into caller-provided float[3] buffer (zero per-frame heap allocation).
     */
    public static void fillEqualizerLevels(BlockPos pos, float[] out3) {
        RadioSession session = SESSIONS.get(pos);
        if (session == null) {
            out3[0] = 0.0f;
            out3[1] = 0.0f;
            out3[2] = 0.0f;
            return;
        }
        out3[0] = session.eqLow;
        out3[1] = session.eqMid;
        out3[2] = session.eqHigh;
    }

    public static boolean isBufferingOrPlaying(BlockPos pos) {
        RadioSession s = SESSIONS.get(pos);
        return s != null && s.running.get();
    }

    public static String getLastError(BlockPos pos) {
        RadioSession s = SESSIONS.get(pos);
        return s != null ? s.lastError : null;
    }

    public static void stopAll() {
        TRACKED_RADIOS.clear();
        PLAYBACK_WATCH.clear();
        for (RadioSession s : SESSIONS.values()) {
            s.stopWorker();
            s.releaseOpenAL();
        }
        SESSIONS.clear();
    }

    private static void shutdownWorkersOnly() {
        for (RadioSession s : SESSIONS.values()) {
            s.stopWorker();
        }
    }

    // ==================== CLIENT LIFECYCLE EVENTS ====================

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null || mc.player == null) {
            if (!SESSIONS.isEmpty()) stopAll();
            return;
        }

        Vec3 camPos = mc.gameRenderer.getMainCamera().getPosition();
        float masterVol = mc.options.getSoundSourceVolume(SoundSource.MASTER);
        float recordsVol = mc.options.getSoundSourceVolume(SoundSource.RECORDS);
        boolean paused = mc.isPaused();

        // 1. Scan tracked radio BlockEntities to attach/update/detach streams
        Iterator<BlockPos> it = TRACKED_RADIOS.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (!level.isLoaded(pos)) {
                stopAndRemove(pos);
                PLAYBACK_WATCH.remove(pos);
                it.remove();
                continue;
            }
            if (!(level.getBlockEntity(pos) instanceof PortableRadioBlockEntity radio)) {
                stopAndRemove(pos);
                PLAYBACK_WATCH.remove(pos);
                it.remove();
                continue;
            }

            double dx = (pos.getX() + 0.5) - camPos.x;
            double dy = (pos.getY() + 0.35) - camPos.y;
            double dz = (pos.getZ() + 0.5) - camPos.z;
            double distSq = dx * dx + dy * dy + dz * dz;

            String currentUrl = radio.getStreamUrl();
            boolean shouldPlay = radio.isPlaying()
                    && radio.getEnergyStored() > 0
                    && PortableRadioStreamDecoder.isValidHttpUrl(currentUrl);

            // Detect real stopped->playing or station-switch transitions for analog tuning static
            PlaybackWatch watch = PLAYBACK_WATCH.get(pos);
            boolean triggerTuningStatic = false;
            if (watch == null) {
                PLAYBACK_WATCH.put(pos, new PlaybackWatch(shouldPlay, currentUrl));
            } else {
                if (shouldPlay && (!watch.wasPlaying || !currentUrl.equals(watch.lastUrl))) {
                    triggerTuningStatic = true;
                }
                watch.wasPlaying = shouldPlay;
                watch.lastUrl = currentUrl;
            }

            RadioSession existing = SESSIONS.get(pos);
            if (!shouldPlay || distSq > DETACH_DISTANCE_SQ) {
                if (existing != null) {
                    stopAndRemove(pos);
                }
                continue;
            }

            if (existing == null) {
                if (distSq <= ATTACH_DISTANCE_SQ) {
                    RadioSession created = new RadioSession(pos, currentUrl, triggerTuningStatic);
                    SESSIONS.put(pos, created);
                    created.startWorker();
                    existing = created;
                }
            } else if (!existing.url.equals(currentUrl)) {
                stopAndRemove(pos);
                if (distSq <= ATTACH_DISTANCE_SQ) {
                    RadioSession created = new RadioSession(pos, currentUrl, true);
                    SESSIONS.put(pos, created);
                    created.startWorker();
                    existing = created;
                } else {
                    existing = null;
                }
            }

            if (existing != null) {
                float dist = (float) Math.sqrt(distSq);
                float distGain;
                if (dist >= MAX_AUDIBLE_DISTANCE) {
                    distGain = 0.0f;
                } else if (dist <= REF_DISTANCE) {
                    distGain = 1.0f;
                } else {
                    float t = 1.0f - (dist - REF_DISTANCE) / (MAX_AUDIBLE_DISTANCE - REF_DISTANCE);
                    distGain = (float) Math.pow(Math.max(0.0f, t), 1.25);
                }

                float effectiveRadioVol = radio.isMuted() ? 0.0f : radio.getVolume();
                float finalGain = paused ? 0.0f : (effectiveRadioVol * masterVol * recordsVol * distGain);
                existing.tickOpenAL(finalGain, paused || effectiveRadioVol <= 0.001f, radio.getLowPowerLevel());
            }
        }

        // 2. Safety sweep for any orphan session not in TRACKED_RADIOS
        Iterator<Map.Entry<BlockPos, RadioSession>> sit = SESSIONS.entrySet().iterator();
        while (sit.hasNext()) {
            Map.Entry<BlockPos, RadioSession> entry = sit.next();
            if (!TRACKED_RADIOS.contains(entry.getKey())) {
                entry.getValue().stopWorker();
                entry.getValue().releaseOpenAL();
                sit.remove();
            }
        }
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (!event.getLevel().isClientSide()) return;
        int cx = event.getChunk().getPos().x;
        int cz = event.getChunk().getPos().z;
        Iterator<BlockPos> it = TRACKED_RADIOS.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if ((pos.getX() >> 4) == cx && (pos.getZ() >> 4) == cz) {
                stopAndRemove(pos);
                PLAYBACK_WATCH.remove(pos);
                it.remove();
            }
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            stopAll();
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        stopAll();
    }

    private static void stopAndRemove(BlockPos pos) {
        RadioSession s = SESSIONS.remove(pos);
        if (s != null) {
            s.stopWorker();
            s.releaseOpenAL();
        }
    }

    // ==================== STREAM SESSION & REAL-TIME 3-BAND EQ ====================

    private record PcmChunk(short[] mono, int sampleRate, float low, float mid, float high) {}

    private static final class RadioSession {
        final BlockPos pos;
        final String url;
        final AtomicBoolean running = new AtomicBoolean(false);
        final ArrayBlockingQueue<PcmChunk> queue = new ArrayBlockingQueue<>(PCM_QUEUE_CAPACITY);

        private Thread worker;
        private int alSource = 0;
        private int[] alBuffers = null;
        private final int[] freeBuffers = new int[AL_BUFFER_RING_SIZE];
        private int freeBufferCount = 0;
        private boolean alInitialized = false;
        private long lastRestartAttemptMs = 0L;

        // Real-time 3-band equalizer state (smoothed, volatile for GUI thread read)
        volatile float eqLow = 0.0f;
        volatile float eqMid = 0.0f;
        volatile float eqHigh = 0.0f;
        volatile String lastError = null;

        // Lightweight 1st-order IIR crossover filter state (worker thread only, on clean music PCM)
        private float lpLowState = 0.0f;
        private float lpMidState = 0.0f;

        // Per-stream zero-allocation DSP processor + reusable native upload buffer (client thread only)
        private final PortableRadioDsp dsp;
        private ByteBuffer uploadScratch = null;
        private boolean pendingTuningStatic;
        private boolean staticOnlyPlaying = false;

        RadioSession(BlockPos pos, String url, boolean triggerTuningStatic) {
            this.pos = pos.immutable();
            this.url = url;
            this.dsp = new PortableRadioDsp(pos.hashCode() ^ (int) System.nanoTime());
            this.pendingTuningStatic = triggerTuningStatic;
        }

        void startWorker() {
            if (!running.compareAndSet(false, true)) return;
            lastError = null;
            worker = new Thread(this::decodeLoop, "TRD-Radio-" + pos.getX() + "_" + pos.getY() + "_" + pos.getZ());
            worker.setDaemon(true);
            worker.start();
        }

        void stopWorker() {
            running.set(false);
            if (worker != null) {
                worker.interrupt();
                worker = null;
            }
            queue.clear();
            eqLow = 0.0f;
            eqMid = 0.0f;
            eqHigh = 0.0f;
        }

        private void decodeLoop() {
            while (running.get()) {
                try {
                    PortableRadioStreamDecoder.streamUrl(url, running, (mono, rate) -> {
                        if (!running.get()) return false;
                        float[] bands = computeThreeBandEnergy(mono, rate);
                        PcmChunk chunk = new PcmChunk(mono, rate, bands[0], bands[1], bands[2]);
                        queue.put(chunk);
                        return running.get();
                    });
                    // Clean EOF on non-live track (e.g., short MP3/WAV): pause briefly then loop if still playing
                    if (running.get()) {
                        Thread.sleep(600L);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ex) {
                    lastError = ex.getMessage();
                    LOGGER.debug("PortableRadio stream error at {} ({}): {}", pos, url, ex.getMessage());
                    if (!running.get()) break;
                    try {
                        // Gentle reconnect backoff on transient network glitch
                        Thread.sleep(3000L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        /**
         * Fast 3-band crossover energy detector:
         * - Low  (< 260 Hz)
         * - Mid  (260 Hz .. 2400 Hz)
         * - High (> 2400 Hz)
         */
        private float[] computeThreeBandEnergy(short[] mono, int sampleRate) {
            int n = mono.length;
            if (n == 0 || sampleRate <= 0) return new float[]{0f, 0f, 0f};

            float dt = 1.0f / sampleRate;
            float aLow = (float) (1.0 - Math.exp(-2.0 * Math.PI * 260.0 * dt));
            float aMid = (float) (1.0 - Math.exp(-2.0 * Math.PI * 2400.0 * dt));

            double sumLow = 0.0, sumMid = 0.0, sumHigh = 0.0;
            float lpL = lpLowState;
            float lpM = lpMidState;

            for (int i = 0; i < n; i++) {
                float x = mono[i] * (1.0f / 32768.0f);
                lpL += aLow * (x - lpL);
                lpM += aMid * (x - lpM);
                float low = lpL;
                float mid = lpM - lpL;
                float high = x - lpM;
                sumLow += low * low;
                sumMid += mid * mid;
                sumHigh += high * high;
            }
            lpLowState = lpL;
            lpMidState = lpM;

            float rmsLow = (float) Math.sqrt(sumLow / n);
            float rmsMid = (float) Math.sqrt(sumMid / n);
            float rmsHigh = (float) Math.sqrt(sumHigh / n);

            // Perceptual scaling so typical music spans 2..6 LED bars cleanly
            float vLow = clamp01((float) Math.pow(rmsLow * 4.2, 0.72));
            float vMid = clamp01((float) Math.pow(rmsMid * 5.2, 0.72));
            float vHigh = clamp01((float) Math.pow(rmsHigh * 8.5, 0.72));
            return new float[]{vLow, vMid, vHigh};
        }

        private static float clamp01(float v) {
            return v < 0.0f ? 0.0f : Math.min(1.0f, v);
        }

        void tickOpenAL(float gain, boolean mutedOrPaused, int lowPowerLevel) {
            if (!ensureOpenAL()) {
                decayEq();
                return;
            }

            // Update 3D position & smooth distance-attenuated gain
            AL10.alSource3f(alSource, AL10.AL_POSITION, pos.getX() + 0.5f, pos.getY() + 0.35f, pos.getZ() + 0.5f);
            AL10.alSourcef(alSource, AL10.AL_GAIN, Math.max(0.0f, gain));

            // 0. Enqueue instant 300ms analog tuning static burst on PLAY / station switch
            if (pendingTuningStatic) {
                pendingTuningStatic = false;
                if (ModClientConfig.isRadioTuningStaticEnabled() && !mutedOrPaused && freeBufferCount > 0) {
                    int seed = (int) System.nanoTime() ^ pos.hashCode() ^ url.hashCode();
                    PortableRadioDsp.synthesizeTuningStatic(
                            TUNING_STATIC_SCRATCH,
                            PortableRadioDsp.TUNING_STATIC_SAMPLE_RATE,
                            seed
                    );
                    int bufId = freeBuffers[--freeBufferCount];
                    uploadRawPcm(bufId, TUNING_STATIC_SCRATCH, PortableRadioDsp.TUNING_STATIC_SAMPLE_RATE);
                    AL10.alSourcePlay(alSource);
                    lastRestartAttemptMs = System.currentTimeMillis();
                    dsp.armFadeIn(80);
                    staticOnlyPlaying = true;
                }
            }

            // 1. Always unqueue finished buffers back to free pool (prevents replaying finished static bursts)
            int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
            while (processed > 0) {
                int bufId = AL10.alSourceUnqueueBuffers(alSource);
                if (freeBufferCount < AL_BUFFER_RING_SIZE) {
                    freeBuffers[freeBufferCount++] = bufId;
                }
                processed--;
            }

            // 2. Fill free buffers from decoded music PCM queue
            PcmChunk latestFed = null;
            while (freeBufferCount > 0) {
                PcmChunk next = queue.poll();
                if (next == null) break;
                int bufId = freeBuffers[--freeBufferCount];
                uploadAndQueue(bufId, next, lowPowerLevel);
                latestFed = next;
                staticOnlyPlaying = false;
            }

            // 3. Start or resume OpenAL source when music buffers are queued
            int state = AL10.alGetSourcei(alSource, AL10.AL_SOURCE_STATE);
            int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
            if (state != AL10.AL_PLAYING && queued > 0 && !mutedOrPaused && !staticOnlyPlaying) {
                // Wait for at least 2 chunks on cold start to avoid immediate underrun
                if (queued >= 2 || (System.currentTimeMillis() - lastRestartAttemptMs) > 350L) {
                    AL10.alSourcePlay(alSource);
                    lastRestartAttemptMs = System.currentTimeMillis();
                    state = AL10.AL_PLAYING;
                }
            }

            // 4. Update real-time 3-band EQ smoothing (driven by clean music signal, never peaking on static)
            if (mutedOrPaused || state != AL10.AL_PLAYING || staticOnlyPlaying) {
                decayEq();
            } else if (latestFed != null) {
                eqLow = smoothBand(eqLow, latestFed.low);
                eqMid = smoothBand(eqMid, latestFed.mid);
                eqHigh = smoothBand(eqHigh, latestFed.high);
            } else {
                // Gentle decay between chunks (~2 ticks per 100ms chunk)
                eqLow *= 0.90f;
                eqMid *= 0.90f;
                eqHigh *= 0.90f;
            }
        }

        private float smoothBand(float current, float target) {
            float alpha = target > current ? 0.65f : 0.28f;
            return current + (target - current) * alpha;
        }

        private void decayEq() {
            eqLow = eqLow < 0.02f ? 0.0f : eqLow * 0.75f;
            eqMid = eqMid < 0.02f ? 0.0f : eqMid * 0.75f;
            eqHigh = eqHigh < 0.02f ? 0.0f : eqHigh * 0.75f;
        }

        private void uploadAndQueue(int bufId, PcmChunk chunk, int lowPowerLevel) {
            short[] mono = chunk.mono;
            dsp.processInPlace(
                    mono,
                    chunk.sampleRate,
                    ModClientConfig.isRadioSpeakerFilterEnabled(),
                    ModClientConfig.radioSpeakerFilterMix(),
                    ModClientConfig.isRadioLowBatteryCrackleEnabled(),
                    lowPowerLevel
            );
            uploadRawPcm(bufId, mono, chunk.sampleRate);
        }

        private void uploadRawPcm(int bufId, short[] mono, int sampleRate) {
            int bytesNeeded = mono.length * 2;
            if (uploadScratch == null || uploadScratch.capacity() < bytesNeeded) {
                if (uploadScratch != null) {
                    MemoryUtil.memFree(uploadScratch);
                }
                uploadScratch = MemoryUtil.memAlloc(Math.max(bytesNeeded, 16384));
            }
            uploadScratch.clear();
            for (short s : mono) {
                uploadScratch.put((byte) (s & 0xFF));
                uploadScratch.put((byte) ((s >>> 8) & 0xFF));
            }
            uploadScratch.flip();
            AL10.alBufferData(bufId, AL10.AL_FORMAT_MONO16, uploadScratch, sampleRate);
            AL10.alSourceQueueBuffers(alSource, bufId);
        }

        private boolean ensureOpenAL() {
            if (alInitialized) {
                if (ALC10.alcGetCurrentContext() == 0L || !AL10.alIsSource(alSource)) {
                    alInitialized = false;
                    alSource = 0;
                    alBuffers = null;
                    freeBufferCount = 0;
                } else {
                    return true;
                }
            }
            if (ALC10.alcGetCurrentContext() == 0L) return false;

            alSource = AL10.alGenSources();
            if (alSource == 0) return false;
            alBuffers = new int[AL_BUFFER_RING_SIZE];
            AL10.alGenBuffers(alBuffers);

            AL10.alSourcei(alSource, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
            AL10.alSource3f(alSource, AL10.AL_POSITION, pos.getX() + 0.5f, pos.getY() + 0.35f, pos.getZ() + 0.5f);
            AL10.alSource3f(alSource, AL10.AL_VELOCITY, 0.0f, 0.0f, 0.0f);
            AL10.alSourcef(alSource, AL10.AL_REFERENCE_DISTANCE, REF_DISTANCE);
            AL10.alSourcef(alSource, AL10.AL_MAX_DISTANCE, MAX_AUDIBLE_DISTANCE);
            // Distance attenuation is applied smoothly via AL_GAIN so 0.0 gain at >= 20 blocks is guaranteed
            // regardless of Minecraft's global AL distance model, while OpenAL still applies full 3D stereo panning.
            AL10.alSourcef(alSource, AL10.AL_ROLLOFF_FACTOR, 0.0f);
            AL10.alSourcef(alSource, AL10.AL_GAIN, 0.0f);
            System.arraycopy(alBuffers, 0, freeBuffers, 0, AL_BUFFER_RING_SIZE);
            freeBufferCount = AL_BUFFER_RING_SIZE;
            alInitialized = true;
            return true;
        }

        void releaseOpenAL() {
            if (!alInitialized) return;
            try {
                if (ALC10.alcGetCurrentContext() != 0L) {
                    if (alSource != 0 && AL10.alIsSource(alSource)) {
                        AL10.alSourceStop(alSource);
                        int queued = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_QUEUED);
                        while (queued > 0) {
                            AL10.alSourceUnqueueBuffers(alSource);
                            queued--;
                        }
                        AL10.alDeleteSources(alSource);
                    }
                    if (alBuffers != null) {
                        for (int b : alBuffers) {
                            if (b != 0 && AL10.alIsBuffer(b)) {
                                AL10.alDeleteBuffers(b);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (uploadScratch != null) {
                    MemoryUtil.memFree(uploadScratch);
                    uploadScratch = null;
                }
                alSource = 0;
                alBuffers = null;
                freeBufferCount = 0;
                alInitialized = false;
            }
        }
    }
}
