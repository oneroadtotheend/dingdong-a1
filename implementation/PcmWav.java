package com.dingdong.wake;

/** Strict RIFF/WAVE reader for 16 kHz mono PCM16 keyword test fixtures. */
final class PcmWav {
    private static int u16(byte[] b, int p) { return (b[p] & 255) | ((b[p+1] & 255) << 8); }
    private static long u32(byte[] b, int p) { return (long)u16(b,p) | ((long)u16(b,p+2) << 16); }
    private static boolean tag(byte[] b, int p, String value) {
        for (int i=0; i<4; i++) if (b[p+i] != value.charAt(i)) return false;
        return true;
    }
    static short[] decode(byte[] b) {
        if (b.length < 12 || !tag(b,0,"RIFF") || !tag(b,8,"WAVE")) throw new IllegalArgumentException("invalid WAV header");
        long limit = u32(b,4) + 8;
        if (limit > b.length || limit < 12) throw new IllegalArgumentException("truncated RIFF");
        boolean format = false;
        int data = -1, length = 0;
        for (long offset=12; offset+8<=limit;) {
            int p=(int)offset;
            long size=u32(b,p+4), end=offset+8+size;
            if (end > limit) throw new IllegalArgumentException("truncated WAV chunk");
            if (tag(b,p,"fmt ")) {
                if (size<16 || u16(b,p+8)!=1 || u16(b,p+10)!=1 || u32(b,p+12)!=16000
                        || u32(b,p+16)!=32000 || u16(b,p+20)!=2 || u16(b,p+22)!=16)
                    throw new IllegalArgumentException("expected PCM16 mono 16kHz");
                format=true;
            } else if (tag(b,p,"data") && data<0) {
                if (size==0 || size%2!=0) throw new IllegalArgumentException("invalid PCM length");
                data=p+8; length=(int)size;
            }
            offset=end+(size&1);
        }
        if (!format || data<0) throw new IllegalArgumentException("missing WAV format/data");
        short[] samples=new short[length/2];
        for (int i=0; i<samples.length; i++) samples[i]=(short)u16(b,data+i*2);
        return samples;
    }
}
