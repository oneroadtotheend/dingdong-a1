package com.dingdong.wake;
import java.io.IOException;
import java.io.OutputStream;
/** Continuous linear PCM16 resampling with stereo output and bounded memory. */
public final class Pcm48Writer {
    private final OutputStream output; private final int rate,channels;
    private final byte[] bytes=new byte[8192]; private int used;
    private long frames,outFrames;
    private int previousLeft,previousRight;
    public Pcm48Writer(OutputStream output,int rate,int channels) {
        if(rate<8000||rate>96000||(channels!=1&&channels!=2))throw new IllegalArgumentException("unsupported PCM format");
        this.output=output;this.rate=rate;this.channels=channels;
    }
    private void emit(int left,int right)throws IOException {
        if(used+4>bytes.length)flush();
        bytes[used++]=(byte)left;bytes[used++]=(byte)(left>>8);bytes[used++]=(byte)right;bytes[used++]=(byte)(right>>8);outFrames++;
    }
    public void accept(byte[] pcm,int offset,int length)throws IOException {
        if(length%(channels*2)!=0)throw new IOException("unaligned PCM output");
        for(int p=offset;p<offset+length;p+=channels*2) {
            int left=(short)((pcm[p]&255)|(pcm[p+1]<<8));
            int right=channels==1?left:(short)((pcm[p+2]&255)|(pcm[p+3]<<8));
            while(outFrames*(long)rate<=frames*48000L) {
                double fraction=frames==0?1:(outFrames*(long)rate-(frames-1)*48000L)/48000.0;
                emit((int)Math.round(previousLeft+(left-previousLeft)*fraction),(int)Math.round(previousRight+(right-previousRight)*fraction));
            }
            previousLeft=left;previousRight=right;frames++;
            if(frames>(long)rate*900)throw new IOException("track exceeds 15 minutes");
        }
    }
    public void finish()throws IOException {
        while(outFrames*(long)rate<frames*48000L){emit(previousLeft,previousRight);}
        flush();
    }
    public void flush()throws IOException {if(used>0){output.write(bytes,0,used);used=0;}}
    public long framesWritten(){return outFrames;}
}
