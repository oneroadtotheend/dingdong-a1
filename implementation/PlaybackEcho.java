package com.dingdong.wake;
import java.io.*;
import java.nio.ByteBuffer;

/** One short-lived reference per output stream. Never stores microphone data on disk. */
final class PlaybackEcho extends OutputStream {
    static { System.loadLibrary("a1vad"); }
    private final ByteBuffer ctx=ByteBuffer.allocateDirect(360448);
    private final OutputStream player;
    private int blocks,locked,maxScore;
    private long matched;
    private final Gate gate=new Gate();
    // Scores are squared percentages. Wait for independent frames and for
    // the echo canceller to settle after each new delay lock.
    static final class Gate {
        int stable,lock=-1,history,peak,weakHistory,quietRun,quietAge;
        double raw,clean;
        boolean accept(int value,double before,double after){
            int lag=value&4095,changes=value>>>26,score=(value>>>12)&16383;
            if(lag==0||changes!=lock){
                lock=changes;stable=history=weakHistory=quietRun=0;quietAge=100;raw=clean=1;
            }
            if(lag>0)stable++;
            raw=.95*raw+before;clean=.95*clean+after;
            // A near-end speaker can dominate clean power. Do not require
            // high attenuation while the microphone is already quiet.
            // Look back beyond the current word. Near speech itself raises
            // residual power, so do not classify its onset as music leakage.
            quietAge++;
            if(stable>=40 && clean<6400.0*115*115 && raw>5*clean){
                if(++quietRun>=12)quietAge=0;
            }else quietRun=0;
            boolean quiet=quietAge<64;
            boolean unreliable=stable<55 || (!quiet && clean>6400.0*145*145)
                    || (raw<2.5*clean && clean>6400.0*340*340);
            int min=unreliable?48:39;
            history=((history<<1)|(score>=min*min?1:0))&15;
            if(score>=37*37)peak=Math.max(peak,score);
            boolean eligible=stable>=100 && quiet && !unreliable;
            weakHistory=((weakHistory<<1)|(eligible && score>=34*34?1:0))&63;
            if(score>=min*min&&Integer.bitCount(history)>=2)return true;
            return eligible && score>=35*35 && Integer.bitCount(weakHistory)>=3;
        }
    }
    private Probe probe;
    synchronized boolean hit(){long m=matched;matched=0;return m>0&&android.os.SystemClock.elapsedRealtime()-m<600;}
    private double inPower,outPower;
    private static native void feed(ByteBuffer ctx,byte[] b,int offset,int length);
    private static native int filter(ByteBuffer ctx,short[] samples);
    PlaybackEcho(OutputStream player,android.content.Context context){
        this.player=player;
        if(new File(context.getFilesDir(),"profile-test.once").delete()){
            try{probe=new Probe(context);}
            catch(Exception ignored){WakeService.log("播放自检样本不可用");}
        }
    }

    // Optional local test. A second filter receives a copy plus a quiet fixture.
    // Only its peak scores are logged. Its output cannot trigger a wake or be played.
    private static final class Probe {
        final ByteBuffer copy=ByteBuffer.allocateDirect(360448);
        final short[] frame=new short[320];
        final short[][] voices=new short[3][];
        int n,peak;boolean hit;final Gate check=new Gate();
        Probe(android.content.Context context)throws Exception{
            for(int i=0;i<3;i++){
                InputStream in=context.getAssets().open("selftest"+(i==0?"":String.valueOf(i+1))+".wav");
                try{voices[i]=PcmWav.decode(NativeHttp.read(in,131072));}
                finally{in.close();}
                short[] v=voices[i];
                double scale=104.0/Math.sqrt(power(v)/v.length); // -50 dBFS including silence
                for(int j=0;j<v.length;j++)v[j]=(short)Math.round(v[j]*scale);
            }
        }
        boolean step(short[] raw){
            int slot=n/150,offset=(n%150-55)*320;
            short[] v=voices[slot%3];
            int rate=slot%2==0?94:107;
            for(int i=0;i<320;i++){
                int j=(offset+i)*rate/100;
                int x=raw[i]+(j>=0&&j<v.length?v[j]:0);
                frame[i]=(short)Math.min(32767,Math.max(-32768,x));
            }
            double before=power(frame);int result=filter(copy,frame);
            if(check.accept(result,before,power(frame))&&n%150>=80)hit=true;
            if(n%150>=80)peak=Math.max(peak,(result>>>12)&16383);
            if(++n%150==0){
                WakeService.log("播放旁路自检 "+(slot+1)+" 分数="+Math.round(Math.sqrt(peak))+" hit="+hit);
                peak=0;hit=false;
            }
            return n<1800;
        }
    }
    public void write(int b)throws IOException{throw new IOException("expected stereo block");}
    public void write(byte[] b,int start,int n)throws IOException{
        player.write(b,start,n);
        synchronized(this){feed(ctx,b,start,n);if(probe!=null)feed(probe.copy,b,start,n);}
    }
    public void flush()throws IOException{player.flush();}
    private static double power(short[] x){double sum=0;for(short s:x)sum+=(double)s*s;return sum;}
    synchronized void clean(short[] x){
        if(probe!=null&&!probe.step(x))probe=null;
        double before=power(x);inPower+=before;
        int value=filter(ctx,x),lag=value&4095,score=(value>>>12)&16383;
        maxScore=Math.max(score,maxScore);
        double after=power(x);
        if(gate.accept(value,before,after)){
            if(matched==0)WakeService.log("辅助唤醒确认 分数="+Math.round(Math.sqrt(score))+" 稳定帧="+gate.stable+" 低残留间隔="+gate.quietAge);
            matched=android.os.SystemClock.elapsedRealtime();
        }else if(score>=37*37&&gate.peak==score){
            WakeService.log("辅助唤醒候选 分数="+Math.round(Math.sqrt(score))+" 稳定帧="+gate.stable+" 低残留间隔="+gate.quietAge);
        }
        if(lag>0)locked++;
        outPower+=after;
        if(++blocks==250){
            WakeService.log("播放回声 对齐帧="+locked+"/250 延时="+lag+"ms 锁定计数="+(value>>>26)+" 衰减="+Math.round(10*Math.log10((1+inPower)/(1+outPower)))+"dB 残留="+Math.round(10*Math.log10((1+outPower)/(80000.0*32768*32768)))+"dBFS 模板峰值="+Math.round(Math.sqrt(maxScore)));maxScore=0;
            gate.peak=0;blocks=locked=0;inPower=outPower=0;
        }
    }
}
