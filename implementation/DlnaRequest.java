package com.dingdong.wake;

import java.io.*;
import java.net.*;
import java.util.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.*;

/** Read only bounded SOAP messages and classify media references without logging their paths. */
final class DlnaRequest {
    static final int LIMIT = 131072;
    final String action;
    final Map<String,String> args = new HashMap<String,String>();

    static String normalize(String value) {
        if(value==null)return "";
        String uri=value.trim().replace(" ","%20");
        int colon=uri.indexOf(':');
        return colon>0 ? uri.substring(0,colon).toLowerCase(Locale.US)+uri.substring(colon) : uri;
    }
    static String kind(String value) {return CastAddress.kind(value);}
    static boolean media(String value) {return CastAddress.media(value);}

    private static String line(InputStream in)throws IOException {
        StringBuilder s=new StringBuilder();
        while(s.length()<=256){
            int c=in.read();
            if(c==-1)throw new EOFException();
            if(c=='\n')return s.toString().trim();
            s.append((char)c);
        }
        throw new IOException("chunk header");
    }
    private static byte[] exact(InputStream in,int n)throws IOException {
        if(n<=0||n>LIMIT)throw new IOException("body length");
        byte[] b=new byte[n];new DataInputStream(in).readFully(b);return b;
    }
    private static byte[] body(InputStream in,Map<String,String> headers)throws IOException {
        String te=headers.get("transfer-encoding");
        if(te==null)return exact(in,Integer.parseInt(headers.get("content-length")));
        if(!te.equalsIgnoreCase("chunked")||headers.containsKey("content-length"))throw new IOException("framing");
        ByteArrayOutputStream all=new ByteArrayOutputStream();
        for(int i=0;i<1024;i++){
            String h=line(in).split(";",2)[0];
            if(!h.matches("[0-9a-fA-F]{1,7}"))throw new IOException("chunk");
            int n=Integer.parseInt(h,16);
            if(n==0){
                for(int j=0;j<16;j++)if(line(in).isEmpty())return all.toByteArray();
                throw new IOException("trailers");
            }
            if(n>LIMIT-all.size())throw new IOException("body too large");
            all.write(exact(in,n));
            if(!line(in).isEmpty())throw new IOException("chunk boundary");
        }
        throw new IOException("chunk budget");
    }
    DlnaRequest(InputStream in,Map<String,String> headers,String ns)throws Exception{
        String xml=new String(body(in,headers),"UTF-8");
        if(xml.startsWith("\ufeff"))xml=xml.substring(1);
        // Parse a character stream so a conflicting encoding declaration cannot
        // make the parser see markup that the declaration check missed.
        if(xml.indexOf('\0')>=0 || xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY"))throw new IOException("declaration");
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        DocumentBuilder builder=f.newDocumentBuilder();
        builder.setEntityResolver(new EntityResolver(){
            public InputSource resolveEntity(String a,String b)throws SAXException{throw new SAXException("external entity");}
        });
        Document doc=builder.parse(new InputSource(new StringReader(xml)));
        Node body=doc.getElementsByTagNameNS("http://schemas.xmlsoap.org/soap/envelope/","Body").item(0);
        if(body==null)throw new IOException("no SOAP body");
        Element method=null;
        for(Node n=body.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element){
            if(method!=null)throw new IOException("duplicate action");method=(Element)n;
        }
        if(method==null||!ns.equals(method.getNamespaceURI()))throw new IOException("service");
        action=method.getLocalName();
        String soap=headers.get("soapaction");
        if(soap!=null&&!soap.replace("\"","").trim().equals(ns+"#"+action))throw new IOException("action");
        for(Node n=method.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element){
            String key=n.getLocalName(),v=n.getTextContent();
            if(v==null)v="";
            if(args.put(key,key.equals("CurrentURIMetaData")?v:v.trim())!=null)throw new IOException("duplicate argument");
        }
    }
}
