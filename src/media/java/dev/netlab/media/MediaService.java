package dev.netlab.media;

import com.google.gson.*;
import dev.netlab.*;
import dev.netlab.api.*;
import dev.netlab.core.*;
import dev.netlab.media.core.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.sounds.*;
import net.neoforged.neoforge.network.PacketDistributor;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** World state and authorization run only on the server thread. Media never bypasses NetLab routes. */
public final class MediaService {
    public record Registration(MediaRef phone,MediaRef pbx,String number,long expiry,long phoneEpoch,long pbxEpoch){}
    public record Use(UUID player,MediaRef ref,long expiry){}
    private record Admin(MediaRef origin,MediaRef server,boolean iptv,long expiry,String hash,long epoch){boolean valid(){return server.live()&&expiry>now(origin)&&hash.equals(server.state().admin)&&epoch==Hardware.ensure(server.device()).epoch&&origin.host().network().routePath(origin.id(),server.ip()).success()&&server.host().network().routePath(server.id(),origin.ip()).success();}}
    public record Watching(MediaRef tv,MediaRef receiver,MediaRef server,int channel,long gatewayId,long expiry,List<MediaAudio.Output> outputs){}
    private record Television(MediaRef ref,List<MediaAudio.Output> outputs){
        double distanceSquared(ServerPlayer player){return MediaAudio.audienceDistanceSquared(ref.host().getBlockPos(),outputs,player.position());}
    }
    private record Viewer(UUID player,long tv){}
    private static final Map<String,Registration> REG=new HashMap<>();
    private static final Map<UUID,Use> USE=new HashMap<>();
    private static final Map<String,MediaRef> PORTABLE=new HashMap<>();
    private static final Map<UUID,Admin> ADMINS=new HashMap<>();
    private static final Map<UUID,Integer> SELECTED=new HashMap<>();
    private static final Map<Viewer,Watching> WATCH=new HashMap<>();
    private static final Set<String> REGISTERING=new HashSet<>();
    private static final Map<String,UUID> SIGNALLING=new HashMap<>();
    private static final Map<String,Integer> AUDIO_PENDING=new HashMap<>();
    private static final Map<UUID,long[]> ACTION_BUDGET=new HashMap<>();
    public static final CallBook CALLS=new CallBook();
    public static volatile MinecraftServer server;
    public static void portable(PortableHosts.Host host){if(!host.allows("telephony"))return;var r=new MediaRef(host,0,host.device);var s=r.state();if(!s.number.isBlank()){if(!s.owner.equals(host.owner.getUUID().toString())){s.owner=host.owner.getUUID().toString();r.changed(s);}PORTABLE.put(host.device.identity,r);}}
    public static final Set<UUID> VOICE_USERS=ConcurrentHashMap.newKeySet();
    
