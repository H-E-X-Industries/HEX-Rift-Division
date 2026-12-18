package com.trd.client.overlay.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import com.trd.client.audio.PortableRadioAudioManager;
import com.trd.main.MainRegistry;
import com.trd.menu.industrial.PortableRadioMenu;
import com.trd.network.packet.industrial.radio.PortableRadioActionPacket;
import com.trd.sound.ModSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.List;

/**
 * Pixel-perfect GUI screen for the Portable Radio (textures/gui/radio_gui_tech.png, 256x256).
 * Every panel, slot, recessed window, and sprite coordinate is measured 1:1 from radio_gui_tech.png.
 */
public class PortableRadioScreen extends AbstractContainerScreen<PortableRadioMenu> {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-PortableRadio");

    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/gui/radio_gui_tech.png");

    // Main GUI footprint (top radio+energy unit 0..111, 8px transparent gap 112..119, 9x4 player inventory 120..211)
    private static final int GUI_W = 176;
    private static final int GUI_H = 212;

    // Top status LED sockets & 4x4 LED sprites
    private static final int LED_LEFT_X = 110, LED_LEFT_Y = 12;
    private static final int LED_RIGHT_X = 124, LED_RIGHT_Y = 12;
    private static final int LED_SIZE = 4;
    private static final int ATLAS_LED_RED_U = 209;
    private static final int ATLAS_LED_OCHRE_U = 216;
    private static final int ATLAS_LED_GREEN_U = 223;
    private static final int ATLAS_LED_CYAN_U = 230;
    private static final int ATLAS_LED_V = 70;

    // URL input field inside recessed box (7..118, 20..33) framed by ochre corner brackets
    private static final int URL_HIT_X = 7, URL_HIT_Y = 20, URL_HIT_W = 112, URL_HIT_H = 14;
    private static final int URL_X = 10, URL_Y = 23, URL_W = 106, URL_H = 9;

    // Enter (↵) button (16x14, 2-state: dark idle left, green active/hover right)
    private static final int ENTER_X = 121, ENTER_Y = 20, ENTER_W = 16, ENTER_H = 14;
    private static final int ATLAS_ENTER_NORMAL_U = 182;
    private static final int ATLAS_ENTER_ACTIVE_U = 202;
    private static final int ATLAS_ENTER_V = 140;

    // Scrollable Recents list (4 visible 68x12 rows separated by 1px dividers at y=50, 63, 76)
    private static final int RECENTS_HIT_X = 7, RECENTS_HIT_Y = 37, RECENTS_HIT_W = 80, RECENTS_HIT_H = 53;
    private static final int ROW_X = 8, ROW_Y0 = 38, ROW_STEP_Y = 13, ROW_W = 68, ROW_H = 12;
    private static final int VISIBLE_ROWS = 4;
    private static final int ATLAS_ROW_SEL_U = 7, ATLAS_ROW_SEL_V = 226;
    private static final int ATLAS_DEL_NORMAL_U = 83, ATLAS_DEL_HOVER_U = 93, ATLAS_DEL_V = 228;
    private static final int DEL_W = 6, DEL_H = 6;
    private static final int DEL_X = ROW_X + ROW_W - DEL_W - 2; // 68 (2px inside right edge 76)
    private static final int DEL_OFFSET_Y = (ROW_H - DEL_H) / 2; // 3 (vertically centered in 12px row)
    private static final int DEL_HIT_PAD = 1;
    private static final int ROW_TEXT_MAX_W = ROW_W - 4 - (DEL_W + 4); // 54px (stops 2px before '×')

    // Vertical scrollbar track (79..86, 37..89 -> inner 6x51 at 80, 38) & 6x18 thumb sprites (2-state: gray active, dark disabled)
    private static final int SCROLL_X = 79, SCROLL_Y = 37, SCROLL_W = 8, SCROLL_H = 53;
    private static final int THUMB_X = 80, THUMB_Y0 = 38, THUMB_W = 6, THUMB_H = 18, THUMB_TRAVEL = 33;
    private static final int ATLAS_THUMB_NORMAL_U = 209;
    private static final int ATLAS_THUMB_DISABLED_U = 217;
    private static final int ATLAS_THUMB_V = 78;

    // Play & Stop buttons (23x14, 2-state: idle top row, bright active/hover bottom row)
    private static final int PLAY_X = 89, PLAY_Y = 37, BTN_W = 23, BTN_H = 14;
    private static final int STOP_X = 114, STOP_Y = 37;
    private static final int ATLAS_PLAY_U = 182, ATLAS_STOP_U = 209;
    private static final int ATLAS_BTN_NORMAL_V = 103;
    private static final int ATLAS_BTN_ACTIVE_V = 120;

