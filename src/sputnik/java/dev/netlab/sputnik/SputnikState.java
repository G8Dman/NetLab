package dev.netlab.sputnik;

import com.google.gson.*;
import dev.netlab.core.*;
import dev.netlab.sputnik.core.SatelliteModel;
import dev.netlab.sputnik.core.SputnikHardware;
import java.util.*;

/** Config is private CISCO-card data; equipment identity/ownership remain physical. */
public final class SputnikState {
    public static final String KEY="netlabsputnik";
    public static final Gson JSON=new Gson();
    public String owner="",network="sputnik",satellite="GEO-1",polarization="H",key="",hubAddress="";
    public double azimuth=180,elevation=45,download=SatelliteModel.DOWN_MBPS,upload=SatelliteModel.UP_MBPS,volume=.7;
    public int txMhz=14000,rxMhz=12200;
    private int rateVersion;
    public boolean enabled=true,internet,keepLoaded=true;
    public Map<String,String> subscribers=new LinkedHashMap<>();
    public static SputnikState get(Device d){
        var stored=d.extensions.get(KEY);
        if(stored==null)return initial(d);
        var s=JSON.fromJson(stored,SputnikState.class);
        if(s.subscribers==null)s.subscribers=new LinkedHashMap<>();
        if(s.rateVersion==0){
            if(s.download==25&&s.upload==3){
                s.download=SatelliteModel.DOWN_MBPS;
                s.upload=SatelliteModel.UP_MBPS;
            }
            s.rateVersion=1;
        }
        return s;
    }
    public static SputnikState initial(Device d){
        var s=new SputnikState();
        s.rateVersion=1;
        if(d.kind.equals(SputnikHardware.MODEM)){s.txMhz=14200;s.rxMhz=12000;}
        return s;
    }
    public void save(Device d){d.extensions.put(KEY,JSON.toJson(this));}
    public static void physical(Device next,Device previous){if(previous.extensions.containsKey(KEY)){var s=get(next);s.owner=get(previous).owner;s.save(next);}}
    public static void redact(Device d){if(d.extensions.containsKey(KEY)){var s=get(d);s.key="";s.subscribers.clear();s.save(d);}}
}