    public static String describe(MediaRef r){var s=r.state();String out=r.device().hostname+" / IP "+r.ip()+" / "+(r.live()&&s.enabled?"ON":"OFF")+"\n"+MemoryCards.status(r.device());if(r.device().kind.equals(MediaHardware.HEADEND))out+="\nКаналов: "+s.channels.size()+" / "+MediaConsole.channelLimit(r.device())+"\nШлюз Sputnik: "+(s.gateway.isBlank()?"авто":s.gateway)+" · "+(s.satelliteOnly?"VSAT обязательно":"обычная маршрутизация")+"\n"+Uplink.check(r).status;if(r.device().kind.equals(MediaHardware.PBX))out+="\nАбоненты: "+s.subscribers.keySet()+"\nЗарегистрировано: "+REG.values().stream().filter(v->v.pbx.device().identity.equals(r.device().identity)).count();var reg=REG.get(r.device().identity);if(reg!=null)out+="\nSIP "+reg.number+" REGISTERED";return out;}
    public static void open(ServerPlayer p,MediaRef r){if(!accessible(p,r)||r.device().kind.equals(MediaHardware.TV))return;if(Set.of(MediaHardware.HEADEND,MediaHardware.PBX).contains(r.device().kind)){FrontPanel.send(p,r.host(),r.bay(),"Настройка службы через Console; media panel — меню");return;}if(r.device().kind.equals(MediaHardware.PHONE)||r.host() instanceof PortableHosts.Host)use(p,r);panel(p,r,true,"");}
    public static boolean accessible(ServerPlayer p,MediaRef r){if(r==null||r.level()!=p.serverLevel())return false;if(r.host() instanceof PortableHosts.Host h)return h.owner==p&&h.online()&&h.allows("telephony");return r.host().getLevel()!=null&&!r.host().isRemoved()&&r.level().hasChunkAt(r.host().getBlockPos())&&r.level().getBlockEntity(r.host().getBlockPos())==r.host()&&p.distanceToSqr(r.host().getBlockPos().getCenter())<=64;}
    private static MediaRef resolve(ServerPlayer p,BlockPos pos,int bay){if(bay<0||bay>=dev.netlab.core.RackLayout.BAY_COUNT)return null;var host=PortableHosts.resolve(p,pos);return host==null?null:MediaRef.of(host,bay);}
    private static long now(MediaRef r){return r.level().getGameTime();}
    private static void use(ServerPlayer p,MediaRef r){var previous=USE.get(p.getUUID());if(previous!=null&&!previous.ref.device().identity.equals(r.device().identity))release(p.getUUID());for(var u:USE.values())if(u.ref.device().identity.equals(r.device().identity)&&!u.player.equals(p.getUUID())&&u.expiry>now(r))throw new IllegalArgumentException("Трубка уже используется другим игроком");USE.put(p.getUUID(),new Use(p.getUUID(),r,now(r)+100));}
    public static void release(UUID id){var u=USE.remove(id);VOICE_USERS.remove(id);if(u!=null)SIGNALLING.remove(u.ref.device().identity);if(u!=null&&USE.values().stream().noneMatch(v->v.ref.device().identity.equals(u.ref.device().identity)))CALLS.hangup(u.ref.device().identity);}
    public static void revoke(String identity){ADMINS.entrySet().removeIf(e->e.getValue().server.device().identity.equals(identity));REG.entrySet().removeIf(e->{boolean yes=e.getValue().pbx.device().identity.equals(identity);if(yes)CALLS.hangup(e.getKey());return yes;});}
    public static void revokeNumber(String pbx,String number){REG.entrySet().removeIf(e->{boolean yes=e.getValue().pbx.device().identity.equals(pbx)&&e.getValue().number.equals(number);if(yes)CALLS.hangup(e.getKey());return yes;});}
    public static CompletableFuture<byte[]> transport(MediaRef from,MediaRef to,byte[] bytes,int port,String protocol,String phase){if(!from.live()||!to.live()||from.level()!=to.level())return CompletableFuture.failedFuture(new IllegalArgumentException("Нет питания или устройства в разных измерениях"));return ApplicationTransport.sendAsync(from.level(),from.endpoint(),to.endpoint(),bytes,false,new TrafficMark(phase,"",0),port,protocol).thenApply(receipt->{if(!receipt.success())throw new CompletionException(new IllegalArgumentException(receipt.status()));if(phase.equals("RTP"))MediaLearning.route(from,to,receipt);return receipt.payload();});}
    public static CompletableFuture<byte[]> signal(MediaRef a,MediaRef b,String text){return transport(a,b,text.getBytes(StandardCharsets.UTF_8),5060,"udp","SIP");}
    private static String message(Throwable e){while(e.getCause()!=null)e=e.getCause();return e.getMessage()==null?"Ошибка сети":MediaPlaylist.clean(e.getMessage().replace('\n',' '),Math.max(512,e.getMessage().length()));}
    private static void result(ServerPlayer p,MediaRef r,Throwable error,String success){if(!p.hasDisconnected()&&accessible(p,r))panel(p,r,false,error==null?success:message(error));}
    public static void registerPhone(MediaRef r){var s=r.state();if(!r.live()||!s.enabled||s.server.isBlank()||s.number.isBlank()||s.password.isBlank()||REGISTERING.contains(r.device().identity))return;try{var pbx=MediaRef.address(r.level(),s.server,MediaHardware.PBX);String password=pbx.state().subscribers.get(s.number);if(password==null||!ConfigStore.verify(s.password,password)){REG.remove(r.device().identity);return;}REGISTERING.add(r.device().identity);String signature=s.server+"/"+s.number+"/"+s.password;long epoch=Hardware.ensure(r.device()).epoch;
        signal(r,pbx,"REGISTER "+s.number).thenCompose(v->signal(pbx,r,"200 REGISTERED "+s.number)).whenComplete((v,error)->{REGISTERING.remove(r.device().identity);var current=r.state();if(error!=null||!r.live()||epoch!=Hardware.ensure(r.device()).epoch||!signature.equals(current.server+"/"+current.number+"/"+current.password)||!pbx.live())return;var credentials=pbx.state().subscribers.get(current.number);if(credentials==null||!ConfigStore.verify(current.password,credentials))return;var duplicate=REG.values().stream().anyMatch(x->x.pbx.device().identity.equals(pbx.device().identity)&&x.number.equals(current.number)&&!x.phone.device().identity.equals(r.device().identity)&&x.expiry>now(r));if(duplicate)return;REG.put(r.device().identity,new Registration(r,pbx,current.number,now(r)+240,Hardware.ensure(r.device()).epoch,Hardware.ensure(pbx.device()).epoch));long count=REG.values().stream().filter(x->x.pbx.device().identity.equals(pbx.device().identity)).count();MediaLearning.emit(r,"voice.registered","registered",count,"phone",r.host() instanceof PortableHosts.Host);MediaLearning.emit(pbx,"voice.registered","registered",count,"phone",false);});
    }catch(IllegalArgumentException ignored){REG.remove(r.device().identity);}}
    private static void call(ServerPlayer p,MediaRef r,String number){MediaState.number(number);use(p,r);var caller=REG.get(r.device().identity);if(caller==null)throw new IllegalArgumentException("Телефон не зарегистрирован: проверь АТС, номер, пароль и маршруты");var candidates=REG.values().stream().filter(v->v.pbx.device().identity.equals(caller.pbx.device().identity)&&v.number.equals(number)&&v.expiry>now(r)&&v.phone.live()).toList();if(candidates.size()!=1)throw new IllegalArgumentException("Абонент недоступен");var target=candidates.getFirst();int capacity=Hardware.ensure(caller.pbx.device()).modules.containsValue(MediaHardware.SESSIONS)?24:8;long active=CALLS.all().stream().filter(x->{var reg=REG.get(x.caller());return reg!=null&&reg.pbx.device()==caller.pbx.device();}).count();if(active>=capacity)throw new IllegalArgumentException("Нет свободных линий АТС; плата NL-MEDIA-SESSIONS увеличивает лимит с 8 до 24");if(CALLS.find(r.device().identity)!=null||CALLS.find(target.phone.device().identity)!=null)throw new IllegalArgumentException("Абонент занят");UUID transaction=UUID.randomUUID();if(SIGNALLING.putIfAbsent(r.device().identity,transaction)!=null)throw new IllegalArgumentException("Вызов уже отправлен");
        signal(r,caller.pbx,"INVITE "+number).thenCompose(v->signal(caller.pbx,target.phone,"INVITE "+caller.number)).thenCompose(v->signal(target.phone,caller.pbx,"180 RINGING")).thenCompose(v->signal(caller.pbx,r,"180 RINGING")).whenComplete((v,error)->{if(!transaction.equals(SIGNALLING.get(r.device().identity)))return;SIGNALLING.remove(r.device().identity);if(error==null)try{var holder=USE.get(p.getUUID());if(holder==null||holder.ref.device()!=r.device())throw new IllegalArgumentException("Трубка уже положена");if(!r.live()||!target.phone.live()||REG.get(r.device().identity)==null||REG.get(target.phone.device().identity)==null)throw new IllegalArgumentException("Регистрация изменилась");CALLS.invite(r.device().identity,target.phone.device().identity,now(r));LearningEvents.emit(p,"voice.ringing",r.host(),r.bay());}catch(IllegalArgumentException e){error=e;}result(p,r,error,"Гудки: "+number);});
    }
    private static void answer(ServerPlayer p,MediaRef r){use(p,r);var call=CALLS.find(r.device().identity);if(call==null||!call.callee().equals(r.device().identity)||call.state()!=CallBook.State.RINGING)throw new IllegalArgumentException("Нет входящего звонка");var a=REG.get(call.caller());var b=REG.get(call.callee());if(a==null||b==null)throw new IllegalArgumentException("Регистрация потеряна");signal(r,b.pbx,"200 OK").thenCompose(v->signal(b.pbx,a.phone,"200 OK")).thenCompose(v->signal(a.phone,r,"ACK")).whenComplete((v,error)->{if(error==null)try{var current=CALLS.find(r.device().identity);if(current==null||!current.id().equals(call.id()))throw new IllegalArgumentException("Вызов уже завершён");CALLS.answer(r.device().identity,now(r));updateVoiceUsers();for(var used:USE.values())if(used.ref.device().identity.equals(call.caller())||used.ref.device().identity.equals(call.callee())){LearningEvents.owner(r.level(),used.player,"voice.ringing",used.ref.host(),used.ref.bay());LearningEvents.owner(r.level(),used.player,"voice.active",used.ref.host(),used.ref.bay());}}catch(IllegalArgumentException e){error=e;}result(p,r,error,"Разговор установлен. Микрофон: клавиша Simple Voice Chat");});}
    public static void action(ServerPlayer p,MediaPackets.Action q){long tick=p.serverLevel().getGameTime();var budget=ACTION_BUDGET.computeIfAbsent(p.getUUID(),id->new long[]{tick,0});if(tick-budget[0]>=20){budget[0]=tick;budget[1]=0;}if(++budget[1]>30)return;
        if(q.action().equals("frame")){MediaLearning.frame(p,q.pos(),q.json());return;}
        var r=resolve(p,q.pos(),q.bay());if(r==null||!accessible(p,r))return;try{JsonObject data=q.json().isBlank()?new JsonObject():JsonParser.parseString(q.json()).getAsJsonObject();String status="";
            switch(q.action()){
                case "open"->{open(p,r);return;}
                case "app"->{if(!r.device().kind.equals("pc"))return;if(r.host() instanceof PortableHosts.Host){use(p,r);PORTABLE.put(r.device().identity,r);}panel(p,r,true,"");return;}
                case "refresh"->{var u=USE.get(p.getUUID());if(u!=null&&u.ref.device()==r.device())USE.put(p.getUUID(),new Use(p.getUUID(),r,now(r)+100));}
                case "hardware"->{FrontPanel.send(p,r.host(),r.bay(),"");return;}
                case "command"->{if(!p.mayBuild()||!r.state().owns(p.getUUID()))throw new IllegalArgumentException("Нет прав настройки");MediaConsole.configure(r,str(data,"command"),p.getUUID(),now(r));status="Настройки применены; write memory сохраняет карту";}
                case "login"->{login(p,r,data);return;}
                case "admin"->{admin(p,r,data);return;}
                case "inspectChannel"->{var a=ADMINS.get(p.getUUID());if(a==null||!a.valid()||a.origin.device()!=r.device())throw new IllegalArgumentException("Сначала войди в IPTV");SELECTED.put(p.getUUID(),Addressing.number(str(data,"channel"),1,9999));}
                case "phoneConfig"->{if(!r.device().kind.equals(MediaHardware.PHONE)&&!(r.host() instanceof PortableHosts.Host))throw new IllegalArgumentException("Нужен IP-телефон или телефонный модуль Pocket");if(!r.state().owns(p.getUUID()))throw new IllegalArgumentException("Нет прав настройки");var s=r.state();Device.ip(str(data,"server"));MediaState.number(str(data,"number"));MediaState.password(str(data,"password"));s.server=str(data,"server");s.number=str(data,"number");s.password=str(data,"password");REG.remove(r.device().identity);CALLS.hangup(r.device().identity);if(r.host() instanceof PortableHosts.Host)PORTABLE.put(r.device().identity,r);if(s.owner.isEmpty())s.owner=p.getUUID().toString();r.changed(s);use(p,r);registerPhone(r);status="Отправляется REGISTER; проверь статус через секунду";}
                case "dial"->{call(p,r,str(data,"number"));return;}
                case "answer"->{answer(p,r);return;}
                case "hangup"->{var priorCall=CALLS.find(r.device().identity);var u=USE.get(p.getUUID());if(u==null||u.ref.device()!=r.device())throw new IllegalArgumentException("Сначала подними эту трубку");var reg=REG.get(r.device().identity);if(reg!=null)signal(r,reg.pbx,"BYE");CALLS.hangup(r.device().identity);SIGNALLING.remove(r.device().identity);updateVoiceUsers();if(priorCall!=null){LearningEvents.emit(p,"voice.hangup",r.host(),r.bay());MediaLearning.end(priorCall.id());}status="Звонок завершён";}
                case "release"->{release(p.getUUID());return;}
                case "audio"->{if(!r.state().owns(p.getUUID()))throw new IllegalArgumentException("Нет прав настройки");var s=r.state();s.volume=Math.clamp(data.get("volume").getAsDouble(),0,1);if(!Double.isFinite(s.volume))throw new IllegalArgumentException("Громкость 0..1");s.speakers=data.get("speakers").getAsBoolean();r.changed(s);}
                case "tune"->{if(!r.device().kind.equals(MediaHardware.STB)||!r.state().owns(p.getUUID()))throw new IllegalArgumentException("Настрой свою IPTV-приставку");var s=r.state();Device.ip(str(data,"server"));s.server=str(data,"server");s.channel=Addressing.number(str(data,"channel"),1,9999);r.changed(s);status="Канал выбран";}
                default->throw new IllegalArgumentException("Неизвестное действие");
            }panel(p,r,false,status);
        }catch(RuntimeException error){panel(p,r,false,message(error));}}
    public static String str(JsonObject d,String key){if(!d.has(key))return "";return d.get(key).getAsString().strip();}
    private static void login(ServerPlayer p,MediaRef r,JsonObject data){if(!r.device().kind.equals("pc"))throw new IllegalArgumentException("Управление с ПК/ноутбука");if(r.host() instanceof PortableHosts.Host)throw new IllegalArgumentException("Управление IPTV: ПК или ноутбук");boolean iptv=!str(data,"kind").equals("pbx");var target=MediaRef.address(r.level(),str(data,"server"),iptv?MediaHardware.HEADEND:MediaHardware.PBX);String password=str(data,"password");if(target.state().admin.isBlank()||!ConfigStore.verify(password,target.state().admin))throw new IllegalArgumentException("Пароль неверен или media admin ещё не настроен в Console сервера");
        transport(r,target,"MEDIA LOGIN".getBytes(StandardCharsets.UTF_8),8080,"tcp","MEDIA").thenCompose(v->transport(target,r,"OK".getBytes(StandardCharsets.UTF_8),8080,"tcp","MEDIA")).whenComplete((v,error)->{if(error==null&&accessible(p,r)&&target.live()&&ConfigStore.verify(password,target.state().admin)){ADMINS.put(p.getUUID(),new Admin(r,target,iptv,now(r)+6000,target.state().admin,Hardware.ensure(target.device()).epoch));if(iptv)LearningEvents.emit(p,"media.admin.login",r.host(),r.bay());}result(p,r,error,"Вход выполнен");});}
    private static void admin(ServerPlayer p,MediaRef r,JsonObject data){var session=ADMINS.get(p.getUUID());if(session==null||session.origin.device()!=r.device()||!session.valid())throw new IllegalArgumentException("Сначала войди на медиасервер / АТС");String command=str(data,"command");if(!(command.startsWith("iptv ")&&session.iptv||command.startsWith("sip ")&&!session.iptv))throw new IllegalArgumentException("Команда для другого сервиса");
        transport(r,session.server,command.getBytes(StandardCharsets.UTF_8),8080,"tcp","MEDIA").whenComplete((v,error)->{if(error==null)try{if(ADMINS.get(p.getUUID())!=session||!accessible(p,r))throw new IllegalArgumentException("Сеанс истёк");MediaConsole.configure(session.server,command,p.getUUID(),now(r));}catch(RuntimeException e){error=e;}result(p,r,error,"Настройки сервера применены");});}
    public static void panel(ServerPlayer p,MediaRef r,boolean open,String status){var s=r.state();var out=new JsonObject();out.addProperty("kind",r.device().kind);out.addProperty("name",r.device().hostname);out.addProperty("status",status);out.addProperty("ip",r.ip());out.addProperty("power",r.live());out.addProperty("server",s.server);out.addProperty("number",s.number);out.addProperty("channel",s.channel);out.addProperty("volume",s.volume);out.addProperty("speakers",s.speakers);out.addProperty("memory",MemoryCards.status(r.device()));out.addProperty("voice",dev.netlab.media.voice.MediaVoice.ready());
        var reg=REG.get(r.device().identity);out.addProperty("registered",reg!=null&&reg.expiry>now(r));var call=CALLS.find(r.device().identity);out.addProperty("call",call==null?"IDLE":call.state().name());if(call!=null){var other=REG.get(call.other(r.device().identity));out.addProperty("peer",other==null?"?":other.number);out.addProperty("incoming",call.callee().equals(r.device().identity));}
        var admin=ADMINS.get(p.getUUID());if(admin!=null&&admin.origin.device()==r.device()&&admin.valid()){out.addProperty("admin",true);out.addProperty("service",admin.iptv?"iptv":"pbx");out.addProperty("serviceIP",admin.server.ip());var target=admin.server.state();if(admin.iptv){out.addProperty("gateway",target.gateway);out.addProperty("satelliteOnly",target.satelliteOnly);out.addProperty("uplinkStatus",Uplink.check(admin.server).status);}var channels=new JsonArray();for(var entry:target.channels.entrySet()){var ch=new JsonObject();ch.addProperty("number",entry.getKey());ch.addProperty("name",entry.getValue().name);ch.addProperty("running",entry.getValue().running);ch.addProperty("videos",entry.getValue().playlist.size());channels.add(ch);}out.add("channels",channels);int selected=SELECTED.getOrDefault(p.getUUID(),7);out.addProperty("selectedChannel",selected);var playlist=new JsonArray();var selectedChannel=target.channels.get(selected);if(selectedChannel!=null)for(int i=0;i<selectedChannel.playlist.size();i++){var entry=selectedChannel.playlist.get(i);var row=new JsonObject();row.addProperty("index",i+1);row.addProperty("title",entry.title());row.addProperty("url",entry.url().substring(0,Math.min(128,entry.url().length())));row.addProperty("seconds",entry.seconds());try{row.addProperty("provider",MediaSource.parse(entry.url()).kind().label);}catch(IllegalArgumentException e){row.addProperty("provider","Некорректная ссылка");}row.addProperty("fallback",!entry.fallback().isEmpty());playlist.add(row);}out.add("playlist",playlist);var users=new JsonArray();target.subscribers.keySet().forEach(users::add);out.add("users",users);}
        if(r.device().kind.equals(MediaHardware.STB))try{var headend=MediaRef.address(r.level(),s.server,MediaHardware.HEADEND);if(r.host().network().routePath(r.id(),headend.ip()).success()&&headend.host().network().routePath(headend.id(),r.ip()).success()){var rows=new JsonArray();for(var entry:headend.state().channels.entrySet()){var row=new JsonObject();row.addProperty("number",entry.getKey());row.addProperty("name",entry.getValue().name);row.addProperty("videos",entry.getValue().playlist.size());rows.add(row);}out.add("channels",rows);}}catch(IllegalArgumentException ignored){}
        PacketDistributor.sendToPlayer(p,new MediaPackets.State(r.host().getBlockPos(),r.bay(),out.toString(),open));}
    public static MediaRef peer(MediaRef ref,String port,String expected){
        var remote=connectedPeer(ref,port,expected);
        return remote!=null&&remote.live()?remote:null;
    }

