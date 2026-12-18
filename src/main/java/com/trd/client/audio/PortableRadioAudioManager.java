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
import org.lwjgl.openal.AL11;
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
 * - Max audible range = 35.0 blocks with smooth attenuation (full volume within 5.0 blocks, true 0.0 gain at >= 35.0 blocks).
 * - Auto-attaches within 36 blocks, auto-releases beyond 40 blocks (hysteresis), and cleans up on stop/break/unload/disconnect.
 * - All OpenAL calls execute safely on the main client thread; network + decoding run on daemon worker threads.
 * - Computes a real-time 512-point FFT 7-band PCM spectrum analyzer synchronized to active OpenAL playback.
 */
@EventBusSubscriber(modid = MainRegistry.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class PortableRadioAudioManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-PortableRadio");

    public static final float MAX_AUDIBLE_DISTANCE = 35.0f;
    private static final float REF_DISTANCE = 5.0f;
    private static final double ATTACH_DISTANCE_SQ = 36.0 * 36.0;
    private static final double DETACH_DISTANCE_SQ = 40.0 * 40.0;
    private static final int AL_BUFFER_RING_SIZE = 8;
    private static final int PCM_QUEUE_CAPACITY = 12;

    private static final Set<BlockPos> TRACKED_RADIOS = ConcurrentHashMap.newKeySet();
    private static final Map<BlockPos, RadioSession> SESSIONS = new ConcurrentHashMap<>();
    private static final Map<BlockPos, PlaybackWatch> PLAYBACK_WATCH = new ConcurrentHashMap<>();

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
     * Copies real-time 7-band FFT spectrum amplitudes in [0.0f .. 1.0f] for the given radio block
     * into {@code outBands} (length >= 7), synchronized to the active OpenAL playback cursor.
     * Outputs all 0.0f when stopped, buffering, stalled, errored, muted, or out of range.
     * Strictly zero per-frame heap allocations.
     */
    public static void getSpectrumBands(BlockPos pos, float[] outBands) {
        if (outBands == null || outBands.length < RadioSpectrumAnalyzer.BAND_COUNT) return;
        RadioSession session = SESSIONS.get(pos);
        if (session == null || !session.spectrumActive) {
            for (int i = 0; i < RadioSpectrumAnalyzer.BAND_COUNT; i++) {
                outBands[i] = 0.0f;
            }
            return;
        }
        session.readPublishedSpectrum(outBands);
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

    // ==================== STREAM SESSION & REAL-TIME 7-BAND FFT SPECTRUM ====================

    private record PcmChunk(short[] mono, int sampleRate) {}

    private static final class RadioSession {
        final BlockPos pos;
        final String url;
        final AtomicBoolean running = new AtomicBoolean(false);
        final ArrayBlockingQueue<PcmChunk> queue = new ArrayBlockingQueue<>(PCM_QUEUE_CAPACITY);

        private Thread worker;
        private int alSource = 0;
        private int[] alBuffers = null;
        private final int[] freeSlots = new int[AL_BUFFER_RING_SIZE];
        private int freeBufferCount = 0;
        private boolean alInitialized = false;
        private long lastRestartAttemptMs = 0L;

        // Per-slot OpenAL queue metadata & pre-allocated 7-band FFT spectrum ring (zero hot-path allocations)
        private final int[] queuedSlots = new int[AL_BUFFER_RING_SIZE];
        private int queuedHead = 0;
        private int queuedTail = 0;
        private int queuedCount = 0;
        private final boolean[] slotIsMusic = new boolean[AL_BUFFER_RING_SIZE];
        private final int[] slotSampleCount = new int[AL_BUFFER_RING_SIZE];
        private final int[] slotSampleRate = new int[AL_BUFFER_RING_SIZE];
        private final float[][][] slotSpectrum =
                new float[AL_BUFFER_RING_SIZE][RadioSpectrumAnalyzer.FRAMES_PER_CHUNK][RadioSpectrumAnalyzer.BAND_COUNT];
        private final RadioSpectrumAnalyzer spectrumAnalyzer = new RadioSpectrumAnalyzer();

        // Lock-free double-buffered spectrum snapshot published for GUI rendering (zero allocations, zero locks)
        private final float[][][] publishedFrames =
                new float[2][RadioSpectrumAnalyzer.FRAMES_PER_CHUNK][RadioSpectrumAnalyzer.BAND_COUNT];
        private final int[] publishedSampleRate = new int[2];
        private final int[] publishedTotalSamples = new int[2];
        private final int[] publishedSyncSample = new int[2];
        private final long[] publishedSyncNanos = new long[2];
        private volatile int publishedIndex = 0;
        volatile boolean spectrumActive = false;
        volatile String lastError = null;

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
            LOGGER.info("[PortableRadio] Starting audio stream at {}: {}", pos, url);
            worker = new Thread(this::decodeLoop, "TRD-Radio-" + pos.getX() + "_" + pos.getY() + "_" + pos.getZ());
            worker.setDaemon(true);
            worker.start();
        }

        void stopWorker() {
            running.set(false);
            spectrumActive = false;
            if (worker != null) {
                worker.interrupt();
                worker = null;
            }
            queue.clear();
        }

        private void decodeLoop() {
            while (running.get()) {
                try {
                    PortableRadioStreamDecoder.streamUrl(url, running, (mono, rate) -> {
                        if (!running.get()) return false;
                        queue.put(new PcmChunk(mono, rate));
                        return running.get();
                    });
                    // Clean EOF on non-live track (e.g., short MP3/WAV): pause briefly then loop if still playing
                    if (running.get()) {
                        Thread.sleep(600L);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (PortableRadioStreamDecoder.UnsupportedStreamCodecException ex) {
                    lastError = ex.getMessage();
                    running.set(false);
                    spectrumActive = false;
                    LOGGER.warn("[PortableRadio] Stopping stream at {} ({}) due to unsupported format: {}",
                            pos, url, ex.getMessage());
                    break;
                } catch (Exception ex) {
                    lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                    LOGGER.warn("[PortableRadio] Stream/decoder error at {} ({}): {}: {}",
                            pos, url, ex.getClass().getSimpleName(), ex.getMessage());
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

        void readPublishedSpectrum(float[] outBands) {
            if (!spectrumActive) {
                for (int i = 0; i < RadioSpectrumAnalyzer.BAND_COUNT; i++) outBands[i] = 0.0f;
                return;
            }
            int idx = publishedIndex;
            long elapsedNanos = System.nanoTime() - publishedSyncNanos[idx];
            if (elapsedNanos < 0L) elapsedNanos = 0L;
            if (elapsedNanos > 300_000_000L) {
                for (int i = 0; i < RadioSpectrumAnalyzer.BAND_COUNT; i++) outBands[i] = 0.0f;
                return;
            }
            int rate = publishedSampleRate[idx];
            int totalSamples = publishedTotalSamples[idx];
            if (rate <= 0 || totalSamples <= 0) {
                for (int i = 0; i < RadioSpectrumAnalyzer.BAND_COUNT; i++) outBands[i] = 0.0f;
                return;
            }
            double estSample = publishedSyncSample[idx] + (elapsedNanos * 1.0e-9) * rate;
            float framePos = (float) (estSample / totalSamples) * (RadioSpectrumAnalyzer.FRAMES_PER_CHUNK - 1);
            if (framePos <= 0.0f) {
                System.arraycopy(publishedFrames[idx][0], 0, outBands, 0, RadioSpectrumAnalyzer.BAND_COUNT);
                return;
            }
            int lastFrame = RadioSpectrumAnalyzer.FRAMES_PER_CHUNK - 1;
            int f0 = (int) framePos;
            if (f0 >= lastFrame) {
                System.arraycopy(publishedFrames[idx][lastFrame], 0, outBands, 0, RadioSpectrumAnalyzer.BAND_COUNT);
                return;
            }
            float frac = framePos - f0;
            float[] a = publishedFrames[idx][f0];
            float[] b = publishedFrames[idx][f0 + 1];
            for (int i = 0; i < RadioSpectrumAnalyzer.BAND_COUNT; i++) {
                outBands[i] = a[i] + (b[i] - a[i]) * frac;
            }
        }

        private void enqueueSlot(int slot) {
            if (queuedCount >= AL_BUFFER_RING_SIZE) return;
            queuedSlots[queuedTail] = slot;
            queuedTail = (queuedTail + 1) % AL_BUFFER_RING_SIZE;
            queuedCount++;
        }

        private int dequeueSlotMatching(int bufId) {
            if (queuedCount > 0 && alBuffers != null && alBuffers[queuedSlots[queuedHead]] == bufId) {
                int slot = queuedSlots[queuedHead];
                queuedHead = (queuedHead + 1) % AL_BUFFER_RING_SIZE;
                queuedCount--;
                return slot;
            }
            if (alBuffers != null) {
                for (int s = 0; s < AL_BUFFER_RING_SIZE; s++) {
                    if (alBuffers[s] == bufId) {
                        if (queuedCount > 0) {
                            queuedHead = (queuedHead + 1) % AL_BUFFER_RING_SIZE;
                            queuedCount--;
                        }
                        return s;
                    }
                }
            }
            return -1;
        }

        void tickOpenAL(float gain, boolean mutedOrPaused, int lowPowerLevel) {
            if (!ensureOpenAL()) {
                spectrumActive = false;
                return;
            }

            // Update 3D position & smooth distance-attenuated gain
            AL10.alSource3f(alSource, AL10.AL_POSITION, pos.getX() + 0.5f, pos.getY() + 0.35f, pos.getZ() + 0.5f);
            AL10.alSourcef(alSource, AL10.AL_GAIN, Math.max(0.0f, gain));

            // 0. Enqueue instant real recorded analog tuning static burst (tuning_static.ogg) on PLAY / station switch
            if (pendingTuningStatic) {
                pendingTuningStatic = false;
                if (ModClientConfig.isRadioTuningStaticEnabled() && !mutedOrPaused && freeBufferCount > 0) {
                    short[] staticPcm = PortableRadioSoundBank.getTuningStaticPcm();
                    if (staticPcm.length > 0) {
                        int slot = freeSlots[--freeBufferCount];
                        int staticRate = PortableRadioSoundBank.getTuningStaticSampleRate();
                        uploadRawPcm(alBuffers[slot], staticPcm, staticRate);
                        slotIsMusic[slot] = false;
                        slotSampleCount[slot] = staticPcm.length;
                        slotSampleRate[slot] = staticRate;
                        enqueueSlot(slot);
                        AL10.alSourcePlay(alSource);
                        lastRestartAttemptMs = System.currentTimeMillis();
                        dsp.armFadeIn(80);
                        staticOnlyPlaying = true;
                    }
                }
            }

            // 1. Always unqueue finished buffers back to free pool (keeps front of queuedSlots aligned with playing buffer)
            int processed = AL10.alGetSourcei(alSource, AL10.AL_BUFFERS_PROCESSED);
            while (processed > 0) {
                int bufId = AL10.alSourceUnqueueBuffers(alSource);
                int slot = dequeueSlotMatching(bufId);
                if (slot >= 0 && freeBufferCount < AL_BUFFER_RING_SIZE) {
                    freeSlots[freeBufferCount++] = slot;
                }
                processed--;
            }

            // 2. Fill free buffers from decoded music PCM queue
            while (freeBufferCount > 0) {
                PcmChunk next = queue.poll();
                if (next == null) break;
                int slot = freeSlots[--freeBufferCount];
                uploadAndQueue(slot, next, lowPowerLevel);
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

            // 4. Publish lock-free 7-band FFT snapshot aligned to the currently playing OpenAL music buffer
            boolean hasActiveMusic = !mutedOrPaused
                    && running.get()
                    && state == AL10.AL_PLAYING
                    && queuedCount > 0
                    && slotIsMusic[queuedSlots[queuedHead]]
                    && !staticOnlyPlaying;

            if (!hasActiveMusic) {
                spectrumActive = false;
            } else {
                int headSlot = queuedSlots[queuedHead];
                int totalSamples = Math.max(1, slotSampleCount[headSlot]);
                int rate = Math.max(8000, slotSampleRate[headSlot]);
                int sampleOffset = AL10.alGetSourcei(alSource, AL11.AL_SAMPLE_OFFSET);
                if (sampleOffset < 0) sampleOffset = 0;
                if (sampleOffset >= totalSamples) sampleOffset = totalSamples - 1;

                int writeIdx = publishedIndex ^ 1;
                float[][] src = slotSpectrum[headSlot];
                float[][] dst = publishedFrames[writeIdx];
                for (int f = 0; f < RadioSpectrumAnalyzer.FRAMES_PER_CHUNK; f++) {
                    System.arraycopy(src[f], 0, dst[f], 0, RadioSpectrumAnalyzer.BAND_COUNT);
                }
                publishedSampleRate[writeIdx] = rate;
                publishedTotalSamples[writeIdx] = totalSamples;
                publishedSyncSample[writeIdx] = sampleOffset;
                publishedSyncNanos[writeIdx] = System.nanoTime();
                publishedIndex = writeIdx;
                spectrumActive = true;
            }
        }

        private void uploadAndQueue(int slot, PcmChunk chunk, int lowPowerLevel) {
            short[] mono = chunk.mono;
            // Tap clean pre-DSP decoded mono PCM for full-band 40 Hz - 14 kHz FFT analysis (zero heap allocations)
            spectrumAnalyzer.analyzeChunkFrames(mono, chunk.sampleRate, slotSpectrum[slot]);
            dsp.processInPlace(
                    mono,
                    chunk.sampleRate,
                    ModClientConfig.isRadioSpeakerFilterEnabled(),
                    ModClientConfig.radioSpeakerFilterMix(),
                    ModClientConfig.isRadioLowBatteryCrackleEnabled(),
                    lowPowerLevel
            );
            uploadRawPcm(alBuffers[slot], mono, chunk.sampleRate);
            slotIsMusic[slot] = true;
            slotSampleCount[slot] = mono.length;
            slotSampleRate[slot] = chunk.sampleRate;
            enqueueSlot(slot);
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
                    queuedHead = 0;
                    queuedTail = 0;
                    queuedCount = 0;
                    spectrumActive = false;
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
            // Distance attenuation is applied smoothly via AL_GAIN so 0.0 gain at >= 35 blocks is guaranteed
            // regardless of Minecraft's global AL distance model, while OpenAL still applies full 3D stereo panning.
            AL10.alSourcef(alSource, AL10.AL_ROLLOFF_FACTOR, 0.0f);
            AL10.alSourcef(alSource, AL10.AL_GAIN, 0.0f);
            for (int s = 0; s < AL_BUFFER_RING_SIZE; s++) {
                freeSlots[s] = s;
                slotIsMusic[s] = false;
            }
            freeBufferCount = AL_BUFFER_RING_SIZE;
            queuedHead = 0;
            queuedTail = 0;
            queuedCount = 0;
            alInitialized = true;
            return true;
        }

        void releaseOpenAL() {
            spectrumActive = false;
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
            } catch (Exception ex) {
                LOGGER.warn("[PortableRadio] Error releasing OpenAL resources at {}: {}: {}",
                        pos, ex.getClass().getSimpleName(), ex.getMessage());
            } finally {
                if (uploadScratch != null) {
                    MemoryUtil.memFree(uploadScratch);
                    uploadScratch = null;
                }
                alSource = 0;
                alBuffers = null;
                freeBufferCount = 0;
                queuedHead = 0;
                queuedTail = 0;
                queuedCount = 0;
                alInitialized = false;
            }
        }
    }
}
