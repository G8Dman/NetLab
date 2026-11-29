package dev.netlab;

import dev.netlab.core.PublicWeb;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.HttpClients;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/** Imports bounded PNG and JPEG files into the world's content-addressed image cache. */
public final class ProjectorImages {
    public static final int MAX_BYTES=768*1024;
    private static final long CACHE_BYTES=64L*1024*1024;
    private static final int MAX_PIXELS=2_000_000;
    private static final int MAX_SIDE=2048;
    private static final Set<Integer> REDIRECTS=Set.of(301,302,303,307,308);

    public static Path directory(Path world){return world.resolve("netlab").resolve("projector");}

    public static String store(Path world,String source)throws IOException{
        String input=source.strip();
        byte[] image=input.regionMatches(true,0,"https://",0,8)||input.regionMatches(true,0,"http://",0,7)
                ? remote(input):local(world,input);
        decode(image);
        String digest=digest(image);
        writeCache(world,digest,image);
        return digest;
    }

    public static byte[] read(Path world,String digest)throws IOException{
        if(!validDigest(digest))throw new IllegalArgumentException("Некорректное изображение");
        Path file=cache(world).resolve(digest);
        try(var in=Files.newInputStream(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            byte[] data=limited(in);
            if(!digest(data).equals(digest))throw new IOException("Изображение повреждено");
            return data;
        }
    }

    static byte[] local(Path world,String file)throws IOException{
        if(file.isBlank()||file.length()>130||file.contains("/")||file.contains("\\")||file.contains(":")
                ||file.startsWith(".")||file.codePoints().anyMatch(Character::isISOControl)
                ||!file.toLowerCase(Locale.ROOT).matches(".+\\.(png|jpe?g)"))
            throw new IllegalArgumentException("Укажи только имя файла PNG или JPEG");
        Path root=ensureDirectory(directory(world));
        Path path=root.resolve(file);
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("Файл не найден в папке проектора");
        try(var in=Files.newInputStream(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){return limited(in);}
    }

    private static byte[] remote(String source)throws IOException{
        URI uri=URI.create(source);
        long deadline=System.nanoTime()+20_000_000_000L;
        for(int redirect=0;redirect<=4;redirect++){
            String host=uri.getHost();String scheme=uri.getScheme();
            if(host==null||scheme==null||uri.getUserInfo()!=null||uri.toASCIIString().length()>1024
                    ||!(scheme.equalsIgnoreCase("http")||scheme.equalsIgnoreCase("https")))
                throw new IllegalArgumentException("Укажи прямую HTTP(S) ссылку на PNG или JPEG");
            String dnsName=host.startsWith("[")?host.substring(1,host.length()-1):host;
            int port=uri.getPort()!=-1?uri.getPort():scheme.equalsIgnoreCase("https")?443:80;
            InetAddress address=PublicWeb.resolve(dnsName,port).getAddress();
            var config=RequestConfig.custom().setConnectTimeout(4000).setConnectionRequestTimeout(4000).setSocketTimeout(4000).build();
            try(var http=HttpClients.custom().setDefaultRequestConfig(config).disableRedirectHandling().disableCookieManagement()
                    .disableAutomaticRetries().disableContentCompression().setDnsResolver(name->{
                        if(!name.equalsIgnoreCase(host)&&!name.equalsIgnoreCase(dnsName))throw new UnknownHostException();
                        return new InetAddress[]{address};
                    }).build()){
                var request=new HttpGet(uri);
                request.setHeader("Accept","image/png,image/jpeg");
                try(var response=http.execute(request)){
                    int status=response.getStatusLine().getStatusCode();
                    if(REDIRECTS.contains(status)){
                        var destination=response.getFirstHeader("Location");
                        if(destination==null||System.nanoTime()>=deadline)throw new IOException("Сайт не отдал изображение");
                        uri=uri.resolve(destination.getValue());
                        continue;
                    }
                    var entity=response.getEntity();
                    if(status!=200||entity==null)throw new IOException("Сайт не отдал изображение (HTTP "+status+")");
                    if(entity.getContentLength()>MAX_BYTES)throw new IOException("Изображение больше 768 КиБ");
                    try(var stream=entity.getContent()){return limited(stream,deadline);}
                }
            }
        }
        throw new IOException("Слишком много перенаправлений");
    }

    private static byte[] limited(InputStream in)throws IOException{return limited(in,Long.MAX_VALUE);}

    private static byte[] limited(InputStream in,long deadline)throws IOException{
        var output=new ByteArrayOutputStream();byte[] buffer=new byte[8192];
        for(int n;(n=in.read(buffer))!=-1;){
            if(output.size()+n>MAX_BYTES)throw new IOException("Изображение больше 768 КиБ");
            if(System.nanoTime()>=deadline)throw new IOException("Время загрузки истекло");
            output.write(buffer,0,n);
        }
        return output.toByteArray();
    }

    public static BufferedImage decode(byte[] data)throws IOException{
        if(data.length==0||data.length>MAX_BYTES)throw new IOException("Некорректный размер файла");
        try(var stream=new MemoryCacheImageInputStream(new ByteArrayInputStream(data))){
            var available=ImageIO.getImageReaders(stream);
            if(!available.hasNext())throw new IOException("Поддерживаются изображения PNG и JPEG");
            var reader=available.next();
            try{
                String format=reader.getFormatName().toLowerCase(Locale.ROOT);
                if(!format.equals("png")&&!format.equals("jpeg"))throw new IOException("Поддерживаются изображения PNG и JPEG");
                reader.setInput(stream,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<1||h<1||w>MAX_SIDE||h>MAX_SIDE||(long)w*h>MAX_PIXELS)throw new IOException("Разрешение изображения слишком велико");
                return reader.read(0);
            }finally{reader.dispose();}
        }
    }

    private static Path cache(Path world)throws IOException{return ensureDirectory(ensureDirectory(directory(world)).resolve(".cache"));}

    private static Path ensureDirectory(Path path)throws IOException{
        if(Files.isSymbolicLink(path)||Files.isSymbolicLink(path.getParent()))throw new IOException("Папка проектора не может быть ссылкой");
        return Files.createDirectories(path);
    }

    private static synchronized void writeCache(Path world,String digest,byte[] data)throws IOException{
        Path root=cache(world),dest=root.resolve(digest);
        if(Files.isRegularFile(dest,LinkOption.NOFOLLOW_LINKS))return;
        long used=0;
        try(var files=Files.newDirectoryStream(root)){
            for(var file:files)if(validDigest(file.getFileName().toString())&&Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))used+=Files.size(file);
        }
        if(used+data.length>CACHE_BYTES)throw new IOException("Кэш изображений мира заполнен (64 МиБ)");
        Path temp=Files.createTempFile(root,"image-",".tmp");
        try{Files.write(temp,data);Files.move(temp,dest,StandardCopyOption.ATOMIC_MOVE);}
        finally{Files.deleteIfExists(temp);}
    }

    public static boolean validDigest(String text){return text.matches("[0-9a-f]{64}");}

    public static String digest(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException error){throw new IllegalStateException(error);}
    }

    private ProjectorImages(){}
}
