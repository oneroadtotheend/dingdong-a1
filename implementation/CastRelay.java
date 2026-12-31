package com.dingdong.wake;

import java.io.*;
import java.net.*;
import java.util.*;
import okhttp3.Response;

/**
 * One playback, one upstream resource. Android 4.4 MediaExtractor reads an
 * ephemeral loopback URL. The app handles TLS and Range without staging files.
 */
final class CastRelay implements Closeable,Runnable {
    private final String source;
    private final String path="/"+UUID.randomUUID().toString();
    private final ServerSocket server;
    private volatile boolean stopped;
    private volatile Response request;
    private volatile Socket client;
    private Response first;
    private InputStream firstBytes;

    CastRelay(String source,Response first,InputStream firstBytes)throws IOException {
        if(!DlnaRequest.media(source))throw new IOException("invalid media");
        this.source=source;
        this.first=first;this.firstBytes=firstBytes;
        server=new ServerSocket(0,2,InetAddress.getByName("127.0.0.1"));
        new Thread(this,"a1-cast-http").start();
    }
    String address(){return "http://127.0.0.1:"+server.getLocalPort()+path;}

    // Reuse a zero-offset sniff even for a signed, single-use URL.
    private synchronized Response takeFirst(String range,boolean head){
        if(first==null||head)return null;
        Response r=first;first=null;
        if(range==null||range.equals("bytes=0-"))return r;
        r.close();firstBytes=null;
        return null;
    }
    private static String line(InputStream in)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        int c;
        while((c=in.read())!=-1 && c!=10){
            if(bytes.size()>=4096)throw new IOException("header too long");
            if(c!=13)bytes.write(c);
        }
        if(c==-1)throw new EOFException();
        return bytes.toString("US-ASCII");
    }
    private void serve(Socket s)throws Exception{
        s.setSoTimeout(5000);
        BufferedInputStream in=new BufferedInputStream(s.getInputStream());
        String[] first=line(in).split(" ");
        if(first.length!=3||!path.equals(first[1]))return;
        boolean head="HEAD".equals(first[0]);
        if(!head&&!"GET".equals(first[0]))return;
        String range=null;
        for(int n=0;n<64;n++){
            String h=line(in);if(h.isEmpty())break;
            if(n==63)throw new IOException("headers");
            if(h.regionMatches(true,0,"Range:",0,6)){
                range=h.substring(6).trim();
                if(!range.matches("bytes=[0-9]{1,16}-[0-9]{0,16}"))throw new IOException("range");
            }
        }
        if(stopped)return;
        Response c=takeFirst(range,head);
        boolean reused=c!=null;
        if(!reused)c=CastHttp.connect(source,range,head);
        request=c;
        try{
            if(stopped)return;
            boolean partial=c.code()==206 && range!=null;
            StringBuilder h=new StringBuilder(partial?"HTTP/1.1 206 Partial Content\r\n":"HTTP/1.1 200 OK\r\n");
            for(String key:new String[]{"Content-Type","Content-Length","Content-Range","Accept-Ranges"}){
                if(!partial&&"Content-Range".equals(key))continue;
                String value=c.header(key);
                if(value!=null && value.length()<200 && value.indexOf('\r')<0 && value.indexOf('\n')<0)
                    h.append(key).append(": ").append(value).append("\r\n");
            }
            OutputStream out=s.getOutputStream();
            out.write(h.append("Connection: close\r\n\r\n").toString().getBytes("US-ASCII"));
            if(!head){
                InputStream media=reused?firstBytes:c.body().byteStream();
                byte[] b=new byte[32768];int n;
                while(!stopped&&(n=media.read(b))!=-1)out.write(b,0,n);
            }
        }finally{if(reused)firstBytes=null;request=null;c.close();}
    }
    public void run(){
        while(!stopped){
            Socket s=null;
            try{
                s=server.accept();client=s;
                if(!stopped)serve(s);
            }catch(Exception ex){
                if(!stopped && !(ex instanceof SocketException))
                    WakeService.log("DLNA 流读取 "+ex.getClass().getSimpleName());
            }finally{
                if(s!=null)try{s.close();}catch(IOException ignored){}
                client=null;
            }
        }
    }
    public void close(){
        stopped=true;
        try{server.close();}catch(IOException ignored){}
        Socket s=client;
        if(s!=null)try{s.close();}catch(IOException ignored){}
        synchronized(this){if(first!=null){first.close();first=null;firstBytes=null;}}
        Response c=request;
        if(c!=null)try{c.close();}catch(RuntimeException ignored){}
    }
}
