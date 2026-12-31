package com.dingdong.wake;
import org.json.*;import java.io.*;import java.net.*;import java.util.*;
public final class NativeNetease {
 public static final class Track {
  public final String id,title,artist,local,source;
  public Track(String id,String title,String artist,String local){this(id,title,artist,local,local.length()==0?"netease":local.startsWith("http")?"cast":"local-library");}
  public Track(String id,String title,String artist,String local,String source){this.id=id;this.title=title;this.artist=artist;this.local=local;this.source=source;}
  public JSONObject json()throws JSONException{return new JSONObject().put("id",id).put("title",title).put("artist",artist).put("local",local).put("source",source);}
  public static Track parse(JSONObject o){return new Track(o.optString("id"),o.optString("title","歌曲"),o.optString("artist"),o.optString("local"),o.optString("source",o.optString("local").length()==0?"netease":o.optString("local").startsWith("http")?"cast":"local-library"));}
 }
 private final String base,cookie;
 String gateway(){return base;}
 String loginCookie(){return cookie;}
 public NativeNetease(JSONObject config){base=config.optString("neteaseBase");cookie=config.optString("neteaseCookie");}
 private static String encoded(String s)throws Exception{return URLEncoder.encode(s,"UTF-8");}
 public List<Track> search(final String query)throws Exception {
  LinkedHashMap<String,JSONObject> found=new LinkedHashMap<String,JSONObject>();
  String[] tokens=query.replace('的',' ').trim().split("\\s+");LinkedHashSet<String> queries=new LinkedHashSet<String>();queries.add(query.replace('的',' '));
  for(String token:tokens)if(token.length()>0)queries.add(token);
  for(String q:queries){JSONObject body=NativeHttp.json(base+"/search?keywords="+encoded(q)+"&limit=20&offset=0",null,null,2200,5000);JSONObject result=body.optJSONObject("result");JSONArray songs=result==null?null:result.optJSONArray("songs");
   if(songs!=null)for(int i=0;i<songs.length();i++){JSONObject song=songs.getJSONObject(i);String id=String.valueOf(song.getLong("id"));if(!found.containsKey(id))found.put(id,song);}}
  List<JSONObject> songs=new ArrayList<JSONObject>(found.values());
  Collections.sort(songs,new Comparator<JSONObject>(){public int compare(JSONObject a,JSONObject b){return score(b,query)-score(a,query);}});
  List<Track> result=new ArrayList<Track>();
  for(JSONObject song:songs){String artist=artists(song);result.add(new Track(String.valueOf(song.getLong("id")),song.optString("name"),artist,""));if(result.size()>=10)break;}
  return result;
 }
 private static String artists(JSONObject song){JSONArray a=song.optJSONArray("artists");if(a==null)a=song.optJSONArray("ar");StringBuilder out=new StringBuilder();if(a!=null)for(int i=0;i<a.length();i++){if(out.length()>0)out.append('、');out.append(a.optJSONObject(i).optString("name"));}return out.toString();}
 private static int score(JSONObject song,String query){String title=song.optString("name"),artist=artists(song);int value=0;for(String token:query.replace('的',' ').split("\\s+")){if(token.length()==0)continue;if(artist.contains(token))value+=60;if(title.equals(token))value+=100;else if(title.contains(token))value+=40;}return value;}
 public String authorizedUrl(Track track)throws Exception {
  if(!track.id.matches("[0-9]{1,20}"))throw new IOException("invalid member track");
  if(cookie.length()==0)throw new IOException("member login missing");
  JSONObject request=new JSONObject().put("id",track.id).put("level","exhigh").put("cookie",cookie);
  JSONObject response=NativeHttp.json(base+"/song/url/v1",request,null,2200,5000);JSONArray data=response.optJSONArray("data");JSONObject audio=data==null||data.length()==0?null:data.optJSONObject(0);
  if(audio==null||audio.isNull("url")||audio.optString("url").length()==0||(!audio.isNull("freeTrialInfo")&&audio.has("freeTrialInfo")))throw new IOException("member full-play permission unavailable");
  String url=audio.getString("url");if(!url.startsWith("http://")&&!url.startsWith("https://"))throw new IOException("invalid member stream");return url;
 }
}
