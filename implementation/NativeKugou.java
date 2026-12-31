package com.dingdong.wake;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** KuGouMusicApi gateway. The gateway manages the user's provider session. */
final class NativeKugou {
    static final String ID="kugou-online", TYPE="kugouapi";

    static String root(String input)throws Exception {
        try{
            String base=NativeMusicSources.mediaUrl(input.trim().replaceFirst("/+$",""));
            URI uri=new URI(base);
            String host=uri.getHost().toLowerCase(Locale.US);
            if(uri.getRawQuery()!=null||host.equals("kugou.com")||host.endsWith(".kugou.com"))
                throw new IllegalArgumentException();
            return base;
        }catch(Exception e){
            throw new NativeSettings.Invalid(400,"请填写酷狗网关根地址，使用 HTTPS 或局域网 HTTP，不要填分享链接或查询参数");
        }
    }

    private static NativeSettings.Invalid authError(){
        return new NativeSettings.Invalid(400,"请检查酷狗网关访问口令，并确认网关已配置酷狗账号登录状态");
    }
    private static NativeSettings.Invalid unavailable(){
        return new NativeSettings.Invalid(400,"酷狗网关未提供可播放的授权地址，请检查登录状态和歌曲权限");
    }
    private static JSONObject request(JSONObject cfg,String path)throws Exception {
        String base=root(cfg.getString("url")),token=cfg.optString("token","").trim();
        if(token.length()>4096||!token.matches("[!-~]*"))throw authError();
        JSONObject body;
        try{
            // NativeHttp.json does not follow redirects or attach the token to media requests.
            body=NativeHttp.json(base+path,null,token,2400,4500);
        }catch(IOException e){
            if("HTTP 401".equals(e.getMessage())||"HTTP 403".equals(e.getMessage()))throw authError();
            throw new NativeSettings.Invalid(400,"无法连接酷狗网关，请检查地址、接口和音箱网络");
        }catch(Exception e){
            throw new NativeSettings.Invalid(400,"请检查酷狗网关是否兼容 KuGouMusicApi");
        }
        int error=body.optInt("error_code",0),code=body.optInt("code",0);
        if(error==152||code==152||code==401||code==403)throw authError();
        if(error!=0||body.optInt("status",1)==0||(code!=0&&code!=200))
            throw new NativeSettings.Invalid(400,"酷狗接口返回错误，请检查网关登录状态和账号权限");
        return body;
    }
    private static String field(JSONObject row,String... names){
        for(String name:names){
            Object value=row.opt(name);
            if(value instanceof String||value instanceof Number){
                String s=value.toString().trim();
                if(!s.isEmpty()&&!"null".equalsIgnoreCase(s))return s;
            }
        }
        return "";
    }
    private static String label(String s){
        return s.replaceAll("(?i)</?em>","").replaceAll("\\p{Cntrl}"," ").trim();
    }
    static List<NativeNetease.Track> search(JSONObject cfg,String key)throws Exception {
        List<NativeNetease.Track> out=new ArrayList<NativeNetease.Track>();
        String query=key.trim();
        if(query.isEmpty())return out;
        JSONObject body=request(cfg,"/search?keywords="+URLEncoder.encode(query,"UTF-8")+"&type=song&page=1&pagesize=30");
        JSONObject data=body.optJSONObject("data");
        if(data==null)data=body;
        JSONArray rows=data.optJSONArray("lists");
        if(rows==null)rows=data.optJSONArray("list");
        if(rows==null)rows=data.optJSONArray("info");
        if(rows==null)throw new NativeSettings.Invalid(400,"酷狗搜索结果缺少歌曲列表，请检查网关和账号授权");
        String prefix="kg-"+cfg.getString("instance")+"-";
        HashSet<String> seen=new HashSet<String>();
        for(int i=0;i<rows.length()&&out.size()<30;i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null)continue;
            String hash=field(row,"FileHash","filehash","file_hash","hash","Hash");
            String title=label(field(row,"SongName","songname","song_name","AudioName","audio_name","title"));
            String artist=label(field(row,"SingerName","singername","singer_name","AuthorName","author_name","artist"));
            if(title.isEmpty()){
                String file=label(field(row,"FileName","filename","file_name"));
                int sep=file.indexOf(" - ");
                if(sep>0&&artist.isEmpty())artist=file.substring(0,sep);
                title=(sep<0?file:file.substring(sep+3)).trim();
            }
            if(!hash.matches("[A-Fa-f0-9]{32}")||title.isEmpty()||title.length()>256||artist.length()>256)continue;
            String audio=field(row,"AlbumAudioID","AlbumAudioId","album_audio_id");
            String album=field(row,"AlbumID","AlbumId","album_id");
            String id=prefix+hash+"_"+(audio.matches("[0-9]{1,20}")?audio:"")+"_"+(album.matches("[0-9]{1,20}")?album:"");
            if(id.length()>160||!seen.add(id))continue;
            out.add(new NativeNetease.Track(id,title,artist,"",ID));
        }
        if(out.isEmpty()&&rows.length()>0)throw new NativeSettings.Invalid(400,"酷狗歌曲缺少有效标识或名称");
        return out;
    }
    static boolean owns(JSONObject cfg,NativeNetease.Track track){
        if(cfg==null||track==null||!ID.equals(track.source)||!track.local.isEmpty()||cfg.optString("instance").isEmpty())return false;
        String prefix="kg-"+cfg.optString("instance")+"-";
        return track.id.startsWith(prefix)&&track.id.substring(prefix.length()).matches("[a-fA-F0-9]{32}_[0-9]{0,20}_[0-9]{0,20}");
    }
    // This origin serves the gateway's original HTTP links. Its TLS certificate
    // does not cover the hostname. Never rewrite an HTTPS link to HTTP.
    static boolean originalCdn(URI uri) {
        return "http".equals(uri.getScheme()) && uri.getPort()==-1 &&
            "fs.youthandroid2.kugou.com".equalsIgnoreCase(uri.getRawAuthority()) &&
            uri.getRawPath()!=null && uri.getRawPath().length()>1 &&
            uri.getRawFragment()==null && uri.toString().length()<=4096;
    }
    static String resolve(JSONObject cfg,NativeNetease.Track track)throws Exception {
        if(!owns(cfg,track))throw new NativeSettings.Invalid(409,"酷狗音乐源已更新，请重新搜索");
        String[] ids=track.id.substring(("kg-"+cfg.getString("instance")+"-").length()).split("_",-1);
        String path="/song/url?hash="+ids[0];
        if(!ids[1].isEmpty())path+="&album_audio_id="+ids[1];
        if(!ids[2].isEmpty())path+="&album_id="+ids[2];
        JSONObject response=NativeKg2lx.active(cfg)?NativeKg2lx.resolve(cfg,ids,track):request(cfg,path);
        JSONObject data=response.optJSONObject("data");
        if(data==null)data=response;
        if(data.optInt("is_free_part",0)==1||data.optInt("is_preview",0)==1)throw unavailable();
        JSONArray urls=data.optJSONArray("url");
        if(urls==null)urls=new JSONArray().put(field(data,"url","play_url"));
        URI base=new URI(root(cfg.getString("url"))+"/");
        for(int i=0;i<urls.length()&&i<8;i++){
            if(!(urls.opt(i) instanceof String))continue;
            String pathOrUrl=urls.optString(i).trim();
            if(pathOrUrl.isEmpty()||"null".equalsIgnoreCase(pathOrUrl))continue;
            try{
                URI entry=new URI(pathOrUrl);
                if(NativeKg2lx.active(cfg)&&!entry.isAbsolute())continue;
                URI uri=base.resolve(entry);
                if (NativeKg2lx.active(cfg) && originalCdn(uri)) return uri.toString();
                String host=uri.getHost();
                if(host!=null&&(host.toLowerCase(Locale.US).endsWith(".kugou.com")||host.toLowerCase(Locale.US).endsWith(".kugou.net"))&&"http".equals(uri.getScheme())&&uri.getPort()==-1)
                    uri=new URI("https"+uri.toString().substring(4));
                return NativeMusicSources.mediaUrl(uri.toString());
            }catch(Exception ignored){}
        }
        throw unavailable();
    }
}
