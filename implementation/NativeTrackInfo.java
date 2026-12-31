package com.dingdong.wake;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.util.Locale;
import java.util.concurrent.*;
import org.json.*;

/** On-demand current track metadata. Artwork and lyrics never enter the audio cache. */
final class NativeTrackInfo {
    private static final int IMAGE=768*1024, TEXT=64*1024;
    private static final ThreadPoolExecutor IO=new ThreadPoolExecutor(0,3,20L,TimeUnit.SECONDS,
            new SynchronousQueue<Runnable>(),new ThreadPoolExecutor.AbortPolicy());
    private final NativeNetease.Track track;
    private final JSONObject cfg;
    private volatile String album="",cover="",lyrics="";
    private NativeTrackInfo(NativeNetease.Track t,JSONObject c){track=t;cfg=c==null?new JSONObject():c;}

    static JSONObject load(NativeNetease.Track t,JSONObject cfg)throws Exception{
        NativeTrackInfo task=new NativeTrackInfo(t,cfg);
        Future<?> a=null,b=null;
        try{
            a=IO.submit(new Runnable(){public void run(){task.part(false);}});
            if(t.local.isEmpty())b=IO.submit(new Runnable(){public void run(){task.part(true);}});
            long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(6200);
            for(Future<?> f:new Future<?>[]{a,b})if(f!=null)
                f.get(Math.max(1L,until-System.nanoTime()),TimeUnit.NANOSECONDS);
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(TimeoutException|ExecutionException|RejectedExecutionException ignored){}
        finally{if(a!=null)a.cancel(true);if(b!=null)b.cancel(true);}
        return new JSONObject().put("id",t.id).put("album",limit(task.album,256))
                .put("cover",task.cover).put("lyrics",limit(task.lyrics,TEXT));
    }
    private static String limit(String s,int max){
        if(s==null||"null".equals(s))return "";
        return s.length()<=max?s:s.substring(0,max);
    }
    private void part(boolean words){
        try{
            if(!track.local.isEmpty()){if(!words&&track.local.startsWith("/"))local();return;}
            if("netease".equals(track.source))netease(words);
            else if(NativeNas.ID.equals(track.source))nas(words);
            else if(NativeQqMusic.ID.equals(track.source))qq(words);
            else if(NativeKugou.ID.equals(track.source))kugou(words);
        }catch(Exception ignored){} // Missing metadata must never stop or delay audio playback.
        catch(OutOfMemoryError ignored){} // Some old Android extractors allocate the whole embedded tag.
    }

    private static byte[] get(String address,String token,String cookie,int size)throws Exception{
        HttpURLConnection c=NativeHttp.open(address);
        try{
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setConnectTimeout(1700);c.setReadTimeout(2200);
            if(!token.isEmpty()&&token.matches("[!-~]{1,4096}"))c.setRequestProperty("Authorization","Bearer "+token);
            if(!cookie.isEmpty()&&cookie.matches("[ -~]{1,16384}"))c.setRequestProperty("Cookie",cookie);
            if(c.getResponseCode()!=200||c.getContentLength()>size)throw new IOException();
            InputStream in=c.getInputStream();
            try{return NativeHttp.read(in,size);}finally{in.close();}
        }finally{c.disconnect();}
    }
    private static JSONObject json(String url,String token,String cookie)throws Exception{
        return new JSONObject(new String(get(url,token,cookie,256*1024),"UTF-8"));
    }
    private static String image(byte[] bytes)throws Exception{
        if(bytes==null||bytes.length==0||bytes.length>IMAGE)return "";
        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        int side=Math.max(opts.outWidth,opts.outHeight);
        if(side>8192||Math.min(opts.outWidth,opts.outHeight)<1)return "";
        opts.inJustDecodeBounds=false;opts.inPreferredConfig=Bitmap.Config.RGB_565;
        opts.inSampleSize=1;
        while(side/opts.inSampleSize>384)opts.inSampleSize*=2;
        Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        if(bitmap==null)return "";
        try{
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            if(!bitmap.compress(Bitmap.CompressFormat.JPEG,82,out)||out.size()>112*1024)return "";
            return "data:image/jpeg;base64,"+Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP);
        }finally{bitmap.recycle();}
    }

