package com.trd.client.render.ber;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import com.trd.block.basic.industrial.lighting.CarbonLampBlock;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.FluorescentLampBlock;
import com.trd.block.basic.industrial.lighting.LedLampBlock;
import com.trd.block.basic.industrial.lighting.TungstenLampBlock;
import com.trd.block.entity.industrial.lighting.SocketBlockEntity;
import com.trd.client.render.LampGlareHandler;
import com.trd.main.MainRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Custom BlockEntityRenderer for industrial electric lamp sockets:
 *  1) Incandescent bulbs (Carbon & Tungsten): renders an unshaded, fullbright pure-emissive
 *     filament core, two shape-conforming radially inflated additive thermal glow sheaths
 *     hugging the exact 3D wire geometry (zero floating circles!), a warm inner-scattered
 *     translucent glass glow pass, and smooth client-side thermal warm-up (~0.25s) &
 *     cooling afterglow (~0.45s) with blackbody color transition (cherry-red -> orange -> final hot tint).
 *  2) All 4 bulb types at long distance: renders a soft Gaussian pinpoint radiance sprite
 *     strictly disabled (alpha = 0.0) at distances < 5.0 blocks and fading in smoothly from
 *     5.0 to 20.0+ blocks so lamps shine clearly across large rooms and outdoor yards.
 */
public class SocketBlockEntityRenderer implements BlockEntityRenderer<SocketBlockEntity> {

    private static final float SOCKET_SEAT_SHIFT_Y = -0.118f;

    // Thermal inertia durations (seconds) for incandescent bulbs
    private static final float HEAT_UP_SECONDS = 0.25f;
    private static final float COOL_DOWN_SECONDS = 0.45f;

    // Distant-only pinpoint radiance thresholds (STRICTLY 0.0 below 5.0 blocks!)
    public static final double DISTANT_GLOW_START_BLOCKS = 5.0;
    public static final double DISTANT_GLOW_FULL_BLOCKS = 20.0;
    public static final int RENDER_VIEW_DISTANCE = 128;

    private static final ResourceLocation CARBON_FILAMENT_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/carbon_bulb_filament.obj");
    private static final ResourceLocation TUNGSTEN_FILAMENT_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/tungsten_bulb_filament.obj");
    private static final ResourceLocation CARBON_GLASS_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/carbon_bulb_glass.obj");
    private static final ResourceLocation TUNGSTEN_GLASS_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/tungsten_bulb_glass.obj");

    // Unshaded fullbright solid pass for incandescent filament core (zero Minecraft directional darkening)
    private static final RenderType EMISSIVE_SOLID_TYPE = LampRenderTypes.createUnshadedSolid("trd_filament_core");
    // Unshaded additive pass for shape-conforming filament glow sheaths and warm inner-lit glass tint
    private static final RenderType EMISSIVE_ADDITIVE_TYPE = LampRenderTypes.createUnshadedAdditive("trd_filament_sheath");
    // Unshaded additive textured billboard strictly for distant (> 5 blocks) pinpoint radiance
    private static final RenderType DISTANT_RADIANCE_TYPE = LampRenderTypes.createDistantRadiance(
            "trd_distant_lamp_radiance", LampGlareHandler.GLOW_SPRITE);

    // Lazily cached runtime OBJ geometry (loaded directly from mod assets; zero model edits)
    private static volatile WireMesh carbonFilamentMesh;
    private static volatile WireMesh tungstenFilamentMesh;
    private static volatile ShellMesh carbonGlassMesh;
    private static volatile ShellMesh tungstenGlassMesh;
    private static volatile boolean meshesLoaded = false;

    // Client-side per-socket thermal inertia tracker [0.0 .. 1.0]
    private static final Map<BlockPos, ThermalState> THERMAL_STATES = new HashMap<>();
    private static Level lastThermalLevel = null;

    public SocketBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    public static void invalidateMeshCache() {
        meshesLoaded = false;
        carbonFilamentMesh = null;
        tungstenFilamentMesh = null;
        carbonGlassMesh = null;
        tungstenGlassMesh = null;
        THERMAL_STATES.clear();
        lastThermalLevel = null;
    }

