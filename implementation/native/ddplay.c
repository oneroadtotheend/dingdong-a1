/*
 * ddplay - 叮咚 A1 自研音频底座（阶段 1）
 *
 * 设计原则：
 *   1. 彻底绕开 Android 音频框架（不用 AudioTrack / MediaPlayer / setMode）。
 *      这台全志 R16 / Android 4.4 上那套框架会卡死、会 finalize 超时杀进程。
 *   2. root + tinyalsa 直写 card1/dev0，48k/16bit/stereo（format=0 已验证可写）。
 *   3. 常驻进程独占声卡：谁要出声都通过它，不会再有"谁把谁打断"的问题。
 *
 * 所有 syscall 都用 micbridge 已验证过的编号：
 *   read=3 write=4 open=5 close=6 gettimeofday=78 nanosleep=162
 *   socket=281 bind=282 listen=284 accept=285 setsockopt=294
 * 不依赖 libc（用 -nostdlib 链接，只动态依赖 libtinyalsa.so）。
 *
 * 协议（127.0.0.1:17778，每行一条命令，\n 结尾）：
 *   PING            -> PONG
 *   VOL <0..9>      -> OK          软件衰减，最高不超过原始PCM电平
 *   ACK             -> OK          播内置提示音（/data/local/tmp/ack48.pcm）
 *   PLAYF <path> -> OK          播 48k/2ch/s16 裸 PCM 文件
 *   PAUSE / RESUME  -> OK          暂停或恢复（暂停时释放声卡）
 *   STATUS          -> IDLE / PLAYING / PAUSED
 *   STOP            -> OK          打断当前播放
 *   QUIT            -> BYE         退出
 */
typedef unsigned int u32; typedef int s32; typedef unsigned short u16; typedef unsigned char u8;

struct pcm;
struct pcm_config {
    unsigned int channels, rate, period_size, period_count;
    int format;
    unsigned int start_threshold, stop_threshold, silence_threshold;
    int avail_min;
};
extern struct pcm *pcm_open(unsigned int card, unsigned int device, unsigned int flags, struct pcm_config *config);
extern int pcm_write(struct pcm *pcm, const void *data, unsigned int count);
extern int pcm_close(struct pcm *pcm);
extern int pcm_is_ready(struct pcm *pcm);
extern const char *pcm_get_error(struct pcm *pcm);

struct mixer; struct mixer_ctl;
extern struct mixer *mixer_open(unsigned int card);
extern void mixer_close(struct mixer *m);
extern struct mixer_ctl *mixer_get_ctl(struct mixer *m, unsigned int id);
extern int mixer_ctl_set_value(struct mixer_ctl *c, unsigned int id, int value);

