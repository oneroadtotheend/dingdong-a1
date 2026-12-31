package com.dingdong.wake;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Unauthenticated, single-purpose DLNA fetches, isolated from other app clients. */
final class CastHttp {
    private static OkHttpClient wan,lan;
    private CastHttp(){}
    private static synchronized OkHttpClient client(boolean local)throws Exception{
        if(wan==null){
            OkHttpClient.Builder b=new OkHttpClient.Builder()
                    .proxy(Proxy.NO_PROXY).cookieJar(CookieJar.NO_COOKIES)
                    .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                    .followRedirects(false).followSslRedirects(false)
                    .connectTimeout(8,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS)
                    .sslSocketFactory(NativeHttp.tlsFactory(),NativeHttp.trustedRoots());
            lan=b.dns(new Dns(){
                public List<InetAddress> lookup(String host)throws UnknownHostException{
                    if(!NativeDlna.allowed(host))throw new UnknownHostException("invalid LAN host");
                    return Collections.singletonList(InetAddress.getByName(host));
                }
            }).build();
            // OkHttp connects to the InetAddress returned here, retaining the hostname for TLS.
            wan=b.connectionPool(new ConnectionPool()).dns(new Dns(){
                public List<InetAddress> lookup(String host)throws UnknownHostException{
                    return CastAddress.routes(Dns.SYSTEM.lookup(host));
                }
            }).build();
        }
        return local?lan:wan;
    }
    // A single public media request with no login headers, cookies or redirects.
    // DNS is filtered by the same client that opens the socket.
    static Call publicMedia(String url)throws Exception{
        if (!CastAddress.remote(url)) throw new IOException("invalid public media");
        Request req=new Request.Builder().url(url).header("Accept-Encoding","identity").build();
        if(!req.url().host().equalsIgnoreCase(new URI(url).getHost()))
            throw new IOException("authority mismatch");
        return client(false).newBuilder()
                .connectTimeout(3500,TimeUnit.MILLISECONDS).readTimeout(8,TimeUnit.SECONDS)
                .retryOnConnectionFailure(false).build().newCall(req);
    }
    static Response connect(String url,String range,boolean head)throws Exception{
        CastAddress.Scope scope=CastAddress.parse(url).scope;
        if(scope==CastAddress.Scope.INVALID)throw new IOException("invalid media");
        boolean local=scope==CastAddress.Scope.LAN;
        for(int hop=0;hop<=3;hop++){
            Request.Builder req=new Request.Builder().url(url).header("Accept-Encoding","identity");
            if(head)req.head();
            if(range!=null)req.header("Range",range);
            Request request=req.build();
            if(!request.url().host().equalsIgnoreCase(new URI(url).getHost()))
                throw new IOException("authority mismatch");
            Response response;
            try{response=client(local).newCall(request).execute();}
            catch(IOException e){
                WakeService.log("DLNA 连接失败 "+e.getClass().getSimpleName());
                throw e;
            }
            boolean opened=false;
            try{
                int code=response.code();
                if(response.isRedirect()){
                    try{url=CastAddress.redirect(url,response.header("Location"));}
                    catch(IOException e){WakeService.log("DLNA 拒绝跳转");throw e;}
                    WakeService.log("DLNA 跳转 "+CastAddress.kind(url));
                    continue;
                }
                if(code!=200&&code!=206){
                    WakeService.log("DLNA 取流失败 HTTP "+code);
                    throw new IOException("HTTP "+code);
                }
                String type=response.header("Content-Type","").toLowerCase(Locale.US);
                if(type.startsWith("text/")||type.startsWith("application/json")||
                   type.contains("mpegurl")||type.contains("xml")){
                    WakeService.log("DLNA 收到非音频内容或播放列表");
                    throw new IOException("not a direct stream");
                }
                opened=true;
                return response;
            }finally{if(!opened)response.close();}
        }
        throw new IOException("redirect limit");
    }
}
