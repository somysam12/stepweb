package com.zero.esterfucks;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.Point;
import android.os.Build;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.app.ActivityManager;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

public class OverlayService extends Service {

    // ── ZKLog — comprehensive logger to /storage/emulated/0/Download/ZeroFail.txt ──
    static final class ZKLog {
        private static final String PRIMARY = "/storage/emulated/0/Download/ZeroFail.txt";
        private static PrintWriter out;
        private static final SimpleDateFormat SDF =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
        private static String logPath = PRIMARY;

        static synchronized void init(Context ctx) {
            try {
                File f = new File(PRIMARY);
                f.getParentFile().mkdirs();
                out = new PrintWriter(new FileWriter(f, true), true);
                logPath = PRIMARY;
            } catch (Exception e1) {
                // fallback to app files dir if external not writable
                try {
                    File f2 = new File(ctx.getFilesDir(), "ZeroFail.txt");
                    out = new PrintWriter(new FileWriter(f2, true), true);
                    logPath = f2.getAbsolutePath();
                } catch (Exception e2) {
                    out = null;
                }
            }
            log("===== ZeroKill SESSION START  logPath=" + logPath + " =====");
            log("Android API=" + Build.VERSION.SDK_INT + "  Device=" + Build.MODEL);
        }

        static synchronized void log(String msg) {
            String line = SDF.format(new Date()) + " | " + msg;
            Log.d("ZK", line);
            if (out != null) { out.println(line); out.flush(); }
        }

        static synchronized void err(String tag, Throwable t) {
            log("ERR[" + tag + "] " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }

        static synchronized void close() {
            log("===== ZeroKill SESSION END =====");
            if (out != null) { out.flush(); out.close(); out = null; }
        }
    }

    static { System.loadLibrary("hack"); }

    // ── JNI ─────────────────────────────────────────────────────────────────
    public static native void getReady(int w, int h);
    public static native void stopHack();
    // Passes the game PID directly to libhack.so so it can read memory from the main process
    // (parent→child process_vm_readv is allowed; sibling sock64 is blocked by Yama ptrace scope).
    public static native void nativeSetGamePid(int pid, int type);
    public static native void SettingValue(int code, boolean val);
    public static native void SettingMemory(int code, boolean val);
    public static native void SettingAim(int code, boolean val);
    public static native void SkinHack(int code);
    public static native void Skinbag(int code);
    public static native void Skinhelmet(int code);
    public static native void Range(int val);
    public static native void distances(float val);
    public static native void recoil(int val);
    public static native void recoil2(int val);
    public static native void recoil3(int val);
    public static native void Bulletspeed(float val);
    public static native void AimingSpeed(float val);
    public static native void Smoothness(float val);
    public static native void TouchSize(int val);
    public static native void TouchPosX(int val);
    public static native void TouchPosY(int val);
    public static native void WideView(int val);
    public static native void Target(int val);
    public static native void AimWhen(int val);
    public static native void AimBy(int val);
    public static native void RadarSize(float val);
    public static native int     getPlayerCount();
    public static native boolean isConnected();
    public static native boolean nativeIsReaderActive(); // true when direct reader in libhack.so has base
    public static native boolean isInLobby();
    public static native float   getPlayerHealth(int idx);
    public static native float   getPlayerDistance(int idx);
    public static native boolean isPlayerKnocked(int idx);
    public static native boolean isPlayerBot(int idx);
    public static native boolean isPlayerVisible(int idx);
    public static native String  getPlayerName(int idx);
    public static native float[] getHeadPos(int idx);
    public static native float[] getRootPos(int idx);
    public static native float[] getBones(int idx);
    public static native boolean hasBones(int idx);
    public static native float   getFOV();

    // ── Prefs ────────────────────────────────────────────────────────────────
    private SharedPreferences sp() {
        return getSharedPreferences("espValue", Context.MODE_PRIVATE);
    }
    private boolean cfg(String k)           { return sp().getBoolean(k, false); }
    private void    cfg(String k, boolean v){ sp().edit().putBoolean(k,v).apply(); }
    private int     cfgI(String k, int d)    { return sp().getInt(k, d); }
    private void    setCfgI(String k, int v){ sp().edit().putInt(k,v).apply(); }

    // ── ESP canvas ───────────────────────────────────────────────────────────
    private static class ESPView extends View {
        // Visual flags — set from menu AND restored from prefs on startup
        boolean showLine, showBox, showSkel, showDist, showHealth, showName;
        boolean showHeadDot, showAlert, showWeapon, showGrenade, showVehicle, showLootBox;

        private final Paint pLine    = mk(Color.RED,    2f,   false);
        private final Paint pBox     = mk(Color.GREEN,  1.5f, false);
        private final Paint pSkel    = mk(Color.WHITE,  1.5f, false);
        private final Paint pHealth  = mk(Color.GREEN,  3f,   false);
        private final Paint pKnock   = mk(Color.YELLOW, 3f,   false);
        private final Paint pHeadDot = mk(Color.CYAN,   4f,   true);
        private final Paint pText;
        private final Paint pAlert;

