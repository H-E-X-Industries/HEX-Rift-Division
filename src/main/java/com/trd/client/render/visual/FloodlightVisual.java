package com.trd.client.render.visual;

import com.trd.block.basic.industrial.lighting.FloodlightBlock;
import com.trd.block.entity.industrial.lighting.FloodlightBlockEntity;
import com.trd.client.render.flywheel.ModModels;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.model.Models;
import dev.engine_room.flywheel.lib.visual.AbstractBlockEntityVisual;
import dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.function.Consumer;

/**
 * Flywheel 1.0 instanced visual for the industrial Floodlight's rotating rigid assemblies:
 * yoke (yaw), drum housing (pitch), unlit reflector lens, and fullbright lit reflector lens.
 *
 * The stationary mounting base ({@code floodlight_base}) remains static chunk-baked via
 * {@code blockstates/floodlight.json}, while the electric arc and GLSL volumetric beam remain
 * in {@link com.trd.client.render.ber.FloodlightBlockEntityRenderer} ({@code skipVanillaRender = false}).
 * Splitting the drum into housing + unlit/lit lens guarantees crisp {@link LightTexture#FULL_BRIGHT}
 * emission on the lit lens in dark caves and underwater across every Flywheel backend with zero
 * Z-fighting and zero per-frame heap allocations.
 */
public class FloodlightVisual extends AbstractBlockEntityVisual<FloodlightBlockEntity> implements SimpleDynamicVisual {

    private final TransformedInstance yoke;
    private final TransformedInstance drumHousing;
    private final TransformedInstance drumLensUnlit;
    private final TransformedInstance drumLensLit;

    private final float localX;
    private final float localY;
    private final float localZ;

    // Pre-allocated scratch quaternion (zero per-frame heap allocations)
    private final Quaternionf scratchMountQuat = new Quaternionf();

    // Cached last-uploaded state so stationary floodlights skip matrix updates & GPU uploads
    private boolean initialized = false;
    private float lastYaw = Float.NaN;
    private float lastPitch = Float.NaN;
    private boolean lastLit = false;
    private Direction lastMountFace = Direction.UP;

    public FloodlightVisual(VisualizationContext ctx, FloodlightBlockEntity blockEntity, float partialTick) {
        super(ctx, blockEntity, partialTick);

        Vec3i origin = ctx.renderOrigin();
        this.localX = pos.getX() - origin.getX();
        this.localY = pos.getY() - origin.getY();
        this.localZ = pos.getZ() - origin.getZ();

        this.yoke = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModModels.FLOODLIGHT_YOKE))
                .createInstance();
        this.drumHousing = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModModels.FLOODLIGHT_DRUM_HOUSING))
                .createInstance();
        this.drumLensUnlit = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModModels.FLOODLIGHT_DRUM_LENS))
                .createInstance();
        this.drumLensLit = instancerProvider()
                .instancer(InstanceTypes.TRANSFORMED, Models.partial(ModModels.FLOODLIGHT_DRUM_LENS_LIT))
                .createInstance();

        updateTransforms(partialTick);
        updateLight(partialTick);
    }

    @Override
    public void beginFrame(Context ctx) {
        updateTransforms(ctx.partialTick());
    }

    private void updateTransforms(float partialTick) {
        BlockState state = blockEntity.getBlockState();
        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;
        boolean isLit = state.hasProperty(FloodlightBlock.LIT) && state.getValue(FloodlightBlock.LIT);

        float renderYaw = Mth.rotLerp(partialTick, blockEntity.prevYaw, blockEntity.yaw);
        float renderPitch = Mth.lerp(partialTick, blockEntity.prevPitch, blockEntity.pitch);

        if (initialized
                && renderYaw == lastYaw
                && renderPitch == lastPitch
                && isLit == lastLit
                && mountFace == lastMountFace) {
            return;
        }

        boolean litChanged = !initialized || (isLit != lastLit);

        initialized = true;
        lastYaw = renderYaw;
        lastPitch = renderPitch;
        lastLit = isLit;
        lastMountFace = mountFace;

        float yawRad = (float) Math.toRadians(180.0f - renderYaw);
        float pitchRad = (float) Math.toRadians(renderPitch);

        if (mountFace != Direction.UP) {
            FloodlightBlockEntity.composeMountQuaternion(mountFace, scratchMountQuat);
        }

        // 1. Yoke (6-face mount basis + yaw around block vertical axis)
        applyYokeTransform(yoke, mountFace, yawRad);
        yoke.setChanged();

        // 2. Drum housing (always visible, inherits yoke + pitch around trunnion axis)
        applyDrumTransform(drumHousing, mountFace, yawRad, pitchRad);
        drumHousing.setChanged();

        // 3. Reflector lens (swap cleanly between world-lit unlit lens and FULL_BRIGHT lit lens)
        if (isLit) {
            drumLensUnlit.setZeroTransform();
            drumLensUnlit.setChanged();

            applyDrumTransform(drumLensLit, mountFace, yawRad, pitchRad);
            drumLensLit.light(LightTexture.FULL_BRIGHT);
            drumLensLit.setChanged();
        } else {
            drumLensLit.setZeroTransform();
            drumLensLit.setChanged();

            applyDrumTransform(drumLensUnlit, mountFace, yawRad, pitchRad);
            drumLensUnlit.setChanged();
        }

        if (litChanged) {
            relight(pos, yoke, drumHousing, drumLensUnlit);
        }
    }

    private void applyYokeTransform(TransformedInstance inst, Direction mountFace, float yawRad) {
        inst.setIdentityTransform()
                .translate(localX, localY, localZ);

        if (mountFace != Direction.UP) {
            inst.translate(0.5f, 0.5f, 0.5f)
                    .rotate(scratchMountQuat)
                    .translate(-0.5f, -0.5f, -0.5f);
        }

        inst.translate(0.5f, 0.0f, 0.5f)
                .rotateY(yawRad)
                .translate(-0.5f, 0.0f, -0.5f);
    }

    private void applyDrumTransform(TransformedInstance inst, Direction mountFace, float yawRad, float pitchRad) {
        applyYokeTransform(inst, mountFace, yawRad);
        final float pivotY = FloodlightBlockEntity.DRUM_PIVOT_Y;
        inst.translate(0.5f, pivotY, 0.5f)
                .rotateX(pitchRad)
                .translate(-0.5f, -pivotY, -0.5f);
    }

    @Override
    public void updateLight(float partialTick) {
        relight(pos, yoke, drumHousing, drumLensUnlit);
        drumLensLit.light(LightTexture.FULL_BRIGHT);
        drumLensLit.setChanged();
    }

    @Override
    protected void _delete() {
        yoke.delete();
        drumHousing.delete();
        drumLensUnlit.delete();
        drumLensLit.delete();
    }

    @Override
    public void collectCrumblingInstances(Consumer<@Nullable Instance> consumer) {
        consumer.accept(yoke);
        consumer.accept(drumHousing);
        consumer.accept(drumLensUnlit);
        consumer.accept(drumLensLit);
    }
}
