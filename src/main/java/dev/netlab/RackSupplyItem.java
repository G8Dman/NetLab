package dev.netlab;

import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.BlockHitResult;

public final class RackSupplyItem extends Item {
    public RackSupplyItem(Properties properties) { super(properties); }

    @Override public InteractionResult useOn(UseOnContext context) {
        var player = context.getPlayer();
        var level = context.getLevel();
        var pos = context.getClickedPos();
        if (player == null || !(level.getBlockEntity(pos) instanceof DeviceEntity host)
                || !(host.getBlockState().getBlock() instanceof DeviceBlock block) || !block.rack) return InteractionResult.PASS;
        if (!level.isClientSide && player.mayBuild()) {
            var hit = new BlockHitResult(context.getClickLocation(), context.getClickedFace(), pos, false);
            if (CableGeometry.rackBay(host, hit, player) >= 0) {
                player.displayClientMessage(Component.literal("Наведи на метку внизу шкафа, чтобы установить блок питания."), true);
            } else if (host.rackSupply) {
                player.displayClientMessage(Component.literal(PowerSystem.supplyStatus(host)), true);
            } else {
                host.rackSupply = true;
                host.rackSupplyId = UUID.randomUUID().toString();
                host.changed();
                if (!player.isCreative()) context.getItemInHand().shrink(1);
                player.displayClientMessage(Component.literal("Блок питания установлен. Подключи задний IN к энергошкафу, OUT — к устройствам."), true);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