    // Equalizer columns (7 bands at x=92..125, y=55..86; red tick scale occupies x=132..135)
    private static final int EQ_BANDS = 7;
    private static final int EQ_COL_X0 = 92, EQ_COL_PITCH = 5, EQ_COL_Y = 55, EQ_COL_W = 4, EQ_COL_H = 32;
    private static final int ATLAS_EQ_LIT_U = 182, ATLAS_EQ_UNLIT_U = 189, ATLAS_EQ_V = 190;
    private static final int ATLAS_EQ_PEAK_U = 197, ATLAS_EQ_PEAK_V = 190, EQ_PEAK_H = 2;

    // Bottom Speaker/Mute button (14x14, staggered 2-column bank on right side of atlas)
    private static final int SPEAKER_X = 7, SPEAKER_Y = 93, SPEAKER_W = 14, SPEAKER_H = 14;
    private static final int ATLAS_SPK_FULL_U = 182, ATLAS_SPK_FULL_V = 171;
    private static final int ATLAS_SPK_LOW_U = 203, ATLAS_SPK_LOW_V = 160;
    private static final int ATLAS_SPK_MUTED_U = 207, ATLAS_SPK_MUTED_V = 178;

    // Bottom Volume slider channel (24..136, 94..105 -> inner track 107x4 at 27, 97)
    private static final int VOL_HIT_X = 24, VOL_HIT_Y = 94, VOL_HIT_W = 113, VOL_HIT_H = 12;
    private static final int VOL_TRACK_X = 27, VOL_TRACK_Y = 97, VOL_TRACK_W = 107, VOL_TRACK_H = 4;
    private static final int ATLAS_VOL_FILL_U = 7, ATLAS_VOL_FILL_V = 218;
    private static final int KNOB_W = 6, KNOB_H = 9, KNOB_Y = 94, KNOB_TRAVEL = VOL_TRACK_W - KNOB_W;
    private static final int ATLAS_KNOB_NORMAL_U = 182, ATLAS_KNOB_V = 158;

    // Side Energy Module glass tube (outer 153..170, 6..81 -> inner 16x74 at 154, 7; single cyan-blue fill at 182, 4)
    private static final int ENERGY_BOX_X = 153, ENERGY_BOX_Y = 6, ENERGY_BOX_W = 18, ENERGY_BOX_H = 76;
    private static final int ENERGY_FILL_X = 154, ENERGY_FILL_Y = 7, ENERGY_FILL_W = 16, ENERGY_FILL_H = 74;
    private static final int ATLAS_ENERGY_CYAN_U = 182, ATLAS_ENERGY_V = 4;

    private static final float LOW_ENERGY_RATIO = 0.20f;
    private static final long CLICK_FLASH_MS = 140L;

    private EditBox urlInput;
    private boolean draggingSlider = false;
    private boolean draggingScrollbar = false;
    private boolean draggingUrlText = false;
    private boolean pressingPlay = false;
    private boolean pressingStop = false;
    private boolean pressingEnter = false;
    private long stopFlashUntilMs = 0L;
    private long enterFlashUntilMs = 0L;
    private float dragVolume = PortableRadioBlockEntity.DEFAULT_VOLUME;
    private long lastVolumeSendMs = 0L;
    private int scrollOffset = 0;

    private int lastClickedRow = -1;
    private long lastRowClickMs = 0L;
    private long lastUrlClickMs = 0L;

    // Zero-allocation real-time 7-band FFT equalizer ballistics buffers
    private final float[] rawSpectrum = new float[EQ_BANDS];
    private final float[] bandLevels = new float[EQ_BANDS];
    private final float[] bandPeaks = new float[EQ_BANDS];
    private final float[] bandPeakHold = new float[EQ_BANDS];
    private final float[] bandPeakVel = new float[EQ_BANDS];
    private long lastFrameNanos = 0L;
    private float animClockSec = 0.0f;

    public PortableRadioScreen(PortableRadioMenu menu, Inventory playerInventory, Component title) {
        super(menu, playerInventory, title);
        this.imageWidth = GUI_W;
        this.imageHeight = GUI_H;
        this.titleLabelX = -1000;
        this.inventoryLabelX = -1000;
    }

    @Override
    protected void init() {
        super.init();

        this.dragVolume = menu.getVolume();
        this.lastFrameNanos = System.nanoTime();
        String existingUrl = menu.getBlockEntity().getStreamUrl();

        this.urlInput = new EditBox(
                this.font,
                this.leftPos + URL_X,
                this.topPos + URL_Y,
                URL_W,
                URL_H,
                Component.translatable("gui.trd.portable_radio.url")
        );
        this.urlInput.setMaxLength(PortableRadioBlockEntity.MAX_URL_LENGTH);
        this.urlInput.setBordered(false);
        this.urlInput.setTextColor(0xFFE0E4E8);
        this.urlInput.setTextColorUneditable(0xFF909498);
        this.urlInput.setValue(existingUrl != null ? existingUrl : "");
        this.urlInput.moveCursorToStart(false);
        this.urlInput.setHint(Component.literal("https://...").withStyle(ChatFormatting.DARK_GRAY));
        this.addRenderableWidget(this.urlInput);
    }

