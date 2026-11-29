package dev.netlab.client;

import dev.netlab.InspectorPackets;
import dev.netlab.PacketInspector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

public final class PacketInspectorScreen extends Screen {
    private static final int TOP=62, ROW=18;
    private final BlockPos pos;
    private final int bay;
    private final Screen parent;
    private PacketInspector.Page page;
    private PacketInspector.Frame selected;
    private PacketInspector.Payload payload;
    private Button previousBytes, nextBytes;
    private String filter="";
    private int requestedPage, bytesPage, ticks, listScroll, detailScroll, filterDelay;

    private PacketInspectorScreen(InspectorPackets.Response packet,Screen parent){
        super(Component.literal("Анализатор пакетов"));
        pos=packet.pos();bay=packet.bay();this.parent=parent;update(packet);
    }

    public static void receive(InspectorPackets.Response packet){
        var game=Minecraft.getInstance();
        if(game.screen instanceof PacketInspectorScreen screen&&screen.pos.equals(packet.pos())&&screen.bay==packet.bay())screen.update(packet);
        else if(packet.open())game.setScreen(new PacketInspectorScreen(packet,game.screen));
    }

    private void update(InspectorPackets.Response packet){
        var response=PacketInspector.JSON.fromJson(packet.json(),PacketInspector.Page.class);
        var data=response.payload();
        if(data!=null){
            if(selected!=null&&data.id()==selected.id()&&data.index()==bytesPage)payload=data;
            updateByteButtons();
            return;
        }
        if(page==null||filter.strip().equalsIgnoreCase(response.filter()))page=response;
    }

    private void send(String action){
        PacketDistributor.sendToServer(new InspectorPackets.Request(pos,bay,action,filter,requestedPage,0));
    }

    private void select(PacketInspector.Frame frame){
        selected=frame;
        detailScroll=0;
        payload=null;
        bytesPage=0;
        if(frame!=null&&frame.payloadSize()>0)requestBytes(0);
        else updateByteButtons();
    }

    private void requestBytes(int index){
        bytesPage=Math.clamp(index,0,payloadPages()-1);
        payload=null;
        updateByteButtons();
        sendBytes();
    }

    private void sendBytes(){
        PacketDistributor.sendToServer(new InspectorPackets.Request(pos,bay,"data",filter,bytesPage,selected.id()));
    }

    private int payloadPages(){
        return selected==null?1:Math.max(1,(selected.payloadSize()-1)/PacketInspector.BYTES_PER_PAGE+1);
    }

    private void updateByteButtons(){
        if(previousBytes==null||nextBytes==null)return;
        previousBytes.visible=nextBytes.visible=payloadPages()>1;
        previousBytes.active=bytesPage>0;
        nextBytes.active=bytesPage<payloadPages()-1;
    }

    @Override protected void init(){
        addButton("Старт",8,29,48,()->send("start"));
        addButton("Стоп",60,29,46,()->send("stop"));
        addButton("Очистить",110,29,62,()->{select(null);requestedPage=0;send("clear");});
        var search=new EditBox(font,180,29,Math.max(65,width-188),20,Component.literal("Протокол или RX/TX"));
        search.setMaxLength(32);
        search.setFilter(text->text.matches("[a-zA-Z0-9 /_-]*"));
        search.setValue(filter);
        search.setHint(Component.literal("Фильтр: ARP, ICMP, TCP, RX…"));
        search.setResponder(text->{filter=text;requestedPage=0;listScroll=0;filterDelay=4;});
        addRenderableWidget(search);
        addButton("<",8,height-28,24,()->movePage(-1));
        addButton(">",36,height-28,24,()->movePage(1));
        addButton("К списку",width-150,height-28,66,()->select(null));
        addButton("Назад",width-78,height-28,70,this::onClose);
        int x=split()?listWidth()+10:12;
        previousBytes=addButton("<",x,height-51,24,()->requestBytes(bytesPage-1));
        nextBytes=addButton(">",x+28,height-51,24,()->requestBytes(bytesPage+1));
        updateByteButtons();
    }

    private Button addButton(String label,int x,int y,int w,Runnable action){
        return addRenderableWidget(Button.builder(Component.literal(label),b->action.run()).bounds(x,y,w,20).build());
    }

    private void movePage(int delta){
        requestedPage=Math.clamp(page.page()+delta,0,page.pages()-1);listScroll=0;send("refresh");
    }

    @Override public void tick(){
        if(filterDelay>0&&--filterDelay==0)send("refresh");
        else if(++ticks%20==0&&filterDelay==0){
            send("refresh");
            if(selected!=null&&selected.payloadSize()>0&&payload==null)sendBytes();
        }
    }

    private boolean split(){return width>=540;}
    private boolean showList(){return split()||selected==null;}
    private int listWidth(){return split()?width/2:width-8;}
    private int visibleRows(){return Math.max(1,(height-TOP-38)/ROW);}
    private int visibleLines(){return Math.max(1,(height-TOP-(payloadPages()>1?58:38))/11);}

