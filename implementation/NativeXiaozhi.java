package com.dingdong.wake;
import android.content.Context;import android.net.wifi.WifiManager;import android.util.AtomicFile;import org.json.*;import java.io.*;import java.net.*;import java.util.*;import io.github.jaredmdobson.concentus.*;
/** Android19 adapter for Xiaozhi OTA + WebSocket v1. Existing ALSA helpers remain unchanged. */
public final class NativeXiaozhi {
 public interface Host {void phase(String value);boolean cancelled();NativeBrain.Answer music(String text)throws Exception;}
 public static final class Result {public String text="",reply="";public File audio;public NativeBrain.Answer music;}
 private final Context context;private final AtomicFile store;private JSONObject config;private volatile boolean checking;private volatile String checkState="尚未检查";private volatile NativeXiaozhiSocket active;
 public NativeXiaozhi(Context context)throws Exception {
  this.context=context;NativeXiaozhiNetwork.configure(context);File f=new File(context.getFilesDir(),"xiaozhi-config.json");store=new AtomicFile(f);
  if(f.isFile()||new File(f.getPath()+".bak").isFile()){InputStream in=store.openRead();try{config=new JSONObject(new String(NativeHttp.read(in,65536),"UTF-8"));}finally{in.close();}}
  else{WifiManager wifi=(WifiManager)context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);String mac=wifi.getConnectionInfo().getMacAddress();if(mac==null||!mac.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}"))throw new IOException("device MAC unavailable");config=new JSONObject().put("enabled",false).put("device_id",mac.toLowerCase(Locale.US)).put("client_id",UUID.randomUUID().toString()).put("ota_url","https://api.tenclass.net/xiaozhi/ota/");save();}
 }
 private synchronized void save()throws Exception{FileOutputStream out=null;try{out=store.startWrite();out.write(config.toString().getBytes("UTF-8"));store.finishWrite(out);out=null;}finally{if(out!=null)store.failWrite(out);}File f=store.getBaseFile();f.setReadable(false,false);f.setWritable(false,false);f.setReadable(true,true);f.setWritable(true,true);}
 private synchronized JSONObject snapshot()throws Exception{return new JSONObject(config.toString());}
 public synchronized boolean enabled(){return config.optBoolean("enabled");}
 public synchronized JSONObject status()throws Exception {
  JSONObject ws=config.optJSONObject("websocket"),activation=config.optJSONObject("activation");boolean ready=config.optBoolean("bound")&&ws!=null&&ws.optString("url").length()>0;
  String display=checkState;if(display.equals("尚未检查")){if(activation!=null&&activation.optString("code").length()>0)display="此设备身份等待绑定；可检查连接刷新绑定码";else if(ready)display="已保存小智连接配置，可检查云端状态";}
  return new JSONObject().put("enabled",enabled()).put("ready",ready).put("checking",checking).put("status",display).put("ota_url",config.optString("ota_url")).put("device_id",config.optString("device_id")).put("client_id",config.optString("client_id")).put("activation_code",activation==null?"":activation.optString("code")).put("console_url","https://xiaozhi.me/").put("transport","WebSocket / Opus").put("clock_ok",System.currentTimeMillis()>1704067200000L).put("system_time_ms",System.currentTimeMillis());
 }
 public synchronized JSONObject web(String route,JSONObject body)throws Exception {
  if(route.equals("/api/xiaozhi/status")&&body==null)return status();
  if(route.equals("/api/xiaozhi/config")&&body!=null){
   if(checking||active!=null)throw new NativeSettings.Invalid(409,"小智连接处理中，请稍后保存");
   String ota=body.optString("ota_url",config.optString("ota_url")).trim(),mac=body.optString("device_id",config.optString("device_id")).trim().toLowerCase(Locale.US);
   validateOta(ota);if(!mac.matches("([0-9a-f]{2}:){5}[0-9a-f]{2}"))throw new NativeSettings.Invalid(400,"设备ID须为MAC地址格式");
   boolean changed=!ota.equals(config.optString("ota_url"))||!mac.equals(config.optString("device_id"));boolean enabled=body.optBoolean("enabled",config.optBoolean("enabled"));
   if(enabled&&(changed||!status().optBoolean("ready")))throw new NativeSettings.Invalid(400,"请先检查连接并完成小智设备绑定，再启用");
   config.put("ota_url",ota).put("device_id",mac).put("enabled",enabled);if(changed){config.remove("websocket");config.remove("activation");config.put("bound",false);checkState="身份或服务地址已变更，请检查连接";}save();return status();
  }
  if((route.equals("/api/xiaozhi/check")||route.equals("/api/xiaozhi/activate"))&&body!=null){
   if(checking)throw new NativeSettings.Invalid(409,"正在检查，请稍后刷新");if(active!=null)throw new NativeSettings.Invalid(409,"语音会话进行中，请稍后检查");
   final boolean activate=route.endsWith("/activate");checking=true;checkState=activate?"正在确认绑定":"正在获取小智连接配置";
   new Thread(new Runnable(){public void run(){try{if(activate)activate();else check();}catch(Exception error){checkState="连接检查失败（"+error.getClass().getSimpleName()+"），原有服务配置已保留";}finally{checking=false;}}},"a1-xiaozhi-check").start();return status();
  }
  throw new NativeSettings.Invalid(404,"没有这个小智接口");
 }
 private static void validateOta(String value)throws Exception{URI u=new URI(value);if(u.getHost()==null||u.getUserInfo()!=null||u.getFragment()!=null||u.getRawQuery()!=null||value.length()>1024||!("https".equals(u.getScheme())||"http".equals(u.getScheme())&&NativeSettings.local(u.getHost())))throw new NativeSettings.Invalid(400,"小智配置地址须为HTTPS或局域网HTTP地址");}
 private static final class Response {int code;JSONObject body;}
 private Response post(JSONObject c,String address,JSONObject body)throws Exception {
  validateOta(address);
  if("api.tenclass.net".equalsIgnoreCase(new URI(address).getHost())){
   Map<String,String> headers=new LinkedHashMap<String,String>();headers.put("Device-Id",c.getString("device_id"));headers.put("Client-Id",c.getString("client_id"));headers.put("Activation-Version","1");headers.put("User-Agent","dingdong-a1-android/2.6.1");headers.put("Accept-Language","zh-CN");NativeXiaozhiNetwork.Response raw=NativeXiaozhiNetwork.postOfficial(address,headers,body.toString().getBytes("UTF-8"));if(raw.code!=200&&raw.code!=202)throw new IOException("OTA HTTP "+raw.code);Response result=new Response();result.code=raw.code;result.body=new JSONObject(new String(raw.body,"UTF-8"));return result;
  }
  HttpURLConnection h=NativeHttp.open(address);h.setInstanceFollowRedirects(false);h.setReadTimeout(35000);
  try{h.setRequestMethod("POST");h.setDoOutput(true);h.setRequestProperty("Content-Type","application/json");h.setRequestProperty("Device-Id",c.getString("device_id"));h.setRequestProperty("Client-Id",c.getString("client_id"));h.setRequestProperty("Activation-Version","1");h.setRequestProperty("Accept-Language","zh-CN");h.setRequestProperty("User-Agent","dingdong-a1-android/2.6.1");byte[] bytes=body.toString().getBytes("UTF-8");h.setFixedLengthStreamingMode(bytes.length);OutputStream out=h.getOutputStream();try{out.write(bytes);}finally{out.close();}Response r=new Response();r.code=h.getResponseCode();if(r.code!=200&&r.code!=202)throw new IOException("OTA HTTP "+r.code);InputStream in=h.getInputStream();try{r.body=new JSONObject(new String(NativeHttp.read(in,65536),"UTF-8"));}finally{in.close();}return r;}finally{h.disconnect();}
 }
 private void check()throws Exception {
  NativeXiaozhiNetwork.configure(context);JSONObject c=snapshot();JSONObject features=new JSONObject().put("mcp",false).put("aec",false).put("udp_probe",false).put("glyph_push",false);
  JSONObject body=new JSONObject().put("version",2).put("language","zh-CN").put("mac_address",c.getString("device_id")).put("uuid",c.getString("client_id")).put("chip_model_name","Allwinner R16 ARMv7").put("application",new JSONObject().put("name","dingdong-a1-android").put("version","2.6.1")).put("board",new JSONObject().put("type","dingdong-a1-android").put("name","Dingdong A1 Android 4.4.2")).put("protocol",new JSONObject().put("features",features));
  Response r=post(c,c.getString("ota_url"),body);if(r.code!=200)throw new IOException("OTA configuration pending");JSONObject activation=r.body.optJSONObject("activation"),ws=r.body.optJSONObject("websocket");boolean pending=activation!=null&&(activation.optString("code").length()>0||activation.optString("challenge").length()>0);
  if(ws!=null&&ws.optString("url").length()>0){URI u=new URI(ws.getString("url"));if(u.getHost()==null||u.getUserInfo()!=null||u.getFragment()!=null||!("wss".equals(u.getScheme())||"ws".equals(u.getScheme())&&NativeSettings.local(u.getHost())))throw new IOException("invalid websocket endpoint");if(ws.optInt("version",1)!=1)throw new IOException("only websocket protocol v1 supported");}
  synchronized(this){config.remove("activation");if(activation!=null)config.put("activation",activation);config.remove("websocket");if(ws!=null)config.put("websocket",ws);config.put("bound",!pending);if(pending||ws==null||ws.optString("url").length()==0)config.put("enabled",false);save();}
  checkState=pending?"此设备身份等待绑定；已有绑定可核对设备ID":ws==null||ws.optString("url").length()==0?"服务未提供WebSocket接入配置":"已绑定，连接配置就绪，可启用";
 }
 private void activate()throws Exception {JSONObject c=snapshot();String ota=c.getString("ota_url");Response r=post(c,ota+(ota.endsWith("/")?"activate":"/activate"),new JSONObject());if(r.code==202){checkState="尚未确认绑定，请在小智控制台完成后重试";return;}check();}
 public void cancel(){NativeXiaozhiSocket socket=active;if(socket!=null)socket.close();}
 public static JSONObject codecTest()throws Exception {
  long start=android.os.SystemClock.elapsedRealtime(),encodeMs=0,decodeMs=0;OpusEncoder encoder=new OpusEncoder(16000,1,OpusApplication.OPUS_APPLICATION_RESTRICTED_LOWDELAY);encoder.setBitrate(24000);encoder.setComplexity(0);OpusDecoder decoder=new OpusDecoder(24000,1);short[] pcm=new short[960],decoded=new short[2880];byte[] packet=new byte[4096];int bytes=0;
  for(int frame=0;frame<50;frame++){for(int i=0;i<pcm.length;i++)pcm[i]=(short)(Math.sin((frame*960L+i)*2*Math.PI*220/16000)*1200);long t=android.os.SystemClock.elapsedRealtime();int n=encoder.encode(pcm,0,960,packet,0,packet.length);encodeMs+=android.os.SystemClock.elapsedRealtime()-t;bytes+=n;t=android.os.SystemClock.elapsedRealtime();if(decoder.decode(packet,0,n,decoded,0,2880,false)!=1440)throw new IOException("Opus duration mismatch");decodeMs+=android.os.SystemClock.elapsedRealtime()-t;}
  return new JSONObject().put("audio_ms",3000).put("codec_ms",android.os.SystemClock.elapsedRealtime()-start).put("encode_ms",encodeMs).put("decode_ms",decodeMs).put("decode_rate",24000).put("bytes",bytes);
 }
 public Result exchange(File recording,Host host)throws Exception {
  NativeXiaozhiNetwork.configure(context);JSONObject c=snapshot();if(!c.optBoolean("enabled")||!c.optBoolean("bound"))throw new IOException("Xiaozhi not enabled or bound");if(recording.length()<2||recording.length()>960000||recording.length()%2!=0)throw new IOException("invalid speech recording");JSONObject ws=c.getJSONObject("websocket");Map<String,String> headers=new LinkedHashMap<String,String>();String token=ws.optString("token");if(token.length()>0)headers.put("Authorization",token.indexOf(' ')<0?"Bearer "+token:token);headers.put("Protocol-Version","1");headers.put("Device-Id",c.getString("device_id"));headers.put("Client-Id",c.getString("client_id"));
  NativeXiaozhiSocket socket=new NativeXiaozhiSocket(ws.getString("url"),headers);active=socket;File pending=new File(context.getFilesDir(),"xiaozhi-reply.pending"),target=new File(context.getFilesDir(),"xiaozhi-reply48.pcm");boolean published=false;long started=android.os.SystemClock.elapsedRealtime();
  try{
   if(host.cancelled())throw new InterruptedException("voice cancelled");
   host.phase("connecting");JSONObject hello=new JSONObject().put("type","hello").put("version",1).put("transport","websocket").put("features",new JSONObject().put("mcp",false).put("aec",false)).put("audio_params",new JSONObject().put("format","opus").put("sample_rate",16000).put("channels",1).put("frame_duration",60));socket.text(hello.toString());NativeXiaozhiSocket.Message first=socket.receive();if(first.binary)throw new IOException("missing server hello");JSONObject server=new JSONObject(new String(first.data,"UTF-8"));if(!server.optString("type").equals("hello")||!server.optString("transport").equals("websocket"))throw new IOException("invalid server hello");JSONObject params=server.optJSONObject("audio_params");if(params!=null&&(!params.optString("format","opus").equals("opus")||params.optInt("channels",1)!=1))throw new IOException("unsupported cloud audio");String session=server.optString("session_id");
   socket.text(new JSONObject().put("session_id",session).put("type","listen").put("state","start").put("mode","manual").toString());host.phase("recognizing");OpusEncoder encoder=new OpusEncoder(16000,1,OpusApplication.OPUS_APPLICATION_RESTRICTED_LOWDELAY);encoder.setBitrate(24000);encoder.setComplexity(0);byte[] raw=new byte[1920],packet=new byte[4096];short[] samples=new short[960];long sentAt=android.os.SystemClock.elapsedRealtime();int frame=0;
   FileInputStream input=new FileInputStream(recording);try{while(true){Arrays.fill(raw,(byte)0);int count=0,n;while(count<raw.length&&(n=input.read(raw,count,raw.length-count))>0)count+=n;if(count==0)break;if(host.cancelled())throw new InterruptedException("voice cancelled");for(int i=0;i<samples.length;i++)samples[i]=(short)((raw[2*i]&255)|(raw[2*i+1]<<8));int size=encoder.encode(samples,0,960,packet,0,packet.length);socket.send(2,Arrays.copyOf(packet,size));long wait=sentAt+(++frame)*60-android.os.SystemClock.elapsedRealtime();if(wait>0)Thread.sleep(wait);}}finally{input.close();}
   socket.text(new JSONObject().put("session_id",session).put("type","listen").put("state","stop").toString());socket.timeout(7000);host.phase("thinking");OpusDecoder decoder=new OpusDecoder(24000,1);short[] decoded=new short[2880];Result result=new Result();int pcmBytes=0,messages=0;boolean complete=false;FileOutputStream output=new FileOutputStream(pending);Pcm48Writer resampler=new Pcm48Writer(output,24000,1);
   try{while(!complete){if(++messages>4096||android.os.SystemClock.elapsedRealtime()-started>100000||host.cancelled())throw new IOException("cloud voice round exceeded budget");NativeXiaozhiSocket.Message m=socket.receive();if(m.binary){int n=decoder.decode(m.data,0,m.data.length,decoded,0,2880,false);pcmBytes+=n*8;if(pcmBytes>5760000)throw new IOException("reply exceeds 30 seconds");byte[] mono=new byte[n*2];for(int i=0;i<n;i++){mono[i*2]=(byte)decoded[i];mono[i*2+1]=(byte)(decoded[i]>>8);}resampler.accept(mono,0,mono.length);continue;}
    JSONObject event=new JSONObject(new String(m.data,"UTF-8"));String type=event.optString("type");if(type.equals("stt")){socket.timeout(15000);String text=event.optString("text");if(text.length()>2048)throw new IOException("STT too long");result.text=text;result.music=host.music(text);if(result.music!=null){socket.text(new JSONObject().put("session_id",session).put("type","abort").put("reason","local_music").toString());result.reply=result.music.text;complete=true;}}
    else if(type.equals("tts")){String state=event.optString("state");if(state.equals("start")){socket.timeout(15000);host.phase("synthesizing");}else if(state.equals("sentence_start")){String text=event.optString("text");if(result.reply.length()+text.length()<=4096)result.reply+=text;}else if(state.equals("stop"))complete=true;}
    else if(type.equals("alert"))throw new IOException("cloud returned alert");
   }resampler.finish();output.getFD().sync();}finally{output.close();}
   if(result.music==null){if(pcmBytes==0)throw new IOException("cloud produced no speech");if(target.exists()&&!target.delete())throw new IOException("cannot replace reply");if(!pending.renameTo(target))throw new IOException("cannot publish reply");result.audio=target;published=true;}return result;
  }finally{socket.close();if(active==socket)active=null;if(!published)pending.delete();}
 }
}
