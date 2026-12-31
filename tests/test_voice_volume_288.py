"""Run production parser, hold guard and LEVEL command with an in-memory audio daemon."""
import subprocess, tempfile
from pathlib import Path
root = Path(__file__).resolve().parents[1] / "implementation"
brain = (root / "NativeBrain.java").read_text()
music = (root / "LocalMusicController.java").read_text()
def part(s, a, b):
    i=s.index(a)
    return s[i:s.index(b, i)]
code = """
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.*;
import java.io.*;
class Check {
 static class NativeBrain {
 """+part(brain, "public static final class Answer", "private final Context")+part(brain, "private static String normalize", "public Answer answer(")+"""
 }
 NativeBrain brain=new NativeBrain();
 class Host {
  String request; boolean reject;
  void log(String msg){}
  String command(int p, String cmd, int t){request=cmd;return reject?"NO":"OK";}
 }
 int level=2, resumed=0;
 boolean paused=false;
 String state="playing", selectedTrack="a";
 long positionMs=3100; Object worker=new Object();
 Host host=new Host();
 AtomicInteger generation=new AtomicInteger(0);
 boolean interrupt(){generation.incrementAndGet();worker=null;paused=false;state="idle";return true;}
 void rememberHeld(){} void save(){}
 """+part(music, "private int voiceHold=", "private volatile String castFormat") +part(music,'private synchronized void voiceVolume','public void voice(')+"""
 void action(String action)throws Exception {
  if(action.equals("RESUME")){resumed++;paused=false;state="playing";return;}
 """+part(music,'if("VOLUME_UP".equals(action)||',' NativeMusicSources musicSources()')+"""
 void test()throws Exception {
  String[] up={"声音再大一些。","音量调高一点","把音量调大","麻烦你把声音调大","再大一点","叮咚叮咚，帮我提高音量。","大声一点","把音乐的声音调大点","音量加一档","把音量调大一点点","把声音再调大一下","调大音量"};
  String[] down={"声音小一点","调低音量","请你把音量调低一点","声音再小一些","再小声一点","小点儿","音量减一档","调低一点音量","降低声音","音量调小一些"};
  for(String s:up){NativeBrain.Answer a=brain.musicAnswer(s);assert a!=null&&"VOLUME_UP".equals(a.action):s;}
  for(String s:down){NativeBrain.Answer a=brain.musicAnswer(s);assert a!=null&&"VOLUME_DOWN".equals(a.action):s;}
  for(String s:new String[]{"播放声音大一点","音量是多少","不要把音量调大","你听到声音了吗","暂停播放","闹钟的音量调大","继续播放","播放周杰伦的简单爱"}){
   NativeBrain.Answer a=brain.musicAnswer(s);assert a==null||!"local-volume".equals(a.route):s;
  }
  bookmarkForVoice();voiceVolume(brain.musicAnswer(up[0]));
  assert level==3&&"LEVEL 3".equals(host.request)&&resumed==1&&positionMs==3100;
  paused=true;state="paused";bookmarkForVoice();voiceVolume(brain.musicAnswer(down[0]));
  assert level==2&&resumed==1&&"LEVEL 2".equals(host.request);
  state="playing";paused=false;bookmarkForVoice();interrupt();voiceVolume(brain.musicAnswer(up[0]));
  assert resumed==1;
  state="playing";paused=false;bookmark();voiceVolume(brain.musicAnswer(down[0]));assert resumed==1;
  level=16;voiceVolume(brain.musicAnswer(up[0]));assert level==16;
  level=0;voiceVolume(brain.musicAnswer(down[0]));assert level==0;
  level=3;state="playing";paused=false;bookmarkForVoice();host.reject=true;
  try{voiceVolume(brain.musicAnswer(up[0]));throw new AssertionError();}catch(IOException expected){}
  assert level==3&&resumed==2;
  System.out.println("PASS volume phrases, negative examples, LEVEL acknowledgement, limits, resume, manual pause, cancellation, alarm");
 }
 public static void main(String[] args)throws Exception{new Check().test();}
}
"""
with tempfile.TemporaryDirectory() as d:
    Path(d,"Check.java").write_text(code)
    subprocess.run(["javac","-encoding","UTF-8","Check.java"],cwd=d,check=True)
    subprocess.run(["java","-ea","Check"],cwd=d,check=True)