    @Override
    public void removed() {
        super.removed();
        pressingPlay = false;
        pressingStop = false;
        pressingEnter = false;
        stopFlashUntilMs = 0L;
        enterFlashUntilMs = 0L;
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (!draggingSlider) {
            dragVolume = menu.getVolume();
        }
        int maxScroll = getMaxScroll();
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
    }

    private int getMaxScroll() {
        return Math.max(0, menu.getBlockEntity().getRecentUrls().size() - VISIBLE_ROWS);
    }

    private float getDisplayedVolume() {
        return draggingSlider ? dragVolume : menu.getVolume();
    }

    // ==================== RENDERING ====================

    @Override
    protected void renderBg(@NotNull GuiGraphics gui, float partialTick, int mouseX, int mouseY) {
        int gx = this.leftPos;
        int gy = this.topPos;

        long nowNanos = System.nanoTime();
        float dt = (lastFrameNanos == 0L) ? 0.016f : Mth.clamp((nowNanos - lastFrameNanos) * 1.0e-9f, 0.001f, 0.1f);
        lastFrameNanos = nowNanos;
        animClockSec += dt;

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();

        // 1. Base GUI background with alpha transparency preserved (0..175, 0..211)
        gui.blit(TEXTURE, gx, gy, 0, 0, GUI_W, GUI_H, 256, 256);

        // 2. Side Energy Module glass tube fill (bottom-up single cyan-blue fill; low-energy state shown on right top LED)
        int stored = menu.getEnergyStored();
        int max = menu.getMaxEnergy();
        float energyRatio = (max > 0) ? Mth.clamp(stored / (float) max, 0.0f, 1.0f) : 0.0f;
        boolean lowPower = stored > 0 && energyRatio < LOW_ENERGY_RATIO;
        if (stored > 0 && max > 0) {
            int fillH = Math.max(1, Math.min(ENERGY_FILL_H, Math.round(ENERGY_FILL_H * energyRatio)));
            int yOff = ENERGY_FILL_H - fillH;
            gui.blit(
                    TEXTURE,
                    gx + ENERGY_FILL_X, gy + ENERGY_FILL_Y + yOff,
                    ATLAS_ENERGY_CYAN_U, ATLAS_ENERGY_V + yOff,
                    ENERGY_FILL_W, fillH,
                    256, 256
            );
        }

        // 3. Top status LEDs based on live playback / stream / power state
        boolean playing = menu.isPlaying();
        float vol = getDisplayedVolume();
        boolean muted = menu.isMuted() || vol <= 0.001f;
        boolean hasError = PortableRadioAudioManager.getLastError(menu.getBlockPos()) != null;
        boolean audioActive = PortableRadioAudioManager.isBufferingOrPlaying(menu.getBlockPos());

        // Left LED socket (110, 12): playback & stream link status (decoupled from battery/energy)
        int leftLedU = -1;
        if (hasError) {
            leftLedU = ATLAS_LED_RED_U;
        } else if (playing) {
            if (!audioActive) {
                // Slow blink ochre while connecting/buffering
                if (((int) (animClockSec * 4.0f) & 1) == 0) {
                    leftLedU = ATLAS_LED_OCHRE_U;
                }
            } else {
                leftLedU = ATLAS_LED_CYAN_U;
            }
        }
        if (leftLedU >= 0) {
            gui.blit(TEXTURE, gx + LED_LEFT_X, gy + LED_LEFT_Y, leftLedU, ATLAS_LED_V, LED_SIZE, LED_SIZE, 256, 256);
        }

        // Right LED socket (124, 12): dedicated battery energy indicator (green >=20%, ochre <20%, red empty)
        int rightLedU = (stored <= 0) ? ATLAS_LED_RED_U : (lowPower ? ATLAS_LED_OCHRE_U : ATLAS_LED_GREEN_U);
        gui.blit(TEXTURE, gx + LED_RIGHT_X, gy + LED_RIGHT_Y, rightLedU, ATLAS_LED_V, LED_SIZE, LED_SIZE, 256, 256);

        long nowMs = System.currentTimeMillis();

        // 4. Enter (↵) button (2-state: dark idle / green ONLY while pressed or brief Enter-key flash — never on hover)
        if (pressingEnter && !isInRect(mouseX, mouseY, gx + ENTER_X, gy + ENTER_Y, ENTER_W, ENTER_H)) {
            pressingEnter = false;
        }
        int enterU = (pressingEnter || nowMs < enterFlashUntilMs) ? ATLAS_ENTER_ACTIVE_U : ATLAS_ENTER_NORMAL_U;
        gui.blit(TEXTURE, gx + ENTER_X, gy + ENTER_Y, enterU, ATLAS_ENTER_V, ENTER_W, ENTER_H, 256, 256);

        // 5. Play & Stop buttons (2-state: idle / bright ONLY while actively playing or pressed — never on hover)
        if (pressingPlay && !isInRect(mouseX, mouseY, gx + PLAY_X, gy + PLAY_Y, BTN_W, BTN_H)) {
            pressingPlay = false;
        }
        int playV = (playing || pressingPlay) ? ATLAS_BTN_ACTIVE_V : ATLAS_BTN_NORMAL_V;
        gui.blit(TEXTURE, gx + PLAY_X, gy + PLAY_Y, ATLAS_PLAY_U, playV, BTN_W, BTN_H, 256, 256);

        if (pressingStop && !isInRect(mouseX, mouseY, gx + STOP_X, gy + STOP_Y, BTN_W, BTN_H)) {
            pressingStop = false;
        }
        int stopV = (pressingStop || nowMs < stopFlashUntilMs) ? ATLAS_BTN_ACTIVE_V : ATLAS_BTN_NORMAL_V;
        gui.blit(TEXTURE, gx + STOP_X, gy + STOP_Y, ATLAS_STOP_U, stopV, BTN_W, BTN_H, 256, 256);

        // 6. Scrollable Recents list (4 rows of 68x12 with single selected highlight bar and right-aligned '×' delete button)
        List<String> recent = menu.getBlockEntity().getRecentUrls();
        int maxScroll = getMaxScroll();
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        String activeKey = PortableRadioBlockEntity.canonicalRecentKey(menu.getBlockEntity().getStreamUrl());
        String typedKey = PortableRadioBlockEntity.canonicalRecentKey(urlInput.getValue());

        // Highlight at most one row: prefer the URL currently selected in the input box, falling back to active station
        int selectedDataIdx = -1;
        if (!typedKey.isEmpty()) {
            for (int j = 0; j < recent.size(); j++) {
                if (typedKey.equals(PortableRadioBlockEntity.canonicalRecentKey(recent.get(j)))) {
                    selectedDataIdx = j;
                    break;
                }
            }
        }
        if (selectedDataIdx < 0 && !activeKey.isEmpty()) {
            for (int j = 0; j < recent.size(); j++) {
                if (activeKey.equals(PortableRadioBlockEntity.canonicalRecentKey(recent.get(j)))) {
                    selectedDataIdx = j;
                    break;
                }
            }
        }

        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int dataIdx = scrollOffset + i;
            int ry = gy + ROW_Y0 + i * ROW_STEP_Y;
            if (dataIdx >= recent.size()) continue;

            String entryUrl = recent.get(dataIdx);
            boolean isSelected = (dataIdx == selectedDataIdx);
            boolean isHovered = isInRect(mouseX, mouseY, gx + ROW_X, ry, ROW_W, ROW_H);
            boolean hoverDelete = isInDeleteButton(mouseX, mouseY, gx, ry);

            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            if (isSelected) {
                gui.blit(TEXTURE, gx + ROW_X, ry, ATLAS_ROW_SEL_U, ATLAS_ROW_SEL_V, ROW_W, ROW_H, 256, 256);
            } else if (isHovered) {
                gui.fill(gx + ROW_X, ry, gx + ROW_X + ROW_W, ry + ROW_H, 0x24FFFFFF);
            }

            // Clean scaled station label clipped so it never overlaps the right-aligned '×' delete icon
            String label = formatShortStationName(entryUrl);
            gui.pose().pushPose();
            float scale = 0.75f;
            gui.pose().translate(gx + ROW_X + 4, ry + 3.0f, 0.0f);
            gui.pose().scale(scale, scale, 1.0f);
            String clipped = this.font.plainSubstrByWidth(label, (int) (ROW_TEXT_MAX_W / scale));
            int color = isSelected ? 0xFFF2ECE0 : (isHovered ? 0xFFE4E8EC : 0xFFC2C8CE);
            gui.drawString(this.font, clipped, 0, 0, color, false);
            gui.pose().popPose();

            // Draw right-aligned 6x6 '×' delete sprite after highlight bar & text (gray normally, red on hover)
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            int delU = hoverDelete ? ATLAS_DEL_HOVER_U : ATLAS_DEL_NORMAL_U;
            gui.blit(TEXTURE, gx + DEL_X, ry + DEL_OFFSET_Y, delU, ATLAS_DEL_V, DEL_W, DEL_H, 256, 256);
        }

