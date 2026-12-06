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
import com.trd.block.entity.industrial.lighting.ClientLampRegistry;
import com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity;
import com.trd.block.entity.industrial.lighting.SocketBlockEntity;
import com.trd.client.render.ber.LinearFixtureBlockEntityRenderer;
import com.trd.client.render.ber.SocketBlockEntityRenderer;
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
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.joml.Vector3f;

import java.util.List;

/**
 * Subtle close-range optical retinal glare overlay for electric lamps (E27 & 2-block Linear T8).
 *
 * Performance architecture:
 * - Queries ONLY tracked loaded lamp BlockEntities in nearby chunk buckets via {@link ClientLampRegistry}
 *   (zero full-world or unrelated BlockEntity scans).
 * - Strict primitive squared-distance early cutoff before any angle math, Vec3 allocation, or raycast
 *   (~0.0 ms & 0 allocations whenever flying above/away from lamps beyond 2.55 blocks).
 * - Visibility/LOS evaluation throttled to every 2 client ticks with a hard budget cap of at most 6
 *   highest-priority {@code level.clip} raycasts into a pre-allocated 8-slot candidate buffer.
 * - Per-frame {@link RenderGuiEvent.Post} performs only scalar exponential smoothing and exits
 *   immediately without touching {@link RenderSystem} state when opacity <= 0.001f.
 */
@EventBusSubscriber(modid = MainRegistry.MOD_ID, value = Dist.CLIENT)
public final class LampGlareHandler {

    public static final ResourceLocation GLOW_SPRITE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/bulb_glow.png");

    // Glare range & steep look-alignment dominance thresholds
    public static final double MAX_GLARE_DISTANCE = 2.55;
    private static final double MAX_GLARE_DIST_SQ = MAX_GLARE_DISTANCE * MAX_GLARE_DISTANCE;
    private static final double MIN_GLARE_DIST_SQ = 0.02 * 0.02;
    private static final double COARSE_E27_DIST_SQ = (MAX_GLARE_DISTANCE + 0.9) * (MAX_GLARE_DISTANCE + 0.9);
    private static final double COARSE_T8_DIST_SQ = (MAX_GLARE_DISTANCE + 1.8) * (MAX_GLARE_DISTANCE + 1.8);
    public static final double RAMP_START_DISTANCE = 2.55;
    public static final double PEAK_DISTANCE = 0.90;
    public static final double MIN_LOOK_DOT = 0.80;
    public static final double LOOK_POWER = 2.5;

    // Tick-throttled LOS evaluation cadence & raycast budget
    private static final int UPDATE_TICK_INTERVAL = 2;
    private static final int MAX_CANDIDATES = 8;
    private static final int MAX_RAYCASTS_PER_UPDATE = 6;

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

    // Reusable zero-alloc candidate pool (sorted descending by contribution on client thread)
    private static final GlareCandidate[] CANDIDATES = new GlareCandidate[MAX_CANDIDATES];
    static {
        for (int i = 0; i < MAX_CANDIDATES; i++) {
            CANDIDATES[i] = new GlareCandidate();
        }
    }

    private static int tickCounter = 0;
    private static ClientLevel lastClientLevel = null;

    // Cached targets updated every 2 client ticks
    private static float cachedTargetOpacity = 0.0f;
    private static float cachedTargetR = 1.0f;
    private static float cachedTargetG = 1.0f;
    private static float cachedTargetB = 1.0f;
    private static float cachedTargetOffsetX = 0.0f;
    private static float cachedTargetOffsetY = 0.0f;

    // Per-frame smoothly interpolated HUD state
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
        float localHeight = getBulbCoreLocalHeight(state);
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

    private static float getBulbCoreLocalHeight(BlockState state) {
        if (state.getBlock() instanceof LedLampBlock) {
            return 0.333f;
        } else if (state.getBlock() instanceof FluorescentLampBlock) {
            return 0.327f;
        } else if (state.getBlock() instanceof TungstenLampBlock) {
            return 0.293f;
        }
        return 0.284f;
    }

