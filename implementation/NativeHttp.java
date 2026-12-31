package com.dingdong.wake;
import java.io.*;import java.net.*;import java.security.*;import java.security.cert.*;import java.util.*;
import javax.net.ssl.*;import org.json.JSONObject;
/** Standard TLS verification, with the host's trusted CA set for Android 4.4. */
public final class NativeHttp {
 private static SSLSocketFactory factory;
 private static X509TrustManager roots;
 static synchronized X509TrustManager trustedRoots()throws IOException {
  if(roots==null)throw new IOException("trust store not initialized");
  return roots;
 }
 public static synchronized void trust(File caFile)throws Exception {
  KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null,null);
  BufferedReader reader=new BufferedReader(new InputStreamReader(new FileInputStream(caFile),"US-ASCII"));String line;StringBuilder pem=null;int count=0;
  try{while((line=reader.readLine())!=null){if(line.contains("BEGIN CERTIFICATE"))pem=new StringBuilder();if(pem!=null)pem.append(line).append('\n');if(line.contains("END CERTIFICATE")&&pem!=null){try{java.security.cert.Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(pem.toString().getBytes("US-ASCII")));store.setCertificateEntry("root-"+(count++),cert);}catch(CertificateException unsupported){}pem=null;}}}finally{reader.close();}
  if(count==0)throw new CertificateException("no supported trusted roots");
  TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(store);
  X509TrustManager manager=null;
  for(TrustManager t:tm.getTrustManagers())if(t instanceof X509TrustManager){manager=(X509TrustManager)t;break;}
  if(manager==null)throw new CertificateException("no X509 trust manager");
  SSLContext context=SSLContext.getInstance("TLS");context.init(null,new TrustManager[]{manager},null);
  factory=new Tls12(context.getSocketFactory());roots=manager;
 }
 public static synchronized SSLSocketFactory tlsFactory()throws Exception{if(factory==null)throw new IOException("trust store not initialized");return factory;}
 public static HttpURLConnection open(String address)throws Exception {
  URL url=new URL(address);if(!url.getProtocol().equals("http")&&!url.getProtocol().equals("https"))throw new IOException("unsupported URL");
  HttpURLConnection c=(HttpURLConnection)url.openConnection(Proxy.NO_PROXY);c.setConnectTimeout(8000);c.setReadTimeout(20000);
  if(c instanceof HttpsURLConnection&&factory!=null)((HttpsURLConnection)c).setSSLSocketFactory(factory);
  return c;
 }
 public static byte[] read(InputStream in,int limit)throws Exception {
  ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n,total=0;
  while((n=in.read(buffer))!=-1){total+=n;if(total>limit)throw new IOException("response too large");out.write(buffer,0,n);}return out.toByteArray();
 }
 public static JSONObject json(String address,JSONObject body,String token)throws Exception {
  return json(address,body,token,8000,20000);
 }
 public static JSONObject json(String address,JSONObject body,String token,int connectMs,int readMs)throws Exception{
  HttpURLConnection c=open(address);c.setConnectTimeout(connectMs);c.setReadTimeout(readMs);c.setInstanceFollowRedirects(false);
  try{if(token!=null&&token.length()>0)c.setRequestProperty("Authorization","Bearer "+token);
   if(body!=null){byte[] bytes=body.toString().getBytes("UTF-8");c.setRequestMethod("POST");c.setDoOutput(true);c.setFixedLengthStreamingMode(bytes.length);c.setRequestProperty("Content-Type","application/json");OutputStream out=c.getOutputStream();try{out.write(bytes);}finally{out.close();}}
   int code=c.getResponseCode();if(code!=200)throw new IOException("HTTP "+code);InputStream input=c.getInputStream();try{return new JSONObject(new String(read(input,1048576),"UTF-8"));}finally{input.close();}
  }finally{c.disconnect();}
 }
 private static final class Tls12 extends SSLSocketFactory {
  final SSLSocketFactory delegate;Tls12(SSLSocketFactory delegate){this.delegate=delegate;}
  Socket configure(Socket socket){if(socket instanceof SSLSocket)((SSLSocket)socket).setEnabledProtocols(new String[]{"TLSv1.2"});return socket;}
  public String[] getDefaultCipherSuites(){return delegate.getDefaultCipherSuites();}public String[] getSupportedCipherSuites(){return delegate.getSupportedCipherSuites();}
  public Socket createSocket(Socket s,String h,int p,boolean close)throws IOException{return configure(delegate.createSocket(s,h,p,close));}
  public Socket createSocket(String h,int p)throws IOException{return configure(delegate.createSocket(h,p));}
  public Socket createSocket(String h,int p,InetAddress local,int lp)throws IOException{return configure(delegate.createSocket(h,p,local,lp));}
  public Socket createSocket(InetAddress h,int p)throws IOException{return configure(delegate.createSocket(h,p));}
  public Socket createSocket(InetAddress h,int p,InetAddress local,int lp)throws IOException{return configure(delegate.createSocket(h,p,local,lp));}
 }
 public static void main(String[] args)throws Exception {
  trust(new File(args[0]));HttpURLConnection c=open("https://api.minimax.cn/");try{System.out.println("TLS_VERIFIED_HTTP="+c.getResponseCode());}finally{c.disconnect();}
 }
}