    static MediaRef connectedPeer(MediaRef ref,String port,String expected){
        int index=-1;
        for(int i=0;i<ref.device().ports.size();i++)if(ref.device().portName(i).equals(port))index=i;
        if(index<0)return null;
        int sourcePort=ref.bay()*128+index;
        var link=ref.host().links.get(sourcePort);
        if(link==null||link.port()<0||link.port()>=256)return null;
        var pos=BlockPos.of(link.pos());
        var level=ref.level();
        if(!level.hasChunkAt(pos)||!(level.getBlockEntity(pos) instanceof DeviceEntity host)||host.isRemoved())return null;
        var reverse=host.links.get(link.port());
        if(reverse==null||reverse.pos()!=ref.host().getBlockPos().asLong()||reverse.port()!=sourcePort)return null;
        var remote=MediaRef.of(host,link.port()/128);
        int remotePort=link.port()%128;
        return remote!=null&&remotePort<remote.device().ports.size()&&remote.device().portName(remotePort).equals(expected)?remote:null;
    }
    private static void updateVoiceUsers(){VOICE_USERS.clear();for(var u:USE.values()){var c=CALLS.find(u.ref.device().identity);if(c!=null&&c.state()==CallBook.State.ACTIVE)VOICE_USERS.add(u.player);}}
    public static void voice(UUID player,byte[] opus){var u=USE.get(player);if(u==null||!VOICE_USERS.contains(player)||opus.length==0||opus.length>1275)return;var p=server.getPlayerList().getPlayer(player);if(p==null||!accessible(p,u.ref)||u.expiry<now(u.ref)||!u.ref.live())return;var c=CALLS.find(u.ref.device().identity);if(c==null||c.state()!=CallBook.State.ACTIVE)return;var dest=REG.get(c.other(u.ref.device().identity));if(dest==null)return;String key=u.ref.device().identity;if(AUDIO_PENDING.getOrDefault(key,0)>=64)return;AUDIO_PENDING.merge(key,1,Integer::sum);long sent=now(u.ref);
        transport(u.ref,dest.phone,opus,16384,"udp","RTP").whenComplete((arrived,error)->{AUDIO_PENDING.computeIfPresent(key,(k,v)->v<=1?null:v-1);if(error!=null){MediaLearning.failed(u.ref,dest.phone,error);return;}if(now(u.ref)-sent>40)return;var current=CALLS.find(key);if(current==null||!current.id().equals(c.id())||current.state()!=CallBook.State.ACTIVE)return;for(var target:USE.values())if(target.ref.device().identity.equals(dest.phone.device().identity)){var listener=server.getPlayerList().getPlayer(target.player);if(listener!=null&&accessible(listener,target.ref))if(dev.netlab.media.voice.MediaVoice.deliver(c.id(),player,listener,arrived,dest.phone.state().speakers,dest.phone.host() instanceof PortableHosts.Host h?h.owner.blockPosition():dest.phone.host().getBlockPos()))MediaLearning.voice(c.id(),player,listener,u.ref,dest.phone,dest.phone.state().speakers);}});}
    public static Watching watching(ServerPlayer player,BlockPos pos){
        var w=WATCH.get(new Viewer(player.getUUID(),pos.asLong()));
        if(w==null||w.expiry<=player.serverLevel().getGameTime()||w.tv.level()!=player.serverLevel()
                ||MediaAudio.audienceDistanceSquared(pos,w.outputs(),player.position())>=MediaAudio.RANGE_SQUARED
                ||!w.tv.live()||!w.tv.state().enabled
                ||!w.receiver.live()||!w.server.live())return null;
        var hdmi=peer(w.tv,"HDMIIn","HDMIOut");
        if(hdmi==null||hdmi.device()!=w.receiver.device())return null;
        var receiver=w.receiver.state();var station=w.server.state();var channel=station.channels.get(w.channel);
        return receiver.enabled&&receiver.channel==w.channel&&receiver.server.equals(w.server.ip())
                &&station.enabled&&channel!=null&&channel.running?w:null;
    }

