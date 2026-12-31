package com.dingdong.wake;
import java.io.*;import java.net.*;import java.security.*;import java.util.*;import javax.net.ssl.*;import android.util.Base64;
/** Bounded RFC6455 client. No extensions, redirects, or certificate exceptions. */
final class NativeXiaozhiSocket implements Closeable {
 static final class Message {final boolean binary;final byte[] data;Message(boolean binary,byte[] data){this.binary=binary;this.data=data;}}
 private final Socket socket;private final InputStream in;private final OutputStream out;private final SecureRandom random=new SecureRandom();
 NativeXiaozhiSocket(String address,Map<String,String> headers)throws Exception {
  URI uri=new URI(address);String scheme=uri.getScheme(),host=uri.getHost();boolean tls="wss".equals(scheme);
  if(host==null||uri.getUserInfo()!=null||uri.getFragment()!=null||(!tls&&!("ws".equals(scheme)&&NativeSettings.local(host))))throw new IOException("invalid websocket URL");
  int port=uri.getPort()<0?(tls?443:80):uri.getPort();Socket raw=NativeXiaozhiNetwork.connect(host,port);raw.setSoTimeout(15000);Socket selected=raw;
  try{
   if(tls){SSLSocket ssl=NativeXiaozhiNetwork.tls(raw,host,port);selected=ssl;}
   socket=selected;in=socket.getInputStream();out=socket.getOutputStream();byte[] nonce=new byte[16];random.nextBytes(nonce);String key=Base64.encodeToString(nonce,Base64.NO_WRAP);
   String path=uri.getRawPath();if(path==null||path.length()==0)path="/";if(uri.getRawQuery()!=null)path+="?"+uri.getRawQuery();
   StringBuilder request=new StringBuilder("GET "+path+" HTTP/1.1\r\nHost: "+host+((tls&&port==443)||(!tls&&port==80)?"":":"+port)+"\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "+key+"\r\n");
   for(Map.Entry<String,String> h:headers.entrySet()){if(h.getValue().indexOf('\r')>=0||h.getValue().indexOf('\n')>=0)throw new IOException("invalid header");request.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");}
   out.write(request.append("\r\n").toString().getBytes("UTF-8"));out.flush();String first=line();if(!first.startsWith("HTTP/1.1 101 "))throw new IOException("websocket upgrade refused");Map<String,String> reply=new HashMap<String,String>();String next;int count=first.length();
   while(!(next=line()).isEmpty()){count+=next.length();if(count>16384)throw new IOException("upgrade headers too large");int split=next.indexOf(':');if(split<1)throw new IOException("invalid upgrade header");String name=next.substring(0,split).toLowerCase(Locale.US);if(reply.put(name,next.substring(split+1).trim())!=null)throw new IOException("duplicate upgrade header");}
   String expected=Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest((key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("US-ASCII")),Base64.NO_WRAP);
   if(!expected.equals(reply.get("sec-websocket-accept"))||!"websocket".equalsIgnoreCase(reply.get("upgrade"))||reply.get("connection")==null||!reply.get("connection").toLowerCase(Locale.US).contains("upgrade")||reply.containsKey("sec-websocket-extensions"))throw new IOException("invalid websocket upgrade");
  }catch(Exception e){try{selected.close();}catch(Exception ignored){}throw e;}
 }
 void timeout(int ms)throws Exception{socket.setSoTimeout(ms);}
 private String line()throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();int c;while((c=in.read())!=-1){if(c==10)return b.toString("US-ASCII");if(c!=13)b.write(c);if(b.size()>8192)throw new IOException("header too long");}throw new EOFException();}
 private int octet()throws Exception{int c=in.read();if(c<0)throw new EOFException();return c;}
 private byte[] bytes(int size)throws Exception{byte[] b=new byte[size];for(int off=0;off<size;){int n=in.read(b,off,size-off);if(n<0)throw new EOFException();off+=n;}return b;}
 synchronized void send(int opcode,byte[] data)throws Exception {
  if(data.length>1048576)throw new IOException("frame too large");out.write(128|opcode);int n=data.length;if(n<126)out.write(128|n);else if(n<=65535){out.write(128|126);out.write(n>>>8);out.write(n);}else{out.write(128|127);for(int i=7;i>=0;i--)out.write((int)((long)n>>>(i*8)));}
  byte[] mask=new byte[4];random.nextBytes(mask);out.write(mask);byte[] copy=new byte[n];for(int i=0;i<n;i++)copy[i]=(byte)(data[i]^mask[i%4]);out.write(copy);out.flush();
 }
 void text(String data)throws Exception{send(1,data.getBytes("UTF-8"));}
 Message receive()throws Exception {
  ByteArrayOutputStream fragmented=null;int messageOpcode=0;int frames=0;
  while(true){if(++frames>2048)throw new IOException("too many websocket frames");int a=octet(),b=octet();boolean fin=(a&128)!=0;int opcode=a&15;if((a&112)!=0||(b&128)!=0)throw new IOException("invalid server frame");long n=b&127;if(n==126)n=(octet()<<8)|octet();else if(n==127){n=0;for(int i=0;i<8;i++){int value=octet();if(i<4&&value!=0)throw new IOException("frame too large");n=(n<<8)|value;}}
   if(n>1048576||n<0||(opcode>=8&&(!fin||n>125)))throw new IOException("invalid frame length");byte[] data=bytes((int)n);
   if(opcode==8)throw new EOFException("websocket closed");if(opcode==9){send(10,data);continue;}if(opcode==10)continue;
   if(opcode==1||opcode==2){if(fragmented!=null)throw new IOException("interleaved fragments");if(fin)return new Message(opcode==2,data);fragmented=new ByteArrayOutputStream();messageOpcode=opcode;}
   else if(opcode!=0||fragmented==null)throw new IOException("invalid opcode");
   if(fragmented.size()+data.length>1048576)throw new IOException("message too large");fragmented.write(data);if(fin)return new Message(messageOpcode==2,fragmented.toByteArray());
  }
 }
 public void close(){try{socket.close();}catch(Exception ignored){}}
}
