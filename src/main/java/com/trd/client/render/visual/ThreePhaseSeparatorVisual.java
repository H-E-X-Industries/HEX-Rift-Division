package com.trd.client.render.visual;

import com.trd.client.render.flywheel.ModModels;
import com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlock;
import com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.model.Models;
import dev.engine_room.flywheel.lib.visual.AbstractBlockEntityVisual;
import dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

public class ThreePhaseSeparatorVisual extends AbstractBlockEntityVisual<ThreePhaseSeparatorBlockEntity> implements SimpleDynamicVisual {

    private final TransformedInstance model;
    private final Direction facing;

    private final float localX;
    private final float localY;
    private final float localZ;

    public ThreePhaseSeparatorVisual(VisualizationContext ctx, ThreePhaseSeparatorBlockEntity blockEntity, float partialTick) {
        super(ctx, blockEntity, partialTick);

        if (blockState.hasProperty(ThreePhaseSeparatorBlock.FACING)) {
            this.facing = blockState.getValue(ThreePhaseSeparatorBlock.FACING);
        } else {
            this.facing = Direction.NORTH;
        }

        Vec3i origin = ctx.renderOrigin();
        this.localX = pos.getX() - origin.getX();
        this.localY = pos.getY() - origin.getY();
        this.localZ = pos.getZ() - origin.getZ();

        this.model = instancerProvider().instancer(
                InstanceTypes.TRANSFORMED,
                Models.partial(ModModels.THREE_PHASE_SEPARATOR)
        ).createInstance();

        setupTransform();
        updateLight(partialTick);
    }

    private void setupTransform() {
        model.setIdentityTransform()
                .translate(localX, localY, localZ)
                .translate(0.5f, 0.0f, 0.5f);

        if (facing == Direction.SOUTH) {
            model.rotateY((float) Math.toRadians(180));
        } else if (facing == Direction.WEST) {
            model.rotateY((float) Math.toRadians(90));
        } else if (facing == Direction.EAST) {
            model.rotateY((float) Math.toRadians(270));
        }

        // Точное совмещение всех 4 патрубков 3separator.obj с центрами труб (0.00 px по Y/Z и 0.00 px по каркасу X)
        model.translate(-0.0525f, 0.0f, -0.0026f);

        // 3separator.obj центрирована в (0, 0..3, 0) и вытянута по оси Z (-3.5..+3.5).
        // Поворот на +90° совмещает длинную ось с X (-3..+3) и все 4 патрубка с портами структуры.
        model.rotateY((float) Math.toRadians(90));

        model.setChanged();
    }

    @Override
    public void beginFrame(Context ctx) {
    }

    @Override
    public void updateLight(float partialTick) {
        relight(pos, model);
    }

    @Override
    protected void _delete() {
        model.delete();
    }

    @Override
    public void collectCrumblingInstances(Consumer<@Nullable Instance> consumer) {
        consumer.accept(model);
    }
}