        // 7. Vertical scrollbar thumb (2-state: gray when scrollable, dark when disabled)
        int thumbRelY = THUMB_Y0 + (maxScroll > 0 ? Math.round((scrollOffset / (float) maxScroll) * THUMB_TRAVEL) : 0);
        int thumbU = (maxScroll <= 0) ? ATLAS_THUMB_DISABLED_U : ATLAS_THUMB_NORMAL_U;
        gui.blit(TEXTURE, gx + THUMB_X, gy + thumbRelY, thumbU, ATLAS_THUMB_V, THUMB_W, THUMB_H, 256, 256);

        // 8. Bottom Speaker / Mute button (full / low / muted)
        int spkU = muted ? ATLAS_SPK_MUTED_U : (vol <= 0.35f ? ATLAS_SPK_LOW_U : ATLAS_SPK_FULL_U);
        int spkV = muted ? ATLAS_SPK_MUTED_V : (vol <= 0.35f ? ATLAS_SPK_LOW_V : ATLAS_SPK_FULL_V);
        gui.blit(TEXTURE, gx + SPEAKER_X, gy + SPEAKER_Y, spkU, spkV, SPEAKER_W, SPEAKER_H, 256, 256);

        // 9. Bottom Volume slider (clipped green-ochre-red fill bar + single gray metallic knob)
        float effectiveVol = muted ? 0.0f : vol;
        int fillW = Mth.clamp(Math.round(effectiveVol * VOL_TRACK_W), 0, VOL_TRACK_W);
        if (fillW > 0) {
            gui.blit(
                    TEXTURE,
                    gx + VOL_TRACK_X, gy + VOL_TRACK_Y,
                    ATLAS_VOL_FILL_U, ATLAS_VOL_FILL_V,
                    fillW, VOL_TRACK_H,
                    256, 256
            );
        }
        int knobRelX = VOL_TRACK_X + Math.round(vol * KNOB_TRAVEL);
        gui.blit(TEXTURE, gx + knobRelX, gy + KNOB_Y, ATLAS_KNOB_NORMAL_U, ATLAS_KNOB_V, KNOB_W, KNOB_H, 256, 256);

