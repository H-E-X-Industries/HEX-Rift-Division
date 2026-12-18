package com.trd.block.entity.industrial.radio;

import com.trd.api.capabilities.ModCapabilities;
import com.trd.api.industiral.energy.IEnergyProvider;
import com.trd.block.entity.ModBlockEntities;
import com.trd.client.audio.PortableRadioClientHooks;
import com.trd.item.industrial.energy.EnergyCellItem;
import com.trd.item.industrial.energy.ModBatteryItem;
import com.trd.menu.industrial.PortableRadioMenu;
import com.trd.network.packet.industrial.radio.PortableRadioSyncPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Battery-only Portable Radio BlockEntity.
 * - Exposes NO external block energy capability (runs strictly on batteries in slot 0).
 * - Internal 4000 FE buffer auto-pulls from inserted battery.
 * - Consumes exactly 4 FE/s while playing (1 FE every 5 ticks, zero rounding loss); 0 FE when stopped.
 * - Stores up to 6 deduplicated recent http/https URLs (newest first).
 */
public class PortableRadioBlockEntity extends BlockEntity implements MenuProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-PortableRadio");

    public static final int MAX_ENERGY = 4000;
    public static final int LOW_BATTERY_THRESHOLD = (int) (MAX_ENERGY * 0.15f); // 600 FE (15%)
    public static final int BATTERY_PULL_PER_TICK = 200;
    public static final int TICKS_PER_FE = 5; // 20 ticks/sec / 5 = exact 4 FE/sec
    public static final int MAX_RECENT_URLS = 6;
    public static final int MAX_URL_LENGTH = 512;
    public static final float DEFAULT_VOLUME = 0.50f;

    public enum InWorldPlayResult {
        STARTED,
        NO_URL,
        NO_POWER
    }

    private String streamUrl = "";
    private boolean playing = false;
    private boolean muted = false;
    private float volume = DEFAULT_VOLUME;
    private int drainTickCounter = 0;
    private int activeRecentIndex = -1;
    // Quantized low-battery crackle intensity (0 = healthy/charging, 1..10 = <15% down to ~0% with no battery charge left)
    private int lowPowerLevel = 0;
    private boolean pendingCleanupSave = false;
    private final List<String> recentUrls = new ArrayList<>(MAX_RECENT_URLS);

    // Lightweight client-only primitive smoothing state for 3D knob rotation (zero allocations)
    public float clientVolAngle = 0.0f;
    public float clientTuneAngle = 0.0f;
    public boolean clientAnglesInitialized = false;
    public long clientLastRenderNanos = 0L;

    private final RadioEnergyBuffer energyBuffer = new RadioEnergyBuffer(MAX_ENERGY);

    private final ItemStackHandler batteryHandler = new ItemStackHandler(1) {
        @Override
        protected void onContentsChanged(int slot) {
            setChanged();
        }

        @Override
        public int getSlotLimit(int slot) {
            return 1;
        }

        @Override
        public boolean isItemValid(int slot, @NotNull ItemStack stack) {
            return isValidBatteryItem(stack);
        }
    };

    public final ContainerData data = new ContainerData() {
        @Override
        public int get(int index) {
            return switch (index) {
                case 0 -> energyBuffer.getEnergyStored();
                case 1 -> energyBuffer.getMaxEnergyStored();
                case 2 -> playing ? 1 : 0;
                case 3 -> muted ? 1 : 0;
                case 4 -> Math.round(volume * 1000.0f);
                default -> 0;
            };
        }

        @Override
        public void set(int index, int value) {
            switch (index) {
                case 0 -> energyBuffer.setEnergy(value);
                case 2 -> playing = (value != 0);
                case 3 -> muted = (value != 0);
                case 4 -> volume = Mth.clamp(value / 1000.0f, 0.0f, 1.0f);
            }
        }

        @Override
        public int getCount() {
            return 5;
        }
    };

    public PortableRadioBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.PORTABLE_RADIO_BE.get(), pos, state);
    }

    public static boolean isValidBatteryItem(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (stack.getCapability(Capabilities.EnergyStorage.ITEM) != null) return true;
        if (stack.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM) != null) return true;
        return stack.getItem() instanceof ModBatteryItem || stack.getItem() instanceof EnergyCellItem;
    }

    /**
     * Cleans a pasted or typed stream URL:
     * - Strips invisible Unicode format/control chars (ZWSP, ZWNJ, ZWJ, BOM, soft hyphen, CR/LF/TAB)
     * - Normalizes Unicode spaces (NBSP, thin/fullwidth spaces) and trims
     * - Unwraps surrounding quotes, backticks, angle/square/round brackets, and trailing delimiters
     * - If a new http(s):// URL was accidentally pasted next to an existing URL or label, extracts the latest URL
     */
    public static String sanitizeStreamUrl(@Nullable String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            // Drop zero-width / BOM / soft-hyphen / ASCII control chars
            if (c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF'
                    || c == '\u2060' || c == '\u00AD' || c == '\r' || c == '\n' || c == '\t') {
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            if (Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u00A0') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String s = stripOuterDelimiters(sb.toString().trim());
        if (s.isEmpty()) return "";

        // If whitespace remains (e.g. "Kiss FM: https://..." or two pasted URLs separated by space),
        // take the last whitespace-delimited http(s):// token.
        if (s.indexOf(' ') >= 0) {
            String[] parts = s.split("\\s+");
            for (int i = parts.length - 1; i >= 0; i--) {
                String token = stripOuterDelimiters(parts[i]);
                String lower = token.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    s = token;
                    break;
                }
            }
        }

        // Rescue accidental paste directly onto the end of an existing URL without clearing the EditBox
        // (e.g. "https://old.fm/Ahttps://new.fm/B") without breaking query params (?url=https://...) or /proxy/https://...
        int queryIdx = s.indexOf('?');
        int searchEnd = queryIdx >= 0 ? queryIdx : s.length();
        String prefixLower = s.substring(0, searchEnd).toLowerCase(Locale.ROOT);
        int secondHttp = Math.max(prefixLower.lastIndexOf("https://"), prefixLower.lastIndexOf("http://"));
        if (secondHttp > 0) {
            char prev = s.charAt(secondHttp - 1);
            if (prev != '/' && prev != '=' && prev != '?' && prev != '&') {
                s = stripOuterDelimiters(s.substring(secondHttp));
            }
        }

        return s;
    }

    private static String stripOuterDelimiters(String s) {
        int start = 0;
        int end = s.length();
        while (start < end) {
            char c = s.charAt(start);
            if (c == ' ' || c == '"' || c == '\'' || c == '`' || c == '<' || c == '(' || c == '[') {
                start++;
            } else {
                break;
            }
        }
        while (end > start) {
            char c = s.charAt(end - 1);
            if (c == ' ' || c == '"' || c == '\'' || c == '`' || c == '>' || c == ')' || c == ']' || c == ',' || c == ';') {
                end--;
            } else {
                break;
            }
        }
        return s.substring(start, end);
    }

    /**
     * Validates an already-sanitized (or raw) stream URL and returns null if valid,
     * or a concise human-readable rejection reason for diagnostic logging.
     */
    public static @Nullable String getStreamUrlRejectionReason(@Nullable String raw) {
        String sanitized = sanitizeStreamUrl(raw);
        if (sanitized.isEmpty()) {
            return "URL is empty";
        }
        if (sanitized.length() > MAX_URL_LENGTH) {
            return "URL exceeds max length (" + sanitized.length() + " > " + MAX_URL_LENGTH + ")";
        }
        if (sanitized.indexOf(' ') >= 0) {
            return "URL contains unencoded spaces";
        }

        String lower = sanitized.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return "URL must start with http:// or https://";
        }

        try {
            URI uri = URI.create(sanitized);
            String host = uri.getHost();
            if (host != null && !host.isEmpty()) {
                return null;
            }
            // Fallback for valid URLs whose host contains an underscore (Java URI.getHost() returns null for RFC-2396 underscores)
            URL parsed = new URL(sanitized);
            String urlHost = parsed.getHost();
            if (urlHost != null && !urlHost.isEmpty()) {
                return null;
            }
            return "URL has no host";
        } catch (Exception e) {
            try {
                URL parsed = new URL(sanitized);
                String protocol = parsed.getProtocol();
                String urlHost = parsed.getHost();
                if (("http".equalsIgnoreCase(protocol) || "https".equalsIgnoreCase(protocol))
                        && urlHost != null && !urlHost.isEmpty()) {
                    return null;
                }
            } catch (Exception ignored) {
                // Fall through to report original URI error
            }
            return "Malformed URL (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
        }
    }

    public static boolean isValidStreamUrl(String raw) {
        return getStreamUrlRejectionReason(raw) == null;
    }

    /**
     * Produces a canonical comparison key for deduplicating stream URLs in Recents:
     * - Sanitizes via {@link #sanitizeStreamUrl(String)}
     * - Lowercases scheme and host (and strips default :80 / :443 port)
     * - Preserves case sensitivity in path, query, and fragment (Icecast/Shoutcast mount points can be case-sensitive)
     * - Ignores trailing '/' differences on the path (including root '/')
     */
    public static String canonicalRecentKey(@Nullable String raw) {
        String sanitized = sanitizeStreamUrl(raw);
        if (sanitized.isEmpty()) return "";
        int schemeEnd = sanitized.indexOf("://");
        if (schemeEnd <= 0) return sanitized;

        String scheme = sanitized.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        String rest = sanitized.substring(schemeEnd + 3);

        int authEnd = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authEnd = i;
                break;
            }
        }

        String authority = rest.substring(0, authEnd);
        String tail = rest.substring(authEnd);

        int atIdx = authority.lastIndexOf('@');
        String userInfo = atIdx >= 0 ? authority.substring(0, atIdx + 1) : "";
        String hostPort = (atIdx >= 0 ? authority.substring(atIdx + 1) : authority).toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) && hostPort.endsWith(":80")) {
            hostPort = hostPort.substring(0, hostPort.length() - 3);
        } else if ("https".equals(scheme) && hostPort.endsWith(":443")) {
            hostPort = hostPort.substring(0, hostPort.length() - 4);
        } else if (hostPort.endsWith(":")) {
            hostPort = hostPort.substring(0, hostPort.length() - 1);
        }

        int qfIdx = tail.length();
        for (int i = 0; i < tail.length(); i++) {
            char c = tail.charAt(i);
            if (c == '?' || c == '#') {
                qfIdx = i;
                break;
            }
        }
        String path = tail.substring(0, qfIdx);
        String queryAndFrag = tail.substring(qfIdx);
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }

        return scheme + "://" + userInfo + hostPort + path + queryAndFrag;
    }

    public static boolean isSameStreamUrl(@Nullable String a, @Nullable String b) {
        String keyA = canonicalRecentKey(a);
        if (keyA.isEmpty()) return false;
        return keyA.equals(canonicalRecentKey(b));
    }

    // ==================== SERVER TICK ====================

    public static void serverTick(Level level, BlockPos pos, BlockState state, PortableRadioBlockEntity radio) {
        boolean dirty = false;
        boolean stateChanged = false;

        if (radio.pendingCleanupSave) {
            radio.pendingCleanupSave = false;
            dirty = true;
            stateChanged = true;
        }

        // 1. Pull energy from inserted battery into internal 4000 FE buffer
        if (radio.pullFromBattery()) {
            dirty = true;
        }

        // 2. Exact 4 FE/s consumption while playing (1 FE every 5 ticks)
        if (radio.playing) {
            if (radio.energyBuffer.getEnergyStored() <= 0) {
                radio.playing = false;
                radio.drainTickCounter = 0;
                dirty = true;
                stateChanged = true;
            } else {
                radio.drainTickCounter++;
                if (radio.drainTickCounter >= TICKS_PER_FE) {
                    radio.drainTickCounter = 0;
                    int extracted = radio.energyBuffer.extractEnergy(1, false);
                    if (extracted > 0) {
                        dirty = true;
                    }
                    if (radio.energyBuffer.getEnergyStored() <= 0) {
                        radio.playing = false;
                        stateChanged = true;
                    }
                }
            }
        } else {
            radio.drainTickCounter = 0;
        }

        // 3. Quantized low-battery level (0..10): sync ONLY when quantized step changes (zero network spam)
        int newLowPower = radio.computeLowPowerLevel();
        if (newLowPower != radio.lowPowerLevel) {
            radio.lowPowerLevel = newLowPower;
            dirty = true;
            stateChanged = true;
        }

        if (dirty) {
            radio.setChanged();
        }
        if (stateChanged) {
            radio.syncToTrackingClients();
        }
    }

    private boolean hasBatteryChargeAvailable() {
        ItemStack stack = batteryHandler.getStackInSlot(0);
        if (stack.isEmpty()) return false;

        IEnergyStorage feStorage = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (feStorage != null && feStorage.canExtract() && feStorage.extractEnergy(1, true) > 0) {
            return true;
        }

        IEnergyProvider trdProvider = stack.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM);
        return trdProvider != null && trdProvider.extractEnergy(1, true) > 0L;
    }

    private int computeLowPowerLevel() {
        int stored = energyBuffer.getEnergyStored();
        if (!playing || stored <= 0 || stored >= LOW_BATTERY_THRESHOLD || hasBatteryChargeAvailable()) {
            return 0;
        }
        float intensity = 1.0f - (stored / (float) LOW_BATTERY_THRESHOLD);
        return Mth.clamp((int) Math.ceil(intensity * 10.0f), 1, 10);
    }

    private boolean pullFromBattery() {
        int needed = MAX_ENERGY - energyBuffer.getEnergyStored();
        if (needed <= 0) return false;

        ItemStack stack = batteryHandler.getStackInSlot(0);
        if (stack.isEmpty()) return false;

        int maxTransfer = Math.min(needed, BATTERY_PULL_PER_TICK);

        // Primary: NeoForge standard IEnergyStorage item capability
        IEnergyStorage feStorage = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (feStorage != null && feStorage.canExtract()) {
            int extracted = feStorage.extractEnergy(maxTransfer, false);
            if (extracted > 0) {
                energyBuffer.receiveEnergy(extracted, false);
                return true;
            }
        }

        // Fallback: TRD native IEnergyProvider item capability
        IEnergyProvider trdProvider = stack.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM);
        if (trdProvider != null) {
            long extracted = trdProvider.extractEnergy(maxTransfer, false);
            if (extracted > 0) {
                energyBuffer.receiveEnergy((int) Math.min(extracted, maxTransfer), false);
                return true;
            }
        }
        return false;
    }

    // ==================== SERVER ACTIONS (FROM GUI PAYLOAD) ====================

    public void handlePlayAction(String rawUrl) {
        if (level == null || level.isClientSide) return;
        String sanitized = sanitizeStreamUrl(rawUrl);
        String rejectReason = getStreamUrlRejectionReason(sanitized);
        if (rejectReason != null) {
            LOGGER.warn("[PortableRadio] Rejected URL at {} (not saved to Recents): raw='{}' sanitized='{}' reason={}",
                    worldPosition, rawUrl, sanitized, rejectReason);
            return;
        }

        this.streamUrl = sanitized;
        addRecentUrl(sanitized);
        // Pull once immediately if a battery was just inserted before starting
        pullFromBattery();
        if (energyBuffer.getEnergyStored() > 0) {
            this.playing = true;
            this.drainTickCounter = 0;
        } else {
            this.playing = false;
        }
        this.lowPowerLevel = computeLowPowerLevel();
        setChanged();
        syncToTrackingClients();
        LOGGER.info("[PortableRadio] Accepted URL at {} and saved to Recents (recents={}, playing={}, energy={}/{}): {}",
                worldPosition, recentUrls.size(), playing, energyBuffer.getEnergyStored(), MAX_ENERGY, sanitized);
    }

    public void handleStopAction() {
        if (level == null || level.isClientSide) return;
        this.playing = false;
        this.drainTickCounter = 0;
        this.lowPowerLevel = 0;
        setChanged();
        syncToTrackingClients();
    }

    public void handleSetVolumeAction(float newVolume) {
        if (level == null || level.isClientSide) return;
        this.volume = Mth.clamp(newVolume, 0.0f, 1.0f);
        if (this.volume > 0.001f && this.muted) {
            this.muted = false;
        }
        setChanged();
        syncToTrackingClients();
    }

    public void handleToggleMuteAction() {
        if (level == null || level.isClientSide) return;
        this.muted = !this.muted;
        setChanged();
        syncToTrackingClients();
    }

    public void handleDeleteRecentAction(String rawUrl) {
        if (level == null || level.isClientSide) return;
        String targetKey = canonicalRecentKey(rawUrl);
        if (targetKey.isEmpty()) return;

        int removedIdx = -1;
        for (int i = 0; i < recentUrls.size(); i++) {
            if (targetKey.equals(canonicalRecentKey(recentUrls.get(i)))) {
                removedIdx = i;
                break;
            }
        }
        if (removedIdx < 0) return;

        recentUrls.removeIf(u -> targetKey.equals(canonicalRecentKey(u)));

        if (recentUrls.isEmpty()) {
            this.activeRecentIndex = -1;
        } else {
            int matchedActive = findRecentIndex(this.streamUrl);
            if (matchedActive >= 0) {
                this.activeRecentIndex = matchedActive;
            } else {
                int shifted = this.activeRecentIndex > removedIdx ? this.activeRecentIndex - 1 : this.activeRecentIndex;
                this.activeRecentIndex = Mth.clamp(shifted, 0, recentUrls.size() - 1);
            }
        }

        setChanged();
        syncToTrackingClients();
        LOGGER.info("[PortableRadio] Deleted URL from Recents at {} (recents={}): {}",
                worldPosition, recentUrls.size(), rawUrl);
    }

    private void addRecentUrl(String rawUrl) {
        String sanitized = sanitizeStreamUrl(rawUrl);
        if (sanitized.isEmpty()) return;
        if (sanitized.length() > MAX_URL_LENGTH) {
            sanitized = sanitized.substring(0, MAX_URL_LENGTH);
        }
        String incomingKey = canonicalRecentKey(sanitized);

        List<String> cleaned = new ArrayList<>(MAX_RECENT_URLS);
        Set<String> seenKeys = new HashSet<>();
        cleaned.add(sanitized);
        seenKeys.add(incomingKey);
        for (String existing : recentUrls) {
            String existingSanitized = sanitizeStreamUrl(existing);
            if (existingSanitized.isEmpty()) continue;
            if (existingSanitized.length() > MAX_URL_LENGTH) {
                existingSanitized = existingSanitized.substring(0, MAX_URL_LENGTH);
            }
            if (seenKeys.add(canonicalRecentKey(existingSanitized))) {
                cleaned.add(existingSanitized);
                if (cleaned.size() >= MAX_RECENT_URLS) break;
            }
        }
        recentUrls.clear();
        recentUrls.addAll(cleaned);
        this.activeRecentIndex = 0;
    }

    private int findRecentIndex(@Nullable String url) {
        String key = canonicalRecentKey(url);
        if (key.isEmpty()) return -1;
        for (int i = 0; i < recentUrls.size(); i++) {
            if (key.equals(canonicalRecentKey(recentUrls.get(i)))) {
                return i;
            }
        }
        return -1;
    }

    // ==================== IN-WORLD PHYSICAL KNOB & BUTTON ACTIONS ====================

    /**
     * Handles an in-world click on the physical green PLAY button using the same server playback rules as the GUI.
     */
    public InWorldPlayResult handleInWorldPlayClick() {
        if (level == null || level.isClientSide) return InWorldPlayResult.NO_URL;

        String targetUrl = sanitizeStreamUrl(this.streamUrl);
        if (!isValidStreamUrl(targetUrl)) {
            if (recentUrls.isEmpty()) {
                return InWorldPlayResult.NO_URL;
            }
            int idx = sanitizeRecentIndex(this.activeRecentIndex);
            this.activeRecentIndex = idx;
            targetUrl = recentUrls.get(idx);
            if (!isValidStreamUrl(targetUrl)) {
                return InWorldPlayResult.NO_URL;
            }
            this.streamUrl = targetUrl;
        } else {
            this.streamUrl = targetUrl;
            int existingIdx = findRecentIndex(targetUrl);
            if (existingIdx < 0) {
                addRecentUrl(targetUrl);
            } else {
                this.activeRecentIndex = existingIdx;
            }
        }

        pullFromBattery();
        if (energyBuffer.getEnergyStored() <= 0) {
            this.playing = false;
            this.drainTickCounter = 0;
            this.lowPowerLevel = 0;
            setChanged();
            syncToTrackingClients();
            return InWorldPlayResult.NO_POWER;
        }

        this.playing = true;
        this.drainTickCounter = 0;
        this.lowPowerLevel = computeLowPowerLevel();
        setChanged();
        syncToTrackingClients();
        return InWorldPlayResult.STARTED;
    }

    /**
     * Adjusts radio volume directly from the in-world Volume rotary knob without restarting playback.
     */
    public float adjustVolumeFromKnob(float delta) {
        if (level == null || level.isClientSide) return this.volume;
        float rounded = Math.round((this.volume + delta) * 100.0f) / 100.0f;
        this.volume = Mth.clamp(rounded, 0.0f, 1.0f);
        if (this.volume > 0.001f && this.muted) {
            this.muted = false;
        }
        setChanged();
        syncToTrackingClients();
        return this.volume;
    }

    /**
     * Steps through saved RECENT stations in-place (without reordering recentUrls).
     * Returns the newly selected URL, or null if no recent stations exist.
     */
    public @Nullable String cycleRecentStationFromKnob(int step) {
        if (level == null || level.isClientSide) return null;
        if (recentUrls.isEmpty()) {
            this.activeRecentIndex = -1;
            return null;
        }
        int current = this.activeRecentIndex;
        if (current < 0 || current >= recentUrls.size()) {
            int matched = findRecentIndex(this.streamUrl);
            current = matched >= 0 ? matched : 0;
        }
        int nextIdx = Math.floorMod(current + step, recentUrls.size());
        this.activeRecentIndex = nextIdx;
        String nextUrl = recentUrls.get(nextIdx);
        this.streamUrl = nextUrl;

        if (this.playing) {
            pullFromBattery();
            if (energyBuffer.getEnergyStored() > 0) {
                this.drainTickCounter = 0;
            } else {
                this.playing = false;
                this.drainTickCounter = 0;
            }
        }
        this.lowPowerLevel = computeLowPowerLevel();
        setChanged();
        syncToTrackingClients();
        return nextUrl;
    }

    /**
     * Extracts a compact human-readable station label (host + short path if relevant) for actionbar feedback.
     */
    public static String formatShortStationName(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost();
            if (host != null && !host.isEmpty()) {
                if (host.startsWith("www.")) host = host.substring(4);
                String path = uri.getPath();
                if (path != null && path.length() > 1) {
                    String cleanPath = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
                    int slash = cleanPath.lastIndexOf('/');
                    String tail = slash >= 0 ? cleanPath.substring(slash + 1) : cleanPath;
                    if (!tail.isEmpty() && tail.length() <= 14 && !tail.equalsIgnoreCase("stream")) {
                        String combined = host + "/" + tail;
                        return combined.length() <= 28 ? combined : host;
                    }
                }
                return host.length() <= 28 ? host : host.substring(0, 25) + "...";
            }
        } catch (Exception ignored) {
        }
        return url.length() <= 28 ? url : url.substring(0, 25) + "...";
    }

    // ==================== GETTERS & CLIENT SYNC ====================

    public String getStreamUrl() { return streamUrl; }
    public boolean isPlaying() { return playing; }
    public boolean isMuted() { return muted; }
    public float getVolume() { return volume; }
    public int getEnergyStored() { return energyBuffer.getEnergyStored(); }
    public int getMaxEnergyStored() { return MAX_ENERGY; }
    public int getActiveRecentIndex() { return activeRecentIndex; }
    public int getLowPowerLevel() { return lowPowerLevel; }
    public ItemStackHandler getBatteryHandler() { return batteryHandler; }
    public List<String> getRecentUrls() { return Collections.unmodifiableList(recentUrls); }

    public PortableRadioSyncPacket createSyncPacket() {
        return new PortableRadioSyncPacket(
                worldPosition, streamUrl, playing, muted, volume,
                energyBuffer.getEnergyStored(), activeRecentIndex, lowPowerLevel, new ArrayList<>(recentUrls)
        );
    }

    public void syncToTrackingClients() {
        if (level instanceof ServerLevel serverLevel) {
            PacketDistributor.sendToPlayersTrackingChunk(serverLevel, new ChunkPos(worldPosition), createSyncPacket());
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    public void syncToPlayer(ServerPlayer player) {
        PacketDistributor.sendToPlayer(player, createSyncPacket());
    }

    public void applyClientSync(String url, boolean isPlaying, boolean isMuted, float vol, int energy, int recentIndex, int lowPower, List<String> recent) {
        this.streamUrl = url != null ? sanitizeStreamUrl(url) : "";
        this.playing = isPlaying;
        this.muted = isMuted;
        this.volume = Mth.clamp(vol, 0.0f, 1.0f);
        this.energyBuffer.setEnergy(energy);
        this.lowPowerLevel = Mth.clamp(lowPower, 0, 10);
        this.recentUrls.clear();
        if (recent != null) {
            Set<String> seenKeys = new HashSet<>();
            for (int i = 0; i < recent.size() && this.recentUrls.size() < MAX_RECENT_URLS; i++) {
                String u = sanitizeStreamUrl(recent.get(i));
                if (!u.isEmpty() && seenKeys.add(canonicalRecentKey(u))) {
                    this.recentUrls.add(u);
                }
            }
        }
        this.activeRecentIndex = sanitizeRecentIndex(recentIndex);
        notifyClientAudioTrack();
    }

    private int sanitizeRecentIndex(int rawIndex) {
        if (recentUrls.isEmpty()) return -1;
        if (rawIndex >= 0 && rawIndex < recentUrls.size()
                && isSameStreamUrl(recentUrls.get(rawIndex), this.streamUrl)) {
            return rawIndex;
        }
        int matched = findRecentIndex(this.streamUrl);
        if (matched >= 0) return matched;
        if (rawIndex >= 0 && rawIndex < recentUrls.size()) return rawIndex;
        return 0;
    }

    // ==================== CLIENT AUDIO LIFECYCLE HOOKS ====================

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && level.isClientSide) {
            notifyClientAudioTrack();
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level != null && level.isClientSide) {
            notifyClientAudioRemove();
        }
    }

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        if (level != null && level.isClientSide) {
            notifyClientAudioRemove();
        }
    }

    private void notifyClientAudioTrack() {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            PortableRadioClientHooks.onRadioLoadedOrSynced(worldPosition);
        }
    }

    private void notifyClientAudioRemove() {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            PortableRadioClientHooks.onRadioRemoved(worldPosition);
        }
    }

    // ==================== NBT & CHUNK SYNC ====================

    @Override
    protected void saveAdditional(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("StreamUrl", streamUrl);
        tag.putBoolean("Playing", playing);
        tag.putBoolean("Muted", muted);
        tag.putFloat("Volume", volume);
        tag.putInt("DrainTicks", drainTickCounter);
        tag.putInt("Energy", energyBuffer.getEnergyStored());
        tag.putInt("ActiveRecentIndex", activeRecentIndex);
        tag.putByte("LowPowerLevel", (byte) lowPowerLevel);
        tag.put("Battery", batteryHandler.serializeNBT(registries));

        ListTag recentTag = new ListTag();
        for (String u : recentUrls) {
            recentTag.add(StringTag.valueOf(u));
        }
        tag.put("RecentUrls", recentTag);
    }

    @Override
    protected void loadAdditional(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        String rawStreamUrl = tag.getString("StreamUrl");
        streamUrl = sanitizeStreamUrl(rawStreamUrl);
        if (streamUrl.length() > MAX_URL_LENGTH) streamUrl = streamUrl.substring(0, MAX_URL_LENGTH);
        playing = tag.getBoolean("Playing");
        muted = tag.getBoolean("Muted");
        volume = tag.contains("Volume") ? Mth.clamp(tag.getFloat("Volume"), 0.0f, 1.0f) : DEFAULT_VOLUME;
        drainTickCounter = Math.max(0, tag.getInt("DrainTicks"));
        energyBuffer.setEnergy(tag.getInt("Energy"));
        if (tag.contains("Battery")) {
            batteryHandler.deserializeNBT(registries, tag.getCompound("Battery"));
        }

        recentUrls.clear();
        boolean cleanedLegacyRecents = !streamUrl.equals(rawStreamUrl);
        if (tag.contains("RecentUrls", Tag.TAG_LIST)) {
            ListTag list = tag.getList("RecentUrls", Tag.TAG_STRING);
            Set<String> seenKeys = new HashSet<>();
            for (int i = 0; i < list.size(); i++) {
                String raw = list.getString(i);
                String sanitized = sanitizeStreamUrl(raw);
                if (sanitized.isEmpty()) {
                    if (!raw.isEmpty()) cleanedLegacyRecents = true;
                    continue;
                }
                if (sanitized.length() > MAX_URL_LENGTH) {
                    sanitized = sanitized.substring(0, MAX_URL_LENGTH);
                }
                String key = canonicalRecentKey(sanitized);
                if (seenKeys.add(key)) {
                    if (recentUrls.size() < MAX_RECENT_URLS) {
                        recentUrls.add(sanitized);
                    } else {
                        cleanedLegacyRecents = true;
                    }
                    if (!sanitized.equals(raw)) {
                        cleanedLegacyRecents = true;
                    }
                } else {
                    cleanedLegacyRecents = true;
                }
            }
        }
        int loadedIdx = tag.contains("ActiveRecentIndex") ? tag.getInt("ActiveRecentIndex") : -1;
        this.activeRecentIndex = sanitizeRecentIndex(loadedIdx);
        this.pendingCleanupSave = cleanedLegacyRecents || this.activeRecentIndex != loadedIdx;
        this.lowPowerLevel = tag.contains("LowPowerLevel") ? Mth.clamp(tag.getByte("LowPowerLevel") & 0xFF, 0, 10) : 0;
    }

    @Override
    public @NotNull CompoundTag getUpdateTag(@NotNull HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        saveAdditional(tag, registries);
        return tag;
    }

    @Override
    public void handleUpdateTag(@NotNull CompoundTag tag, @NotNull HolderLookup.Provider registries) {
        loadAdditional(tag, registries);
        if (level != null && level.isClientSide) {
            notifyClientAudioTrack();
        }
    }

    @Override
    public @Nullable Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public void onDataPacket(@NotNull Connection net, @NotNull ClientboundBlockEntityDataPacket pkt, @NotNull HolderLookup.Provider registries) {
        CompoundTag tag = pkt.getTag();
        if (tag != null) {
            loadAdditional(tag, registries);
            if (level != null && level.isClientSide) {
                notifyClientAudioTrack();
            }
        }
    }

    // ==================== MENU PROVIDER ====================

    @Override
    public @NotNull Component getDisplayName() {
        return Component.translatable("block.trd.portable_radio");
    }

    @Override
    public @Nullable AbstractContainerMenu createMenu(int containerId, @NotNull Inventory playerInventory, @NotNull Player player) {
        return new PortableRadioMenu(containerId, playerInventory, this, this.data);
    }

    private static final class RadioEnergyBuffer extends EnergyStorage {
        RadioEnergyBuffer(int capacity) {
            super(capacity, capacity, capacity);
        }

        void setEnergy(int value) {
            this.energy = Mth.clamp(value, 0, this.capacity);
        }
    }
}
