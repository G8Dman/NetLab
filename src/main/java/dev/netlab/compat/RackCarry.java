package dev.netlab.compat;

import dev.netlab.DeviceBlock;
import dev.netlab.DeviceEntity;
import dev.netlab.api.RackDevices;
import net.minecraft.server.level.ServerPlayer;

/** Carry On may move the whole physical rack, never endpoints of live cables. */
public final class RackCarry {
    private RackCarry() {}
    public static String fingerprint(DeviceEntity host){
        String value=signature(host.bayDevice(0))+":"+signature(host.bayDevice(1));
        if(host.bayDevice(2)!=null)value+=":"+signature(host.bayDevice(2));
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }

    private static String signature(dev.netlab.core.Device device){
        return device==null?"empty":device.identity+":"+dev.netlab.core.Hardware.ensure(device).modules;
    }

    public static boolean rack(DeviceEntity host) {
        return host.getBlockState().getBlock() instanceof DeviceBlock block && block.rack;
    }
    public static boolean connected(DeviceEntity host) {
        return !host.links.isEmpty() || !host.powerLinks.isEmpty();
    }
    public static String refusal(ServerPlayer player, DeviceEntity host) {
        if (!rack(host)) return null;
        if (connected(host)) return "Сначала отключи от шкафа все сетевые, консольные и силовые кабели.";
        for (int bay=0; bay<host.bayCount(); bay++) {
            var device=host.bayDevice(bay);
            if (device!=null && !device.kind.equals("rack") && !RackDevices.allowed(player,host,bay))
                return "Нет доступа к одному из устройств шкафа.";
        }
        return null;
    }
}
