#include <jni.h>
#include "wake_match.h"
#define MASK 32767
// Partitioned frequency-domain adaptive filter. Each overlap-save block
// predicts the microphone signal caused by the most recent playback history.
#define P 12
#define B 128
typedef struct {float r,i;} Complex;
typedef struct {
    Complex X[2][P][B+1],W[2][P][B+1];
    float power[B+1],delayed[B],mic[B];
    int tick,n;
    float micPower,errPower;
} Adaptive;

typedef struct {
    float r[MASK+1], side[MASK+1], near[3840];
    Adaptive adaptive;
    int write,read,frames,part,sum,diff,stereo,weak,unreliable,vote,changes;
    ProfileState profile;
} Echo;
typedef char EchoFitsBuffer[(sizeof(Echo)<=360448)?1:-1];
static Echo *context(JNIEnv *e,jobject b){
    if((*e)->GetDirectBufferCapacity(e,b)<(jlong)sizeof(Echo))return 0;
    return (Echo*)(*e)->GetDirectBufferAddress(e,b);
}
JNIEXPORT void JNICALL Java_com_dingdong_wake_PlaybackEcho_feed(JNIEnv *e,jclass cls,jobject buf,jbyteArray arr,jint off,jint n){
    Echo *s=context(e,buf);
    if(!s||!arr||off<0||n<=0||(n&3)||off>(*e)->GetArrayLength(e,arr)-n)return;
    unsigned char *p=(unsigned char*)(*e)->GetPrimitiveArrayCritical(e,arr,0);
    if(!p)return;
    for(int i=off;i<off+n;i+=4){
        int l=(short)(p[i]|(p[i+1]<<8)),r=(short)(p[i+2]|(p[i+3]<<8));
        s->sum+=l+r;s->diff+=l-r;
        if(++s->part==3){
            s->side[s->write&MASK]=s->diff*(1.f/6.f);
            if(s->diff>12||s->diff< -12)s->stereo=1;
            s->diff=0;
            s->r[s->write++&MASK]=s->sum*(1.f/6.f);
            s->part=s->sum=0;
        }
    }
    (*e)->ReleasePrimitiveArrayCritical(e,arr,p,JNI_ABORT);
}
static void transform(Complex *x,int inverse){
    int j=0;
    for(int i=0;i<2*B;i++){
        if(j>i){Complex c=x[i];x[i]=x[j];x[j]=c;}
        int bit=B;while(j&bit){j^=bit;bit>>=1;}j^=bit;
    }
    for(int half=1,step=256;half<2*B;half*=2,step>>=1)
      for(int off=0;off<2*B;off+=half*2)
        for(int k=0;k<half;k++){
            int a=off+k,b=a+half,w=k*step;
            float r=twRe[w],im=inverse?-twIm[w]:twIm[w];
            float ar=x[b].r*r-x[b].i*im,ai=x[b].r*im+x[b].i*r;
            x[b].r=x[a].r-ar;x[b].i=x[a].i-ai;
            x[a].r+=ar;x[a].i+=ai;
        }
    if(inverse)for(int i=0;i<2*B;i++){x[i].r*=1.f/(2*B);x[i].i*=1.f/(2*B);}
}
static void sym(Complex *a){
    for(int k=1;k<B;k++){a[2*B-k].r=a[k].r;a[2*B-k].i=-a[k].i;}
}
// Give the direct path and early reflections more of the NLMS step.
// Keep total weight near P, and normalize with the same weights.
static const float weights[P]={3.3f,2.1f,1.5f,1.1f,.9f,.7f,.6f,.5f,.4f,.35f,.3f,.25f};
static void update(Echo *s,int pos){
    Adaptive *f=&s->adaptive;
    Complex a[2*B],err[2*B];float px[B+1];
    // Only the first partition and one rotating tail need constraining per block.
    int r=f->tick%P;
    // Fade back to uniform learning as the tail converges.
    float early=f->tick<250?(250-f->tick)*.004f:0.f;
    float weight[P];
    for(int j=0;j<P;j++) weight[j]=1.f+early*(weights[j]-1.f);
    // Delay tracking uses the common signal. Learn separate acoustic
    // paths for mid and side without changing stereo output to the DAC.
    int channels=s->stereo?2:1;
    for(int c=0;c<channels;c++){
        float *ref=c?s->side:s->r;
        for(int i=0;i<2*B;i++){
            a[i].r=ref[(pos-2*B+1+i+36)&MASK];a[i].i=0;
        }
        transform(a,0);
        for(int k=0;k<=B;k++)f->X[c][r][k]=a[k];
    }
    for(int k=0;k<=B;k++){
        a[k].r=a[k].i=0;px[k]=12000000.f;
    }
    for(int c=0;c<channels;c++)for(int j=0;j<P;j++){
        Complex *x=f->X[c][(r+P-j)%P],*h=f->W[c][j];
        for(int k=0;k<=B;k++){
            a[k].r+=x[k].r*h[k].r-x[k].i*h[k].i;
            a[k].i+=x[k].r*h[k].i+x[k].i*h[k].r;
            px[k]+=weight[j]*(x[k].r*x[k].r+x[k].i*x[k].i);
        }
    }
    sym(a);transform(a,1);
    float input=1,residual=1;
    for(int i=0;i<B;i++){
        float v=f->mic[i],e=v-a[B+i].r;
        err[i].r=0;err[i].i=0;err[B+i].r=e;err[B+i].i=0;
        input+=v*v;residual+=e*e;
    }
    for(int i=0;i<B;i++)f->delayed[i]=residual<input?err[B+i].r:f->mic[i];
    f->micPower=.96f*f->micPower+input;
    f->errPower=.96f*f->errPower+(residual<input?residual:input);
    transform(err,0);
    for(int k=0;k<=B;k++){
        f->power[k]=.8f*f->power[k]+.2f*px[k];
        float rate=.78f/(.7f*px[k]+.3f*f->power[k]);
        // Bound the learning step during nearby speech and quiet passages.
        float errorBin=err[k].r*err[k].r+err[k].i*err[k].i;
        if(errorBin>.004f*px[k])rate*=.004f*px[k]/errorBin;
        if(s->weak)rate*=.4f;
        err[k].r*=rate;err[k].i*=rate;
    }
    for(int c=0;c<channels;c++)for(int j=0;j<P;j++){
        Complex *x=f->X[c][(r+P-j)%P],*h=f->W[c][j];
        for(int k=0;k<=B;k++){
            h[k].r+=weight[j]*(x[k].r*err[k].r+x[k].i*err[k].i);
            h[k].i+=weight[j]*(x[k].r*err[k].i-x[k].i*err[k].r);
        }
        if(j==0||j==1+f->tick%(P-1)){
            for(int k=0;k<=B;k++)a[k]=h[k];
            sym(a);transform(a,1);
            for(int i=0;i<B;i++){a[i].i=0;a[i+B].r=0;a[i+B].i=0;}
            transform(a,0);
            for(int k=0;k<=B;k++)h[k]=a[k];
        }
    }
    f->tick++;
}

