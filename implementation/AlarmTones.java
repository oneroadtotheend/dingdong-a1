package com.dingdong.wake;

import android.content.Context;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.json.*;

/** One local, bounded PCM cache shared by all alarms. Preview never opens the speaker. */
final class AlarmTones {
    static final String DEFAULT="dawn";
    static final String CLASSIC="classic";
    private static final String[][] TONES={
        {"dawn","晨光木琴"},{"glass","水晶风铃"},{"birds","林间鸟鸣"},
        {"pulse","轻快电子铃"},{CLASSIC,"经典叮咚"}
    };
    static boolean known(String id){
        for(String[] tone:TONES)if(tone[0].equals(id))return true;
        return false;
    }
    static JSONArray choices()throws JSONException{
        JSONArray out=new JSONArray();
        for(String[] tone:TONES)out.put(new JSONObject().put("id",tone[0]).put("name",tone[1]));
        return out;
    }
    static byte[] wav(Context ctx,String id)throws Exception{
        if(!known(id))throw new NativeSettings.Invalid(404,"找不到铃声");
        boolean classic=CLASSIC.equals(id);
        InputStream in=classic?new FileInputStream(new File(ctx.getFilesDir(),"ack48.pcm")):
            ctx.getAssets().open("alarm_"+id+".wav");
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try{
            byte[] buf=new byte[8192];
            for(int n;(n=in.read(buf))!=-1;){
                if(out.size()+n>192000)throw new IOException("alarm audio oversized");
                out.write(buf,0,n);
            }
        }finally{in.close();}
        if(!classic)return out.toByteArray();
        int n=out.size();
        ByteBuffer header=ByteBuffer.allocate(n+44).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x46464952).putInt(n+36).putInt(0x45564157).putInt(0x20746d66)
            .putInt(16).putShort((short)1).putShort((short)2).putInt(48000).putInt(192000)
            .putShort((short)4).putShort((short)16).putInt(0x61746164).putInt(n).put(out.toByteArray());
        return header.array();
    }
    static String command(Context ctx,String id)throws Exception{
        if(CLASSIC.equals(id))return "ACK";
        byte[] data=wav(ctx,id);
        // Assets produced by tools/a1_alarm_sounds.py use the 44-byte PCM16 mono header.
        if(data.length<46 || PcmWav.decode(data).length*2!=data.length-44)throw new IOException("alarm audio format");
        File dir=ctx.getCacheDir();
        File target=new File(dir,"bell-v1-"+id+".pcm");
        if(target.length()!=(data.length-44)*6L){
            for(String[] tone:TONES)new File(dir,"bell-v1-"+tone[0]+".pcm").delete();
            File tmp=new File(dir,"bell.tmp");
            try{
                FileOutputStream f=new FileOutputStream(tmp);
                try{
                    Pcm48Writer pcm=new Pcm48Writer(f,16000,1);
                    pcm.accept(data,44,data.length-44);pcm.finish();
                }finally{f.close();}
                if(!tmp.renameTo(target))throw new IOException("alarm cache");
            }finally{tmp.delete();}
        }
        return "PLAYF "+target.getAbsolutePath();
    }
}