/* ---- ARM EABI raw syscalls（与 micbridge.c 完全一致）---- */
static long sc1(long n, long a){register long r0 __asm__("r0")=a;register long r7 __asm__("r7")=n;__asm__ volatile("svc 0":"+r"(r0):"r"(r7):"memory");return r0;}
static long sc2(long n, long a, long b){register long r0 __asm__("r0")=a;register long r1 __asm__("r1")=b;register long r7 __asm__("r7")=n;__asm__ volatile("svc 0":"+r"(r0):"r"(r1),"r"(r7):"memory");return r0;}
static long sc3(long n, long a, long b, long c){register long r0 __asm__("r0")=a;register long r1 __asm__("r1")=b;register long r2 __asm__("r2")=c;register long r7 __asm__("r7")=n;__asm__ volatile("svc 0":"+r"(r0):"r"(r1),"r"(r2),"r"(r7):"memory");return r0;}
static long sc4(long n, long a, long b, long c, long d){register long r0 __asm__("r0")=a;register long r1 __asm__("r1")=b;register long r2 __asm__("r2")=c;register long r3 __asm__("r3")=d;register long r7 __asm__("r7")=n;__asm__ volatile("svc 0":"+r"(r0):"r"(r1),"r"(r2),"r"(r3),"r"(r7):"memory");return r0;}
static long sc5(long n, long a, long b, long c, long d, long e){register long r0 __asm__("r0")=a;register long r1 __asm__("r1")=b;register long r2 __asm__("r2")=c;register long r3 __asm__("r3")=d;register long r4 __asm__("r4")=e;register long r7 __asm__("r7")=n;__asm__ volatile("svc 0":"+r"(r0):"r"(r1),"r"(r2),"r"(r3),"r"(r4),"r"(r7):"memory");return r0;}
static void wstr(const char*s,unsigned long n){sc3(4,2,(long)s,n);}
static unsigned long slen(const char*s){volatile const char*p=s;unsigned long n=0;while(*p){n++;p++;}return n;}
static void ps(const char*s){wstr(s,slen(s));}
static void pn(long v){char b[24];int i=0;if(v<0){wstr("-",1);v=-v;}if(v==0){wstr("0",1);return;}while(v>0){b[i++]=(char)('0'+v%10);v/=10;}while(i>0){i--;wstr(&b[i],1);}}
static void naps(long ms){long ts[2];ts[0]=ms/1000;ts[1]=(ms%1000)*1000000L;sc2(162,(long)ts,0);}
static void timestamp(void){
    /* 精度只要到秒，直接把 epoch 秒截成 hh:mm:ss，用减法避免 32 位除法依赖 libgcc */
    long tv[2]={0,0}; sc2(78,(long)tv,0);
    long t=tv[0]+8*3600;
    t = t % 86400;
    if(t<0) t+=86400;
    int h=0,m=0,s=0;
    while(t>=3600){t-=3600;h++;}
    while(t>=60){t-=60;m++;}
    s=(int)t;
    char b[10]; b[0]='0'+h/10;b[1]='0'+h%10;b[2]=':';b[3]='0'+m/10;b[4]='0'+m%10;b[5]=':';b[6]='0'+s/10;b[7]='0'+s%10;b[8]=' ';b[9]=0;
    wstr(b,9);
}
static void logline(const char*s){timestamp();ps(s);ps("\n");}

#define PORT 17778
#define MAXBUF 16384 /* bounded streaming buffer, independent of duration */

static u8 buf[MAXBUF];
static int software_volume = 31; /* Unity ceiling: never amplify tested speech. */
static struct pcm *pp;
static struct pcm_config cfg;


/* libgcc 的 __aeabi_idiv0 引用 raise，我们不会除零，给个空桩 */
int raise(int sig){ (void)sig; return 0; }

__asm__(".global _start\n_start:\n ldr r0,[sp]\n add r1,sp,#4\n bl main\n mov r7,#1\n svc 0\n");

static int open_dac(void){
    if (pp) return 0;
    cfg.channels=2; cfg.rate=48000; cfg.period_size=1024; cfg.period_count=4;
    cfg.format=0;  /* S16_LE */
    cfg.start_threshold=0; cfg.stop_threshold=0; cfg.silence_threshold=0; cfg.avail_min=0;
    pp = pcm_open(1,0,0,&cfg);
    if (!pp || !pcm_is_ready(pp)) {
        ps("dac open FAIL: "); if(pp) ps(pcm_get_error(pp)); ps("\n");
        if (pp){pcm_close(pp);pp=0;}
        return -1;
    }
    logline("card1 I2S0 open 48000/2ch/S16 ok");
    return 0;
}
static void close_dac(void){
    if(pp){pcm_close(pp);pp=0;}
}

static void set_vol(int v){
    if(v < 0) v = 0;
    if(v > 31) v = 31;
    software_volume = v;
    ps("software volume=");pn(v);ps("/31 (unity ceiling)\n");
}

