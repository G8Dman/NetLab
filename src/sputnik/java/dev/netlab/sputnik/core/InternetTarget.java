package dev.netlab.sputnik.core;
import dev.netlab.core.PublicWeb;
import java.net.*;
/** Pin DNS resolution once; public HTTP(S) only, including checks for mapped/alternative IP forms. */
public final class InternetTarget {
    public static void validate(String host,int port){PublicWeb.validate(host,port);}
    public static boolean publicAddress(InetAddress address){return PublicWeb.publicAddress(address);}
    public static InetSocketAddress resolve(String host,int port)throws UnknownHostException{return PublicWeb.resolve(host,port);}
}