    public static Vec3 getBulbCoreWorldPos(BlockPos pos, BlockState state) {
        Vec3 local = getBulbCoreLocalOffset(state);
        return new Vec3(pos.getX() + local.x, pos.getY() + local.y, pos.getZ() + local.z);
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            ClientLampRegistry.clearForLevel((net.minecraft.world.level.Level) event.getLevel());
            if (event.getLevel() == lastClientLevel) {
                resetState();
                lastClientLevel = null;
            }
        }
    }

    @SubscribeEvent
    public static void onClientTickPost(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;

        if (level == null || player == null) {
            if (lastClientLevel != null) {
                ClientLampRegistry.clearForLevel(lastClientLevel);
                lastClientLevel = null;
            }
            resetState();
            return;
        }
        if (level != lastClientLevel) {
            lastClientLevel = level;
            resetState();
        }
        if (mc.isPaused()) {
            return;
        }

        // Throttle glare target scanning & LOS raycasts to every 2 client ticks
        if ((tickCounter++ % UPDATE_TICK_INTERVAL) != 0) {
            return;
        }

        if (ClientLampRegistry.isEmptyFor(level)) {
            cachedTargetOpacity = 0.0f;
            return;
        }

        Camera camera = mc.gameRenderer.getMainCamera();
        Vec3 eyePos = camera.getPosition();
        double eyeX = eyePos.x;
        double eyeY = eyePos.y;
        double eyeZ = eyePos.z;

        Vector3f lookF = camera.getLookVector();
        Vector3f leftF = camera.getLeftVector();
        Vector3f upF = camera.getUpVector();

        double lookLen = Math.sqrt((double) lookF.x() * lookF.x() + (double) lookF.y() * lookF.y() + (double) lookF.z() * lookF.z());
        if (lookLen < 1.0e-6) {
            cachedTargetOpacity = 0.0f;
            return;
        }
        double lookX = lookF.x() / lookLen;
        double lookY = lookF.y() / lookLen;
        double lookZ = lookF.z() / lookLen;

        double scanRadius = MAX_GLARE_DISTANCE + 1.1;
        int minChunkX = SectionPos.blockToSectionCoord((int) Math.floor(eyeX - scanRadius));
        int maxChunkX = SectionPos.blockToSectionCoord((int) Math.floor(eyeX + scanRadius));
        int minChunkZ = SectionPos.blockToSectionCoord((int) Math.floor(eyeZ - scanRadius));
        int maxChunkZ = SectionPos.blockToSectionCoord((int) Math.floor(eyeZ + scanRadius));

        int candidateCount = 0;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                List<BlockEntity> bucket = ClientLampRegistry.getChunkBucket(level, cx, cz);
                if (bucket == null || bucket.isEmpty()) {
                    continue;
                }

                for (int bi = 0, bn = bucket.size(); bi < bn; bi++) {
                    BlockEntity be = bucket.get(bi);
                    if (be.isRemoved()) {
                        continue;
                    }

                    BlockPos posA = be.getBlockPos();
                    double bdx = (posA.getX() + 0.5) - eyeX;
                    double bdy = (posA.getY() + 0.5) - eyeY;
                    double bdz = (posA.getZ() + 0.5) - eyeZ;
                    double coarseDistSq = bdx * bdx + bdy * bdy + bdz * bdz;

                    double cxWorld;
                    double cyWorld;
                    double czWorld;
                    BlockPos posB = null;
                    float glareMult;
                    float maxOp;
                    float pr;
                    float pg;
                    float pb;

                    if (be instanceof SocketBlockEntity) {
                        // Strict primitive squared-distance cutoff BEFORE reading state or computing angles
                        if (coarseDistSq > COARSE_E27_DIST_SQ) {
                            continue;
                        }
                        BlockState state = be.getBlockState();
                        if (!(state.getBlock() instanceof ElectricLampBlock)) {
                            continue;
                        }
                        if (state.hasProperty(ElectricLampBlock.BROKEN) && state.getValue(ElectricLampBlock.BROKEN)) {
                            continue;
                        }
                        boolean isLit = state.hasProperty(ElectricLampBlock.LIT) && state.getValue(ElectricLampBlock.LIT);
                        boolean isTungsten = state.getBlock() instanceof TungstenLampBlock;
                        boolean isCarbon = state.getBlock() instanceof CarbonLampBlock;
                        float thermalHeat = 1.0f;
                        if (isTungsten || isCarbon) {
                            float tracked = SocketBlockEntityRenderer.getThermalHeat(posA);
                            if (isLit) {
                                thermalHeat = (tracked < 0.0f) ? 1.0f : tracked;
                            } else {
                                if (tracked <= 0.05f) {
                                    continue;
                                }
                                thermalHeat = tracked;
                            }
                        } else if (!isLit) {
                            continue;
                        }

                        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                                ? state.getValue(ElectricLampBlock.FACING)
                                : Direction.UP;
                        float d = getBulbCoreLocalHeight(state) - 0.5f;
                        cxWorld = posA.getX() + 0.5 + facing.getStepX() * d;
                        cyWorld = posA.getY() + 0.5 + facing.getStepY() * d;
                        czWorld = posA.getZ() + 0.5 + facing.getStepZ() * d;

                        if (state.getBlock() instanceof LedLampBlock) {
                            glareMult = 0.80f; maxOp = MAX_OPACITY_LED; pr = 0.96f; pg = 0.985f; pb = 1.00f;
                        } else if (state.getBlock() instanceof FluorescentLampBlock) {
                            glareMult = 0.80f; maxOp = MAX_OPACITY_CFL; pr = 0.92f; pg = 0.97f; pb = 1.00f;
                        } else if (isTungsten) {
                            int packed = SocketBlockEntityRenderer.sampleIncandescentTintPacked(true, thermalHeat);
                            glareMult = 0.58f * thermalHeat;
                            maxOp = MAX_OPACITY_TUNGSTEN;
                            pr = ((packed >> 16) & 0xFF) / 255.0f;
                            pg = ((packed >> 8) & 0xFF) / 255.0f;
                            pb = (packed & 0xFF) / 255.0f;
                        } else if (isCarbon) {
                            int packed = SocketBlockEntityRenderer.sampleIncandescentTintPacked(false, thermalHeat);
                            glareMult = 0.34f * thermalHeat;
                            maxOp = MAX_OPACITY_CARBON;
                            pr = ((packed >> 16) & 0xFF) / 255.0f;
                            pg = ((packed >> 8) & 0xFF) / 255.0f;
                            pb = (packed & 0xFF) / 255.0f;
                        } else {
                            glareMult = 0.45f; maxOp = 0.12f; pr = 1.0f; pg = 0.95f; pb = 0.85f;
                        }
                    } else if (be instanceof LinearFixtureBlockEntity linearBE) {
                        if (coarseDistSq > COARSE_T8_DIST_SQ) {
                            continue;
                        }
                        if (!linearBE.isMain() || !linearBE.hasAnyLitSlot()) {
                            continue;
                        }
                        BlockState state = linearBE.getBlockState();
                        if (!(state.getBlock() instanceof LinearFixtureBlock fixture)) {
                            continue;
                        }
                        int slotCount = fixture.getSlotCount();
                        int litLed = 0;
                        int litFluo = 0;
                        int singleLitSlot = -1;
                        for (int s = 0; s < slotCount; s++) {
                            if (!linearBE.isSlotLit(s) || linearBE.isSlotBroken(s)) {
                                continue;
                            }
                            LinearTubeType type = linearBE.getSlotType(s);
                            if (type == LinearTubeType.LED) {
                                litLed++;
                                singleLitSlot = s;
                            } else if (type == LinearTubeType.FLUORESCENT) {
                                litFluo++;
                                singleLitSlot = s;
                            }
                        }
                        int totalLit = litLed + litFluo;
                        if (totalLit <= 0) {
                            continue;
                        }

                        linearBE.ensureGeometryCache(state);
                        float lateralX = (slotCount >= 2 && totalLit == 1)
                                ? (singleLitSlot == 0
                                ? -LinearFixtureBlockEntityRenderer.DOUBLE_SLOT_OFFSET_X
                                : LinearFixtureBlockEntityRenderer.DOUBLE_SLOT_OFFSET_X)
                                : 0.0f;

                        double midX = posA.getX() + linearBE.getCachedMidX() + linearBE.getCachedLatX() * lateralX;
                        double midY = posA.getY() + linearBE.getCachedMidY() + linearBE.getCachedLatY() * lateralX;
                        double midZ = posA.getZ() + linearBE.getCachedMidZ() + linearBE.getCachedLatZ() * lateralX;

                        double ax = linearBE.getCachedAxisX() * LinearFixtureBlockEntityRenderer.TUBE_GLASS_HALF_LENGTH;
                        double ay = linearBE.getCachedAxisY() * LinearFixtureBlockEntityRenderer.TUBE_GLASS_HALF_LENGTH;
                        double az = linearBE.getCachedAxisZ() * LinearFixtureBlockEntityRenderer.TUBE_GLASS_HALF_LENGTH;

                        double axW = midX - ax, ayW = midY - ay, azW = midZ - az;
                        double bxW = midX + ax, byW = midY + ay, bzW = midZ + az;

                        // Pick point along 2-block tube best aligned with player's gaze using primitive math (0 allocations)
                        double segDx = bxW - axW, segDy = byW - ayW, segDz = bzW - azW;
                        double segLenSq = segDx * segDx + segDy * segDy + segDz * segDz;
                        double tClosest = (segLenSq > 1.0e-8)
                                ? Mth.clamp(((eyeX - axW) * segDx + (eyeY - ayW) * segDy + (eyeZ - azW) * segDz) / segLenSq, 0.0, 1.0)
                                : 0.5;
                        cxWorld = axW + segDx * tClosest;
                        cyWorld = ayW + segDy * tClosest;
                        czWorld = azW + segDz * tClosest;

                        double bestDot = -2.0;
                        for (int s = 0; s <= 4; s++) {
                            double frac = s * 0.25;
                            double px = axW + segDx * frac;
                            double py = ayW + segDy * frac;
                            double pz = azW + segDz * frac;
                            double dpx = px - eyeX, dpy = py - eyeY, dpz = pz - eyeZ;
                            double dSq = dpx * dpx + dpy * dpy + dpz * dpz;
                            if (dSq < MIN_GLARE_DIST_SQ || dSq > MAX_GLARE_DIST_SQ) {
                                continue;
                            }
                            double dot = (lookX * dpx + lookY * dpy + lookZ * dpz) / Math.sqrt(dSq);
                            if (dot > bestDot) {
                                bestDot = dot;
                                cxWorld = px;
                                cyWorld = py;
                                czWorld = pz;
                            }
                        }

                        Direction extendDir = state.getValue(LinearFixtureBlock.EXTEND_DIR);
                        posB = posA.relative(extendDir);

                        float ledRatio = (float) litLed / totalLit;
                        pr = Mth.lerp(ledRatio, 0.90f, 0.98f);
                        pg = Mth.lerp(ledRatio, 0.97f, 0.99f);
                        pb = 1.00f;
                        glareMult = (totalLit >= 2) ? (litLed > 0 ? 1.00f : 0.92f) : (litLed > 0 ? 0.90f : 0.78f);
                        maxOp = (totalLit >= 2) ? 0.28f : (litLed > 0 ? 0.25f : 0.22f);
                    } else {
                        continue;
                    }

                    // Exact squared-distance cutoff before sqrt / angle math
                    double toX = cxWorld - eyeX;
                    double toY = cyWorld - eyeY;
                    double toZ = czWorld - eyeZ;
                    double distSq = toX * toX + toY * toY + toZ * toZ;
                    if (distSq > MAX_GLARE_DIST_SQ || distSq < MIN_GLARE_DIST_SQ) {
                        continue;
                    }

                    double dist = Math.sqrt(distSq);
                    double invDist = 1.0 / dist;
                    double dirX = toX * invDist;
                    double dirY = toY * invDist;
                    double dirZ = toZ * invDist;

                    double lookDot = lookX * dirX + lookY * dirY + lookZ * dirZ;
                    if (lookDot <= MIN_LOOK_DOT) {
                        continue;
                    }

                    float linearDist = (float) Mth.clamp(
                            (RAMP_START_DISTANCE - dist) / (RAMP_START_DISTANCE - PEAK_DISTANCE),
                            0.0, 1.0);
                    float distanceFactor = (float) Math.sqrt(linearDist);
                    double lookNorm = Math.max(0.0, (lookDot - MIN_LOOK_DOT) / (1.0 - MIN_LOOK_DOT));
                    float angleFactor = (float) Math.pow(lookNorm, LOOK_POWER);

                    float contribution = distanceFactor * angleFactor * glareMult;
                    if (contribution <= 0.002f) {
                        continue;
                    }

                    // Insert into fixed pre-allocated top-N priority list (descending by contribution)
                    candidateCount = insertCandidate(candidateCount, contribution, maxOp, pr, pg, pb,
                            cxWorld, cyWorld, czWorld, dirX, dirY, dirZ, lookDot, posA, posB);
                }
            }
        }

        if (candidateCount <= 0) {
            cachedTargetOpacity = 0.0f;
            return;
        }

        // Run LOS raycasts on at most the top MAX_RAYCASTS_PER_UPDATE (6) highest-priority lamps
        int raycastBudget = Math.min(candidateCount, MAX_RAYCASTS_PER_UPDATE);

        float primaryOpacity = 0.0f;
        float secondaryOpacitySum = 0.0f;
        float primaryTierCap = 0.0f;
        float weightedR = 0.0f;
        float weightedG = 0.0f;
        float weightedB = 0.0f;
        float weightedOffX = 0.0f;
        float weightedOffY = 0.0f;
        float weightSum = 0.0f;

        for (int i = 0; i < raycastBudget; i++) {
            GlareCandidate c = CANDIDATES[i];
            if (isOccluded(level, player, eyePos, c.cx, c.cy, c.cz, c.ignorePosA, c.ignorePosB)) {
                continue;
            }

            float bulbOpacity = c.contribution * BASE_OPACITY_SCALE;
            if (bulbOpacity > primaryOpacity) {
                secondaryOpacitySum += primaryOpacity;
                primaryOpacity = bulbOpacity;
                primaryTierCap = c.maxOpacity;
            } else {
                secondaryOpacitySum += bulbOpacity;
            }

            float rightDot = (float) -(c.dirX * leftF.x() + c.dirY * leftF.y() + c.dirZ * leftF.z());
            float upDot = (float) (c.dirX * upF.x() + c.dirY * upF.y() + c.dirZ * upF.z());
            float denom = Math.max(0.45f, (float) c.lookDot);
            float offX = Mth.clamp((rightDot / denom) * 0.55f, -0.32f, 0.32f);
            float offY = Mth.clamp((-upDot / denom) * 0.55f, -0.32f, 0.32f);

            float w = c.contribution * c.contribution;
            weightedR += c.r * w;
            weightedG += c.g * w;
            weightedB += c.b * w;
            weightedOffX += offX * w;
            weightedOffY += offY * w;
            weightSum += w;
        }

        if (weightSum > 1.0e-6f && primaryOpacity > 0.002f) {
            cachedTargetR = weightedR / weightSum;
            cachedTargetG = weightedG / weightSum;
            cachedTargetB = weightedB / weightSum;
            cachedTargetOffsetX = weightedOffX / weightSum;
            cachedTargetOffsetY = weightedOffY / weightSum;

            float cap = Math.min(GLOBAL_MAX_OPACITY, primaryTierCap + 0.03f);
            cachedTargetOpacity = Math.min(cap, primaryOpacity + 0.25f * secondaryOpacitySum);
        } else {
            cachedTargetOpacity = 0.0f;
        }
    }

    private static int insertCandidate(int count, float contribution, float maxOpacity,
                                       float r, float g, float b,
                                       double cx, double cy, double cz,
                                       double dirX, double dirY, double dirZ, double lookDot,
                                       BlockPos ignorePosA, BlockPos ignorePosB) {
        if (count == MAX_CANDIDATES && contribution <= CANDIDATES[MAX_CANDIDATES - 1].contribution) {
            return count;
        }
        int insertIdx = count < MAX_CANDIDATES ? count : MAX_CANDIDATES - 1;
        while (insertIdx > 0 && CANDIDATES[insertIdx - 1].contribution < contribution) {
            GlareCandidate tmp = CANDIDATES[insertIdx];
            CANDIDATES[insertIdx] = CANDIDATES[insertIdx - 1];
            CANDIDATES[insertIdx - 1] = tmp;
            insertIdx--;
        }
        GlareCandidate slot = CANDIDATES[insertIdx];
        slot.contribution = contribution;
        slot.maxOpacity = maxOpacity;
        slot.r = r;
        slot.g = g;
        slot.b = b;
        slot.cx = cx;
        slot.cy = cy;
        slot.cz = cz;
        slot.dirX = dirX;
        slot.dirY = dirY;
        slot.dirZ = dirZ;
        slot.lookDot = lookDot;
        slot.ignorePosA = ignorePosA;
        slot.ignorePosB = ignorePosB;
        return Math.min(count + 1, MAX_CANDIDATES);
    }

    @SubscribeEvent
    public static void onRenderGuiPost(RenderGuiEvent.Post event) {
        // Ultra-fast zero-cost exit when glare is completely inactive (no RenderSystem touches, 0 allocations)
        if (cachedTargetOpacity <= 0.001f && currentGlareOpacity <= 0.001f) {
            currentGlareOpacity = 0.0f;
            lastFrameNanos = 0L;
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            resetState();
            return;
        }

        long now = System.nanoTime();
        float rawDt = (lastFrameNanos == 0L) ? 0.016f : (now - lastFrameNanos) * 1.0e-9f;
        lastFrameNanos = now;
        float dt = Mth.clamp(rawDt, 0.001f, 0.10f);

        float tau = (cachedTargetOpacity > currentGlareOpacity) ? ATTACK_TAU_SECONDS : DECAY_TAU_SECONDS;
        float blend = 1.0f - (float) Math.exp(-dt / tau);
        currentGlareOpacity = Mth.lerp(blend, currentGlareOpacity, cachedTargetOpacity);

        if (cachedTargetOpacity > 0.003f) {
            float colorBlend = 1.0f - (float) Math.exp(-dt / 0.09f);
            currentR = Mth.lerp(colorBlend, currentR, cachedTargetR);
            currentG = Mth.lerp(colorBlend, currentG, cachedTargetG);
            currentB = Mth.lerp(colorBlend, currentB, cachedTargetB);
            smoothedScreenOffsetX = Mth.lerp(colorBlend, smoothedScreenOffsetX, cachedTargetOffsetX);
            smoothedScreenOffsetY = Mth.lerp(colorBlend, smoothedScreenOffsetY, cachedTargetOffsetY);
        }

        if (currentGlareOpacity <= 0.001f) {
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

    private static boolean isOccluded(ClientLevel level, LocalPlayer player, Vec3 eyePos,
                                      double targetX, double targetY, double targetZ,
                                      BlockPos ignorePosA, BlockPos ignorePosB) {
        BlockHitResult hit = level.clip(new ClipContext(
                eyePos,
                new Vec3(targetX, targetY, targetZ),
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

    private static void resetState() {
        cachedTargetOpacity = 0.0f;
        currentGlareOpacity = 0.0f;
        lastFrameNanos = 0L;
        tickCounter = 0;
        for (int i = 0; i < MAX_CANDIDATES; i++) {
            CANDIDATES[i].ignorePosA = null;
            CANDIDATES[i].ignorePosB = null;
        }
    }

    private static final class GlareCandidate {
        float contribution;
        float maxOpacity;
        float r, g, b;
        double cx, cy, cz;
        double dirX, dirY, dirZ;
        double lookDot;
        BlockPos ignorePosA;
        BlockPos ignorePosB;
    }
}
