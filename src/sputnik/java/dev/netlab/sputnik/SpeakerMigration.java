package dev.netlab.sputnik;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import dev.netlab.StoredJson;
import dev.netlab.core.Device;
import dev.netlab.core.Hardware;
import dev.netlab.sputnik.core.SputnikHardware;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.event.level.ChunkDataEvent;

/** Converts the older Media speaker before vanilla instantiates its block entity. */
public final class SpeakerMigration {
    static final ResourceLocation OLD_BLOCK=ResourceLocation.parse("netlabmedia:speaker");
    static final ResourceLocation SPEAKER_BLOCK=ResourceLocation.parse("netlabsputnik:speaker");
    private static final Gson JSON=new Gson();

    public static boolean device(Device device){
        if(!"media_speaker".equals(device.kind))return false;
        device.normalize();
        var old=JsonParser.parseString(device.extensions.getOrDefault("netlabmedia","{}")).getAsJsonObject();
        var settings=SputnikState.initial(device);
        if(old.has("owner"))settings.owner=old.get("owner").getAsString();
        if(old.has("enabled"))settings.enabled=old.get("enabled").getAsBoolean();
        if(old.has("volume"))settings.volume=Math.clamp(old.get("volume").getAsDouble(),0,1);
        device.kind=SputnikHardware.SPEAKER;
        if("MediaSpeaker".equals(device.hostname))device.hostname="Speaker";
        Hardware.ensure(device).profile="Sputnik Speaker";
        device.extensions.remove("netlabmedia");
        settings.save(device);
        return true;
    }

    public static boolean blockEntity(CompoundTag tag){
        if(!tag.getString("id").equals("netlabmedia:media_device"))return false;
        String json=StoredJson.get(tag,"device");
        if(!json.contains("\"media_speaker\""))return false;
        Device old=JSON.fromJson(json,Device.class);
        if(old==null||!device(old))return false;
        StoredJson.put(tag,"device",JSON.toJson(old));
        tag.putString("id","netlabsputnik:sputnik_device");
        return true;
    }

    static void chunk(ChunkDataEvent.Load event){
        boolean changed=false;
        for(var value:event.getData().getList("block_entities",Tag.TAG_COMPOUND))
            changed|=blockEntity((CompoundTag)value);
        if(changed)event.getChunk().setUnsaved(true);
    }

    private SpeakerMigration(){}
}