        ESPView(Context c) {
            super(c);
            setBackgroundColor(Color.TRANSPARENT);
            pText = new Paint();
            pText.setColor(Color.WHITE);
            pText.setTextSize(26f);
            pText.setAntiAlias(true);
            pText.setShadowLayer(3, 0, 0, Color.BLACK);
            pAlert = new Paint();
            pAlert.setColor(Color.RED);
            pAlert.setTextSize(28f);
            pAlert.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            pAlert.setAntiAlias(true);
        }

        private static Paint mk(int col, float w, boolean fill) {
            Paint p = new Paint();
            p.setColor(col); p.setStrokeWidth(w);
            p.setStyle(fill ? Paint.Style.FILL : Paint.Style.STROKE);
            p.setAntiAlias(true); return p;
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            // Direct reader (libhack.so) supersedes the sock64 socket connection check
            if (!isConnected()) { postInvalidateDelayed(100); return; }
            int count = getPlayerCount();
            for (int i = 0; i < count; i++) {
                float[] head = getHeadPos(i);
                float[] root = getRootPos(i);
                if (head == null || root == null) continue;
                float hx = head[0], hy = head[1], rx = root[0], ry = root[1];
                if (hx == 0 && hy == 0) continue;
                boolean knock = isPlayerKnocked(i);
                boolean bot   = isPlayerBot(i);
                float hp = getPlayerHealth(i);
                float bh = ry - hy;
                float bw = bh / 2.5f;
                Paint lineColor = knock ? pKnock : pLine;
                Paint boxColor  = knock ? pKnock : pBox;

                if (showLine)
                    c.drawLine(getWidth() / 2f, getHeight(), hx, hy, lineColor);
                if (showBox)
                    c.drawRect(hx - bw / 2, hy, hx + bw / 2, ry, boxColor);
                if (showHealth && hp > 0) {
                    pHealth.setStyle(Paint.Style.FILL);
                    c.drawRect(hx - bw / 2 - 6, ry - bh * (hp / 100f),
                               hx - bw / 2 - 2, ry, pHealth);
                }
                if (showSkel && hasBones(i)) {
                    float[] b = getBones(i);
                    if (b != null && b.length == 34) drawSkel(c, b);
                }
                if (showHeadDot)
                    c.drawCircle(hx, hy, 5f, pHeadDot);
                if (showName) {
                    String n = getPlayerName(i);
                    c.drawText(n != null ? n : "?", hx, hy - 6, pText);
                }
                if (showDist)
                    c.drawText(String.format("%.0fm", getPlayerDistance(i)), hx, hy - 22, pText);
                if (showAlert && !bot && !knock)
                    c.drawText("!", hx + bw / 2 + 4, hy + 10, pAlert);
            }
            postInvalidateDelayed(16);
        }

        private void drawSkel(Canvas c, float[] b) {
            // pairs of bone indices: each index = bone*2 (x at i, y at i+1)
            // order in b[]: head,neck,chest,pelvis,lSh,rSh,lElb,rElb,lWr,rWr,lTh,rTh,lKn,rKn,lAn,rAn,root
            int[][] pairs = {
                {0,2},{2,4},{4,6},{6,32},         // head-neck-chest-root
                {4,8},{4,10},{8,12},{12,16},        // chest-lSh-lElb-lWr
                {10,14},{14,18},                    // chest-rSh-rElb-rWr
                {6,20},{6,22},{20,24},{24,28},      // chest-lTh-lKn-lAn
                {22,26},{26,30}                     // rTh-rKn-rAn
            };
            for (int[] p : pairs) {
                int i1 = p[0], i2 = p[1];
                if (b[i1]==0 && b[i1+1]==0) continue;
                if (b[i2]==0 && b[i2+1]==0) continue;
                c.drawLine(b[i1], b[i1+1], b[i2], b[i2+1], pSkel);
            }
        }
    }

