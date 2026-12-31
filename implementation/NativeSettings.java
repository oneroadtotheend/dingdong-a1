package com.dingdong.wake;
import android.content.Context;import android.util.AtomicFile;import org.json.*;import java.io.*;import java.net.*;import java.util.*;
/** Private persisted device configuration with masked reads and revision checks. */
public final class NativeSettings {
 private final AtomicFile file;
 public static final class Invalid extends Exception{public final int code;public Invalid(int code,String message){super(message);this.code=code;}}
 public NativeSettings(Context context){file=new AtomicFile(new File(context.getFilesDir(),"native-config.json"));}
 public synchronized JSONObject read()throws Exception{InputStream in=file.openRead();try{return new JSONObject(new String(NativeHttp.read(in,65536),"UTF-8"));}finally{in.close();}}
 public synchronized void write(JSONObject config)throws Exception{FileOutputStream out=null;try{out=file.startWrite();out.write(config.toString().getBytes("UTF-8"));file.finishWrite(out);out=null;}finally{if(out!=null)file.failWrite(out);}}
 static JSONObject object(JSONObject root,String key)throws Invalid{Object v=root.opt(key);if(!(v instanceof JSONObject))throw new Invalid(400,"配置字段不完整");return (JSONObject)v;}
 static void keys(JSONObject o,String... names)throws Invalid{Set<String> allowed=new HashSet<String>(Arrays.asList(names));Iterator<String> i=o.keys();while(i.hasNext())if(!allowed.contains(i.next()))throw new Invalid(400,"包含未知配置项");}
 static String text(JSONObject o,String key,int max)throws Invalid{Object v=o.opt(key);if(!(v instanceof String))throw new Invalid(400,"文本格式不正确");String s=((String)v).trim();if(s.length()>max||s.matches("(?s).*[\\x00-\\x1f\\x7f].*"))throw new Invalid(400,"文本长度或格式不正确");return s;}
 static boolean bool(JSONObject o,String key)throws Invalid{Object v=o.opt(key);if(!(v instanceof Boolean))throw new Invalid(400,"开关必须是布尔值");return (Boolean)v;}
 static boolean local(String host){if(host==null)return false;if(host.equals("localhost")||host.equals("127.0.0.1")||host.equals("::1"))return true;String[] a=host.split("\\.");if(a.length!=4)return false;int[] n=new int[4];try{for(int i=0;i<4;i++){if(!a[i].matches("[0-9]{1,3}"))return false;n[i]=Integer.parseInt(a[i]);if(n[i]>255)return false;}}catch(Exception e){return false;}return n[0]==10||n[0]==192&&n[1]==168||n[0]==172&&n[1]>=16&&n[1]<=31||n[0]==100&&n[1]>=64&&n[1]<=127||n[0]==127;}
 static String endpoint(String s,boolean cloud,boolean optional)throws Invalid{if(s.length()==0){if(optional)return s;throw new Invalid(400,"服务地址不能为空");}try{URI u=new URI(s);if(u.getHost()==null||u.getRawUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null||u.getPort()==0||u.getPort()>65535||u.getPort()<-1)throw new Exception();if(!"https".equals(u.getScheme())&&!("http".equals(u.getScheme())&&!cloud&&local(u.getHost())))throw new Exception();while(s.endsWith("/"))s=s.substring(0,s.length()-1);return s;}catch(Exception e){throw new Invalid(400,cloud?"云端接口须为 HTTPS 地址":"服务地址须为 HTTPS 或局域网 HTTP 地址");}}
 static void secret(JSONObject patch,String key,JSONObject target,String destination,String clear,int max)throws Exception{String value=text(patch,key,max);boolean erase=bool(patch,clear);if(erase&&value.length()>0)throw new Invalid(400,"不能同时填写和清除密钥");if(erase)target.put(destination,"");else if(value.length()>0)target.put(destination,value);}
 public static JSONObject publicValue(JSONObject config)throws Exception{
  JSONObject original=config.optJSONObject("llm");if(original==null)original=new JSONObject();JSONObject llm=new JSONObject().put("enabled",original.optBoolean("enabled")).put("base_url",original.optString("base_url")).put("model",original.optString("model")).put("key_configured",original.optString("api_key").length()>0);
  JSONObject previous=config.optJSONObject("neteasePrevious");
  JSONObject music=new JSONObject().put("api_url",config.optString("neteaseBase"))
    .put("cookie_configured",!config.optString("neteaseCookie").isEmpty())
    .put("previous_url",previous==null?"":previous.optString("base"));
  return new JSONObject().put("revision",config.optInt("webRevision",0)).put("llm",llm).put("device",new JSONObject().put("backend_url",config.optString("backendUrl")).put("token_configured",config.optString("deviceToken").length()>0).put("speech_admin_url",config.optString("speechAdminUrl")).put("admin_key_configured",config.optString("speechAdminToken").length()>0)).put("music",music);
 }
 // An inactive login is never used by the player. Only an explicit restore
 // for the exact original endpoint may make it active again.
 private static void musicSettings(JSONObject next,JSONObject p)throws Exception{
  keys(p,"api_url","cookie","clear_cookie","keep_previous","restore_previous");
  String base=endpoint(text(p,"api_url",1024),false,false);
  String oldBase=next.optString("neteaseBase"),oldCookie=next.optString("neteaseCookie");
  String supplied=text(p,"cookie",16384);
  boolean clear=bool(p,"clear_cookie"),keep=p.has("keep_previous")&&bool(p,"keep_previous");
  boolean restore=p.has("restore_previous")&&bool(p,"restore_previous");
  boolean changed=!base.equals(oldBase);
  JSONObject previous=next.optJSONObject("neteasePrevious");
  if(clear&&(!supplied.isEmpty()||restore))throw new Invalid(400,"不能同时清除和填写或恢复登录信息");
  if(restore){
   if(!supplied.isEmpty()||previous==null||!base.equals(previous.optString("base"))||previous.optString("cookie").isEmpty())
    throw new Invalid(400,"只能为原地址恢复备用登录，请核对地址和手动填写的 Cookie");
   supplied=previous.getString("cookie");
  }
  if(clear||(previous!=null&&base.equals(previous.optString("base"))&&!supplied.isEmpty()))
   next.remove("neteasePrevious");
  if(changed&&!clear&&!oldCookie.isEmpty()){
   if(keep)next.put("neteasePrevious",new JSONObject().put("base",oldBase).put("cookie",oldCookie));
   else if(supplied.isEmpty())throw new Invalid(400,"切换网易云网关需要重新填写或清除 Cookie，或刷新后用新版页面保存");
  }
  next.put("neteaseBase",base);
  if(changed||clear||!supplied.isEmpty())next.put("neteaseCookie",supplied);
 }
 public synchronized JSONObject update(JSONObject patch)throws Exception{
  keys(patch,"revision","llm","device","music");JSONObject old=read();Object revision=patch.opt("revision");if(!(revision instanceof Integer)||((Integer)revision)!=old.optInt("webRevision",0))throw new Invalid(409,"配置已改变，请重新读取后保存");
  JSONObject next=new JSONObject(old.toString());
  if(patch.has("llm")||patch.has("device")){
  JSONObject llm=object(patch,"llm"),device=object(patch,"device");
  keys(llm,"enabled","base_url","model","api_key","clear_key");keys(device,"backend_url","device_token","clear_token","speech_admin_url","speech_admin_key","clear_admin_key");
  JSONObject l=new JSONObject().put("enabled",bool(llm,"enabled")).put("base_url",endpoint(text(llm,"base_url",1024),true,true)).put("model",text(llm,"model",256)).put("api_key",next.optJSONObject("llm")==null?"":next.getJSONObject("llm").optString("api_key"));secret(llm,"api_key",l,"api_key","clear_key",4096);
  if(l.getBoolean("enabled")&&(l.getString("base_url").length()==0||l.getString("model").length()==0||l.getString("api_key").length()==0))throw new Invalid(400,"启用对话前须配置接口、模型和密钥");next.put("llm",l);
  next.put("backendUrl",endpoint(text(device,"backend_url",1024),false,false));secret(device,"device_token",next,"deviceToken","clear_token",4096);if(next.optString("deviceToken").length()<16)throw new Invalid(400,"语音服务设备口令至少16字符");
  next.put("speechAdminUrl",endpoint(text(device,"speech_admin_url",1024),false,true));secret(device,"speech_admin_key",next,"speechAdminToken","clear_admin_key",4096);
  }else if(!patch.has("music"))throw new Invalid(400,"未提交配置项");
  if(patch.has("music"))musicSettings(next,object(patch,"music"));
  next.put("webRevision",old.optInt("webRevision",0)+1);
  if(next.toString().getBytes("UTF-8").length>65536)throw new Invalid(400,"配置过大，请缩短手动填写的 Cookie");
  write(next);return next;
 }
 public synchronized JSONObject backend(String url,String token)throws Exception{JSONObject c=read();c.put("backendUrl",endpoint(url,false,false)).put("deviceToken",token).put("webRevision",c.optInt("webRevision",0)+1);write(c);return c;}
}
