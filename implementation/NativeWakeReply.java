package com.dingdong.wake;
import android.content.Context;import android.util.AtomicFile;import org.json.*;import java.io.*;import java.net.*;
/** Explicit, asynchronous cloud TTS cache; wake-up never waits for the network. */
public final class NativeWakeReply {
 private final Context context;private final AtomicFile store;private JSONObject config;private volatile boolean busy;private String state="尚未生成";
 public NativeWakeReply(Context c)throws Exception{context=c;store=new AtomicFile(new File(c.getFilesDir(),"wake-reply-config.json"));try{InputStream in=store.openRead();try{config=new JSONObject(new String(NativeHttp.read(in,16384),"UTF-8"));}finally{in.close();}}catch(FileNotFoundException e){config=new JSONObject().put("enabled",false).put("url","").put("model","").put("voice","").put("key","");}}
 private long captureUntil;
 private File xz(){return new File(context.getFilesDir(),"wake-xiaozhi48.pcm");}
 private boolean ready(){return xz().length()>=38400&&xz().length()<=384000&&xz().length()%4==0;}
 public synchronized File playback(){
  if(config.optBoolean("xiaozhi")&&ready())return xz();
  File cache=new File(context.getFilesDir(),"wake-cloud48.pcm");
  return config.optBoolean("enabled")&&cache.isFile()&&cache.length()>0?cache:new File(context.getFilesDir(),"wake-wozai48.pcm");
 }
 private boolean armed(){return captureUntil>android.os.SystemClock.elapsedRealtime();}
 public synchronized void capture(String text,File audio)throws Exception {
  if(!armed())return;
  if(text==null||!text.matches("[ 　]*我[ 　]*在[。！! .，,　]*")||audio.length()<38400||audio.length()>384000||audio.length()%4!=0)return;
  File tmp=new File(context.getFilesDir(),"wake-xiaozhi.pending");
  try{
   InputStream in=new FileInputStream(audio);
   byte[] data;
   try{data=NativeHttp.read(in,384000);}finally{in.close();}
   int peak=0;
   for(int i=0;i<data.length;i+=2)peak=Math.max(peak,Math.abs((short)((data[i]&255)|(data[i+1]<<8))));
   if(peak<400)return;
   FileOutputStream out=new FileOutputStream(tmp);
   try{out.write(data);out.getFD().sync();}finally{out.close();}
   if(!tmp.renameTo(xz()))throw new IOException("voice cache");
   selectXz(true);
  }finally{tmp.delete();}
 }
 private void selectXz(boolean on)throws Exception{
  if(on&&!ready())throw new NativeSettings.Invalid(400,"请先更新小智音色");
  config.put("xiaozhi",on).put("enabled",false);save();captureUntil=0;
  state=on?"小智音色已启用":"已使用内置回复";
 }
 private void save()throws Exception{FileOutputStream out=null;try{out=store.startWrite();out.write(config.toString().getBytes("UTF-8"));store.finishWrite(out);out=null;}finally{if(out!=null)store.failWrite(out);}File f=store.getBaseFile();f.setReadable(false,false);f.setWritable(false,false);f.setReadable(true,true);f.setWritable(true,true);}
 public synchronized JSONObject web(String route,JSONObject body)throws Exception{
  if(route.equals("/api/wake-reply/xiaozhi")&&body!=null){
   if(busy)throw new NativeSettings.Invalid(409,"正在生成其他音色");
   String action=body.optString("action");
   if(action.equals("arm")){captureUntil=android.os.SystemClock.elapsedRealtime()+120000;state="原音色保留";}
   else if(action.equals("enable")||action.equals("local"))selectXz(action.equals("enable"));
   else throw new NativeSettings.Invalid(400,"无效操作");
  }
  else if(route.equals("/api/wake-reply/config")&&body!=null){if(busy)throw new NativeSettings.Invalid(409,"正在生成，请稍后保存");NativeSettings.keys(body,"enabled","url","model","voice","key","clear_key");String url=NativeSettings.text(body,"url",1024);if(url.length()>0){URI u=new URI(url);if(u.getHost()==null||u.getUserInfo()!=null||u.getRawQuery()!=null||u.getFragment()!=null||!("https".equals(u.getScheme())||"http".equals(u.getScheme())&&NativeSettings.local(u.getHost())))throw new NativeSettings.Invalid(400,"TTS地址须为HTTPS或局域网HTTP");}JSONObject next=new JSONObject(config.toString());next.put("enabled",NativeSettings.bool(body,"enabled")).put("url",url).put("model",NativeSettings.text(body,"model",256)).put("voice",NativeSettings.text(body,"voice",256));NativeSettings.secret(body,"key",next,"key","clear_key",4096);boolean changed=!next.optString("url").equals(config.optString("url"))||!next.optString("model").equals(config.optString("model"))||!next.optString("voice").equals(config.optString("voice"))||!next.optString("key").equals(config.optString("key"));config=next;captureUntil=0;if(config.optBoolean("enabled")&&!changed)config.put("xiaozhi",false);if(changed){config.put("enabled",false);new File(context.getFilesDir(),"wake-cloud48.pcm").delete();state="配置已改变，请重新生成后启用";}save();}
  else if(route.equals("/api/wake-reply/generate")&&body!=null){if(busy)throw new NativeSettings.Invalid(409,"正在生成");if(config.optString("url").length()==0||config.optString("model").length()==0||config.optString("voice").length()==0)throw new NativeSettings.Invalid(400,"请先保存TTS地址、模型和音色");final JSONObject snapshot=new JSONObject(config.toString());busy=true;state="正在生成“我在”";new Thread(new Runnable(){public void run(){try{generate(snapshot);synchronized(NativeWakeReply.this){state="已缓存，可启用云端音色";}}catch(Exception e){synchronized(NativeWakeReply.this){state="生成失败，使用原有本地回复";}}finally{busy=false;}}},"a1-wake-tts").start();}
  else if(!route.equals("/api/wake-reply/config")||body!=null)throw new NativeSettings.Invalid(404,"没有这个接口");
  return new JSONObject().put("xiaozhi_cached",ready()).put("active",playback().equals(xz())?"小智":playback().getName().equals("wake-cloud48.pcm")?"独立 TTS":"内置").put("armed",armed()).put("enabled",config.optBoolean("enabled")).put("url",config.optString("url")).put("model",config.optString("model")).put("voice",config.optString("voice")).put("key_configured",config.optString("key").length()>0).put("cached",new File(context.getFilesDir(),"wake-cloud48.pcm").isFile()).put("busy",busy).put("status",armed()?"等待小智只回答“我在”":state.equals("尚未生成")?"":state);
 }
 private void generate(JSONObject c)throws Exception{
  HttpURLConnection h=NativeHttp.open(c.getString("url"));h.setInstanceFollowRedirects(false);h.setReadTimeout(30000);File audio=new File(context.getFilesDir(),"wake-tts-download.wav"),pending=new File(context.getFilesDir(),"wake-cloud48.pending");
  try{byte[] request=new JSONObject().put("model",c.getString("model")).put("voice",c.getString("voice")).put("input","我在。").put("response_format","wav").toString().getBytes("UTF-8");h.setRequestMethod("POST");h.setDoOutput(true);h.setFixedLengthStreamingMode(request.length);h.setRequestProperty("Content-Type","application/json");if(c.optString("key").length()>0)h.setRequestProperty("Authorization","Bearer "+c.getString("key"));OutputStream out=h.getOutputStream();try{out.write(request);}finally{out.close();}if(h.getResponseCode()!=200)throw new IOException("TTS failed");InputStream in=h.getInputStream();byte[] bytes;try{bytes=NativeHttp.read(in,2000000);}finally{in.close();}if(bytes.length<44||bytes[0]!='R'||bytes[1]!='I'||bytes[2]!='F'||bytes[3]!='F'||bytes[8]!='W'||bytes[9]!='A'||bytes[10]!='V'||bytes[11]!='E')throw new IOException("WAV required");FileOutputStream wav=new FileOutputStream(audio);try{wav.write(bytes);}finally{wav.close();}final FileOutputStream pcm=new FileOutputStream(pending);final long[] count={0};try{NativeMusicDecoder.stream(audio,new OutputStream(){public void write(int b)throws IOException{if(++count[0]>960000)throw new IOException("wake reply exceeds five seconds");pcm.write(b);}public void write(byte[] b,int off,int len)throws IOException{count[0]+=len;if(count[0]>960000)throw new IOException("wake reply exceeds five seconds");pcm.write(b,off,len);}},new NativeMusicDecoder.Cancel(){public boolean cancelled(){return false;}});pcm.getFD().sync();}finally{pcm.close();}if(count[0]<4||count[0]%4!=0)throw new IOException("empty reply");File target=new File(context.getFilesDir(),"wake-cloud48.pcm");if(!pending.renameTo(target))throw new IOException("cannot publish voice");}
  finally{h.disconnect();audio.delete();pending.delete();}
 }
}
