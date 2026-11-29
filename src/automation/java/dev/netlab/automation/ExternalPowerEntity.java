package dev.netlab.automation;

import dev.netlab.DeviceEntity;
import dev.netlab.PowerSystem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;

public final class ExternalPowerEntity extends DeviceEntity implements PowerSystem.Output {
    private static final Direction[] SIDES = Direction.values();

    public ExternalPowerEntity(BlockPos pos, BlockState state) {
        super(Automation.EXTERNAL_POWER_ENTITY.get(), pos, state);
        device.ports.clear();
        device.hostname = "ExternalPowerSupply";
        device.hardware.profile = "External Power Supply";
    }

    @Override public int forwardEnergy(int offered) {
        if (offered <= 0 || !(level instanceof ServerLevel server)) return 0;
        int remaining = offered;
        int first = Math.floorMod(server.getGameTime(), SIDES.length);
        for (int i = 0; i < SIDES.length && remaining > 0; i++) {
            var side = SIDES[(first + i) % SIDES.length];
            var target = worldPosition.relative(side);
            // NetLab devices already draw from the cable budget.
            if (!server.hasChunkAt(target) || server.getBlockEntity(target) instanceof DeviceEntity) continue;
            var storage = server.getCapability(Capabilities.EnergyStorage.BLOCK, target, side.getOpposite());
            if (storage != null && storage.canReceive()) {
                remaining -= Math.clamp(storage.receiveEnergy(remaining, false), 0, remaining);
            }
        }
        return offered - remaining;
    }
}
