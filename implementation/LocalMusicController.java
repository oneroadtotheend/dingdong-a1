package com.dingdong.wake;
import android.content.*;import org.json.*;import java.io.*;import java.net.*;import java.util.*;import java.util.concurrent.atomic.AtomicInteger;
public final class LocalMusicController {
 public interface Host {void log(String message);void wake();void factoryWake();void setupWifi();String command(int port,String request,int timeout)throws Exception;}
 private static final long CACHE_LIMIT=24000000L,FILE_LIMIT=16000000L,FREE_RESERVE=16000000L;
 private final Context context;private final Host host;private volatile NativeNetease library;private final File directory;private final SharedPreferences prefs;
 private final NativeMusicSources sources;private final Map<String,NativeNetease.Track> recentSearch=new LinkedHashMap<String,NativeNetease.Track>();
 private volatile NativeNetease.Track selectedTrack;private volatile long positionMs,durationMs;
 private final List<NativeNetease.Track> playlist=new ArrayList<NativeNetease.Track>();private final AtomicInteger generation=new AtomicInteger();
 private volatile Thread worker,keyThread;private volatile Process keys;private volatile boolean closed,paused;private volatile HttpURLConnection download;private volatile Socket player;private volatile String state="idle",title="";
 private int index,level;
 private int queueRevision=1;
 private boolean orderedQueue,waitingForQueue;
 private volatile CastBuffer cast;
 private volatile okhttp3.Call publicDownload;
 private volatile PlaybackEcho echo;
 private final FactoryPlaybackWake factory;
 boolean factoryListening(){return factory.active();}
 // Share the one factory IVW reader with music. A stale alarm must never
 // release a listener that has already been handed to a new music track.
 private boolean alarmListening;
 synchronized void beginAlarmWake(){
  if(factory.active()||worker!=null)return;
  factory.start();
  alarmListening=factory.active();
  host.log(alarmListening?"闹钟已接入原厂唤醒":"闹钟使用本地软件唤醒");
 }
 synchronized void endAlarmWake(){
  if(!alarmListening)return;
  alarmListening=false;
  factory.stop();
  try{host.command(17779,"CAP_START",5000);}catch(Exception e){host.log("闹钟结束恢复录音失败");}
 }
 boolean profileHit(){PlaybackEcho ref=echo;return ref!=null&&!paused&&ref.hit();}
 void cleanEcho(short[] frame){PlaybackEcho ref=echo;if(ref!=null&&!paused)ref.clean(frame);}
 private File bookmarkFile(){return new File(context.getFilesDir(),"music-held.json");}
 private void rememberHeld(){
  NativeNetease.Track t=selectedTrack;
  if(t==null||!paused||t.source.equals("cast"))return;
  try{
   if(sources.lookup(t.id)==null&&!playlist.contains(t)&&!waitingForQueue)return;
   JSONObject item=new JSONObject().put("id",t.id).put("source",t.source).put("position",positionMs)
    .put("duration",durationMs).put("voice",voiceSelection);
   if(waitingForQueue)item.put("detached",t.json());
   android.util.AtomicFile store=new android.util.AtomicFile(bookmarkFile());
   FileOutputStream out=store.startWrite();
   try{out.write(item.toString().getBytes("UTF-8"));store.finishWrite(out);}
   catch(Exception error){store.failWrite(out);throw error;}
  }catch(Exception e){host.log("保存暂停位置失败 "+e.getClass().getSimpleName());}
 }
 private void clearHeld(){new android.util.AtomicFile(bookmarkFile()).delete();}
 private void restoreHeld(){
  try{
   InputStream in=new android.util.AtomicFile(bookmarkFile()).openRead();
   JSONObject item;
   try{item=new JSONObject(new String(NativeHttp.read(in,4096),"UTF-8"));}finally{in.close();}
   NativeNetease.Track t=sources.lookup(item.getString("id"));
   if(t==null)for(NativeNetease.Track saved:playlist)if(saved.id.equals(item.getString("id"))){t=saved;break;}
   JSONObject detached=item.optJSONObject("detached");
   if(detached!=null)t=NativeNetease.Track.parse(detached);
   if(t==null||!t.source.equals(item.getString("source"))||!sources.available(t)){clearHeld();return;}
   waitingForQueue=detached!=null;selectedTrack=t;title=t.title;voiceSelection=item.optBoolean("voice");
   durationMs=Math.max(0,item.optLong("duration"));positionMs=Math.max(0,item.optLong("position"));
   state="paused";paused=true;
   host.log("已恢复暂停位置 "+positionMs+"ms");
  }catch(FileNotFoundException absent){}catch(Exception e){host.log("读取暂停位置失败");}
 }
 // Only the current voice turn may resume playback it paused itself.
 private int voiceHold=-1;
 synchronized boolean bookmark(){return bookmark(false);}
 synchronized boolean bookmarkForVoice(){return bookmark(true);}
 private boolean bookmark(boolean forVoice){
  boolean wasPlaying="playing".equals(state)&&!paused;
  boolean hold=selectedTrack!=null&&("playing".equals(state)||"paused".equals(state));
  boolean ok=interrupt();
  if(ok&&forVoice&&hold&&wasPlaying)voiceHold=generation.get();
  if(hold){state="paused";paused=true;rememberHeld();host.log("唤醒保留播放位置 "+positionMs+"ms");}
  return ok;
 }
 synchronized boolean held(){return selectedTrack!=null&&paused;}

