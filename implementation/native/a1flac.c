// Sequential HTTP FLAC decoder. Only the calling Java thread touches JNI state.
#include <jni.h>
#define DR_FLAC_NO_STDIO
#define DR_FLAC_NO_OGG
#define DR_FLAC_IMPLEMENTATION
#include "dr_flac.h"
typedef struct {
    JNIEnv *env; jobject source; jmethodID read; jbyteArray buf;
    size_t pos;
} Stream;
static size_t pull(void *ptr,void *dest,size_t n){
    Stream *s=ptr; JNIEnv *e=s->env; size_t got=0;
    while(got<n && !(*e)->ExceptionCheck(e)){
        int count=n-got>16384?16384:(int)(n-got);
        jint k=(*e)->CallIntMethod(e,s->source,s->read,s->buf,count);
        if((*e)->ExceptionCheck(e)||k<=0||k>count)break;
        (*e)->GetByteArrayRegion(e,s->buf,0,k,((jbyte*)dest)+got);
        s->pos+=k;got+=k;
    }
    return got;
}
static drflac_bool32 skip(void *ptr,int offset,drflac_seek_origin origin){
    Stream *s=ptr; char tmp[4096];
    if(origin==DRFLAC_SEEK_END||offset<0)return 0;
    if(origin==DRFLAC_SEEK_SET){
        if((size_t)offset<s->pos)return 0;
        offset-=(int)s->pos;
    }
    if(offset>16777216)return 0;
    while(offset>0){
        int k=offset>4096?4096:offset;
        if(pull(ptr,tmp,k)!=(size_t)k)return 0;
        offset-=k;
    }
    return 1;
}
// Windowed sinc low-pass before reducing 88.2/96/176.4/192 kHz to 44.1/48 kHz.
#include "a1fir.h"
JNIEXPORT jboolean JNICALL Java_com_dingdong_wake_CastBuffer_decodeFlac(JNIEnv *e,jobject self){
    jclass cls=(*e)->GetObjectClass(e,self);
    jmethodID read=(*e)->GetMethodID(e,cls,"readFlac","([BI)I");
    jmethodID format=(*e)->GetMethodID(e,cls,"flacFormat","(IIIIJ)V");
    jmethodID write=(*e)->GetMethodID(e,cls,"writeFlac","([BI)V");
    if(!read||!format||!write)return JNI_FALSE;
    jbyteArray buf=(*e)->NewByteArray(e,16384);
    if(!buf)return JNI_FALSE;
    Stream s={e,self,read,buf,0};
    drflac *f=drflac_open(pull,skip,NULL,&s,NULL);
    if(!f)return JNI_FALSE;
    int rate=f->sampleRate,ch=f->channels,bits=f->bitsPerSample;
    int step=(rate==192000||rate==176400)?4:(rate==96000||rate==88200)?2:1;
    unsigned long long frames=0;
    int valid=0;
    if(ch<1||ch>2||rate<8000||rate/step>48000||bits>24||f->totalPCMFrameCount>rate*3600ULL)goto done;
    if((*e)->ExceptionCheck(e))goto done;
    (*e)->CallVoidMethod(e,self,format,rate,ch,bits,step,(jlong)f->totalPCMFrameCount);
    short pcm[8192],hist[2][64]={{0}};int cursor=0;
    while(!(*e)->ExceptionCheck(e)){
        int n=(int)drflac_read_pcm_frames_s16(f,4096,pcm);
        if((*e)->ExceptionCheck(e))break;
        if(n==0){valid=frames>0&&(!f->totalPCMFrameCount||frames==f->totalPCMFrameCount);break;}
        int out=0;
        if(step==1)out=n*ch;
        else{
            const int *coef=step==2?fir2:fir4;
            for(int i=0;i<n;i++){
                for(int c=0;c<ch;c++)hist[c][cursor]=pcm[i*ch+c];
                if((frames+i)%step==0)for(int c=0;c<ch;c++){
                    long long sum=0;
                    for(int j=0;j<63;j++)sum+=(long long)hist[c][(cursor-j)&63]*coef[j];
                    int v=(int)((sum+16384)>>15);
                    pcm[out++]=v>32767?32767:v< -32768?-32768:v;
                }
                cursor=(cursor+1)&63;
            }
        }
        frames+=n;
        (*e)->SetByteArrayRegion(e,buf,0,out*2,(jbyte*)pcm);
        if((*e)->ExceptionCheck(e))break;
        (*e)->CallVoidMethod(e,self,write,buf,out*2);
    }
done:
    drflac_close(f);return valid?JNI_TRUE:JNI_FALSE;
}
