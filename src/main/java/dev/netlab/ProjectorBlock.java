package dev.netlab;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class ProjectorBlock extends DeviceBlock {
    private static final VoxelShape SHAPE=box(1,0,1,15,9,15);

    public ProjectorBlock(Properties properties){
        super(properties,"projector",false);
    }

    @Override protected VoxelShape getShape(BlockState state,BlockGetter level,BlockPos pos,CollisionContext collision){return SHAPE;}
    @Override public BlockEntity newBlockEntity(BlockPos pos,BlockState state){return new ProjectorEntity(pos,state);}

    @Override public SocketMount socketMount(BlockState state,boolean power){
        return new SocketMount(2,net.minecraft.world.phys.Vec3.ZERO);
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext placement){
        return defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING,placement.getHorizontalDirection());
    }

    @Override public void setPlacedBy(Level level,BlockPos pos,BlockState state,LivingEntity who,ItemStack item){
        if(!level.isClientSide&&who!=null&&level.getBlockEntity(pos) instanceof ProjectorEntity projector)projector.owner(who.getUUID());
    }

    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit){
        if(player instanceof ServerPlayer server&&level.getBlockEntity(pos) instanceof ProjectorEntity projector){
            if(projector.canEdit(server))ProjectorPackets.status(server,projector,true,"");
            else server.displayClientMessage(net.minecraft.network.chat.Component.literal("Настройки доступны владельцу проектора"),true);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
