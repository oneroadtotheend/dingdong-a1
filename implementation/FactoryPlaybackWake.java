package com.dingdong.wake;

import android.media.AudioRecord;
import android.media.AudioFormat;
import android.media.MediaRecorder;
import android.os.SystemClock;
import com.iflytek.vauc.JniClient;
import com.iflytek.vkey.JniClient_keylis;
import java.io.File;
import java.io.IOException;

/**
 * Own the A1 capture device during music or alarm playback.
 * The factory HAL consumes the array and delivers an IVW event. Never send
 * its output to ASR: its byte rate differs from micbridge's 16 kHz stream.
 */
final class FactoryPlaybackWake {
    private static volatile FactoryPlaybackWake listener;
    private static JniClient audio;
    private static JniClient_keylis keys;
    private static volatile boolean failed;
    private final LocalMusicController.Host host;
    private final File disabled;
    private volatile AudioRecord recorder;
    private volatile long armedAt;
    private boolean fired;
    private final Object lock=new Object();

    FactoryPlaybackWake(LocalMusicController.Host host,File files){
        this.host=host;
        disabled=new File(files,"factory-playback.disabled");
    }

    // The firmware read can block until a wake. Use one reader for the lifetime
    // of the process, not a reader per track. A stopped track has no listener.
    private static synchronized void init(){
        if(keys!=null)return;
        audio=new JniClient();
        keys=new JniClient_keylis();
        Thread thread=new Thread(new Runnable(){public void run(){
            while(true){
                try{
                    if(keys.get_ivw_key()>0){
                        FactoryPlaybackWake target=listener;
                        if(target!=null)target.event();
                    }
                    SystemClock.sleep(30);
                }catch(Throwable error){
                    failed=true;
                    FactoryPlaybackWake target=listener;
                    if(target!=null)target.fail(target.recorder,error);
                    return;
                }
            }
        }},"a1-ivw-key");
        thread.setDaemon(true);
        thread.start();
    }

    private void event(){
        synchronized(lock){
            if(listener!=this||recorder==null||fired||SystemClock.elapsedRealtime()<armedAt)return;
            fired=true;
            host.log("原厂播放唤醒 命中叮咚叮咚 方位="+audio.get_ivw_pos());
        }
        host.factoryWake();
    }

    static boolean listening(){return listener!=null;}
    static boolean readyForAlarm(){
        FactoryPlaybackWake target=listener;
        return target!=null && target.active() && SystemClock.elapsedRealtime()>=target.armedAt;
    }
    boolean active(){return recorder!=null;}

    void start(){
        synchronized(lock){
            if(failed||active()||disabled.exists()||!new File("/dev/ivw_key").exists()
                    ||!new File("/mnt/sdcard/vbox/ivw/dingdong.jet").isFile())return;
            try{
                init();
                if(!"OK".equals(host.command(17779,"CAP_STOP",5000)))throw new IOException("micbridge busy");
                audio.set_rec_type(0,0);
                final int size=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
                if(size<=0)throw new IOException("unsupported capture");
                final AudioRecord r=new AudioRecord(MediaRecorder.AudioSource.MIC,16000,AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,size*4);
                recorder=r;
                if(r.getState()!=AudioRecord.STATE_INITIALIZED)throw new IOException("recorder init");
                r.startRecording();
                if(r.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IOException("recording stopped");
                new Thread(new Runnable(){public void run(){drain(r,size);}},"a1-ivw-stream").start();
            }catch(Throwable error){fail(recorder,error);}
        }
    }

    private void drain(AudioRecord r,int size){
        byte[] scratch=new byte[size];
        boolean first=true;
        try{
            while(recorder==r){
                if(r.read(scratch,0,size)<=0)throw new IOException("capture read");
                if(first){
                    synchronized(lock){
                        if(recorder!=r)return;
                        audio.set_au_mode(1);
                        fired=false;
                        armedAt=SystemClock.elapsedRealtime()+200;
                        listener=this;
                        host.log("原厂播放唤醒 已启动 IVW");
                    }
                    first=false;
                }
            }
        }catch(Throwable error){fail(r,error);}
    }

    private void fail(AudioRecord r,Throwable error){
        synchronized(lock){
            if(recorder!=r)return;
            failed=true;
            host.log("原厂播放唤醒 切回软件检测 "+error.getClass().getSimpleName());
            stop();
            try{host.command(17779,"CAP_START",5000);}catch(Exception ignored){}
        }
    }

    void stop(){
        synchronized(lock){
            if(listener==this)listener=null;
            AudioRecord old=recorder;
            recorder=null;
            if(old==null)return;
            try{old.stop();}catch(Throwable ignored){}
            try{old.release();}catch(Throwable ignored){}
            host.log("原厂播放唤醒 已释放麦克风");
        }
    }
}
