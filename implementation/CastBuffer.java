package com.dingdong.wake;

import java.io.*;
import java.net.*;
import java.util.Locale;
import okhttp3.Response;

/** A single producer decodes ahead. The player consumes at the DAC's pace. */
final class CastBuffer extends OutputStream implements Runnable {
    private static final int BYTES_MS=192, START=4500*BYTES_MS;
    private final byte[] ring=new byte[8000*BYTES_MS];
    private final String url;
    private final NativeMusicDecoder.Cancel cancel;
    private final Thread decoder;
    private int head,used;
    private boolean done,closed;
    private Throwable failure;
    private InputStream input;
    private volatile CastRelay relay;
    private Pcm48Writer writer;
    volatile String format="Android";
    volatile long duration;
    volatile int underruns;
    private native boolean decodeFlac() throws IOException;
    private final long seekMs;
    long startMs(){return writer==null?seekMs:0;}
    CastBuffer(String url,NativeMusicDecoder.Cancel cancel) throws IOException {this(url,cancel,0);}
    CastBuffer(String url,NativeMusicDecoder.Cancel cancel,long seekMs) throws IOException {
        this.seekMs=seekMs;
        if(!DlnaRequest.media(url))throw new IOException("invalid media address");
        this.url=url;this.cancel=cancel;
        decoder=new Thread(this,"a1-cast-decoder");
        decoder.start();
    }
    private int readFlac(byte[] block,int count)throws IOException {
        check();
        return input.read(block,0,count);
    }
    private void flacFormat(int rate,int channels,int bits,int step,long frames){
        format="FLAC "+bits+"bit "+rate+"Hz";
        duration=frames*1000/rate;
        writer=new Pcm48Writer(this,rate/step,channels);
    }
    private void writeFlac(byte[] block,int count)throws IOException {
        check();
        writer.accept(block,0,count);
    }
    public void run(){
        Throwable error=null;
        Response first=null;
        try{
            check();
            String path=new URL(url).getPath().toLowerCase(Locale.US);
            if(!(path.endsWith(".wav")||path.endsWith(".mp3")||path.endsWith(".m4a"))){
                first=CastHttp.connect(url,"bytes=0-",false);
                check();
                input=new BufferedInputStream(first.body().byteStream(),65536);
                input.mark(4);
                boolean flac=input.read()=='f'&&input.read()=='L'&&input.read()=='a'&&input.read()=='C';
                input.reset();
                if(flac){
                    System.loadLibrary("a1flac");
                    if(!decodeFlac()||writer==null)throw new IOException("incomplete FLAC");
                    writer.finish();
                    return;
                }
            }
            CastRelay r=new CastRelay(url,first,input);
            first=null;input=null;relay=r;
            try{check();NativeMusicDecoder.streamCast(r,this,cancel,seekMs);}
            finally{r.close();relay=null;}
        }catch(Throwable e){error=e;}
        finally{
            if(first!=null)try{first.close();}catch(RuntimeException ignored){}
            synchronized(this){failure=error;done=true;notifyAll();}
        }
    }
    private synchronized void check()throws IOException {
        if(closed||cancel.cancelled())throw new InterruptedIOException("cast stopped");
    }
    private void await()throws IOException{
        try{wait(200);}catch(InterruptedException e){throw new InterruptedIOException("cast interrupted");}
        check();
    }
    public void write(int value)throws IOException{throw new IOException("unaligned PCM");}
    public synchronized void write(byte[] b,int off,int n)throws IOException{
        check();
        while(n>0){
            while(used==ring.length)await();
            int tail=(head+used)%ring.length;
            int count=Math.min(n,Math.min(ring.length-used,ring.length-tail));
            System.arraycopy(b,off,ring,tail,count);
            used+=count;off+=count;n-=count;notifyAll();
        }
    }
    synchronized int bufferedMs(){return used/BYTES_MS;}
    synchronized int take(byte[] b,boolean first)throws IOException{
        check();
        int target=first?START:b.length;
        long start=android.os.SystemClock.elapsedRealtime();
        while(!done&&used<target){
            await();
            long delay=android.os.SystemClock.elapsedRealtime()-start;
            if(!first&&target==b.length&&delay>=250&&used<b.length&&!done){
                underruns++;target=START;
            }
            if(delay>24000)throw new IOException("cast stalled");
        }
        if(failure!=null)throw new IOException("cast decoding failed",failure);
        if(used==0)return -1;
        int count=Math.min(b.length,used),part=Math.min(count,ring.length-head);
        System.arraycopy(ring,head,b,0,part);
        if(part<count)System.arraycopy(ring,0,b,part,count-part);
        used-=count;head=(head+count)%ring.length;notifyAll();
        return count;
    }
    public void close(){
        synchronized(this){closed=true;notifyAll();decoder.interrupt();}
        CastRelay r=relay;if(r!=null)r.close();
    }
}