    @Override public void render(GuiGraphics g,int mouseX,int mouseY,float delta){
        g.fill(0,0,width,height,0xff10212d);
        String status=!page.powered()?"Нет питания":page.active()?"Запись идёт":"Запись остановлена";
        g.drawString(font,font.plainSubstrByWidth(page.switchName()+" · "+status,width-16),8,10,0xffedf4f8);
        if(showList()){
            int start=Math.clamp(listScroll,0,Math.max(0,page.frames().size()-visibleRows()));
            for(int i=0;i<visibleRows()&&start+i<page.frames().size();i++){
                var frame=page.frames().get(start+i);int y=TOP+i*ROW;
                g.fill(8,y,listWidth(),y+ROW-1,selected!=null&&selected.id()==frame.id()?0xff365769:0xff192f3b);
                String line="#"+frame.id()+"  "+frame.direction()+"  "+frame.protocol()+"  "+frame.port()+"  VLAN "+frame.vlan();
                g.drawString(font,font.plainSubstrByWidth(line,listWidth()-24),14,y+5,frame.dropped()?0xffffb68e:0xffdcecf5);
            }
            if(page.frames().isEmpty())g.drawString(font,"Кадров нет",12,TOP+5,0xffa9c4d5);
        }
        if(selected!=null){
            int x=split()?listWidth()+10:12, body=width-x-12;
            var lines=details(body);
            int max=visibleLines();
            int start=Math.clamp(detailScroll,0,Math.max(0,lines.size()-max));
            for(int i=0;i<max&&start+i<lines.size();i++)g.drawString(font,lines.get(start+i),x,TOP+i*11,0xffdeedf2,false);
            if(payloadPages()>1)g.drawString(font,"Данные "+(bytesPage+1)+" / "+payloadPages(),x+58,height-45,0xffacc9d9);
        }else if(split())g.drawString(font,"Выбери кадр",listWidth()+12,TOP+5,0xffa9c4d5);
        String footer=page.message().isEmpty()?(page.page()+1)+" / "+page.pages()+" · кадров "+page.count():page.message();
        g.drawString(font,font.plainSubstrByWidth(footer,Math.max(30,width-228)),66,height-22,0xffacc9d9);
        super.render(g,mouseX,mouseY,delta);
    }

    private List<FormattedCharSequence> details(int w){
        var f=selected;var lines=new ArrayList<String>();
        lines.add("Кадр #"+f.id()+" · "+f.protocol()+" · "+f.size()+" байт");
        lines.add("Время "+f.time()/1_000_000+" мс · "+(f.dropped()?"Кадр отброшен":"Кадр прошёл"));
        lines.add(f.direction()+" "+f.port()+"   VLAN "+f.vlan());
        lines.add("Сосед: "+f.peer());
        var h=f.headers();
        if(h!=null){
            lines.add("Ethernet: "+h.sourceMac()+" → "+h.destinationMac());
            if(!h.sourceIp().isBlank()||!h.destinationIp().isBlank())lines.add("IP: "+h.sourceIp()+" → "+h.destinationIp());
            if(h.destinationPort()>0)lines.add("Порты: "+h.sourcePort()+" → "+h.destinationPort());
            if(!h.description().isBlank())lines.add(h.description());
        }
        lines.add("");
        lines.add(f.encrypted()?"Зашифрованные данные":"Данные приложения — "+f.payloadSize()+" байт");
        if(f.payloadSize()>0){
            if(payload==null)lines.add("Загрузка…");
            else if(!payload.available())lines.add("Кадр вышел из журнала");
            else{
                if(!payload.text().isBlank())lines.add(payload.text());
                lines.add(payload.hex());
            }
        }
        var wrapped=new ArrayList<FormattedCharSequence>();
        for(var line:lines)wrapped.addAll(font.split(Component.literal(line.isEmpty()?" ":line),Math.max(1,w)));
        return wrapped;
    }

    @Override public boolean mouseClicked(double x,double y,int button){
        if(button==0&&showList()&&x>=8&&x<listWidth()&&y>=TOP&&y<TOP+visibleRows()*ROW){
            int row=(int)(y-TOP)/ROW+Math.clamp(listScroll,0,Math.max(0,page.frames().size()-visibleRows()));
            if(row<page.frames().size()){select(page.frames().get(row));return true;}
        }
        return super.mouseClicked(x,y,button);
    }

    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        if(y>=TOP&&y<height-34){
            int change=vertical>0?-1:1;
            if(showList()&&x<listWidth())listScroll=Math.clamp(listScroll+change,0,Math.max(0,page.frames().size()-visibleRows()));
            else if(selected!=null){
                int left=split()?listWidth()+10:12;
                int limit=Math.max(0,details(width-left-12).size()-visibleLines());
                detailScroll=Math.clamp(detailScroll+change*3,0,limit);
            }
            return true;
        }
        return super.mouseScrolled(x,y,horizontal,vertical);
    }

    @Override public boolean isPauseScreen(){return false;}
    @Override public void renderBackground(GuiGraphics graphics,int mouseX,int mouseY,float delta){}
    @Override public void onClose(){minecraft.setScreen(parent);}
}
