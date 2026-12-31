package com.dingdong.wake;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig;
import com.k2fsa.sherpa.onnx.KeywordSpotterResult;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 叮咚唤醒：常驻前台服务，从 micbridge(127.0.0.1:17777) 取 16k PCM，
 * 用 sherpa-onnx KWS（叮咚叮咚）做唤醒。
 *
 * v2.1.0 起（阶段2，自研闭环）：命中后不再 POST 小智 8080，改走本地闭环：
 *   1) TCP 通知 root 音频底座 ddplay(127.0.0.1:17778) 播提示音（绕开会卡死的 AudioTrack）；
 *   2) 从 micbridge 音频流录制用户指令到 16k/mono/s16 PCM 文件，VAD 静音结束；
 *   3) 录音文件落盘后交由后续阶段（阶段3 接大脑）处理。
 * 全程不依赖小智 App，不碰 Android 音频框架。
 */
public class WakeService extends Service {
    public static final String TAG = "DDWake";
    public static final String ACTION_CMD = "com.dingdong.wake.CMD";
    public static final String ACTION_UI = "com.dingdong.wake.UI";

    private static final int PORT_MIC = 17777;
    private static final int PORT_DDPLAY = 17778;   // root 音频底座 ddplay
    private static final int PORT_AUDIOCTL = 17779; // root 半双工音频守护
    // 阶段2：录音参数
    private static final int REC_MAX_MS = 12000;     // 单轮最长录音 12s
    private static final double REC_VOICE_DB = -60.0; // 判定"有人在说话"的电平门限
    private static final int NOTIF_ID = 1;
    private static final String KW_VERSION = "v1";
    private static final String[] SELFTESTS = {}; // Personal wake recordings are not distributed.

    // ---- 给界面/日志看的静态状态 ----
    static volatile String sEngine = "未启动";
    static volatile boolean sReady = false;
    static volatile boolean sMicOn = false;
    static volatile int sMicReconnects = 0;
    static volatile String sLastHit = "-";
    static volatile String sLastTrigger = "-";
    static volatile int sHits = 0;
    static volatile int sDrops = 0;
    static volatile int sQueue = 0;
    static volatile float sRmsDb = -99f;
    static volatile float sGain = 1f;
    static volatile float sDecodeMs = 0f;
    static volatile long sLoadMs = 0;
    static volatile boolean sSelftestDone = false;
    private static final List<String> sLogLines = new ArrayList<String>();
    private static final Object LOG_LOCK = new Object();
    private static volatile File sLogFile;

    // ---- 服务实例状态 ----
    private volatile boolean started = false;
    private volatile boolean serviceOn = false;
    private volatile int gen = 0;
    private volatile KeywordSpotter spotter;
    private volatile OnlineStream stream;
    private volatile Socket micSocket;
    private volatile Thread loaderT, readerT, decoderT;
    private final java.util.concurrent.ArrayBlockingQueue<short[]> queue =
            new java.util.concurrent.ArrayBlockingQueue<short[]>(300);
    private PowerManager.WakeLock wakeLock;
    private LocalMusicController nativeMusic;
    private volatile NativeAlarms alarms;
    private NativeDlna nativeDlna;
    private NativeWifiSetup nativeWifiSetup;
    private NativeAdminServer nativeAdmin;
    private final NativeRuntime runtime=new NativeRuntime();
    private volatile NativeBrain nativeBrain;
    private volatile NativeXiaozhi nativeXiaozhi;
    private NativeWakeReply nativeWakeReply;
    private final Object nativeLock = new Object();

    // ---- 阶段2：本地录音状态（只在 decoder 线程内访问，命中线程用 volatile 标志通知）----
    private volatile boolean sessionBusy = false;
    // A round owns its recording and reply until superseded. Serialize cloud file
    // writes, but never hold this lock in the live keyword decoder.
    private final Object voiceIO = new Object();
    private volatile File pendingVoice;
    private volatile boolean waitingVoice;
    private synchronized void claimReply(File file) throws InterruptedException {
        if (pendingVoice != file || nativeWifiSetup.active()) throw new InterruptedException("old voice round");
        waitingVoice=false;
    }
    private synchronized void revokeVoice() {
        waitingVoice=false;
        pendingVoice=null;
        if(nativeXiaozhi!=null)nativeXiaozhi.cancel();
    }
    private volatile boolean recHeardVoice = false;
    private volatile long resumeKwsAt = 0;
    private volatile boolean recActive = false;   // 是否正在录音
    private volatile boolean recStopReq = false;  // 请求停止（STOP 命令/服务关闭）
    private FileOutputStream recOut = null;
    private File recFile = null;
    private long recStartMs = 0;
    private int recFrames = 0;
    private volatile boolean platformVadAvailable;
    private RecordingEndpoint recordEndpoint;
    private int recVadSpeechFrames, recVadTotalFrames;
    private long recFirstFrameMs = 0;
    private static volatile String sLastRec = "-";

    // ---------------- 生命周期 ----------------

    @Override
    public void onCreate() {
        super.onCreate();
        sLogFile = new File(getFilesDir(), "wake.log");
        ensureForeground();
        nativeWifiSetup=new NativeWifiSetup(this,new NativeWifiSetup.Listener(){
            public void log(String message){WakeService.log(message);}
            public void begin(){revokeVoice();if(nativeMusic!=null)nativeMusic.interrupt();stopRecord("wifi-setup");sessionBusy=true;audioCtl("CAP_STOP");playDdplay("ACK");audioCtl("CAP_START");}
            public void end(){queue.clear();resumeKwsAt=SystemClock.elapsedRealtime()+1500;sessionBusy=false;}
        });
        initializeNative();
        try{nativeAdmin=new NativeAdminServer(this,new NativeAdminServer.Host(){
            public org.json.JSONObject xiaozhi(String route,org.json.JSONObject body)throws Exception{if(route.startsWith("/api/wake-reply/")){if(nativeWakeReply==null)throw new NativeSettings.Invalid(503,"唤醒回复未就绪");return nativeWakeReply.web(route,body);}if(nativeXiaozhi==null)throw new NativeSettings.Invalid(503,"小智客户端未就绪");return nativeXiaozhi.web(route,body);}
            public void log(String message){WakeService.log(message);}
            public void apply(org.json.JSONObject config)throws Exception{applyNativeSettings(config);}
            public org.json.JSONObject status()throws Exception{return nativeWebStatus();}
            public NativeMusicSources musicSources()throws Exception{
                if(nativeMusic==null)throw new NativeSettings.Invalid(503,"音乐服务未就绪");
                return nativeMusic.musicSources();
            }
            public org.json.JSONObject upload(String name,java.io.InputStream input,int size)throws Exception{if(nativeMusic==null)throw new NativeSettings.Invalid(503,"播放器未就绪");return nativeMusic.upload(name,input,size);}
            public org.json.JSONObject music(String route,org.json.JSONObject body)throws Exception{
                if("/api/alarms".equals(route)){
                    if(alarms==null)throw new NativeSettings.Invalid(503,"闹钟服务未就绪");
                    return alarms.web(body);
                }
                if(nativeMusic==null)throw new NativeSettings.Invalid(503,"本机播放器未就绪");return nativeMusic.web(route,body);}
        });}catch(Exception error){log("本机网页初始化失败 "+error.getClass().getSimpleName());}
    }