/* Single-owner event loop: controls are serviced between bounded PCM writes. */
static int input_fd=-1, reply_fd=-1, paused=0;
static unsigned long played_blocks=0;
static int streaming=0,pending=0;
static long last_data=0;
static long remaining=0;
static long seconds_now(void){long tv[2]={0,0};sc2(78,(long)tv,0);return tv[0];}
struct pollfd { int fd; short events, revents; };
static int readable(int fd,int ms){
    struct pollfd p; p.fd=fd;p.events=1;p.revents=0;
    long r=sc3(168,(long)&p,1,ms);
    return r>0 && (p.revents & (1|8|16));
}
static int send_line(int c,const char*s){
    /* MSG_NOSIGNAL: a disconnected caller must not kill the daemon. */
    unsigned long n=slen(s),off=0;
    while(off<n){long r=sc4(289,c,(long)(s+off),n-off,0x4000);if(r<=0)return -1;off+=r;}
    return 0;
}
static void finish_play(const char *result){
    close_dac();
    if(input_fd>=0){sc1(6,input_fd);input_fd=-1;}
    if(reply_fd>=0){send_line(reply_fd,result);sc1(6,reply_fd);reply_fd=-1;}
    paused=0;streaming=0;pending=0;
}
static int begin_play(const char *path,int client){
    if(input_fd>=0){send_line(client,"ERR BUSY\n");return 0;}
    /* O_NONBLOCK prevents a FIFO path from stalling the control loop. */
    long fd=sc3(5,(long)path,2048,0);
    if(fd<0){send_line(client,"ERR\n");return 0;}
    /* Only seekable local files are accepted, not pipes or devices. */
    long size=sc3(19,fd,0,2);
    if(size<=0 || (size&3) || sc3(19,fd,0,0)!=0){sc1(6,fd);send_line(client,"ERR\n");return 0;}
    if(open_dac()!=0){sc1(6,fd);send_line(client,"ERR\n");return 0;}
    input_fd=(int)fd;reply_fd=client;paused=0;played_blocks=0;
    logline("stream started card1");return 1;
}
static int begin_stream(int c,const char *size){
    long total=0;while(*size){if(*size<'0'||*size>'9'||total>18000000){send_line(c,"ERR SIZE\n");return 0;}total=total*10+(*size++-'0');}
    if(total<=0||total>172800000||(total&3)){send_line(c,"ERR SIZE\n");return 0;}
    if(input_fd>=0){send_line(c,"ERR BUSY\n");return 0;}
    int dup=(int)sc1(41,c);
    if(dup<0){send_line(c,"ERR\n");return 0;}
    if(open_dac()!=0){sc1(6,dup);send_line(c,"ERR\n");return 0;}
    remaining=total;input_fd=dup;reply_fd=c;streaming=1;pending=0;paused=0;last_data=seconds_now();
    send_line(c,"READY\n");return 1;
}
static int begin_live(int client){
    if(input_fd>=0){send_line(client,"ERR BUSY\n");return 0;}
    int duplicate=(int)sc1(41,client);
    if(duplicate<0){send_line(client,"ERR\n");return 0;}
    if(open_dac()!=0){sc1(6,duplicate);send_line(client,"ERR\n");return 0;}
    input_fd=duplicate;reply_fd=client;streaming=1;remaining=-1;pending=0;paused=0;last_data=seconds_now();
    send_line(client,"READY\n");return 1;
}
static void play_step(void){
    if(input_fd<0 || paused)return;
    long limit=8192-pending;if(streaming&&remaining>=0&&remaining<limit)limit=remaining;
    long n=limit?sc3(3,input_fd,(long)(buf+pending),limit):0;
    if(streaming&&n>0&&remaining>=0)remaining-=n;
    if(streaming&&n==0&&remaining>0){finish_play("ERR SHORT\n");return;}
    if(streaming && n==-11){if(seconds_now()-last_data>30)finish_play("ERR TIMEOUT\n");else naps(2);return;}
    if(n>0 && streaming){last_data=seconds_now();n+=pending;pending=n&3;n&=~3;if(!n)return;}

    if(n==-4)return; /* EINTR */
    if(n<0 || (n&3)){finish_play("ERR\n");return;}
    if(n==0){
        if(pending){finish_play("ERR ALIGNMENT\n");return;}
        for(int i=0;i<16384;i++)buf[i]=0;
        if(pcm_write(pp,buf,16384)!=0){finish_play("ERR\n");return;}
        naps(120);finish_play("OK\n");logline("stream EOF");return;
    }
    if(software_volume<31){short *v=(short*)buf;for(long i=0;i<n/2;i++)v[i]=(short)(((int)v[i]*software_volume)/31);}
    if(pcm_write(pp,buf,n)!=0){finish_play("ERR\n");return;}
    if(streaming && pending)for(int i=0;i<pending;i++)buf[i]=buf[n+i];
    played_blocks++;
}
static int same(const char*a,const char*b){while(*a && *a==*b){a++;b++;}return *a==*b;}
static int prefix(const char*a,const char*b){while(*b){if(*a++!=*b++)return 0;}return 1;}
static int read_command(int c,char*line){
    /* One bounded 200ms budget even for a slow or partial client. */
    sc3(55,c,4,2048); /* F_SETFL O_NONBLOCK */
    int ln=0;
    for(int tries=0;tries<20;tries++){
        for(;;){char ch;long r=sc3(3,c,(long)&ch,1);
            if(r==1){if(ch=='\n'){line[ln]=0;return ln>0;}if(ch=='\r')continue;
                if(ln>=510)return 0;line[ln++]=ch;continue;}
            if(r==0 || (r<0 && r!=-11 && r!=-4))return 0;
            break;
        }
        naps(10);
    }
    return 0;
}