        // 10. Real-time 7-band FFT Spectrum Equalizer + gravity peak-hold caps
        renderEqualizer(gui, gx, gy, dt, playing && !muted && stored > 0 && vol > 0.001f, vol);
    }

    private void renderEqualizer(GuiGraphics gui, int gx, int gy, float dt, boolean activePlayback, float volume) {
        if (activePlayback) {
            PortableRadioAudioManager.getSpectrumBands(menu.getBlockPos(), rawSpectrum);
        } else {
            for (int b = 0; b < EQ_BANDS; b++) {
                rawSpectrum[b] = 0.0f;
            }
        }

        // Subtle perceptual amplitude scaling with radio volume (clearly visible even at low-moderate volume; 0 when muted/off)
        float volScale = activePlayback ? (0.55f + 0.45f * Mth.sqrt(Mth.clamp(volume, 0.0f, 1.0f))) : 0.0f;

        // Frame-rate-independent exponential attack/decay ballistics (fast punchy attack, smooth decay)
        float attackAlpha = 1.0f - (float) Math.exp(-dt * 28.0f);
        float decayAlpha = 1.0f - (float) Math.exp(-dt * 7.5f);

        for (int b = 0; b < EQ_BANDS; b++) {
            float target = activePlayback ? Mth.clamp(rawSpectrum[b] * volScale, 0.0f, 1.0f) : 0.0f;

            float cur = bandLevels[b];
            if (target > cur) {
                cur += (target - cur) * attackAlpha;
            } else {
                cur += (target - cur) * decayAlpha;
            }
            if (cur < 0.005f && target <= 0.0f) {
                cur = 0.0f;
            }
            bandLevels[b] = cur;

            // Peak-hold cap: hold briefly at local peak (~200 ms), then drop smoothly with gravity
            if (cur >= bandPeaks[b]) {
                bandPeaks[b] = cur;
                bandPeakHold[b] = 0.20f;
                bandPeakVel[b] = 0.0f;
            } else if (bandPeakHold[b] > 0.0f) {
                bandPeakHold[b] -= dt;
            } else {
                bandPeakVel[b] = Math.min(3.5f, bandPeakVel[b] + dt * 4.8f);
                bandPeaks[b] = Math.max(cur, bandPeaks[b] - bandPeakVel[b] * dt);
                if (bandPeaks[b] < 0.005f && cur <= 0.0f) {
                    bandPeaks[b] = 0.0f;
                    bandPeakVel[b] = 0.0f;
                }
            }

            int colX = gx + EQ_COL_X0 + b * EQ_COL_PITCH;
            int colY = gy + EQ_COL_Y;

            // Draw full unlit LED column backdrop (16 crisp 2px-pitch segments)
            gui.blit(TEXTURE, colX, colY, ATLAS_EQ_UNLIT_U, ATLAS_EQ_V, EQ_COL_W, EQ_COL_H, 256, 256);

            // Draw lit bottom-up LED segments quantized to exact 2px segment rows
            int litSegs = Mth.clamp(Math.round(cur * 16.0f), 0, 16);
            if (litSegs > 0) {
                int litH = litSegs * 2;
                int yOff = EQ_COL_H - litH;
                gui.blit(TEXTURE, colX, colY + yOff, ATLAS_EQ_LIT_U, ATLAS_EQ_V + yOff, EQ_COL_W, litH, 256, 256);
            }

            // Draw yellow peak-hold cap when above idle threshold
            int peakSeg = Mth.clamp(Math.round(bandPeaks[b] * 16.0f), 0, 16);
            if (peakSeg > 0 && bandPeaks[b] > 0.03f) {
                int peakY = colY + EQ_COL_H - peakSeg * 2;
                gui.blit(TEXTURE, colX, peakY, ATLAS_EQ_PEAK_U, ATLAS_EQ_PEAK_V, EQ_COL_W, EQ_PEAK_H, 256, 256);
            }
        }
    }

    @Override
    public void render(@NotNull GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(gui, mouseX, mouseY, partialTick);
        super.render(gui, mouseX, mouseY, partialTick);
        this.renderTooltip(gui, mouseX, mouseY);
        this.renderCustomTooltips(gui, mouseX, mouseY);
    }

    @Override
    protected void renderLabels(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY) {
        // Suppress vanilla title & inventory labels so nothing overlaps the hazard bar or slots.
    }

    private void renderCustomTooltips(GuiGraphics gui, int mouseX, int mouseY) {
        int gx = this.leftPos;
        int gy = this.topPos;

        // Side energy glass tube tooltip
        if (isInRect(mouseX, mouseY, gx + ENERGY_BOX_X, gy + ENERGY_BOX_Y, ENERGY_BOX_W, ENERGY_BOX_H)) {
            int stored = menu.getEnergyStored();
            int max = menu.getMaxEnergy();
            boolean lowPower = max > 0 && (stored / (float) max) < LOW_ENERGY_RATIO;
            String drainKey = menu.isPlaying() ? "tooltip.trd.portable_radio.drain_active" : "tooltip.trd.portable_radio.drain_idle";
            gui.renderComponentTooltip(this.font, List.of(
                    Component.translatable("tooltip.trd.energy", stored, max)
                            .withStyle(stored <= 0 ? ChatFormatting.RED : (lowPower ? ChatFormatting.GOLD : ChatFormatting.AQUA)),
                    Component.translatable(drainKey).withStyle(ChatFormatting.GRAY)
            ), mouseX, mouseY);
            return;
        }

        // Speaker / Mute button tooltip
        if (isInRect(mouseX, mouseY, gx + SPEAKER_X, gy + SPEAKER_Y, SPEAKER_W, SPEAKER_H)) {
            int pct = Math.round(getDisplayedVolume() * 100.0f);
            Component line = menu.isMuted()
                    ? Component.translatable("tooltip.trd.portable_radio.muted").withStyle(ChatFormatting.RED)
                    : Component.translatable("tooltip.trd.portable_radio.volume", pct).withStyle(ChatFormatting.GRAY);
            gui.renderTooltip(this.font, line, mouseX, mouseY);
            return;
        }

        // Hovered recent row tooltip (delete tooltip when over '×', full URL otherwise)
        List<String> recent = menu.getBlockEntity().getRecentUrls();
        int maxScroll = getMaxScroll();
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int idx = scrollOffset + i;
            if (idx >= recent.size()) break;
            int ry = gy + ROW_Y0 + i * ROW_STEP_Y;
            if (isInDeleteButton(mouseX, mouseY, gx, ry)) {
                gui.renderTooltip(
                        this.font,
                        Component.translatableWithFallback("tooltip.trd.portable_radio.remove_recent", "Remove")
                                .withStyle(ChatFormatting.RED),
                        mouseX, mouseY
                );
                return;
            }
            if (isInRect(mouseX, mouseY, gx + ROW_X, ry, ROW_W, ROW_H)) {
                gui.renderTooltip(this.font, Component.literal(recent.get(idx)), mouseX, mouseY);
                return;
            }
        }
    }

    // ==================== INPUT HANDLING ====================

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            int gx = this.leftPos;
            int gy = this.topPos;

            // Clicking inside URL box focuses EditBox cleanly (clamped into inner EditBox bounds; double-click selects all)
            if (isInRect(mouseX, mouseY, gx + URL_HIT_X, gy + URL_HIT_Y, URL_HIT_W, URL_HIT_H)) {
                this.setFocused(urlInput);
                urlInput.setFocused(true);
                draggingUrlText = true;
                double clampedX = Mth.clamp(mouseX, gx + URL_X, gx + URL_X + URL_W - 1);
                double clampedY = Mth.clamp(mouseY, gy + URL_Y, gy + URL_Y + URL_H - 1);
                urlInput.mouseClicked(clampedX, clampedY, button);
                long now = System.currentTimeMillis();
                if ((now - lastUrlClickMs) < 350L && !urlInput.getValue().isEmpty()) {
                    urlInput.moveCursorToEnd(false);
                    urlInput.setHighlightPos(0);
                }
                lastUrlClickMs = now;
                return true;
            } else {
                urlInput.setFocused(false);
            }

            // Enter (↵) button submits URL and starts playback
            if (isInRect(mouseX, mouseY, gx + ENTER_X, gy + ENTER_Y, ENTER_W, ENTER_H)) {
                pressingEnter = true;
                enterFlashUntilMs = System.currentTimeMillis() + CLICK_FLASH_MS;
                playUiSound(ModSounds.PORTABLE_RADIO_BUTTON_PLAY.get(), 1.05f, 0.55f);
                sendPlay(urlInput.getValue());
                return true;
            }

            // Play button
            if (isInRect(mouseX, mouseY, gx + PLAY_X, gy + PLAY_Y, BTN_W, BTN_H)) {
                pressingPlay = true;
                playUiSound(ModSounds.PORTABLE_RADIO_BUTTON_PLAY.get(), 1.0f, 0.55f);
                sendPlay(urlInput.getValue());
                return true;
            }

            // Stop button
            if (isInRect(mouseX, mouseY, gx + STOP_X, gy + STOP_Y, BTN_W, BTN_H)) {
                pressingStop = true;
                stopFlashUntilMs = System.currentTimeMillis() + CLICK_FLASH_MS;
                playUiSound(ModSounds.PORTABLE_RADIO_BUTTON_STOP.get(), 1.0f, 0.55f);
                PacketDistributor.sendToServer(new PortableRadioActionPacket(
                        menu.getBlockPos(), PortableRadioActionPacket.ACTION_STOP, "", 0.0f
                ));
                return true;
            }

            // Speaker / Mute toggle
            if (isInRect(mouseX, mouseY, gx + SPEAKER_X, gy + SPEAKER_Y, SPEAKER_W, SPEAKER_H)) {
                playUiSound(ModSounds.PORTABLE_RADIO_KNOB_CLICK.get(), 1.05f, 0.45f);
                PacketDistributor.sendToServer(new PortableRadioActionPacket(
                        menu.getBlockPos(), PortableRadioActionPacket.ACTION_TOGGLE_MUTE, "", 0.0f
                ));
                return true;
            }

            // Volume slider click & drag
            if (isInRect(mouseX, mouseY, gx + VOL_HIT_X, gy + VOL_HIT_Y, VOL_HIT_W, VOL_HIT_H)) {
                draggingSlider = true;
                updateSliderFromMouse(mouseX, true);
                return true;
            }

            // Scrollbar click & drag
            if (isInRect(mouseX, mouseY, gx + SCROLL_X, gy + SCROLL_Y, SCROLL_W, SCROLL_H)) {
                if (getMaxScroll() > 0) {
                    draggingScrollbar = true;
                    updateScrollbarFromMouse(mouseY);
                }
                return true;
            }

            // Recents list row click ('×' deletes entry without selecting/playing; row click populates URL box, double click plays)
            List<String> recent = menu.getBlockEntity().getRecentUrls();
            int maxScroll = getMaxScroll();
            if (scrollOffset > maxScroll) scrollOffset = maxScroll;
            for (int i = 0; i < VISIBLE_ROWS; i++) {
                int idx = scrollOffset + i;
                if (idx >= recent.size()) break;
                int ry = gy + ROW_Y0 + i * ROW_STEP_Y;
                if (isInDeleteButton(mouseX, mouseY, gx, ry)) {
                    String toDelete = recent.get(idx);
                    playUiSound(ModSounds.PORTABLE_RADIO_BUTTON_STOP.get(), 1.15f, 0.45f);
                    lastClickedRow = -1;
                    lastRowClickMs = 0L;
                    PacketDistributor.sendToServer(new PortableRadioActionPacket(
                            menu.getBlockPos(), PortableRadioActionPacket.ACTION_DELETE_RECENT, toDelete, 0.0f
                    ));
                    return true;
                }
                if (isInRect(mouseX, mouseY, gx + ROW_X, ry, ROW_W, ROW_H)) {
                    String chosen = recent.get(idx);
                    urlInput.setValue(chosen);
                    urlInput.moveCursorToStart(false);
                    long now = System.currentTimeMillis();
                    if (lastClickedRow == idx && (now - lastRowClickMs) < 350L) {
                        playUiSound(ModSounds.PORTABLE_RADIO_BUTTON_PLAY.get(), 1.0f, 0.55f);
                        sendPlay(chosen);
                    } else {
                        playUiSound(ModSounds.PORTABLE_RADIO_KNOB_CLICK.get(), 1.08f, 0.45f);
                    }
                    lastClickedRow = idx;
                    lastRowClickMs = now;
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggingUrlText && urlInput.isFocused()) {
            double clampedX = Mth.clamp(mouseX, this.leftPos + URL_X, this.leftPos + URL_X + URL_W - 1);
            double clampedY = Mth.clamp(mouseY, this.topPos + URL_Y, this.topPos + URL_Y + URL_H - 1);
            return urlInput.mouseDragged(clampedX, clampedY, button, dragX, dragY) || true;
        }
        if (draggingSlider) {
            updateSliderFromMouse(mouseX, false);
            return true;
        }
        if (draggingScrollbar) {
            updateScrollbarFromMouse(mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        pressingPlay = false;
        pressingStop = false;
        pressingEnter = false;
        draggingUrlText = false;
        if (draggingSlider) {
            draggingSlider = false;
            updateSliderFromMouse(mouseX, true);
            return true;
        }
        if (draggingScrollbar) {
            draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int gx = this.leftPos;
        int gy = this.topPos;
        if (isInRect(mouseX, mouseY, gx + RECENTS_HIT_X, gy + RECENTS_HIT_Y, RECENTS_HIT_W, RECENTS_HIT_H)) {
            int maxScroll = getMaxScroll();
            if (maxScroll > 0) {
                int delta = scrollY > 0 ? -1 : 1;
                scrollOffset = Mth.clamp(scrollOffset + delta, 0, maxScroll);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (urlInput.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                urlInput.setFocused(false);
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                enterFlashUntilMs = System.currentTimeMillis() + CLICK_FLASH_MS;
                playUiSound(ModSounds.PORTABLE_RADIO_BUTTON_PLAY.get(), 1.05f, 0.55f);
                sendPlay(urlInput.getValue());
                return true;
            }
            // Prevent inventory key ('E') from closing screen while typing a URL
            if (urlInput.keyPressed(keyCode, scanCode, modifiers) || urlInput.canConsumeInput()) {
                return true;
            }
            if (this.minecraft != null && this.minecraft.options.keyInventory.matches(keyCode, scanCode)) {
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private static void playUiSound(net.minecraft.sounds.SoundEvent sound, float pitch, float volume) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
    }

    private void sendPlay(String rawUrl) {
        String sanitized = PortableRadioBlockEntity.sanitizeStreamUrl(rawUrl);
        String rejectReason = PortableRadioBlockEntity.getStreamUrlRejectionReason(sanitized);
        if (rejectReason != null) {
            LOGGER.warn("[PortableRadio] Rejected submitted URL (not sent / not saved to Recents): raw='{}' sanitized='{}' reason={}",
                    rawUrl, sanitized, rejectReason);
            return;
        }
        if (!sanitized.equals(urlInput.getValue())) {
            urlInput.setValue(sanitized);
            urlInput.moveCursorToStart(false);
        }
        scrollOffset = 0;
        LOGGER.info("[PortableRadio] Submitting URL for playback & Recents at {}: {}", menu.getBlockPos(), sanitized);
        PacketDistributor.sendToServer(new PortableRadioActionPacket(
                menu.getBlockPos(), PortableRadioActionPacket.ACTION_PLAY, sanitized, getDisplayedVolume()
        ));
    }

    private void updateSliderFromMouse(double mouseX, boolean forceSend) {
        float rel = (float) ((mouseX - (this.leftPos + VOL_TRACK_X + KNOB_W * 0.5)) / KNOB_TRAVEL);
        dragVolume = Mth.clamp(rel, 0.0f, 1.0f);
        long now = System.currentTimeMillis();
        if (forceSend || (now - lastVolumeSendMs) >= 60L) {
            lastVolumeSendMs = now;
            PacketDistributor.sendToServer(new PortableRadioActionPacket(
                    menu.getBlockPos(), PortableRadioActionPacket.ACTION_SET_VOLUME, "", dragVolume
            ));
        }
    }

    private void updateScrollbarFromMouse(double mouseY) {
        int maxScroll = getMaxScroll();
        if (maxScroll <= 0) {
            scrollOffset = 0;
            return;
        }
        float rel = (float) ((mouseY - (this.topPos + THUMB_Y0 + THUMB_H * 0.5)) / THUMB_TRAVEL);
        scrollOffset = Mth.clamp(Math.round(rel * maxScroll), 0, maxScroll);
    }

    private static boolean isInRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private static boolean isInDeleteButton(double mx, double my, int gx, int ry) {
        return isInRect(
                mx, my,
                gx + DEL_X - DEL_HIT_PAD,
                ry + DEL_OFFSET_Y - DEL_HIT_PAD,
                DEL_W + DEL_HIT_PAD * 2,
                DEL_H + DEL_HIT_PAD * 2
        );
    }

    private static String formatShortStationName(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            String host = uri.getHost();
            if (host == null) return rawUrl;
            if (host.startsWith("www.")) host = host.substring(4);
            String path = uri.getPath();
            if (path != null && path.length() > 1) {
                String cleanPath = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
                int lastSlash = cleanPath.lastIndexOf('/');
                String tail = lastSlash >= 0 ? cleanPath.substring(lastSlash + 1) : cleanPath;
                if (!tail.isEmpty() && !tail.equalsIgnoreCase("stream")) {
                    return host + "/" + tail;
                }
            }
            return host;
        } catch (Exception e) {
            return rawUrl;
        }
    }
}