    private static void television(ServerPlayer player,Television television,JsonArray rows,Map<Long,Uplink> uplinks){
        var tv=television.ref();
        var row=new JsonObject();
        var pos=tv.host().getBlockPos();
        var viewer=new Viewer(player.getUUID(),pos.asLong());
        var state=tv.state();
        boolean on=tv.live()&&state.enabled;
        row.addProperty("pos",pos.asLong());
        row.addProperty("on",on);
        String status="Нет сигнала HDMI";
        try{
            if(!on)throw new IllegalArgumentException("Телевизор выключен");
            var receiver=peer(tv,"HDMIIn","HDMIOut");
            if(receiver==null||!receiver.device().kind.equals(MediaHardware.STB))throw new IllegalArgumentException(status);
            var tune=receiver.state();
            row.addProperty("channel",tune.channel);
            if(!tune.enabled)throw new IllegalArgumentException("Приставка выключена");
            var headend=MediaRef.address(tv.level(),tune.server,MediaHardware.HEADEND);
            var ch=headend.state().channels.get(tune.channel);
            if(ch==null||!ch.running)throw new IllegalArgumentException("Канал не вещает");
            var playing=MediaPlaylist.at(ch.playlist,ch.started,tv.level().getGameTime(),ch.loop);
            if(playing==null)throw new IllegalArgumentException("Эфир завершён");
            var net=receiver.host().network();
            if(!net.routePath(headend.id(),receiver.ip()).success()||!net.routePath(receiver.id(),headend.ip()).success())
                throw new IllegalArgumentException("Нет маршрута до IPTV-станции");
            var uplink=uplinks.computeIfAbsent(headend.id(),ignored->Uplink.check(headend));
            if(uplink.gateway==null)throw new IllegalArgumentException(uplink.status);
            MediaSource.parse(playing.entry().url());
            WATCH.put(viewer,new Watching(tv,receiver,headend,tune.channel,uplink.gateway.id(),tv.level().getGameTime()+40,television.outputs()));
            LearningEvents.emit(player,"media.stb.ready",receiver.host(),receiver.bay());
            LearningEvents.emit(player,"media.hdmi",tv.host(),tv.bay());
            row.addProperty("source",headend.device().identity);
            row.addProperty("url",playing.entry().url());
            if(!playing.entry().fallback().isEmpty())row.addProperty("fallback",playing.entry().fallback());
            row.addProperty("seconds",playing.seconds());
            row.addProperty("entry",playing.index());
            row.addProperty("cycle",playing.cycle());
            row.addProperty("gateway",uplink.gateway.ip());
            row.addProperty("started",ch.started);
            var outputs=new JsonArray();television.outputs().forEach(output->outputs.add(output.json()));
            row.add("outputs",outputs);
            status="Эфир";
        }catch(RuntimeException error){WATCH.remove(viewer);status=message(error);}
        row.addProperty("status",status);
        rows.add(row);
    }