    private void initializeNative() {
        try {
            org.json.JSONObject config = new NativeSettings(this).read();
            File roots = new File(getFilesDir(),"native-trust-ca.pem");
            copyAsset("wake-wozai48.pcm",new File(getFilesDir(),"wake-wozai48.pcm"));
            copyAsset("music-error48.pcm",new File(getFilesDir(),"music-error48.pcm"));
            copyAsset("trust-ca.pem",roots);NativeHttp.trust(roots);
            LocalMusicController.Host nativeHost = new LocalMusicController.Host(){
                public void log(String message){WakeService.log(message);}
                public void setupWifi(){nativeWifiSetup.toggle();}
                public String command(int port,String request,int timeout)throws Exception{return nativeCommand(port,request,timeout);}
                public void factoryWake(){
                    new Thread(new Runnable(){public void run(){
                        if(nativeMusic!=null && nativeMusic.factoryListening() && !sessionBusy)
                            onHit("叮咚叮咚",sRmsDb,sGain,0);
                    }},"a1-factory-hit").start();
                }
                public void wake(){if(alarms!=null&&alarms.dismiss())return;new Thread(new Runnable(){public void run(){localLoop("local-key");}},"a1-local-key-wake").start();}
            };
            nativeMusic = new LocalMusicController(this,nativeHost,config);
            try{alarms=new NativeAlarms(this,nativeMusic,nativeHost);}
            catch(Exception e){log("本机闹钟启动失败 "+e.getClass().getSimpleName());}
            try{nativeDlna=new NativeDlna(this,nativeMusic,nativeHost);}catch(Exception e){log("本机DLNA启动失败 "+e.getClass().getSimpleName());}
            nativeBrain = new NativeBrain(this,config,nativeMusic);
            nativeXiaozhi = new NativeXiaozhi(this);
            nativeWakeReply = new NativeWakeReply(this);
            log("本机音乐、按键与可选小智客户端已就绪");
        } catch(Throwable error) {log("本机迁移初始化失败 "+error.getClass().getSimpleName());}
    }

    private synchronized void applyNativeSettings(org.json.JSONObject config)throws Exception{
        prefs(this).edit().putString("backendUrl",config.getString("backendUrl")).putString("deviceToken",config.getString("deviceToken")).commit();
        if(nativeMusic==null){initializeNative();return;}
        nativeMusic.updateLibrary(config);nativeBrain=new NativeBrain(this,config,nativeMusic);
    }

    private org.json.JSONObject nativeWebStatus()throws Exception{
        org.json.JSONObject status=new org.json.JSONObject().put("service","ready").put("version",getPackageManager().getPackageInfo(getPackageName(),0).versionName).put("device_status",statusText(this)).put("music",nativeMusic==null?"未就绪":nativeMusic.status()).put("wifi_setup",nativeWifiSetup==null?"未就绪":nativeWifiSetup.status()).put("active_llm_model",nativeBrain==null?"":nativeBrain.configuredModel()).put("active_backend_url",nativeBrain==null?"":nativeBrain.configuredBackend());
        String mode=nativeWifiSetup!=null&&nativeWifiSetup.active()?"wifi_configuring":!sessionBusy&&nativeMusic!=null&&!nativeMusic.transportState().equals("STOPPED")?nativeMusic.transportState().toLowerCase(Locale.US):"";
        if(nativeXiaozhi!=null){status.put("xiaozhi",nativeXiaozhi.status());if(nativeXiaozhi.enabled()){status.put("active_llm_model","小智云端智能体");status.put("active_backend_url","小智云端：识别、对话、合成");}}
        status.put("runtime",runtime.snapshot(mode));if(nativeMusic!=null)status.put("player",nativeMusic.details());
        File last=new File(getFilesDir(),"native-last-round.json");if(last.isFile())try{status.put("last_voice",new org.json.JSONObject(readText(last)));}catch(Exception ignored){}return status;
    }