 private volatile int finalUnderruns;
 private volatile String castFormat="";
 public LocalMusicController(Context context,Host host,JSONObject config)throws Exception {
  this.context=context;this.host=host;factory=new FactoryPlaybackWake(host,context.getFilesDir());this.library=new NativeNetease(config);this.sources=new NativeMusicSources(context);prefs=context.getSharedPreferences("native-music",0);
  directory=new File(context.getExternalFilesDir(null),"music-cache");if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("music storage unavailable");
  trim(null);
  File catalog=new File(context.getFilesDir(),"music-catalog.json");JSONArray entries;
  try{InputStream input=new android.util.AtomicFile(catalog).openRead();try{entries=new JSONArray(new String(NativeHttp.read(input,1048576),"UTF-8"));}finally{input.close();}}
  catch(Exception invalid){InputStream input=context.getAssets().open("music-catalog.json");try{entries=new JSONArray(new String(NativeHttp.read(input,1048576),"UTF-8"));}finally{input.close();}host.log("本机播放队列已从基线恢复");}
  for(int i=0;i<entries.length();i++){NativeNetease.Track t=NativeNetease.Track.parse(entries.getJSONObject(i));if(sources.available(t))playlist.add(t);}
  index=Math.max(0,Math.min(Math.max(0,playlist.size()-1),prefs.getInt("index",config.optInt("musicIndex",0))));level=Math.max(0,Math.min(16,prefs.getInt("level",config.optInt("musicLevel",8))));
  orderedQueue=prefs.getBoolean("orderedQueue",false);
  restoreHeld();
  new Thread(new Runnable(){public void run(){try{host.command(17778,"LEVEL "+level,2000);host.command(17779,"CAP_START",5000);}catch(Exception e){host.log("本机音频启动等待 "+e.getClass().getSimpleName());}startKeys();}},"a1-native-start").start();
 }
 static String read(File file)throws Exception {InputStream in=new FileInputStream(file);try{return new String(NativeHttp.read(in,1048576),"UTF-8");}finally{in.close();}}
 public void updateLibrary(JSONObject config){library=new NativeNetease(config);}
 public String status(){return state+" "+title+" volume="+level;}
 public String transportState(){return "loading".equals(state)?"TRANSITIONING":"playing".equals(state)?"PLAYING":"paused".equals(state)?"PAUSED_PLAYBACK":"STOPPED";}
 public int volumePercent(){return Math.round(level*100f/31);}
 public synchronized void volumePercent(int value)throws Exception{level=Math.min(16,Math.max(0,Math.round(value*31f/100)));host.command(17778,"LEVEL "+level,2000);save();}
 private boolean sameCast(String uri){
  return selectedTrack!=null && "cast".equals(selectedTrack.source) && selectedTrack.local.equals(uri);
 }
 public synchronized void castAction(String uri,String command)throws Exception{
  if(sameCast(uri) && (worker!=null||paused))action(command);
 }
 public synchronized void stopCast(String uri)throws Exception{castAction(uri,"STOP");}
 public synchronized void playCast(String uri)throws Exception{
  if(!DlnaRequest.media(uri))throw new IOException("invalid cast");
  if(sameCast(uri)){
   if(paused){action("RESUME");return;}
   if("loading".equals(state)||"playing".equals(state))return;
  }
  play(new NativeNetease.Track("cast-"+Integer.toHexString(uri.hashCode()),"DLNA 投送","",uri,"cast"));
 }
 // Voice requests use the enabled sources in panel order, independently of
 // the last web playlist. Resolve remote media only after leaving the ASR call.
 private volatile boolean voiceSelection;
 private volatile String voiceNote="";
 private synchronized void voiceVolume(NativeBrain.Answer answer)throws Exception{
  boolean resume=voiceHold==generation.get()&&held()&&worker==null&&"paused".equals(state);
  voiceHold=-1;
  int old=level;
  try{
   action(answer.action);
   answer.text="当前音量 "+level+" 档";
   host.log("本机语音音量 "+old+" -> "+level+" 自动续播="+resume+" 位置="+positionMs);
  }catch(Exception error){
   host.log("本机音量指令未确认 "+error.getClass().getSimpleName());
   throw error;
  }finally{
   if(resume)action("RESUME");
  }
 }
 public void voice(final NativeBrain.Answer answer)throws Exception{
  if("local-volume".equals(answer.route)){voiceVolume(answer);return;}
  if(answer.action!=null){if("RESUME".equals(answer.action))host.log("本机续播请求 位置="+positionMs+"ms 已暂停="+held());action(answer.action);return;}
  if(answer.query==null)return;
  synchronized(this){
   interrupt();
   final int ticket=generation.incrementAndGet();
   waitingForQueue=false;state="loading";title="正在选歌";selectedTrack=null;voiceNote="";
   positionMs=durationMs=0;castFormat="";finalUnderruns=0;
   worker=new Thread(new Runnable(){public void run(){chooseVoice(answer,ticket);}},"a1-voice-music");
   worker.start();
  }
 }
 private static boolean matchesTitle(NativeNetease.Track t,String query){
  String q=query.toLowerCase(Locale.ROOT).replace(" ","");
  String name=t.title.toLowerCase(Locale.ROOT).replace(" ","");
  String artist=t.artist.toLowerCase(Locale.ROOT).replace(" ","");
  return name.equals(q)||artist.equals(q)||(!name.isEmpty()&&
   (name.startsWith(q+"(")||name.startsWith(q+"（")||
   q.equals(artist+"的"+name)||q.equals(artist+name)));
 }
 private static boolean matchesArtist(NativeNetease.Track t,String query){
  if(t.artist==null||query.isEmpty())return false;
  String wanted=query.replace(" ","").replace("　","");
  if(wanted.isEmpty())return false;
  String credited=t.artist.replace(" ","").replace("　","");
  if(credited.equalsIgnoreCase(wanted))return true;
  for(String name:credited.split("[、，,;；&＆/／|]+"))
   if(name.equalsIgnoreCase(wanted))return true;
  return false;
 }
 private List<NativeNetease.Track> artistOptions(String id,String query,int ticket)throws Exception{
  // The same singer may be present in both the search result and the index.
  LinkedHashMap<String,NativeNetease.Track> found=new LinkedHashMap<String,NativeNetease.Track>();
  for(NativeNetease.Track t:sources.list(id))if(matchesArtist(t,query))found.put(t.id,t);
  if(searchable(id)&&!cancelled(ticket)){
   try{
    for(NativeNetease.Track t:searchProvider(id,query))if(matchesArtist(t,query))found.put(t.id,t);
   }catch(Exception ex){if(found.isEmpty())throw ex;}
  }
  List<NativeNetease.Track> result=new ArrayList<NativeNetease.Track>(found.values());
  Collections.shuffle(result);
  avoidLast(result);
  host.log("语音选歌 "+id+" 歌手匹配="+result.size());
  return result;
 }
 private static boolean searchable(String id){
  return id.equals("netease")||id.equals(NativeNas.ID)||id.equals(NativeQqMusic.ID)||id.equals(NativeKugou.ID);
 }
 private List<NativeNetease.Track> searchProvider(String id,String query)throws Exception{
  if(id.equals(NativeNas.ID))return sources.nasSearch(query);
  if(id.equals(NativeQqMusic.ID))return sources.qqSearch(query);
  if(id.equals(NativeKugou.ID))return sources.kugouSearch(query);
  if(id.equals("netease"))return library.search(query);
  throw new NativeSettings.Invalid(400,"请选择可在线搜索的音乐源");
 }
 private List<NativeNetease.Track> voiceOptions(String id,String query,int ticket,String knownTitle)throws Exception{
  List<NativeNetease.Track> rows=new ArrayList<NativeNetease.Track>();
  List<NativeNetease.Track> indexed=sources.list(id);
  if(!query.isEmpty()){
   for(NativeNetease.Track t:indexed)if(matchesTitle(t,query))rows.add(t);
   if(rows.isEmpty()&&searchable(id)&&!cancelled(ticket)){
    List<NativeNetease.Track> found=searchProvider(id,query);
    for(NativeNetease.Track t:found)if(matchesTitle(t,query))rows.add(t);
    host.log("语音选歌 "+id+" 返回="+found.size()+" 匹配="+rows.size());
    if(rows.isEmpty()&&id.equals(NativeNas.ID)&&!cancelled(ticket)){
     // Navidrome indexes titles separately. Use only one additional lookup,
     // and keep checking the original artist + title to reject other covers.
     int sep=query.indexOf('的');
     String titleOnly=!knownTitle.isEmpty()?knownTitle:sep>0?query.substring(sep+1).trim():"";
     if(!titleOnly.isEmpty()&&!query.equals(titleOnly)){
      found=searchProvider(id,titleOnly);
      for(NativeNetease.Track t:found)if(matchesTitle(t,query))rows.add(t);
      host.log("语音选歌 NAS 按歌名补搜 返回="+found.size()+" 匹配="+rows.size());
     }
    }
   }
   return rows;
  }
  if(searchable(id)){
   // A queue is only a source of candidates for this provider. Never change
   // the user's saved order or let a lower-priority source jump the line.
   synchronized(this){
    for(NativeNetease.Track t:playlist)if(id.equals(t.source)&&sources.available(t))rows.add(t);
   }
   if(rows.isEmpty()&&!cancelled(ticket)){
    try{rows.addAll(NativeMusicMix.load(id,sources,library));}
    catch(Exception ex){
     if(indexed.isEmpty())throw ex;
     host.log("语音选歌 "+id+" 在线选曲失败，使用已有索引 "+ex.getClass().getSimpleName());
    }
   }
   if(rows.size()<2)rows.addAll(indexed);
   Collections.shuffle(rows);
  }else rows.addAll(indexed);
  avoidLast(rows);
  return rows;
 }
 private void avoidLast(List<NativeNetease.Track> rows){
  String last=prefs.getString("voiceLast","");
  for(int i=0;i<rows.size();i++)if(rows.get(i).id.equals(last)){
   Collections.rotate(rows,-i-1);break;
  }
 }
 private boolean tryVoiceTrack(NativeNetease.Track t,int ticket,boolean retry){
  synchronized(this){
   if(cancelled(ticket))return true;
   if(!sources.available(t))return false;
   selectedTrack=t;title=t.title;positionMs=durationMs=0;state="loading";voiceSelection=true;
  }
  host.log("语音选歌 尝试 "+t.source+(retry?" 第二候选":""));
  boolean ok=runTrack(t,ticket,0,true);
  if(cancelled(ticket)||ok)return true;
  host.log("语音选歌 "+t.source+" 起播失败，尝试后续来源");
  return false;
 }
 private void chooseVoice(NativeBrain.Answer answer,int ticket){
  String query=answer.query;
  boolean any=query.length()==0;
  String knownTitle="";
  List<NativeNetease.Track> retry=new ArrayList<NativeNetease.Track>();
  try{
   for(JSONObject def:sources.ordered(answer.localOnly)){
    if(cancelled(ticket))return;
    String id=def.getString("id");
    if(answer.nasOnly&&!id.equals(NativeNas.ID))continue;
    if(answer.neteaseOnly&&!"netease".equals(id))continue;
    if(answer.kugouOnly&&!id.equals(NativeKugou.ID))continue;
    if(answer.qqOnly&&!id.equals(NativeQqMusic.ID)&&!"qqmusic".equals(def.optString("type")))continue;
    host.log("语音选歌 "+(any?"随机 ":answer.artistOnly?"指定歌手 ":"指定曲目 ")+id+" 优先级="+def.optInt("priority"));
    try{
     List<NativeNetease.Track> rows=answer.artistOnly?artistOptions(id,query,ticket):voiceOptions(id,query,ticket,knownTitle);
     NativeNetease.Track first=null;
     for(NativeNetease.Track t:rows){
      if(cancelled(ticket))return;
      if("local".equals(def.optString("type"))&&(!new File(t.local).isFile()||new File(t.local).length()==0))continue;
      if(!sources.available(t))continue;
      if(first==null)first=t;
      else if(!first.id.equals(t.id)){retry.add(t);break;}
     }
     if(first==null){host.log("语音选歌 "+id+" 无匹配候选，跳过");continue;}
     if(!any && !answer.artistOnly && knownTitle.isEmpty() && !first.artist.equalsIgnoreCase(query))knownTitle=first.title;
     if(tryVoiceTrack(first,ticket,false))return;
    }catch(Exception e){
     if(cancelled(ticket))return;
     host.log("语音选歌 "+id+" 不可用，跳过 "+e.getClass().getSimpleName());
    }
    synchronized(this){if(cancelled(ticket))return;voiceNote="当前音乐源不可用，继续尝试";}
   }
   // A second choice is useful if only a single track lacked permission.
   for(NativeNetease.Track t:retry)if(tryVoiceTrack(t,ticket,true))return;
  }catch(Exception e){if(!cancelled(ticket))host.log("语音选歌异常 "+e.getClass().getSimpleName());}
  synchronized(this){
   if(cancelled(ticket))return;
   voiceNote=selectedTrack!=null?"已找到匹配歌曲，但未能开始播放":any?"没有可播放的歌曲":"未找到可播放的匹配歌曲";
   state="error";selectedTrack=null;title="";voiceSelection=false;positionMs=durationMs=0;
  }
  try{
   if(!cancelled(ticket)){
    String status=host.command(17778,"PLAYF "+new File(context.getFilesDir(),"music-error48.pcm").getAbsolutePath(),6000);
    host.log("语音选歌 无可用曲目，离线提示 "+status);
   }
  }catch(Exception e){host.log("音乐提示播放失败");}
  synchronized(this){if(ticket==generation.get())worker=null;}
 }
 private synchronized boolean stepVoice(boolean next){
  if(waitingForQueue)return false;
  if(!voiceSelection||selectedTrack==null)return false;
  List<NativeNetease.Track> group=sources.list(selectedTrack.source);
  for(int i=0;i<group.size();i++)if(group.get(i).id.equals(selectedTrack.id)){
   NativeNetease.Track choice=group.get((i+(next?1:group.size()-1))%group.size());
   start(choice,0,true);return true;
  }
  return false;
 }
 private boolean save(){
  android.util.AtomicFile file=new android.util.AtomicFile(new File(context.getFilesDir(),"music-catalog.json"));FileOutputStream out=null;
  try{JSONArray entries=new JSONArray();for(NativeNetease.Track track:playlist)if(!track.id.startsWith("cast-"))entries.put(track.json());out=file.startWrite();out.write(entries.toString().getBytes("UTF-8"));file.finishWrite(out);out=null;
   prefs.edit().putInt("index",index).putInt("level",level).putBoolean("orderedQueue",orderedQueue).commit();
   return true;}
  catch(Exception e){if(out!=null)file.failWrite(out);host.log("本机播放队列保存失败 "+e.getClass().getSimpleName());return false;}
 }
 public synchronized void play(NativeNetease.Track track){waitingForQueue=false;start(track,0);}
 private synchronized void start(NativeNetease.Track track,final long seekMs){start(track,seekMs,false);}
 private synchronized void start(NativeNetease.Track track,final long seekMs,boolean fromVoice){
  boolean detached=waitingForQueue&&track==selectedTrack;
  if(!detached)waitingForQueue=false;
  voiceSelection=fromVoice;voiceNote="";
  interrupt();if(!sources.available(track)){state="error";host.log("音乐源已停用或曲目已改变");return;}cast=null;castFormat="";finalUnderruns=0;selectedTrack=track;positionMs=seekMs;durationMs=0;if(!detached&&!fromVoice&&!track.id.startsWith("cast-")){int found=-1;for(int i=0;i<playlist.size();i++)if(playlist.get(i).id.equals(track.id)&&playlist.get(i).local.equals(track.local)){found=i;break;}
  if(found<0){queueRevision++;if(playlist.size()>=256){playlist.remove(0);}playlist.add(track);found=playlist.size()-1;}index=found;save();}final int ticket=generation.incrementAndGet();state="loading";title=track.title;paused=false;
  final NativeNetease.Track selected=track;worker=new Thread(new Runnable(){public void run(){runTrack(selected,ticket,seekMs,false);}},"a1-native-music");worker.start();
 }
 private boolean cancelled(int ticket){return closed||ticket!=generation.get()||Thread.currentThread().isInterrupted();}
 private File source(NativeNetease.Track track,int ticket)throws Exception {
  if(!sources.available(track))throw new IOException("music source unavailable");
  if(track.local.length()>0&&!track.local.startsWith("http://")&&!track.local.startsWith("https://"))return new File(track.local);
  File cached=new File(directory,"track-"+track.id+".audio");if(!track.source.equals("cast")&&cached.isFile()&&cached.length()>0){cached.setLastModified(System.currentTimeMillis());return cached;}
  boolean nas=track.source.equals(NativeNas.ID),qq=track.source.equals(NativeQqMusic.ID),kugou=track.source.equals(NativeKugou.ID);
  String url=nas?sources.nasUrl(track):qq?sources.qqUrl(track):kugou?sources.kugouUrl(track):track.local.length()>0?track.local:library.authorizedUrl(track);
  if(cancelled(ticket))throw new InterruptedException("request cancelled");
  File pending=new File(directory,"track-"+track.id+"-"+ticket+".pending");
  HttpURLConnection connection=null;
  okhttp3.Call call=null;
  okhttp3.Response response=null;
  try {
   long declared;
   InputStream in;
   if(kugou&&NativeKugou.originalCdn(new URI(url))){
    call=CastHttp.publicMedia(url);
    synchronized(this){if(cancelled(ticket))throw new InterruptedException("cancelled");publicDownload=call;}
    response=call.execute();
    int code=response.code();
    host.log("酷狗临时媒体地址 HTTP "+code);
    String type=response.header("Content-Type","").toLowerCase(Locale.US);
    if(code!=200||response.body()==null||type.startsWith("text/")||type.contains("json")||type.contains("xml")||type.contains("mpegurl"))
     throw new IOException("not a direct media stream");
    declared=response.body().contentLength();
    in=response.body().byteStream();
   }else{
    connection=NativeHttp.open(url);connection.setConnectTimeout(3500);connection.setReadTimeout(8000);
    if(nas||qq||kugou||track.local.length()>0){
     if(track.source.equals("cast")){if(!NativeDlna.allowedUrl(url))throw new IOException("LAN resource required");}
     else NativeMusicSources.mediaUrl(url);
     String bearer=sources.bearerFor(track,url);
     if(bearer.length()>0)connection.setRequestProperty("Authorization","Bearer "+bearer);
     connection.setInstanceFollowRedirects(false);
    }
    synchronized(this){if(cancelled(ticket))throw new InterruptedException("cancelled");download=connection;}
    int code=connection.getResponseCode();
    if(code!=200){host.log("曲目请求失败 "+track.source+" HTTP "+code);throw new IOException("member stream download failed");}
    declared=connection.getContentLength();
    in=connection.getInputStream();
   }
   long total=0,start=System.currentTimeMillis();
   try{
    trim(null);
    if(declared>FILE_LIMIT||directory.getUsableSpace()<FREE_RESERVE+Math.max(0,declared))throw new IOException("insufficient music cache space");
    FileOutputStream out=new FileOutputStream(pending);
    try{
     byte[] buffer=new byte[32768];int count;
     while((count=in.read(buffer))!=-1){
      if(cancelled(ticket))throw new InterruptedException("download cancelled");
      total+=count;
      if(total>FILE_LIMIT||directory.getUsableSpace()<FREE_RESERVE||System.currentTimeMillis()-start>90000)throw new IOException("download budget exceeded");
      out.write(buffer,0,count);
     }
    }finally{out.close();}
   }finally{in.close();}
   if(total==0||declared>0&&total!=declared||cancelled(ticket))throw new IOException("empty or cancelled member stream");
   if(cached.exists())cached.delete();
   if(!pending.renameTo(cached))throw new IOException("cache publish failed");
   trim(cached);return cached;
  }finally{
   if(response!=null)response.close();
   if(connection!=null)connection.disconnect();
   synchronized(this){if(download==connection)download=null;if(publicDownload==call)publicDownload=null;}
   pending.delete();}
 }
 private void trim(File retained){File[] files=directory.listFiles();if(files==null)return;Arrays.sort(files,new Comparator<File>(){public int compare(File a,File b){return a.lastModified()<b.lastModified()?-1:a.lastModified()==b.lastModified()?0:1;}});long size=0;for(File f:files)size+=f.length();for(File f:files)if(size>CACHE_LIMIT-FILE_LIMIT&&!f.equals(retained)&&f.getName().matches("track-[a-zA-Z0-9_-]+\\.audio")){long n=f.length();if(f.delete())size-=n;}}
 private boolean runTrack(NativeNetease.Track track,final int ticket,long seekMs,final boolean fromPlan){Socket socket=null;boolean completed=false;CastBuffer stream=null;PlaybackEcho ref=null;
  try {
   boolean network=track.source.equals("cast");
   File media=network?null:source(track,ticket);if(cancelled(ticket))return true;
   android.media.MediaMetadataRetriever metadata=new android.media.MediaMetadataRetriever();try{if(media==null)throw new IOException("stream duration unknown");metadata.setDataSource(media.getPath());durationMs=Long.parseLong(metadata.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));}catch(Exception ignored){}finally{metadata.release();}
   synchronized(this){
    if(cancelled(ticket))return true;
    if(!"OK".equals(host.command(17779,"CAP_START",5000)))throw new IOException("capture unavailable");
   }
   NativeMusicDecoder.Cancel cancellation=new NativeMusicDecoder.Cancel(){public boolean cancelled(){return LocalMusicController.this.cancelled(ticket);}};
   byte[] block=null;int n=0;
   if(network){
    stream=new CastBuffer(track.local,cancellation,seekMs);
    synchronized(this){if(cancelled(ticket))return true;cast=stream;}
    block=new byte[8192];n=stream.take(block,true);
    if(n<=0)throw new IOException("empty cast");
    if(cancelled(ticket))return true;
    synchronized(this){
     if(cancelled(ticket))return true;
     durationMs=stream.duration;castFormat=stream.format;
    }
    host.log("DLNA 首帧就绪 "+stream.format+" 缓冲="+stream.bufferedMs()+"ms");
   }
   synchronized(this){
   if(cancelled(ticket))return true;
   socket=new Socket();socket.connect(new InetSocketAddress("127.0.0.1",17778),1000);socket.setSoTimeout(1800000);socket.setTcpNoDelay(true);socket.setSendBufferSize(16384);player=socket;}
   OutputStream output=socket.getOutputStream();BufferedReader input=new BufferedReader(new InputStreamReader(socket.getInputStream(),"US-ASCII"));output.write("STREAM_LIVE\n".getBytes("US-ASCII"));output.flush();if(!"READY".equals(input.readLine()))throw new IOException("player rejected native stream");
   if(cancelled(ticket))return true;
   synchronized(this){
    if(cancelled(ticket))return true;
    if(!paused)factory.start();
    try{ref=new PlaybackEcho(output,context);echo=ref;output=ref;}catch(LinkageError e){host.log("回声处理不可用，保持播放");}
   }
   if(!network&&!fromPlan){synchronized(this){if(cancelled(ticket))return true;if(!paused)state="playing";}host.log("本机音乐开始 "+track.title);}
   NativeMusicDecoder.Progress progress=new NativeMusicDecoder.Progress(){boolean started;public void position(long ms){synchronized(LocalMusicController.this){if(ticket!=generation.get())return;
    if(fromPlan&&positionMs==0&&ms>0){
     state="playing";voiceNote=voiceNote.length()>0?"已切换到可用曲目":"";

     host.log("本机音乐开始 "+track.title+" 来源="+track.source);
    }
    if(!started&&ms>0&&(!fromPlan||ms>=3000)){started=true;if(fromPlan)prefs.edit().putString("voiceLast",track.id).apply();clearHeld();}
    positionMs=ms;}}};
   long count=0;
   if(network){
    while(n>0){
     if(cancelled(ticket))return true;
     output.write(block,0,n);
     if(count==0){synchronized(this){if(cancelled(ticket))return true;if(!paused)state="playing";}host.log("本机音乐开始 投放 "+stream.format);}
     count+=n;progress.position(stream.startMs()+count/192);
     n=stream.take(block,false);
    }
   }else count=NativeMusicDecoder.stream(media,output,cancellation,seekMs,progress);
   socket.shutdownOutput();String result=input.readLine();if(!"OK".equals(result)||count<=0)throw new IOException("native playback incomplete");completed=true;host.log("本机音乐结束 PCM="+count);
  }catch(Throwable error){if(!cancelled(ticket)){synchronized(this){if(!cancelled(ticket)&&(!fromPlan||positionMs>=3000))state="error";}host.log("本机音乐失败 "+error.getClass().getSimpleName()+(error.getCause()==null?"":" "+error.getCause().getClass().getSimpleName()));}}
  finally {
   if(stream!=null)stream.close();
   if(socket!=null)try{socket.close();}catch(Throwable ignored){}
   synchronized(this){
    if(ticket==generation.get()){
     factory.stop();
     if(echo==ref)echo=null;
     if(player==socket)player=null;
     if(stream!=null && cast==stream){finalUnderruns=stream.underruns;cast=null;}
     try{host.command(17779,"CAP_START",5000);}catch(Throwable ignored){}
     if(!fromPlan||completed||positionMs>=3000){
      if(fromPlan&&completed&&positionMs<3000){prefs.edit().putString("voiceLast",track.id).apply();clearHeld();}
      worker=null;
      if(!"error".equals(state))state="idle";
      if(completed&&!closed&&!track.source.equals("cast")){
       String repeat=prefs.getString("repeat","off");
       try{if(waitingForQueue)action("NEXT");
        else if(repeat.equals("one"))play(track);else if(repeat.equals("list"))action("NEXT");
        else if(orderedQueue&&!voiceSelection&&index<playlist.size()&&playlist.get(index).id.equals(track.id)){
         for(int i=index+1;i<playlist.size();i++)if(sources.available(playlist.get(i))){play(playlist.get(i));break;}
        }}catch(Exception ignored){}
      }
     }
    }
   }
  }
  return completed||cancelled(ticket)||positionMs>=3000;
 }
 public synchronized boolean interrupt(){
  voiceHold=-1;generation.incrementAndGet();alarmListening=false;factory.stop();echo=null;if(cast!=null){finalUnderruns=cast.underruns;cast.close();cast=null;}Thread old=worker;worker=null;if(old!=null){old.interrupt();okhttp3.Call call=publicDownload;if(call!=null)call.cancel();HttpURLConnection connection=download;if(connection!=null)connection.disconnect();try{host.command(17778,"STOP",2000);}catch(Throwable ignored){}Socket socket=player;if(socket!=null)try{socket.close();}catch(Throwable ignored){} }
  paused=false;state="idle";try{if(!"OK".equals(host.command(17779,"CAP_START",5000)))return false;}catch(Throwable error){return false;}return true;
 }
 public synchronized void action(String action)throws Exception {
  if(!"VOLUME_UP".equals(action)&&!"VOLUME_DOWN".equals(action))voiceHold=-1;
  if("WIFI_SETUP".equals(action)){interrupt();host.setupWifi();return;}
  if("WAKE".equals(action)){host.wake();return;}
  if("INTERRUPT".equals(action)){interrupt();return;}
  if("STOP".equals(action)||"SLEEP".equals(action)){interrupt();clearHeld();positionMs=0;return;}
  if("NEXT".equals(action)||"PREVIOUS".equals(action)){if(stepVoice("NEXT".equals(action)))return;if(playlist.isEmpty())return;int next=waitingForQueue?("NEXT".equals(action)?-1:0):index;for(int i=0;i<playlist.size();i++){next=(next+("NEXT".equals(action)?1:playlist.size()-1))%playlist.size();if(sources.available(playlist.get(next))){play(playlist.get(next));return;}}return;}
  if("TOGGLE".equals(action)&&held()){action("RESUME");return;}
  if("TOGGLE".equals(action)){if(worker==null){if(voiceSelection&&selectedTrack!=null){start(selectedTrack,0,true);return;}for(int i=0;i<playlist.size();i++){NativeNetease.Track candidate=playlist.get((index+i)%playlist.size());if(sources.available(candidate)){play(candidate);return;}}List<NativeNetease.Track> choices=sources.list("");if(!choices.isEmpty())play(choices.get(0));return;}action=paused?"RESUME":"PAUSE";}
  if("PAUSE".equals(action)||"RESUME".equals(action)){if(worker==null){
    if("RESUME".equals(action)&&selectedTrack!=null)start(selectedTrack,durationMs>0&&positionMs>=durationMs-1000?0:positionMs,voiceSelection);
    else if("PAUSE".equals(action)&&selectedTrack!=null){paused=true;state="paused";rememberHeld();host.log("已暂停，保留位置 "+positionMs+"ms");}
    return;
   }if(!"OK".equals(host.command(17778,action,2000)))throw new IOException("music control rejected");paused="PAUSE".equals(action);state=paused?"paused":"playing";if(paused){
    factory.stop();host.command(17779,"CAP_START",5000);rememberHeld();
   }else{clearHeld();factory.start();}return;}
  if("VOLUME_UP".equals(action)||"VOLUME_DOWN".equals(action)){int value=Math.max(0,Math.min(16,level+("VOLUME_UP".equals(action)?1:-1)));if(!"OK".equals(host.command(17778,"LEVEL "+value,2000)))throw new IOException("volume rejected");level=value;save();}
 }
 NativeMusicSources musicSources(){return sources;}
 public JSONObject upload(String name,InputStream input,int size)throws Exception{return sources.upload(name,input,size);}
 public synchronized JSONObject details()throws Exception{CastBuffer c=cast;return new JSONObject().put("music_note",voiceNote).put("format",c==null?castFormat:c.format).put("buffer_ms",c==null?0:c.bufferedMs()).put("underruns",c==null?finalUnderruns:c.underruns).put("state",state).put("title",title).put("volume",level).put("position_ms",positionMs).put("duration_ms",durationMs).put("repeat",prefs.getString("repeat","off")).put("queue_count",playlist.size()).put("queue_revision",queueRevision).put("track",selectedTrack==null?JSONObject.NULL:sources.publicTrack(selectedTrack)).put("source",selectedTrack==null?"":selectedTrack.source);}
 private synchronized JSONObject queue()throws Exception{
  JSONArray tracks=new JSONArray();
  for(NativeNetease.Track t:playlist)if(sources.available(t))tracks.put(sources.publicTrack(t));
  return new JSONObject().put("revision",queueRevision).put("tracks",tracks);
 }
 private synchronized void rememberResults(List<NativeNetease.Track> rows){
  for(NativeNetease.Track t:rows){recentSearch.remove(t.id);recentSearch.put(t.id,t);}
  while(recentSearch.size()>256)recentSearch.remove(recentSearch.keySet().iterator().next());
 }
 private JSONObject mix(JSONObject request)throws Exception{
  if(request==null)throw new NativeSettings.Invalid(400,"请选择音乐源");
  NativeSettings.keys(request,"source_id","exclude","revision","replace_queue");
  boolean replace=request.has("replace_queue")&&NativeSettings.bool(request,"replace_queue");
  int revision=request.optInt("revision",-1);
  if(replace)synchronized(this){checkRevision(revision);}
  JSONObject pick=new JSONObject().put("source_id",NativeSettings.text(request,"source_id",80));
  if(request.has("exclude"))pick.put("exclude",request.get("exclude"));
  // Do not hold the audio lock while the configured providers are queried.
  NativeMixPicker result=new NativeMixPicker(sources,library,pick);
  JSONArray tracks=new JSONArray();
  for(NativeNetease.Track t:result.items)tracks.put(sources.publicTrack(t));
  JSONObject response=new JSONObject().put("tracks",tracks).put("total",tracks.length()).put("notice",result.notice);
  synchronized(this){
   if(replace){
    checkRevision(revision);
    if(!result.items.isEmpty()){
     for(NativeNetease.Track t:result.items)if(!sources.available(t))
      throw new NativeSettings.Invalid(409,"音乐源已更新，请重新换一批");
     List<NativeNetease.Track> previous=new ArrayList<NativeNetease.Track>(playlist);
     int oldIndex=index;boolean ordered=orderedQueue;
     playlist.clear();playlist.addAll(result.items);index=0;orderedQueue=true;
     if(!save()){
      playlist.clear();playlist.addAll(previous);index=oldIndex;orderedQueue=ordered;
      throw new NativeSettings.Invalid(500,"歌单保存失败，已保留原歌单");
     }
     queueRevision++;
     waitingForQueue=selectedTrack!=null&&!selectedTrack.source.equals("cast")&&
       ("playing".equals(state)||"paused".equals(state)||"loading".equals(state));
     if(waitingForQueue&&paused)rememberHeld();
    }
    response.put("revision",queueRevision);
   }
   rememberResults(result.items);
   return response;
  }
 }
 private void checkRevision(int revision)throws Exception{
  if(revision!=queueRevision)throw new NativeSettings.Invalid(409,"歌单已更新，请稍后重新换一批");
 }
 private JSONObject info(JSONObject request)throws Exception{
  if(request==null)throw new NativeSettings.Invalid(400,"缺少歌曲编号");
  NativeSettings.keys(request,"id");
  NativeNetease.Track t=selectedTrack;
  if(t==null||!t.id.equals(NativeSettings.text(request,"id",200)))throw new NativeSettings.Invalid(409,"当前歌曲已切换");
  NativeNetease net=library;
  JSONObject cfg="netease".equals(t.source)&&sources.enabled(t.source)
    ?new JSONObject().put("neteaseBase",net.gateway()).put("neteaseCookie",net.loginCookie()):sources.infoConfig(t);
  JSONObject data=NativeTrackInfo.load(t,cfg);
  if(selectedTrack!=t)throw new NativeSettings.Invalid(409,"当前歌曲已切换");
  return data;
 }
 private NativeNetease.Track resolveItem(String id,boolean queued)throws Exception{
  NativeNetease.Track t=null;
  if(queued){
   for(NativeNetease.Track entry:playlist)if(entry.id.equals(id)){t=entry;break;}
  }else{
   t=recentSearch.get(id);
   if(t==null)t=sources.lookup(id);
  }
  if(t==null||!sources.available(t))throw new NativeSettings.Invalid(409,"曲目已失效，请重新获取歌单");
  return t;
 }
 private synchronized JSONObject playWeb(JSONObject request)throws Exception{
  if(request==null)throw new NativeSettings.Invalid(400,"请选择曲目");
  NativeSettings.keys(request,"id","queue","from_queue");
  String id=NativeSettings.text(request,"id",160);
  boolean queued=request.has("from_queue")&&NativeSettings.bool(request,"from_queue");
  NativeNetease.Track chosen=resolveItem(id,queued);
  if(request.has("queue")){
   JSONArray ids=request.optJSONArray("queue");
   if(queued||ids==null||ids.length()<1||ids.length()>50)throw new NativeSettings.Invalid(400,"歌单应包含 1 至 50 首");
   // Resolve and validate the complete selection before touching the active queue.
   List<NativeNetease.Track> next=new ArrayList<NativeNetease.Track>();
   Set<String> seen=new HashSet<String>();
   for(int i=0;i<ids.length();i++){
    if(!(ids.opt(i) instanceof String)||ids.getString(i).length()>160)throw new NativeSettings.Invalid(400,"歌曲编号无效");
    if(seen.add(ids.getString(i)))next.add(resolveItem(ids.getString(i),false));
   }
   if(!seen.contains(id))throw new NativeSettings.Invalid(400,"所选歌曲不在歌单内");
   playlist.clear();playlist.addAll(next);orderedQueue=true;queueRevision++;
  }else if(!queued){
   List<NativeNetease.Track> all=sources.list(chosen.source);
   int selected=0;
   for(int i=0;i<all.size();i++)if(all.get(i).id.equals(id)){selected=i;break;}
   int begin=Math.max(0,selected-128);
   playlist.clear();playlist.addAll(all.subList(begin,Math.min(all.size(),begin+256)));orderedQueue=false;queueRevision++;
  }
  play(chosen);return details().put("accepted",true);
 }
 public JSONObject web(String route,JSONObject request)throws Exception{
  if(route.equals("/api/music/order"))return sources.order(request);
  if(route.equals("/api/music/queue"))return queue();
  if(route.equals("/api/music/info"))return info(request);
  if(route.equals("/api/music/mix"))return mix(request);
  if(route.equals("/api/music/nas-test"))return sources.testNas(request);
  if(route.equals("/api/music/qq-test"))return sources.testQQ(request);
  if(route.equals("/api/music/kugou-test"))return sources.testKugou(request);
  if(route.equals("/api/music/sources")){
   if(request==null)return sources.sources();
   JSONObject result=sources.modify(request);
   synchronized(this){queueRevision++;}
   return result;
  }
  if(route.equals("/api/music/jobs"))return sources.job();
  if(route.equals("/api/music/scan")){NativeSettings.keys(request,"source_id");return sources.scan(NativeSettings.text(request,"source_id",80));}
  if(route.equals("/api/music/status"))return details();
  if(route.equals("/api/music/library")){
   String query=request==null?"":NativeSettings.text(request,"query",256),source=request==null?"":NativeSettings.text(request,"source_id",80);int offset=request==null?0:request.optInt("offset",0),limit=request==null?50:request.optInt("limit",50);if(offset<0||limit<1||limit>100)throw new NativeSettings.Invalid(400,"分页范围无效");List<NativeNetease.Track> found=query.length()==0?sources.list(source):sources.search(query,source);
   if(source.equals(NativeNas.ID)||query.length()>0&&(searchable(source)||source.isEmpty()&&found.isEmpty())){
    Exception failure=null;
    for(JSONObject def:sources.ordered(false)){
     String id=def.getString("id");
     if(!source.isEmpty()&&!id.equals(source))continue;
     if(!searchable(id))continue;
     try{found=searchProvider(id,query);}
     catch(Exception e){failure=e;continue;}
     if(!found.isEmpty())break;
    }
    if(found.isEmpty()&&failure!=null)throw failure;
    rememberResults(found);
   }
   JSONArray result=new JSONArray();for(int i=offset;i<Math.min(found.size(),offset+limit);i++)result.put(sources.publicTrack(found.get(i)));return new JSONObject().put("tracks",result).put("total",found.size()).put("offset",offset);
  }
  if(route.equals("/api/music/play"))return playWeb(request);
  if(route.equals("/api/music/action")){
   NativeSettings.keys(request,"action","volume","repeat");String command=NativeSettings.text(request,"action",32);if(command.equals("SET_REPEAT")){String repeat=NativeSettings.text(request,"repeat",12);if(!Arrays.asList("off","list","one").contains(repeat))throw new NativeSettings.Invalid(400,"循环方式不支持");prefs.edit().putString("repeat",repeat).commit();}
   else if(command.equals("SET_VOLUME")){Object v=request.opt("volume");if(!(v instanceof Integer)||(Integer)v<0||(Integer)v>16)throw new NativeSettings.Invalid(400,"音量须为0到16");synchronized(this){if(!"OK".equals(host.command(17778,"LEVEL "+v,2000)))throw new IOException("volume rejected");level=(Integer)v;save();}}
   else{
    if(command.equals("PAUSE")&&!"playing".equals(state))throw new NativeSettings.Invalid(409,"当前没有正在播放的歌曲");
    if(command.equals("RESUME")&&!"paused".equals(state))throw new NativeSettings.Invalid(409,"请先选择曲目播放，暂停后才能继续");
    if(command.equals("STOP")&&"idle".equals(state))throw new NativeSettings.Invalid(409,"播放已经停止");
    if(!Arrays.asList("TOGGLE","PAUSE","RESUME","NEXT","PREVIOUS","STOP","VOLUME_UP","VOLUME_DOWN").contains(command))throw new NativeSettings.Invalid(400,"播放指令不支持");
    int before=generation.get();action(command);
    if((command.equals("NEXT")||command.equals("PREVIOUS"))&&before==generation.get())
     throw new NativeSettings.Invalid(409,"队列中没有可用曲目，请先从曲库选歌");}return details();
  }
  throw new NativeSettings.Invalid(404,"音乐接口不存在");
 }
 private void startKeys(){keyThread=new Thread(new Runnable(){public void run(){while(!closed){Process process=null;try{process=new ProcessBuilder("/system/bin/a1keys").redirectErrorStream(true).start();keys=process;BufferedReader in=new BufferedReader(new InputStreamReader(process.getInputStream(),"US-ASCII"));String line;while(!closed&&(line=in.readLine())!=null){if("READY".equals(line)){host.log("本机按键监听已启动，无需Linux");continue;}if(Arrays.asList("PREVIOUS","NEXT","TOGGLE","SLEEP","WAKE","WIFI_SETUP","VOLUME_UP","VOLUME_DOWN").contains(line)){final String command=line;try{action(command);}catch(Throwable error){host.log("本机按键失败 "+error.getClass().getSimpleName());}}}}catch(Throwable error){if(!closed)host.log("本机按键连接失败 "+error.getClass().getSimpleName());}finally{if(process!=null)process.destroy();if(keys==process)keys=null;}if(!closed)try{Thread.sleep(1000);}catch(InterruptedException ignored){}}}},"a1-local-keys");keyThread.start();}
 public void close(){closed=true;sources.close();interrupt();Process process=keys;if(process!=null)process.destroy();if(keyThread!=null)keyThread.interrupt();}
}
