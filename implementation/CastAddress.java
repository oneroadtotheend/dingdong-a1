package com.dingdong.wake;

import java.io.IOException;
import java.net.*;
import java.util.*;

/** Pure address checks. No DNS on the DLNA command thread. */
final class CastAddress {
    enum Scope { INVALID, LAN, PUBLIC }
    final Scope scope;
    final String label;
    private CastAddress(Scope scope,String label){this.scope=scope;this.label=label;}
    private static CastAddress reject(String reason){return new CastAddress(Scope.INVALID,reason);}
    static final String LAN = "局域网";
    private static int[] literal(String host) {
        String[] parts=host.split("\\.",-1);
        if(parts.length!=4)return null;
        int[] octets=new int[4];
        for(int i=0;i<4;i++){
            if(!parts[i].matches("0|[1-9][0-9]{0,2}"))return null;
            octets[i]=Integer.parseInt(parts[i]);
            if(octets[i]>255)return null;
        }
        return octets;
    }
    private static boolean publicV4(int a,int b,int c) {
        if(a==0||a==10||a==127||a>=224)return false;
        if(a==100&&b>=64&&b<=127 || a==169&&b==254 || a==172&&b>=16&&b<=31)return false;
        if(a==192&&(b==168||b==0&&(c==0||c==2)||b==88&&c==99))return false;
        if(a==198&&(b==18||b==19||b==51&&c==100) || a==203&&b==0&&c==113)return false;
        return true;
    }
    // The A1 has IPv4 Wi-Fi. Only these resolved addresses may reach a public socket.
    static List<InetAddress> routes(List<InetAddress> answers)throws UnknownHostException {
        List<InetAddress> result=new ArrayList<InetAddress>();
        for(InetAddress ip:answers){
            byte[] b=ip.getAddress();
            if(b.length==4 && publicV4(b[0]&255,b[1]&255,b[2]&255))result.add(ip);
        }
        if(result.isEmpty())throw new UnknownHostException("no public IPv4 route");
        return result;
    }
    private static boolean publicHost(String host) {
        if(host.matches("[0-9.]+")){
            int[] n=literal(host);
            return n!=null&&publicV4(n[0],n[1],n[2]);
        }
        if(host.length()>253 || !host.matches("[a-z0-9.-]+\\.[a-z][a-z0-9-]*") ||
                host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".internal") ||
                host.endsWith(".lan") || host.endsWith(".home.arpa"))return false;
        for(String label:host.split("\\.",-1)){
            if(label.isEmpty()||label.length()>63||label.startsWith("-")||label.endsWith("-"))return false;
        }
        return true;
    }
    static CastAddress parse(String value) {
        if(value==null||value.isEmpty())return reject("空地址");
        try {
            if(value.length()>8192||value.indexOf('\\')>=0)return reject("地址无效");
            URI uri=new URI(value);
            String host=uri.getHost();
            if(host==null||uri.getRawUserInfo()!=null||uri.getRawFragment()!=null)return reject("地址无效");
            host=host.toLowerCase(Locale.US);
            int port=uri.getPort();
            if(!uri.getRawAuthority().equalsIgnoreCase(host+(port==-1?"":":"+port)))return reject("地址无效");
            boolean http="http".equals(uri.getScheme()),tls="https".equals(uri.getScheme());
            if(!http&&!tls)return reject("其他协议");
            if(http&&NativeDlna.allowed(host)&&literal(host)!=null&&(port==-1||port>0&&port<=65535))return new CastAddress(Scope.LAN,LAN);
            if(port!=-1&&port!=(http?80:443))return reject("未支持的端口");
            if(!publicHost(host))return reject("非公网地址");
            if((uri.getRawPath()==null||uri.getRawPath().length()<=1)&&
                    (uri.getRawQuery()==null||uri.getRawQuery().isEmpty()))return reject("缺少资源");
            // These names are diagnostics only. Access never depends on the provider.
            String name=host.endsWith(".music.126.net")?"网易云":
                    host.endsWith(".kugou.com")||host.endsWith(".kugou.net")?"酷狗":
                    host.endsWith(".qq.com")||host.endsWith(".qqmusic.qq.com.cn")?"QQ音乐":"公网";
            return new CastAddress(Scope.PUBLIC,name+(tls?"HTTPS":"HTTP"));
        }catch(Exception ignored){return reject("地址解析失败");}
    }
    static String kind(String value){return parse(value).label;}
    static boolean remote(String value){return parse(value).scope==Scope.PUBLIC;}
    static boolean media(String value){return parse(value).scope!=Scope.INVALID;}
    static String redirect(String from,String location)throws IOException {
        if(location==null||location.trim().isEmpty()||!remote(from))throw new IOException("redirect refused");
        try {
            URI base=new URI(from);
            String target=DlnaRequest.normalize(location);
            // URI.resolve on this runtime drops the filename for query-only redirects.
            String next=target.startsWith("?")?from.split("\\?",2)[0]+target:base.resolve(target).toString();
            if(!remote(next)||from.startsWith("https:")&&!next.startsWith("https:"))
                throw new IOException("redirect refused");
            return next;
        }catch(URISyntaxException|IllegalArgumentException e){throw new IOException("invalid redirect");}
    }
}
