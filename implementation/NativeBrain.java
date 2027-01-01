package com.dingdong.wake;
import android.content.Context;import org.json.*;import java.io.*;import java.net.*;import java.util.*;import java.util.regex.*;
public final class NativeBrain {
 public static final class Answer {public String text,route;public String query;public boolean artistOnly,localOnly,qqOnly,kugouOnly,nasOnly,neteaseOnly;public String action;Answer(String text,String route){this.text=text;this.route=route;}}
 private final Context context;private final JSONObject config;private final LocalMusicController music;
 public NativeBrain(Context context,JSONObject config,LocalMusicController music){this.context=context;this.config=config;this.music=music;}
 public String configuredModel(){JSONObject l=config.optJSONObject("llm");return l==null?"":l.optString("model");}
 public String configuredBackend(){return config.optString("backendUrl");}
 public String recognize(File file)throws Exception {
  HttpURLConnection connection=NativeHttp.open(config.getString("backendUrl")+"/recognize");
  try{connection.setReadTimeout(45000);connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setFixedLengthStreamingMode((int)file.length());connection.setRequestProperty("Authorization","Bearer "+config.getString("deviceToken"));connection.setRequestProperty("Content-Type","application/octet-stream");
   FileInputStream in=new FileInputStream(file);OutputStream out=connection.getOutputStream();byte[] b=new byte[8192];int count;try{while((count=in.read(b))!=-1)out.write(b,0,count);}finally{in.close();out.close();}
   if(connection.getResponseCode()!=200)throw new IOException("ASR HTTP "+connection.getResponseCode());InputStream response=connection.getInputStream();try{return new JSONObject(new String(NativeHttp.read(response,32768),"UTF-8")).optString("text");}finally{response.close();}
  }finally{connection.disconnect();}
 }
 public File synthesize(String text)throws Exception {
  JSONObject request=new JSONObject().put("text",text);byte[] bytes=request.toString().getBytes("UTF-8");HttpURLConnection connection=NativeHttp.open(config.getString("backendUrl")+"/synthesize");File pending=new File(context.getFilesDir(),"native-reply.pending"),target=new File(context.getFilesDir(),"native-reply48.pcm");boolean success=false;
  try{connection.setReadTimeout(45000);connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setFixedLengthStreamingMode(bytes.length);connection.setRequestProperty("Content-Type","application/json");connection.setRequestProperty("Authorization","Bearer "+config.getString("deviceToken"));OutputStream out=connection.getOutputStream();try{out.write(bytes);}finally{out.close();}
   if(connection.getResponseCode()!=200)throw new IOException("TTS HTTP "+connection.getResponseCode());InputStream in=connection.getInputStream();FileOutputStream sink=new FileOutputStream(pending);int count,total=0;byte[] block=new byte[16384];try{while((count=in.read(block))!=-1){total+=count;if(total>5760000)throw new IOException("TTS exceeds 30 seconds");sink.write(block,0,count);}}finally{in.close();sink.close();}
   if(total==0||total%4!=0)throw new IOException("invalid TTS PCM");if(target.exists())target.delete();if(!pending.renameTo(target))throw new IOException("cannot publish reply");success=true;return target;
  }finally{connection.disconnect();if(!success)pending.delete();}
 }
 private static String normalize(String text){return text.replaceAll("[\\s，。！？、,.!?《》]","").replaceFirst("^(叮咚叮咚|你好小智|小智小智|小智同学)","");}
 // Match the complete utterance. A song title, a question or a negation
 // containing the same words must not change the hardware level.
 private static final String VOLUME_SUBJECT="(?:(?:你|音箱|音响|音乐|歌曲|播放器|媒体|这首歌|播放的)的?)?(?:音量|声音|声量)";
 private static final String VOLUME_AMOUNT="(?:点儿?|一点儿?|一些|一下|一格|一档|点点|一点点)";
 private static final String VOLUME_VERB="(?:调大|调小|调高|调低|提高|降低|增大|减小|增加|减低|减少|放大|放小|开大|开小|加大|关小|升高|提升|减弱|增强|加|减)";
 private static final Pattern VOLUME_COMMAND=Pattern.compile(
  "^(?:把|将)?(?:再|稍微|稍稍)?(?:"+
  VOLUME_SUBJECT+"(?:给我|帮我|能不能|可不可以)?(?:再|稍微|稍稍)?(?:调节|调得|调|放|开|弄|变|拉|往)?(?:再)?("+VOLUME_VERB+"|大|小|高|低|响|轻|强|弱|上|下)"+
  "|("+VOLUME_VERB+")"+VOLUME_AMOUNT+"?"+VOLUME_SUBJECT+
  "|(大声|小声|响|轻|大|小|"+VOLUME_VERB+")(?=一|点))"+VOLUME_AMOUNT+"?(?:吧|啊|呀|好吗|好么|可以吗|谢谢)?$");
 private static Answer volumeAnswer(String text){
  Matcher m=VOLUME_COMMAND.matcher(text);
  if(!m.matches())return null;
  String direction=m.group(1)!=null?m.group(1):m.group(2)!=null?m.group(2):m.group(3);
  boolean up=direction.matches(".*(?:大|高|响|强|上|加|升)声?");
  Answer a=new Answer("调整音量","local-volume");
  a.action=up?"VOLUME_UP":"VOLUME_DOWN";
  return a;
 }
 // Only explicit generic requests have an artist slot. A named song can
 // contain 的 anywhere, and a title inside 《》 always stays a title.
 private static final Pattern ARTIST_REQUEST=Pattern.compile(
   "^(.{1,48}?)的(?:一首|几首|一两首|一些|所有|热门|经典|代表)?(?:歌曲|歌|音乐|作品|曲子|乐曲)"+
   "(?:给我听听|给我听|听听|来听听|来听|听一下|一下|吧|好吗|可以吗|谢谢|啊|呀|哦|呢)*$");
 public Answer musicAnswer(String recognized)throws Exception {
  String text=normalize(recognized);for(int i=0;i<4;i++){String next=text.replaceFirst("^(你能不能|能不能|可不可以|请你?|麻烦你?|可以|能否|帮我|给我|为我)","");if(next.equals(text))break;text=next;}
  if(text.length()==0)return new Answer("没有听清，请再说一次。","empty");
  Answer volume=volumeAnswer(text);if(volume!=null)return volume;
  Map<String,String> controls=new HashMap<String,String>();controls.put("暂停","PAUSE");controls.put("暂停播放","PAUSE");controls.put("停止","STOP");controls.put("停止播放","STOP");controls.put("停止音乐","STOP");controls.put("继续播放","RESUME");controls.put("继续","RESUME");controls.put("下一首","NEXT");controls.put("换一首","NEXT");controls.put("上一首","PREVIOUS");
  String action=controls.get(text);
  // Match the whole utterance. Named songs and unrelated dialogue must still reach their routes.
  if(action==null&&!text.matches("接着|恢复")&&text.matches("(?:继续|接着|恢复)(?:给我|帮我)?(?:播放|放|听|播)?(?:一下)?(?:刚才|刚刚|之前|上一首|上次|刚才播放|刚刚播放|上次播放)?的?(?:那首|这首|那一首|这一首|那段|这段)?(?:歌曲|歌|音乐|曲子)?(?:吧|好吗|好么)?"))
   action="RESUME";
  if(action==null&&text.matches("(?:把|将)?(?:刚才|刚刚|之前)(?:播放|听|放)?的?(?:那首|那一首|这首)?(?:歌曲|歌|音乐|曲子)(?:接着|继续|恢复)(?:播放|放|播|听)(?:吧)?"))
   action="RESUME";
  if(action==null&&text.matches("(?:播放|放|听)(?:刚才|刚刚|之前)(?:播放|听|放)?的?(?:那首|那一首|这首)?(?:歌曲|歌|音乐|曲子)(?:吧)?"))
   action="RESUME";
  if(action==null&&text.matches("暂停(?:播放)?(?:歌曲|歌|音乐)(?:吧)?"))action="PAUSE";
  if(action!=null){Answer a=new Answer("已收到音乐控制指令。","local-music-control");a.action=action;return a;}
  String plain=text.replaceFirst("^(?:用|通过|在)?网易云(?:音乐)?(?:里|上)?(?:帮我|给我)?","");
  boolean netease=!plain.equals(text);
  if(netease)text=plain;
  plain=text.replaceFirst("(?i)^(?:用|通过|在)?QQ音乐(?:里|上)?(?:帮我|给我)?","");
  boolean qq=!plain.equals(text);
  if(qq)text=plain;
  plain=text.replaceFirst("^(?:用|通过|在)?酷狗(?:音乐)?(?:里|上)?(?:帮我|给我)?","");
  boolean kugou=!plain.equals(text);
  if(kugou)text=plain;
  plain=text.replaceFirst("(?i)^(?:用|通过|在)?(?:本地)?NAS(?:音乐库)?(?:里|上)?(?:帮我|给我)?","");
  boolean nas=!plain.equals(text);
  if(nas)text=plain;
  Matcher match=Pattern.compile("^(?:随便|随机)?(?:播放|我想听|我要听|来|听|放)(?:一下|一首|几首|首|个|点|一些)?((?:本地)?(?i:NAS)(?:里|上)?|本地|本机|(?i:QQ音乐)(?:里|上)?|酷狗(?:音乐)?(?:里|上)?|网易云(?:音乐)?(?:里|上)?)?(?:的)?(.{1,100})$").matcher(text);
  if(match.matches()){
   String q=match.group(2).replaceFirst("(吧|好吗|好么)$","");
   boolean any=Arrays.asList("歌","歌曲","音乐","首歌","一首歌","歌听听","音乐听听","歌来听听","歌曲听听","音乐来听听").contains(q);
   if(!any)any=q.matches("(?:随机|随便|几首|一首|点|一下|一段|一些|个)*(?:歌曲|歌|音乐|乐曲)(?:给我听听|给我听|听听|来听听|来听|一下|给我|吧|可以吗|好不好|谢谢|啊|呀|哦|呢)*");
   Matcher artist=ARTIST_REQUEST.matcher(q);
   boolean artistOnly=!any&&recognized.indexOf('《')<0&&artist.matches();
   if(artistOnly)q=artist.group(1);
   if(!nas&&!qq&&!kugou&&!netease&&!any&&!artistOnly&&(text.startsWith("听")||text.startsWith("来")||text.startsWith("放"))&&!text.startsWith("听一首")&&!text.startsWith("来一首")&&!text.startsWith("放一首")&&!text.startsWith("放首")&&match.group(1)==null)return null;
   Answer a=new Answer(any?"正在选择歌曲。":"正在查找歌曲。","local-music");
   a.artistOnly=artistOnly;
   a.query=any?"":q;a.localOnly="本地".equals(match.group(1))||"本机".equals(match.group(1));a.nasOnly=nas||match.group(1)!=null&&match.group(1).toUpperCase(Locale.ROOT).contains("NAS");a.qqOnly=qq||match.group(1)!=null&&match.group(1).toUpperCase(Locale.ROOT).startsWith("QQ");
   a.neteaseOnly=netease||match.group(1)!=null&&match.group(1).startsWith("网易云");
   a.kugouOnly=kugou||match.group(1)!=null&&match.group(1).startsWith("酷狗");
   return a;
  }
  return null;
 }
 public Answer answer(String recognized)throws Exception {
  Answer local=musicAnswer(recognized);if(local!=null)return local;String text=normalize(recognized);
  Calendar now=Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
  if(text.contains("星期几")||text.contains("周几")||text.contains("礼拜几"))return new Answer("今天是星期"+"日一二三四五六".charAt(now.get(Calendar.DAY_OF_WEEK)-1)+"。","local-rule");
  if(text.contains("几点")||text.contains("现在时间"))return new Answer("现在是"+now.get(Calendar.HOUR_OF_DAY)+"点"+now.get(Calendar.MINUTE)+"分。","local-rule");
  if(text.contains("几号")||text.contains("今天日期"))return new Answer("今天是"+now.get(Calendar.YEAR)+"年"+(now.get(Calendar.MONTH)+1)+"月"+now.get(Calendar.DAY_OF_MONTH)+"日。","local-rule");
  JSONObject llm=config.optJSONObject("llm");if(llm==null||!llm.optBoolean("enabled"))return new Answer("大模型尚未启用。","llm-disabled");
  try{
   JSONArray messages=new JSONArray().put(new JSONObject().put("role","system").put("content","你是中文智能音箱。请自然简洁地回答，最多三句且不超过120个汉字，不使用Markdown。音箱已经支持点歌；遇到点歌请求请提示用户说播放加歌名。" )).put(new JSONObject().put("role","user").put("content",recognized));
   JSONObject request=new JSONObject().put("model",llm.getString("model")).put("stream",false).put("max_tokens",384).put("messages",messages);
   String base=llm.getString("base_url");if(!base.startsWith("https://"))throw new IOException("LLM requires HTTPS");
   JSONObject response=NativeHttp.json(base+"/chat/completions",request,llm.getString("api_key"));String reply=response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").replaceAll("(?s)<think>.*?</think>","").trim();
   if(reply.length()==0||reply.length()>240)return new Answer("回答较长，请换一个简短的问题。","cloud-reply-budget");return new Answer(reply,"device-cloud-llm");
  }catch(Exception unavailable){return new Answer("对话服务暂时不可用，请稍后再试。","cloud-unavailable");}
 }
}