// Correlate first differences to avoid locking to bass periodicity or DC.
static float score(Echo *s,int pos,int stride){
    float xy=0,xx=1,yy=1;
    for(int i=2;i<3840;i+=stride){
        float a=s->r[(pos+i-3520)&MASK]-s->r[(pos+i-3522)&MASK];
        float b=s->near[i]-s->near[i-2];
        xy+=a*b;xx+=a*a;yy+=b*b;
    }
    return xy*xy/(xx*yy);
}
static int clean(Echo *s,short *mic){
    for(int i=0;i<3520;i++)s->near[i]=s->near[i+320];
    for(int i=0;i<320;i++)s->near[3520+i]=mic[i];
    int latest=s->write-400,oldest=s->write-28500;
    if(oldest<3520)oldest=3520;
    int p=s->read+320;
    if(p>latest||p<oldest)s->read=0;
    if(s->vote)s->vote+=320;
    if(++s->frames%10==0 && latest>=oldest){
        // Tonal passages can give a high correlation at the wrong delay.
        // Validate the delay with measured cancellation and search outside
        // the local window again if suppression stays below about 4 dB.
        Adaptive *a=&s->adaptive;
        if(a->tick>70 && a->errPower>.40f*a->micPower)s->unreliable++;
        else s->unreliable=0;
        int wide=!s->read||s->weak>=4||s->unreliable>=3||s->vote;
        if(wide)s->unreliable=0;
        int lo=wide?oldest:p-12,hi=wide?latest:p+12;
        float best=0;int pos=0;
        for(int i=lo;i<=hi;i+=wide?2:1){
            float v=score(s,i,wide?19:4);
            if(v>best){best=v;pos=i;}
        }
        int center=pos;best=0;
        for(int i=center-2;i<=center+2;i++)if(i>=oldest&&i<=latest){
            float v=score(s,i,1);if(v>best){best=v;pos=i;}
        }
        int lastVote=s->vote;s->vote=0;
        if(best>(wide?.055f:.023f)){
            int shift=pos-p;
            // Keep the learned room response across small peak fluctuations.
            int change=shift>24||shift< -24;
            if(s->read&&change){
                // Do not throw away a well-performing filter during double talk.
                if(a->tick>70&&a->errPower<.25f*a->micPower)change=0;
                else if(best<score(s,p,1)*1.2f)change=0;
            }
            if(s->read&&change&&(!lastVote||pos-lastVote>24||pos-lastVote< -24)){
                // A coincidental note match cannot reset the learned path.
                s->vote=pos;change=0;
            }
            if(!s->read||change){
                s->changes++;
                volatile unsigned char *data=(volatile unsigned char*)&s->adaptive;
                for(unsigned i=0;i<sizeof(s->adaptive);i++)data[i]=0;
                s->read=pos;p=pos;
            }
            s->weak=0;
        }else if(s->weak<10)s->weak++;
    }
    if(!s->read)return 0;
    s->read=p;
    Adaptive *f=&s->adaptive;
    for(int i=0;i<320;i++){
        float v=f->delayed[f->n];
        f->mic[f->n++]=mic[i];
        mic[i]=(short)(v>32767?32767:v< -32768?-32768:v);
        if(f->n==B){update(s,p+i);f->n=0;}
    }
    return (s->write-p)/16;
}
JNIEXPORT jint JNICALL Java_com_dingdong_wake_PlaybackEcho_filter(JNIEnv *e,jclass cls,jobject buf,jshortArray arr){
    Echo *s=context(e,buf);short mic[320];
    if(!s||!arr||(*e)->GetArrayLength(e,arr)!=320)return 0;
    (*e)->GetShortArrayRegion(e,arr,0,320,mic);
    int lag=clean(s,mic);
    if(lag)(*e)->SetShortArrayRegion(e,arr,0,320,mic);
    int score=similarity(&s->profile,mic);
    return ((s->changes&15)<<26)|((score&16383)<<12)|(lag&4095);
}
