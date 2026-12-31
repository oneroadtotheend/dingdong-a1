package com.iflytek.vkey;

/** Only the IVW event is read. Physical buttons stay with the existing A1 key service. */
public final class JniClient_keylis {
    static { System.loadLibrary("vkeylis_jni"); }
    public JniClient_keylis() { init(); }
    private native void init();
    private native void deinit();
    private native void test(int a,int b,int c);
    private native byte get_h_key();
    private native byte get_touch_key();
    public native byte get_ivw_key();
}
