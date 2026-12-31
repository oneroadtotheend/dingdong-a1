#include <stdio.h>
#include <fcntl.h>
#include <unistd.h>
#include <poll.h>
#include <time.h>
#include <linux/input.h>
#include <sys/prctl.h>
#include <signal.h>
static double now(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
int main(void){
 /* Do not leave a competing input reader when Android force-stops the APK. */
 pid_t parent=getppid();
 if(parent==1||prctl(PR_SET_PDEATHSIG,SIGTERM,0,0,0)<0||getppid()!=parent)return 4;
 int touch=open("/dev/input/event1",O_RDONLY|O_NONBLOCK),button=open("/dev/input/event5",O_RDONLY|O_NONBLOCK),key=open("/dev/touch_key",O_RDONLY|O_NONBLOCK);
 if(touch<0||button<0||key<0)return 1;
 setvbuf(stdout,NULL,_IOLBF,0);
 for(int i=0;i<512;i++){unsigned char b=255;if(read(key,&b,1)!=1||b==255)break;}
 struct pollfd p[2]={{touch,POLLIN,0},{button,POLLIN,0}};
 double down=0,last_track=0,last_vol=0;int held=0,long_fired=0;
 puts("READY");
 for(;;){
  if(poll(p,2,50)<0)return 2;
  if(held&&!long_fired&&now()-down>=3.0){puts("WIFI_SETUP");long_fired=1;}
  for(int i=0;i<2;i++){
   if(p[i].revents&(POLLERR|POLLHUP|POLLNVAL))return 3;
   if(!(p[i].revents&POLLIN))continue;
   struct input_event e;
   while(read(p[i].fd,&e,sizeof(e))==sizeof(e)){
    if(e.type!=EV_KEY)continue;
    double t=now();
    if(i==1&&e.code==115){
     if(e.value==1){down=t;held=1;long_fired=0;}
     if(e.value==0&&held){if(!long_fired&&t-down>=3.0)puts("WIFI_SETUP");else if(!long_fired&&t-down>=0.03&&t-down<=0.7)puts("WAKE");held=0;}
    }
    if(i!=0||e.code!=KEY_F1||e.value!=1)continue;
    for(int j=0;j<128;j++){
     unsigned char b=255;if(read(key,&b,1)!=1||b==255)break;
     if((b==0x11||b==0x12||b==0x13||b==0x14)&&t-last_track>=0.35){puts(b==0x11?"TOGGLE":b==0x12?"PREVIOUS":b==0x13?"SLEEP":"NEXT");last_track=t;}
     if((b==0x51||b==0x61)&&t-last_vol>=0.18){puts(b==0x51?"VOLUME_UP":"VOLUME_DOWN");last_vol=t;}
    }
   }
  }
 }
}