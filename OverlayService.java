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
import android.graphics.Path;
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
import android.widget.ImageView;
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

    static { System.loadLibrary("esterr"); }

    // ── JNI ─────────────────────────────────────────────────────────────────
    public static native void getReady(int w, int h);
    public static native void setScreenSize(int w, int h);
    public static native void stopHack();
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
    public static native void AimingSpeed(float val);
    public static native void Smoothness(float val);
    public static native void TouchSize(int val);
    public static native void TouchPosX(int val);
    public static native void TouchPosY(int val);
    public static native void WideView(int val);
    public static native void RadarSize(float val);
    public static native int     getPlayerCount();
    public static native boolean isConnected();
    public static native float   getPlayerHealth(int idx);
    public static native float   getPlayerDistance(int idx);
    public static native boolean isPlayerKnocked(int idx);
    public static native boolean isPlayerBot(int idx);
    public static native boolean isPlayerVisible(int idx);
    public static native float   getPlayerDepth(int idx);
    public static native float[] getPlayerViewDir(int idx);
    public static native String  getPlayerName(int idx);
    public static native float[] getHeadPos(int idx);
    public static native float[] getRootPos(int idx);
    public static native float[] getBones(int idx);
    public static native boolean hasBones(int idx);

    // ── Prefs ────────────────────────────────────────────────────────────────
    private SharedPreferences sp() {
        return getSharedPreferences("espValue", Context.MODE_PRIVATE);
    }
    private static final java.util.Set<String> ESP_DEFAULT_ON =
        new java.util.HashSet<>(java.util.Arrays.asList("isBox", "ishealth", "isName", "ishead"));
    private boolean cfg(String k)           { return sp().getBoolean(k, ESP_DEFAULT_ON.contains(k)); }
    private void    cfg(String k, boolean v){ sp().edit().putBoolean(k,v).apply(); }
    private int     cfgI(String k, int d)    { return sp().getInt(k, d); }
    private void    setCfgI(String k, int v){ sp().edit().putInt(k,v).apply(); }

    // ── ESP canvas ───────────────────────────────────────────────────────────
    private static class ESPView extends View {
        // Visual flags, set from the menu and restored from prefs on startup
        boolean showLine, showBox, showSkel, showDist, showHealth, showName;
        boolean showHeadDot, showAlert, showCounter;

        private static final float COUNT_RADIUS_M = 300f;
        private static final int   COL_ENEMY_VIS = Color.GREEN;
        private static final int   COL_ENEMY_HID = Color.RED;
        private static final int   COL_BOT_VIS   = Color.WHITE;
        private static final int   COL_BOT_HID   = Color.BLACK;

        private final Paint pStroke  = mk(Color.WHITE, 2f,   false);
        private final Paint pSkel    = mk(Color.WHITE, 1.5f, false);
        private final Paint pBox     = mk(Color.CYAN,  1.5f, false);
        private final Paint pHeadDot = mk(Color.YELLOW, 0f,  true);
        private final Paint pHpBg    = mk(Color.argb(150, 0, 0, 0), 0f, true);
        private final Paint pHpFill  = mk(Color.GREEN, 0f,   true);
        private final Paint pHpOut   = mk(Color.BLACK, 1.5f, false);
        private final Paint pText;
        private final Paint pArrow   = mk(Color.RED, 0f, true);
        private final Paint pPill    = mk(Color.argb(170, 0, 0, 0), 0f, true);
        private final Paint pCounter;
        private final Paint pSep;
        private final Paint pDot     = mk(Color.RED, 0f, true);

        ESPView(Context c) {
            super(c);
            setBackgroundColor(Color.TRANSPARENT);
            pText = new Paint();
            pText.setColor(Color.WHITE);
            pText.setAntiAlias(true);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setShadowLayer(3, 0, 0, Color.BLACK);
            pCounter = new Paint(pText);
            pCounter.setTextAlign(Paint.Align.LEFT);
            pCounter.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            pSep = new Paint(pText);
            pSep.setTextAlign(Paint.Align.LEFT);
            pSep.setColor(Color.GRAY);
        }

        private static Paint mk(int col, float w, boolean fill) {
            Paint p = new Paint();
            p.setColor(col); p.setStrokeWidth(w);
            p.setStyle(fill ? Paint.Style.FILL : Paint.Style.STROKE);
            p.setAntiAlias(true); return p;
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            setScreenSize(Math.max(w, h), Math.min(w, h));
        }

        private static int lineColor(boolean bot, boolean visible) {
            if (bot) return visible ? COL_BOT_VIS : COL_BOT_HID;
            return visible ? COL_ENEMY_VIS : COL_ENEMY_HID;
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            if (!isConnected()) { postInvalidateDelayed(100); return; }
            float density = getResources().getDisplayMetrics().density;
            int sw = getWidth(), sh = getHeight();

            // Counter pill is top-centre; ESP lines start from its bottom edge.
            float pillH  = 28f * density;
            float pillCy = sh * 0.10f;
            float anchorX = sw / 2f, anchorY = pillCy + pillH / 2f;

            int count = getPlayerCount();
            int enemies = 0, bots = 0;
            float[][] arrows = new float[count][];
            int arrowCount = 0;

            for (int i = 0; i < count; i++) {
                float[] head = getHeadPos(i);
                float[] root = getRootPos(i);
                if (head == null || root == null) continue;
                float dist   = getPlayerDistance(i);
                boolean bot  = isPlayerBot(i);
                boolean knock= isPlayerKnocked(i);
                boolean vis  = isPlayerVisible(i);
                boolean inRadius = dist <= COUNT_RADIUS_M;
                if (inRadius) { if (bot) bots++; else enemies++; }

                // Edge arrow for each enemy in range (not bots, not knocked)
                if (showAlert && inRadius && !bot && !knock) {
                    float[] dir = getPlayerViewDir(i);
                    if (dir != null && arrowCount < arrows.length) arrows[arrowCount++] = dir;
                }

                // Behind the camera: nothing to draw on the body
                if (getPlayerDepth(i) <= 1f) continue;

                float hx = head[0], hy = head[1], rx = root[0], ry = root[1];
                float bh = Math.abs(ry - hy);
                if (bh < 2f) continue;
                float bw = bh / 2.5f;
                float top = Math.min(hy, ry), bottom = Math.max(hy, ry);
                if (hx + bw / 2 < 0 || hx - bw / 2 > sw || bottom < 0 || top > sh) continue;

                int col = lineColor(bot, vis);
                if (showLine) {
                    pStroke.setColor(col);
                    c.drawLine(anchorX, anchorY, hx, hy, pStroke);
                }
                if (showSkel && hasBones(i)) {
                    float[] b = getBones(i);
                    if (b != null && b.length == 34) drawSkel(c, b, col);
                }
                if (showBox)
                    c.drawRect(hx - bw / 2, top, hx + bw / 2, bottom, pBox);
                if (showHeadDot)
                    c.drawCircle(hx, hy, 3.5f * density, pHeadDot);

                // Labels scale with the body size so they stay attached to the head at any distance
                float ts = Math.max(9f * density, Math.min(18f * density, bh * 0.10f));
                pText.setTextSize(ts);
                float hpH = Math.max(3f * density, Math.min(6f * density, bh * 0.04f));
                float hpW = Math.max(24f * density, Math.min(60f * density, bw * 1.1f));
                float hpTop = hy - Math.max(bh * 0.08f, 3f * density) - hpH;

                if (showHealth) {
                    float hp = Math.max(0f, Math.min(100f, getPlayerHealth(i)));
                    c.drawRect(hx - hpW / 2, hpTop, hx + hpW / 2, hpTop + hpH, pHpBg);
                    pHpFill.setColor(hp <= 33f ? Color.RED : hp <= 66f ? Color.YELLOW : Color.GREEN);
                    c.drawRect(hx - hpW / 2, hpTop, hx - hpW / 2 + hpW * hp / 100f, hpTop + hpH, pHpFill);
                    c.drawRect(hx - hpW / 2, hpTop, hx + hpW / 2, hpTop + hpH, pHpOut);
                }
                if (showName) {
                    String n = getPlayerName(i);
                    String label = (i + 1) + ": " + (n != null && !n.isEmpty() ? n : (bot ? "BOT" : "?"));
                    c.drawText(label, hx, hpTop - 3f * density, pText);
                }
                if (showDist)
                    c.drawText(String.format("%.0f M", dist), rx, bottom + Math.max(bh * 0.06f, 4f * density) + ts, pText);
            }

            if (showAlert)
                for (int k = 0; k < arrowCount; k++) drawEdgeArrow(c, arrows[k], density);
            if (showCounter)
                drawCounter(c, enemies, bots, density, pillCy, pillH);
            postInvalidateDelayed(16);
        }

        // Arrow on a rectangle inset from the screen edges, pointing toward the enemy's direction
        private void drawEdgeArrow(Canvas c, float[] d, float density) {
            float ex = d[0], ey = -d[1];          // camera right = +x, camera up = screen -y
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float hx = cx - 48f * density, hy = cy - 48f * density;
            float sx = Math.abs(ex) > 1e-6f ? hx / Math.abs(ex) : Float.MAX_VALUE;
            float sy = Math.abs(ey) > 1e-6f ? hy / Math.abs(ey) : Float.MAX_VALUE;
            float s  = Math.min(sx, sy);
            float px = cx + ex * s, py = cy + ey * s;
            float size = 14f * density;
            Path p = new Path();
            p.moveTo(px + ex * size, py + ey * size);
            p.lineTo(px - ex * size * 0.5f - ey * size * 0.7f, py - ey * size * 0.5f + ex * size * 0.7f);
            p.lineTo(px - ex * size * 0.5f + ey * size * 0.7f, py - ey * size * 0.5f - ex * size * 0.7f);
            p.close();
            c.drawPath(p, pArrow);
        }

        // Top-centre pill. States: Clear | Enemy - N | Bot - N | Enemy - N  Bot - M
        private void drawCounter(Canvas c, int enemies, int bots, float density, float cy, float h) {
            pCounter.setTextSize(h * 0.55f);
            pSep.setTextSize(h * 0.55f);
            java.util.ArrayList<String> parts = new java.util.ArrayList<>();
            java.util.ArrayList<Integer> dots = new java.util.ArrayList<>();
            if (enemies == 0 && bots == 0) {
                parts.add("Clear"); dots.add(Color.GREEN);
            } else {
                if (enemies > 0) { parts.add("Enemy - " + enemies); dots.add(Color.RED); }
                if (bots > 0)    { parts.add("Bot - " + bots);      dots.add(Color.WHITE); }
            }
            float gap = h * 0.25f, dotR = h * 0.18f;
            float total = 0;
            for (int k = 0; k < parts.size(); k++) {
                if (k > 0) total += gap * 2 + pSep.measureText("|");
                total += dotR * 2 + gap + pCounter.measureText(parts.get(k));
            }
            float pad = h * 0.7f;
            float left = getWidth() / 2f - (total + pad * 2) / 2f;
            c.drawRoundRect(new android.graphics.RectF(left, cy - h / 2, left + total + pad * 2, cy + h / 2),
                            h / 2, h / 2, pPill);
            float baseY = cy - (pCounter.descent() + pCounter.ascent()) / 2f;
            float x = left + pad;
            for (int k = 0; k < parts.size(); k++) {
                if (k > 0) {
                    c.drawText("|", x + gap, baseY, pSep);
                    x += gap * 2 + pSep.measureText("|");
                }
                pDot.setColor(dots.get(k));
                c.drawCircle(x + dotR, cy, dotR, pDot);
                x += dotR * 2 + gap;
                pCounter.setColor(Color.WHITE);
                c.drawText(parts.get(k), x, baseY, pCounter);
                x += pCounter.measureText(parts.get(k));
            }
        }

        private void drawSkel(Canvas c, float[] b, int col) {
            // pairs of bone indices: each index = bone*2 (x at i, y at i+1)
            // order in b[]: head,neck,chest,pelvis,lSh,rSh,lElb,rElb,lWr,rWr,lTh,rTh,lKn,rKn,lAn,rAn,root
            int[][] pairs = {
                {0,2},{2,4},{4,6},{6,32},         // head-neck-chest-root
                {4,8},{4,10},{8,12},{12,16},        // chest-lSh-lElb-lWr
                {10,14},{14,18},                    // chest-rSh-rElb-rWr
                {6,20},{6,22},{20,24},{24,28},      // chest-lTh-lKn-lAn
                {22,26},{26,30}                     // rTh-rKn-rAn
            };
            pSkel.setColor(col);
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
        launchWatchdog();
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
            return landscapeSize(bounds.width(), bounds.height());
        }
        Point size = new Point();
        wm.getDefaultDisplay().getRealSize(size);
        return landscapeSize(size.x, size.y);
    }

    // BGMI renders landscape; the reader's projection must use the same orientation.
    private static int[] landscapeSize(int a, int b) {
        return new int[]{ Math.max(a, b), Math.min(a, b) };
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

    // Set up the ProcessStartListener once so we know IMMEDIATELY when BGMI starts.
    private void registerBpmListener() {
        try {
            com.mundo.core.system.BProcessManagerService.setProcessStartListener(
                new com.mundo.core.system.BProcessManagerService.ProcessStartListener() {
                    @Override
                    public void onProcessStart(String packageName, int pid, int bpid) {
                        ZKLog.log("BPM listener: pkg=" + packageName + " pid=" + pid + " bpid=" + bpid);

                    }
                    @Override
                    public void onProcessDied(String packageName) {
                        ZKLog.log("BPM listener: died pkg=" + packageName);
                    }
                });
            ZKLog.log("registerBpmListener OK");
        } catch (Exception e) { ZKLog.err("registerBpmListener", e); }
    }

    private void launchWatchdog() {
        watchdogRunning = true;
        new Thread(() -> {
            int logTick = 0;
            while (watchdogRunning) {
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                boolean connected = isConnected();
                if (connected && !wasConnected) ZKLog.log("SOCK CONNECTED! players=" + getPlayerCount());
                if (!connected && wasConnected) ZKLog.log("SOCK DISCONNECTED");
                wasConnected = connected;
                if (++logTick >= 5) {
                    ZKLog.log("watchdog connected=" + connected + " players=" + (connected ? getPlayerCount() : -1));
                    logTick = 0;
                }
            }
        }, "zk-watchdog").start();
    }

    // Closing the app from recents ends the overlay (icon, menu and ESP are removed in onDestroy)
    @Override public void onTaskRemoved(Intent rootIntent) {
        ZKLog.log("onTaskRemoved() — stopping overlay");
        stopSelf();
        super.onTaskRemoved(rootIntent);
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
        espView.showCounter = cfg("iscounter");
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
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN |
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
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
        try {
            menuPanel = buildMenuPanel();
        } catch (Exception e) {
            ZKLog.err("buildMenuPanel", e);
            menuPanel = new View(this);   // keep the icon working even if the menu fails
        }
        menuPanel.setVisibility(View.GONE);
        container.addView(menuPanel);

        mainContainer = container;

        // Drag + tap on icon → opens menu
        iconView.setOnTouchListener(new IconTouchListener());

        wm.addView(mainContainer, mainLp);
    }

    private View buildIcon() {
        // Floating logo: circle-cropped image, transparent outside the circle
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.zk_menu_icon);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setAdjustViewBounds(false);
        int sz = dp(56);
        iv.setLayoutParams(new FrameLayout.LayoutParams(sz, sz));
        return iv;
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
        String[] tabNames = {"Visual", "Memory"};
        LinearLayout navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setBackgroundColor(0xFF111111);

        LinearLayout[] tabContents = {
            buildVisualTab(),
            buildMemoryTab()
        };
        // scroll wrap
        final int nTabs = tabNames.length;
        ScrollView[] scrolls = new ScrollView[nTabs];
        LinearLayout contentHolder = new LinearLayout(this);
        contentHolder.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < nTabs; i++) {
            ScrollView sv = new ScrollView(this);
            sv.addView(tabContents[i]);
            sv.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            scrolls[i] = sv;
            contentHolder.addView(sv);
        }

        TextView[] navBtns = new TextView[nTabs];
        for (int i = 0; i < nTabs; i++) {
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
                for (int j = 0; j < nTabs; j++) {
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
        addChk(ll, "ESP Line",      "isline",     2,  false);
        addChk(ll, "Box ESP",       "isBox",      3,  false);
        addChk(ll, "Skeleton",      "isskeleton", 4,  false);
        addChk(ll, "Distance",      "isdistance", 5,  false);
        addChk(ll, "Health Bar",    "ishealth",   6,  false);
        addChk(ll, "Name Tag",      "isName",     7,  false);
        addChk(ll, "Head Dot",      "ishead",     8,  false);
        addChk(ll, "Alert Arrow",   "isalert",    9,  false);
        addChk(ll, "Enemy Counter", "iscounter",  20, false);
        return ll;
    }

    private LinearLayout buildMemoryTab() {
        LinearLayout ll = tabLayout();
        addSwi(ll, "Small Crosshair", "smallcross", 2, true);
        addSwi(ll, "Wide View",       "wideview_sw", 4, true);
        addSeekI(ll, "Wide View",     "getwideview", 0, 90, 0, v -> WideView(v));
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
                case 20: espView.showCounter = on; break;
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
