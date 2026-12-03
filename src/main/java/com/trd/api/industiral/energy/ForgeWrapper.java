package com.trd.api.industiral.energy;


import net.neoforged.neoforge.energy.IEnergyStorage;
import com.trd.block.entity.industrial.energy.ConverterBlockEntity;

public class ForgeWrapper implements IEnergyStorage {

    private final ConverterBlockEntity tile;

    public ForgeWrapper(ConverterBlockEntity tile) {
        this.tile = tile;
    }

    @Override
    public int receiveEnergy(int maxReceive, boolean simulate) {
        if (maxReceive <= 0) return 0;
        // Просто заливаем в буфер тайла
        long space = Math.max(0L, tile.getMaxEnergyStored() - tile.getEnergyStored());
        long amount = Math.min(maxReceive, space);
        if (!simulate && amount > 0) {
            tile.setEnergyStored(tile.getEnergyStored() + amount);
        }
        return (int) Math.min(amount, Integer.MAX_VALUE);
    }

    @Override
    public int extractEnergy(int maxExtract, boolean simulate) {
        if (maxExtract <= 0) return 0;
        // Просто забираем из буфера тайла
        long amount = Math.min(maxExtract, Math.max(0L, tile.getEnergyStored()));
        if (!simulate && amount > 0) {
            tile.setEnergyStored(tile.getEnergyStored() - amount);
        }
        return (int) Math.min(amount, Integer.MAX_VALUE);
    }

    @Override
    public int getEnergyStored() {
        return (int) Math.min(tile.getEnergyStored(), Integer.MAX_VALUE);
    }

    @Override
    public int getMaxEnergyStored() {
        return (int) Math.min(tile.getMaxEnergyStored(), Integer.MAX_VALUE);
    }

    @Override
    public boolean canExtract() { return true; }

    @Override
    public boolean canReceive() { return true; }
}
