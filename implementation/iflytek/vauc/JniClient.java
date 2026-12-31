package com.iflytek.vauc;

/** Binding names and signatures required by the A1 system vauc JNI registration. */
public final class JniClient {
    static { System.loadLibrary("vauc_jni"); }
    public JniClient() { init(); }
    private native void init();
    private native void deinit();
    private native void test();
    private native void set_vol(int level);
    private native byte get_touch_key();
    private native long get_ivw_preset();
    public native void set_rec_type(int primary, int secondary);
    public native void set_au_mode(int mode);
    public native int get_ivw_pos();
}
