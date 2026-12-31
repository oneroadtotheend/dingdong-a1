package com.dingdong.wake;
import java.io.*;import java.util.Arrays;
public final class Pcm48WriterTest {
 static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
 static byte[] render(byte[] pcm,int rate,int channels,int chunk)throws Exception{
  ByteArrayOutputStream out=new ByteArrayOutputStream();Pcm48Writer writer=new Pcm48Writer(out,rate,channels);
  for(int offset=0;offset<pcm.length;offset+=chunk)writer.accept(pcm,offset,Math.min(chunk,pcm.length-offset));writer.finish();return out.toByteArray();
 }
 public static void main(String[] args)throws Exception {
  for(int rate:new int[]{8000,16000,22050,44100,48000,96000}){
   byte[] input=new byte[rate*2];for(int i=0;i<rate;i++){input[i*2]=(byte)1000;input[i*2+1]=(byte)(1000>>8);}
   byte[] a=render(input,rate,1,2),b=render(input,rate,1,512);check(a.length==192000,"one second frame count "+rate);check(Arrays.equals(a,b),"chunk boundary "+rate);
   for(int i=0;i<a.length;i+=2)check((short)((a[i]&255)|(a[i+1]<<8))==1000,"constant signal changed");
  }
  byte[] stereo=new byte[]{(byte)0xe8,3,24,(byte)0xfc};byte[] output=render(stereo,48000,2,4);check(Arrays.equals(stereo,output),"stereo channels mixed");
  boolean rejected=false;try{render(new byte[3],16000,1,3);}catch(IOException expected){rejected=true;}check(rejected,"unaligned PCM accepted");
  System.out.println("PCM_RESAMPLER_TESTS_OK rates=6 stereo=1 invalid=1");
 }
}
