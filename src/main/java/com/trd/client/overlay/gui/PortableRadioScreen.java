package com.trd.client.overlay.gui;

import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import com.trd.client.audio.PortableRadioAudioManager;
import com.trd.main.MainRegistry;
import com.trd.menu.industrial.PortableRadioMenu;
import com.trd.network.packet.industrial.radio.PortableRadioActionPacket;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.glfw.GLFW;

import java.net.URI;
import java.util.List;

/**
 * Pixel-perfect GUI screen for the Portable Radio (textures/gui/portable_radio.png, 256x256).
 */
public class PortableRadioScreen extends AbstractContainerScreen<PortableRadioMenu> {

    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/gui/portable_radio.png");

    // Main GUI dimensions
    private static final int GUI_W = 176;
    private static final int GUI_H = 204;

    // URL input field inside recessed box (21..128, 32..46), right of chain icon (24..32)
    private static final int URL_X = 35;
    private static final int URL_Y = 36;
    private static final int URL_W = 91;
    private static final int URL_H = 9;

    // PLAY & STOP buttons (28x12)
    private static final int PLAY_X = 21, PLAY_Y = 50, BTN_W = 28, BTN_H = 12;
    private static final int STOP_X = 52, STOP_Y = 50;
    private static final int ATLAS_PLAY_U = 196, ATLAS_STOP_U = 226;
    private static final int ATLAS_BTN_NORMAL_V = 2, ATLAS_BTN_HOVER_V = 16, ATLAS_BTN_PRESSED_V = 30;

    // Volume slider & mute speaker icons
    private static final int VOL_SPEAKER_X = 83, VOL_SPEAKER_Y = 51, VOL_SPEAKER_W = 10, VOL_SPEAKER_H = 10;
    private static final int SLIDER_TRACK_X = 95, SLIDER_TRACK_Y = 51, SLIDER_TRACK_W = 32, SLIDER_TRACK_H = 10;
    private static final int KNOB_W = 5, KNOB_H = 10, KNOB_TRAVEL = 27;
    private static final int ATLAS_KNOB_NORMAL_U = 178, ATLAS_KNOB_HOVER_U = 185, ATLAS_KNOB_V = 82;

    // Scrollable RECENT stream list (4 visible rows of up to 6 stored URLs)
    private static final int ROW_X = 31, ROW_Y0 = 75, ROW_STEP_Y = 9, ROW_W = 51, ROW_H = 8;
    private static final int VISIBLE_ROWS = 4;
    private static final int ATLAS_ROW_SEL_U = 196, ATLAS_ROW_SEL_V = 105;
    private static final int ATLAS_ROW_HOV_U = 196, ATLAS_ROW_HOV_V = 115;

    // Vertical scrollbar
    private static final int SCROLL_X = 83, SCROLL_Y = 74, SCROLL_W = 7, SCROLL_H = 36;
    private static final int THUMB_X = 84, THUMB_Y0 = 75, THUMB_W = 5, THUMB_H = 11, THUMB_TRAVEL = 23;
    private static final int ATLAS_THUMB_NORMAL_U = 178, ATLAS_THUMB_HOVER_U = 185, ATLAS_THUMB_V = 95;

    // Equalizer box speaker & 3-band LED columns
    private static final int EQ_SPEAKER_X = 96, EQ_SPEAKER_Y = 94, EQ_SPEAKER_W = 12, EQ_SPEAKER_H = 11;
    private static final int ATLAS_SPK_PLAY_U = 196, ATLAS_SPK_MUTE_U = 210, ATLAS_SPK_V = 126;
    private static final int[] EQ_COL_XS = {111, 116, 121};
    private static final int EQ_COL_Y = 94, EQ_COL_W = 3, EQ_COL_H = 11;
    private static final int ATLAS_EQ_LIT_U = 196, ATLAS_EQ_LIT_V = 90;

    // Red vertical energy bar
    private static final int ENERGY_BOX_X = 136, ENERGY_BOX_Y = 8, ENERGY_BOX_W = 18, ENERGY_BOX_H = 78;
    private static final int ENERGY_FILL_X = 137, ENERGY_FILL_Y = 9, ENERGY_FILL_W = 16, ENERGY_FILL_H = 76;
    private static final int ATLAS_ENERGY_U = 178, ATLAS_ENERGY_V = 2;

    private EditBox urlInput;
    private boolean draggingSlider = false;
    private boolean draggingScrollbar = false;
    private boolean pressingPlay = false;
    private boolean pressingStop = false;
    private float dragVolume = PortableRadioBlockEntity.DEFAULT_VOLUME;
    private long lastVolumeSendMs = 0L;
    private int scrollOffset = 0;

