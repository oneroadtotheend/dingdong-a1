package com.dingdong.wake;

import java.net.URI;
import java.net.HttpURLConnection;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Import the official per-source script as data, never execute remote code.
 * Its playback credential stays scoped to its own runtime; search remains separate. */
final class NativeKg2lx {
 private static NativeSettings.Invalid bad(String text){return new NativeSettings.Invalid(400,text);}
 static boolean active(JSONObject s){return s!=null&&!s.optString("lxBase").isEmpty()&&!s.optString("lxAuth").isEmpty();}
 static JSONObject prepare(JSONObject s)throws Exception{
  String link=s.has("kg2lx_script")?NativeSettings.text(s,"kg2lx_script",2048):"";
  if(link.isEmpty())return null;
  if(s.optBoolean("clear_kg2lx"))throw bad("不能同时绑定和解除 NAS 登录");
  HttpURLConnection c=null;
  try{
   URI uri=new URI(NativeMusicSources.mediaUrl(link));
   String path=uri.getRawPath();
   if(uri.getRawQuery()!=null||!path.matches("/s/[A-Za-z0-9._-]{8,512}\\.js"))
    throw bad("请从 kg2lx 账号的音源中复制完整脚本地址，格式为 /s/…js");
   String base=uri.getScheme()+"://"+uri.getRawAuthority();
   c=NativeHttp.open(link);c.setInstanceFollowRedirects(false);c.setUseCaches(false);
   c.setConnectTimeout(2200);c.setReadTimeout(3300);
   if(c.getResponseCode()!=200)throw bad("音源脚本不可用，请从 kg2lx 重新复制");
   String script;InputStream in=c.getInputStream();
   try{script=new String(NativeHttp.read(in,262144),"UTF-8");}finally{in.close();}
   Matcher m=Pattern.compile("(?m)^\\s*const\\s+TOKEN\\s*=\\s*[\"']([A-Za-z0-9_.-]{8,512})[\"']").matcher(script);
   if(!m.find()||!script.contains("/api/v1/runtime/music-url"))throw bad("未识别 kg2lx 音源格式，请检查脚本版本");
   JSONObject binding=new JSONObject().put("lxBase",base).put("lxAuth",m.group(1));
   verify(binding);return binding;
  }catch(NativeSettings.Invalid e){throw e;}
  catch(Exception e){throw bad("读取 kg2lx 音源失败，请确认音箱能连接 NAS");}
  finally{if(c!=null)c.disconnect();}
 }
 static void attach(JSONObject input,JSONObject cfg,JSONObject old,JSONObject fresh)throws Exception{
  if(input.optBoolean("clear_kg2lx"))return;
  if(fresh==null&&active(old)){
   if(!old.optString("url").equals(cfg.optString("url")))throw bad("变更搜索网关时，请重新绑定或解除原 kg2lx 音源");
   fresh=old;
  }
  if(active(fresh))cfg.put("lxBase",fresh.getString("lxBase")).put("lxAuth",fresh.getString("lxAuth"));
 }
 static void verify(JSONObject cfg)throws Exception{
  try{
   JSONObject r=NativeHttp.json(cfg.getString("lxBase")+"/api/v1/runtime/script-update",
     new JSONObject().put("version","0.3.0"),cfg.getString("lxAuth"),2100,3200);
   if(!r.has("update"))throw new java.io.IOException();
  }catch(Exception e){throw bad("kg2lx 授权验证失败，请检查 NAS 服务或重新导入音源链接");}
 }
 static JSONObject resolve(JSONObject cfg,String[] ids,NativeNetease.Track t)throws Exception{
  JSONObject payload=new JSONObject().put("hash",ids[0]).put("quality","320k")
    .put("album_audio_id",ids[1].isEmpty()?JSONObject.NULL:ids[1])
    .put("track_title",t.title).put("artist_name",t.artist);
  try{
   return NativeHttp.json(cfg.getString("lxBase")+"/api/v1/runtime/music-url",
     payload,cfg.getString("lxAuth"),3000,13000);
  }catch(Exception e){throw bad("kg2lx 未返回授权播放地址，请检查 NAS 账号、音质和歌曲权限");}
 }
}
