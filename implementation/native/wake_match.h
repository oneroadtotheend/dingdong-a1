/* Playback-only comparison against the three existing wake self-tests.
 * Keep a second of log-band features and no recording. */
#include "wake_features.h"
typedef struct {
    float features[50][22], last[80];
    int tick;
} ProfileState;
static float logPower(float x){
    union {float f;unsigned u;} q;
    q.f=x;
    int exp=(int)(q.u>>23)-127;
    q.u=(q.u&0x7fffff)|0x3f800000;
    float y=(q.f-1)/(q.f+1);
    return exp*.69314718f+2*y*(1+y*y*(.33333333f+.2f*y*y));
}
static int similarity(ProfileState *s,short *samples){
    float re[512],im[512];
    int j=0;
    for(int i=0;i<512;i++){
        float v=i<80?s->last[i]:i<400?samples[i-80]:0;
        re[j]=i<400?v*hann[i]:0;im[j]=0;
        int bit=256;while(j&bit){j^=bit;bit>>=1;}j^=bit;
    }
    for(int i=0;i<80;i++)s->last[i]=samples[240+i];
    for(int half=1,step=256;half<512;half*=2,step>>=1)
      for(int off=0;off<512;off+=2*half)
       for(int k=0;k<half;k++){
        int a=off+k,b=a+half,w=k*step;
        float x=twRe[w]*re[b]-twIm[w]*im[b],y=twRe[w]*im[b]+twIm[w]*re[b];
        re[b]=re[a]-x;im[b]=im[a]-y;re[a]+=x;im[a]+=y;
       }
    float *row=s->features[s->tick%50],mean=0;
    for(int k=0;k<22;k++){
        float power=0;
        for(int i=bands[k];i<bands[k+1];i++)power+=re[i]*re[i]+im[i]*im[i];
        row[k]=logPower(700000.f+power/(bands[k+1]-bands[k]));mean+=row[k];
    }
    for(int k=0;k<22;k++)row[k]-=mean/22;
    if(++s->tick<50)return 0;
    const int durations[]={29,33,36,40,45,50};
    float best=0;
    for(int m=0;m<6;m++){
        int n=durations[m];
        float sum[22],total=0,dot[3]={0};for(int i=0;i<22;i++)sum[i]=0;
        for(int t=0;t<36;t++){
            int at=(s->tick-n+(t*(n-1)+17)/35)%50;
            const float *x=s->features[at];
            for(int k=0;k<22;k++){
                float a=x[k];int idx=t*22+k;
                sum[k]+=a;total+=a*a;
                dot[0]+=a*wakeProfiles[idx];
                dot[1]+=a*wakeProfiles[792+idx];
                dot[2]+=a*wakeProfiles[1584+idx];
            }
        }
        for(int k=0;k<22;k++)total-=sum[k]*sum[k]/36;
        if(total<100)continue;
        for(int i=0;i<3;i++)if(dot[i]>0){
            float corr=dot[i]*dot[i]/total;
            if(corr>best)best=corr;
        }
    }
    return (int)(10000*best);
}
