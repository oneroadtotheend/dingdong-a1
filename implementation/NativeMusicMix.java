package com.dingdong.wake;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/** One source per call. Only request metadata; resolve media when a track is played. */
final class NativeMusicMix {
    private NativeMusicMix() {}

    // Search-only gateways have no common recommendation endpoint. Rotate the
    // seed separately for each provider, with a random start per process.
    private static final String[] THEMES={
        "民谣","轻音乐","华语流行","经典老歌","蓝调","粤语","钢琴曲","摇滚",
        "国风","爵士","纯音乐","校园","电影原声","电子音乐","古典音乐","抒情"
    };
    private static final AtomicInteger qq=new AtomicInteger((int)(Math.random()*THEMES.length));
    private static final AtomicInteger kugou=new AtomicInteger((int)(Math.random()*THEMES.length));
    private static final AtomicInteger netease=new AtomicInteger(0);

    private static String theme(AtomicInteger sequence) {
        return THEMES[(sequence.getAndIncrement()&Integer.MAX_VALUE)%THEMES.length];
    }

    static List<NativeNetease.Track> load(String id,NativeMusicSources sources,NativeNetease library)throws Exception {
        if(id==null||id.isEmpty()||!sources.enabled(id))
            throw new NativeSettings.Invalid(400,"请先选择已启用的音乐源");
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        if(NativeNas.ID.equals(id))return sources.nasSearch(""); // getRandomSongs
        if(NativeQqMusic.ID.equals(id)||NativeKugou.ID.equals(id)){
            boolean isQQ=NativeQqMusic.ID.equals(id);
            AtomicInteger seed=isQQ?qq:kugou;
            List<NativeNetease.Track> rows=isQQ?sources.qqSearch(theme(seed)):sources.kugouSearch(theme(seed));
            if(!rows.isEmpty()||Thread.currentThread().isInterrupted())return rows;
            return isQQ?sources.qqSearch(theme(seed)):sources.kugouSearch(theme(seed));
        }
        if("netease".equals(id))return recommendations(library);
        return sources.list(id);
    }

    private static List<NativeNetease.Track> recommendations(NativeNetease library)throws Exception {
        if(library==null||library.gateway().isEmpty()||library.loginCookie().isEmpty())
            throw new NativeSettings.Invalid(400,"请配置网易云网关并扫码登录");
        String base=NativeSettings.endpoint(library.gateway(),false,false);
        int round=netease.getAndIncrement()&Integer.MAX_VALUE;
        // Alternate daily recommendations and regional new releases. Some
        // gateways provide only search, so their playlists use a genre seed.
        boolean personal=round%2==0;
        int[] regions={7,0,96,7,8,16};
        String path=personal?"/recommend/songs":"/top/song?type="+regions[(round/2)%regions.length];
        JSONObject payload=personal?new JSONObject().put("cookie",library.loginCookie()):null;
        JSONObject body=null;
        try{
            body=NativeHttp.json(base+path,payload,null,1500,2500);
        }catch(Exception unavailable){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        }
        if(body!=null){
            int code=body.optInt("code",200);
            if(personal&&(code==301||code==401||code==403))
                throw new NativeSettings.Invalid(400,"网易云推荐需要重新扫码登录");
            if(code==200){
                JSONObject group=body.optJSONObject("data");
                JSONArray rows=group==null?body.optJSONArray("data"):group.optJSONArray("dailySongs");
                if(rows==null)rows=body.optJSONArray("recommend");
                List<NativeNetease.Track> results=readSongs(rows);
                if(!results.isEmpty())return results;
            }
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        return library.search(THEMES[round%THEMES.length]);
    }

    private static List<NativeNetease.Track> readSongs(JSONArray rows) {
        List<NativeNetease.Track> results=new ArrayList<NativeNetease.Track>();
        for(int i=0;rows!=null&&i<rows.length()&&results.size()<80;i++){
            JSONObject song=rows.optJSONObject(i);
            if(song==null||song.isNull("id")||song.isNull("name"))continue;
            String id=song.optString("id"),title=song.optString("name").trim();
            if(!id.matches("[1-9][0-9]{0,19}")||title.isEmpty()||title.length()>256)continue;
            JSONObject privilege=song.optJSONObject("privilege");
            if(privilege!=null&&privilege.optInt("st",0)<0)continue;
            JSONArray artists=song.optJSONArray("ar");
            if(artists==null)artists=song.optJSONArray("artists");
            StringBuilder names=new StringBuilder();
            for(int j=0;artists!=null&&j<artists.length();j++){
                JSONObject artist=artists.optJSONObject(j);
                if(artist==null||artist.isNull("name"))continue;
                String name=artist.optString("name").trim();
                if(name.isEmpty()||name.length()+names.length()+1>256)continue;
                if(names.length()>0)names.append('、');
                names.append(name);
            }
            results.add(new NativeNetease.Track(id,title,names.toString(),""));
        }
        return results;
    }
}
