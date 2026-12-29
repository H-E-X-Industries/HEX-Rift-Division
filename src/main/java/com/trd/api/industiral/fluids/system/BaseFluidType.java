package com.trd.api.industiral.fluids.system;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidType;

import java.util.function.Consumer;

public class BaseFluidType extends FluidType {
    private final ResourceLocation stillTexture;
    private final ResourceLocation flowingTexture;
    private final ResourceLocation guiTexture;
    private final int tintColor;
    private final int displayTemperature; // °C
    private final int corrosivity;
    private final int pressure; // bar

    public BaseFluidType(Properties properties, ResourceLocation stillTexture, ResourceLocation flowingTexture,
                         ResourceLocation guiTexture, int tintColor, int displayTemperature, int corrosivity) {
        this(properties, stillTexture, flowingTexture, guiTexture, tintColor, displayTemperature, corrosivity, 0);
    }

    public BaseFluidType(Properties properties, ResourceLocation stillTexture, ResourceLocation flowingTexture,
                         ResourceLocation guiTexture, int tintColor, int displayTemperature, int corrosivity, int pressure) {
        super(properties);
        this.stillTexture = stillTexture;
        this.flowingTexture = flowingTexture;
        this.guiTexture = guiTexture;
        this.tintColor = tintColor;
        this.displayTemperature = displayTemperature;
        this.corrosivity = corrosivity;
        this.pressure = Math.max(0, pressure);
    }

    @Override
    public void initializeClient(Consumer<IClientFluidTypeExtensions> consumer) {
        consumer.accept(new IClientFluidTypeExtensions() {
            @Override public ResourceLocation getStillTexture() { return stillTexture; }
            @Override public ResourceLocation getFlowingTexture() { return flowingTexture; }
            @Override public int getTintColor() { return tintColor; }
            public ResourceLocation getRenderOverlayTexture(net.minecraft.world.entity.Entity viewer) { return null; }
        });
    }

    public int getDisplayTemperature() { return displayTemperature; }
    public int getCorrosivity() { return corrosivity; }
    public int getPressure() { return pressure; }
    public ResourceLocation getGuiTexture() { return guiTexture; }
    public int getTintColor() { return tintColor; }
    public ResourceLocation getStillTexture() { return stillTexture; }
    public ResourceLocation getFlowingTexture() { return flowingTexture; }
}