    private int lastClickedRow = -1;
    private long lastRowClickMs = 0L;

    private final float[] eqLevels = new float[3];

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
        this.urlInput.setHint(Component.literal("https://...").withStyle(ChatFormatting.DARK_GRAY));
        this.addRenderableWidget(this.urlInput);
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

        // 1. Base GUI background (0..175, 0..203)
        gui.blit(TEXTURE, gx, gy, 0, 0, GUI_W, GUI_H, 256, 256);

        // 2. Vertical red energy bar fill (bottom-to-top)
        int stored = menu.getEnergyStored();
        int max = menu.getMaxEnergy();
        if (stored > 0 && max > 0) {
            int fillH = Math.max(1, Math.min(ENERGY_FILL_H, Math.round(ENERGY_FILL_H * (stored / (float) max))));
            int yOffset = ENERGY_FILL_H - fillH;
            gui.blit(
                    TEXTURE,
                    gx + ENERGY_FILL_X, gy + ENERGY_FILL_Y + yOffset,
                    ATLAS_ENERGY_U, ATLAS_ENERGY_V + yOffset,
                    ENERGY_FILL_W, fillH,
                    256, 256
            );
        }

        // 3. PLAY & STOP buttons (Normal / Hover / Pressed-Active)
        boolean playing = menu.isPlaying();
        boolean hoverPlay = isInRect(mouseX, mouseY, gx + PLAY_X, gy + PLAY_Y, BTN_W, BTN_H);
        int playV = (pressingPlay || playing) ? ATLAS_BTN_PRESSED_V : (hoverPlay ? ATLAS_BTN_HOVER_V : ATLAS_BTN_NORMAL_V);
        gui.blit(TEXTURE, gx + PLAY_X, gy + PLAY_Y, ATLAS_PLAY_U, playV, BTN_W, BTN_H, 256, 256);

        boolean hoverStop = isInRect(mouseX, mouseY, gx + STOP_X, gy + STOP_Y, BTN_W, BTN_H);
        int stopV = pressingStop ? ATLAS_BTN_PRESSED_V : (hoverStop ? ATLAS_BTN_HOVER_V : ATLAS_BTN_NORMAL_V);
        gui.blit(TEXTURE, gx + STOP_X, gy + STOP_Y, ATLAS_STOP_U, stopV, BTN_W, BTN_H, 256, 256);

        // 4. Volume slider active left fill + metallic knob
        float vol = getDisplayedVolume();
        int knobRelX = SLIDER_TRACK_X + Math.round(vol * KNOB_TRAVEL);
        if (knobRelX > SLIDER_TRACK_X + 1) {
            int fillRight = gx + Math.min(knobRelX, SLIDER_TRACK_X + SLIDER_TRACK_W - 1);
            gui.fill(gx + SLIDER_TRACK_X + 1, gy + 55, fillRight, gy + 56, 0xFF8C8C8C);
            gui.fill(gx + SLIDER_TRACK_X + 1, gy + 56, fillRight, gy + 57, 0xFF6B6B6B);
        }
        boolean hoverKnob = draggingSlider || isInRect(mouseX, mouseY, gx + knobRelX, gy + SLIDER_TRACK_Y, KNOB_W, KNOB_H);
        int knobU = hoverKnob ? ATLAS_KNOB_HOVER_U : ATLAS_KNOB_NORMAL_U;
        gui.blit(TEXTURE, gx + knobRelX, gy + SLIDER_TRACK_Y, knobU, ATLAS_KNOB_V, KNOB_W, KNOB_H, 256, 256);

        // Subtle red slash over dark volume speaker icon when muted
        boolean muted = menu.isMuted() || vol <= 0.001f;
        if (muted) {
            for (int i = 0; i < 7; i++) {
                gui.fill(gx + VOL_SPEAKER_X + 1 + i, gy + VOL_SPEAKER_Y + 1 + i,
                        gx + VOL_SPEAKER_X + 2 + i, gy + VOL_SPEAKER_Y + 2 + i, 0xFFE25C5C);
            }
        }

        // 5. Scrollable RECENT stream list (4 visible rows)
        List<String> recent = menu.getBlockEntity().getRecentUrls();
        String activeUrl = menu.getBlockEntity().getStreamUrl();
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int dataIdx = scrollOffset + i;
            int ry = gy + ROW_Y0 + i * ROW_STEP_Y;
            if (dataIdx >= recent.size()) continue;

