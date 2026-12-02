package com.trd.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.trd.block.basic.industrial.lighting.CarbonLampBlock;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.FluorescentLampBlock;
import com.trd.block.basic.industrial.lighting.LedLampBlock;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.block.basic.industrial.lighting.LinearTubeType;
import com.trd.block.basic.industrial.lighting.TungstenLampBlock;
import com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity;
import com.trd.block.entity.industrial.lighting.SocketBlockEntity;
import com.trd.client.render.ber.LinearFixtureBlockEntityRenderer;
import com.trd.main.MainRegistry;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.joml.Vector3f;

/**
 * Subtle close-range optical retinal glare overlay for electric lamps.
 * Evaluates ALL visible lit sockets within 2.55 blocks and scores each by
 * look-alignment-dominant contribution:
 *   contribution = distanceFactor * pow(max(0, (lookDot - 0.80) / 0.20), 2.5) * bulbGlareMultiplier
 * so looking directly at a lamp 2 blocks away cleanly selects/blends THAT lamp rather than
 * snapping to a physically closer lamp off to the side.
 */
@EventBusSubscriber(modid = MainRegistry.MOD_ID, value = Dist.CLIENT)
public final class LampGlareHandler {

    public static final ResourceLocation GLOW_SPRITE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/bulb_glow.png");

    // Glare range & steep look-alignment dominance thresholds
    public static final double MAX_GLARE_DISTANCE = 2.55;
    public static final double RAMP_START_DISTANCE = 2.55;
    public static final double PEAK_DISTANCE = 0.90;
    public static final double MIN_LOOK_DOT = 0.80;
    public static final double LOOK_POWER = 2.5;

    // Fast, clean exponential attack and decay (~0.25-0.35s fade-out)
    private static final float ATTACK_TAU_SECONDS = 0.12f;
    private static final float DECAY_TAU_SECONDS = 0.14f;

    // Subtle per-tier glare multipliers & max screen opacity caps (soft radial wash only)
    private static final float BASE_OPACITY_SCALE = 0.28f;
    public static final float MAX_OPACITY_LED = 0.22f;
    public static final float MAX_OPACITY_CFL = 0.22f;
    public static final float MAX_OPACITY_TUNGSTEN = 0.16f;
    public static final float MAX_OPACITY_CARBON = 0.09f;
    private static final float GLOBAL_MAX_OPACITY = 0.30f;

    private static float currentGlareOpacity = 0.0f;
    private static float currentR = 1.0f;
    private static float currentG = 1.0f;
    private static float currentB = 1.0f;
    private static float smoothedScreenOffsetX = 0.0f;
    private static float smoothedScreenOffsetY = 0.0f;
    private static long lastFrameNanos = 0L;

    private LampGlareHandler() {
    }

    /**
     * Returns the exact block-local coordinates of a bulb's luminous core accounting for
     * the ceramic socket seating height (Z_seat = 0.042m) and all 6 block FACING orientations.
     */
    public static Vec3 getBulbCoreLocalOffset(BlockState state) {
        float localHeight;
        if (state.getBlock() instanceof LedLampBlock) {
            localHeight = 0.333f;
        } else if (state.getBlock() instanceof FluorescentLampBlock) {
            localHeight = 0.327f;
        } else if (state.getBlock() instanceof TungstenLampBlock) {
            localHeight = 0.293f;
        } else {
            localHeight = 0.284f;
        }

        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                ? state.getValue(ElectricLampBlock.FACING)
                : Direction.UP;

        float d = localHeight - 0.5f;
        return new Vec3(
                0.5 + facing.getStepX() * d,
                0.5 + facing.getStepY() * d,
                0.5 + facing.getStepZ() * d
        );
    }

    public static Vec3 getBulbCoreWorldPos(BlockPos pos, BlockState state) {
        Vec3 local = getBulbCoreLocalOffset(state);
        return new Vec3(pos.getX() + local.x, pos.getY() + local.y, pos.getZ() + local.z);
    }

