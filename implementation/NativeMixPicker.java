package com.dingdong.wake;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import com.dingdong.wake.NativeNetease.Track;

/** Preview only. Fetch candidate metadata in parallel; never enqueue or download media here. */
final class NativeMixPicker {
 private static final Semaphore slots=new Semaphore(2);
 private static final ExecutorService pool=Executors.newFixedThreadPool(4);
 private static final int LIMIT=20;
 final List<Track> items=new ArrayList<Track>();
 final List<List<Track>> fresh=new ArrayList<List<Track>>(),old=new ArrayList<List<Track>>();
 private final Set<String> seen=new HashSet<String>(),names=new HashSet<String>();
 String notice="";
 private void take(List<List<Track>> groups){
  boolean more=true;
  while(more&&items.size()<LIMIT){
   more=false;
   for(List<Track> group:groups){
    while(!group.isEmpty()){
     Track t=group.remove(group.size()-1);
     String key=(t.title+"\n"+t.artist).trim().toLowerCase(Locale.ROOT);
     if(seen.contains(t.id)||names.contains(key))continue;
     seen.add(t.id);names.add(key);items.add(t);more=true;break;
    }
    if(items.size()==LIMIT)return;
   }
  }
 }
 NativeMixPicker(final NativeMusicSources sources,final NativeNetease library,JSONObject q)throws Exception{
  if(q==null)throw new NativeSettings.Invalid(400,"请选择音乐源");
  NativeSettings.keys(q,"source_id","exclude");
  String source=NativeSettings.text(q,"source_id",80);
  JSONArray ids=q.optJSONArray("exclude");
  if(ids!=null&&ids.length()>50)throw new NativeSettings.Invalid(400,"最多排除 50 首");
  Set<String> last=new HashSet<String>();
  if(ids!=null)for(int i=0;i<ids.length();i++)last.add(ids.optString(i));
  if(!source.isEmpty()&&!sources.enabled(source))throw new NativeSettings.Invalid(400,"请先配置并启用这个音乐源");
  if(!slots.tryAcquire())throw new NativeSettings.Invalid(429,"正在选歌，请稍后重试");
  List<Callable<List<Track>>> jobs=new ArrayList<Callable<List<Track>>>();
  try{
   for(JSONObject def:sources.ordered(false)){
    final String id=def.getString("id");
    if(!source.isEmpty()&&!source.equals(id))continue;
    jobs.add(new Callable<List<Track>>(){public List<Track> call()throws Exception{
     List<Track> result=NativeMusicMix.load(id,sources,library);
     List<Track> pool=new ArrayList<Track>(result);
     Collections.shuffle(pool);
     return pool;
    }});
   }
   int failures=0;
   for(Future<List<Track>> f:pool.invokeAll(jobs,10,TimeUnit.SECONDS)){
    List<Track> rows;
    try{rows=f.get();}catch(CancellationException e){failures++;continue;}
    catch(ExecutionException e){
     if(!source.isEmpty()&&e.getCause() instanceof NativeSettings.Invalid)throw (NativeSettings.Invalid)e.getCause();
     failures++;continue;
    }
    List<Track> a=new ArrayList<Track>(),b=new ArrayList<Track>();
    for(Track t:rows){
     if(t.id.isEmpty()||t.id.length()>160||!sources.enabled(t.source))continue;
     if(last.contains(t.id))b.add(t);else a.add(t);
     if(a.size()>=60)break;
    }
    if(!a.isEmpty())fresh.add(a);
    if(!b.isEmpty())old.add(b);
   }
   take(fresh);take(old);
   Collections.shuffle(items);
   if(ids!=null&&items.size()>1&&items.get(0).id.equals(ids.optString(0)))Collections.rotate(items,-1);
   if(failures>0)notice=failures+" 个来源暂不可用，请检查网关和登录状态。";
   if(items.isEmpty()&&failures==0)notice="没有可用曲目，请检查音乐源或扫描曲库。";
  }finally{slots.release();}
 }
}
