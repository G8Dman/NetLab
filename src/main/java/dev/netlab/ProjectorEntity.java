package dev.netlab;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

public final class ProjectorEntity extends DeviceEntity {
    public record Size(float distance,float width,float height){
        public Size{
            if(!Float.isFinite(distance)||distance<.5f||distance>48||!Float.isFinite(width)||width<.25f||width>16
                    ||!Float.isFinite(height)||height<.25f||height>16)
                throw new IllegalArgumentException("Расстояние 0,5–48, ширина и высота 0,25–16 блоков");
        }
    }

    private Size size=new Size(5,6,3.375f);
    private String source="",image="";
    private UUID owner;
    private long revision;
    private boolean loading;

    public ProjectorEntity(BlockPos pos,BlockState state){super(NetLab.PROJECTOR_ENTITY.get(),pos,state);}
    public Size size(){return size;}
    public Vec3 localProjectionCenter(){
        var facing=getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING);
        return new Vec3(.5,.42,.5).relative(facing,.5+size.distance());
    }
    public String source(){return source;}
    public String image(){return image;}
    boolean loading(){return loading;}
    long begin(){loading=true;return ++revision;}
    boolean complete(long operation){if(operation!=revision)return false;loading=false;return true;}

    void owner(UUID id){owner=id;setChanged();}
    boolean canEdit(ServerPlayer player){return player.mayBuild()&&(owner==null||owner.equals(player.getUUID())||player.hasPermissions(2));}

    void apply(String source,String image,Size size){
        loading=false;revision++;
        this.source=source;this.image=image;this.size=size;
        setChanged();
        if(level!=null)level.sendBlockUpdated(worldPosition,getBlockState(),getBlockState(),3);
    }

    private void writeDisplay(CompoundTag tag){
        tag.putString("image",image);tag.putFloat("distance",size.distance());tag.putFloat("width",size.width());tag.putFloat("height",size.height());
    }

    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider registries){
        super.saveAdditional(tag,registries);writeDisplay(tag);
        tag.putString("source",source);
        if(owner!=null)tag.putUUID("owner",owner);
    }

    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider registries){
        super.loadAdditional(tag,registries);
        String digest=tag.getString("image");image=ProjectorImages.validDigest(digest)?digest:"";
        source=tag.getString("source");owner=tag.hasUUID("owner")?tag.getUUID("owner"):null;
        try{size=new Size(tag.getFloat("distance"),tag.getFloat("width"),tag.getFloat("height"));}
        catch(IllegalArgumentException ignored){size=new Size(5,6,3.375f);}
    }

    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries){
        var tag=super.getUpdateTag(registries);tag.remove("source");tag.remove("owner");return tag;
    }
    @Override public ClientboundBlockEntityDataPacket getUpdatePacket(){return ClientboundBlockEntityDataPacket.create(this);}
}