    @SubscribeEvent
    public static void onRenderGuiPost(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;

        if (level == null || player == null) {
            resetState();
            return;
        }

        long now = System.nanoTime();
        float rawDt = (lastFrameNanos == 0L) ? 0.016f : (now - lastFrameNanos) * 1.0e-9f;
        lastFrameNanos = now;
        final float dt = Mth.clamp(rawDt, 0.001f, 0.10f);

        Camera camera = mc.gameRenderer.getMainCamera();
        Vec3 eyePos = camera.getPosition();
        Vector3f lookF = camera.getLookVector();
        Vector3f leftF = camera.getLeftVector();
        Vector3f upF = camera.getUpVector();
        Vec3 lookVec = new Vec3(lookF.x(), lookF.y(), lookF.z()).normalize();

        float targetOpacity = 0.0f;
        float targetR = currentR;
        float targetG = currentG;
        float targetB = currentB;
        float targetOffsetX = 0.0f;
        float targetOffsetY = 0.0f;

        if (!mc.isPaused()) {
            double scanRadius = MAX_GLARE_DISTANCE + 1.1;
            int minChunkX = SectionPos.blockToSectionCoord((int) Math.floor(eyePos.x - scanRadius));
            int maxChunkX = SectionPos.blockToSectionCoord((int) Math.floor(eyePos.x + scanRadius));
            int minChunkZ = SectionPos.blockToSectionCoord((int) Math.floor(eyePos.z - scanRadius));
            int maxChunkZ = SectionPos.blockToSectionCoord((int) Math.floor(eyePos.z + scanRadius));

            float primaryOpacity = 0.0f;
            float secondaryOpacitySum = 0.0f;
            float primaryTierCap = 0.0f;

            // Squared contribution weights so the directly looked-at lamp smoothly dominates color & center
            float weightedR = 0.0f;
            float weightedG = 0.0f;
            float weightedB = 0.0f;
            float weightedOffX = 0.0f;
            float weightedOffY = 0.0f;
            float weightSum = 0.0f;

            for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                    LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                    if (chunk == null) {
                        continue;
                    }
                    for (BlockEntity be : chunk.getBlockEntities().values()) {
                        Vec3 bulbCenter = null;
                        BlockPos ignorePosA = be.getBlockPos();
                        BlockPos ignorePosB = null;
                        GlareProfile profile = null;

                        if (be instanceof SocketBlockEntity) {
                            BlockState state = be.getBlockState();
                            if (!(state.getBlock() instanceof ElectricLampBlock)) {
                                continue;
                            }
                            if (!state.hasProperty(ElectricLampBlock.LIT) || !state.getValue(ElectricLampBlock.LIT)) {
                                continue;
                            }
                            if (state.hasProperty(ElectricLampBlock.BROKEN) && state.getValue(ElectricLampBlock.BROKEN)) {
                                continue;
                            }
                            bulbCenter = getBulbCoreWorldPos(ignorePosA, state);
                            profile = getProfile(state);
                        } else if (be instanceof LinearFixtureBlockEntity linearBE && linearBE.isMain() && linearBE.hasAnyLitSlot()) {
                            BlockState state = linearBE.getBlockState();
                            if (!(state.getBlock() instanceof LinearFixtureBlock fixture)) {
                                continue;
                            }
                            Direction mountFace = state.getValue(LinearFixtureBlock.MOUNT_FACE);
                            Direction extendDir = state.getValue(LinearFixtureBlock.EXTEND_DIR);
                            ignorePosB = ignorePosA.relative(extendDir);

                            // Closest point along the 2-block glowing bar to the player's camera ray
                            Vec3 localA = LinearFixtureBlock.transformLocalPoint(0.5, LinearFixtureBlockEntityRenderer.TUBE_HEIGHT_Y, 0.80, mountFace, extendDir);
                            Vec3 localB = LinearFixtureBlock.transformLocalPoint(0.5, LinearFixtureBlockEntityRenderer.TUBE_HEIGHT_Y, -0.80, mountFace, extendDir);
                            Vec3 worldA = new Vec3(ignorePosA.getX() + localA.x, ignorePosA.getY() + localA.y, ignorePosA.getZ() + localA.z);
                            Vec3 worldB = new Vec3(ignorePosA.getX() + localB.x, ignorePosA.getY() + localB.y, ignorePosA.getZ() + localB.z);
                            bulbCenter = closestPointAlongTubeToView(eyePos, lookVec, worldA, worldB);
                            profile = getLinearProfile(linearBE, fixture.getSlotCount());
                        } else {
                            continue;
                        }

                        if (bulbCenter == null || profile == null) {
                            continue;
                        }

                        Vec3 toBulb = bulbCenter.subtract(eyePos);
                        double dist = toBulb.length();
                        if (dist > MAX_GLARE_DISTANCE || dist < 0.02) {
                            continue;
                        }

                        Vec3 dirToBulb = toBulb.scale(1.0 / dist);
                        double lookDot = lookVec.dot(dirToBulb);
                        if (lookDot <= MIN_LOOK_DOT) {
                            continue;
                        }

                        if (isOccluded(level, player, eyePos, bulbCenter, ignorePosA, ignorePosB)) {
                            continue;
                        }

                        // Gentle sqrt-shaped distance factor so a directly-viewed lamp at ~2.0 blocks
                        // cleanly beats a physically closer lamp off to the side
                        float linearDist = (float) Mth.clamp(
                                (RAMP_START_DISTANCE - dist) / (RAMP_START_DISTANCE - PEAK_DISTANCE),
                                0.0, 1.0);
                        float distanceFactor = (float) Math.sqrt(linearDist);

                        // Steep look-alignment weighting: pow(max(0, (lookDot - 0.80) / 0.20), 2.5)
                        double lookNorm = Math.max(0.0, (lookDot - MIN_LOOK_DOT) / (1.0 - MIN_LOOK_DOT));
                        float angleFactor = (float) Math.pow(lookNorm, LOOK_POWER);

                        float contribution = distanceFactor * angleFactor * profile.glareMultiplier;
                        if (contribution <= 0.002f) {
                            continue;
                        }

                        float bulbOpacity = contribution * BASE_OPACITY_SCALE;

                        if (bulbOpacity > primaryOpacity) {
                            secondaryOpacitySum += primaryOpacity;
                            primaryOpacity = bulbOpacity;
                            primaryTierCap = profile.maxOpacity;
                        } else {
                            secondaryOpacitySum += bulbOpacity;
                        }

                        // Project lamp direction into screen-space offset
                        float rightDot = (float) -(dirToBulb.x * leftF.x() + dirToBulb.y * leftF.y() + dirToBulb.z * leftF.z());
                        float upDot = (float) (dirToBulb.x * upF.x() + dirToBulb.y * upF.y() + dirToBulb.z * upF.z());
                        float denom = Math.max(0.45f, (float) lookDot);
                        float offX = Mth.clamp((rightDot / denom) * 0.55f, -0.32f, 0.32f);
                        float offY = Mth.clamp((-upDot / denom) * 0.55f, -0.32f, 0.32f);

                        // Weight color & screen position by contribution^2 so looked-at lamp dominates smoothly
                        float w = contribution * contribution;
                        weightedR += profile.r * w;
                        weightedG += profile.g * w;
                        weightedB += profile.b * w;
                        weightedOffX += offX * w;
                        weightedOffY += offY * w;
                        weightSum += w;
                    }
                }
            }

