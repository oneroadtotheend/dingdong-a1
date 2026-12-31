package com.dingdong.wake;
import android.content.Context;import android.net.wifi.WifiManager;import java.io.*;import java.net.*;import java.util.*;import java.util.concurrent.*;import javax.xml.parsers.*;import org.w3c.dom.*;
/** LAN control endpoint. Media can be a local file or a public stream supplied by a LAN controller. */
public final class NativeDlna {
 private static final String[] SERVICES={"AVTransport","RenderingControl","ConnectionManager"};
 private final String UDN;
 private final Context context;private final LocalMusicController music;private final LocalMusicController.Host host;
 private final ExecutorService pool=Executors.newFixedThreadPool(3);private volatile boolean closed;private ServerSocket http;private MulticastSocket ssdp;private WifiManager.MulticastLock lock;
 private String uri="",metadata="",owner="";private boolean muted;private int savedVolume;
 private final Map<String,Sub> subs=new HashMap<String,Sub>();
 static final class Sub {String sid,service,peer,url,last="";long expires,seq;}
 public NativeDlna(Context c,LocalMusicController m,LocalMusicController.Host h)throws Exception{
  context=c;music=m;host=h;
  android.content.SharedPreferences identity=c.getSharedPreferences("a1-dlna",Context.MODE_PRIVATE);
  String saved=identity.getString("udn",null);
  if(saved==null){saved="uuid:"+java.util.UUID.randomUUID();identity.edit().putString("udn",saved).apply();}
  UDN=saved;
  http=new ServerSocket(17884,8);WifiManager wifi=(WifiManager)c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);lock=wifi.createMulticastLock("a1-dlna");lock.setReferenceCounted(false);lock.acquire();
  new Thread(new Runnable(){public void run(){while(!closed)try{final Socket socket=http.accept();pool.execute(new Runnable(){public void run(){serve(socket);}});}catch(Exception e){if(!closed)host.log("本机投送连接失败");}}},"a1-dlna-http").start();
  new Thread(new Runnable(){public void run(){while(!closed){discovery();if(ssdp!=null)ssdp.close();if(!closed)try{Thread.sleep(5000);}catch(InterruptedException ignored){}}}},"a1-dlna-ssdp").start();
  new Thread(new Runnable(){public void run(){while(!closed){events();try{Thread.sleep(1000);}catch(InterruptedException ignored){}}}},"a1-dlna-events").start();host.log("本机DLNA已启动 17884");
 }
 static boolean allowed(String ip){return ip!=null&&ip.matches("192\\.168\\.1\\.(?:[0-9]{1,3})")&&Integer.parseInt(ip.substring(ip.lastIndexOf('.')+1))>0&&Integer.parseInt(ip.substring(ip.lastIndexOf('.')+1))<255;}
 static boolean allowedUrl(String raw){try{URI u=new URI(raw);return "http".equals(u.getScheme())&&allowed(u.getHost())&&u.getRawUserInfo()==null&&u.getRawFragment()==null&&(u.getPort()==-1||u.getPort()>0&&u.getPort()<=65535)&&!raw.matches("(?s).*[\\r\\n\\x00].*");}catch(Exception e){return false;}}
 private static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
 private static boolean service(String s){return Arrays.asList(SERVICES).contains(s);}
 private static String ns(String s){return "urn:schemas-upnp-org:service:"+s+":1";}
 private String address()throws Exception{Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();while(all.hasMoreElements()){Enumeration<InetAddress> ips=all.nextElement().getInetAddresses();while(ips.hasMoreElements()){String ip=ips.nextElement().getHostAddress();if(allowed(ip))return ip;}}throw new IOException("WiFi unavailable");}
 private String description(){String list="";for(String s:SERVICES)list+="<service><serviceType>"+ns(s)+"</serviceType><serviceId>urn:upnp-org:serviceId:"+s+"</serviceId><SCPDURL>/"+s+".xml</SCPDURL><controlURL>/control/"+s+"</controlURL><eventSubURL>/event/"+s+"</eventSubURL></service>";return "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>DingDong A1 Local</friendlyName><manufacturer>DingDong Local</manufacturer><modelName>A1 Native</modelName><UDN>"+UDN+"</UDN><serviceList>"+list+"</serviceList></device></root>";}
 private static String line(InputStream in)throws Exception{ByteArrayOutputStream out=new ByteArrayOutputStream();int b;while((b=in.read())!=-1){if(b==10)break;if(b!=13)out.write(b);if(out.size()>8192)throw new IOException("header budget");}return b==-1&&out.size()==0?null:out.toString("UTF-8");}
 private static void reply(Socket s,int code,String body,String extra)throws Exception{byte[] b=body.getBytes("UTF-8");OutputStream out=s.getOutputStream();out.write(("HTTP/1.1 "+code+" "+(code==200?"OK":"Error")+"\r\nContent-Type: text/xml; charset=utf-8\r\nContent-Length: "+b.length+"\r\nConnection: close\r\n"+extra+"\r\n").getBytes("US-ASCII"));out.write(b);out.flush();}
 private void serve(Socket socket){String phase="HTTP";try{socket.setSoTimeout(5000);String peer=socket.getInetAddress().getHostAddress();if(!allowed(peer)){reply(socket,403,"","");return;}InputStream in=socket.getInputStream();String first=line(in);if(first==null)return;String[] start=first.split(" ");if(start.length!=3)throw new IOException();String method=start[0],path=start[1];Map<String,String> headers=new HashMap<String,String>();String l;int budget=0;while((l=line(in))!=null&&l.length()>0){budget+=l.length();if(budget>16384)throw new IOException();int p=l.indexOf(':');if(p<1)throw new IOException();String k=l.substring(0,p).toLowerCase(Locale.US);if(headers.containsKey(k))throw new IOException();headers.put(k,l.substring(p+1).trim());}
  if("GET".equals(method)){if(path.equals("/description.xml")||path.equals("/device.xml")){reply(socket,200,description(),"");return;}for(String s:SERVICES)if(path.equals("/"+s+".xml")){InputStream asset=context.getAssets().open("dlna-"+s+".xml");try{reply(socket,200,new String(NativeHttp.read(asset,65536),"UTF-8"),"");}finally{asset.close();}return;}reply(socket,404,"","");return;}
  String s=path.substring(path.lastIndexOf('/')+1);if(("SUBSCRIBE".equals(method)||"UNSUBSCRIBE".equals(method))&&path.equals("/event/"+s)&&service(s)){subscribe(socket,method,s,peer,headers);return;}
  if(!"POST".equals(method)||!path.equals("/control/"+s)||!service(s)){reply(socket,404,"","");return;}
  phase="SOAP";
  if("100-continue".equalsIgnoreCase(headers.get("expect"))){
   socket.getOutputStream().write("HTTP/1.1 100 Continue\r\n\r\n".getBytes("US-ASCII"));
   socket.getOutputStream().flush();
  }
  DlnaRequest message=new DlnaRequest(in,headers,ns(s));
  String name=message.action;
  phase=Arrays.asList("SetAVTransportURI","Play","Stop","Pause","SetVolume","Seek","SetNextAVTransportURI").contains(name)?name:"其他动作";
  String answer=invoke(s,name,message.args,peer);
  reply(socket,200,envelope("<u:"+name+"Response xmlns:u=\""+ns(s)+"\">"+answer+"</u:"+name+"Response>"),"");
 }catch(Exception e){host.log("DLNA 请求失败 "+phase+" "+e.getClass().getSimpleName());try{reply(socket,500,envelope("<s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>402</errorCode><errorDescription>Invalid or unsupported request</errorDescription></UPnPError></detail></s:Fault>"),"");}catch(Exception ignored){}}finally{try{socket.close();}catch(Exception ignored){}}}
 private static String envelope(String s){return "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>"+s+"</s:Body></s:Envelope>";}
 private static String fields(String... values){String s="";for(int i=0;i<values.length;i+=2)s+="<"+values[i]+">"+esc(values[i+1])+"</"+values[i]+">";return s;}
 private String clock(long ms){long t=ms/1000;return String.format(Locale.US,"%02d:%02d:%02d",t/3600,(t/60)%60,t%60);}
 private synchronized String invoke(String s,String a,Map<String,String> p,String peer)throws Exception{
  if(p.containsKey("InstanceID")&&!"0".equals(p.get("InstanceID")))throw new IOException();if(p.containsKey("Channel")&&!"Master".equals(p.get("Channel")))throw new IOException();
  if(s.equals("AVTransport")){
   if(a.equals("SetAVTransportURI")){
    String value=DlnaRequest.normalize(p.get("CurrentURI"));
    host.log("DLNA 接收地址 "+DlnaRequest.kind(value));
    if(!DlnaRequest.media(value)){
     if(peer.equals(owner)){uri="";metadata="";owner="";}
     throw new IOException();
    }
    if(!value.equals(uri))music.stopCast(uri);
    uri=value;owner=peer;metadata=p.containsKey("CurrentURIMetaData")?p.get("CurrentURIMetaData"):"";
    return "";
   }
   boolean mine=peer.equals(owner);
   if(a.equals("Play")){
    String speed=p.get("Speed");
    if(!mine||uri.isEmpty()||(speed!=null&&!speed.isEmpty()&&!"1".equals(speed)&&!"1.0".equals(speed)))throw new IOException();
    host.log("DLNA Play "+DlnaRequest.kind(uri));
    music.playCast(uri);return "";
   }
   if(a.equals("Pause")||a.equals("Stop")){
    if(mine)music.castAction(uri,a.equals("Pause")?"PAUSE":"STOP");
    host.log("DLNA "+a);return "";
   }
   String visible=mine?uri:"",meta=mine?metadata:"";
   if(a.equals("GetTransportInfo"))return fields("CurrentTransportState",music.transportState(),"CurrentTransportStatus","error".equals(music.details().optString("state"))?"ERROR_OCCURRED":"OK","CurrentSpeed","1");
   org.json.JSONObject detail=music.details();boolean casting="cast".equals(detail.optString("source"));
   String duration=clock(casting?detail.optLong("duration_ms"):0),position=clock(casting?detail.optLong("position_ms"):0);
   if(a.equals("GetPositionInfo"))return fields("Track",uri.length()>0?"1":"0","TrackDuration",duration,"TrackMetaData",meta,"TrackURI",visible,"RelTime",position,"AbsTime",position,"RelCount","0","AbsCount","0");
   if(a.equals("GetMediaInfo"))return fields("NrTracks",uri.length()>0?"1":"0","MediaDuration",duration,"CurrentURI",visible,"CurrentURIMetaData",meta,"NextURI","","NextURIMetaData","","PlayMedium","NETWORK","RecordMedium","NOT_IMPLEMENTED","WriteStatus","NOT_IMPLEMENTED");
   if(a.equals("GetDeviceCapabilities"))return fields("PlayMedia","NETWORK","RecMedia","NOT_IMPLEMENTED","RecQualityModes","NOT_IMPLEMENTED");if(a.equals("GetTransportSettings"))return fields("PlayMode","NORMAL","RecQualityMode","NOT_IMPLEMENTED");if(a.equals("GetCurrentTransportActions"))return fields("Actions","Play,Pause,Stop");
  }
  if(s.equals("RenderingControl")){
   if(a.equals("GetVolume"))return fields("CurrentVolume",String.valueOf(muted?savedVolume:music.volumePercent()));if(a.equals("GetMute"))return fields("CurrentMute",muted?"1":"0");
   if(a.equals("SetVolume")){int value=Integer.parseInt(p.get("DesiredVolume"));if(value<0||value>100)throw new IOException();if(muted)savedVolume=Math.min(52,value);else music.volumePercent(value);return "";}
   if(a.equals("SetMute")){String value=p.get("DesiredMute");if(!Arrays.asList("0","1","false","true").contains(value))throw new IOException();boolean next=value.equals("1")||value.equals("true");if(next!=muted){if(next){savedVolume=music.volumePercent();music.volumePercent(0);}else music.volumePercent(savedVolume);muted=next;}return "";}
  }
  if(s.equals("ConnectionManager")){if(a.equals("GetProtocolInfo"))return fields("Source","","Sink","http-get:*:audio/mpeg:*,http-get:*:audio/flac:*,http-get:*:audio/x-flac:*,http-get:*:audio/wav:*,http-get:*:audio/mp3:*,http-get:*:audio/aac:*,http-get:*:audio/mp4:*,http-get:*:audio/x-m4a:*,http-get:*:audio/vnd.dlna.adts:*");if(a.equals("GetCurrentConnectionIDs"))return fields("ConnectionIDs","0");if(a.equals("GetCurrentConnectionInfo"))return fields("RcsID","0","AVTransportID","0","ProtocolInfo","http-get:*:audio/mpeg:*","PeerConnectionManager","","PeerConnectionID","-1","Direction","Input","Status","OK");}throw new IOException("unsupported action");
 }
 private void subscribe(Socket socket,String method,String service,String peer,Map<String,String> h)throws Exception{String sid=h.get("sid");synchronized(subs){Sub sub=subs.get(sid);if(method.equals("UNSUBSCRIBE")){if(sub==null||!sub.peer.equals(peer)||!sub.service.equals(service)||h.containsKey("callback")||h.containsKey("nt")){reply(socket,412,"","");return;}subs.remove(sid);reply(socket,200,"","");return;}
  if(sid!=null){if(sub==null||sub.expires<System.currentTimeMillis()||!sub.peer.equals(peer)||!sub.service.equals(service)||h.containsKey("callback")||h.containsKey("nt")){reply(socket,412,"","");return;}}
  else{String cb=h.get("callback");if(cb==null||!cb.startsWith("<")||!cb.endsWith(">")||cb.indexOf('>',1)!=cb.length()-1||!"upnp:event".equalsIgnoreCase(h.get("nt"))||subs.size()>=16){reply(socket,412,"","");return;}String url=cb.substring(1,cb.length()-1);if(!allowedUrl(url)||!new URI(url).getHost().equals(peer)){reply(socket,412,"","");return;}sub=new Sub();sub.sid="uuid:"+UUID.randomUUID();sub.peer=peer;sub.service=service;sub.url=url;subs.put(sub.sid,sub);sid=sub.sid;}
  sub.expires=System.currentTimeMillis()+300000;reply(socket,200,"","SID: "+sid+"\r\nTIMEOUT: Second-300\r\n");}}
 private void events(){List<Sub> list; synchronized(subs){Iterator<Sub> i=subs.values().iterator();while(i.hasNext())if(i.next().expires<System.currentTimeMillis())i.remove();list=new ArrayList<Sub>(subs.values());}for(Sub sub:list)try{String state;if(sub.service.equals("AVTransport"))state="<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/AVT/\"><InstanceID val=\"0\"><TransportState val=\""+music.transportState()+"\"/></InstanceID></Event>";else if(sub.service.equals("RenderingControl"))state="<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/RCS/\"><InstanceID val=\"0\"><Volume channel=\"Master\" val=\""+music.volumePercent()+"\"/><Mute channel=\"Master\" val=\""+(muted?1:0)+"\"/></InstanceID></Event>";else state="connection";if(state.equals(sub.last))continue;String prop=sub.service.equals("ConnectionManager")?"<e:property><CurrentConnectionIDs>0</CurrentConnectionIDs></e:property>":"<e:property><LastChange>"+esc(state)+"</LastChange></e:property>";byte[] payload=("<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">"+prop+"</e:propertyset>").getBytes("UTF-8");URI u=new URI(sub.url);Socket socket=new Socket();try{socket.connect(new InetSocketAddress(u.getHost(),u.getPort()<0?80:u.getPort()),1000);socket.setSoTimeout(1000);String path=u.getRawPath();if(path==null||path.length()==0)path="/";if(u.getRawQuery()!=null)path+="?"+u.getRawQuery();OutputStream out=socket.getOutputStream();out.write(("NOTIFY "+path+" HTTP/1.1\r\nHOST: "+u.getRawAuthority()+"\r\nContent-Type: text/xml; charset=utf-8\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\nSID: "+sub.sid+"\r\nSEQ: "+sub.seq+"\r\nContent-Length: "+payload.length+"\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));out.write(payload);out.flush();String response=line(socket.getInputStream());if(response!=null&&response.contains(" 200 ")){sub.last=state;sub.seq++;}}finally{socket.close();}}catch(Exception ignored){}}
 private List<String> targets(){List<String> result=new ArrayList<String>(Arrays.asList("upnp:rootdevice",UDN,"urn:schemas-upnp-org:device:MediaRenderer:1"));for(String s:SERVICES)result.add(ns(s));return result;}
 private void discovery(){try{ssdp=new MulticastSocket(null);ssdp.setReuseAddress(true);ssdp.bind(new InetSocketAddress(1900));ssdp.setTimeToLive(2);ssdp.setSoTimeout(1000);InetAddress group=InetAddress.getByName("239.255.255.250");ssdp.setInterface(InetAddress.getByName(address()));ssdp.joinGroup(group);long last=0;while(!closed){String location="http://"+address()+":17884/description.xml";if(System.currentTimeMillis()-last>30000){for(String target:targets()){String data="NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nCACHE-CONTROL: max-age=120\r\nLOCATION: "+location+"\r\nNT: "+target+"\r\nNTS: ssdp:alive\r\nUSN: "+UDN+(target.equals(UDN)?"":"::"+target)+"\r\n\r\n";byte[] bytes=data.getBytes("US-ASCII");ssdp.send(new DatagramPacket(bytes,bytes.length,group,1900));}last=System.currentTimeMillis();}try{byte[] bytes=new byte[8192];DatagramPacket p=new DatagramPacket(bytes,bytes.length);ssdp.receive(p);String data=new String(bytes,0,p.getLength(),"US-ASCII");if(!allowed(p.getAddress().getHostAddress())||!data.startsWith("M-SEARCH "))continue;String st="";for(String line:data.split("\r\n"))if(line.toUpperCase(Locale.US).startsWith("ST:"))st=line.substring(3).trim();for(String target:targets())if(st.equals("ssdp:all")||st.equals(target)){String answer="HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=120\r\nEXT:\r\nLOCATION: "+location+"\r\nSERVER: Android/4.4 UPnP/1.0 DingDong/2.5\r\nST: "+target+"\r\nUSN: "+UDN+(target.equals(UDN)?"":"::"+target)+"\r\n\r\n";byte[] response=answer.getBytes("US-ASCII");ssdp.send(new DatagramPacket(response,response.length,p.getAddress(),p.getPort()));}}catch(SocketTimeoutException ignored){}}}catch(Exception e){if(!closed)host.log("本机DLNA发现暂不可用 "+e.getClass().getSimpleName());}}
 public void close(){closed=true;try{http.close();}catch(Exception ignored){}if(ssdp!=null)ssdp.close();if(lock!=null&&lock.isHeld())lock.release();pool.shutdownNow();}
}
