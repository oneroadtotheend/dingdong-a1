package com.dingdong.wake;

/** A1 platform WebRTC VAD, independent of microphone ownership. */
public final class NativeVad {
    static { System.loadLibrary("a1vad"); }
    private long handle;
    private final short[] scaled = new short[320];
    public NativeVad(int mode) {
        handle = create(mode);
        if (handle == 0) throw new IllegalStateException("platform VAD initialization failed");
    }
    public synchronized boolean isSpeech(short[] frame, float gain) {
        if (handle == 0 || frame == null || frame.length != 320 || Float.isNaN(gain) || gain < 1 || gain > 20)
            throw new IllegalArgumentException("invalid VAD frame/gain");
        int peak=0;
        for (short value : frame) peak=Math.max(peak,Math.abs((int)value));
        float effective = peak > 0 ? Math.min(gain,30000f/peak) : gain;
        for (int i=0;i<320;i++) scaled[i]=(short)Math.round(frame[i]*effective);
        int result=classify(handle,scaled);
        if (result < 0) throw new IllegalStateException("platform VAD classification failed");
        return result > 0;
    }
    public synchronized void close() { if (handle != 0) { destroy(handle); handle=0; } }
    private static native long create(int mode);
    private static native int classify(long handle, short[] frame);
    private static native void destroy(long handle);
}
