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

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Battery-only Portable Radio BlockEntity.
 * - Exposes NO external block energy capability (runs strictly on batteries in slot 0).
 * - Internal 4000 FE buffer auto-pulls from inserted battery.
 * - Consumes exactly 4 FE/s while playing (1 FE every 5 ticks, zero rounding loss); 0 FE when stopped.
 * - Stores up to 6 deduplicated recent http/https URLs (newest first).
 */
public class PortableRadioBlockEntity extends BlockEntity implements MenuProvider {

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

    public static boolean isValidStreamUrl(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_URL_LENGTH) return false;
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null) return false;
            String lower = scheme.toLowerCase(Locale.ROOT);
            if (!lower.equals("http") && !lower.equals("https")) return false;
            return uri.getHost() != null && !uri.getHost().isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    // ==================== SERVER TICK ====================

    public static void serverTick(Level level, BlockPos pos, BlockState state, PortableRadioBlockEntity radio) {
        boolean dirty = false;
        boolean stateChanged = false;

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
        String trimmed = rawUrl != null ? rawUrl.trim() : "";
        if (!isValidStreamUrl(trimmed)) return;

        this.streamUrl = trimmed;
        addRecentUrl(trimmed);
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

    private void addRecentUrl(String url) {
        recentUrls.removeIf(u -> u.equals(url));
        recentUrls.add(0, url);
        while (recentUrls.size() > MAX_RECENT_URLS) {
            recentUrls.remove(recentUrls.size() - 1);
        }
        this.activeRecentIndex = 0;
    }

    // ==================== IN-WORLD PHYSICAL KNOB & BUTTON ACTIONS ====================

    /**
     * Handles an in-world click on the physical green PLAY button using the same server playback rules as the GUI.
     */
    public InWorldPlayResult handleInWorldPlayClick() {
        if (level == null || level.isClientSide) return InWorldPlayResult.NO_URL;

        String targetUrl = this.streamUrl != null ? this.streamUrl.trim() : "";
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
            int existingIdx = recentUrls.indexOf(targetUrl);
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
            int matched = recentUrls.indexOf(this.streamUrl);
            current = matched >= 0 ? matched : 0;
        }
        int nextIdx = Math.floorMod(current + step, recentUrls.size());
        this.activeRecentIndex = nextIdx;
        String nextUrl = recentUrls.get(nextIdx);
        this.streamUrl = nextUrl;

        pullFromBattery();
        if (this.playing || energyBuffer.getEnergyStored() > 0) {
            if (energyBuffer.getEnergyStored() > 0) {
                this.playing = true;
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
        this.streamUrl = url != null ? url : "";
        this.playing = isPlaying;
        this.muted = isMuted;
        this.volume = Mth.clamp(vol, 0.0f, 1.0f);
        this.energyBuffer.setEnergy(energy);
        this.lowPowerLevel = Mth.clamp(lowPower, 0, 10);
        this.recentUrls.clear();
        if (recent != null) {
            for (int i = 0; i < Math.min(MAX_RECENT_URLS, recent.size()); i++) {
                String u = recent.get(i);
                if (u != null && !u.isEmpty()) this.recentUrls.add(u);
            }
        }
        this.activeRecentIndex = sanitizeRecentIndex(recentIndex);
        notifyClientAudioTrack();
    }

    private int sanitizeRecentIndex(int rawIndex) {
        if (recentUrls.isEmpty()) return -1;
        if (rawIndex >= 0 && rawIndex < recentUrls.size()) return rawIndex;
        int matched = recentUrls.indexOf(this.streamUrl);
        return matched >= 0 ? matched : 0;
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
        streamUrl = tag.getString("StreamUrl");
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
        if (tag.contains("RecentUrls", Tag.TAG_LIST)) {
            ListTag list = tag.getList("RecentUrls", Tag.TAG_STRING);
            for (int i = 0; i < Math.min(MAX_RECENT_URLS, list.size()); i++) {
                String s = list.getString(i);
                if (!s.isEmpty()) recentUrls.add(s);
            }
        }
        int loadedIdx = tag.contains("ActiveRecentIndex") ? tag.getInt("ActiveRecentIndex") : -1;
        this.activeRecentIndex = sanitizeRecentIndex(loadedIdx);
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
