package com.trd.client.overlay.hud;

import com.trd.api.nature.climate.system.client.ClientTemperatureHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

/**
 * Субъективные ощущения персонажа от температуры.
 * <p>
 * Сообщение появляется по центру над полосами голода и брони, держится 5 секунд
 * и плавно исчезает; между сообщениями минимум 3 секунды. Показывается только
 * при <b>усилении</b> воздействия (переход на более суровый уровень), поэтому
 * стояние на месте не спамит сообщениями.
 */
@EventBusSubscriber(modid = "trd", value = Dist.CLIENT)
public final class TemperatureFeelingOverlay {

    private static final int SHOW_TICKS = 100;   // 5 секунд
    private static final int GAP_TICKS = 60;      // минимум 3 секунды между сообщениями
    private static final int FADE_TICKS = 20;     // плавное появление/исчезание

    /** Сообщение, которое сейчас на экране (0 — нет). */
    private static int shownLevel = 0;
    private static int shownTicks = -1;
    private static int gapTicks = 0;
    /** Последний уровень, чтобы показывать сообщение только при его смене. */
    private static int anchorLevel = 0;

    private TemperatureFeelingOverlay() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        if (gapTicks > 0) {
            gapTicks--;
        }

        int candidate = levelFor(ClientTemperatureHandler.getCurrentTemp());
        if (candidate != anchorLevel) {
            boolean moreSevere = Math.abs(candidate) > Math.abs(anchorLevel);
            anchorLevel = candidate;
            if (candidate != 0 && moreSevere && gapTicks == 0 && shownTicks < 0) {
                shownLevel = candidate;
                shownTicks = 0;
            }
        }

        if (shownTicks >= 0) {
            shownTicks++;
            if (shownTicks >= SHOW_TICKS) {
                shownTicks = -1;
                shownLevel = 0;
                gapTicks = GAP_TICKS;
            }
        }
    }

    @SubscribeEvent
    public static void onRenderHud(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || shownTicks < 0 || shownLevel == 0) {
            return;
        }

        float alpha;
        if (shownTicks < FADE_TICKS) {
            alpha = shownTicks / (float) FADE_TICKS;
        } else if (shownTicks > SHOW_TICKS - FADE_TICKS) {
            alpha = (SHOW_TICKS - shownTicks) / (float) FADE_TICKS;
        } else {
            alpha = 1.0f;
        }
        int color = (baseColor(shownLevel) & 0xFFFFFF) | ((int) (alpha * 255.0f) << 24);

        Component message = Component.translatable(keyFor(shownLevel));
        GuiGraphics graphics = event.getGuiGraphics();
        int x = (graphics.guiWidth() - mc.font.width(message)) / 2;
        // По центру над полосами голода и брони.
        int y = graphics.guiHeight() - 72;
        graphics.drawString(mc.font, message, x, y, color, true);
    }

    /** Уровень ощущения: 1..4 тепло, -1..-4 холод, 0 — комфортно. */
    private static int levelFor(float temp) {
        if (temp >= 99.0f) return 4;
        if (temp >= 60.0f) return 3;
        if (temp >= 45.0f) return 2;
        if (temp >= 30.0f) return 1;
        if (temp <= -30.0f) return -4;
        if (temp <= -15.0f) return -3;
        if (temp <= 0.0f) return -2;
        if (temp <= 10.0f) return -1;
        return 0;
    }

    private static String keyFor(int level) {
        int n = Math.min(Math.abs(level), 4);
        return (level > 0 ? "feeling.trd.temperature.hot" : "feeling.trd.temperature.cold") + n;
    }

    private static int baseColor(int level) {
        return switch (level) {
            case 1 -> 0xFFCC55;
            case 2 -> 0xFF9933;
            case 3 -> 0xFF5533;
            case 4 -> 0xAA1111;
            case -1 -> 0xBBE0FF;
            case -2 -> 0x88AAFF;
            case -3 -> 0x5577EE;
            case -4 -> 0x2233AA;
            default -> 0xFFFFFF;
        };
    }
}