            String entryUrl = recent.get(dataIdx);
            boolean isSelected = entryUrl.equals(activeUrl) || entryUrl.equals(urlInput.getValue().trim());
            boolean isHovered = isInRect(mouseX, mouseY, gx + ROW_X, ry, ROW_W, ROW_H);
            if (isSelected) {
                gui.blit(TEXTURE, gx + ROW_X, ry, ATLAS_ROW_SEL_U, ATLAS_ROW_SEL_V, ROW_W, ROW_H, 256, 256);
            } else if (isHovered) {
                gui.blit(TEXTURE, gx + ROW_X, ry, ATLAS_ROW_HOV_U, ATLAS_ROW_HOV_V, ROW_W, ROW_H, 256, 256);
            }

            // Clean scaled station label fitting inside 51x8 recessed row
            String label = formatShortStationName(entryUrl);
            gui.pose().pushPose();
            float scale = 0.625f;
            gui.pose().translate(gx + ROW_X + 2, ry + 1.5f, 0.0f);
            gui.pose().scale(scale, scale, 1.0f);
            String clipped = this.font.plainSubstrByWidth(label, (int) ((ROW_W - 4) / scale));
            int color = isSelected ? 0xFFE8F5E4 : 0xFFD0D4D8;
            gui.drawString(this.font, clipped, 0, 0, color, false);
            gui.pose().popPose();
        }

        // 6. Scrollbar thumb
        int maxScroll = getMaxScroll();
        int thumbRelY = THUMB_Y0 + (maxScroll > 0 ? Math.round((scrollOffset / (float) maxScroll) * THUMB_TRAVEL) : 0);
        boolean hoverThumb = draggingScrollbar || isInRect(mouseX, mouseY, gx + THUMB_X, gy + thumbRelY, THUMB_W, THUMB_H);
        int thumbU = hoverThumb ? ATLAS_THUMB_HOVER_U : ATLAS_THUMB_NORMAL_U;
        gui.blit(TEXTURE, gx + THUMB_X, gy + thumbRelY, thumbU, ATLAS_THUMB_V, THUMB_W, THUMB_H, 256, 256);

        // 7. Equalizer speaker icon (playing vs muted)
        int spkU = muted ? ATLAS_SPK_MUTE_U : ATLAS_SPK_PLAY_U;
        gui.blit(TEXTURE, gx + EQ_SPEAKER_X, gy + EQ_SPEAKER_Y, spkU, ATLAS_SPK_V, EQ_SPEAKER_W, EQ_SPEAKER_H, 256, 256);

        // 8. Live 3-band LED equalizer driven by real-time decoded PCM
        PortableRadioAudioManager.fillEqualizerLevels(menu.getBlockPos(), eqLevels);
        for (int b = 0; b < 3; b++) {
            float lvl = (playing && !muted && stored > 0) ? eqLevels[b] : 0.0f;
            int litBars = Mth.clamp(Math.round(lvl * 6.0f), 0, 6);
            if (litBars > 0) {
                int hPx = litBars * 2 - 1; // 1, 3, 5, 7, 9, 11 px (exact LED segment pitch!)
                int yOff = EQ_COL_H - hPx;
                gui.blit(
                        TEXTURE,
                        gx + EQ_COL_XS[b], gy + EQ_COL_Y + yOff,
                        ATLAS_EQ_LIT_U, ATLAS_EQ_LIT_V + yOff,
                        EQ_COL_W, hPx,
                        256, 256
                );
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
        // All labels ("RADIO", "STREAM URL", "RECENT") are crisp pixel art baked into the GUI frame.
    }

    private void renderCustomTooltips(GuiGraphics gui, int mouseX, int mouseY) {
        int gx = this.leftPos;
        int gy = this.topPos;

        // Energy bar tooltip
        if (isInRect(mouseX, mouseY, gx + ENERGY_BOX_X, gy + ENERGY_BOX_Y, ENERGY_BOX_W, ENERGY_BOX_H)) {
            int stored = menu.getEnergyStored();
            int max = menu.getMaxEnergy();
            String drainKey = menu.isPlaying() ? "tooltip.trd.portable_radio.drain_active" : "tooltip.trd.portable_radio.drain_idle";
            gui.renderComponentTooltip(this.font, List.of(
                    Component.translatable("tooltip.trd.energy", stored, max).withStyle(ChatFormatting.RED),
                    Component.translatable(drainKey).withStyle(ChatFormatting.GRAY)
            ), mouseX, mouseY);
            return;
        }

        // Volume / Mute tooltip
        if (isInRect(mouseX, mouseY, gx + VOL_SPEAKER_X, gy + VOL_SPEAKER_Y, VOL_SPEAKER_W, VOL_SPEAKER_H)
                || isInRect(mouseX, mouseY, gx + EQ_SPEAKER_X, gy + EQ_SPEAKER_Y, EQ_SPEAKER_W, EQ_SPEAKER_H)) {
            int pct = Math.round(getDisplayedVolume() * 100.0f);
            Component line = menu.isMuted()
                    ? Component.translatable("tooltip.trd.portable_radio.muted").withStyle(ChatFormatting.RED)
                    : Component.translatable("tooltip.trd.portable_radio.volume", pct).withStyle(ChatFormatting.GRAY);
            gui.renderTooltip(this.font, line, mouseX, mouseY);
            return;
        }

        // Hovered recent row full URL tooltip
        List<String> recent = menu.getBlockEntity().getRecentUrls();
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int idx = scrollOffset + i;
            if (idx >= recent.size()) break;
            int ry = gy + ROW_Y0 + i * ROW_STEP_Y;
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

            // Clicking inside URL box focuses EditBox cleanly
            if (isInRect(mouseX, mouseY, gx + 21, gy + 32, 108, 15)) {
                this.setFocused(urlInput);
                urlInput.setFocused(true);
                return urlInput.mouseClicked(mouseX, mouseY, button) || true;
            } else {
                urlInput.setFocused(false);
            }

            // PLAY button
            if (isInRect(mouseX, mouseY, gx + PLAY_X, gy + PLAY_Y, BTN_W, BTN_H)) {
                pressingPlay = true;
                sendPlay(urlInput.getValue().trim());
                return true;
            }

            // STOP button
            if (isInRect(mouseX, mouseY, gx + STOP_X, gy + STOP_Y, BTN_W, BTN_H)) {
                pressingStop = true;
                PacketDistributor.sendToServer(new PortableRadioActionPacket(
                        menu.getBlockPos(), PortableRadioActionPacket.ACTION_STOP, "", 0.0f
                ));
                return true;
            }

            // Mute toggle (either speaker icon)
            if (isInRect(mouseX, mouseY, gx + VOL_SPEAKER_X, gy + VOL_SPEAKER_Y, VOL_SPEAKER_W, VOL_SPEAKER_H)
                    || isInRect(mouseX, mouseY, gx + EQ_SPEAKER_X, gy + EQ_SPEAKER_Y, EQ_SPEAKER_W, EQ_SPEAKER_H)) {
                PacketDistributor.sendToServer(new PortableRadioActionPacket(
                        menu.getBlockPos(), PortableRadioActionPacket.ACTION_TOGGLE_MUTE, "", 0.0f
                ));
                return true;
            }

            // Volume slider click & drag
            if (isInRect(mouseX, mouseY, gx + SLIDER_TRACK_X, gy + SLIDER_TRACK_Y, SLIDER_TRACK_W, SLIDER_TRACK_H)) {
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

            // RECENT list row click (single click = populate URL box, double click = play immediately)
            List<String> recent = menu.getBlockEntity().getRecentUrls();
            for (int i = 0; i < VISIBLE_ROWS; i++) {
                int idx = scrollOffset + i;
                if (idx >= recent.size()) break;
                int ry = gy + ROW_Y0 + i * ROW_STEP_Y;
                if (isInRect(mouseX, mouseY, gx + ROW_X, ry, ROW_W, ROW_H)) {
                    String chosen = recent.get(idx);
                    urlInput.setValue(chosen);
                    urlInput.moveCursorToStart(false);
                    long now = System.currentTimeMillis();
                    if (lastClickedRow == idx && (now - lastRowClickMs) < 350L) {
                        sendPlay(chosen);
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
        if (isInRect(mouseX, mouseY, gx + 21, gy + 74, 70, 36)) {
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
                sendPlay(urlInput.getValue().trim());
                return true;
            }
            // Prevent inventory key ('E') from closing screen while typing a URL!
            if (urlInput.keyPressed(keyCode, scanCode, modifiers) || urlInput.canConsumeInput()) {
                return true;
            }
            if (this.minecraft != null && this.minecraft.options.keyInventory.matches(keyCode, scanCode)) {
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void sendPlay(String url) {
        if (!PortableRadioBlockEntity.isValidStreamUrl(url)) return;
        PacketDistributor.sendToServer(new PortableRadioActionPacket(
                menu.getBlockPos(), PortableRadioActionPacket.ACTION_PLAY, url, getDisplayedVolume()
        ));
    }

    private void updateSliderFromMouse(double mouseX, boolean forceSend) {
        float rel = (float) ((mouseX - (this.leftPos + SLIDER_TRACK_X + KNOB_W * 0.5)) / KNOB_TRAVEL);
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
