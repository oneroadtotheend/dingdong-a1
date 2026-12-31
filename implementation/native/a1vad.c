#include <jni.h>
/* A1 Android 4.4 exports the older pointer-to-pointer WebRTC VAD ABI. */
typedef struct VadInst VadInst;
extern int WebRtcVad_Create(VadInst **);
extern int WebRtcVad_Init(VadInst *);
extern int WebRtcVad_set_mode(VadInst *, int);
extern int WebRtcVad_Process(VadInst *, int, const short *, int);
extern int WebRtcVad_Free(VadInst *);

JNIEXPORT jlong JNICALL Java_com_dingdong_wake_NativeVad_create(JNIEnv *env, jclass cls, jint mode) {
    VadInst *instance = 0;
    (void)env; (void)cls;
    if (mode < 0 || mode > 3 || WebRtcVad_Create(&instance) != 0) return 0;
    if (WebRtcVad_Init(instance) != 0 || WebRtcVad_set_mode(instance, mode) != 0) {
        WebRtcVad_Free(instance);
        return 0;
    }
    return (jlong)(unsigned int)instance;
}
JNIEXPORT jint JNICALL Java_com_dingdong_wake_NativeVad_classify(JNIEnv *env, jclass cls, jlong handle, jshortArray input) {
    short frame[320];
    (void)cls;
    if (!handle || !input || (*env)->GetArrayLength(env, input) != 320) return -1;
    (*env)->GetShortArrayRegion(env, input, 0, 320, frame);
    if ((*env)->ExceptionCheck(env)) return -1;
    return WebRtcVad_Process((VadInst *)(unsigned int)handle, 16000, frame, 320);
}
JNIEXPORT void JNICALL Java_com_dingdong_wake_NativeVad_destroy(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    if (handle) WebRtcVad_Free((VadInst *)(unsigned int)handle);
}