    private String nativeCommand(int port,String command,int timeout)throws Exception {
        Socket socket=new Socket();
        try{socket.connect(new InetSocketAddress("127.0.0.1",port),1000);socket.setSoTimeout(timeout);
            socket.getOutputStream().write((command+"\n").getBytes("US-ASCII"));
            java.io.BufferedReader reader=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),"US-ASCII"));
            String reply=reader.readLine();if(reply==null)throw new java.io.EOFException("audio control closed");return reply.trim();
        }finally{socket.close();}
    }

    private void ensureForeground() {
        if (started) return;
        started = true;
        try {
            Notification n = buildNotification();
            startForeground(NOTIF_ID, n);
        } catch (Throwable t) {
            Log.w(TAG, "startForeground failed: " + t);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ddwake");
            wakeLock.acquire();
        } catch (Throwable t) {
            Log.w(TAG, "wakelock failed: " + t);
        }
    }

    private Notification buildNotification() {
        Intent it = new Intent(this, MainActivity.class);
        it.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, it, 0);
        String txt = sReady ? "正在监听「叮咚叮咚」" : (sEngine == null ? "启动中…" : sEngine);
        Notification.Builder b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now);
        b.setContentTitle("叮咚唤醒");
        b.setContentText(txt);
        b.setContentIntent(pi);
        return b.getNotification();
    }

    private void refreshNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureForeground();
        String cmd = null;
        if (intent != null) {
            cmd = intent.getStringExtra("cmd");
            if (cmd == null) cmd = intent.getAction();
        }
        try {
            if(NativeAlarms.FIRE.equals(cmd)){
                if(alarms!=null)alarms.tick(false);
                ensureEngine();
                return START_STICKY;
            }
            if ("stop".equals(cmd)) {
                shutdown();
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            } else if ("detect_only".equals(cmd)) {
                boolean enabled = intent.getBooleanExtra("enabled", true);
                prefs(this).edit().putBoolean("detectOnly", enabled).commit();
                log("DETECT_ONLY=" + enabled + " (no playback/record/upload on hit)");
                ensureEngine();
            } else if ("set_backend".equals(cmd)) {
                String url = intent.getStringExtra("url");
                String token = intent.getStringExtra("token");
                if (url == null || !url.startsWith("http://") || url.matches(".*\\s.*")) {
                    log("SET_BACKEND rejected: invalid url");
                } else if (token == null || token.length() < 16) {
                    log("SET_BACKEND rejected: invalid token length");
                } else {
                    if(nativeAdmin!=null)nativeAdmin.backend(url,token);else applyNativeSettings(new NativeSettings(this).backend(url,token));
                    log("语音服务连接配置已更新");
                }
            } else if ("probe_stall".equals(cmd)) {
                if (!prefs(this).getBoolean("detectOnly", false) || sMicOn || sessionBusy) {
                    log("STALL_PROBE rejected: requires detect-only, disconnected mic, idle session");
                } else {
                    sessionBusy = true;
                    startRecord();
                    log("STALL_PROBE started without capture/playback/network");
                }
            } else if ("trigger".equals(cmd)) {
                log("手动触发（本地闭环）");
                new Thread(new Runnable() {
                    public void run() {
                        localLoop("manual");
                    }
                }, "ddwake-trigger").start();
            } else if ("wifi_setup".equals(cmd)) {
                nativeWifiSetup.toggle();
            } else if ("wifi_cancel".equals(cmd)) {
                nativeWifiSetup.cancel();
            } else if ("wifi_status".equals(cmd)) {
                log("本地配网状态="+nativeWifiSetup.status());
            } else if ("native_action".equals(cmd)) {
                final String action=intent.getStringExtra("action");
                new Thread(new Runnable(){public void run(){try{if(nativeMusic!=null)nativeMusic.action(action);}catch(Exception e){log("本机控制失败 "+e.getClass().getSimpleName());}}},"a1-native-control").start();
            } else if ("native_text".equals(cmd)) {
                final String text=intent.getStringExtra("text");
                final boolean simulateWake=intent.getBooleanExtra("simulate_wake",false);
                new Thread(new Runnable(){public void run(){
                    synchronized(WakeService.this){if(sessionBusy)return;sessionBusy=true;}
                    try{
                        // The existing text diagnostic can also exercise the real wake bookmark.
                        if(simulateWake&&!interruptMusicBeforeWake())return;
                        exchangeNativeText(text);
                    }catch(Throwable error){log("本机文本测试失败 "+error.getClass().getSimpleName());}
                    finally{audioCtl("CAP_START");queue.clear();resumeKwsAt=SystemClock.elapsedRealtime()+1000;sessionBusy=false;}
                }},"a1-native-text").start();
            } else if ("lan_test".equals(cmd)) {
                log("LAN_TEST 手动后端闭环");
                new Thread(new Runnable() {
                    public void run() {
                        synchronized (WakeService.this) {
                            if (sessionBusy) { log("LAN_TEST rejected: session busy"); return; }
                            sessionBusy = true;
                        }
                        File dir = new File(getFilesDir(), "rec");
                        File[] list = dir.listFiles();
                        File latest = null;
                        if (list != null) {
                            for (File f : list) {
                                if (f.isFile() && f.getName().endsWith(".pcm") && f.length() > 32000
                                        && (latest == null || f.lastModified() > latest.lastModified())) latest = f;
                            }
                        }
                        if (latest == null) {
                            latest = new File(getFilesDir(), "lan_test_16k.pcm");
                            byte[] pcm = new byte[16000 * 2];
                            for (int i = 0; i < 16000; i++) {
                                short v = (short) (Math.sin(i * 0.05) * 300);
                                pcm[2 * i] = (byte) (v & 0xff);
                                pcm[2 * i + 1] = (byte) ((v >> 8) & 0xff);
                            }
                            try {
                                FileOutputStream fo = new FileOutputStream(latest);
                                fo.write(pcm);
                                fo.close();
                            } catch (Throwable t) {
                                log("LAN_TEST failed: " + t);
                                sessionBusy = false;
                                return;
                            }
                            log("LAN_TEST generated synthetic pcm");
                        }
                        log("LAN_TEST using " + latest.getName() + " size=" + latest.length());
                        pendingVoice=latest; waitingVoice=true;
                        exchangeVoice(latest);
                    }
                }, "ddwake-lantest").start();
            } else if ("xiaozhi_codec_test".equals(cmd)) {
                new Thread(new Runnable(){public void run(){try{org.json.JSONObject result=NativeXiaozhi.codecTest();FileOutputStream out=new FileOutputStream(new File(getFilesDir(),"xiaozhi-codec-test.json"));try{out.write(result.toString().getBytes("UTF-8"));}finally{out.close();}log("小智Opus自检完成");}catch(Exception e){log("小智Opus自检失败 "+e.getClass().getSimpleName());}}},"a1-opus-test").start();
            } else if ("selftest".equals(cmd)) {
                new Thread(new Runnable() {
                    public void run() {
                        KeywordSpotter sp = spotter;
                        if (sp == null || !sReady) {
                            log("selftest: 引擎未就绪");
                        } else {
                            runSelfTests(sp);
                            log("STATUS " + statusText(WakeService.this).replace('\n', '|'));
                        }
                    }
                }, "ddwake-selftest").start();
            } else if ("reload".equals(cmd)) {
                reloadEngine("reload");
            } else if ("thr_up".equals(cmd) || "thr_down".equals(cmd)) {
                SharedPreferences p = prefs(this);
                float cur = p.getFloat("threshold", 0.06f);
                float nv = ("thr_up".equals(cmd)) ? cur + 0.02f : cur - 0.02f;
                if (nv < 0.05f) nv = 0.05f;
                if (nv > 0.50f) nv = 0.50f;
                nv = Math.round(nv * 100f) / 100f;
                p.edit().putFloat("threshold", nv).commit();
                log("阈值改为 " + nv);
                reloadEngine("阈值变更");
            } else if ("agc_toggle".equals(cmd)) {
                SharedPreferences p = prefs(this);
                boolean cur = p.getBoolean("agc", true);
                p.edit().putBoolean("agc", !cur).commit();
                log("AGC 改为 " + (!cur ? "开" : "关"));
            } else if ("config".equals(cmd)) {
                applyConfigExtras(intent);
                reloadEngine("配置变更");
            } else if ("status".equals(cmd)) {
                log("STATUS " + statusText(this).replace('\n', '|'));
            } else if ("start".equals(cmd) || cmd == null) {
                ensureEngine();
            } else {
                // UI/未知 action：确保引擎在跑
                ensureEngine();
            }
        } catch (Throwable t) {
            log("onStartCommand error: " + t);
        }
        return START_STICKY;
    }

    private void applyConfigExtras(Intent intent) {
        try {
            SharedPreferences.Editor ed = prefs(this).edit();
            if (intent.hasExtra("threshold")) ed.putFloat("threshold", intent.getFloatExtra("threshold", 0.15f));
            if (intent.hasExtra("boost")) ed.putFloat("boost", intent.getFloatExtra("boost", 2.5f));
            if (intent.hasExtra("cooldownMs")) ed.putInt("cooldownMs", intent.getIntExtra("cooldownMs", 1500));
            if (intent.hasExtra("agc")) ed.putBoolean("agc", intent.getBooleanExtra("agc", true));
            if (intent.hasExtra("targetDb")) ed.putFloat("targetDb", intent.getFloatExtra("targetDb", -22f));
            if (intent.hasExtra("maxGain")) ed.putFloat("maxGain", intent.getFloatExtra("maxGain", 16f));
            if (intent.hasExtra("threads")) ed.putInt("threads", intent.getIntExtra("threads", 1));
            if (intent.hasExtra("keywords")) ed.putString("keywords", intent.getStringExtra("keywords"));
            ed.commit();
            log("唤醒配置已更新");
        } catch (Throwable t) {
            log("applyConfig error: " + t);
        }
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void shutdown() {
        revokeVoice();
        stopRecord("shutdown");
        if(alarms!=null){alarms.close();alarms=null;}
        if(nativeAdmin!=null){nativeAdmin.close();nativeAdmin=null;}
        if(nativeWifiSetup!=null){nativeWifiSetup.close();}
        if(nativeDlna!=null){nativeDlna.close();nativeDlna=null;}
        if(nativeMusic!=null){nativeMusic.close();nativeMusic=null;nativeBrain=null;}
        stopEngine();
        started = false;
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) wakeLock.release();
            } catch (Throwable ignored) {
            }
            wakeLock = null;
        }
        sEngine = "已停止";
        sReady = false;
        log("服务已停止");
    }

    // ---------------- 引擎管理 ----------------

    private synchronized void reloadEngine(String why) {
        log("重载引擎（" + why + "）");
        stopEngine();
        ensureEngine();
    }

    private synchronized void stopEngine() {
        serviceOn = false;
        gen++;
        sReady = false;
        sMicOn = false;
        sQueue = 0;
        closeMic();
        Thread r = readerT, d = decoderT, l = loaderT;
        readerT = null;
        decoderT = null;
        loaderT = null;
        if (r != null) r.interrupt();
        if (d != null) d.interrupt();
        if (l != null) l.interrupt();
        queue.clear();
        releaseEngineObjects();
    }

    private void releaseEngineObjects() {
        synchronized (nativeLock) {
            KeywordSpotter sp = spotter;
            OnlineStream st = stream;
            spotter = null;
            stream = null;
            if (st != null) {
                try {
                    st.release();
                } catch (Throwable ignored) {
                }
            }
            if (sp != null) {
                try {
                    sp.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private synchronized void ensureEngine() {
        if (serviceOn && loaderT != null && loaderT.isAlive()) return;
        serviceOn = true;
        final int g = ++gen;
        sReady = false;
        sEngine = "加载引擎中…";
        sSelftestDone = false;
        loaderT = new Thread(new Runnable() {
            public void run() {
                loadLoop(g);
            }
        }, "ddwake-loader");
        loaderT.start();
    }

    private void loadLoop(int g) {
        while (serviceOn && gen == g) {
            sEngine = "加载引擎中…";
            KeywordSpotter sp = null;
            OnlineStream st = null;
            try {
                long t0 = SystemClock.elapsedRealtime();
                ensureAssets();
                KeywordSpotterConfig kc = buildConfig();
                sp = new KeywordSpotter(kc);
                st = sp.createStream();
                if (!serviceOn || gen != g) {
                    try { st.release(); } catch (Throwable ignored) {}
                    try { sp.release(); } catch (Throwable ignored) {}
                    return;
                }
                spotter = sp;
                stream = st;
                sLoadMs = SystemClock.elapsedRealtime() - t0;
                sReady = true;runtime.phase("idle");
                sEngine = "引擎就绪(" + sLoadMs + "ms)";
                log("引擎就绪，耗时 " + sLoadMs + "ms，词表: 叮咚叮咚，阈值="
                        + prefs(this).getFloat("threshold", 0.06f) + " boost=" + prefs(this).getFloat("boost", 5f)
                        + " agc=" + prefs(this).getBoolean("agc", true));
                refreshNotification();
                // 自测（内置 TTS 音频），不依赖麦克风
                try {
                    runSelfTests(sp);
                } catch (Throwable t) {
                    log("selftest error: " + t);
                }
                if (!serviceOn || gen != g) return;
                startDecoder(g);
                startReader(g);
                return;
            } catch (Throwable t) {
                sEngine = "加载失败: " + t;
                log("引擎加载失败: " + t);
                try { if (st != null) st.release(); } catch (Throwable ignored) {}
                try { if (sp != null) sp.release(); } catch (Throwable ignored) {}
                spotter = null;
                stream = null;
                sReady = false;
                sleepQuiet(8000);
            }
        }
    }

    private KeywordSpotterConfig buildConfig() {
        SharedPreferences p = prefs(this);
        File dir = new File(getFilesDir(), "kws");
        KeywordSpotterConfig kc = new KeywordSpotterConfig();
        kc.featConfig = new FeatureConfig(16000, 80);
        OnlineModelConfig mc = new OnlineModelConfig();
        mc.transducer = new OnlineTransducerModelConfig(
                new File(dir, "encoder.int8.onnx").getAbsolutePath(),
                new File(dir, "decoder.onnx").getAbsolutePath(),
                new File(dir, "joiner.int8.onnx").getAbsolutePath());
        mc.tokens = new File(dir, "tokens.txt").getAbsolutePath();
        int cores = Runtime.getRuntime().availableProcessors();
        mc.numThreads = p.getInt("threads", cores >= 4 ? 2 : 1);
        mc.provider = "cpu";
        mc.modelType = "zipformer2";
        mc.debug = false;
        kc.modelConfig = mc;
        kc.maxActivePaths = 4;
        kc.keywordsFile = new File(dir, "keywords.txt").getAbsolutePath();
        kc.keywordsScore = p.getFloat("boost", 5f);
        kc.keywordsThreshold = p.getFloat("threshold", 0.06f);
        kc.numTrailingBlanks = 1;
        return kc;
    }

    private void ensureAssets() throws Exception {
        File dir = new File(getFilesDir(), "kws");
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("mkdirs failed: " + dir);
        File verFile = new File(dir, ".ver");
        if (!(verFile.exists() && KW_VERSION.equals(readSmall(verFile)))) {
            String[] models = {"encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt"};
            for (int i = 0; i < models.length; i++) {
                copyAsset("models/kws/" + models[i], new File(dir, models[i]));
            }
            FileOutputStream fos = new FileOutputStream(verFile, false);
            fos.write(KW_VERSION.getBytes("UTF-8"));
            fos.close();
        }
        if (!"dingdong-v1".equals(prefs(this).getString("wakeProfile", ""))) {
            // One-time migration requested by the owner; retain later custom settings.
            prefs(this).edit().remove("keywords").putString("wakeProfile", "dingdong-v1").commit();
        }
        String kw = prefs(this).getString("keywords", null);
        if (kw == null || kw.trim().length() == 0) {
            copyAsset("keywords.txt", new File(dir, "keywords.txt"));
        } else {
            FileOutputStream fos = new FileOutputStream(new File(dir, "keywords.txt"), false);
            fos.write(kw.getBytes("UTF-8"));
            fos.close();
        }
    }

    private void copyAsset(String asset, File dst) throws Exception {
        InputStream in = getAssets().open(asset);
        File tmp = new File(dst.getAbsolutePath() + ".tmp");
        OutputStream out = new FileOutputStream(tmp, false);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) throw new IllegalStateException("rename failed: " + dst);
    }

    private static String readSmall(File f) {
        try {
            InputStream in = new java.io.FileInputStream(f);
            byte[] b = new byte[64];
            int n = in.read(b);
            in.close();
            return n <= 0 ? "" : new String(b, 0, n, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readText(File f) {
        try {
            InputStream in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    // 每流关键词字符串（sherpa-onnx createStream(keywords) 用 / 分隔多条）
    private String kwString() {
        try {
            File f = new File(new File(getFilesDir(), "kws"), "keywords.txt");
            String all = readText(f);
            StringBuilder sb = new StringBuilder();
            String[] lines = all.split("[\\r\\n]+");
            for (int i = 0; i < lines.length; i++) {
                String one = lines[i].trim();
                if (one.length() == 0 || one.startsWith("#")) continue;
                if (sb.length() > 0) sb.append('/');
                sb.append(one);
            }
            return sb.toString();
        } catch (Throwable t) {
            log("kwString error: " + t);
            return "";
        }
    }

    // ---------------- 自测 ----------------

    private void runSelfTests(KeywordSpotter sp) {
        synchronized (nativeLock) {
            runSelfTestsLocked(sp);
        }
    }

    private void runSelfTestsLocked(KeywordSpotter sp) {
        for (int i = 0; i < SELFTESTS.length; i++) {
            String name = SELFTESTS[i];
            try {
                short[] pcm = readWavAsset(name);
                OnlineStream ts = sp.createStream();
                String hit = "";
                // Feed the partial frame and trailing silence so streaming KWS can finish.
                int chunks = (pcm.length + 319) / 320 + 50;
                int readyCnt = 0, decCnt = 0;
                for (int c = 0; c < chunks && hit.length() == 0; c++) {
                    float[] f = new float[320];
                    for (int k = 0; k < 320; k++) {
                        int index = c * 320 + k;
                        f[k] = index < pcm.length ? pcm[index] / 32768f : 0f;
                    }
                    ts.acceptWaveform(f, 16000);
                    int guard = 0;
                    while (sp.isReady(ts) && guard++ < 8) {
                        readyCnt++;
                        sp.decode(ts);
                        decCnt++;
                        KeywordSpotterResult r = sp.getResult(ts);
                        String k = r == null ? null : r.keyword;
                        if (k != null && k.trim().length() > 0) {
                            hit = k.trim();
                            sp.reset(ts);
                            break;
                        }
                    }
                }
                ts.release();
                log("自测 " + name + " (" + String.format(Locale.US, "%.2f", pcm.length / 16000f) + "s, ready=" + readyCnt
                        + " dec=" + decCnt + ") → " + (hit.length() > 0 ? "命中 " + hit : "未命中"));
            } catch (Throwable t) {
                log("自测 " + name + " 异常: " + t);
            }
        }
        sSelftestDone = true;
    }

    private short[] readWavAsset(String name) throws Exception {
        InputStream in = getAssets().open(name);
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        byte[] all = bo.toByteArray();
        return PcmWav.decode(all);
    }

    // ---------------- 音频源（micbridge TCP） ----------------

    private void startReader(final int g) {
        readerT = new Thread(new Runnable() {
            public void run() {
                readerLoop(g);
            }
        }, "ddwake-src");
        readerT.start();
    }

    private void readerLoop(int g) {
        byte[] buf = new byte[384];         // 192 samples = 12ms @16k
        short[] carry = new short[1024];
        int carryLen = 0;
        while (serviceOn && gen == g) {
            Socket s = micSocket;
            if (s == null) {
                LocalMusicController current=nativeMusic;
                if(current!=null && current.factoryListening()){
                    sleepQuiet(80);
                    continue;
                }
                try {
                    Socket ns = new Socket();
                    ns.connect(new InetSocketAddress("127.0.0.1", PORT_MIC), 600);
                    ns.setSoTimeout(1500);
                    ns.setTcpNoDelay(true);
                    micSocket = ns;
                    if (!serviceOn || gen != g) {
                        closeMic();
                        return;
                    }
                    sMicOn = true;
                    sMicReconnects = 0;
                    carryLen = 0;
                    log("mic 已连接 127.0.0.1:" + PORT_MIC);
                    s = ns;
                } catch (Throwable t) {
                    sMicOn = false;
                    sMicReconnects++;
                    if (sMicReconnects == 1 || (sMicReconnects % 20) == 0) {
                        log("mic 连接失败(" + sMicReconnects + "): " + t);
                    }
                    sleepQuiet(400);
                    continue;
                }
            }
            try {
                InputStream in = s.getInputStream();
                int off = 0;
                while (off < 384) {
                    int r = in.read(buf, off, 384 - off);
                    if (r < 0) throw new java.io.EOFException("eof");
                    off += r;
                }
                if (carryLen + 192 > carry.length) carryLen = 0;
                for (int i = 0; i < 192; i++) {
                    int lo = buf[2 * i] & 0xff;
                    int hi = buf[2 * i + 1];
                    carry[carryLen + i] = (short) ((hi << 8) | lo);
                }
                carryLen += 192;
                int pos = 0;
                while (carryLen - pos >= 320) {
                    short[] chunk = new short[320];
                    System.arraycopy(carry, pos, chunk, 0, 320);
                    pos += 320;
                    offerChunk(chunk);
                }
                if (pos > 0) {
                    System.arraycopy(carry, pos, carry, 0, carryLen - pos);
                    carryLen -= pos;
                }
            } catch (Throwable t) {
                sMicOn = false;
                sMicReconnects++;
                if ((nativeMusic==null||!nativeMusic.factoryListening()) && (sMicReconnects == 1 || (sMicReconnects % 20) == 0)) {
                    log("mic 断开(" + sMicReconnects + "): " + t);
                }
                closeMic();
                sleepQuiet(200);
            }
        }
    }

    private void offerChunk(short[] chunk) {
        LocalMusicController player=nativeMusic;
        if(player!=null)player.cleanEcho(chunk);
        if (!queue.offer(chunk)) {
            queue.poll();
            sDrops++;
            queue.offer(chunk);
        }
        sQueue = queue.size();
    }

    private void closeMic() {
        Socket s = micSocket;
        micSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------- 解码 + 触发 ----------------

    private void startDecoder(final int g) {
        queue.clear();
        decoderT = new Thread(new Runnable() {
            public void run() {
                decoderLoop(g);
            }
        }, "ddwake-kws");
        decoderT.start();
    }

    private void decoderLoop(int g) {
        try {
            android.os.Process.setThreadPriority(-8); // THREAD_PRIORITY_AUDIO
        } catch (Throwable ignored) {
        }
        final SharedPreferences p = prefs(this);
        final boolean agcOn = p.getBoolean("agc", true);
        final float targetDb = p.getFloat("targetDb", -22f);
        final float maxGain = p.getFloat("maxGain", 16f);
        final int cooldownMs = p.getInt("cooldownMs", 1500);
        final float[] f = new float[320];
        // A1 live-recording regression: 1x misses, 8x detects at 18.7s.
        // This is digital compensation, not a change to the hardware sample format.
        final float lowLevelGain = 8.0f;
        float gain = agcOn ? lowLevelGain : 1.0f;
        float emaDb = -90f;
        float emaDecode = 0f;
        OnlineStream playbackStream=null;
        boolean playbackMode=false,heldMode=false;
        long lastHit = 0;
        long lastStat = 0;
        double winPeakDb = -180;
        float winMaxGain = 1f;
        NativeVad liveVad = null;
        try {
            liveVad = new NativeVad(2);
            platformVadAvailable = true;
            log("持续VAD=WebRTC mode=2 gain=4");
        } catch (Throwable unavailable) {
            platformVadAvailable = false;
            log("持续VAD=energy-fallback (" + unavailable.getClass().getSimpleName() + ")");
        }
        try {
        while (serviceOn && gen == g) {
            short[] chunk;
            try {
                chunk = queue.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (chunk == null) {
                    synchronized (this) {
                        if (recActive && SystemClock.elapsedRealtime() - recStartMs >= REC_MAX_MS) {
                            stopRecordLocked("audio-stall");
                        }
                    }
                    continue;
                }
            } catch (InterruptedException e) {
                if (!serviceOn || gen != g) return;
                continue;
            }
            if (!serviceOn || gen != g) return;
            // 实时性保护（务必无损语音）：
            // 解码偶尔被调度延迟时队列会短暂堆积，只能丢「静音帧」来压延迟，
            // 绝不能把说话中间切掉一段，否则唤醒词永远拼不完整 → 彻底唤不醒。
            int qs = queue.size();
            boolean forceReset = false;
            if (qs > 24) {
                // 实测麦克风底噪约 -72dB、说话中位约 -60dB：
                // 只允许丢弃「真正的底噪」（<-66dB），阈值过高会把正常语音当成静音丢掉。
                while (qs > 10) {
                    short[] old = queue.peek();
                    if (old == null || !isQuiet(old, -66.0)) break;
                    if (queue.poll() == null) break;
                    sDrops++;
                    qs--;
                }
                if (qs > 75) { // 极端积压（>1.5s，严重卡顿后），丢旧帧并重置识别状态
                    int drop = qs - 15;
                    for (int i = 0; i < drop; i++) {
                        if (queue.poll() == null) break;
                        sDrops++;
                    }
                    forceReset = true;
                }
            }
            KeywordSpotter sp = spotter;
            OnlineStream st = stream;
            if (sp == null || st == null) continue;

            double sum = 0;
            for (int i = 0; i < 320; i++) {
                double v = chunk[i];
                sum += v * v;
            }
            double rms = Math.sqrt(sum / 320.0);
            double db = 20.0 * Math.log10(rms / 32768.0 + 1e-9);

            // 用平滑后的电平做 AGC 判决：底噪约 -72dB（帧间波动 ±5dB），
            // 直接看单帧会在静音时也被噪声触发、把底噪一路放大；
            // 用约 160ms 的平滑电平，噪声停在 -64 以下不放大，只有说话才拉起增益。
            emaDb = 0.88f * emaDb + 0.12f * (float) db;
            if (agcOn) {
                if (emaDb > -64.0f && emaDb < -12.0f) {
                    float want = (float) (targetDb - emaDb);
                    if (want < 0f) want = 0f;
                    if (want > 26f) want = 26f;
                    float wantLin = (float) Math.pow(10.0, want / 20.0);
                    if (wantLin > maxGain) wantLin = maxGain;
                    if (wantLin < lowLevelGain) wantLin = lowLevelGain;
                    gain = 0.70f * gain + 0.30f * wantLin;
                } else if (emaDb <= -64.0f) {
                    gain = lowLevelGain + (gain - lowLevelGain) * 0.985f;
                }
            } else {
                gain = 1.0f;
            }
            float gUse = agcOn ? gain : 1.0f;
            int samplePeak = 0;
            for (int i = 0; i < chunk.length; i++) samplePeak = Math.max(samplePeak, Math.abs((int) chunk[i]));
            if (samplePeak > 0) gUse = Math.min(gUse, 30000.0f / samplePeak);
            float inv = gUse / 32768.0f;
            for (int i = 0; i < 320; i++) {
                float v = chunk[i] * inv;
                if (v > 0.98f) v = 0.98f;
                if (v < -0.98f) v = -0.98f;
                f[i] = v;
            }
            sRmsDb = (float) db;
            sGain = gUse;
            if (db > winPeakDb) winPeakDb = db;
            if (gUse > winMaxGain) winMaxGain = gUse;

            // Keep platform noise adaptation warm while idle, not only during recording.
            boolean speech = db > REC_VOICE_DB;
            if (liveVad != null) {
                try { speech = liveVad.isSpeech(chunk, 4f); }
                catch (Throwable vadError) {
                    liveVad.close(); liveVad = null;
                    platformVadAvailable = false;
                    log("持续VAD运行失败，恢复电平判断");
                }
            }
            if (recActive) feedRecord(chunk, speech && (db > -61.0 || recHeardVoice));
            if ((sessionBusy && !recActive && !waitingVoice) || nativeWifiSetup.active() || SystemClock.elapsedRealtime() < resumeKwsAt) {
                synchronized (nativeLock) { sp.reset(st); }
                continue;
            }

            long t0 = SystemClock.elapsedRealtime();
            synchronized (nativeLock) {
                if (!serviceOn || gen != g) return;
                try {
                    boolean playing=nativeMusic!=null&&"PLAYING".equals(nativeMusic.transportState());
                    // Decode the pause command on the live stream. Replaying
                    // a second copy of the utterance starves KWS on this CPU.
                    boolean held=recActive && !playing && nativeMusic!=null && nativeMusic.held();
                    if(playbackMode && heldMode!=held){
                        playbackStream.release();playbackStream=null;playbackMode=false;
                        sp.reset(st);
                    }
                    heldMode=held;
                    if((playing||held)&&!playbackMode){
                        playbackStream=sp.createStream("d īng d ōng d īng d ōng :7 #0.03 @叮咚叮咚/z àn t íng b ō f àng :5 #0.06 @暂停播放");
                        playbackMode=true;
                        if(playing)log("播放中唤醒与暂停监听已启用");
                    }else if(!playing&&!held&&playbackMode){
                        playbackMode=false;
                        playbackStream.release();playbackStream=null;
                        sp.reset(st);
                    }
                    if(playbackMode){
                        st=playbackStream;
                        if(playing&&nativeMusic.profileHit()&&t0-lastHit>=cooldownMs){
                            lastHit=t0;sp.reset(st);
                            log("播放中真人模板匹配");
                            onHit("叮咚叮咚",db,gUse,rms);
                            continue;
                        }
                    }
                    if (forceReset) sp.reset(st);
                    st.acceptWaveform(f, 16000);
                    int guard = 0;
                    while (sp.isReady(st) && guard++ < 8) {
                        sp.decode(st);
                        KeywordSpotterResult res = sp.getResult(st);
                        String kw = res == null ? null : res.keyword;
                        if (kw != null) kw = kw.trim();
                        if (kw != null && kw.length() > 0) {
                            sp.reset(st);
                            long now = SystemClock.elapsedRealtime();
                            if (now - lastHit >= (recActive || waitingVoice ? Math.min(cooldownMs, 900) : cooldownMs)) {
                                lastHit = now;
                                if("暂停播放".equals(kw)){
                                    if(playing&&nativeMusic!=null){
                                        nativeMusic.action("PAUSE");
                                        log("播放中直接识别 暂停播放，已本地暂停");
                                    }else if(held && recActive){
                                        stopRecord("local-pause");
                                        log("本地识别 暂停播放，保留暂停位置");
                                    }
                                }else onHit(kw, db, gUse, rms);
                            }
                            break;
                        }
                    }
                } catch (Throwable t) {
                    log("解码异常: " + t);
                    sleepQuiet(500);
                }
            }
            long dt = SystemClock.elapsedRealtime() - t0;
            emaDecode = emaDecode * 0.95f + dt * 0.05f;
            sDecodeMs = emaDecode;

            long now = SystemClock.elapsedRealtime();
            if (now - lastStat > 15000) {
                lastStat = now;
                log(String.format(Locale.US, "stat db=%.1f lv=%.1f gain=%.1f dec=%.1fms q=%d drops=%d hits=%d peak=%.1f gmax=%.1f",
                        db, emaDb, gUse, emaDecode, queue.size(), sDrops, sHits, winPeakDb, winMaxGain));
                winPeakDb = -180;
                winMaxGain = 1f;
            }
        }
        } finally {
            synchronized(nativeLock){if(playbackStream!=null)playbackStream.release();}
            if (liveVad != null) liveVad.close();
        }
    }

    private static boolean isQuiet(short[] c) {
        return isQuiet(c, -50.0);
    }

    private static boolean isQuiet(short[] c, double floorDb) {
        long s = 0;
        for (int i = 0; i < c.length; i++) {
            int v = c[i];
            s += (long) v * v;
        }
        double rms = Math.sqrt(s / (double) c.length);
        double db = 20.0 * Math.log10(rms / 32768.0 + 1e-9);
        return db < floorDb;
    }

    private void onHit(final String word, double db, float gain, double rms) {
        sHits++;
        final String tm = nowStr();
        sLastHit = word + " @ " + tm;
        log(String.format(Locale.US, "HIT word=%s @%s db=%.1f gain=%.1f rms=%.0f", word, tm, db, gain, rms));
        refreshNotification();
        new Thread(new Runnable() {
            public void run() {
                localLoop("kws:" + word);
            }
        }, "ddwake-trigger").start();
    }

    // 阶段2 本地闭环（v2.1.0）：命中后 ①ddplay 播提示音 ②开始录音。
    // 不再 POST 小智，不再用 AudioTrack（那套在 4.4 上会卡死/被路由吞掉）。
    // 提示音必须等播完（ACK 是同步的，ddplay 写完 PCM 才回 OK）再开始录音，
    // 否则扬声器里的提示音会被麦克风录进指令音频。
    private void localLoop(String why) {
        // A spoken wake during a ring must continue into the normal prompt and recording.
        // The physical key has its own stop-only handler.
        NativeAlarms clock=alarms;
        if(clock!=null&&clock.dismiss()){
            if("local-key".equals(why))return;
            log("响铃中唤醒，停铃后进入对话");
        }
        if(nativeWifiSetup.active())return;
        if (prefs(this).getBoolean("detectOnly", false)) {
            log("DETECT_ONLY hit/action=" + why + "; playback/record/upload skipped");
            return;
        }
        synchronized (this) {
            if (nativeWifiSetup.active() || !serviceOn) return;
            if (recActive) {
                stopRecordLocked("re-wake");
                log("二次唤醒，取消未完成录音");
            } else if (waitingVoice) {
                revokeVoice();
                log("二次唤醒，取消上一轮识别");
            } else if (sessionBusy) return;
            sessionBusy = true;
        }
        log("本地闭环开始(" + why + ")");
        if (!interruptMusicBeforeWake()) {
            log("音乐尚未停止，取消本轮以避免录放音抢占");
            sessionBusy = false;
            resumeKwsAt = SystemClock.elapsedRealtime() + 1500;
            return;
        }
        // The DAC and microphone can run concurrently. Keep capture warm
        // and discard prompt frames while the recognizer is gated.
        File prompt=nativeWakeReply==null?new File(getFilesDir(),"wake-wozai48.pcm"):nativeWakeReply.playback();
        log("唤醒回复来源 "+prompt.getName());
        boolean ackOk=playDdplay("PLAYF "+prompt.getAbsolutePath());
        log("唤醒回复“我在” " + (ackOk ? "已播完" : "播放失败(继续录音)"));
        queue.clear();
        startRecord();
        if (!recActive) {
            audioCtl("CAP_START");
            return;
        }
        if (!audioCtl("CAP_START")) {
            log("采集恢复失败，终止本轮会话");
            stopRecord("capture-start-failed");
            sessionBusy = false;
        }
    }

    // 通过 root 半双工守护 a1audioctl 启停 micbridge；确认 ALSA 采集 closed 后再播放。
    private boolean audioCtl(String command) {
        return sendLine(PORT_AUDIOCTL, command, 8000, "a1audioctl");
    }

    private boolean playDdplay(String command) {
        return sendLine(PORT_DDPLAY, command, 40000, "ddplay");
    }

    private boolean sendLine(int port, String command, int timeoutMs, String tag) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", port), 900);
            s.setSoTimeout(timeoutMs);
            s.getOutputStream().write((command + "\n").getBytes("US-ASCII"));
            s.getOutputStream().flush();
            byte[] rb = new byte[64];
            int n = s.getInputStream().read(rb);
            String resp = n > 0 ? new String(rb, 0, n, "US-ASCII").trim() : "";
            return "OK".equalsIgnoreCase(resp);
        } catch (Throwable t) {
            log(tag + " " + command + " 异常: " + t);
            return false;
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
        }
    }

    // ---------- 阶段2：本地录音（16k/mono/s16，直接落盘给阶段3的大脑用） ----------
    // 录音由命中线程启动（startRecord），由 decoder 线程逐帧喂数据（feedRecord）。
    // 用 synchronized 保护文件句柄；decoder 线程每帧都检查 VAD 与超时。

    private synchronized void startRecord() {
        runtime.phase("listening");
        stopRecordLocked("new-session");
        try {
            File dir = new File(getFilesDir(), "rec");
            if (!dir.exists()) dir.mkdirs();
            // Bound diagnostic recordings to the three newest completed rounds.
            File[] oldRecordings = dir.listFiles();
            if (oldRecordings != null) {
                java.util.Arrays.sort(oldRecordings, new java.util.Comparator<File>() {
                    public int compare(File a, File b) {
                        return a.lastModified() < b.lastModified() ? 1 : a.lastModified() == b.lastModified() ? 0 : -1;
                    }
                });
                int kept = 0;
                for (File old : oldRecordings) {
                    if (old.isFile() && old.getName().startsWith("utter_") && old.getName().endsWith(".pcm")) {
                        if (++kept > 2 && !old.delete()) log("旧录音清理失败");
                    }
                }
            }
            String name = "utter_" + System.currentTimeMillis() + ".pcm";
            File f = new File(dir, name);
            FileOutputStream fo = new FileOutputStream(f);
            recOut = fo;
            recFile = f;
            recStartMs = SystemClock.elapsedRealtime();
            recFrames = 0;
            recFirstFrameMs = 0;
            recVadSpeechFrames = recVadTotalFrames = 0;
            log("录音VAD=" + (platformVadAvailable ? "WebRTC mode=2 gain=4 minSpeech=100ms" : "energy-fallback"));
            recordEndpoint = new RecordingEndpoint(platformVadAvailable ? 5 : 3);
            recHeardVoice = false;
            recStopReq = false;
            resumeKwsAt = 0;
            recActive = true;
            sLastRec = "录制中 " + name;
            log("录音开始 -> " + f.getAbsolutePath());
        } catch (Throwable t) {
            log("录音启动失败: " + t);
            recActive = false;
            sessionBusy = false;
        }
    }

    // decoder 线程每帧调用：写入原始 chunk（未 AGC 的 16bit PCM，ASR 友好），并做 VAD。
    // 注意：这里写的是 AGC 之前的 chunk（原始麦克风电平），不用放大后的 f[]——
    // 放大后的样本会削顶失真，直接识别/留档反而更好的是原始信号（后续大脑可自行归一化）。
    private synchronized void feedRecord(short[] chunk, boolean voice) {
        if (!recActive) return;
        FileOutputStream fo = recOut;
        if (fo == null) return;
        long now = SystemClock.elapsedRealtime();
        if (recFirstFrameMs == 0) recFirstFrameMs = now;
        int n = chunk.length;
        recVadTotalFrames++;
        if (voice) recVadSpeechFrames++;
        String endpoint = recordEndpoint.accept(voice && recVadTotalFrames > 5);
        recHeardVoice = recordEndpoint.heardSpeech();
        if (recStopReq || now - recStartMs >= REC_MAX_MS || endpoint != null) {
            stopRecord(recStopReq ? "stop-cmd" : (now - recStartMs >= REC_MAX_MS ? "timeout" : endpoint));
            return;
        }
        try {
            byte[] b = new byte[n * 2];
            for (int i = 0; i < n; i++) {
                b[2 * i] = (byte) (chunk[i] & 0xff);
                b[2 * i + 1] = (byte) ((chunk[i] >> 8) & 0xff);
            }
            fo.write(b);
            recFrames += n;
        } catch (Throwable t) {
            log("录音写入失败: " + t);
            stopRecord("write-error");
        }
    }

    private synchronized void stopRecord(String why) {
        stopRecordLocked(why);
    }

    private void stopRecordLocked(String why) {
        if (!recActive && recOut == null) return;
        recActive = false;
        FileOutputStream fo = recOut;
        recOut = null;
        File f = recFile;
        recFile = null;
        if (fo != null) {
            try { fo.flush(); } catch (Throwable ignored) {}
            try { fo.close(); } catch (Throwable ignored) {}
        }
        if (f != null) {
            long durMs = recFrames * 1000L / 16000L;
            sLastRec = "已录 " + durMs + "ms (" + why + ")";
            log("录音结束 " + f.getName() + " 帧=" + recFrames + " 时长=" + durMs + "ms 原因=" + why
                    + " size=" + f.length() + " vad=" + recVadSpeechFrames + "/" + recVadTotalFrames);
            if (recHeardVoice && ("vad-tail".equals(why) || "timeout".equals(why))) {
                final File upload = f;
                pendingVoice = upload;
                waitingVoice = true;
                new Thread(new Runnable() { public void run() { exchangeVoice(upload); } }, "ddwake-lan").start();
            } else {
                if ("no-speech".equals(why) || "re-wake".equals(why)) f.delete();
                runtime.phase("idle");
                // Keep the rolling keyword stream intact across a silent endpoint.
                resumeKwsAt = 0;
                sessionBusy = false;
            }
        }
    }

    private void exchangeVoice(File file) {
        synchronized (voiceIO) {
        if (pendingVoice != file) return;
        try {
            if(nativeXiaozhi!=null&&nativeXiaozhi.enabled()){exchangeXiaozhi(file);return;}
            if(nativeBrain==null)throw new java.io.IOException("native core unavailable");
            runtime.phase("recognizing");
            String recognized=nativeBrain.recognize(file);
            claimReply(file);
            exchangeNativeText(recognized);
        } catch(Throwable error) {
            synchronized(this) {
                if (pendingVoice == file) {
                    runtime.error("识别、合成或连接暂时不可用");
                    log("本机语音处理失败 "+error.getClass().getSimpleName());
                }
            }
        } finally {
            synchronized(this) {
                if (pendingVoice == file) {
                    pendingVoice=null;
                    // Capture stays live during cloud I/O. Never discard the
                    // beginning of a new keyword just because a timeout arrived.
                    waitingVoice=false;
                    sessionBusy=false;
                }
            }
        }
        }
    }

    private void exchangeXiaozhi(final File file)throws Exception {
        final int epoch=gen;final NativeBrain brain=nativeBrain;final LocalMusicController music=nativeMusic;
        if(brain==null||music==null)throw new java.io.IOException("native core unavailable");
        NativeXiaozhi.Result result=nativeXiaozhi.exchange(file,new NativeXiaozhi.Host(){
            public void phase(String value){if(pendingVoice==file)runtime.phase(value);}
            public boolean cancelled(){return pendingVoice!=file||epoch!=gen||nativeWifiSetup.active();}
            public NativeBrain.Answer music(String text)throws Exception{
                synchronized(WakeService.this){
                    if(cancelled())throw new InterruptedException("old voice round");
                    NativeBrain.Answer a=alarms==null?null:alarms.voice(text);
                    return a!=null?a:brain.musicAnswer(text);
                }
            }
        });
        if(epoch!=gen||nativeWifiSetup.active())throw new InterruptedException("old voice round");
        claimReply(file);
        if(result.audio!=null&&nativeWakeReply!=null)try{nativeWakeReply.capture(result.reply,result.audio);}catch(Exception ignored){log("小智音色未更新");}
        if(result.audio!=null){if(!audioCtl("CAP_STOP"))throw new java.io.IOException("capture stop failed");try{runtime.phase("speaking");if(!playDdplay("PLAYF "+result.audio.getAbsolutePath()))throw new java.io.IOException("cloud reply playback failed");}finally{audioCtl("CAP_START");}}
        if(epoch!=gen||nativeWifiSetup.active())throw new InterruptedException("old voice round");
        if(result.music!=null){if("local-alarm".equals(result.music.route))playDdplay("ACK");else {music.voice(result.music);if("local-volume".equals(result.music.route))result.reply=result.music.text;}}
        org.json.JSONObject diagnostic=new org.json.JSONObject().put("at",System.currentTimeMillis()).put("recognized",result.text).put("reply",result.reply).put("route",result.music==null?"xiaozhi-cloud":result.music.route);
        FileOutputStream out=new FileOutputStream(new File(getFilesDir(),"native-last-round.json"));try{out.write(diagnostic.toString().getBytes("UTF-8"));}finally{out.close();}
        runtime.phase("idle");log("小智语音处理完成，音乐状态="+music.status());
    }

    private void exchangeNativeText(String text)throws Exception {
        NativeBrain brain=nativeBrain;LocalMusicController music=nativeMusic;
        if(brain==null||music==null)throw new java.io.IOException("native core unavailable");
        final int epoch=gen;
        runtime.phase("thinking");
        NativeBrain.Answer answer=alarms==null?null:alarms.voice(text);
        if(answer==null)answer=brain.answer(text);
        if(epoch!=gen||nativeWifiSetup.active())throw new InterruptedException("old voice round");
        log("本机语音路由="+answer.route+" 识别字数="+(text==null?0:text.length()));
        if("local-alarm".equals(answer.route))playDdplay("ACK");
        else if(answer.query!=null||answer.action!=null){
            music.voice(answer);
        }else{
        runtime.phase("synthesizing");
        File reply=brain.synthesize(answer.text);
        if(epoch!=gen||nativeWifiSetup.active())throw new InterruptedException("old voice round");
        if(!audioCtl("CAP_STOP"))throw new java.io.IOException("capture stop failed");
        try{runtime.phase("speaking");if(!playDdplay("PLAYF "+reply.getAbsolutePath()))throw new java.io.IOException("reply playback failed");}
        finally{audioCtl("CAP_START");}
        if(epoch!=gen||nativeWifiSetup.active())throw new InterruptedException("old voice round");
        }
        org.json.JSONObject diagnostic=new org.json.JSONObject().put("at",System.currentTimeMillis()).put("recognized",text).put("reply",answer.text).put("route",answer.route);
        FileOutputStream out=new FileOutputStream(new File(getFilesDir(),"native-last-round.json"));
        try{out.write(diagnostic.toString().getBytes("UTF-8"));}finally{out.close();}
        runtime.phase("idle");
        log("本机语音处理完成，音乐状态="+music.status());
    }

    private boolean interruptMusicBeforeWake() {
        return nativeMusic!=null && nativeMusic.bookmarkForVoice();
    }

    // ---------------- 日志 / 状态 ----------------

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("cfg", Context.MODE_PRIVATE);
    }

    private static String nowStr() {
        java.util.Date d = new java.util.Date();
        return String.format(Locale.US, "%02d:%02d:%02d", d.getHours(), d.getMinutes(), d.getSeconds());
    }

    static void log(String msg) {
        String line = nowStr() + " " + msg;
        Log.i(TAG, msg);
        synchronized (LOG_LOCK) {
            sLogLines.add(line);
            while (sLogLines.size() > 40) sLogLines.remove(0);
            File f = sLogFile;
            if (f != null) {
                try {
                    if (f.length() > 200000) {
                        File old = new File(f.getParentFile(), "wake.old.log");
                        if (old.exists()) old.delete();
                        f.renameTo(old);
                        f = sLogFile;
                    }
                    FileOutputStream fos = new FileOutputStream(f, true);
                    fos.write((line + "\n").getBytes("UTF-8"));
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static String recentLogs() {
        synchronized (LOG_LOCK) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < sLogLines.size(); i++) {
                sb.append(sLogLines.get(i)).append('\n');
            }
            return sb.toString();
        }
    }

    static String statusText(Context c) {
        SharedPreferences p = prefs(c);
        StringBuilder sb = new StringBuilder();
        sb.append("引擎: ").append(sEngine).append(sReady ? "" : "").append('\n');
        sb.append("音频源: ").append(FactoryPlaybackWake.listening() ? "原厂播放唤醒 IVW" : sMicOn ? "已连接 micbridge:17777" : "未连接(重试 " + sMicReconnects + ")").append('\n');
        sb.append("词表: 叮咚叮咚\n");
        sb.append("本机音乐: ").append("本机处理，详情见日志").append('\n');
        sb.append(String.format(Locale.US, "阈值 %.2f  boost %.2f  AGC %s  冷却 %dms\n",
                p.getFloat("threshold", 0.06f), p.getFloat("boost", 5f),
                p.getBoolean("agc", true) ? "开" : "关", p.getInt("cooldownMs", 1500)));
        sb.append(String.format(Locale.US, "电平 %.1f dB  增益 %.1fx  解码 %.1f ms/帧  队列 %d  丢帧 %d\n",
                sRmsDb, sGain, sDecodeMs, sQueue, sDrops));
        sb.append("命中 ").append(sHits).append(" 次  最近: ").append(sLastHit).append('\n');
        sb.append("闭环: 本机唤醒与录音，语音服务见网页配置\n");
        sb.append("录音: ").append(sLastRec);
        return sb.toString();
    }

    private void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
