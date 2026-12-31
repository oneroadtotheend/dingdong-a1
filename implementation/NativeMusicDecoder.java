package com.dingdong.wake;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.*;
import java.nio.ByteBuffer;
public final class NativeMusicDecoder {
    public interface Cancel {boolean cancelled();}
    public interface Progress {void position(long ms);}
    public static long stream(File input,OutputStream sink,Cancel cancel)throws Exception {return stream(input,sink,cancel,0,null);}
    public static long stream(File input,OutputStream sink,Cancel cancel,long seekMs,Progress progress)throws Exception {
        return streamSource(input.getAbsolutePath(),false,sink,cancel,seekMs,progress);
    }
    static long streamCast(CastRelay relay,OutputStream sink,Cancel cancel,long seekMs)throws Exception {
        return streamSource(relay.address(),true,sink,cancel,seekMs,null);
    }
    private static long streamSource(String address,boolean network,OutputStream sink,Cancel cancel,long seekMs,Progress progress)throws Exception {
        if(cancel.cancelled())throw new InterruptedException("decode cancelled");
        MediaExtractor extractor=new MediaExtractor();MediaCodec codec=null;
        try {
            if(network)extractor.setDataSource(address,new java.util.HashMap<String,String>());else extractor.setDataSource(address);
            if(cancel.cancelled())throw new InterruptedException("decode cancelled");MediaFormat format=null;
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat candidate=extractor.getTrackFormat(i);
                if(candidate.getString(MediaFormat.KEY_MIME).startsWith("audio/")){extractor.selectTrack(i);format=candidate;break;}
            }
            if(format==null)throw new IOException("no audio track");
            if(seekMs>0)extractor.seekTo(seekMs*1000,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            codec=MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));codec.configure(format,null,null,0);codec.start();
            ByteBuffer[] inputs=codec.getInputBuffers(),outputs=codec.getOutputBuffers();MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            int rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE),channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            boolean inputDone=false,outputDone=false;Pcm48Writer writer=null;long lastOutput=android.os.SystemClock.elapsedRealtime();
            while(!outputDone){
                if(cancel.cancelled()||Thread.currentThread().isInterrupted())throw new InterruptedException("decode cancelled");
                if(android.os.SystemClock.elapsedRealtime()-lastOutput>15000)throw new IOException("decoder stalled");
                if(!inputDone){int index=codec.dequeueInputBuffer(10000);if(index>=0){ByteBuffer buffer=inputs[index];buffer.clear();int count=extractor.readSampleData(buffer,0);
                    if(count<0){codec.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
                    else{codec.queueInputBuffer(index,0,count,extractor.getSampleTime(),0);extractor.advance();}}}
                int index=codec.dequeueOutputBuffer(info,10000);
                if(index==MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED)outputs=codec.getOutputBuffers();
                else if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat current=codec.getOutputFormat();rate=current.getInteger(MediaFormat.KEY_SAMPLE_RATE);channels=current.getInteger(MediaFormat.KEY_CHANNEL_COUNT);if(writer!=null)throw new IOException("mid-stream format changed");}
                else if(index>=0){
                    if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){if(writer==null)writer=new Pcm48Writer(sink,rate,channels);ByteBuffer buffer=outputs[index];buffer.position(info.offset);buffer.limit(info.offset+info.size);byte[] block=new byte[info.size];buffer.get(block);writer.accept(block,0,block.length);if(progress!=null)progress.position(seekMs+writer.framesWritten()*1000/48000);lastOutput=android.os.SystemClock.elapsedRealtime();}
                    outputDone=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;codec.releaseOutputBuffer(index,false);
                }
            }
            if(writer==null)throw new IOException("empty decoded audio");writer.finish();sink.flush();return writer.framesWritten()*4;
        } finally {
            extractor.release();if(codec!=null){try{codec.stop();}catch(Throwable ignored){}try{codec.release();}catch(Throwable ignored){}}
        }
    }
    public static long decode(File input,File destination,Cancel cancel)throws Exception {
        File temporary=new File(destination.getPath()+".pending");boolean success=false;
        try {
            BufferedOutputStream sink=new BufferedOutputStream(new FileOutputStream(temporary),65536);long count;
            try{count=stream(input,sink,cancel);}finally{sink.close();}
            if(destination.exists()&&!destination.delete())throw new IOException("cannot replace PCM cache");
            if(!temporary.renameTo(destination))throw new IOException("cannot finalize PCM cache");success=true;return count;
        } finally {if(!success)temporary.delete();}
    }
    public static void main(String[] args)throws Exception {
        long start=android.os.SystemClock.elapsedRealtime();long bytes=decode(new File(args[0]),new File(args[1]),new Cancel(){public boolean cancelled(){return false;}});
        System.out.println("DECODE_OK bytes="+bytes+" duration="+(bytes/192000.0)+" wallMs="+(android.os.SystemClock.elapsedRealtime()-start));
    }
}