    private void local()throws Exception{
        String root=cfg.optString("path");
        if(!root.startsWith("/"))return;
        File file=new File(track.local).getCanonicalFile(),parent=file.getParentFile();
        if(parent==null||!file.getPath().startsWith(new File(root).getCanonicalPath()+"/")||!file.isFile())return;
        String name=file.getName();int pos=name.lastIndexOf('.');
        if(pos<1)return;
        String stem=name.substring(0,pos);
        for(String ext:new String[]{".lrc",".LRC"}){
            File sibling=new File(parent,stem+ext);
            if(!regular(sibling,TEXT))continue;
            byte[] raw=readFile(sibling,TEXT);
            String value=new String(raw,"UTF-8");
            if(value.indexOf('\ufffd')>=0)value=new String(raw,"GB18030");
            lyrics=value.replace("\ufeff","");break;
        }
        MediaMetadataRetriever r=new MediaMetadataRetriever();
        try{
            r.setDataSource(file.getPath());
            album=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            cover=image(r.getEmbeddedPicture());
        }catch(Exception ignored){}finally{r.release();}
        if(cover.isEmpty())for(String art:new String[]{stem+".jpg",stem+".png","cover.jpg","cover.png","folder.jpg"}){
            File sibling=new File(parent,art);
            if(regular(sibling,IMAGE))cover=image(readFile(sibling,IMAGE));
            if(!cover.isEmpty())break;
        }
    }
    private static boolean regular(File file,int max)throws Exception{
        return file.getCanonicalFile().equals(file)&&file.isFile()&&file.length()>0&&file.length()<=max;
    }
    private static byte[] readFile(File file,int max)throws Exception{
        FileInputStream in=new FileInputStream(file);
        try{return NativeHttp.read(in,max);}finally{in.close();}
    }
    private void art(String base,String ref,String cdn)throws Exception{
        if(ref.isEmpty()||ref.length()>2048)return;
        URI origin=new URI(base+"/"),u=origin.resolve(new URI(ref));
        if(u.getHost()==null||u.getRawUserInfo()!=null||u.getRawFragment()!=null)return;
        boolean same=origin.getHost().equalsIgnoreCase(u.getHost())&&origin.getPort()==u.getPort()&&origin.getScheme().equals(u.getScheme());
        if(!same){
            String host=u.getHost().toLowerCase(Locale.US);
            if(!host.endsWith(cdn)||u.getPort()!=-1||!("http".equals(u.getScheme())||"https".equals(u.getScheme())))return;
            if("http".equals(u.getScheme()))u=new URI("https"+u.toString().substring(4));
        }
        // Never forward a login or access token to an image URL from a metadata record.
        cover=image(get(u.toString(),"","",IMAGE));
    }
    private void netease(boolean words)throws Exception{
        if(!track.id.matches("[0-9]{1,20}"))return;
        String root=NativeSettings.endpoint(cfg.optString("neteaseBase"),false,false);
        JSONObject r=json(root+(words?"/lyric?id=":"/song/detail?ids=")+track.id,"",cfg.optString("neteaseCookie"));
        if(words){lyrics=r.getJSONObject("lrc").optString("lyric");return;}
        JSONObject song=r.getJSONArray("songs").getJSONObject(0);
        if(!track.id.equals(song.optString("id",track.id)))return;
        JSONObject al=song.optJSONObject("al");if(al==null)al=song.getJSONObject("album");
        album=al.optString("name");
        String ref=al.optString("picUrl");
        if(!ref.isEmpty()&&!ref.contains("?")&&ref.contains(".music.126.net/"))ref+="?param=320y320";
        art(root,ref,".music.126.net");
    }
    private String suffix(String prefix){
        String instance=cfg.optString("instance"),start=prefix+"-"+instance+"-";
        return !instance.isEmpty()&&track.id.startsWith(start)?track.id.substring(start.length()):"";
    }
    private static String encode(String value)throws Exception{return URLEncoder.encode(value,"UTF-8");}
    private JSONObject nasCall(String method,String args)throws Exception{
        return json(NativeNas.endpoint(cfg,method)+args,"","").getJSONObject("subsonic-response");
    }
    private void nas(boolean words)throws Exception{
        String id=suffix("nas");if(!id.matches("[A-Za-z0-9_-]{1,80}"))return;
        if(!words){
            JSONObject song=nasCall("getSong","&id="+id).getJSONObject("song");
            album=song.optString("album");
            String key=song.optString("coverArt");
            if(!key.isEmpty())cover=image(get(NativeNas.endpoint(cfg,"getCoverArt")+"&id="+encode(key)+"&size=320","","",IMAGE));
            return;
        }
        try{
            JSONObject data=nasCall("getLyricsBySongId","&id="+id).getJSONObject("lyricsList")
                    .getJSONArray("structuredLyrics").getJSONObject(0);
            JSONArray rows=data.getJSONArray("line");StringBuilder out=new StringBuilder();
            for(int i=0;i<rows.length()&&i<1600&&out.length()<TEXT;i++){
                JSONObject row=rows.getJSONObject(i);long ms=row.optLong("start",-1);
                if(ms>=0)out.append(String.format(Locale.US,"[%02d:%02d.%03d]",ms/60000,ms/1000%60,ms%1000));
                out.append(row.optString("value")).append('\n');
            }
            lyrics=out.toString();
        }catch(Exception ignored){}
        if(lyrics.isEmpty())lyrics=nasCall("getLyrics","&artist="+encode(track.artist)+"&title="+encode(track.title))
                .getJSONObject("lyrics").optString("value");
    }
    private void qq(boolean words)throws Exception{
        String mid=suffix("qq");
        if(mid.startsWith("r1_")){
            String[] parts=mid.split("_",4);
            mid=parts[3].substring(0,Integer.parseInt(parts[2]));
        }
        if(!mid.matches("[A-Za-z0-9_-]{1,64}"))return;
        String base=NativeQqMusic.root(cfg.getString("url"));
        JSONObject r=json(base+(words?"/lyric?songmid=":"/song?songmid=")+mid,cfg.optString("token"),cfg.optString("qqCookie"));
        JSONObject data=r.getJSONObject("data");
        if(words){lyrics=data.optString("lyric");return;}
        JSONObject song=data.optJSONObject("track_info");if(song==null)song=data;
        JSONObject al=song.optJSONObject("album");
        album=al==null?song.optString("albumname"):al.optString("name");
        String ref=al==null?song.optString("picUrl"):al.optString("picUrl");
        String key=al==null?song.optString("albummid"):al.optString("mid");
        if(ref.isEmpty()&&key.matches("[a-zA-Z0-9_-]{1,64}"))ref="https://y.gtimg.cn/music/photo_new/T002R300x300M000"+key+".jpg";
        art(base,ref,".gtimg.cn");
    }
    private void kugou(boolean words)throws Exception{
        if(!NativeKugou.owns(cfg,track))return;
        String hash=suffix("kg").split("_")[0],base=NativeKugou.root(cfg.getString("url")),token=cfg.optString("token");
        String query=encode(track.artist+" "+track.title);
        if(words){
            JSONObject r=json(base+"/search/lyric?keywords="+query+"&hash="+hash,token,"");
            JSONObject candidate=r.getJSONArray("candidates").getJSONObject(0);
            if(!hash.equalsIgnoreCase(candidate.optString("hash",hash)))return;
            JSONObject row=json(base+"/lyric?id="+encode(candidate.getString("id"))+"&accesskey="+encode(candidate.getString("accesskey"))+"&fmt=lrc",token,"");
            lyrics=new String(Base64.decode(row.getString("content"),Base64.DEFAULT),"UTF-8");
            return;
        }
        JSONArray rows=json(base+"/search?keywords="+query+"&type=song&pagesize=10",token,"").getJSONObject("data").getJSONArray("lists");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(!hash.equalsIgnoreCase(row.optString("FileHash")))continue;
            album=row.optString("AlbumName");
            art(base,row.optString("Image",row.optString("img")).replace("{size}","320"),".kugou.com");
            return;
        }
    }
}
