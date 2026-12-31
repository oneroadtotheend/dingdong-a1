package com.dingdong.wake;
import android.content.*;import android.os.Environment;import android.media.MediaMetadataRetriever;import android.util.AtomicFile;import org.json.*;import java.io.*;import java.net.*;import java.security.*;import java.util.*;import java.util.concurrent.*;
/** Device-owned source registry and bounded, atomic music indexing. */
public final class NativeMusicSources {
 private final Context context;private final AtomicFile definitions,indexFile;private JSONObject value;private JSONArray tracks=new JSONArray();private final ExecutorService scanner=Executors.newSingleThreadExecutor();private volatile boolean closed;private JSONObject job=new JSONObject();
 public NativeMusicSources(Context c)throws Exception{context=c;definitions=new AtomicFile(new File(c.getFilesDir(),"music-sources.json"));indexFile=new AtomicFile(new File(c.getFilesDir(),"music-source-index.json"));try{value=read(definitions,1048576);}catch(FileNotFoundException absent){JSONArray initial=new JSONArray().put(new JSONObject().put("id","local-library").put("name","音箱本地音乐").put("type","local").put("path",new File(c.getExternalFilesDir(null),"native-local").getPath()).put("enabled",true).put("priority",0)).put(new JSONObject().put("id","netease").put("name","网易云会员").put("type","netease").put("enabled",true).put("priority",100));value=new JSONObject().put("revision",0).put("sources",initial);write(definitions,value);}
  try{tracks=read(indexFile,4194304).getJSONArray("tracks");}catch(FileNotFoundException absent){InputStream input;try{input=new FileInputStream(new File(c.getFilesDir(),"music-catalog.json"));}catch(FileNotFoundException missing){input=c.getAssets().open("music-catalog.json");}JSONArray old;try{old=new JSONArray(new String(NativeHttp.read(input,1048576),"UTF-8"));}finally{input.close();}for(int i=0;i<old.length();i++){NativeNetease.Track t=NativeNetease.Track.parse(old.getJSONObject(i));if(t.local.startsWith("http"))continue;tracks.put(new NativeNetease.Track(t.id,t.title,t.artist,t.local,t.local.length()==0?"netease":"local-library").json());}write(indexFile,new JSONObject().put("tracks",tracks));}
  boolean changed=false;
  for(int i=0;i<tracks.length();i++){
   JSONObject item=tracks.getJSONObject(i),def=find(item.optString("source"));
   if(def==null||!"local".equals(def.optString("type")))continue;
   for(String key:new String[]{"title","artist"}){
    String original=item.optString(key),fixed=repairTag(original);
    if(!fixed.equals(original)){item.put(key,fixed);changed=true;}
   }
  }
  if(changed)write(indexFile,new JSONObject().put("tracks",tracks));
 }
 // Old ID3 tags may have been interpreted as Latin-1 by Android 4.4.
 private static String repairTag(String s){
  if(s.length()<4||!s.matches("[\\x00-\\xff]+"))return s;
  try{
   byte[] raw=s.getBytes("ISO-8859-1");
   for(String code:new String[]{"UTF-8","GBK"}){
    String decoded=new String(raw,code);
    if(Arrays.equals(raw,decoded.getBytes(code))&&decoded.matches(".*[一-龥]{2,}.*"))return decoded;
   }
  }catch(IOException ignored){}
  return s;
 }
 synchronized List<JSONObject> ordered(boolean localOnly)throws Exception{
  List<JSONObject> result=new ArrayList<JSONObject>();
  JSONArray all=value.getJSONArray("sources");
  for(int i=0;i<all.length();i++){
   JSONObject item=all.getJSONObject(i);
   if(item.optBoolean("enabled")&&(!localOnly||"local".equals(item.optString("type"))))
    result.add(new JSONObject().put("id",item.getString("id")).put("priority",item.getInt("priority")).put("type",item.getString("type")));
  }
  Collections.sort(result,new Comparator<JSONObject>(){public int compare(JSONObject a,JSONObject b){return a.optInt("priority")-b.optInt("priority");}});
  return result;
 }
 private static JSONObject read(AtomicFile f,int max)throws Exception{InputStream in=f.openRead();try{return new JSONObject(new String(NativeHttp.read(in,max),"UTF-8"));}finally{in.close();}}
 private static void write(AtomicFile f,JSONObject o)throws Exception{FileOutputStream out=null;try{out=f.startWrite();out.write(o.toString().getBytes("UTF-8"));f.finishWrite(out);out=null;}finally{if(out!=null)f.failWrite(out);}}
 private JSONObject find(String id)throws Exception{JSONArray a=value.getJSONArray("sources");for(int i=0;i<a.length();i++)if(a.getJSONObject(i).getString("id").equals(id))return a.getJSONObject(i);return null;}
 synchronized JSONObject infoConfig(NativeNetease.Track t)throws Exception{
  JSONObject cfg=find(t.source);
  return cfg==null||!available(t)?new JSONObject():new JSONObject(cfg.toString());
 }
 private static String clean(String s,int max)throws Exception{if(s==null||s.length()>max||s.matches("(?s).*[\\x00-\\x1f\\x7f].*"))throw new NativeSettings.Invalid(400,"名称或地址格式不正确");return s.trim();}
 public static String mediaUrl(String s)throws Exception{s=clean(s,4096);URI u=new URI(s);String scheme=u.getScheme(),host=u.getHost();if(host==null||u.getRawUserInfo()!=null||u.getRawFragment()!=null||u.getPort()==0||u.getPort()>65535)throw new NativeSettings.Invalid(400,"音乐地址格式不正确");if(!"https".equals(scheme)&&!("http".equals(scheme)&&(NativeSettings.local(host)||host.endsWith(".local")||host.indexOf('.')<0)))throw new NativeSettings.Invalid(400,"音乐地址须为 HTTPS 或局域网 HTTP");return s;}
 private File localRoot(String path)throws Exception{File f=new File(clean(path,1024)).getCanonicalFile();String root=Environment.getExternalStorageDirectory().getCanonicalPath(),p=f.getPath();if(!(p.equals(root)||p.startsWith(root+"/")||p.startsWith("/mnt/extsd/")||p.equals("/mnt/extsd")))throw new NativeSettings.Invalid(400,"本地音乐目录须位于 SD 卡共享存储");return f;}
 private static String publicUrl(String s){try{URI u=new URI(s);return new URI(u.getScheme(),null,u.getHost(),u.getPort(),u.getPath(),null,null).toString();}catch(Exception e){return "";}}
 public synchronized JSONObject sources()throws Exception{JSONArray a=value.getJSONArray("sources"),out=new JSONArray();for(int i=0;i<a.length();i++){JSONObject s=a.getJSONObject(i),p=new JSONObject().put("id",s.getString("id")).put("name",s.getString("name")).put("type",s.getString("type")).put("enabled",s.getBoolean("enabled")).put("priority",s.getInt("priority")).put("path",s.optString("path")).put("url",publicUrl(s.optString("url"))).put("login_configured",!s.optString("qqCookie").isEmpty()).put("token_configured",s.optString("token").length()>0).put("url_has_query",s.optString("url").contains("?"));if(NativeKugou.ID.equals(s.optString("id")))p.put("kg2lx_url",s.optString("lxBase"));if(NativeNas.ID.equals(s.optString("id")))p.put("username",s.optString("username")).put("password_configured",!s.optString("password").isEmpty()).put("bitrate",s.optInt("bitrate"));int count=0;for(int j=0;j<tracks.length();j++)if(tracks.getJSONObject(j).optString("source").equals(s.getString("id")))count++;p.put("track_count",count);out.put(p);}return new JSONObject().put("revision",value.getInt("revision")).put("sources",out).put("job",new JSONObject(job.toString()));}
 public synchronized JSONObject order(JSONObject input)throws Exception{
  if(input==null)throw new NativeSettings.Invalid(400,"请提交音乐源顺序");
  NativeSettings.keys(input,"revision","ids");
  if(!(input.opt("revision") instanceof Integer)||input.getInt("revision")!=value.getInt("revision"))
   throw new NativeSettings.Invalid(409,"其他页面已更新音乐源，请重新读取后排序");
  JSONArray ids=input.optJSONArray("ids");
  if(ids==null||ids.length()!=value.getJSONArray("sources").length())
   throw new NativeSettings.Invalid(400,"请提交当前全部音乐源");
  Set<String> seen=new HashSet<String>();
  JSONArray ordered=new JSONArray();
  for(int i=0;i<ids.length();i++){
   String id=ids.opt(i) instanceof String?ids.getString(i):"";
   JSONObject item=find(id);
   if(item==null||!seen.add(id))throw new NativeSettings.Invalid(400,"音乐源不存在或重复");
   ordered.put(new JSONObject(item.toString()).put("priority",10*(i+1)));
  }
  // Keep credentials, enabled flags, instance IDs, and indexes intact.
  JSONObject next=new JSONObject(value.toString()).put("sources",ordered).put("revision",value.getInt("revision")+1);
  write(definitions,next);value=next;
  return sources();
 }
 public JSONObject modify(JSONObject request)throws Exception{
  JSONObject s=request.optJSONObject("source"),fresh=null;
  if("save".equals(request.optString("action"))&&s!=null&&NativeKugou.ID.equals(s.optString("id"))&&NativeKugou.TYPE.equals(s.optString("type")))fresh=NativeKg2lx.prepare(s);
  return applySources(request,fresh);
 }
 private synchronized JSONObject applySources(JSONObject request,JSONObject fresh)throws Exception{NativeSettings.keys(request,"revision","action","source","id");if(!(request.opt("revision") instanceof Integer)||request.getInt("revision")!=value.getInt("revision"))throw new NativeSettings.Invalid(409,"音乐源已改变，请重新读取");String action=NativeSettings.text(request,"action",24),id;JSONObject replacement=null;
  if(action.equals("save")){JSONObject s=NativeSettings.object(request,"source");NativeSettings.keys(s,"id","name","type","path","url","token","clear_token","enabled","priority","username","password","bitrate","clear_login","kg2lx_script","clear_kg2lx");id=NativeSettings.text(s,"id",80);if(id.length()==0)id="source-"+UUID.randomUUID().toString();if(!id.matches("[a-zA-Z0-9_-]{1,80}"))throw new NativeSettings.Invalid(400,"音乐源标识格式不正确");JSONObject old=find(id);if(old==null&&value.getJSONArray("sources").length()>=24)throw new NativeSettings.Invalid(400,"最多24个音乐源");String type=NativeSettings.text(s,"type",24),name=NativeSettings.text(s,"name",80);if(name.length()==0||!Arrays.asList("local","m3u","json","netease","qqmusic","qqapi","navidrome",NativeKugou.TYPE).contains(type))throw new NativeSettings.Invalid(400,"音乐源名称或类型无效");if(old!=null&&!old.getString("type").equals(type)||type.equals("netease")&&!id.equals("netease"))throw new NativeSettings.Invalid(400,"请新建音乐源来更换类型");Object priority=s.opt("priority");if(!(priority instanceof Integer)||(Integer)priority<0||(Integer)priority>1000)throw new NativeSettings.Invalid(400,"优先级须为0到1000");replacement=new JSONObject().put("id",id).put("name",name).put("type",type).put("enabled",NativeSettings.bool(s,"enabled")).put("priority",priority);
   if(type.equals(NativeNas.TYPE)!=id.equals(NativeNas.ID))throw new NativeSettings.Invalid(400,"请使用 NAS 专用配置");
   if(type.equals(NativeNas.TYPE)){
    JSONObject cfg=NativeNas.configure(s,old);
    for(String field:new String[]{"url","username","password","bitrate","instance"})replacement.put(field,cfg.get(field));
   }
   if(type.equals(NativeQqMusic.TYPE)!=id.equals(NativeQqMusic.ID))throw new NativeSettings.Invalid(400,"请使用 QQ 音乐专用配置");
   if(type.equals(NativeKugou.TYPE)!=id.equals(NativeKugou.ID))throw new NativeSettings.Invalid(400,"请使用酷狗音乐专用配置");
   if(type.equals(NativeQqMusic.TYPE)||type.equals(NativeKugou.TYPE)){
    boolean qq=type.equals(NativeQqMusic.TYPE);
    String root=NativeSettings.text(s,"url",1024);
    replacement.put("url",qq?NativeQqMusic.root(root):NativeKugou.root(root));
    gatewayToken(s,replacement,old);
    boolean unchanged=old!=null&&old.optString("url").equals(replacement.getString("url"))&&old.optString("token").equals(replacement.optString("token"));
    if(!qq){
     NativeKg2lx.attach(s,replacement,old,fresh);
     unchanged=unchanged&&replacement.optString("lxAuth").equals(old.optString("lxAuth"))&&replacement.optString("lxBase").equals(old.optString("lxBase"));
    }
    if(qq&&old!=null&&!old.optString("qqCookie").isEmpty()&&!s.optBoolean("clear_login")){
     if(!unchanged)throw new NativeSettings.Invalid(400,"更换 QQ 网关或访问口令时，请勾选清除旧登录状态，保存后再扫码");
     replacement.put("qqCookie",old.optString("qqCookie"));
    }
    replacement.put("instance",unchanged?old.getString("instance"):UUID.randomUUID().toString());
   }
   if(type.equals("local"))replacement.put("path",localRoot(NativeSettings.text(s,"path",1024)).getPath());
   if(type.equals("m3u")||type.equals("json")||type.equals("qqmusic")){String url=NativeSettings.text(s,"url",4096);if(url.length()==0&&old!=null)url=old.optString("url");replacement.put("url",mediaUrl(url)).put("token",old==null?"":old.optString("token"));NativeSettings.secret(s,"token",replacement,"token","clear_token",4096);}
  }else if(action.equals("delete")){id=NativeSettings.text(request,"id",80);if(id.equals("netease"))throw new NativeSettings.Invalid(400,"网易云源可停用，不能删除");if(find(id)==null)throw new NativeSettings.Invalid(404,"音乐源不存在");}else throw new NativeSettings.Invalid(400,"操作不支持");
  JSONObject old=find(id);boolean contentChanged=replacement==null||old!=null&&(!old.optString("path").equals(replacement.optString("path"))||!old.optString("url").equals(replacement.optString("url"))||!old.optString("token").equals(replacement.optString("token")));JSONArray list=new JSONArray();boolean added=false;JSONArray before=value.getJSONArray("sources");for(int i=0;i<before.length();i++){JSONObject s=before.getJSONObject(i);if(s.getString("id").equals(id)){if(replacement!=null){list.put(replacement);added=true;}}else list.put(s);}if(replacement!=null&&!added)list.put(replacement);
  JSONObject updated=new JSONObject().put("revision",value.getInt("revision")+1).put("sources",list);write(definitions,updated);value=updated;if(contentChanged){JSONArray kept=new JSONArray();for(int i=0;i<tracks.length();i++)if(!tracks.getJSONObject(i).optString("source").equals(id))kept.put(tracks.getJSONObject(i));write(indexFile,new JSONObject().put("tracks",kept));tracks=kept;}return sources();
 }
 private void gatewayToken(JSONObject input,JSONObject cfg,JSONObject old)throws Exception{
  boolean same=old!=null&&cfg.getString("url").equals(old.optString("url"));
  cfg.put("token",same?old.optString("token"):"");
  NativeSettings.secret(input,"token",cfg,"token","clear_token",4096);
  if(!same&&old!=null&&!old.optString("token").isEmpty()&&cfg.optString("token").isEmpty()&&!input.optBoolean("clear_token"))
   throw new NativeSettings.Invalid(400,"更换网关时请重新填写口令或选择清除口令");
 }
 synchronized JSONObject loginConfig(String url,int revision)throws Exception{
  JSONObject cfg=find(NativeQqMusic.ID);
  if(cfg==null)throw new NativeSettings.Invalid(400,"请先保存 QQ 音乐网关。");
  if(revision!=value.getInt("revision")||!cfg.getString("url").equals(url))
   throw new NativeSettings.Invalid(409,"QQ 音乐配置已变更，请刷新页面后扫码。");
  return new JSONObject().put("token",cfg.optString("token"));
 }
 synchronized int loginSave(String url,int revision,String credential)throws Exception{
  loginConfig(url,revision);
  JSONObject updated=new JSONObject(value.toString());
  JSONArray a=updated.getJSONArray("sources");
  for(int i=0;i<a.length();i++){
   JSONObject s=a.getJSONObject(i);
   if(NativeQqMusic.ID.equals(s.optString("id")))s.put("qqCookie",credential);
  }
  updated.put("revision",revision+1);write(definitions,updated);value=updated;
  return revision+1;
 }
 JSONObject testQQ(JSONObject request)throws Exception{
  if(request==null)throw new NativeSettings.Invalid(400,"请提交网关地址");
  NativeSettings.keys(request,"url","token","clear_token","clear_login");
  JSONObject cfg=new JSONObject().put("url",NativeQqMusic.root(NativeSettings.text(request,"url",1024))).put("instance","test");
  synchronized(this){
   JSONObject old=find(NativeQqMusic.ID);
   gatewayToken(request,cfg,old);
   if(old!=null&&old.optString("url").equals(cfg.getString("url"))&&old.optString("token").equals(cfg.optString("token"))&&!request.optBoolean("clear_login"))
    cfg.put("qqCookie",old.optString("qqCookie"));
  }
  return new JSONObject().put("count",NativeQqMusic.search(cfg,"晴天").size());
 }
 JSONObject testKugou(JSONObject request)throws Exception{
  if(request==null)throw new NativeSettings.Invalid(400,"请提交酷狗网关地址");
  NativeSettings.keys(request,"url","token","clear_token","kg2lx_script","clear_kg2lx");
  JSONObject cfg=new JSONObject().put("url",NativeKugou.root(NativeSettings.text(request,"url",1024))).put("instance","test");
  JSONObject fresh=NativeKg2lx.prepare(request);
  synchronized(this){
   JSONObject old=find(NativeKugou.ID);
   gatewayToken(request,cfg,old);
   NativeKg2lx.attach(request,cfg,old,fresh);
  }
  if(fresh==null&&NativeKg2lx.active(cfg))NativeKg2lx.verify(cfg);
  return new JSONObject().put("count",NativeKugou.search(cfg,"晴天").size()).put("kg2lx_verified",NativeKg2lx.active(cfg));
 }
 private synchronized JSONObject kugouConfig()throws Exception{
  if(!enabled(NativeKugou.ID))throw new NativeSettings.Invalid(400,"请先配置并启用酷狗音乐");
  return new JSONObject(find(NativeKugou.ID).toString());
 }
 List<NativeNetease.Track> kugouSearch(String query)throws Exception{return NativeKugou.search(kugouConfig(),query);}
 String kugouUrl(NativeNetease.Track t)throws Exception{return NativeKugou.resolve(kugouConfig(),t);}
 JSONObject testNas(JSONObject input)throws Exception{
  if(input==null)throw new NativeSettings.Invalid(400,"请提交 NAS 配置");
  NativeSettings.keys(input,"url","username","password","bitrate");
  JSONObject cfg;
  synchronized(this){cfg=NativeNas.configure(input,find(NativeNas.ID));}
  return NativeNas.test(cfg);
 }
 private synchronized JSONObject nasConfig()throws Exception{
  if(!enabled(NativeNas.ID))throw new NativeSettings.Invalid(400,"请先配置并启用本地 NAS");
  return new JSONObject(find(NativeNas.ID).toString());
 }
 List<NativeNetease.Track> nasSearch(String query)throws Exception{return NativeNas.search(nasConfig(),query);}
 String nasUrl(NativeNetease.Track t)throws Exception{return NativeNas.resolve(nasConfig(),t);}
 private synchronized JSONObject qqConfig()throws Exception{
  JSONObject s=find(NativeQqMusic.ID);
  if(s==null||!s.optBoolean("enabled"))throw new NativeSettings.Invalid(400,"请先配置并启用 QQ 音乐");
  return new JSONObject(s.toString());
 }
 List<NativeNetease.Track> qqSearch(String query)throws Exception{return NativeQqMusic.search(qqConfig(),query);}
 String qqUrl(NativeNetease.Track t)throws Exception{return NativeQqMusic.resolve(qqConfig(),t);}
 public synchronized boolean enabled(String id){try{JSONObject s=find(id);return s!=null&&s.optBoolean("enabled");}catch(Exception e){return false;}}
 public synchronized NativeNetease.Track lookup(String id)throws Exception{for(int i=0;i<tracks.length();i++){JSONObject t=tracks.getJSONObject(i);if(t.getString("id").equals(id))return NativeNetease.Track.parse(t);}return null;}
 public synchronized boolean available(NativeNetease.Track t){try{if(t.source.equals("cast"))return DlnaRequest.media(t.local);if(!enabled(t.source))return false;if(t.source.equals("netease"))return true;if(t.source.equals(NativeNas.ID))return t.id.startsWith("nas-"+find(t.source).getString("instance")+"-")&&t.local.isEmpty();if(t.source.equals(NativeKugou.ID))return NativeKugou.owns(find(t.source),t);if(t.source.equals(NativeQqMusic.ID))return t.id.startsWith("qq-"+find(t.source).getString("instance")+"-")&&t.local.isEmpty();NativeNetease.Track saved=lookup(t.id);return saved!=null&&saved.source.equals(t.source)&&saved.local.equals(t.local);}catch(Exception e){return false;}}
 public synchronized List<NativeNetease.Track> list(String source){List<NativeNetease.Track> out=new ArrayList<NativeNetease.Track>();try{for(int i=0;i<tracks.length();i++){NativeNetease.Track t=NativeNetease.Track.parse(tracks.getJSONObject(i));if(enabled(t.source)&&(source.length()==0||source.equals(t.source)))out.add(t);}}catch(Exception ignored){}return out;}
 private static int score(NativeNetease.Track t,String query){String q=query.toLowerCase(Locale.ROOT).replace("的"," ").trim(),name=t.title.toLowerCase(Locale.ROOT);int score=0;if(name.equals(q))score=200;else if(name.contains(q)||name.length()>1&&q.replace(" ","").contains(name))score=120;for(String part:q.split("\\s+"))if(part.length()>0&&name.contains(part))score+=50;if(score>0&&q.contains(t.artist.toLowerCase(Locale.ROOT)))score+=30;return score;}
 public synchronized List<NativeNetease.Track> search(final String query,String source){List<NativeNetease.Track> out=list(source);Iterator<NativeNetease.Track> it=out.iterator();while(it.hasNext())if(score(it.next(),query)==0)it.remove();Collections.sort(out,new Comparator<NativeNetease.Track>(){public int compare(NativeNetease.Track a,NativeNetease.Track b){try{int p=find(a.source).getInt("priority")-find(b.source).getInt("priority");return p!=0?p:score(b,query)-score(a,query);}catch(Exception e){return 0;}}});return out;}
 public synchronized JSONObject publicTrack(NativeNetease.Track t)throws Exception{JSONObject s=find(t.source);return new JSONObject().put("id",t.id).put("title",t.title).put("artist",t.artist).put("source",t.source).put("source_name",s==null?"局域网投送":s.optString("name")).put("kind",t.source.equals(NativeNas.ID)?"nas":t.source.equals(NativeKugou.ID)?NativeKugou.TYPE:t.source.equals(NativeQqMusic.ID)?"qqapi":t.local.length()==0?"netease":t.local.startsWith("http")?"network":"local");}
 public synchronized String bearer(NativeNetease.Track t)throws Exception{if(t.source.equals("cast")||t.source.equals("netease"))return "";JSONObject s=find(t.source);if(s==null)return "";return bearerFor(t,t.local);}
 public synchronized String bearerFor(NativeNetease.Track t,String url)throws Exception{if(!available(t))return "";JSONObject s=find(t.source);if(s==null)return "";URI a=new URI(s.optString("url")),b=new URI(url);return Objects.equals(a.getScheme(),b.getScheme())&&Objects.equals(a.getHost(),b.getHost())&&a.getPort()==b.getPort()?s.optString("token"):"";}
 public synchronized JSONObject job(){try{return new JSONObject(job.toString());}catch(Exception e){return new JSONObject();}}
 public synchronized JSONObject scan(String id)throws Exception{if(job.optString("state").equals("running"))throw new NativeSettings.Invalid(409,"已有扫描正在运行");JSONObject s=find(id);if(s==null||id.equals(NativeNas.ID)||id.equals(NativeQqMusic.ID)||id.equals(NativeKugou.ID)||s.getString("type").equals("netease"))throw new NativeSettings.Invalid(400,"请选择本地目录或网络歌单，在线音乐源请直接搜索");final JSONObject snapshot=new JSONObject(s.toString());final int revision=value.getInt("revision");job=new JSONObject().put("state","running").put("source_id",id).put("count",0);scanner.execute(new Runnable(){public void run(){try{List<NativeNetease.Track> found=build(snapshot);synchronized(NativeMusicSources.this){if(closed||value.getInt("revision")!=revision)throw new IOException("configuration changed");JSONArray updated=new JSONArray();for(int i=0;i<tracks.length();i++)if(!tracks.getJSONObject(i).optString("source").equals(snapshot.getString("id")))updated.put(tracks.getJSONObject(i));for(NativeNetease.Track t:found)updated.put(t.json());write(indexFile,new JSONObject().put("tracks",updated));tracks=updated;job.put("state","done").put("count",found.size());}}catch(Exception e){synchronized(NativeMusicSources.this){try{job.put("state","error").put("error","扫描未完成，请检查目录、地址或访问口令");}catch(Exception ignored){}}}}});return job();}
 private static String id(String source,String path)throws Exception{byte[] sum=MessageDigest.getInstance("SHA-256").digest(path.getBytes("UTF-8"));StringBuilder b=new StringBuilder("lib-"+source+"-");for(int i=0;i<12;i++)b.append(String.format(Locale.US,"%02x",sum[i]&255));return b.toString();}
 private List<NativeNetease.Track> build(JSONObject s)throws Exception{List<NativeNetease.Track> out=new ArrayList<NativeNetease.Track>();String source=s.getString("id");if(s.getString("type").equals("local")){File root=localRoot(s.getString("path"));if(!root.isDirectory())throw new IOException("directory unavailable");walk(root,root,0,new HashSet<String>(),out,source);return out;}
  String location=mediaUrl(s.getString("url"));HttpURLConnection c=NativeHttp.open(location);c.setInstanceFollowRedirects(false);c.setReadTimeout(12000);if(s.optString("token").length()>0)c.setRequestProperty("Authorization","Bearer "+s.getString("token"));String text;try{if(c.getResponseCode()!=200)throw new IOException("catalog unavailable");InputStream in=c.getInputStream();try{text=new String(NativeHttp.read(in,2097152),"UTF-8");}finally{in.close();}}finally{c.disconnect();}URI base=new URI(location);
  if(s.getString("type").equals("json")||s.getString("type").equals("qqmusic")){Object parsed=new JSONTokener(text).nextValue();JSONArray a=parsed instanceof JSONArray?(JSONArray)parsed:((JSONObject)parsed).getJSONArray("tracks");for(int i=0;i<a.length();i++){JSONObject t=a.getJSONObject(i);String url=mediaUrl(base.resolve(t.getString("url")).toString());out.add(new NativeNetease.Track(id(source,url),clean(t.optString("title","歌曲"),256),clean(t.optString("artist"),256),url,source));budget(out.size());}}
  else{String title="";for(String line:text.replace("\ufeff","").split("\\r?\\n")){line=line.trim();if(line.startsWith("#EXT-X-"))throw new IOException("HLS is not a file playlist");if(line.startsWith("#EXTINF:")){int comma=line.indexOf(',');title=comma>=0?line.substring(comma+1).trim():"";}else if(line.length()>0&&!line.startsWith("#")){String url=mediaUrl(base.resolve(line).toString());String name=title.length()>0?title:new File(new URI(url).getPath()).getName();out.add(new NativeNetease.Track(id(source,url),clean(name,256),"",url,source));title="";budget(out.size());}}}return out;
 }
 private void budget(int n)throws Exception{if(closed||Thread.currentThread().isInterrupted())throw new InterruptedException();if(n>1000)throw new IOException("catalog exceeds 1000 tracks");}
 private void walk(File root,File directory,int depth,Set<String> seen,List<NativeNetease.Track> out,String source)throws Exception{budget(out.size());String canonical=directory.getCanonicalPath();if(depth>12||!seen.add(canonical)||!canonical.equals(root.getCanonicalPath())&&!canonical.startsWith(root.getCanonicalPath()+"/"))return;File[] files=directory.listFiles();if(files==null)throw new IOException("directory unreadable");if(files.length>10000)throw new IOException("directory too large");Arrays.sort(files);for(File file:files){budget(out.size());if(file.getName().startsWith("."))continue;if(file.isDirectory()){walk(root,file,depth+1,seen,out,source);continue;}String path=file.getCanonicalPath();if(!path.startsWith(root.getCanonicalPath()+"/")||!file.getName().toLowerCase(Locale.US).matches(".*\\.(mp3|flac|wav|m4a|aac|ogg|opus)$"))continue;String title=file.getName().replaceFirst("\\.[^.]+$",""),artist="",key=id(source,path);synchronized(this){for(int i=0;i<tracks.length();i++){NativeNetease.Track old=NativeNetease.Track.parse(tracks.getJSONObject(i));if(old.source.equals(source)&&old.local.equals(path)){key=old.id;title=old.title;artist=old.artist;break;}}}MediaMetadataRetriever metadata=new MediaMetadataRetriever();try{metadata.setDataSource(path);String t=metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),a=metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);if(t!=null&&t.length()>0)title=t;if(a!=null)artist=a;}catch(Exception ignored){}finally{metadata.release();}out.add(new NativeNetease.Track(key,clean(repairTag(title),256),clean(repairTag(artist),256),path,source));budget(out.size());}}
 public JSONObject upload(String name,InputStream input,int size)throws Exception{
  name=clean(name,120);if(!new File(name).getName().equals(name)||name.contains("\\")||!name.toLowerCase(Locale.US).matches(".+\\.(mp3|flac|wav|m4a|aac|ogg|opus)$"))throw new NativeSettings.Invalid(400,"请上传支持的音频文件，文件名不能包含目录");if(size<1||size>60000000)throw new NativeSettings.Invalid(400,"单个文件上限60MB");
  File directory=new File(context.getExternalFilesDir(null),"native-local");if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("upload storage unavailable");File target=new File(directory,name);if(target.exists())throw new NativeSettings.Invalid(409,"同名文件已存在，请修改文件名");File pending=new File(directory,".incoming-"+UUID.randomUUID()+".pending");
  try{FileOutputStream out=new FileOutputStream(pending);try{byte[] buffer=new byte[32768];int left=size,n;while(left>0&&(n=input.read(buffer,0,Math.min(left,buffer.length)))>0){out.write(buffer,0,n);left-=n;}if(left!=0)throw new IOException("upload incomplete");out.getFD().sync();}finally{out.close();}if(target.exists()||!pending.renameTo(target))throw new IOException("cannot publish upload");}finally{pending.delete();}
  String source="";synchronized(this){JSONArray entries=value.getJSONArray("sources");for(int i=0;i<entries.length();i++){JSONObject e=entries.getJSONObject(i);if(e.optString("type").equals("local")&&localRoot(e.optString("path")).equals(directory.getCanonicalFile())){source=e.getString("id");break;}}if(source.length()==0){source="uploads-"+UUID.randomUUID();entries.put(new JSONObject().put("id",source).put("name","网页上传的音乐").put("type","local").put("path",directory.getCanonicalPath()).put("enabled",true).put("priority",0));value.put("revision",value.getInt("revision")+1);write(definitions,value);}}
  return new JSONObject().put("source_id",source).put("bytes",size).put("name",name);
 }
 public void close(){closed=true;scanner.shutdownNow();}
}