    // ── Service lifecycle ────────────────────────────────────────────────────
    private WindowManager wm;
    private View          mainContainer;  // single WM view holding icon+menu
    private View          iconView;       // floating logo shown when menu closed
    private View          menuPanel;      // the actual menu
    private ESPView       espView;
    private WindowManager.LayoutParams mainLp;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        ZKLog.init(this);
        ZKLog.log("onCreate() START");
        registerBpmListener();
        try {
            startForegroundSelf();
            ZKLog.log("startForeground OK");
        } catch (Exception e) { ZKLog.err("startForeground", e); }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        int[] dim = getScreenSize();
        ZKLog.log("screen=" + dim[0] + "x" + dim[1]);
        try {
            getReady(dim[0], dim[1]);
            ZKLog.log("getReady() OK — socket server thread started");
        } catch (Exception e) { ZKLog.err("getReady", e); }
        copyGamereaderLib();
        launchSock64();
        try {
            addESP(dim[0], dim[1]);
            ZKLog.log("addESP OK");
        } catch (Exception e) { ZKLog.err("addESP", e); }
        try {
            addFloatingMenu();
            ZKLog.log("addFloatingMenu OK — service fully started");
        } catch (Exception e) { ZKLog.err("addFloatingMenu", e); }
        ZKLog.log("onCreate() END");
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @SuppressWarnings("deprecation")
    private int[] getScreenSize() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.view.WindowMetrics wm2 = wm.getCurrentWindowMetrics();
            android.graphics.Rect bounds = wm2.getBounds();
            return new int[]{ bounds.width(), bounds.height() };
        }
        Point size = new Point();
        wm.getDefaultDisplay().getRealSize(size);
        return new int[]{ size.x, size.y };
    }

    private void startForegroundSelf() {
        String channelId = "zk_overlay";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                channelId, "ZeroKill Overlay", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(this, channelId)
            : new Notification.Builder(this);
        Notification n = nb.setContentTitle("ZeroKill")
            .setContentText("Overlay active")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build();
        startForeground(1337, n);
    }

    private volatile boolean watchdogRunning = false;
    private volatile boolean wasConnected    = false;

    // Live game PID cached by the BProcessManagerService listener — set when game starts, cleared on death.
    private volatile int mCachedGamePid = 0;

    // Set up the ProcessStartListener once so we know IMMEDIATELY when BGMI starts.
    private void registerBpmListener() {
        try {
            com.mundo.core.system.BProcessManagerService.setProcessStartListener(
                new com.mundo.core.system.BProcessManagerService.ProcessStartListener() {
                    @Override
                    public void onProcessStart(String packageName, int pid, int bpid) {
                        ZKLog.log("BPM listener: pkg=" + packageName + " pid=" + pid + " bpid=" + bpid);
                        String activePkg = getSharedPreferences("zk_pref", Context.MODE_PRIVATE)
                                .getString("activePkg", "com.pubg.imobile");
                        if (packageName.equals(activePkg) && pid > 0) {
                            mCachedGamePid = pid;
                            ZKLog.log("BPM listener: cached pid=" + pid + " for " + packageName);
                            int t = "com.pubg.imobile".equals(activePkg) ? 3
                                  : "com.vng.pubgmobile".equals(activePkg) ? 2 : 1;
                            ZKLog.log("BPM listener: calling nativeSetGamePid pid=" + pid + " type=" + t);
                            nativeSetGamePid(pid, t);
                        }
                    }
                    @Override
                    public void onProcessDied(String packageName) {
                        ZKLog.log("BPM listener: died pkg=" + packageName);
                        mCachedGamePid = 0;
                    }
                });
            ZKLog.log("registerBpmListener OK");
        } catch (Exception e) { ZKLog.err("registerBpmListener", e); }
    }

    // Find the game's PID by scanning /proc (works for MundoCore subprocesses too).
    // Returns 0 if not found. Logs all candidates found so we can debug the real name.
    private int findGamePid(String pkgName) {
        // Method BPM-cache: instant if BPM listener already fired for this game
        if (mCachedGamePid > 0 && new java.io.File("/proc/" + mCachedGamePid).exists()) {
            ZKLog.log("findGamePid BPM-cache: pid=" + mCachedGamePid);
            return mCachedGamePid;
        } else if (mCachedGamePid > 0) {
            ZKLog.log("findGamePid BPM-cache: pid=" + mCachedGamePid + " stale, clearing");
            mCachedGamePid = 0;
        }

        // Method vproc: scan MundoCore's virtual /proc dir.
        // createProc() writes virtual process name to getFilesDir()/proc/<bpid>/cmdline
        // removeProc() deletes it on process death — perfectly tracks liveness.
        try {
            java.io.File procRoot = new java.io.File(getFilesDir(), "proc");
            if (procRoot.isDirectory()) {
                java.io.File[] bpidDirs = procRoot.listFiles();
                if (bpidDirs != null) {
                    for (java.io.File bpidDir : bpidDirs) {
                        java.io.File cmdlineFile = new java.io.File(bpidDir, "cmdline");
                        if (!cmdlineFile.exists()) continue;
                        java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(cmdlineFile));
                        String virtualName = br.readLine(); br.close();
                        if (virtualName == null) continue;
                        virtualName = virtualName.trim();
                        ZKLog.log("vproc: bpid=" + bpidDir.getName() + " virtualName=" + virtualName);
                        if (virtualName.equals(pkgName)) {
                            int bpid = Integer.parseInt(bpidDir.getName());
                            String realProcName = getPackageName() + ":p" + bpid;
                            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                            if (am != null) {
                                List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                                if (procs != null) {
                                    for (ActivityManager.RunningAppProcessInfo info : procs) {
                                        if (info.processName.equals(realProcName)) {
                                            ZKLog.log("vproc match: bpid=" + bpid + " realProc=" + realProcName + " pid=" + info.pid);
                                            return info.pid;
                                        }
                                    }
                                }
                            }
                            ZKLog.log("vproc: cmdline found bpid=" + bpid + " but " + realProcName + " not in AM yet");
                        }
                    }
                }
            } else {
                ZKLog.log("vproc: procRoot not ready: " + procRoot.getAbsolutePath());
            }
        } catch (Exception e) { ZKLog.err("findGamePid_vproc", e); }

        // Method 0a: Check the PID cached by ArkApplication's AppLifecycleCallback.
        // The callback fires in the guest process and writes myPid() to a file.
        try {
            java.io.File pidFile = new java.io.File(getFilesDir(), "game_pid.txt");
            if (pidFile.exists()) {
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(pidFile));
                String[] parts = br.readLine().split(":", 2);
                br.close();
                if (parts.length == 2 && parts[0].equals(pkgName)) {
                    int cachedPid = Integer.parseInt(parts[1].trim());
                    if (cachedPid > 0 && new java.io.File("/proc/" + cachedPid).exists()) {
                        ZKLog.log("findGamePid from pid-file: pkg=" + pkgName + " pid=" + cachedPid);
                        return cachedPid;
                    } else if (cachedPid > 0) {
                        ZKLog.log("pid-file pid=" + cachedPid + " stale (not in /proc), ignoring");
                    }
                }
            }
        } catch (Exception ignored) {}

        // Method 0b: Use MundoCore's own BProcessManagerService.
        // CRITICAL: BProcessManagerService can hold STALE entries after game crashes.
        // Always verify /proc/$pid exists before trusting the PID.
        try {
            com.mundo.core.system.BProcessManagerService bpm =
                    com.mundo.core.system.BProcessManagerService.get();
            java.util.List<com.mundo.core.system.ProcessRecord> recs =
                    bpm.getPackageProcessAsUser(pkgName, 0);
            if (recs != null && !recs.isEmpty()) {
                for (com.mundo.core.system.ProcessRecord rec : recs) {
                    if (rec.pid > 0) {
                        boolean alive = new java.io.File("/proc/" + rec.pid).exists();
                        ZKLog.log("BProcessManagerService: pkg=" + pkgName
                                  + " proc=" + rec.processName + " pid=" + rec.pid
                                  + " alive=" + alive);
                        if (alive) return rec.pid;
                    }
                }
                ZKLog.log("BProcessManagerService: all PIDs for " + pkgName + " are stale");
            } else {
                ZKLog.log("BProcessManagerService: " + pkgName + " not running yet");
            }
        } catch (Exception e) { ZKLog.err("findGamePid_bpm", e); }

        // Method 1: ActivityManager — same-UID processes visible here (MundoCore runs game under our UID)
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                if (procs != null) {
                    for (ActivityManager.RunningAppProcessInfo info : procs) {
                        ZKLog.log("AM proc: " + info.processName + " pid=" + info.pid);
                        if (info.processName.equals(pkgName) ||
                            info.processName.startsWith(pkgName + ":")) {
                            ZKLog.log("findGamePid via AM: " + info.processName + " -> pid=" + info.pid);
                            return info.pid;
                        }
                    }
                }
            }
        } catch (Exception e) { ZKLog.err("findGamePid_AM", e); }

        // Method 2: /proc scan — per-file try-catch so one denied file doesn't abort the scan
        try {
            File proc = new File("/proc");
            File[] entries = proc.listFiles();
            if (entries != null) {
                for (File f : entries) {
                    String name = f.getName();
                    if (!name.matches("\\d+")) continue;
                    try {
                        File cmdlineFile = new File(f, "cmdline");
                        if (!cmdlineFile.exists()) continue;
                        char[] buf = new char[256];
                        FileReader fr = new FileReader(cmdlineFile);
                        int len = fr.read(buf); fr.close();
                        if (len <= 0) continue;
                        String cmdline = new String(buf, 0, len).split("\0")[0].trim();
                        if (!cmdline.isEmpty())
                            ZKLog.log("/proc scan: " + name + " -> " + cmdline);
                        if (cmdline.contains(pkgName)) {
                            int foundPid = Integer.parseInt(name);
                            ZKLog.log("findGamePid via /proc: " + cmdline + " -> pid=" + foundPid);
                            return foundPid;
                        }
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) { ZKLog.err("findGamePid_proc", e); }

        // Method 3: MundoCore BlackBox runs game as host:pN subprocess — NEVER as the game's
        // own package name. Identify it by checking maps for libUE4.so (BGMI engine lib).
        ZKLog.log("pkg name scan failed — trying libUE4.so map scan (MundoCore mode) ...");
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                if (procs != null) {
                    for (ActivityManager.RunningAppProcessInfo info : procs) {
                        if (hasGameLib(info.pid)) {
                            ZKLog.log("findGamePid by libUE4: " + info.processName + " pid=" + info.pid);
                            return info.pid;
                        }
                    }
                }
            }
        } catch (Exception e) { ZKLog.err("findGamePid_lib", e); }

        ZKLog.log("findGamePid: ALL methods failed for " + pkgName);
        return 0;
    }

    // Returns true if /proc/pid/maps contains libUE4.so (BGMI's Unreal Engine library)
    private boolean hasGameLib(int pid) {
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.FileReader("/proc/" + pid + "/maps"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("libUE4.so")) { br.close(); return true; }
            }
            br.close();
        } catch (Exception ignored) {}
        return false;
    }

    private void runSock64Once(File dest, String arg) {
        ZKLog.log("sock64 exec: path=" + dest.getAbsolutePath()
                  + " exists=" + dest.exists() + " canExec=" + dest.canExecute()
                  + " arg=" + arg);
        try {
            Process p = Runtime.getRuntime().exec(new String[]{dest.getAbsolutePath(), arg});
            ZKLog.log("sock64 exec OK — " + p.toString());
        } catch (Exception e) {
            ZKLog.err("sock64_exec", e);
        }
    }

    private void copyGamereaderLib() {
        try {
            String srcPath = getApplicationInfo().nativeLibraryDir + "/libgamereader.so";
            File src = new File(srcPath);
            File dst = new File(getFilesDir(), "libgamereader.so");
            if (!src.exists()) {
                ZKLog.log("copyGamereaderLib: src not found at " + srcPath);
                return;
            }
            if (dst.exists() && dst.length() == src.length()) {
                ZKLog.log("copyGamereaderLib: already up-to-date at " + dst);
                return;
            }
            java.io.FileInputStream fis = new java.io.FileInputStream(src);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            fis.close(); fos.close();
            dst.setExecutable(true, false);
            dst.setReadable(true, false);
            ZKLog.log("copyGamereaderLib: copied " + dst.length() + " bytes → " + dst);
        } catch (Exception e) {
            ZKLog.err("copyGamereaderLib", e);
        }
    }

    private void launchSock64() {
        watchdogRunning = true;
        new Thread(() -> {
            ZKLog.log("launchSock64 thread started");
            try {
                // Execute from nativeLibraryDir — that mount allows execution (not noexec)
                // libsock64exec.so is bundled in jniLibs/arm64-v8a/ and installed there by Android
                String nativeDir = getApplicationInfo().nativeLibraryDir;
                File dest = new File(nativeDir, "libsock64exec.so");
                ZKLog.log("sock64 path=" + dest.getAbsolutePath()
                          + " exists=" + dest.exists()
                          + " canExec=" + dest.canExecute()
                          + " size=" + dest.length());
                if (!dest.exists()) {
                    ZKLog.log("FATAL: libsock64exec.so not found in nativeLibraryDir — reinstall APK");
                    return;
                }
                String activePkg = getSharedPreferences("zk_pref", Context.MODE_PRIVATE)
                        .getString("activePkg", "com.pubg.imobile");
                ZKLog.log("sock64 activePkg=" + activePkg);

                // Try to get the game's actual PID — pass as numeric arg so sock64
                // skips the /proc scan entirely (handles MundoCore subprocess naming)
                // Map package name to typeeee so sock64 uses correct offsets
                // even when /proc/PID/cmdline isn't readable (MundoCore forks, not exec)
                int typeHint = 1;
                if ("com.pubg.imobile".equals(activePkg))   typeHint = 3;
                else if ("com.vng.pubgmobile".equals(activePkg)) typeHint = 2;

                int gamePid = findGamePid(activePkg);
                // Start the direct reader in libhack.so (runs in main process = parent of :p0)
                // process_vm_readv: parent→child is allowed; sibling sock64 is blocked by Yama scope 1
                if (gamePid > 0) {
                    ZKLog.log("nativeSetGamePid pid=" + gamePid + " type=" + typeHint + " → starting direct reader in main process");
                    nativeSetGamePid(gamePid, typeHint);
                } else {
                    ZKLog.log("WARN: gamePid=0 — waiting for game to start before setting up reader");
                }
                // Also launch sock64 as a watchdog / fallback (keeps socket server alive for isConnected())
                String sock64Arg = gamePid > 0 ? (gamePid + ":" + typeHint) : activePkg;
                ZKLog.log("sock64 arg -> " + sock64Arg + (gamePid > 0 ? " (PID:type)" : " (pkg name)"));
                runSock64Once(dest, sock64Arg);

                // Watchdog: check every second, relaunch after 15s disconnected
                int ticks = 0;
                int logTick = 0;
                while (watchdogRunning) {
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                    boolean connected = isConnected();
                    logTick++;
                    if (logTick >= 5) {
                        ZKLog.log("watchdog tick=" + ticks
                                  + " connected=" + connected
                                  + " players=" + (connected ? getPlayerCount() : -1));
                        logTick = 0;
                    }
                    if (!connected) {
                        if (wasConnected) {
                            ZKLog.log("SOCK DISCONNECTED — was connected before");
                            wasConnected = false;
                        }
                        ticks++;
                        if (ticks >= 15) {
                            // Re-query PID on every relaunch in case game just started
                            gamePid = findGamePid(activePkg);
                            if (gamePid > 0) {
                                ZKLog.log("watchdog: nativeSetGamePid pid=" + gamePid + " type=" + typeHint);
                                nativeSetGamePid(gamePid, typeHint);
                            }
                            sock64Arg = gamePid > 0 ? (gamePid + ":" + typeHint) : activePkg;
                            ZKLog.log("watchdog: relaunching sock64 arg=" + sock64Arg);
                            runSock64Once(dest, sock64Arg);
                            ticks = 0;
                        }
                    } else {
                        if (!wasConnected) {
                            ZKLog.log("SOCK CONNECTED! players=" + getPlayerCount());
                            wasConnected = true;
                        }
                        ticks = 0;
                    }
                }
            } catch (Exception e) {
                ZKLog.err("launchSock64", e);
            }
            ZKLog.log("launchSock64 thread exit watchdogRunning=" + watchdogRunning);
        }, "zk-watchdog").start();
    }

    @Override public void onDestroy() {
        ZKLog.log("onDestroy() — service being killed");
        watchdogRunning = false;
        stopHack();
        if (espView      != null) try { wm.removeView(espView);      } catch (Exception ignored) {}
        if (mainContainer!= null) try { wm.removeView(mainContainer);} catch (Exception ignored) {}
        ZKLog.close();
        super.onDestroy();
    }

    private void addESP(int w, int h) {
        espView = new ESPView(this);
        // Restore saved visual flags so ESP draws correctly after restart
        espView.showLine    = cfg("isline");
        espView.showBox     = cfg("isBox");
        espView.showSkel    = cfg("isskeleton");
        espView.showDist    = cfg("isdistance");
        espView.showHealth  = cfg("ishealth");
        espView.showName    = cfg("isName");
        espView.showHeadDot = cfg("ishead");
        espView.showAlert   = cfg("isalert");
        espView.showWeapon  = cfg("isweapon");
        espView.showGrenade = cfg("isthrow");
        espView.showVehicle = cfg("iscar");
        espView.showLootBox = cfg("islootbox");
        ZKLog.log("ESPView flags restored: line=" + espView.showLine
                  + " box=" + espView.showBox
                  + " skel=" + espView.showSkel
                  + " dist=" + espView.showDist
                  + " hp=" + espView.showHealth
                  + " name=" + espView.showName
                  + " hdot=" + espView.showHeadDot);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            w, h, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE |
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        wm.addView(espView, lp);
        // Kick off the draw loop immediately
        espView.post(() -> espView.invalidate());
    }

    // ── Single-view floating menu (icon + panel in one WM view) ──────────────
    private void addFloatingMenu() {
        mainLp = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT);
        mainLp.gravity = Gravity.TOP | Gravity.START;
        mainLp.x = 10;
        mainLp.y = 200;

        FrameLayout container = new FrameLayout(this);

        // ── Floating icon (shown when menu collapsed) ──────────────────────
        iconView = buildIcon();
        iconView.setVisibility(View.VISIBLE);
        container.addView(iconView);

        // ── Menu panel (shown when expanded) ──────────────────────────────
        menuPanel = buildMenuPanel();
        menuPanel.setVisibility(View.GONE);
        container.addView(menuPanel);

        mainContainer = container;

        // Drag + tap on icon → opens menu
        iconView.setOnTouchListener(new IconTouchListener());

        wm.addView(mainContainer, mainLp);
    }

    private View buildIcon() {
        TextView tv = new TextView(this);
        tv.setText("ZK");
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(14);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundColor(0xCC000000);
        tv.setPadding(18, 18, 18, 18);
        // round-ish appearance
        tv.setBackground(roundBg(0xCC000000, 0xFFFF4500, 36));
        return tv;
    }

    private View buildMenuPanel() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xEE0A0A0A);
        root.setMinimumWidth(dp(280));

        // ── Header row ───────────────────────────────────────────────────
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setBackgroundColor(0xFF1A1A1A);
        header.setPadding(dp(10), dp(6), dp(10), dp(6));
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("ZeroKill");
        title.setTextColor(0xFFFF4500);
        title.setTextSize(14);
        title.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        title.setLayoutParams(tp);

        // X button — collapses to icon
        TextView btnClose = new TextView(this);
        btnClose.setText("  ✕  ");
        btnClose.setTextColor(Color.WHITE);
        btnClose.setTextSize(14);
        btnClose.setOnClickListener(v -> {
            menuPanel.setVisibility(View.GONE);
            iconView.setVisibility(View.VISIBLE);
        });

        // Exit button — kills service
        TextView btnExit = new TextView(this);
        btnExit.setText("  EXIT  ");
        btnExit.setTextColor(0xFFFF4500);
        btnExit.setTextSize(11);
        btnExit.setOnClickListener(v -> stopSelf());

        header.addView(title);
        header.addView(btnExit);
        header.addView(btnClose);
        root.addView(header);

        // ── Tab nav ───────────────────────────────────────────────────────
        String[] tabNames = {"Visual", "Aim", "Memory", "Skin"};
        LinearLayout navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setBackgroundColor(0xFF111111);

        LinearLayout[] tabContents = {
            buildVisualTab(),
            buildAimTab(),
            buildMemoryTab(),
            buildSkinTab()
        };
        // scroll wrap
        ScrollView[] scrolls = new ScrollView[4];
        LinearLayout contentHolder = new LinearLayout(this);
        contentHolder.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < 4; i++) {
            ScrollView sv = new ScrollView(this);
            sv.addView(tabContents[i]);
            sv.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            scrolls[i] = sv;
            contentHolder.addView(sv);
        }

        TextView[] navBtns = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView nb = new TextView(this);
            nb.setText(tabNames[i]);
            nb.setTextColor(i == 0 ? 0xFFFF4500 : 0xFFAAAAAA);
            nb.setTextSize(11);
            nb.setGravity(Gravity.CENTER);
            nb.setPadding(dp(6), dp(8), dp(6), dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            nb.setLayoutParams(lp);
            nb.setOnClickListener(v -> {
                for (int j = 0; j < 4; j++) {
                    scrolls[j].setVisibility(j == idx ? View.VISIBLE : View.GONE);
                    navBtns[j].setTextColor(j == idx ? 0xFFFF4500 : 0xFFAAAAAA);
                }
            });
            navBtns[i] = nb;
            navRow.addView(nb);
        }

        root.addView(navRow);
        root.addView(contentHolder);
        return root;
    }

    // ── Tab contents ─────────────────────────────────────────────────────────

    private LinearLayout buildVisualTab() {
        LinearLayout ll = tabLayout();
        addChk(ll, "ESP Line",     "isline",     2,  false);
        addChk(ll, "Box ESP",      "isBox",      3,  false);
        addChk(ll, "Skeleton",     "isskeleton", 4,  false);
        addChk(ll, "Distance",     "isdistance", 5,  false);
        addChk(ll, "Health Bar",   "ishealth",   6,  false);
        addChk(ll, "Name Tag",     "isName",     7,  false);
        addChk(ll, "Head Dot",     "ishead",     8,  false);
        addChk(ll, "Alert",        "isalert",    9,  false);
        addChk(ll, "Weapon",       "isweapon",   10, false);
        addChk(ll, "Throwables",   "isthrow",    11, false);
        addChk(ll, "Loot Box",     "islootbox",  14, false);
        addChk(ll, "Vehicle ESP",  "iscar",      12, false);
        addChk(ll, "Weapon Icon",  "isweapico",  16, false);
        addChk(ll, "No Bot",       "isnobot",    15, false);
        addSeekI(ll, "Radar Size", "radarSize", 0, 300, 0, v -> RadarSize(v));
        return ll;
    }

    private LinearLayout buildAimTab() {
        LinearLayout ll = tabLayout();
        addSwi(ll, "Aimbot",      "aimbot",    3, true);
        addSwi(ll, "Touch Aim",   "touchaim",  2, false);
        addSwi(ll, "Ignore Bot",  "aimnobot",  3, false);
        addSwi(ll, "Prediction",  "predict",   4, false);
        addSeekI(ll, "Range",     "getrangeAim",   0, 600, 300,  v -> Range(v));
        addSeekI(ll, "Distance",  "Distances",     0, 500, 300,  v -> distances(v));
        addSeekI(ll, "Aim Speed", "AimingSpeed",   1, 300, 100,  v -> AimingSpeed(v));
        addSeekI(ll, "Smoothness","smoothness",    1, 100, 20,   v -> Smoothness(v));
        addSeekI(ll, "Touch Size","touchsize",     0, 500, 300,  v -> TouchSize(v));
        addSeekI(ll, "Touch X",   "posX",          0, 1080, 540, v -> TouchPosX(v));
        addSeekI(ll, "Touch Y",   "posY",          0, 1920, 960, v -> TouchPosY(v));
        return ll;
    }

    private LinearLayout buildMemoryTab() {
        LinearLayout ll = tabLayout();
        addSwi(ll, "Less Recoil",    "lessrecoil",  1, true);
        addSwi(ll, "Small Crosshair","smallcross",  2, true);
        addSwi(ll, "Wide View",      "wideview_sw", 4, true);
        addSeekI(ll, "V-Recoil",   "getrecoilAim",  0, 100, 0, v -> recoil(v));
        addSeekI(ll, "H-Recoil",   "getrecoilAim2", 0, 100, 0, v -> recoil2(v));
        addSeekI(ll, "Recovery",   "getrecoilAim3", 0, 100, 0, v -> recoil3(v));
        addSeekI(ll, "Wide View",  "getwideview",   0, 90,  0, v -> WideView(v));
        return ll;
    }

    private LinearLayout buildSkinTab() {
        LinearLayout ll = tabLayout();
        // Outfit
        addSectionLabel(ll, "— Outfit —");
        String[] outfits = {"BloodRaven","GoldenPharaoh","Avalanche","Poseidon","ArcaneJester",
            "Silvanus","Marmoris","Fiore","Ignis","WhiteMummy","Galadria","FlameWraith",
            "Majestic","Bramble","Nether","Swan","Celestial","SnowStar","Arctic","Feral",
            "Vampyra","Serene","Mercury","Luminous","Origin","Serpengleam","Shinobi","Foxy",
            "Glacial","BoxerBolt","Dandy","Neptune","Noctum","Crimson"};
        for (int i = 0; i < outfits.length; i++) {
            final int code = i + 1;
            addSkinChk(ll, outfits[i], "skin_" + code, () -> SkinHack(code));
        }
        // Bag
        addSectionLabel(ll, "— Bag —");
        String[] bags = {"Poseidon","Mystique","Ancient","Galadria","Alfheim"};
        for (int i = 0; i < bags.length; i++) {
            final int code = i + 1;
            addSkinChk(ll, bags[i], "bag_" + code, () -> Skinbag(code));
        }
        // Helmet
        addSectionLabel(ll, "— Helmet —");
        String[] helmets = {"Inferno","Auric","Galadria","Shining","Kingdom"};
        for (int i = 0; i < helmets.length; i++) {
            final int code = i + 1;
            addSkinChk(ll, helmets[i], "helmet_" + code, () -> Skinhelmet(code));
        }
        return ll;
    }

    // ── UI helpers ───────────────────────────────────────────────────────────

    interface Cb { void run(int v); }
    interface Cb0 { void run(); }

    private LinearLayout tabLayout() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(8), dp(4), dp(8), dp(4));
        return ll;
    }

    private void addSectionLabel(LinearLayout ll, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFFF4500);
        tv.setTextSize(11);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(6), 0, dp(2));
        ll.addView(tv);
    }

    private void addChk(LinearLayout ll, String label, String key, int code, boolean isMemory) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(Color.WHITE);
        cb.setTextSize(13);
        cb.setChecked(cfg(key));
        cb.setOnCheckedChangeListener((b, on) -> {
            cfg(key, on);
            if (isMemory) SettingMemory(code, on);
            else          SettingValue(code, on);
            ZKLog.log("Feature TOGGLE: code=" + code + " label=" + label + " on=" + on
                      + " connected=" + isConnected());
            // sync ESP draw flags
            if (espView == null) {
                ZKLog.log("WARN: espView is null — toggle has no effect!");
                return;
            }
            switch (code) {
                case 2:  espView.showLine    = on; break;
                case 3:  espView.showBox     = on; break;
                case 4:  espView.showSkel    = on; break;
                case 5:  espView.showDist    = on; break;
                case 6:  espView.showHealth  = on; break;
                case 7:  espView.showName    = on; break;
                case 8:  espView.showHeadDot = on; break;
                case 9:  espView.showAlert   = on; break;
                case 10: espView.showWeapon  = on; break;
                case 11: espView.showGrenade = on; break;
                case 12: espView.showVehicle = on; break;
                case 14: espView.showLootBox = on; break;
            }
            ZKLog.log("Feature SET: code=" + code + " espView.showLine=" + espView.showLine
                      + " showBox=" + espView.showBox + " showSkel=" + espView.showSkel);
        });
        ll.addView(cb);
    }

    private void addSwi(LinearLayout ll, String label, String key, int code, boolean isMemory) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(2), 0, dp(2));
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(this);
        sw.setChecked(cfg(key));
        sw.setOnCheckedChangeListener((b, on) -> {
            cfg(key, on);
            if (isMemory) SettingMemory(code, on);
            else          SettingAim(code, on);
        });
        row.addView(tv);
        row.addView(sw);
        ll.addView(row);
    }

    private void addSkinChk(LinearLayout ll, String label, String key, Cb0 apply) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(Color.WHITE);
        cb.setTextSize(12);
        cb.setChecked(cfg(key));
        cb.setOnCheckedChangeListener((b, on) -> { cfg(key, on); apply.run(); });
        ll.addView(cb);
    }

    private void addSeekI(LinearLayout ll, String label, String key,
                          int min, int max, int def, Cb cb) {
        int saved = cfgI(key, def);
        TextView tv = new TextView(this);
        tv.setTextColor(0xFFCCCCCC);
        tv.setTextSize(11);
        tv.setText(label + ": " + saved);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(saved - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                int v = p + min;
                tv.setText(label + ": " + v);
                setCfgI(key, v);
                cb.run(v);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        ll.addView(tv);
        ll.addView(sb);
    }

    // ── Icon touch: drag the whole WM view, tap to open menu ─────────────────
    private class IconTouchListener implements View.OnTouchListener {
        private int   iX, iY;
        private float iTX, iTY;
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    iX  = mainLp.x; iY  = mainLp.y;
                    iTX = e.getRawX(); iTY = e.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    mainLp.x = iX + (int)(e.getRawX() - iTX);
                    mainLp.y = iY + (int)(e.getRawY() - iTY);
                    wm.updateViewLayout(mainContainer, mainLp);
                    return true;
                case MotionEvent.ACTION_UP:
                    int dx = (int)(e.getRawX() - iTX);
                    int dy = (int)(e.getRawY() - iTY);
                    if (Math.abs(dx) < 10 && Math.abs(dy) < 10) {
                        // tap — open menu
                        iconView.setVisibility(View.GONE);
                        menuPanel.setVisibility(View.VISIBLE);
                    }
                    return true;
            }
            return false;
        }
    }

    // ── Utils ────────────────────────────────────────────────────────────────
    @SuppressWarnings("deprecation")
    private int overlayType() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
    }

    private int dp(int v) {
        return (int)(v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private android.graphics.drawable.GradientDrawable roundBg(int fill, int stroke, int radius) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(fill);
        d.setStroke(3, stroke);
        d.setCornerRadius(radius);
        return d;
    }
}
