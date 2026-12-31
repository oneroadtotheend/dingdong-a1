package com.dingdong.wake;
import org.json.*;import java.util.*;
/** Shared observable interaction phases, following the device-state separation used by XiaoZhi. */
public final class NativeRuntime {
 private String phase="starting",error="";private long since=System.currentTimeMillis();private final ArrayDeque<JSONObject> history=new ArrayDeque<JSONObject>();
 public synchronized void phase(String next){if(!next.equals("error"))error="";if(phase.equals(next))return;phase=next;since=System.currentTimeMillis();try{history.addLast(new JSONObject().put("phase",next).put("at",since));while(history.size()>16)history.removeFirst();}catch(Exception ignored){}}
 public synchronized void error(String message){error=message;phase("error");}
 public synchronized JSONObject snapshot(String override)throws Exception{JSONArray h=new JSONArray();for(JSONObject item:history)h.put(new JSONObject(item.toString()));return new JSONObject().put("phase",override.length()>0?override:phase).put("voice_phase",phase).put("since",since).put("last_error",error).put("history",h);}
}