    @Override
    public void render(SocketBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof ElectricLampBlock lampBlock)) {
            THERMAL_STATES.remove(be.getBlockPos());
            return;
        }

        Level level = be.getLevel();
        if (level == null) {
            return;
        }
        if (level != lastThermalLevel) {
            THERMAL_STATES.clear();
            lastThermalLevel = level;
        }

        boolean isBroken = state.hasProperty(ElectricLampBlock.BROKEN) && state.getValue(ElectricLampBlock.BROKEN);
        boolean isLit = !isBroken && state.hasProperty(ElectricLampBlock.LIT) && state.getValue(ElectricLampBlock.LIT);
        boolean isIncandescent = (lampBlock instanceof CarbonLampBlock || lampBlock instanceof TungstenLampBlock);

        BlockPos pos = be.getBlockPos();
        float heat;
        if (isIncandescent) {
            heat = updateThermalHeat(pos, isLit, isBroken);
            if (heat <= 0.004f) {
                return;
            }
        } else {
            THERMAL_STATES.remove(pos);
            if (!isLit) {
                return;
            }
            heat = 1.0f;
        }

        ensureMeshesLoaded();

        // 1. Shape-conforming incandescent filament glow + warm inner-scattered glass tint (Carbon & Tungsten)
        if (isIncandescent) {
            renderIncandescentPasses(lampBlock, state, poseStack, bufferSource, heat);
        }

        // 2. Distant-only pinpoint radiance (ALL 4 bulbs — STRICTLY 0.0 alpha below 5.0 blocks!)
        renderDistantPinpointRadiance(lampBlock, pos, state, poseStack, bufferSource, heat);
    }

    private static float updateThermalHeat(BlockPos pos, boolean isLit, boolean isBroken) {
        if (isBroken) {
            THERMAL_STATES.remove(pos);
            return 0.0f;
        }

        long now = System.nanoTime();
        ThermalState ts = THERMAL_STATES.get(pos);
        if (ts == null) {
            if (!isLit) {
                return 0.0f;
            }
            ts = new ThermalState(0.05f, now);
            THERMAL_STATES.put(pos.immutable(), ts);
            return ts.heat;
        }

        long elapsedNanos = now - ts.lastNanos;
        if (elapsedNanos > 1_000_000_000L) {
            if (!isLit) {
                THERMAL_STATES.remove(pos);
                return 0.0f;
            }
            ts.heat = 0.05f;
            ts.lastNanos = now;
            return ts.heat;
        }
        float dt = Mth.clamp(elapsedNanos * 1.0e-9f, 0.0f, 0.10f);
        ts.lastNanos = now;

        if (isLit) {
            ts.heat = Math.min(1.0f, ts.heat + dt / HEAT_UP_SECONDS);
        } else {
            ts.heat = Math.max(0.0f, ts.heat - dt / COOL_DOWN_SECONDS);
            if (ts.heat <= 0.004f) {
                THERMAL_STATES.remove(pos);
                return 0.0f;
            }
        }
        return ts.heat;
    }

    private static void renderIncandescentPasses(ElectricLampBlock lampBlock, BlockState state,
                                                 PoseStack poseStack, MultiBufferSource bufferSource, float heat) {
        boolean isTungsten = lampBlock instanceof TungstenLampBlock;
        WireMesh wire = isTungsten ? tungstenFilamentMesh : carbonFilamentMesh;
        ShellMesh glass = isTungsten ? tungstenGlassMesh : carbonGlassMesh;
        if (wire == null) {
            return;
        }

        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                ? state.getValue(ElectricLampBlock.FACING)
                : Direction.UP;

        poseStack.pushPose();
        applyBlockstateFacingTransform(poseStack, facing);
        poseStack.translate(0.0f, SOCKET_SEAT_SHIFT_Y, 0.0f);
        Matrix4f mat = poseStack.last().pose();

        // Blackbody thermal color curve: cherry-red -> fiery orange -> final white-hot / amber-orange
        int[] coreRgb = sampleBlackbodyCore(isTungsten, heat);
        int[] innerRgb = sampleBlackbodySheathInner(isTungsten, heat);
        int[] outerRgb = sampleBlackbodySheathOuter(isTungsten, heat);
        float glowPower = (float) Math.pow(heat, 1.35);

        // Pass A: Pure-emissive unshaded filament core (1.08x micro-inflation prevents Z-fighting with baked wire)
        int coreAlpha = Mth.clamp(Math.round(Mth.clamp(heat * 1.35f, 0.0f, 1.0f) * 255.0f), 0, 255);
        if (coreAlpha > 4) {
            VertexConsumer coreConsumer = bufferSource.getBuffer(EMISSIVE_SOLID_TYPE);
            wire.emitInflated(mat, coreConsumer, 1.08f, coreRgb[0], coreRgb[1], coreRgb[2], coreAlpha);
        }

        // Pass B: Two tightly layered shape-conforming additive thermal sheaths hugging the 3D wire
        VertexConsumer addConsumer = bufferSource.getBuffer(EMISSIVE_ADDITIVE_TYPE);

        float innerScale = isTungsten ? 1.42f : 1.50f;
        float innerMaxAlpha = isTungsten ? 0.55f : 0.62f;
        int innerA = Mth.clamp(Math.round(innerMaxAlpha * glowPower * 255.0f), 0, 255);
        if (innerA > 2) {
            wire.emitInflated(mat, addConsumer, innerScale, innerRgb[0], innerRgb[1], innerRgb[2], innerA);
        }

        float outerScale = isTungsten ? 2.15f : 2.30f;
        float outerMaxAlpha = isTungsten ? 0.24f : 0.28f;
        int outerA = Mth.clamp(Math.round(outerMaxAlpha * glowPower * 255.0f), 0, 255);
        if (outerA > 2) {
            wire.emitInflated(mat, addConsumer, outerScale, outerRgb[0], outerRgb[1], outerRgb[2], outerA);
        }

        // Pass C: Warm luminous inner-scattered glass tint (stops cold grey glass from muddying the filament)
        if (glass != null) {
            int gR = isTungsten ? 255 : 255;
            int gG = isTungsten ? 228 : 154;  // #FFE4A0 tungsten / #FF9A44 carbon
            int gB = isTungsten ? 160 : 68;
            // Shift glass scatter warmer during cherry-red warm-up/afterglow
            if (heat < 0.7f) {
                float t = Mth.clamp(heat / 0.7f, 0.0f, 1.0f);
                gG = Math.round(Mth.lerp(t, 72.0f, gG));
                gB = Math.round(Mth.lerp(t, 16.0f, gB));
            }
            float glassAlpha = (isTungsten ? 0.13f : 0.15f) * glowPower;
            int gA = Mth.clamp(Math.round(glassAlpha * 255.0f), 0, 255);
            if (gA > 2) {
                glass.emitScaled(mat, addConsumer, 1.008f, gR, gG, gB, gA);
            }
        }

        poseStack.popPose();
    }

    /**
     * Renders a soft Gaussian distant-only pinpoint radiance sprite for ALL 4 bulb types.
     * STRICTLY DISABLED (alpha = 0.0) at distances < 5.0 blocks so zero floating circles
     * ever appear up close, fading in smoothly from 5.0 to 20.0+ blocks for long-range visibility.
     */
    private static void renderDistantPinpointRadiance(ElectricLampBlock lampBlock, BlockPos pos, BlockState state,
                                                      PoseStack poseStack, MultiBufferSource bufferSource, float heat) {
        Vec3 localCore = LampGlareHandler.getBulbCoreLocalOffset(state);
        Vec3 worldCore = new Vec3(pos.getX() + localCore.x, pos.getY() + localCore.y, pos.getZ() + localCore.z);

        Vec3 camPos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        Vec3 toCam = camPos.subtract(worldCore);
        double dist = toCam.length();

        // STRICT ZERO CUTOFF below 5.0 blocks — never visible up close!
        if (dist <= DISTANT_GLOW_START_BLOCKS) {
            return;
        }

        // Smoothstep ramp from 0.0 at 5.0 blocks to 1.0 at 20.0+ blocks
        double t = Mth.clamp((dist - DISTANT_GLOW_START_BLOCKS) / (DISTANT_GLOW_FULL_BLOCKS - DISTANT_GLOW_START_BLOCKS), 0.0, 1.0);
        float distFade = (float) (t * t * (3.0 - 2.0 * t));
        float effectiveFade = distFade * (float) Math.pow(heat, 1.2);
        if (effectiveFade <= 0.005f) {
            return;
        }

        int r, g, b;
        float peakAlpha;
        float baseRadius;
        if (lampBlock instanceof LedLampBlock) {
            r = 248; g = 252; b = 255;       // Crisp pure white (intensity/radius matched to E27 CFL)
            peakAlpha = 0.78f;
            baseRadius = 0.32f;
        } else if (lampBlock instanceof FluorescentLampBlock) {
            r = 221; g = 246; b = 255;       // Cool daylight cyan-white
            peakAlpha = 0.78f;
            baseRadius = 0.32f;
        } else if (lampBlock instanceof TungstenLampBlock) {
            r = 255; g = 226; b = 154;       // Warm golden-white
            peakAlpha = 0.74f;
            baseRadius = 0.30f;
        } else {
            r = 255; g = 136; b = 48;        // Deep vintage amber
            peakAlpha = 0.64f;
            baseRadius = 0.28f;
        }

        int a = Mth.clamp(Math.round(peakAlpha * effectiveFade * 255.0f), 0, 255);
        if (a <= 2) {
            return;
        }

        // Subtly grow pinpoint sprite radius with distance so distant lamps never shrink below 1px
        float halfSize = baseRadius + 0.013f * (float) Math.min(dist - DISTANT_GLOW_START_BLOCKS, 65.0);

        // Tiny bias toward camera (0.14 blocks) so the bulb's own opaque dome/socket doesn't split the distant pinpoint
        double invD = 1.0 / dist;
        double bx = localCore.x + toCam.x * invD * 0.14;
        double by = localCore.y + toCam.y * invD * 0.14;
        double bz = localCore.z + toCam.z * invD * 0.14;

        Quaternionf camRot = Minecraft.getInstance().getEntityRenderDispatcher().cameraOrientation();

        poseStack.pushPose();
        poseStack.translate(bx, by, bz);
        poseStack.mulPose(camRot);

        Matrix4f mat = poseStack.last().pose();
        VertexConsumer consumer = bufferSource.getBuffer(DISTANT_RADIANCE_TYPE);
        consumer.addVertex(mat, -halfSize, -halfSize, 0.0f).setUv(0.0f, 1.0f).setColor(r, g, b, a);
        consumer.addVertex(mat,  halfSize, -halfSize, 0.0f).setUv(1.0f, 1.0f).setColor(r, g, b, a);
        consumer.addVertex(mat,  halfSize,  halfSize, 0.0f).setUv(1.0f, 0.0f).setColor(r, g, b, a);
        consumer.addVertex(mat, -halfSize,  halfSize, 0.0f).setUv(0.0f, 0.0f).setColor(r, g, b, a);

        poseStack.popPose();
    }

    /**
     * Applies exact Minecraft BlockModelRotation matching blockstates/*.json across all 6 FACING directions.
     */
    private static void applyBlockstateFacingTransform(PoseStack poseStack, Direction facing) {
        if (facing == Direction.UP) {
            return;
        }
        int xDeg = 0;
        int yDeg = 0;
        switch (facing) {
            case DOWN -> xDeg = 180;
            case NORTH -> xDeg = 90;
            case SOUTH -> { xDeg = 90; yDeg = 180; }
            case WEST -> { xDeg = 90; yDeg = 270; }
            case EAST -> { xDeg = 90; yDeg = 90; }
            default -> {}
        }
        poseStack.translate(0.5f, 0.5f, 0.5f);
        if (yDeg != 0) {
            poseStack.mulPose(Axis.YP.rotationDegrees(-yDeg));
        }
        if (xDeg != 0) {
            poseStack.mulPose(Axis.XP.rotationDegrees(-xDeg));
        }
        poseStack.translate(-0.5f, -0.5f, -0.5f);
    }

    // ==================== BLACKBODY THERMAL COLOR CURVES ====================

    private static int[] sampleBlackbodyCore(boolean isTungsten, float heat) {
        if (heat < 0.45f) {
            float t = Mth.clamp(heat / 0.45f, 0.0f, 1.0f);
            // Deep cherry-red (#A81606) -> fiery orange (#F55E14)
            return lerpRgb(168, 22, 6, 245, 94, 20, t);
        } else {
            float t = Mth.clamp((heat - 0.45f) / 0.55f, 0.0f, 1.0f);
            if (isTungsten) {
                // Fiery orange (#F55E14) -> incandescent white-hot cream (#FFFCE6)
                return lerpRgb(245, 94, 20, 255, 252, 230, t);
            } else {
                // Fiery orange (#F55E14) -> glowing amber-orange (#FFC260)
                return lerpRgb(245, 94, 20, 255, 194, 96, t);
            }
        }
    }

    private static int[] sampleBlackbodySheathInner(boolean isTungsten, float heat) {
        if (isTungsten) {
            // Cherry-red (#C42408) -> tight warm gold (#FFD066)
            return lerpRgb(196, 36, 8, 255, 208, 102, heat);
        } else {
            // Deep cherry-red (#A61804) -> tight glowing orange (#FF6A1A)
            return lerpRgb(166, 24, 4, 255, 106, 26, heat);
        }
    }

    private static int[] sampleBlackbodySheathOuter(boolean isTungsten, float heat) {
        if (isTungsten) {
            // Deep red (#9C1804) -> soft warm orange (#FF8C24)
            return lerpRgb(156, 24, 4, 255, 140, 36, heat);
        } else {
            // Dark cherry (#780C02) -> deep red-orange (#E02E08)
            return lerpRgb(120, 12, 2, 224, 46, 8, heat);
        }
    }

    private static int[] lerpRgb(int r0, int g0, int b0, int r1, int g1, int b1, float t) {
        return new int[]{
                Math.round(Mth.lerp(t, r0, r1)),
                Math.round(Mth.lerp(t, g0, g1)),
                Math.round(Mth.lerp(t, b0, b1))
        };
    }

    // ==================== RUNTIME OBJ MESH LOADER (ZERO DUPLICATION) ====================

    private static void ensureMeshesLoaded() {
        if (meshesLoaded) {
            return;
        }
        synchronized (SocketBlockEntityRenderer.class) {
            if (meshesLoaded) {
                return;
            }
            carbonFilamentMesh = loadWireMesh(CARBON_FILAMENT_OBJ);
            tungstenFilamentMesh = loadWireMesh(TUNGSTEN_FILAMENT_OBJ);
            carbonGlassMesh = loadShellMesh(CARBON_GLASS_OBJ);
            tungstenGlassMesh = loadShellMesh(TUNGSTEN_GLASS_OBJ);
            meshesLoaded = true;
        }
    }

    private static WireMesh loadWireMesh(ResourceLocation loc) {
        ParsedObj obj = parseObj(loc);
        if (obj == null || obj.verts.isEmpty()) {
            return null;
        }

        int count = obj.verts.size();
        float[] vx = new float[count];
        float[] vy = new float[count];
        float[] vz = new float[count];
        float[] dx = new float[count];
        float[] dy = new float[count];
        float[] dz = new float[count];
        for (int i = 0; i < count; i++) {
            float[] v = obj.verts.get(i);
            vx[i] = v[0];
            vy[i] = v[1];
            vz[i] = v[2];
        }

        // Recover exact 4-vertex cross-section rings topologically via BFS from an end-cap quad,
        // so non-sequential vertex indices (such as carbon_bulb_filament's end rings) inflate cleanly.
        int[] deg = new int[count];
        List<Set<Integer>> adj = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            adj.add(new HashSet<>());
        }
        for (int[] q : obj.quads) {
            for (int k = 0; k < 4; k++) {
                int a = q[k];
                int b = q[(k + 1) & 3];
                deg[a]++;
                if (a != b) {
                    adj.get(a).add(b);
                    adj.get(b).add(a);
                }
            }
        }

        int[] startCap = null;
        for (int[] q : obj.quads) {
            if (deg[q[0]] == 3 && deg[q[1]] == 3 && deg[q[2]] == 3 && deg[q[3]] == 3) {
                startCap = q;
                break;
            }
        }

        List<List<Integer>> rings = new ArrayList<>();
        if (startCap != null) {
            boolean[] visited = new boolean[count];
            List<Integer> first = new ArrayList<>(4);
            for (int idx : startCap) {
                if (!visited[idx]) {
                    visited[idx] = true;
                    first.add(idx);
                }
            }
            rings.add(first);
            int visitedCount = first.size();
            while (visitedCount < count) {
                List<Integer> prev = rings.get(rings.size() - 1);
                List<Integer> next = new ArrayList<>(4);
                for (int u : prev) {
                    for (int nb : adj.get(u)) {
                        if (!visited[nb]) {
                            visited[nb] = true;
                            next.add(nb);
                            visitedCount++;
                        }
                    }
                }
                if (next.isEmpty()) {
                    break;
                }
                rings.add(next);
            }
        }

        // Fallback if a custom mesh has no end caps
        if (rings.isEmpty()) {
            int numRings = count / 4;
            for (int r = 0; r < numRings; r++) {
                List<Integer> ring = new ArrayList<>(4);
                for (int k = 0; k < 4; k++) {
                    ring.add(r * 4 + k);
                }
                rings.add(ring);
            }
        }

        int numRings = rings.size();
        float[][] centers = new float[numRings][3];
        float[] meanRadii = new float[numRings];

        for (int r = 0; r < numRings; r++) {
            List<Integer> ring = rings.get(r);
            float mx = 0.0f, my = 0.0f, mz = 0.0f;
            for (int idx : ring) {
                mx += vx[idx];
                my += vy[idx];
                mz += vz[idx];
            }
            float inv = 1.0f / ring.size();
            mx *= inv;
            my *= inv;
            mz *= inv;
            centers[r][0] = mx;
            centers[r][1] = my;
            centers[r][2] = mz;

            float radSum = 0.0f;
            for (int idx : ring) {
                float ox = vx[idx] - mx;
                float oy = vy[idx] - my;
                float oz = vz[idx] - mz;
                dx[idx] = ox;
                dy[idx] = oy;
                dz[idx] = oz;
                radSum += (float) Math.sqrt(ox * ox + oy * oy + oz * oz);
            }
            meanRadii[r] = radSum * inv;
        }

        // Gently extend the two end-cap rings along the wire tip tangent so sheaths wrap the wire ends with zero Z-fighting
        if (numRings >= 2) {
            addEndCapAxialExtension(rings.get(0), centers[0], centers[1], meanRadii[0] * 0.45f, dx, dy, dz);
            addEndCapAxialExtension(rings.get(numRings - 1), centers[numRings - 1], centers[numRings - 2],
                    meanRadii[numRings - 1] * 0.45f, dx, dy, dz);
        }

        return new WireMesh(vx, vy, vz, dx, dy, dz, obj.quads);
    }

    private static void addEndCapAxialExtension(List<Integer> capRing, float[] capCenter, float[] neighborCenter,
                                                float extent, float[] dx, float[] dy, float[] dz) {
        float tx = capCenter[0] - neighborCenter[0];
        float ty = capCenter[1] - neighborCenter[1];
        float tz = capCenter[2] - neighborCenter[2];
        float len = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (len < 1.0e-5f) {
            return;
        }
        float scale = extent / len;
        tx *= scale;
        ty *= scale;
        tz *= scale;
        for (int idx : capRing) {
            dx[idx] += tx;
            dy[idx] += ty;
            dz[idx] += tz;
        }
    }

    private static ShellMesh loadShellMesh(ResourceLocation loc) {
        ParsedObj obj = parseObj(loc);
        if (obj == null || obj.verts.isEmpty()) {
            return null;
        }
        float mx = 0, my = 0, mz = 0;
        for (float[] v : obj.verts) {
            mx += v[0]; my += v[1]; mz += v[2];
        }
        float inv = 1.0f / obj.verts.size();
        mx *= inv; my *= inv; mz *= inv;

        float[] vx = new float[obj.verts.size()];
        float[] vy = new float[obj.verts.size()];
        float[] vz = new float[obj.verts.size()];
        for (int i = 0; i < obj.verts.size(); i++) {
            float[] v = obj.verts.get(i);
            vx[i] = v[0]; vy[i] = v[1]; vz[i] = v[2];
        }
        return new ShellMesh(mx, my, mz, vx, vy, vz, obj.quads);
    }

    private static ParsedObj parseObj(ResourceLocation loc) {
        Optional<Resource> res = Minecraft.getInstance().getResourceManager().getResource(loc);
        if (res.isEmpty()) {
            return null;
        }
        List<float[]> verts = new ArrayList<>();
        List<int[]> quads = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(res.get().open(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("v ")) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length >= 4) {
                        verts.add(new float[]{Float.parseFloat(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3])});
                    }
                } else if (line.startsWith("f ")) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length == 5) {
                        quads.add(new int[]{
                                parseIdx(p[1]), parseIdx(p[2]), parseIdx(p[3]), parseIdx(p[4])
                        });
                    } else if (p.length == 4) {
                        int i0 = parseIdx(p[1]), i1 = parseIdx(p[2]), i2 = parseIdx(p[3]);
                        quads.add(new int[]{i0, i1, i2, i2});
                    }
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return new ParsedObj(verts, quads);
    }

    private static int parseIdx(String token) {
        int slash = token.indexOf('/');
        String num = (slash >= 0) ? token.substring(0, slash) : token;
        return Integer.parseInt(num) - 1;
    }

    @Override
    public int getViewDistance() {
        return RENDER_VIEW_DISTANCE;
    }

    @Override
    public AABB getRenderBoundingBox(SocketBlockEntity be) {
        return new AABB(be.getBlockPos()).inflate(1.5);
    }

    private static final class ThermalState {
        float heat;
        long lastNanos;

        ThermalState(float heat, long lastNanos) {
            this.heat = heat;
            this.lastNanos = lastNanos;
        }
    }

    private record ParsedObj(List<float[]> verts, List<int[]> quads) {
    }

    /**
     * Exact filament wire mesh supporting clean radial thickness inflation along the 3D wire centerline.
     */
    private record WireMesh(float[] vx, float[] vy, float[] vz,
                            float[] dx, float[] dy, float[] dz,
                            List<int[]> quads) {
        void emitInflated(Matrix4f mat, VertexConsumer consumer, float thicknessScale, int r, int g, int b, int a) {
            float expand = thicknessScale - 1.0f;
            for (int[] q : quads) {
                for (int k = 0; k < 4; k++) {
                    int i = q[k];
                    float x = vx[i] + dx[i] * expand;
                    float y = vy[i] + dy[i] * expand;
                    float z = vz[i] + dz[i] * expand;
                    consumer.addVertex(mat, x, y, z).setColor(r, g, b, a);
                }
            }
        }
    }

    /**
     * Exact glass shell mesh supporting slight centroid scaling for warm inner-scattered glass illumination.
     */
    private record ShellMesh(float mx, float my, float mz,
                             float[] vx, float[] vy, float[] vz,
                             List<int[]> quads) {
        void emitScaled(Matrix4f mat, VertexConsumer consumer, float scale, int r, int g, int b, int a) {
            for (int[] q : quads) {
                for (int k = 0; k < 4; k++) {
                    int i = q[k];
                    float x = mx + (vx[i] - mx) * scale;
                    float y = my + (vy[i] - my) * scale;
                    float z = mz + (vz[i] - mz) * scale;
                    consumer.addVertex(mat, x, y, z).setColor(r, g, b, a);
                }
            }
        }
    }

    /**
     * Custom RenderTypes exposing protected RenderStateShard constants for unshaded emissive cores,
     * additive shape-hugging glow sheaths, and distant-only pinpoint radiance billboards.
     */
    private static final class LampRenderTypes extends RenderType {
        private LampRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                                boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
            super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
        }

        private static RenderType createUnshadedSolid(String name) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.POSITION_COLOR,
                    VertexFormat.Mode.QUADS,
                    256,
                    false,
                    true,
                    CompositeState.builder()
                            .setShaderState(new ShaderStateShard(GameRenderer::getPositionColorShader))
                            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_DEPTH_WRITE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createUnshadedAdditive(String name) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.POSITION_COLOR,
                    VertexFormat.Mode.QUADS,
                    512,
                    false,
                    true,
                    CompositeState.builder()
                            .setShaderState(new ShaderStateShard(GameRenderer::getPositionColorShader))
                            .setTransparencyState(LIGHTNING_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_WRITE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createDistantRadiance(String name, ResourceLocation texture) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.POSITION_TEX_COLOR,
                    VertexFormat.Mode.QUADS,
                    256,
                    false,
                    true,
                    CompositeState.builder()
                            .setShaderState(new ShaderStateShard(GameRenderer::getPositionTexColorShader))
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(LIGHTNING_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_WRITE)
                            .createCompositeState(false)
            );
        }
    }
}
