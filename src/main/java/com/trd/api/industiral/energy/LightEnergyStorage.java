package com.trd.api.industiral.energy;

import net.neoforged.neoforge.energy.IEnergyStorage;

/**
 * NeoForge {@link IEnergyStorage} adapter for lighting appliances implementing {@link IEnergyReceiver}.
 * Enables seamless compatibility between TRD light fixtures/floodlights and external Forge/NeoForge energy sources.
 */
public class LightEnergyStorage implements IEnergyStorage {

    private final IEnergyReceiver receiver;

    public LightEnergyStorage(IEnergyReceiver receiver) {
        this.receiver = receiver;
    }

    @Override
    public int receiveEnergy(int maxReceive, boolean simulate) {
        if (maxReceive <= 0) {
            return 0;
        }
        long received = receiver.receiveEnergy(maxReceive, simulate);
        return (int) Math.max(0L, Math.min(received, Integer.MAX_VALUE));
    }

    @Override
    public int extractEnergy(int maxExtract, boolean simulate) {
        return 0;
    }

    @Override
    public int getEnergyStored() {
        return (int) Math.min(receiver.getEnergyStored(), Integer.MAX_VALUE);
    }

    @Override
    public int getMaxEnergyStored() {
        return (int) Math.min(receiver.getMaxEnergyStored(), Integer.MAX_VALUE);
    }

    @Override
    public boolean canExtract() {
        return false;
    }

    @Override
    public boolean canReceive() {
        return receiver.canReceive();
    }
}