            if (weightSum > 1.0e-6f && primaryOpacity > 0.002f) {
                targetR = weightedR / weightSum;
                targetG = weightedG / weightSum;
                targetB = weightedB / weightSum;
                targetOffsetX = weightedOffX / weightSum;
                targetOffsetY = weightedOffY / weightSum;

                // Primary looked-at lamp + small clamped contribution from secondary viewed lamps
                float cap = Math.min(GLOBAL_MAX_OPACITY, primaryTierCap + 0.03f);
                targetOpacity = Math.min(cap, primaryOpacity + 0.25f * secondaryOpacitySum);
            }
        }

        float tau = (targetOpacity > currentGlareOpacity) ? ATTACK_TAU_SECONDS : DECAY_TAU_SECONDS;
        float blend = 1.0f - (float) Math.exp(-dt / tau);
        currentGlareOpacity = Mth.lerp(blend, currentGlareOpacity, targetOpacity);

        if (targetOpacity > 0.003f) {
            float colorBlend = 1.0f - (float) Math.exp(-dt / 0.09f);
            currentR = Mth.lerp(colorBlend, currentR, targetR);
            currentG = Mth.lerp(colorBlend, currentG, targetG);
            currentB = Mth.lerp(colorBlend, currentB, targetB);
            smoothedScreenOffsetX = Mth.lerp(colorBlend, smoothedScreenOffsetX, targetOffsetX);
            smoothedScreenOffsetY = Mth.lerp(colorBlend, smoothedScreenOffsetY, targetOffsetY);
        }

        if (currentGlareOpacity < 0.003f) {
            currentGlareOpacity = 0.0f;
            return;
        }

        renderSoftRadialGlare(event.getGuiGraphics(), currentGlareOpacity, currentR, currentG, currentB,
                smoothedScreenOffsetX, smoothedScreenOffsetY);
    }

    private static void renderSoftRadialGlare(GuiGraphics graphics, float opacity, float r, float g, float b,
                                              float offsetX, float offsetY) {
        int screenW = graphics.guiWidth();
        int screenH = graphics.guiHeight();
        int centerX = Math.round(screenW * (0.5f + offsetX));
        int centerY = Math.round(screenH * (0.5f + offsetY));
        int bloomSize = Math.round(Math.min(screenW, screenH) * (1.15f + 0.25f * opacity));

        RenderSystem.enableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.setShaderColor(r, g, b, Mth.clamp(opacity, 0.0f, GLOBAL_MAX_OPACITY));

        graphics.blit(GLOW_SPRITE,
                centerX - bloomSize / 2, centerY - bloomSize / 2,
                bloomSize, bloomSize,
                0.0f, 0.0f, 64, 64, 64, 64);

        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    private static boolean isOccluded(ClientLevel level, LocalPlayer player, Vec3 eyePos, Vec3 bulbCenter,
                                      BlockPos ignorePosA, BlockPos ignorePosB) {
        BlockHitResult hit = level.clip(new ClipContext(
                eyePos,
                bulbCenter,
                ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE,
                player
        ));
        if (hit.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos hitPos = hit.getBlockPos();
        if (hitPos.equals(ignorePosA) || (ignorePosB != null && hitPos.equals(ignorePosB))) {
            return false;
        }
        BlockState hitState = level.getBlockState(hitPos);
        return hitState.canOcclude() || hitState.getLightBlock(level, hitPos) > 0;
    }

    /**
     * Picks the point along a 2-block linear tube segment best aligned with the player's gaze ray
     * (falling back to closest Euclidean point on the segment), so looking at any point along the
     * tube triggers smooth, accurate glare.
     */
    private static Vec3 closestPointAlongTubeToView(Vec3 eyePos, Vec3 lookVec, Vec3 a, Vec3 b) {
        Vec3 best = LinearFixtureBlockEntityRenderer.closestPointOnSegment(eyePos, a, b);
        double bestDot = -2.0;
        for (int i = 0; i <= 4; i++) {
            double t = i * 0.25;
            Vec3 pt = a.lerp(b, t);
            Vec3 diff = pt.subtract(eyePos);
            double d = diff.length();
            if (d < 0.02 || d > MAX_GLARE_DISTANCE) {
                continue;
            }
            double dot = lookVec.dot(diff.scale(1.0 / d));
            if (dot > bestDot) {
                bestDot = dot;
                best = pt;
            }
        }
        return best;
    }

    private static GlareProfile getLinearProfile(LinearFixtureBlockEntity be, int slotCount) {
        int litLed = 0;
        int litFluo = 0;
        for (int i = 0; i < slotCount; i++) {
            if (!be.isSlotLit(i)) continue;
            if (be.getSlotType(i) == LinearTubeType.LED) litLed++;
            else if (be.getSlotType(i) == LinearTubeType.FLUORESCENT) litFluo++;
        }
        int total = litLed + litFluo;
        if (total <= 0) {
            return null;
        }
        float ledRatio = (float) litLed / total;
        float r = Mth.lerp(ledRatio, 0.90f, 0.98f);
        float g = Mth.lerp(ledRatio, 0.97f, 0.99f);
        float b = 1.00f;
        float mult = (total >= 2) ? (litLed > 0 ? 1.00f : 0.92f) : (litLed > 0 ? 0.90f : 0.78f);
        float cap = (total >= 2) ? 0.28f : (litLed > 0 ? 0.25f : 0.22f);
        return new GlareProfile(mult, cap, r, g, b);
    }

    private static void resetState() {
        currentGlareOpacity = 0.0f;
        lastFrameNanos = 0L;
    }

    private static GlareProfile getProfile(BlockState state) {
        if (state.getBlock() instanceof LedLampBlock) {
            return new GlareProfile(0.80f, MAX_OPACITY_LED, 0.96f, 0.985f, 1.00f);       // Pure cool-white (matches E27 CFL glare)
        } else if (state.getBlock() instanceof FluorescentLampBlock) {
            return new GlareProfile(0.80f, MAX_OPACITY_CFL, 0.92f, 0.97f, 1.00f);        // Crisp cool-white
        } else if (state.getBlock() instanceof TungstenLampBlock) {
            return new GlareProfile(0.58f, MAX_OPACITY_TUNGSTEN, 1.00f, 0.94f, 0.78f);   // Gentle warm glow
        } else if (state.getBlock() instanceof CarbonLampBlock) {
            return new GlareProfile(0.32f, MAX_OPACITY_CARBON, 1.00f, 0.72f, 0.46f);     // Cozy warm amber
        }
        return new GlareProfile(0.45f, 0.12f, 1.0f, 0.95f, 0.85f);
    }

    private record GlareProfile(float glareMultiplier, float maxOpacity, float r, float g, float b) {
    }
}