    private record Uplink(dev.netlab.sputnik.SputnikRef gateway,String status){
        static Uplink check(MediaRef station){
            try{return new Uplink(MediaInternet.uplink(station),"Sputnik готов");}
            catch(RuntimeException error){return new Uplink(null,message(error));}
        }
    }
    public static void tick(net.neoforged.neoforge.event.tick.ServerTickEvent.Post e){server=e.getServer();if(server.getTickCount()%20!=0)return;dev.netlab.media.voice.MediaVoice.tick();for(var level:server.getAllLevels()){long now=level.getGameTime();for(var phone:List.copyOf(PORTABLE.values()))if(phone.level()==level){if(phone.host() instanceof PortableHosts.Host h&&h.present()&&h.allows("telephony"))registerPhone(phone);else PORTABLE.remove(phone.device().identity);}for(var r:MediaRef.loaded(level))if(r.device().kind.equals(MediaHardware.PHONE))registerPhone(r);for(var u:List.copyOf(USE.values()))if(u.ref.level()==level){var player=server.getPlayerList().getPlayer(u.player);if(player==null||u.expiry<now||!accessible(player,u.ref)||!u.ref.live()){release(u.player);continue;}var active=CALLS.find(u.ref.device().identity);if(active!=null)USE.put(u.player,new Use(u.player,u.ref,now+100));}
            REG.entrySet().removeIf(entry->{var reg=entry.getValue();boolean remove=reg.phone.level()==level&&(reg.expiry<now||!reg.phone.live()||!reg.pbx.live()||!reg.phone.state().enabled||!reg.pbx.state().enabled||reg.phoneEpoch!=Hardware.ensure(reg.phone.device()).epoch||reg.pbxEpoch!=Hardware.ensure(reg.pbx.device()).epoch||!reg.pbx.state().subscribers.containsKey(reg.number));if(remove)CALLS.hangup(entry.getKey());return remove;});
            for(var c:CALLS.all()){var a=REG.get(c.caller());var b=REG.get(c.callee());if(a==null||b==null){CALLS.hangup(c.caller());continue;}if(a.phone.level()!=level)continue;if(c.state()==CallBook.State.RINGING&&now>=c.deadline())CALLS.hangup(c.caller());else if(c.state()==CallBook.State.RINGING&&server.getTickCount()%40==0){if(b.phone.host() instanceof PortableHosts.Host h){level.playSound(null,h.owner.blockPosition(),SoundEvents.NOTE_BLOCK_BELL.value(),SoundSource.PLAYERS,.6f,1.2f);h.owner.displayClientMessage(Component.literal("Входящий "+a.number+" · Pocket → IP-телефония"),true);}else level.playSound(null,b.phone.host().getBlockPos(),SoundEvents.NOTE_BLOCK_BELL.value(),SoundSource.BLOCKS,.6f,1.2f);}}
            var televisions=MediaRef.loaded(level).stream().filter(r->r.device().kind.equals(MediaHardware.TV))
                    .map(r->new Television(r,MediaAudio.outputs(r))).toList();
            var uplinks=new HashMap<Long,Uplink>();
            for(var p:level.players()){
                var rows=new JsonArray();
                televisions.stream().filter(tv->tv.distanceSquared(p)<MediaAudio.RANGE_SQUARED)
                        .sorted(Comparator.comparingDouble(tv->tv.distanceSquared(p)))
                        .limit(8).forEach(tv->television(p,tv,rows,uplinks));
                PacketDistributor.sendToPlayer(p,new MediaPackets.Scene(rows.toString()));
                var u=USE.get(p.getUUID());if(u!=null&&accessible(p,u.ref))panel(p,u.ref,false,"");
            }
        }
        ADMINS.entrySet().removeIf(x->{var a=x.getValue();return !a.valid()||server.getPlayerList().getPlayer(x.getKey())==null;});WATCH.entrySet().removeIf(x->x.getValue().expiry<now(x.getValue().tv));ACTION_BUDGET.keySet().removeIf(id->server.getPlayerList().getPlayer(id)==null);updateVoiceUsers();}
    public static void clear(){MediaLearning.clear();dev.netlab.media.voice.MediaVoice.clear();REG.clear();USE.clear();PORTABLE.clear();ADMINS.clear();SELECTED.clear();WATCH.clear();REGISTERING.clear();SIGNALLING.clear();AUDIO_PENDING.clear();ACTION_BUDGET.clear();CALLS.clear();VOICE_USERS.clear();server=null;}
}