int main(int argc,char**argv){
    int port=PORT;
    if(argc>1){port=0;const char*p=argv[1];while(*p>='0'&&*p<='9'){port=port*10+(*p-'0');p++;}}
    logline("ddplay start");

    int ls=(int)sc3(281,2,1,0);   /* socket */
    if(ls<0){logline("socket fail");return 1;}
    int one=1; sc5(294,ls,1,2,(long)&one,4);  /* SO_REUSEADDR */
    struct {u16 family;u16 port;u32 addr;u8 zero[8];} sa;
    u8*pb=(u8*)&sa; int i; for(i=0;i<(int)sizeof(sa);i++)pb[i]=0;
    sa.family=2; sa.port=((port&0xff)<<8)|((port>>8)&0xff); sa.addr=0x0100007fu;
    if(sc3(282,ls,(long)&sa,sizeof(sa))!=0){logline("bind fail");return 2;}
    if(sc3(284,ls,2,0)!=0){logline("listen fail");return 3;}
    ps("listening ");pn(port);ps("\n");

    set_vol(31);   /* Match the user-confirmed card1 speech test, no amplification. */

    for(;;){
        if(readable(ls,input_fd>=0 && !paused ? 0 : -1)){
            int c=(int)sc3(285,ls,0,0);
            if(c>=0){
                char line[512];int retained=0;
                if(!read_command(c,line))send_line(c,"ERR\n");
                else if(same(line,"PING"))send_line(c,"PONG\n");
                else if(same(line,"STATUS"))send_line(c,input_fd<0?"IDLE\n":paused?"PAUSED\n":"PLAYING\n");
                else if(prefix(line,"LEVEL ")){
                    int v=0,valid=1;const char *q=line+6;if(!*q)valid=0;
                    while(*q){if(*q<'0'||*q>'9'||v>31){valid=0;break;}v=v*10+(*q++-'0');}
                    if(!valid||v>31)send_line(c,"ERR\n");else{set_vol(v);send_line(c,"OK\n");}
                }
                else if(prefix(line,"VOL ") && line[4]>='0' && line[4]<='9' && line[5]==0){set_vol((line[4]-'0')*7);send_line(c,"OK\n");}
                else if(same(line,"STREAM_LIVE"))retained=begin_live(c);
                else if(prefix(line,"STREAM "))retained=begin_stream(c,line+7);
                else if(same(line,"ACK"))retained=begin_play("/data/local/tmp/ack48.pcm",c);
                else if(prefix(line,"PLAYF "))retained=begin_play(line+6,c);
                else if(same(line,"STOP")){finish_play("ERR STOPPED\n");send_line(c,"OK\n");logline("stream stopped");}
                else if(same(line,"PAUSE")){
                    if(input_fd<0)send_line(c,"ERR IDLE\n");
                    else {paused=1;close_dac();send_line(c,"OK\n");}
                }
                else if(same(line,"RESUME")){
                    if(input_fd<0)send_line(c,"ERR IDLE\n");
                    else if(paused && open_dac()!=0){finish_play("ERR\n");send_line(c,"ERR\n");}
                    else {paused=0;last_data=seconds_now();send_line(c,"OK\n");}
                }
                else if(same(line,"QUIT")){finish_play("ERR STOPPED\n");send_line(c,"BYE\n");sc1(6,c);sc1(6,ls);return 0;}
                else send_line(c,"ERR\n");
                if(!retained)sc1(6,c);
            }
        }
        play_step();
    }
    return 0;
}
