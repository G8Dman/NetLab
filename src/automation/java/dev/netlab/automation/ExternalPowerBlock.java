package dev.netlab.automation;

import dev.netlab.DeviceBlock;
import dev.netlab.PowerGeometry;
import dev.netlab.core.DeviceKinds;
import dev.netlab.core.Hardware;
import dev.netlab.core.PortLayout;
import dev.netlab.core.PowerModel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;
import java.util.Map;

public final class ExternalPowerBlock extends DeviceBlock {
    static final String KIND = "external_power_supply";

    static {
        DeviceKinds.EXTRA.put(KIND, new DeviceKinds.Features(false, false, false, 1, false));
        PortLayout.PROFILES.put(KIND, device -> new PortLayout.Profile("", .003, .5, .23, .21, List.of(), Map.of()));
    }

    public ExternalPowerBlock(Properties properties) {
        super(properties, KIND, false);
    }

    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ExternalPowerEntity(pos, state);
    }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.block();
    }

    @Override public PowerGeometry.Jack powerInputJack(BlockState state) {
        return new PowerGeometry.Jack(PowerGeometry.BOARD_IN, .5, .46, 1.002, .16, false);
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                                          Player player, BlockHitResult hit) {
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof ExternalPowerEntity host) {
            var message = Hardware.powered(host.device)
                    ? Component.translatable("netlabautomation.external_power_supply.active", PowerModel.PSU_RATE)
                    : Component.translatable("netlabautomation.external_power_supply.unpowered");
            player.displayClientMessage(message, true);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
