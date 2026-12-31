package com.dingdong.wake;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Legacy jsososo and R1-compatible QQMusicApi gateways. */
final class NativeQqMusic {
    static final String ID="qq-online", TYPE="qqapi";
    static String root(String input) throws Exception {
        String url=input.trim().replaceFirst("/+$","");
        try {
            URI u=new URI(NativeMusicSources.mediaUrl(url));
            if(u.getRawQuery()!=null || u.getHost().equalsIgnoreCase("y.qq.com") ||
               u.getHost().endsWith(".y.qq.com"))throw new IllegalArgumentException();
            return url;
        }catch(Exception e){
            throw new NativeSettings.Invalid(400,"请填写 QQ 音乐网关根地址，使用 HTTPS 或局域网 HTTP，不能填分享链接或查询参数");
        }
    }
    private static NativeSettings.Invalid unavailable(){
        return new NativeSettings.Invalid(400,"QQ 音乐网关未提供可播放的授权地址，请检查登录状态和歌曲权限");
    }
    private static String field(JSONObject o,String key){
        return o!=null&&o.opt(key) instanceof String?o.optString(key).trim():"";
    }
    // Only the configured gateway receives credentials. Media URLs never enter this method.
    private static JSONObject request(JSONObject cfg,String path,boolean legacy)throws Exception{
        String base=root(cfg.getString("url"));
        HttpURLConnection c=null;
        try{
            c=NativeHttp.open(base+path);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(2400);c.setReadTimeout(4500);
            c.setRequestProperty("Accept","application/json");
            String token=field(cfg,"token"),cookie=legacy?"":field(cfg,"qqCookie");
            if(!token.isEmpty())c.setRequestProperty("Authorization","Bearer "+token);
            if(!cookie.isEmpty()){
                if(cookie.length()>16384||!cookie.matches("[ -~]+"))
                    throw new NativeSettings.Invalid(400,"请重新扫码登录 QQ 音乐");
                c.setRequestProperty("Cookie",cookie);
            }
            int status=c.getResponseCode();
            if(status==401||status==403)
                throw new NativeSettings.Invalid(400,"网关拒绝访问，请检查访问口令和登录状态");
            if(status!=200)throw new java.io.IOException();
            JSONObject body;
            InputStream input=c.getInputStream();
            try{body=new JSONObject(new String(NativeHttp.read(input,1048576),"UTF-8"));}
            finally{input.close();}
            int code=body.optInt("code",0);
            if((legacy?body.optInt("result")!=100:code!=0&&code!=200)||body.optJSONObject("data")==null)
                throw new NativeSettings.Invalid(400,"QQ 音乐接口返回异常，请检查网关兼容性和登录状态");
            return body.getJSONObject("data");
        }catch(NativeSettings.Invalid e){throw e;}
        catch(Exception e){
            throw new NativeSettings.Invalid(400,"无法读取 QQ 音乐接口，请检查网关地址和音箱网络");
        }finally{if(c!=null)c.disconnect();}
    }
    static List<NativeNetease.Track> search(JSONObject cfg,String key)throws Exception{
        String query=URLEncoder.encode(key,"UTF-8");
        if(field(cfg,"qqCookie").isEmpty()){
            try{
                JSONObject data=request(cfg,"/search?key="+query+"&pageNo=1&pageSize=30&t=0",true);
                return tracks(cfg,data.optJSONArray("list"),false);
            }catch(NativeSettings.Invalid incompatible){
                // An unpaired R1 gateway may still serve public metadata.
            }
        }
        JSONObject data=request(cfg,"/search/search_by_type?keyword="+query+"&num=50",false);
        JSONArray rows=data.optJSONArray("song");
        if(rows==null&&data.optJSONObject("song")!=null)rows=data.optJSONObject("song").optJSONArray("items");
        return tracks(cfg,rows,true);
    }
    private static List<NativeNetease.Track> tracks(JSONObject cfg,JSONArray rows,boolean modern)throws Exception{
        if(rows==null)throw new NativeSettings.Invalid(400,"QQ 音乐接口缺少歌曲列表");
        List<NativeNetease.Track> out=new ArrayList<NativeNetease.Track>();
        for(int i=0;i<rows.length()&&out.size()<30;i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null)continue;
            String mid=field(row,"songmid");
            if(mid.isEmpty())mid=field(row,"mid");
            String title=field(row,"songname");
            if(title.isEmpty())title=field(row,"title");
            if(title.isEmpty())title=field(row,"name");
            if(!mid.matches("[A-Za-z0-9_-]{1,64}")||title.isEmpty()||title.length()>256)continue;
            String id="qq-"+cfg.getString("instance")+"-";
            if(modern){
                // Preserve nonsecret lookup parameters across queue reloads, even if IDs contain underscores.
                String media=field(row.optJSONObject("file"),"media_mid");
                if(media.isEmpty())media=field(row,"media_mid");
                int type=row.optInt("type",0);
                if(!media.matches("[A-Za-z0-9_-]{0,64}")||type<0||type>99999)continue;
                id+="r1_"+type+"_"+mid.length()+"_"+mid+media;
            }else id+=mid;
            if(id.length()>160)continue;
            StringBuilder singers=new StringBuilder();
            JSONArray artists=row.optJSONArray("singer");
            if(artists!=null)for(int j=0;j<artists.length()&&j<6;j++){
                JSONObject artist=artists.optJSONObject(j);
                if(artist==null)continue;
                if(singers.length()>0)singers.append('/');
                singers.append(artist.optString("name"));
            }
            out.add(new NativeNetease.Track(id,title,singers.toString(),"",ID));
        }
        if(out.isEmpty()&&rows.length()>0)throw new NativeSettings.Invalid(400,"歌曲列表中缺少有效的歌曲标识或名称");
        return out;
    }
    static String resolve(JSONObject cfg,NativeNetease.Track track)throws Exception{
        String prefix="qq-"+cfg.getString("instance")+"-";
        if(!track.id.startsWith(prefix))throw new NativeSettings.Invalid(409,"音乐源已更新，请重新搜索");
        String id=track.id.substring(prefix.length());
        if(id.matches("r1_[0-9]{1,5}_[0-9]{1,2}_[A-Za-z0-9_-]{1,128}")){
            String[] parts=id.split("_",4);
            int size=Integer.parseInt(parts[2]);
            if(size<1||size>64||size>parts[3].length()||parts[3].length()-size>64)
                throw new NativeSettings.Invalid(400,"歌曲标识不正确");
            return resolveR1(cfg,parts[3].substring(0,size),parts[3].substring(size),parts[1]);
        }
        if(!id.matches("[A-Za-z0-9_-]{1,64}"))throw new NativeSettings.Invalid(400,"歌曲标识不正确");
        String location=field(request(cfg,"/song/urls?id="+id,true),id);
        return location(root(cfg.getString("url")),location);
    }
    private static String location(String base,String path)throws Exception{
        if(path.isEmpty()||"null".equalsIgnoreCase(path))throw unavailable();
        try{
            URI url=new URI(base.replaceFirst("/+$","")+"/").resolve(path);
            if("http".equals(url.getScheme())&&url.getHost()!=null&&
                    url.getHost().toLowerCase(java.util.Locale.US).endsWith(".qq.com")&&url.getPort()==-1)
                url=new URI("https"+url.toString().substring(4));
            return NativeMusicSources.mediaUrl(url.toString());
        }catch(Exception e){throw unavailable();}
    }
    private static String resolveR1(JSONObject cfg,String mid,String media,String type)throws Exception{
        // Android 4.4 decodes these compressed selections through the regular music player.
        for(int quality:new int[]{14,12,13}){
            JSONObject data=request(cfg,"/song/"+mid+"/url?file_type="+quality+
                    "&song_type="+type+"&media_mid="+media,false);
            JSONArray entries=data.optJSONArray("data");
            JSONObject entry=entries!=null&&entries.length()>0?entries.optJSONObject(0):data;
            String path=field(entry,"purl");
            if(path.isEmpty()||"null".equalsIgnoreCase(path))continue;
            if(path.startsWith("https://")||path.startsWith("http://")||path.startsWith("//"))
                return location(root(cfg.getString("url")),path);
            JSONArray cdns=data.optJSONArray("sip");
            if(cdns==null||cdns.length()==0)
                cdns=request(cfg,"/song/get_cdn_dispatch",false).optJSONArray("sip");
            if(cdns!=null)for(int i=0;i<cdns.length()&&i<8;i++){
                String base=cdns.optString(i,"");
                if(!base.startsWith("https://")&&!base.startsWith("http://"))continue;
                try{return location(base,path);}catch(NativeSettings.Invalid ignored){}
            }
            throw unavailable();
        }
        throw unavailable();
    }
}
