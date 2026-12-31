package com.dingdong.wake;

import java.io.*;
import java.net.*;
import java.util.UUID;
import org.json.*;

/** One short-lived, authenticated QR challenge. No account secrets in UI responses. */
final class NativeMusicLogin {
    interface Store {
        JSONObject config(boolean net,String url,int revision)throws Exception;
        int save(boolean net,String url,int revision,String credential)throws Exception;
    }
    private final Store store;
    private Session current;
    NativeMusicLogin(Store store){this.store=store;}
    private static final class Session {
        final String id=UUID.randomUUID().toString();
        final boolean net;
        final String root,method;
        final int revision;
        final long until=android.os.SystemClock.elapsedRealtime()+120000L;
        String key;
        boolean busy;
        Session(String provider,String root,int revision){
            this.root=root;this.revision=revision;net=provider.equals("netease");
            method=provider.equals("wechat")?"wx":"qq";
        }
        long left(){return Math.max(0,(until-android.os.SystemClock.elapsedRealtime()+999)/1000);}
        JSONObject state(String state)throws Exception{
            return new JSONObject().put("session",id).put("state",state).put("expires_in",left());
        }
    }
    private static NativeSettings.Invalid invalid(String message){return new NativeSettings.Invalid(400,message);}
    private static String encode(String value)throws Exception{return URLEncoder.encode(value,"UTF-8");}
    private static JSONObject get(Session s,String path,JSONObject config)throws Exception{
        HttpURLConnection c=null;
        try{
            c=NativeHttp.open(s.root+path);
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setConnectTimeout(3200);c.setReadTimeout(5200);
            c.setRequestProperty("Cache-Control","no-store");
            c.setRequestProperty("Accept","application/json");
            if(!s.net&&!config.optString("token").isEmpty())c.setRequestProperty("Authorization","Bearer "+config.getString("token"));
            int code=c.getResponseCode();
            if(code==401||code==403)throw invalid("网关拒绝访问，请检查服务地址和访问口令。");
            if(code==404||code==405)throw invalid(s.net?"网关没有网易云扫码接口。":"此 QQ 网关不支持扫码，请使用支持 /login/qrcode 的网关。");
            if(code!=200)throw invalid("扫码接口返回 HTTP "+code+"，请检查音乐服务。");
            InputStream in=c.getInputStream();
            try{return new JSONObject(new String(NativeHttp.read(in,393216),"UTF-8"));}finally{in.close();}
        }catch(NativeSettings.Invalid e){throw e;}
        catch(JSONException e){throw invalid("扫码接口未返回有效数据，请检查网关版本。");}
        catch(Exception e){throw invalid("音箱无法连接"+(s.net?"网易云":"QQ 音乐")+"网关，请检查服务地址和音箱所在网络。");}
        finally{if(c!=null)c.disconnect();}
    }
    private static String image(String input)throws Exception{
        String raw=input.trim();
        if(raw.startsWith("data:")){
            int comma=raw.indexOf(',');
            if(comma<1||!raw.substring(0,comma).matches("(?i)data:image/(png|jpeg|jpg|gif);base64"))
                throw invalid("网关二维码格式不支持。");
            raw=raw.substring(comma+1);
        }
        raw=raw.replace("\n","").replace("\r","");
        if(raw.length()<24||raw.length()>360000)throw invalid("网关未返回有效二维码。");
        for(int i=0;i<raw.length();i++){
            char ch=raw.charAt(i);
            if(!(ch>='0'&&ch<='9'||ch>='a'&&ch<='z'||ch>='A'&&ch<='Z'||ch=='+'||ch=='/'||ch=='='))
                throw invalid("网关二维码内容无效。");
        }
        String format=raw.startsWith("iVBORw0KGgo")?"png":raw.startsWith("/9j/")?"jpeg":raw.startsWith("R0lGOD")?"gif":null;
        if(format==null)throw invalid("二维码图片格式不支持。");
        return "data:image/"+format+";base64,"+raw;
    }
    private static JSONObject data(JSONObject body)throws Exception{
        JSONObject o=body.optJSONObject("data");
        if(o==null)throw invalid("网关没有返回扫码数据，请检查网关兼容性。");
        return o;
    }
    private static String identifier(JSONObject o,String name)throws Exception{
        if(!(o.opt(name) instanceof String)||o.optString(name).trim().isEmpty()||o.optString(name).length()>2048)
            throw invalid("未取得有效的扫码标识，请刷新。");
        return o.getString(name);
    }
    private JSONObject start(JSONObject p)throws Exception{
        NativeSettings.keys(p,"action","provider","revision","url");
        String provider=NativeSettings.text(p,"provider",16);
        if(!provider.equals("netease")&&!provider.equals("qq")&&!provider.equals("wechat"))throw invalid("不支持的扫码方式。");
        if(!(p.opt("revision") instanceof Integer))throw invalid("请刷新音乐配置。");
        String root=NativeSettings.text(p,"url",1024);
        if(root.isEmpty())throw invalid("请先保存音乐源地址。");
        root=provider.equals("netease")?NativeSettings.endpoint(root,false,false):NativeQqMusic.root(root);
        Session s=new Session(provider,root,p.getInt("revision"));
        JSONObject cfg=store.config(s.net,s.root,s.revision);
        synchronized(this){current=s;}
        try{
            String picture;
            if(s.net){
                JSONObject k=data(get(s,"/login/qr/key?noCookie=true&timestamp="+System.currentTimeMillis(),cfg));
                s.key=identifier(k,"unikey");
                picture=image(data(get(s,"/login/qr/create?key="+encode(s.key)+"&qrimg=true&timestamp="+System.currentTimeMillis(),cfg)).optString("qrimg"));
            }else{
                JSONObject q=data(get(s,"/login/qrcode/"+s.method,cfg));
                s.key=identifier(q,"identifier");picture=image(q.optString("img"));
            }
            synchronized(this){
                if(current!=s)return s.state("cancelled");
                return s.state("waiting").put("image",picture);
            }
        }catch(Exception e){synchronized(this){if(current==s)current=null;}throw e;}
    }
    private static String netCookie(JSONObject o)throws Exception{
        String raw=o.optString("cookie");
        boolean member=false;
        StringBuilder cookie=new StringBuilder();
        if(raw.length()>32768)throw invalid("账号凭据过长，未修改原有登录状态。");
        for(String part:raw.split(";")){
            String v=part.trim();
            int equal=v.indexOf('=');
            if(equal<=0||equal==v.length()-1)continue;
            String name=v.substring(0,equal);
            if(!name.matches("MUSIC_U|MUSIC_A|__csrf|NMTID|MUSIC_R_T|MUSIC_T|MUSIC_C_T|__remember_me"))continue;
            if(name.equals("MUSIC_U"))member=true;
            if(cookie.length()>0)cookie.append("; ");
            cookie.append(v);
        }
        if(!member)throw invalid("网易云未返回有效会员账号登录态，原配置已保留。请重新扫码。");
        return cookie.toString();
    }
    private static String qqCookie(JSONObject o)throws Exception{
        if(o==null||o.isNull("musicid")||o.isNull("musickey")||o.optString("musicid").isEmpty()||o.optString("musickey").isEmpty())
            throw invalid("QQ 网关未返回有效凭据，原登录状态已保留。");
        StringBuilder cookie=new StringBuilder();
        for(String name:new String[]{"musicid","musickey","openid","refresh_token","access_token","expired_at","unionid","str_musicid","refresh_key","encrypt_uin","login_type"}){
            if(o.isNull(name)||o.optString(name).isEmpty())continue;
            String v=o.getString(name);
            if(v.length()>4096||!v.matches("[!-~]+")||v.indexOf(';')>=0)throw invalid("QQ 登录凭据格式错误。");
            if(cookie.length()>0)cookie.append("; ");
            cookie.append(name).append('=').append(v);
        }
        if(cookie.length()>16384)throw invalid("QQ 登录凭据过长。");
        return cookie.toString();
    }
    static String qqState(JSONObject d)throws Exception{
        Object v=d.opt("event");if(v instanceof JSONArray)v=((JSONArray)v).opt(0);
        String event=String.valueOf(v);
        if(event.equals("0")||event.equals("405")||event.equalsIgnoreCase("DONE"))
            return d.optBoolean("done")?"success":"scanned";
        if(event.equals("67")||event.equals("404")||event.equalsIgnoreCase("CONF"))return "scanned";
        if(event.equals("66")||event.equals("408")||event.equalsIgnoreCase("SCAN"))return "waiting";
        if(event.equals("65")||event.equals("402")||event.equalsIgnoreCase("TIMEOUT"))return "expired";
        if(event.equals("68")||event.equals("403")||event.equalsIgnoreCase("REFUSE"))return "cancelled";
        throw invalid("QQ 网关未返回有效扫码状态，请刷新二维码。");
    }
    JSONObject handle(JSONObject p)throws Exception{
        String action=NativeSettings.text(p,"action",12);
        if(action.equals("start"))return start(p);
        NativeSettings.keys(p,"action","session");
        if(!action.equals("check")&&!action.equals("cancel"))throw invalid("扫码操作不支持。");
        Session s;
        synchronized(this){
            s=current;
            if(s==null||!s.id.equals(NativeSettings.text(p,"session",64)))return new JSONObject().put("state","expired");
            if(action.equals("cancel")){current=null;return s.state("cancelled");}
            if(s.left()==0){current=null;return s.state("expired");}
            if(s.busy)throw new NativeSettings.Invalid(409,"正在确认登录状态。");
            s.busy=true;
        }
        try{
            JSONObject cfg=store.config(s.net,s.root,s.revision);
            String state,credential=null;
            if(s.net){
                JSONObject r=get(s,"/login/qr/check?noCookie=true&key="+encode(s.key)+"&timestamp="+System.currentTimeMillis(),cfg);
                switch(r.optInt("code")){
                    case 800:state="expired";break;
                    case 801:state="waiting";break;
                    case 802:state="scanned";break;
                    case 803:state="success";credential=netCookie(r);break;
                    default:throw invalid("网易云未返回有效扫码状态，请刷新二维码。");
                }
            }else{
                JSONObject r=data(get(s,"/login/qrcode/"+s.method+"/status?identifier="+encode(s.key),cfg));
                state=qqState(r);
                if(state.equals("success"))credential=qqCookie(r.optJSONObject("credential"));
            }
            synchronized(this){
                if(s!=current)return s.state("cancelled");
                if(s.left()==0){current=null;return s.state("expired");}
                if(credential!=null){
                    current=null;
                    int revision=store.save(s.net,s.root,s.revision,credential);
                    return s.state("success").put("revision",revision).put("login_configured",true);
                }
                if(state.equals("expired")||state.equals("cancelled"))current=null;
                return s.state(state);
            }
        }finally{synchronized(this){s.busy=false;}}
    }
}
