package com.dingdong.wake;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.*;
import android.os.PowerManager;
import android.os.SystemClock;
import org.json.*;
import java.util.*;
import java.text.SimpleDateFormat;
import java.util.regex.*;

/** A single RTC alarm is always armed for the earliest enabled item. */
final class NativeAlarms {
    static final String FIRE="com.dingdong.wake.LOCAL_ALARM";
    private final Context ctx;
    private final SharedPreferences prefs;
    private final PendingIntent timer;
    private final AlarmManager manager;
    private final LocalMusicController music;
    private final LocalMusicController.Host host;
    private JSONObject store;
    private volatile String active="";
    private volatile int generation;
    private final Object output=new Object();
    private boolean bellInFlight;
    private String tone(){
        String value=store.optString("tone",AlarmTones.DEFAULT);
        return AlarmTones.known(value)?value:AlarmTones.DEFAULT;
    }
    private final BroadcastReceiver clock=new BroadcastReceiver(){
        public void onReceive(Context c,Intent intent){
            try {tick(Intent.ACTION_TIMEZONE_CHANGED.equals(intent.getAction()));}
            catch(Exception e){WakeService.log("闹钟校时失败 "+e.getClass().getSimpleName());}
        }
    };
    NativeAlarms(Context c,LocalMusicController player,LocalMusicController.Host h)throws Exception{
        ctx=c;music=player;host=h;
        prefs=c.getSharedPreferences("local-alarms",0);
        store=new JSONObject(prefs.getString("data","{\"items\":[],\"revision\":0}"));
        manager=(AlarmManager)c.getSystemService(Context.ALARM_SERVICE);
        timer=PendingIntent.getService(c,268,new Intent(c,WakeService.class).setAction(FIRE),PendingIntent.FLAG_UPDATE_CURRENT);
        IntentFilter f=new IntentFilter(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        c.registerReceiver(clock,f);
        tick(false);
    }
    private static NativeSettings.Invalid bad(String reason){return new NativeSettings.Invalid(400,reason);}
    private static int number(JSONObject in,String key,int min,int max)throws Exception{
        Object n=in.opt(key);
        if(!(n instanceof Integer)||(Integer)n<min||(Integer)n>max)throw bad("闹钟参数超出范围");
        return (Integer)n;
    }
    // Monday = bit 0, Sunday = bit 6. Zero means one occurrence.
    static long next(String time,int days,long now,int skipDays){
        Calendar cal=Calendar.getInstance();
        cal.setTimeInMillis(now);
        cal.add(Calendar.DATE,skipDays);
        cal.set(Calendar.HOUR_OF_DAY,Integer.parseInt(time.substring(0,2)));
        cal.set(Calendar.MINUTE,Integer.parseInt(time.substring(3)));
        cal.set(Calendar.SECOND,0);cal.set(Calendar.MILLISECOND,0);
        for(int n=0;n<=7;n++){
            int bit=(cal.get(Calendar.DAY_OF_WEEK)+5)%7;
            if(cal.getTimeInMillis()>now&&(days==0||(days&(1<<bit))!=0))return cal.getTimeInMillis();
            cal.add(Calendar.DATE,1);
        }
        throw new IllegalStateException();
    }
    private static void schedule(JSONObject item,long now,int skip)throws Exception{
        item.put("next",item.getBoolean("enabled")?next(item.getString("time"),item.getInt("days"),now,skip):0);
    }
    private void commit(JSONObject state)throws Exception{
        state.put("revision",store.getInt("revision")+1);
        if(!prefs.edit().putString("data",state.toString()).commit())throw new java.io.IOException("alarm storage");
        store=state;
    }
    private void arm()throws Exception{
        long first=Long.MAX_VALUE;
        JSONArray list=store.getJSONArray("items");
        for(int i=0;i<list.length();i++){
            long at=list.getJSONObject(i).optLong("next");
            if(at>0)first=Math.min(first,at);
        }
        if(store.optLong("snooze")>0)first=Math.min(first,store.getLong("snooze"));
        if(store.optLong("test")>0)first=Math.min(first,store.getLong("test"));
        if(first==Long.MAX_VALUE)manager.cancel(timer);
        else manager.setExact(AlarmManager.RTC_WAKEUP,first,timer);
    }
    synchronized void tick(boolean zone)throws Exception{
        long now=System.currentTimeMillis();
        JSONObject copy=new JSONObject(store.toString());
        JSONArray list=copy.getJSONArray("items");
        boolean changed=false;
        String fire="";
        if(copy.optLong("test")>0&&copy.getLong("test")<=now){
            copy.remove("test");copy.put("tested",now);changed=true;
            WakeService.log("闹钟静音自检已触发");
        }
        if(copy.optLong("snooze")>0&&copy.getLong("snooze")<=now){
            if(now-copy.getLong("snooze")<120000)fire=copy.optString("snoozeId");
            copy.remove("snooze");copy.remove("snoozeId");changed=true;
        }
        for(int i=0;i<list.length();i++){
            JSONObject item=list.getJSONObject(i);
            if(!item.getBoolean("enabled"))continue;
            long at=item.getLong("next");
            if(at<=now){
                if(now-at<120000)fire=item.getString("id");
                if(item.getInt("days")==0)item.put("enabled",false);
                schedule(item,now,0);changed=true;
            }else if(zone||item.getInt("days")!=0&&at-now>86400000L*7+3600000){
                schedule(item,now,0);changed=true;
            }
        }
        if(changed)commit(copy);
        arm();
        if(!fire.isEmpty())ring(fire);
    }
    private JSONObject view()throws Exception{
        JSONObject v=new JSONObject(store.toString());
        SimpleDateFormat fmt=new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA);
        JSONArray list=v.getJSONArray("items");
        for(int i=0;i<list.length();i++){
            JSONObject item=list.getJSONObject(i);
            if(item.optLong("next")>0)item.put("display",fmt.format(new Date(item.getLong("next"))));
        }
        if(v.has("snooze"))v.put("later",fmt.format(new Date(v.getLong("snooze"))));
        v.put("tone",tone()).put("tones",AlarmTones.choices());
        return v.put("active",active).put("zone",TimeZone.getDefault().getID()).put("clock",fmt.format(new Date()));
    }
    synchronized JSONObject web(JSONObject in)throws Exception{
        if(in==null)return view();
        String action=NativeSettings.text(in,"action",16);
        if("stop".equals(action)){dismiss();return view();}
        if("test".equals(action)){
            JSONObject c=new JSONObject(store.toString());c.put("test",System.currentTimeMillis()+5000);c.remove("tested");
            commit(c);arm();return view();
        }
        if("snooze".equals(action)){
            if(active.isEmpty())throw bad("当前没有响铃");
            JSONObject c=new JSONObject(store.toString());
            c.put("snooze",System.currentTimeMillis()+300000).put("snoozeId",active);
            commit(c);dismiss();arm();return view();
        }
        if(store.getInt("revision")!=in.optInt("revision",-1))throw new NativeSettings.Invalid(409,"闹钟已改变，请刷新后重试");
        JSONObject c=new JSONObject(store.toString());
        if("tone".equals(action)){
            String value=NativeSettings.text(in,"tone",24);
            if(!AlarmTones.known(value))throw bad("请选择列表中的铃声");
            if(!value.equals(tone()))commit(c.put("tone",value));
            return view();
        }
        if("cancelLater".equals(action)){c.remove("snooze");c.remove("snoozeId");commit(c);arm();return view();}
        JSONArray list=c.getJSONArray("items");
        String id=NativeSettings.text(in,"id",64);
        int index=-1;
        for(int i=0;i<list.length();i++)if(id.equals(list.getJSONObject(i).getString("id")))index=i;
        if(index<0&&(!id.isEmpty()||!"save".equals(action)))throw bad("找不到此闹钟");
        long now=System.currentTimeMillis();
        if("delete".equals(action))list.remove(index);
        else if("toggle".equals(action)){
            JSONObject item=list.getJSONObject(index);
            item.put("enabled",NativeSettings.bool(in,"enabled"));
            schedule(item,now,0);
        }else if("save".equals(action)){
            String time=NativeSettings.text(in,"time",5);
            if(!time.matches("([01][0-9]|2[0-3]):[0-5][0-9]"))throw bad("请选择有效时间");
            if(index<0&&list.length()>=32)throw bad("最多保存 32 个闹钟");
            JSONObject item=new JSONObject().put("id",index<0?UUID.randomUUID().toString():id)
                .put("time",time).put("days",number(in,"days",0,127)).put("label",NativeSettings.text(in,"label",32))
                .put("enabled",NativeSettings.bool(in,"enabled"));
            schedule(item,now,in.optBoolean("tomorrow")&&item.getInt("days")==0?1:0);
            if(index<0)list.put(item);else list.put(index,item);
        }else throw bad("未知的闹钟操作");
        if(!id.isEmpty()&&id.equals(c.optString("snoozeId"))){c.remove("snoozeId");c.remove("snooze");}
        commit(c);arm();
        if(!id.isEmpty()&&id.equals(active))dismiss();
        return view();
    }
    boolean ringing(){return !active.isEmpty();}
    synchronized boolean dismiss(){
        if(active.isEmpty())return false;
        generation++;active="";
        WakeService.log("闹钟停止请求 当前正在出声="+bellInFlight);
        stopBell();
        WakeService.log("本机闹钟已停止");return true;
    }
    // Send PLAYF under the same lock as dismiss, but release it while awaiting EOF.
    // A late ring request cannot be queued behind the next "我在".
    private void stopBell(){
        if(!bellInFlight)return;
        try{host.command(17778,"STOP",1000);}
        catch(Exception e){WakeService.log("停止铃声失败 "+e.getClass().getSimpleName());}
        bellInFlight=false;
    }
    private boolean playBell(int token,String command)throws Exception{
        java.net.Socket socket=new java.net.Socket();
        try{
            socket.connect(new java.net.InetSocketAddress("127.0.0.1",17778),900);
            socket.setSoTimeout(6500);
            synchronized(this){
                if(token!=generation)return true;
                socket.getOutputStream().write((command+"\n").getBytes("US-ASCII"));
                socket.getOutputStream().flush();
                bellInFlight=true;
            }
            String response=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),"US-ASCII")).readLine();
            return "OK".equals(response)||token!=generation;
        }finally{
            synchronized(this){bellInFlight=false;}
            socket.close();
        }
    }
    private void ring(final String id){
        stopBell();
        final int token=++generation;
        final String selected=tone();
        active=id;
        new Thread(new Runnable(){public void run(){
            synchronized(output){
                PowerManager pm=(PowerManager)ctx.getSystemService(Context.POWER_SERVICE);
                PowerManager.WakeLock lock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"DDWake:alarm");
                lock.acquire(135000);
                try{
                    if(token!=generation)return;
                    String request="ACK";
                    try{request=AlarmTones.command(ctx,selected);}
                    catch(Exception e){WakeService.log("铃声缓存不可用，使用经典铃声 "+e.getClass().getSimpleName());}
                    if(token!=generation)return;
                    music.bookmark();
                    if(token!=generation)return;
                    music.beginAlarmWake();
                    // Give the HAL its first frames before the first note. Keep this
                    // listener across all repeats, including the gaps between them.
                    long readyBy=SystemClock.elapsedRealtime()+900;
                    while(token==generation&&music.factoryListening()&&!FactoryPlaybackWake.readyForAlarm()
                            &&SystemClock.elapsedRealtime()<readyBy)Thread.sleep(20);
                    if(token!=generation)return;
                    int volume=music.details().getInt("volume");
                    if(volume<3)host.command(17778,"LEVEL 3",1500);
                    long end=SystemClock.elapsedRealtime()+120000;
                    WakeService.log("本机闹钟开始响铃 "+selected);
                    while(token==generation&&SystemClock.elapsedRealtime()<end){
                        try{
                            if(!playBell(token,request)&&!"ACK".equals(request)){
                                WakeService.log("铃声播放失败，切换经典铃声");request="ACK";
                            }
                        }catch(Exception e){
                            WakeService.log("铃声播放异常 "+e.getClass().getSimpleName());request="ACK";
                        }
                        for(int i=0;i<9&&token==generation;i++)Thread.sleep(100);
                    }
                }catch(Exception e){WakeService.log("闹钟播放异常 "+e.getClass().getSimpleName());}
                finally{
                    music.endAlarmWake();
                    try{host.command(17778,"LEVEL "+music.details().getInt("volume"),1500);}catch(Exception ignored){}
                    synchronized(NativeAlarms.this){if(token==generation)active="";}
                    if(lock.isHeld())lock.release();
                }
            }
        }},"a1-alarm").start();
    }
    private static int numeral(String v){
        if(v==null||v.length()==0)return 0;
        if(v.equals("半"))return 30;
        if(v.equals("一刻"))return 15;
        if(v.equals("三刻"))return 45;
        if(v.matches("[0-9]{1,2}"))return Integer.parseInt(v);
        v=v.replace('两','二').replace("〇","零");
        int n=0;
        int at=v.indexOf('十');
        if(at>=0){
            if(at>1||at+2<v.length())return 99;
            n=(at==0?1:"零一二三四五六七八九".indexOf(v.charAt(0)))*10;
            v=v.substring(at+1);
            if(v.isEmpty())return n;
            if(v.equals("十"))return 99;
        }
        if(v.length()>2)return 99;
        int tail=0;
        for(int i=0;i<v.length();i++){
            int d="零一二三四五六七八九".indexOf(v.charAt(i));
            if(d<0)return 99;
            tail=tail*10+d;
        }
        return n+tail;
    }
    static JSONObject parseVoice(String text)throws Exception{
        return parseVoice(text,System.currentTimeMillis());
    }
    // Use the same wall clock for parsing and computing the next occurrence.
    static JSONObject parseVoice(String text,long now)throws Exception{
        if(text==null||text.length()>160)return null;
        String t=java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC)
            .replaceAll("[\\s，。！、,.!？?]","").replace('：',':')
            .replace("闹铃","闹钟").replace("今晚","今天晚上");
        if(!t.contains("闹钟")&&!t.matches(".*叫(醒)?我(起床)?$"))return null;
        if(t.matches(".*(取消|删除|关闭|别|不要|不用|查询|有没有|几个|几点|修改|改成|调整|推迟|提前).*"))return null;
        String num="[0-9零〇一二两三四五六七八九十]{1,3}";
        Matcher m=Pattern.compile("^(?:叮咚叮咚)?(?:请|帮我|给我|麻烦|定|订|设置|设定|设|添加|加|建|一个|1个|个|闹钟|在|到|为|开)*"+
            "(明天|明早|明晚|每天|工作日|周末|今天)?(凌晨|早上|早晨|上午|中午|下午|晚上|晚)?("+num+")"+
            "(?:点|:|时)(?:钟)?("+num+"|半|一刻|三刻)?(?:分)?(?:的|请|帮我|给我|定|订|设置|设定|设|添加|一个|1个|个|起床|闹钟|叫醒我|叫我|吧|啊|呀)*$").matcher(t);
        if(!m.matches())return null;
        String day=m.group(1),part=m.group(2);
        int hour=numeral(m.group(3)),minute=numeral(m.group(4));
        if(hour>23||minute>59)return null;
        if("明晚".equals(day)||"晚上".equals(part)||"下午".equals(part)||"晚".equals(part)||"中午".equals(part)&&hour<6){
            if(hour<12)hour+=12;
        }else if(hour==12&&"凌晨".equals(part))hour=0;
        Calendar local=Calendar.getInstance();
        local.setTimeInMillis(now);
        int current=local.get(Calendar.HOUR_OF_DAY)*60+local.get(Calendar.MINUTE);
        // Bare 1..11 on a one-off request means the next matching half-day.
        // Leading zero, explicit periods, tomorrow and repeating times stay literal.
        if(part==null&&(day==null||"今天".equals(day))&&hour>=1&&hour<=11
                &&!m.group(3).matches("[0零〇].*")){
            int requested=hour*60+minute;
            if(requested<=current&&current<requested+720)hour+=12;
        }
        int mask="每天".equals(day)?127:"工作日".equals(day)?31:"周末".equals(day)?96:0;
        String time=String.format(Locale.US,"%02d:%02d",hour,minute);
        if("今天".equals(day)&&hour*60+minute<=current)return null;
        return new JSONObject().put("action","save").put("id","").put("label","语音闹钟")
            .put("time",time).put("enabled",true).put("days",mask).put("tomorrow",day!=null&&day.startsWith("明"));
    }
    synchronized NativeBrain.Answer voice(String text)throws Exception{
        long now=System.currentTimeMillis();
        JSONObject req=parseVoice(text,now);
        if(req==null)return null;
        long expected=next(req.getString("time"),req.getInt("days"),now,req.getBoolean("tomorrow")?1:0);
        JSONArray items=store.getJSONArray("items");
        boolean duplicate=false;
        for(int i=0;i<items.length();i++){
            JSONObject a=items.getJSONObject(i);
            if(a.optLong("next")==expected&&a.optInt("days")==req.getInt("days"))duplicate=true;
        }
        if(!duplicate)web(req.put("revision",store.getInt("revision")));
        WakeService.log("本机语音闹钟"+(duplicate?"已存在":"已保存")+" 时间="+req.getString("time"));
        return new NativeBrain.Answer("已设置 "+new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date(expected))+" 闹钟","local-alarm");
    }
    synchronized void close(){dismiss();ctx.unregisterReceiver(clock);}
}
