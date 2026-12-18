package com.trd.client.audio;

import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure-Java + LWJGL streaming HTTP audio decoder for Portable Radio.
 * Supports:
 * - HTTP/HTTPS only (safe redirect following, blocks file:// and non-HTTP schemes)
 * - Playlist resolution: .m3u, .m3u8, .pls
 * - Audio codecs: MP3 (JLayer), AAC / AAC+ ADTS (JAAD), OGG Vorbis (LWJGL STBVorbis push-mode), WAV (PCM 8/16-bit)
 * - Clean stereo-to-mono 16-bit downmix ((L + R) >> 1) for true OpenAL 3D spatialization
 */
public final class PortableRadioStreamDecoder {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-PortableRadio");

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 12000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_PLAYLIST_DEPTH = 2;
    private static final int TARGET_CHUNK_MS = 100;
    private static final String USER_AGENT = "Mozilla/5.0";

    public static final class UnsupportedStreamCodecException extends IOException {
        public UnsupportedStreamCodecException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    public interface ChunkConsumer {
        /**
         * Called with ~100ms chunks of clean 16-bit MONO PCM samples.
         * Return false to abort decoding immediately.
         */
        boolean accept(short[] monoPcm, int sampleRate) throws InterruptedException;
    }

    private PortableRadioStreamDecoder() {}

    public static boolean isValidHttpUrl(String rawUrl) {
        return PortableRadioBlockEntity.isValidStreamUrl(rawUrl);
    }

    public static void streamUrl(String initialUrl, AtomicBoolean running, ChunkConsumer consumer) throws Exception {
        String sanitized = PortableRadioBlockEntity.sanitizeStreamUrl(initialUrl);
        String rejectReason = PortableRadioBlockEntity.getStreamUrlRejectionReason(sanitized);
        if (rejectReason != null) {
            LOGGER.warn("[PortableRadio] Invalid stream URL '{}': {}", initialUrl, rejectReason);
            throw new IOException("Invalid stream URL: " + rejectReason);
        }
        streamWithPlaylistResolution(sanitized, 0, running, consumer);
    }

    private static void streamWithPlaylistResolution(
            String urlStr, int playlistDepth, AtomicBoolean running, ChunkConsumer consumer
    ) throws Exception {
        if (!running.get()) return;
        HttpURLConnection conn = openSafeConnection(urlStr);
        try {
            String finalUrl = conn.getURL().toString();
            int statusCode = conn.getResponseCode();
            String contentType = conn.getContentType();
            String ctLower = contentType != null ? contentType.toLowerCase(Locale.ROOT) : "";
            String urlLower = finalUrl.toLowerCase(Locale.ROOT);

            LOGGER.info("[PortableRadio] Stream connected: HTTP {} | Content-Type='{}' | URL={}",
                    statusCode, contentType != null ? contentType : "<none>", finalUrl);

            BufferedInputStream in = new BufferedInputStream(conn.getInputStream(), 32768);
            in.mark(64);
            byte[] header = new byte[16];
            int nRead = readFullyUpTo(in, header);
            in.reset();
            if (nRead <= 0 || !running.get()) {
                if (running.get()) {
                    LOGGER.warn("[PortableRadio] Stream returned empty body (0 bytes): URL={}", finalUrl);
                }
                return;
            }

            String magicAscii = new String(header, 0, Math.min(nRead, 12), StandardCharsets.ISO_8859_1);
            boolean looksLikePlaylist = isPlaylist(urlLower, ctLower, magicAscii);

            if (looksLikePlaylist && playlistDepth < MAX_PLAYLIST_DEPTH) {
                String nextUrl = parseFirstPlaylistEntry(in, finalUrl);
                in.close();
                conn.disconnect();
                if (nextUrl != null && isValidHttpUrl(nextUrl) && running.get()) {
                    LOGGER.info("[PortableRadio] Resolved playlist entry (depth {}): {} -> {}", playlistDepth + 1, finalUrl, nextUrl);
                    streamWithPlaylistResolution(nextUrl, playlistDepth + 1, running, consumer);
                } else {
                    LOGGER.warn("[PortableRadio] Playlist contained no playable HTTP/HTTPS entries: URL={}", finalUrl);
                    throw new IOException("Empty or unreadable playlist: " + finalUrl);
                }
                return;
            }

            boolean looksLikeAdtsAac = nRead >= 2
                    && (header[0] & 0xFF) == 0xFF
                    && (header[1] & 0xF6) == 0xF0;
            if (isUnsupportedCodec(ctLower)) {
                LOGGER.warn("[PortableRadio] Unsupported audio codec/type '{}' at {} (supported: MP3, AAC/AAC+ ADTS, OGG Vorbis, WAV)",
                        contentType, finalUrl);
                throw new UnsupportedStreamCodecException("Unsupported audio format: " + contentType);
            }
            if (ctLower.startsWith("text/html") || ctLower.contains("application/json")) {
                LOGGER.warn("[PortableRadio] Server returned non-audio Content-Type '{}' at {}", contentType, finalUrl);
                throw new UnsupportedStreamCodecException("Non-audio response: " + contentType);
            }

            boolean explicitMp3 = ctLower.contains("audio/mpeg") || ctLower.contains("audio/mp3");
            boolean isAacAdts = ctLower.contains("audio/aac")
                    || ctLower.contains("audio/aacp")
                    || ctLower.contains("audio/x-aac")
                    || ctLower.contains("audio/vnd.dlna.adts")
                    || urlLower.endsWith(".aac")
                    || urlLower.contains(".aac?")
                    || (looksLikeAdtsAac && !explicitMp3);

            if (magicAscii.startsWith("RIFF") || ctLower.contains("audio/wav") || ctLower.contains("audio/x-wav")
                    || ctLower.contains("audio/wave") || urlLower.endsWith(".wav")) {
                LOGGER.info("[PortableRadio] Decoding WAV stream: {}", finalUrl);
                decodeWav(in, running, consumer);
            } else if (magicAscii.startsWith("OggS") || ctLower.contains("ogg") || urlLower.endsWith(".ogg")
                    || urlLower.endsWith(".oga")) {
                LOGGER.info("[PortableRadio] Decoding OGG Vorbis stream: {}", finalUrl);
                decodeOggVorbis(in, running, consumer);
            } else if (isAacAdts) {
                LOGGER.info("[PortableRadio] Decoding AAC/ADTS stream via JAAD: {}", finalUrl);
                decodeAacAdts(in, running, consumer);
            } else {
                LOGGER.info("[PortableRadio] Decoding MP3 stream via JLayer: {}", finalUrl);
                decodeMp3(in, running, consumer);
            }
        } finally {
            try {
                conn.disconnect();
            } catch (Exception e) {
                LOGGER.warn("[PortableRadio] Failed closing HTTP connection for {}: {}", urlStr, e.getMessage());
            }
        }
    }

    private static boolean isUnsupportedCodec(String ctLower) {
        return ctLower.contains("audio/mp4")
                || ctLower.contains("audio/m4a")
                || ctLower.contains("audio/flac")
                || ctLower.contains("audio/opus");
    }

    private static HttpURLConnection openSafeConnection(String startUrl) throws IOException {
        String current = startUrl;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (!isValidHttpUrl(current)) {
                LOGGER.warn("[PortableRadio] Blocked disallowed redirect/stream URL: {}", current);
                throw new IOException("Disallowed redirect URL: " + current);
            }
            URL url = new URL(current);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Icy-MetaData", "0");
            conn.setRequestProperty("Accept", "*/*");
            conn.connect();

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    LOGGER.warn("[PortableRadio] HTTP {} redirect missing Location header at {}", code, current);
                    throw new IOException("Redirect (HTTP " + code + ") without Location header");
                }
                if (redirects >= MAX_REDIRECTS) {
                    LOGGER.warn("[PortableRadio] Exceeded max HTTP redirects ({}) at {}", MAX_REDIRECTS, current);
                    throw new IOException("Too many HTTP redirects (> " + MAX_REDIRECTS + ")");
                }
                // new URL(base, location) cleanly resolves relative paths, host/port changes, and https <-> http switches
                URL next = new URL(url, loc.trim());
                String nextProtocol = next.getProtocol();
                if (!"http".equalsIgnoreCase(nextProtocol) && !"https".equalsIgnoreCase(nextProtocol)) {
                    LOGGER.warn("[PortableRadio] Blocked non-HTTP redirect protocol '{}' from {} -> {}", nextProtocol, current, next);
                    throw new IOException("Disallowed redirect protocol: " + nextProtocol);
                }
                String nextUrl = next.toString();
                LOGGER.info("[PortableRadio] Redirect {}/{} (HTTP {}): {} -> {}",
                        redirects + 1, MAX_REDIRECTS, code, current, nextUrl);
                current = nextUrl;
                continue;
            }
            if (code >= 400) {
                String ct = conn.getContentType();
                conn.disconnect();
                LOGGER.warn("[PortableRadio] HTTP error {} | Content-Type='{}' | URL={}",
                        code, ct != null ? ct : "<none>", current);
                throw new IOException("HTTP error " + code + " (" + current + ")");
            }
            return conn;
        }
        throw new IOException("Too many HTTP redirects");
    }

    private static boolean isPlaylist(String urlLower, String ctLower, String magicAscii) {
        if (ctLower.contains("mpegurl") || ctLower.contains("scpls") || ctLower.contains("x-pls")) {
            return true;
        }
        if (urlLower.endsWith(".m3u") || urlLower.endsWith(".m3u8") || urlLower.endsWith(".pls")
                || urlLower.contains(".m3u?") || urlLower.contains(".m3u8?") || urlLower.contains(".pls?")) {
            return true;
        }
        String m = magicAscii.trim();
        return m.startsWith("#EXTM3U") || m.toLowerCase(Locale.ROOT).startsWith("[playlist]");
    }

    private static String parseFirstPlaylistEntry(InputStream in, String baseUrl) throws IOException {
        URL base = new URL(baseUrl);
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        int linesRead = 0;
        while ((line = reader.readLine()) != null && linesRead < 256) {
            linesRead++;
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("file") && trimmed.contains("=")) {
                int eq = trimmed.indexOf('=');
                String candidate = trimmed.substring(eq + 1).trim();
                String resolved = resolveSafeUrl(base, candidate);
                if (resolved != null) return resolved;
            } else if (!trimmed.startsWith("[") && !trimmed.contains("=")) {
                String resolved = resolveSafeUrl(base, trimmed);
                if (resolved != null) return resolved;
            }
        }
        return null;
    }

    private static String resolveSafeUrl(URL baseUrl, String candidate) {
        if (candidate == null || candidate.isEmpty()) return null;
        try {
            String resolved = new URL(baseUrl, candidate.trim()).toString();
            return isValidHttpUrl(resolved) ? resolved : null;
        } catch (Exception e) {
            LOGGER.warn("[PortableRadio] Failed resolving playlist entry '{}' against '{}': {}", candidate, baseUrl, e.getMessage());
            return null;
        }
    }

    private static int readFullyUpTo(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int r = in.read(buf, total, buf.length - total);
            if (r < 0) break;
            total += r;
        }
        return total;
    }

    // ==================== MP3 DECODER (JLayer) ====================

    private static void decodeMp3(InputStream in, AtomicBoolean running, ChunkConsumer consumer) throws Exception {
        Bitstream bitstream = new Bitstream(in);
        Decoder decoder = new Decoder();

        short[] accum = null;
        int accumPos = 0;
        int currentRate = 44100;

        try {
            while (running.get()) {
                Header frameHeader = bitstream.readFrame();
                if (frameHeader == null) break;

                try {
                    SampleBuffer output = (SampleBuffer) decoder.decodeFrame(frameHeader, bitstream);
                    if (output != null) {
                        int sampleRate = output.getSampleFrequency();
                        int channels = output.getChannelCount();
                        int bufLen = output.getBufferLength();
                        short[] pcm = output.getBuffer();

                        if (sampleRate > 0 && bufLen > 0 && channels >= 1) {
                            if (accum == null || sampleRate != currentRate) {
                                if (accum != null && accumPos > 0) {
                                    short[] flush = new short[accumPos];
                                    System.arraycopy(accum, 0, flush, 0, accumPos);
                                    if (!consumer.accept(flush, currentRate)) return;
                                }
                                currentRate = sampleRate;
                                int chunkSamples = Math.max(1024, (sampleRate * TARGET_CHUNK_MS) / 1000);
                                accum = new short[chunkSamples];
                                accumPos = 0;
                            }

                            int frames = bufLen / channels;
                            for (int i = 0; i < frames; i++) {
                                short mono;
                                if (channels == 1) {
                                    mono = pcm[i];
                                } else {
                                    int sum = pcm[i * channels] + pcm[i * channels + 1];
                                    mono = (short) (sum >> 1);
                                }
                                accum[accumPos++] = mono;
                                if (accumPos >= accum.length) {
                                    if (!consumer.accept(accum, currentRate)) return;
                                    accum = new short[accum.length];
                                    accumPos = 0;
                                }
                            }
                        }
                    }
                } finally {
                    bitstream.closeFrame();
                }
            }

            if (running.get() && accum != null && accumPos > 0) {
                short[] flush = new short[accumPos];
                System.arraycopy(accum, 0, flush, 0, accumPos);
                consumer.accept(flush, currentRate);
            }
        } catch (Exception ex) {
            LOGGER.warn("[PortableRadio] JLayer MP3 decoder error: {}: {}", ex.getClass().getSimpleName(), ex.getMessage());
            throw ex;
        } finally {
            try {
                bitstream.close();
            } catch (Exception e) {
                LOGGER.warn("[PortableRadio] Failed closing JLayer bitstream: {}", e.getMessage());
            }
        }
    }

    // ==================== OGG VORBIS DECODER (LWJGL STBVorbis Push-Mode) ====================

    private static void decodeOggVorbis(InputStream in, AtomicBoolean running, ChunkConsumer consumer) throws Exception {
        int cap = 65536;
        ByteBuffer dataBuf = MemoryUtil.memAlloc(cap);
        long vorbis = 0L;
        byte[] tmpRead = new byte[8192];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer consumed = stack.mallocInt(1);
            IntBuffer error = stack.mallocInt(1);
            PointerBuffer outputs = stack.mallocPointer(1);
            IntBuffer channelsOut = stack.mallocInt(1);
            IntBuffer samplesOut = stack.mallocInt(1);

            int dataLen = 0;
            // Read initial header pages until stb_vorbis_open_pushdata succeeds
            while (running.get() && vorbis == 0L) {
                int r = in.read(tmpRead);
                if (r < 0) return;
                if (dataLen + r > cap) {
                    cap *= 2;
                    dataBuf = MemoryUtil.memRealloc(dataBuf, cap);
                }
                dataBuf.position(dataLen);
                dataBuf.put(tmpRead, 0, r);
                dataLen += r;

                dataBuf.position(0);
                dataBuf.limit(dataLen);
                vorbis = STBVorbis.stb_vorbis_open_pushdata(dataBuf, consumed, error, null);
                if (vorbis != 0L) {
                    int used = consumed.get(0);
                    dataLen = compactBuffer(dataBuf, used, dataLen);
                } else if (error.get(0) != STBVorbis.VORBIS_need_more_data) {
                    throw new IOException("STBVorbis open error: " + error.get(0));
                }
                if (cap > 1024 * 1024) {
                    throw new IOException("OGG header too large");
                }
            }
            if (vorbis == 0L || !running.get()) return;

            STBVorbisInfo info = STBVorbisInfo.malloc(stack);
            STBVorbis.stb_vorbis_get_info(vorbis, info);
            int sampleRate = info.sample_rate();
            int chunkSamples = Math.max(1024, (sampleRate * TARGET_CHUNK_MS) / 1000);
            short[] accum = new short[chunkSamples];
            int accumPos = 0;

            boolean eof = false;
            while (running.get() && !eof) {
                if (dataLen < 16384) {
                    int r = in.read(tmpRead);
                    if (r < 0) {
                        eof = true;
                    } else if (r > 0) {
                        if (dataLen + r > cap) {
                            cap = Math.max(cap * 2, dataLen + r);
                            dataBuf = MemoryUtil.memRealloc(dataBuf, cap);
                        }
                        dataBuf.limit(cap);
                        dataBuf.position(dataLen);
                        dataBuf.put(tmpRead, 0, r);
                        dataLen += r;
                    }
                }

                while (running.get() && dataLen > 0) {
                    dataBuf.position(0);
                    dataBuf.limit(dataLen);
                    int used = STBVorbis.stb_vorbis_decode_frame_pushdata(
                            vorbis, dataBuf, channelsOut, outputs, samplesOut
                    );
                    if (used == 0) {
                        break; // need more bytes
                    }
                    dataLen = compactBuffer(dataBuf, used, dataLen);

                    int nSamples = samplesOut.get(0);
                    int nCh = channelsOut.get(0);
                    if (nSamples > 0 && nCh >= 1) {
                        PointerBuffer chPtrs = outputs.getPointerBuffer(0, nCh);
                        FloatBuffer ch0 = chPtrs.getFloatBuffer(0, nSamples);
                        FloatBuffer ch1 = nCh > 1 ? chPtrs.getFloatBuffer(1, nSamples) : null;

                        for (int i = 0; i < nSamples; i++) {
                            float f = ch1 != null ? 0.5f * (ch0.get(i) + ch1.get(i)) : ch0.get(i);
                            if (f > 1.0f) f = 1.0f;
                            else if (f < -1.0f) f = -1.0f;
                            accum[accumPos++] = (short) (f * 32767.0f);
                            if (accumPos >= accum.length) {
                                if (!consumer.accept(accum, sampleRate)) return;
                                accum = new short[chunkSamples];
                                accumPos = 0;
                            }
                        }
                    }
                }
            }

            if (running.get() && accumPos > 0) {
                short[] flush = new short[accumPos];
                System.arraycopy(accum, 0, flush, 0, accumPos);
                consumer.accept(flush, sampleRate);
            }
        } finally {
            if (vorbis != 0L) {
                STBVorbis.stb_vorbis_close(vorbis);
            }
            MemoryUtil.memFree(dataBuf);
        }
    }

    private static int compactBuffer(ByteBuffer buf, int consumed, int totalLen) {
        if (consumed <= 0) return totalLen;
        int remaining = Math.max(0, totalLen - consumed);
        if (remaining > 0) {
            MemoryUtil.memCopy(
                    MemoryUtil.memAddress(buf, consumed),
                    MemoryUtil.memAddress(buf, 0),
                    remaining
            );
        }
        return remaining;
    }

    // ==================== WAV STREAM DECODER (PCM 8/16-bit) ====================

    private static void decodeWav(InputStream in, AtomicBoolean running, ChunkConsumer consumer) throws Exception {
        byte[] riff = new byte[12];
        readExact(in, riff);
        if (riff[0] != 'R' || riff[1] != 'I' || riff[2] != 'F' || riff[3] != 'F'
                || riff[8] != 'W' || riff[9] != 'A' || riff[10] != 'V' || riff[11] != 'E') {
            throw new IOException("Not a valid RIFF WAVE stream");
        }

        int channels = 2;
        int sampleRate = 44100;
        int bitsPerSample = 16;
        int audioFormat = 1;
        boolean foundData = false;

        byte[] chunkHdr = new byte[8];
        while (running.get() && !foundData) {
            readExact(in, chunkHdr);
            String id = new String(chunkHdr, 0, 4, StandardCharsets.ISO_8859_1);
            long size = readUInt32LE(chunkHdr, 4);
            if ("fmt ".equals(id)) {
                int fmtSize = (int) Math.min(size, 65536);
                byte[] fmt = new byte[fmtSize];
                readExact(in, fmt);
                audioFormat = readUInt16LE(fmt, 0);
                channels = readUInt16LE(fmt, 2);
                sampleRate = (int) readUInt32LE(fmt, 4);
                bitsPerSample = readUInt16LE(fmt, 14);
                if ((size & 1L) != 0) skipExact(in, 1);
            } else if ("data".equals(id)) {
                foundData = true;
            } else {
                skipExact(in, size + (size & 1L));
            }
        }

        if (!foundData || (audioFormat != 1 && audioFormat != 0xFFFE)) {
            throw new IOException("Unsupported WAV format: " + audioFormat);
        }
        if (bitsPerSample != 8 && bitsPerSample != 16) {
            throw new IOException("Unsupported WAV bit depth: " + bitsPerSample);
        }

        int bytesPerSample = bitsPerSample / 8;
        int frameBytes = Math.max(1, channels * bytesPerSample);
        int chunkSamples = Math.max(1024, (sampleRate * TARGET_CHUNK_MS) / 1000);
        byte[] raw = new byte[chunkSamples * frameBytes];

        while (running.get()) {
            int filled = 0;
            while (filled < raw.length && running.get()) {
                int r = in.read(raw, filled, raw.length - filled);
                if (r < 0) break;
                filled += r;
            }
            int frames = filled / frameBytes;
            if (frames <= 0) break;

            short[] mono = new short[frames];
            for (int i = 0; i < frames; i++) {
                int off = i * frameBytes;
                if (bitsPerSample == 16) {
                    short s0 = (short) ((raw[off] & 0xFF) | (raw[off + 1] << 8));
                    if (channels >= 2) {
                        short s1 = (short) ((raw[off + 2] & 0xFF) | (raw[off + 3] << 8));
                        mono[i] = (short) ((s0 + s1) >> 1);
                    } else {
                        mono[i] = s0;
                    }
                } else {
                    int s0 = ((raw[off] & 0xFF) - 128) << 8;
                    if (channels >= 2) {
                        int s1 = ((raw[off + 1] & 0xFF) - 128) << 8;
                        mono[i] = (short) ((s0 + s1) >> 1);
                    } else {
                        mono[i] = (short) s0;
                    }
                }
            }
            if (!consumer.accept(mono, sampleRate)) return;
        }
    }

    // ==================== AAC / AAC+ ADTS DECODER (JAAD) ====================

    private static final int MAX_ADTS_RESYNC_BYTES = 65536;
    private static final int MAX_CONSECUTIVE_AAC_ERRORS = 16;

    private static void decodeAacAdts(BufferedInputStream in, AtomicBoolean running, ChunkConsumer consumer) throws Exception {
        net.sourceforge.jaad.aac.Decoder aacDecoder = null;
        net.sourceforge.jaad.aac.SampleBuffer sampleBuffer = new net.sourceforge.jaad.aac.SampleBuffer();
        sampleBuffer.setBigEndian(false);

        int currentAscKey = -1;
        boolean synced = false;
        boolean hasPrefetchedSync = false;
        int prefetchedB1 = 0;
        int resyncBytes = 0;
        int consecutiveErrors = 0;

        short[] accum = null;
        int accumPos = 0;
        int currentRate = 44100;

        byte[] hdrTail = new byte[5];
        byte[] crcSkip = new byte[2];

        try {
            while (running.get()) {
                int b1;
                boolean markActive = false;
                if (hasPrefetchedSync) {
                    hasPrefetchedSync = false;
                    b1 = prefetchedB1;
                } else {
                    int b0 = in.read();
                    while (b0 != 0xFF) {
                        if (b0 < 0 || !running.get()) {
                            flushPcmChunk(accum, accumPos, currentRate, running, consumer);
                            return;
                        }
                        synced = false;
                        resyncBytes++;
                        if (resyncBytes > MAX_ADTS_RESYNC_BYTES) {
                            throw new IOException("Failed to find ADTS AAC sync header within " + MAX_ADTS_RESYNC_BYTES + " bytes");
                        }
                        b0 = in.read();
                    }
                    if (!running.get()) return;

                    // Mark right after 0xFF so any false sync rewinds cleanly without losing overlapping 0xFF bytes
                    in.mark(8200);
                    markActive = true;
                    b1 = in.read();
                    if (b1 < 0) {
                        flushPcmChunk(accum, accumPos, currentRate, running, consumer);
                        return;
                    }
                    if ((b1 & 0xF6) != 0xF0) {
                        in.reset();
                        synced = false;
                        resyncBytes++;
                        if (resyncBytes > MAX_ADTS_RESYNC_BYTES) {
                            throw new IOException("Failed to find ADTS AAC sync header within " + MAX_ADTS_RESYNC_BYTES + " bytes");
                        }
                        continue;
                    }
                }

                if (!readExactOrEof(in, hdrTail, 0, 5, running)) {
                    flushPcmChunk(accum, accumPos, currentRate, running, consumer);
                    return;
                }

                boolean hasCrc = (b1 & 0x01) == 0;
                int headerLen = hasCrc ? 9 : 7;
                int profile = (hdrTail[0] >>> 6) & 0x03;
                int sampleRateIdx = (hdrTail[0] >>> 2) & 0x0F;
                int channelCfg = ((hdrTail[0] & 0x01) << 2) | ((hdrTail[1] >>> 6) & 0x03);
                int frameLen = ((hdrTail[1] & 0x03) << 11)
                        | ((hdrTail[2] & 0xFF) << 3)
                        | ((hdrTail[3] >>> 5) & 0x07);
                int payloadLen = frameLen - headerLen;

                if (sampleRateIdx > 12 || payloadLen <= 0 || frameLen > 8191) {
                    if (markActive) {
                        in.reset();
                    }
                    synced = false;
                    resyncBytes++;
                    if (resyncBytes > MAX_ADTS_RESYNC_BYTES) {
                        throw new IOException("Failed to find valid ADTS AAC frame within " + MAX_ADTS_RESYNC_BYTES + " bytes");
                    }
                    continue;
                }

                if (hasCrc && !readExactOrEof(in, crcSkip, 0, 2, running)) {
                    flushPcmChunk(accum, accumPos, currentRate, running, consumer);
                    return;
                }

                byte[] payload = new byte[payloadLen];
                if (!readExactOrEof(in, payload, 0, payloadLen, running)) {
                    flushPcmChunk(accum, accumPos, currentRate, running, consumer);
                    return;
                }

                // On initial sync or after resync, confirm the next ADTS syncword immediately follows this frame
                if (!synced) {
                    int next0 = in.read();
                    if (next0 >= 0) {
                        int next1 = in.read();
                        if (next0 != 0xFF || next1 < 0 || (next1 & 0xF6) != 0xF0) {
                            if (markActive) {
                                in.reset();
                            }
                            resyncBytes++;
                            if (resyncBytes > MAX_ADTS_RESYNC_BYTES) {
                                throw new IOException("Failed to verify ADTS AAC frame sync within " + MAX_ADTS_RESYNC_BYTES + " bytes");
                            }
                            continue;
                        }
                        hasPrefetchedSync = true;
                        prefetchedB1 = next1;
                    }
                    synced = true;
                    resyncBytes = 0;
                }

                if (!running.get()) return;

                int audioObjectType = profile + 1;
                byte asc0 = (byte) ((audioObjectType << 3) | ((sampleRateIdx >>> 1) & 0x07));
                byte asc1 = (byte) (((sampleRateIdx & 0x01) << 7) | ((channelCfg & 0x0F) << 3));
                int ascKey = ((asc0 & 0xFF) << 8) | (asc1 & 0xFF);

                if (aacDecoder == null || ascKey != currentAscKey) {
                    aacDecoder = new net.sourceforge.jaad.aac.Decoder(new byte[]{asc0, asc1});
                    currentAscKey = ascKey;
                    LOGGER.info("[PortableRadio] JAAD AAC decoder configured (AOT={}, sfIdx={}, chCfg={}, ASC=0x{})",
                            audioObjectType, sampleRateIdx, channelCfg, String.format("%04X", ascKey));
                }

                try {
                    aacDecoder.decodeFrame(payload, sampleBuffer);
                    consecutiveErrors = 0;
                } catch (net.sourceforge.jaad.aac.AACException aacEx) {
                    consecutiveErrors++;
                    LOGGER.warn("[PortableRadio] JAAD AAC frame decode error ({}/{}): {}",
                            consecutiveErrors, MAX_CONSECUTIVE_AAC_ERRORS, aacEx.getMessage());
                    if (consecutiveErrors >= MAX_CONSECUTIVE_AAC_ERRORS) {
                        throw aacEx;
                    }
                    synced = false;
                    hasPrefetchedSync = false;
                    continue;
                }

                byte[] pcmBytes = sampleBuffer.getData();
                int sampleRate = sampleBuffer.getSampleRate();
                int channels = sampleBuffer.getChannels();
                int bitsPerSample = sampleBuffer.getBitsPerSample();
                if (bitsPerSample <= 0) bitsPerSample = 16;
                boolean bigEndian = sampleBuffer.isBigEndian();

                if (pcmBytes == null || pcmBytes.length == 0 || sampleRate <= 0 || channels < 1) {
                    continue;
                }

                if (accum == null || sampleRate != currentRate) {
                    if (accum != null && accumPos > 0) {
                        short[] flush = new short[accumPos];
                        System.arraycopy(accum, 0, flush, 0, accumPos);
                        if (!consumer.accept(flush, currentRate)) return;
                    }
                    currentRate = sampleRate;
                    int chunkSamples = Math.max(1024, (sampleRate * TARGET_CHUNK_MS) / 1000);
                    accum = new short[chunkSamples];
                    accumPos = 0;
                }

                int bytesPerSample = Math.max(1, bitsPerSample / 8);
                int frameBytes = channels * bytesPerSample;
                int frames = pcmBytes.length / frameBytes;

                for (int i = 0; i < frames; i++) {
                    int baseOff = i * frameBytes;
                    short mono;
                    if (bytesPerSample == 2) {
                        if (channels == 1) {
                            mono = readInt16(pcmBytes, baseOff, bigEndian);
                        } else if (channels == 2) {
                            int s0 = readInt16(pcmBytes, baseOff, bigEndian);
                            int s1 = readInt16(pcmBytes, baseOff + 2, bigEndian);
                            mono = (short) ((s0 + s1) >> 1);
                        } else {
                            int sum = 0;
                            for (int ch = 0; ch < channels; ch++) {
                                sum += readInt16(pcmBytes, baseOff + ch * 2, bigEndian);
                            }
                            mono = (short) (sum / channels);
                        }
                    } else {
                        int sum = 0;
                        for (int ch = 0; ch < channels; ch++) {
                            sum += ((pcmBytes[baseOff + ch] & 0xFF) - 128) << 8;
                        }
                        mono = (short) (sum / channels);
                    }

                    accum[accumPos++] = mono;
                    if (accumPos >= accum.length) {
                        if (!consumer.accept(accum, currentRate)) return;
                        accum = new short[accum.length];
                        accumPos = 0;
                    }
                }
            }

            flushPcmChunk(accum, accumPos, currentRate, running, consumer);
        } catch (Exception ex) {
            if (!(ex instanceof InterruptedException)) {
                LOGGER.warn("[PortableRadio] JAAD AAC/ADTS decoder error: {}: {}", ex.getClass().getSimpleName(), ex.getMessage());
            }
            throw ex;
        }
    }

    private static void flushPcmChunk(
            short[] accum, int accumPos, int sampleRate, AtomicBoolean running, ChunkConsumer consumer
    ) throws InterruptedException {
        if (running.get() && accum != null && accumPos > 0) {
            short[] flush = new short[accumPos];
            System.arraycopy(accum, 0, flush, 0, accumPos);
            consumer.accept(flush, sampleRate);
        }
    }

    private static boolean readExactOrEof(InputStream in, byte[] buf, int off, int len, AtomicBoolean running) throws IOException {
        int read = 0;
        while (read < len) {
            if (!running.get()) return false;
            int r = in.read(buf, off + read, len - read);
            if (r < 0) return false;
            read += r;
        }
        return true;
    }

    private static short readInt16(byte[] buf, int off, boolean bigEndian) {
        if (bigEndian) {
            return (short) ((buf[off] << 8) | (buf[off + 1] & 0xFF));
        }
        return (short) ((buf[off] & 0xFF) | (buf[off + 1] << 8));
    }

    private static void readExact(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int r = in.read(buf, off, buf.length - off);
            if (r < 0) throw new EOFException("Unexpected EOF in WAV stream");
            off += r;
        }
    }

    private static void skipExact(InputStream in, long n) throws IOException {
        long rem = n;
        while (rem > 0) {
            long s = in.skip(rem);
            if (s <= 0) {
                if (in.read() < 0) throw new EOFException("Unexpected EOF skipping WAV chunk");
                rem--;
            } else {
                rem -= s;
            }
        }
    }

    private static int readUInt16LE(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long readUInt32LE(byte[] b, int off) {
        return (b[off] & 0xFFL)
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }
}
