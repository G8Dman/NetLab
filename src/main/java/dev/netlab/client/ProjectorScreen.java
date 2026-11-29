package dev.netlab.client;

import dev.netlab.ProjectorPackets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

public final class ProjectorScreen extends Screen {
    private final BlockPos pos;
    private ProjectorPackets.Settings settings;
    private EditBox source,distance,imageWidth,imageHeight;
    private Button apply;
    private String message="";
    private int left,top,w;

    private ProjectorScreen(BlockPos pos,ProjectorPackets.Settings settings){
        super(Component.literal("Проектор NetLab"));this.pos=pos;this.settings=settings;
    }

    public static void receive(ProjectorPackets.Status packet){
        var game=Minecraft.getInstance();
        var settings=ProjectorPackets.JSON.fromJson(packet.json(),ProjectorPackets.Settings.class);
        if(game.screen instanceof ProjectorScreen screen&&screen.pos.equals(packet.pos())){
            screen.message=settings.status();screen.settings=settings;
            if(screen.apply!=null)screen.apply.active=!settings.loading();
        }else if(packet.open())game.setScreen(new ProjectorScreen(packet.pos(),settings));
    }

    @Override protected void init(){
        w=Math.min(470,width-20);left=(width-w)/2;top=(height-174)/2;
        source=field(left+8,top+48,w-16,1024,settings.source(),"Имя файла или ссылка");
        source.setHint(Component.literal("photo.png или https://…"));
        var size=settings.size();int col=(w-24)/3;
        distance=field(left+8,top+98,col,12,Float.toString(size.distance()),"Расстояние");
        distance.setTooltip(Tooltip.create(Component.literal("В блоках от передней грани клетки проектора")));
        imageWidth=field(left+12+col,top+98,col,12,Float.toString(size.width()),"Ширина");
        imageHeight=field(left+16+col*2,top+98,w-24-2*col,12,Float.toString(size.height()),"Высота");
        apply=addRenderableWidget(Button.builder(Component.literal("Применить"),b->submit()).bounds(left+8,top+128,90,20).build());
        apply.active=!settings.loading();
        addRenderableWidget(Button.builder(Component.literal("Закрыть"),b->onClose()).bounds(left+w-88,top+128,80,20).build());
    }

    private EditBox field(int x,int y,int w,int limit,String value,String label){
        var box=new EditBox(font,x,y,w,20,Component.literal(label));
        box.setMaxLength(limit);box.setValue(value);return addRenderableWidget(box);
    }

    private void submit(){
        try{
            float d=number(distance),w=number(imageWidth),h=number(imageHeight);
            new dev.netlab.ProjectorEntity.Size(d,w,h);
            PacketDistributor.sendToServer(new ProjectorPackets.Change(pos,source.getValue(),d,w,h));
        }catch(IllegalArgumentException error){
            message=error instanceof NumberFormatException?"Укажи размеры и расстояние числами":error.getMessage();
        }
    }

    private static float number(EditBox field){return Float.parseFloat(field.getValue().strip().replace(',','.'));}

    @Override public void render(GuiGraphics g,int x,int y,float delta){
        g.fill(0,0,width,height,0xff0c1821);
        g.fill(left,top,left+w,top+174,0xff152834);
        g.fill(left,top,left+w,top+22,0xff1d3946);
        g.drawString(font,title,left+8,top+7,0xffedf6fa);
        g.drawWordWrap(font,Component.literal("PNG/JPEG из netlab/projector или прямая ссылка"),left+8,top+27,w-16,0xffa1c6d7);
        g.drawString(font,"Расстояние",distance.getX(),top+84,0xffb2ceda);
        g.drawString(font,"Ширина",imageWidth.getX(),top+84,0xffb2ceda);
        g.drawString(font,"Высота",imageHeight.getX(),top+84,0xffb2ceda);
        if(!message.isBlank())g.drawWordWrap(font,Component.literal(message),left+8,top+154,w-16,0xffbfe5f2);
        super.render(g,x,y,delta);
    }

    @Override public void renderBackground(GuiGraphics g,int x,int y,float delta){}
    @Override public boolean isPauseScreen(){return false;}
}
