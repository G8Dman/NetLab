package dev.netlab.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.netlab.NetLab;
import dev.netlab.ProjectorEntity;
import dev.netlab.ProjectorImages;
import dev.netlab.ProjectorPackets;
import dev.netlab.ProjectorHdmi;
import dev.netlab.core.ProjectionFrame;
import net.minecraft.core.BlockPos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ProjectorRenderer implements BlockEntityRenderer<ProjectorEntity> {
    private record ProjectionTexture(ResourceLocation id,RenderType layer){}
    private static final Map<String,ProjectionTexture> TEXTURES=new LinkedHashMap<>(16,.75f,true);
    private static final Map<String,Long> REQUESTS=new LinkedHashMap<>();
    private static final int MAX_TEXTURES=8;
    private static final long HDMI_TIMEOUT=3_500_000_000L;
    private record Live(ProjectorEntity projector, ProjectionTexture display, DynamicTexture pixels, long expires) {}
    private static final Map<BlockPos,Live> LIVE=new LinkedHashMap<>(16,.75f,true);
    private final CableRenderer cables;

    public ProjectorRenderer(BlockEntityRendererProvider.Context context){cables=new CableRenderer(context);}

    @Override public void render(ProjectorEntity projector,float ticks,PoseStack pose,MultiBufferSource buffers,int light,int overlay){
        cables.render(projector,ticks,pose,buffers,light,overlay);
        var texture=staticImage(projector);
        var live=LIVE.get(projector.getBlockPos());
        if(live!=null){
            if(live.projector()==projector&&System.nanoTime()<live.expires()){
                if(live.display()!=null)draw(projector,live.display(),pose,buffers);
                return;
            }
            releaseLive(projector.getBlockPos());
        }
        if(texture!=null)draw(projector,texture,pose,buffers);
    }

    private static ProjectionTexture staticImage(ProjectorEntity projector){
        String digest=projector.image();if(digest.isEmpty())return null;
        var texture=TEXTURES.get(digest);
        if(texture==null){
            long now=System.nanoTime();
            Long until=REQUESTS.get(digest);
            if(until==null||now>=until){
                if(REQUESTS.size()>=64)REQUESTS.remove(REQUESTS.keySet().iterator().next());
                REQUESTS.put(digest,now+3_000_000_000L);
                PacketDistributor.sendToServer(new ProjectorPackets.Fetch(projector.getBlockPos(),digest));
            }
        }
        return texture;
    }

    private static void draw(ProjectorEntity projector,ProjectionTexture texture,PoseStack pose,MultiBufferSource buffers){
        var facing=projector.getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING);
        var size=projector.size();
        Vec3 center=projector.localProjectionCenter();
        Vec3 right=Vec3.atLowerCornerOf(facing.getClockWise().getNormal()).scale(size.width()/2.0);
        Vec3 down=new Vec3(0,-size.height()/2.0,0);
        var out=buffers.getBuffer(texture.layer());
        var matrix=pose.last();
        vertex(out,matrix,center.subtract(right).add(down),0,1);
        vertex(out,matrix,center.add(right).add(down),1,1);
        vertex(out,matrix,center.add(right).subtract(down),1,0);
        vertex(out,matrix,center.subtract(right).subtract(down),0,0);
    }

    private static void vertex(VertexConsumer out,PoseStack.Pose pose,Vec3 p,float u,float v){
        out.addVertex(pose.pose(),(float)p.x,(float)p.y,(float)p.z).setColor(255,255,255,255)
                .setUv(u,v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(0xf000f0).setNormal(pose,0,0,1);
    }

    private static RenderType projectionLayer(ResourceLocation id){
        // Bias rasterized depth so a projection on a wall can stay exactly on its face.
        var state=RenderType.CompositeState.builder()
                .setShaderState(RenderStateShard.RENDERTYPE_ENTITY_TRANSLUCENT_SHADER)
                .setTextureState(new RenderStateShard.TextureStateShard(id,false,false))
                .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                .setCullState(RenderStateShard.NO_CULL)
                .setLightmapState(RenderStateShard.LIGHTMAP)
                .setOverlayState(RenderStateShard.OVERLAY)
                .setLayeringState(RenderStateShard.POLYGON_OFFSET_LAYERING)
                .createCompositeState(true);
        return RenderType.create("netlab_projection",DefaultVertexFormat.NEW_ENTITY,VertexFormat.Mode.QUADS,1536,false,true,state);
    }

    public static void receive(ProjectorPackets.Image packet){
        var game=Minecraft.getInstance();
        if(game.level==null||!(game.level.getBlockEntity(packet.pos()) instanceof ProjectorEntity projector)
                ||!packet.digest().equals(projector.image())||TEXTURES.containsKey(packet.digest())
                ||!ProjectorImages.digest(packet.data()).equals(packet.digest()))return;
        try{
            var pixels=ProjectorImages.decode(packet.data());
            int w=pixels.getWidth(),h=pixels.getHeight();
            var image=new NativeImage(w,h,false);
            fill(image,pixels);
            var texture=new DynamicTexture(image);
            texture.setFilter(true,false);
            var id=ResourceLocation.fromNamespaceAndPath(NetLab.ID,"projector/"+packet.digest());
            var manager=game.getTextureManager();
            manager.register(id,texture);
            TEXTURES.put(packet.digest(),new ProjectionTexture(id,projectionLayer(id)));
            REQUESTS.remove(packet.digest());
            if(TEXTURES.size()>MAX_TEXTURES){
                var earliest=TEXTURES.keySet().iterator().next();manager.release(TEXTURES.remove(earliest).id());
            }
        }catch(IOException ignored){}
    }

    public static void receiveHdmi(ProjectorHdmi.View packet){
        var game=Minecraft.getInstance();
        if(game.level==null||!(game.level.getBlockEntity(packet.projector()) instanceof ProjectorEntity projector))return;
        if(packet.pixels().length==0){releaseLive(packet.projector());return;}
        long expires=System.nanoTime()+HDMI_TIMEOUT;
        if(packet.starting()){
            releaseLive(packet.projector());
            rememberLive(packet.projector(),new Live(projector,null,null,expires));
            return;
        }
        try{
            var frame=ProjectionFrame.decode(packet.pixels());
            int width=frame.getWidth(),height=frame.getHeight();
            Live current=LIVE.get(packet.projector());
            if(current!=null&&current.projector()==projector&&current.pixels()!=null){
                var pixels=current.pixels().getPixels();
                if(pixels!=null&&pixels.getWidth()==width&&pixels.getHeight()==height){
                    fill(pixels,frame);current.pixels().upload();
                    LIVE.put(packet.projector(),new Live(projector,current.display(),current.pixels(),expires));
                    return;
                }
            }
            releaseLive(packet.projector());
            var pixels=new NativeImage(width,height,false);
            fill(pixels,frame);
            var texture=new DynamicTexture(pixels);
            texture.setFilter(true,false);
            var id=ResourceLocation.fromNamespaceAndPath(NetLab.ID,"projector_live/"+Long.toUnsignedString(packet.projector().asLong()));
            game.getTextureManager().register(id,texture);
            rememberLive(packet.projector(),new Live(projector,new ProjectionTexture(id,projectionLayer(id)),texture,expires));
        }catch(IOException|RuntimeException ignored){}
    }

    private static void rememberLive(BlockPos pos,Live live){
        LIVE.put(pos,live);
        if(LIVE.size()>MAX_TEXTURES)releaseLive(LIVE.keySet().iterator().next());
    }

    private static void fill(NativeImage texture,java.awt.image.BufferedImage frame){
        int width=frame.getWidth(),height=frame.getHeight();
        int[] row=new int[width];
        for(int y=0;y<height;y++){
            frame.getRGB(0,y,width,1,row,0,width);
            for(int x=0;x<width;x++){
                int argb=row[x];
                texture.setPixelRGBA(x,y,argb&0xff00ff00|(argb&255)<<16|(argb>>>16&255));
            }
        }
    }

    private static void releaseLive(BlockPos pos){
        var previous=LIVE.remove(pos);
        if(previous!=null&&previous.display()!=null)Minecraft.getInstance().getTextureManager().release(previous.display().id());
    }

    static void reset(){
        var manager=Minecraft.getInstance().getTextureManager();
        TEXTURES.values().forEach(texture->manager.release(texture.id()));TEXTURES.clear();REQUESTS.clear();
        LIVE.values().forEach(entry->{if(entry.display()!=null)manager.release(entry.display().id());});LIVE.clear();
    }

    @Override public boolean shouldRenderOffScreen(ProjectorEntity projector){return true;}
    @Override public int getViewDistance(){return 96;}
}
