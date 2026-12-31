package com.dingdong.wake;

import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Navidrome / Subsonic library. Issue fresh credentials per call, never index a signed URL. */
final class NativeNas {
    static final String ID="nas-library", TYPE="navidrome";
    static JSONObject configure(JSONObject input,JSONObject old)throws Exception{
        String url=NativeSettings.endpoint(NativeSettings.text(input,"url",1024),false,false);
        String user=NativeSettings.text(input,"username",128);
        Object rate=input.opt("bitrate"),pass=input.opt("password");
        if(user.isEmpty()||!(pass instanceof String)||!Arrays.asList(128,192,256,320).contains(rate))
            throw new NativeSettings.Invalid(400,"请填写 NAS 用户名并选择转码码率");
        String password=(String)pass;
        boolean same=old!=null&&url.equals(old.optString("url"))&&user.equals(old.optString("username"));
        if(same&&password.isEmpty())password=old.optString("password");
        if(password.isEmpty()||password.length()>1024||password.indexOf('\n')>=0||password.indexOf('\r')>=0)
            throw new NativeSettings.Invalid(400,"请填写 NAS 密码，更换地址或用户后需重新输入");
        boolean keep=same&&password.equals(old.optString("password"))&&old.optInt("bitrate")==((Integer)rate);
        return new JSONObject().put("url",url).put("username",user).put("password",password).put("bitrate",rate)
            .put("instance",keep?old.getString("instance"):UUID.randomUUID().toString());
    }
    private static String enc(String v)throws Exception{return URLEncoder.encode(v,"UTF-8");}
    static String endpoint(JSONObject cfg,String method)throws Exception{
        String salt=UUID.randomUUID().toString().replace("-","");
        byte[] bytes=MessageDigest.getInstance("MD5").digest((cfg.getString("password")+salt).getBytes("UTF-8"));
        StringBuilder token=new StringBuilder();
        for(byte b:bytes)token.append(String.format(Locale.US,"%02x",b&255));
        return cfg.getString("url")+"/rest/"+method+".view?u="+enc(cfg.getString("username"))+
            "&s="+salt+"&t="+token+"&v=1.16.1&c=DingDongA1&f=json";
    }
    private static JSONObject call(JSONObject cfg,String method,String args)throws Exception{
        JSONObject result;
        try{
            result=NativeHttp.json(endpoint(cfg,method)+args,null,null,2400,5000).getJSONObject("subsonic-response");
        }catch(Exception e){
            throw new NativeSettings.Invalid(400,"无法连接 NAS，请检查 Navidrome 服务地址及音箱网络");
        }
        if(!"ok".equals(result.optString("status")))
            throw new NativeSettings.Invalid(400,"NAS 验证失败，请检查账号密码与曲库权限");
        return result;
    }
    static JSONObject test(JSONObject cfg)throws Exception{
        call(cfg,"ping","");
        return new JSONObject().put("connected",true);
    }
    static List<NativeNetease.Track> search(JSONObject cfg,String key)throws Exception{
        boolean random=key.isEmpty();
        JSONObject response=random?call(cfg,"getRandomSongs","&size=30"):
            call(cfg,"search3","&query="+enc(key)+"&songCount=30&albumCount=0&artistCount=0");
        JSONObject group=response.optJSONObject(random?"randomSongs":"searchResult3");
        JSONArray rows=group==null?null:group.optJSONArray("song");
        List<NativeNetease.Track> out=new ArrayList<NativeNetease.Track>();
        for(int i=0;rows!=null&&i<rows.length()&&out.size()<30;i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null||!row.optString("id").matches("[A-Za-z0-9_-]{1,80}")||row.optString("title").isEmpty())continue;
            out.add(new NativeNetease.Track("nas-"+cfg.getString("instance")+"-"+row.getString("id"),
                row.getString("title"),row.optString("artist"),"",ID));
        }
        return out;
    }
    static String resolve(JSONObject cfg,NativeNetease.Track t)throws Exception{
        String prefix="nas-"+cfg.getString("instance")+"-";
        if(!t.id.startsWith(prefix))throw new NativeSettings.Invalid(409,"NAS 配置已改变，请重新搜索");
        return endpoint(cfg,"stream")+"&id="+enc(t.id.substring(prefix.length()))+"&format=mp3&maxBitRate="+cfg.getInt("bitrate");
    }
}
