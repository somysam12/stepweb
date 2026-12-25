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
import androidx.core.content.res.ResourcesCompat;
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

    // EsterLog — comprehensive logger to /storage/emulated/0/Download/ZeroFail.txt ──
    static final class EsterLog {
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

    // JNI
    public static native void getReady(int w, int h);
    public static native void setScreenSize(int w, int h);
    public static native void stopHack();
    public static native void SettingValue(int code, boolean val);
    public static native void SettingMemory(int code, boolean val);
    public static native void SettingAim(int code, boolean val);
    public static native void Range(int val);
    public static native void Target(int val);
    public static native void distances(float val);
    public static native void AimingSpeed(float val);
    public static native void Smoothness(float val);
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
    public static native int     getPlayerWeaponId(int idx);
    public static native float[] getVehicleInfo();
    public static native String[] getVehicleNames();
    public static native float[] getGrenadeInfo();

    // Prefs
    private SharedPreferences sp() {
        return getSharedPreferences("espValue", Context.MODE_PRIVATE);
    }
    private static final java.util.Set<String> ESP_DEFAULT_ON =
        new java.util.HashSet<>(java.util.Arrays.asList("isBox", "ishealth", "isName", "ishead", "isvehicle", "isgrenade", "isweapon"));
    private boolean cfg(String k)           { return sp().getBoolean(k, ESP_DEFAULT_ON.contains(k)); }
    private void    cfg(String k, boolean v){ sp().edit().putBoolean(k,v).apply(); }
    private int     cfgI(String k, int d)    { return sp().getInt(k, d); }
    private void    setCfgI(String k, int v){ sp().edit().putInt(k,v).apply(); }

    // ESP canvas
    private static Typeface FONT;

    // EsterFont medium for every text draw (Canvas and menu)
    static Typeface font(Context c) {
        if (FONT == null) {
            try {
                FONT = ResourcesCompat.getFont(c.getApplicationContext(), R.font.esterfont_medium);
            } catch (Exception e) {
                FONT = null;
            }
            if (FONT == null) FONT = Typeface.DEFAULT;
        }
        return FONT;
    }

    private static class ESPView extends View {
        // Visual flags, set from the menu and restored from prefs on startup
        boolean showLine, showBox, showSkel, showDist, showHealth, showName, showWeapon;
        static volatile float aimDistM = 200f;   // aim max distance (m), distance text turns red beyond it
        boolean showHeadDot, showAlert, showCounter;
        boolean showVehicle, showGrenade;
        private final Paint pGrenFill   = mk(Color.argb(60, 255, 70, 50), 0f, true);
        private final Paint pGrenStroke = mk(Color.rgb(255, 70, 50), 2f, false);
        private final Paint pWarnBg     = mk(Color.argb(200, 20, 10, 12), 0f, true);
        private final Paint pWarnText   = new Paint();
        private final Paint pWater      = new Paint();
        private final Paint pExpiry     = new Paint();
        private float[] lastGren;
        private long    lastGrenMs;
        private String  expiryCache = "";
        private long    expiryMs;
        private static final int GREN_STRIDE = 5 + 16 * 3;
        private static final long GREN_STILL_MAX_MS = 2000L;  // a grenade that sits this long is a stale actor
        private float stillX = -1e9f, stillY = -1e9f;
        private long  stillSince;
        // Aim FOV circle (screen centre, radius = aim range in px)
        volatile boolean aimOn, showFov;
        volatile float   fovR = 300f;
        private static volatile boolean drawErrLogged = false;

        private static final float COUNT_RADIUS_M = 400f;
        private static final int   COL_ENEMY_VIS = Color.GREEN;
        private static final int   COL_ENEMY_HID = Color.RED;
        private static final int   COL_BOT_VIS   = Color.WHITE;
        private static final int   COL_BOT_HID   = Color.BLACK;

        private final Paint pStroke  = mk(Color.WHITE, 2f,   false);
        private final Paint pSkel    = mk(Color.WHITE, 1.5f, false);
        private final Paint pBox     = mk(Color.GREEN, 1.5f, false);
        private final Paint pBoxFill = mk(Color.GREEN, 0f,   true);
        private final Paint pHeadDot = mk(Color.YELLOW, 1.5f, false);   // ring only, not filled
        private final Paint pHpBg    = mk(Color.argb(150, 0, 0, 0), 0f, true);
        private final Paint pHpFill  = mk(Color.GREEN, 0f,   true);
        private final Paint pHpOut   = mk(Color.BLACK, 1.5f, false);
        private final Paint pText;
        private final Paint pArrow   = mk(Color.RED, 0f, true);
        private final Paint pPill    = mk(Color.argb(115, 255, 221, 0), 0f, true);   // transparent yellow
        private final Paint pCounter;
        private final Paint pSep;
        private final Paint pDot     = mk(Color.RED, 0f, true);
        private final Paint pFov     = mk(Color.argb(140, 255, 255, 255), 1.2f, false);

        ESPView(Context c) {
            super(c);
            setBackgroundColor(Color.TRANSPARENT);
            pText = new Paint();
            pText.setTypeface(font(c));
            pText.setColor(Color.WHITE);
            pText.setAntiAlias(true);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setShadowLayer(3, 0, 0, Color.BLACK);
            pCounter = new Paint(pText);
            pCounter.setTextAlign(Paint.Align.LEFT);
            pCounter.setTypeface(font(getContext()));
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

        // Weapon name from the player's weapon item ID (Zyrox Items table)
        static String weaponName(int id) {
            // Weapon item IDs from the reference item table (javadwoz). Unknown IDs show as "ID n".
            if (id < 100000 || id >= 200000) return "";
            switch (id) {
                case 101001: return "AKM";
                case 101002: return "M16A4";
                case 101003: return "SCAR-L";
                case 101004: return "M416";
                case 101005: return "Groza";
                case 101006: return "AUG";
                case 101007: return "QBZ";
                case 101008: return "M762";
                case 101009: return "Mk47";
                case 101010: return "G36C";
                case 101012: return "Honey Badger";
                case 101100: return "FAMAS";
                case 101101: return "ASM AR";
                case 101102: return "ACE32";
                case 102001: return "UZI";
                case 102002: return "UMP";
                case 102003: return "Vector";
                case 102004: return "ThommyGun";
                case 102005: return "Bizon";
                case 102007: return "MP5K";
                case 102105: return "P90";
                case 103001: return "Kar98k";
                case 103002: return "M24";
                case 103003: return "AWM";
                case 103004: return "SKS";
                case 103005: return "VSS";
                case 103006: return "Mini14";
                case 103007: return "Mk14";
                case 103008: return "Win94";
                case 103009: return "SLR";
                case 103010: return "QBU";
                case 103011: return "Mosin";
                case 103012: return "Lynx AMR";
                case 103100: return "Mk12";
                case 104001: return "S686";
                case 104002: return "S1897";
                case 104003: return "S12K";
                case 104004: return "DBS";
                case 104101: return "M1014";
                case 104102: return "NS2000";
                case 105001: return "M249";
                case 105002: return "DP28";
                case 105010: return "MG3";
                case 106001: return "P92";
                case 106002: return "P1911";
                case 106003: return "R1895";
                case 106004: return "P18C";
                case 106005: return "R45";
                case 106006: return "Sawed Off";
                case 106008: return "Scorpion";
                case 106010: return "Desert Eagle";
                case 107001: return "Crossbow";
                case 108001: return "Machete";
                case 108002: return "Crowbar";
                case 108003: return "Sickle";
                case 108004: return "Panci";
                case 108005: return "Knife";
                default:     return "ID " + id;
            }
        }

        // Enemy green, bot white. No cover colouring: the game gives no reliable cover signal.
        // Line: enemy red; bot white out of cover, black in cover (visible = out of cover)
        private static int lineColor(boolean bot, boolean visible) {
            return bot ? (visible ? COL_BOT_VIS : COL_BOT_HID) : COL_ENEMY_HID;
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float density = getResources().getDisplayMetrics().density;
            int sw = getWidth(), sh = getHeight();
            if (!isConnected()) {
                // Still show the counter pill (as "Waiting") so the toggle is visibly working
                if (showCounter) drawCounter(c, 0, 0, density, sh * 0.10f, 28f * density, false);
                postInvalidateDelayed(100);
                return;
            }

            // Counter pill is top-centre; ESP lines start from its bottom edge.
            float pillH  = 28f * density;
            float pillCy = sh * 0.10f;
            float anchorX = sw / 2f, anchorY = pillCy + pillH / 2f;

            int count = getPlayerCount();
            int enemies = 0, bots = 0;
            float[][] arrows = new float[count][];
            boolean[] arrowBot = new boolean[count];
            int arrowCount = 0;

            try {
            for (int i = 0; i < count; i++) {
                float[] head = getHeadPos(i);
                float[] root = getRootPos(i);
                if (head == null || root == null) continue;
                float dist    = getPlayerDistance(i);
                boolean bot   = isPlayerBot(i);
                boolean knock = isPlayerKnocked(i);
                boolean vis   = isPlayerVisible(i);
                boolean inRadius = dist <= COUNT_RADIUS_M;
                if (inRadius) { if (bot) bots++; else enemies++; }

                float hx = head[0], hy = head[1], rx = root[0], ry = root[1];
                float bh = Math.abs(ry - hy);
                float bw = bh / 2.5f;
                float top = Math.min(hy, ry), bottom = Math.max(hy, ry);
                // Prone bodies are horizontal (head and root at the same height): box the bones instead
                float[] pb = playerBounds(i);
                boolean lying = pb != null && bh < (pb[2] - pb[0]) * 0.6f;
                float boxL = hx - bw / 2, boxT = top, boxR = hx + bw / 2, boxB = bottom;
                if (lying) { boxL = pb[0]; boxT = pb[1]; boxR = pb[2]; boxB = pb[3]; }
                else if (pb != null && pb[3] - pb[1] > bh) {
                    // Head-to-root is only a few pixels at long range; the bones span the whole body
                    float bwB = Math.max(bw, (pb[2] - pb[0]) * 0.6f);
                    boxL = hx - bwB / 2; boxR = hx + bwB / 2; boxT = pb[1]; boxB = pb[3];
                }
                boolean onBody = getPlayerDepth(i) > 1f
                    && (boxB - boxT >= 1f || boxR - boxL >= 1f)
                    && !(boxR < 0 || boxL > sw || boxB < 0 || boxT > sh);

                // Edge arrow for each in-range player whose body is off-screen (enemy red, bot white)
                if (showAlert && inRadius && !knock && !onBody && arrowCount < arrows.length) {
                    float[] dir = getPlayerViewDir(i);
                    if (dir != null) { arrowBot[arrowCount] = bot; arrows[arrowCount++] = dir; }
                }
                if (!onBody) continue;

                int col = lineColor(bot, vis);
                if (showLine) {
                    pStroke.setColor(col);
                    c.drawLine(anchorX, anchorY, hx, hy, pStroke);
                }
                if (showSkel && hasBones(i)) {
                    float[] b = getBones(i);
                    if (b != null && b.length == 34) drawSkel(c, b, col);
                }
                // Box: green out of cover, red in cover (enemy and bot alike); translucent fill
                int boxCol = vis ? Color.GREEN : Color.RED;
                pBox.setColor(boxCol);
                pBoxFill.setColor(Color.argb(55, Color.red(boxCol), Color.green(boxCol), Color.blue(boxCol)));
                if (showBox) {
                    c.drawRect(boxL, boxT, boxR, boxB, pBoxFill);
                    c.drawRect(boxL, boxT, boxR, boxB, pBox);
                }
                if (showHeadDot) {
                    // Ring shrinks with distance: about 4 dp close up, 1.2 dp at range
                    float rDp = Math.max(1.2f, Math.min(4f, 60f / Math.max(dist, 1f)));
                    pHeadDot.setStrokeWidth(Math.max(0.8f, rDp * 0.4f) * density);
                    c.drawCircle(hx, hy, rDp * density, pHeadDot);
                }

                // Labels scale with the body size so they stay attached to the head at any distance
                float ts = Math.max(9f * density, Math.min(18f * density, bh * 0.10f));
                pText.setTextSize(ts);
                float hpH = Math.max(5f * density, Math.min(9f * density, bh * 0.07f));
                float hpW = Math.max(28f * density, Math.min(64f * density, bw * 1.1f));
                float hpTop = hy - Math.max(bh * 0.08f, 3f * density) - hpH;

                if (showHealth) {
                    float hp = Math.max(0f, Math.min(100f, getPlayerHealth(i)));
                    c.drawRect(hx - hpW / 2, hpTop, hx + hpW / 2, hpTop + hpH, pHpBg);
                    pHpFill.setColor(hp <= 33f ? Color.RED : hp <= 66f ? Color.YELLOW : Color.GREEN);
                    c.drawRect(hx - hpW / 2, hpTop, hx - hpW / 2 + hpW * hp / 100f, hpTop + hpH, pHpFill);
                    c.drawRect(hx - hpW / 2, hpTop, hx + hpW / 2, hpTop + hpH, pHpOut);
                }
                // Above the health bar: name (enemy green, bot white), then the weapon above the name
                float nameY = hpTop - 3f * density;
                if (showName) {
                    String label = (i + 1) + ": " + englishName(getPlayerName(i), bot);
                    pText.setColor(bot ? Color.WHITE : Color.GREEN);
                    c.drawText(label, hx, nameY, pText);
                }
                if (showWeapon) {
                    String wn = weaponName(getPlayerWeaponId(i));
                    if (!wn.isEmpty()) {
                        pText.setColor(Color.rgb(255, 221, 0));
                        c.drawText(wn, hx, nameY - ts - 2f * density, pText);
                    }
                }
                if (showDist) {
                    // Red when beyond the aimbot max distance, white inside it
                    pText.setColor(dist > ESPView.aimDistM ? Color.RED : Color.WHITE);
                    c.drawText(String.format("%.0f M", dist), rx, bottom + Math.max(bh * 0.06f, 4f * density) + ts, pText);
                }
            }
            } catch (RuntimeException ex) {
                // One bad player must not stop the frame (and the counter) from drawing
                if (!drawErrLogged) { drawErrLogged = true; EsterLog.err("onDraw", ex); }
            }

            try { drawVehiclesAndGrenades(c, density, pillCy + pillH + 6f * density); }
            catch (RuntimeException ex) { if (!drawErrLogged) { drawErrLogged = true; EsterLog.err("vehGren", ex); } }
            if (aimOn && showFov && fovR > 0f)
                c.drawCircle(sw / 2f, sh / 2f, fovR, pFov);
            if (showAlert)
                for (int k = 0; k < arrowCount; k++) drawEdgeArrow(c, arrows[k], arrowBot[k], density);
            if (showCounter)
                drawCounter(c, enemies, bots, density, pillCy, pillH, true);
            drawFooter(c, density);
            postInvalidateDelayed(16);
        }

        // Bounding box of all valid bones (x,y pairs), or null when there are too few
        private float[] playerBounds(int i) {
            if (!hasBones(i)) return null;
            float[] b = getBones(i);
            if (b == null || b.length != 34) return null;
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            int n = 0;
            for (int k = 0; k + 1 < b.length; k += 2) {
                float x = b[k], y = b[k + 1];
                if (x == 0f && y == 0f) continue;
                minX = Math.min(minX, x); minY = Math.min(minY, y);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
                n++;
            }
            return n >= 2 ? new float[] { minX, minY, maxX, maxY } : null;
        }

        // Names from the game can be Chinese (training bots etc). Show English instead.
        private static String englishName(String n, boolean bot) {
            if (bot) return "Bot";       // bots show only "Bot", never their in-game name
            if (n == null || n.isEmpty()) return "?";
            boolean cjk = false;
            for (int k = 0; k < n.length(); k++) if (n.charAt(k) >= 0x2E80) { cjk = true; break; }
            if (!cjk) return n;
            return n;                    // real players keep their own name
        }

        // Vehicle labels, and the grenade ring + warning
        private void drawVehiclesAndGrenades(Canvas c, float density, float warnTop) {
            if (showVehicle) {
                float[] vi = getVehicleInfo();
                String[] vn = getVehicleNames();
                if (vi != null && vn != null) {
                    pText.setColor(Color.rgb(120, 220, 255));
                    // Nearest first. A label that would overlap a nearer one is skipped, not moved.
                    Integer[] order = new Integer[vn.length];
                    for (int i = 0; i < order.length; i++) order[i] = i;
                    final float[] dists = new float[vn.length];
                    for (int i = 0; i < vn.length && i * 4 + 3 < vi.length; i++) dists[i] = vi[i * 4 + 3];
                    java.util.Arrays.sort(order, (p, q) -> Float.compare(dists[p], dists[q]));
                    java.util.ArrayList<android.graphics.RectF> placed = new java.util.ArrayList<>();
                    for (int idx : order) {
                        if (idx * 4 + 3 >= vi.length || vi[idx * 4 + 2] < 0.5f) continue;
                        String label = String.format("%s  %.0f m", vn[idx], vi[idx * 4 + 3]);
                        float x = vi[idx * 4], y = vi[idx * 4 + 1];
                        float hw = pText.measureText(label) / 2f + 2f;
                        float asc = pText.getTextSize();
                        android.graphics.RectF r = new android.graphics.RectF(x - hw, y - asc, x + hw, y + asc * 0.25f);
                        boolean hit = false;
                        for (android.graphics.RectF p : placed) if (android.graphics.RectF.intersects(p, r)) { hit = true; break; }
                        if (hit) continue;
                        placed.add(r);
                        c.drawText(label, x, y, pText);
                    }
                }
            }
            if (showGrenade) drawGrenade(c, density, warnTop);
        }

        // Shows the nearest grenade while it exists, and keeps showing its last state for 1 s after the blast
        private void drawGrenade(Canvas c, float density, float warnTop) {
            long now = System.currentTimeMillis();
            float[] gi = getGrenadeInfo();
            float[] cur = null;
            if (gi != null && gi.length >= GREN_STRIDE) {
                int best = -1; float bestD = Float.MAX_VALUE;
                for (int i = 0; i + GREN_STRIDE <= gi.length; i += GREN_STRIDE)
                    if (gi[i + 4] < bestD) { bestD = gi[i + 4]; best = i; }
                if (best >= 0) cur = java.util.Arrays.copyOfRange(gi, best, best + GREN_STRIDE);
            }
            // A grenade that has not moved for GREN_STILL_MAX_MS is a stale actor, not a live grenade
            if (cur != null) {
                if (Math.abs(cur[0] - stillX) > 6f * density || Math.abs(cur[1] - stillY) > 6f * density) {
                    stillX = cur[0]; stillY = cur[1]; stillSince = now;
                }
                if (now - stillSince > GREN_STILL_MAX_MS) { lastGren = null; cur = null; }
            }
            if (cur != null) { lastGren = cur; lastGrenMs = now; }
            else if (lastGren != null && now - lastGrenMs < 1000) cur = lastGren;
            else { lastGren = null; return; }

            // Ring on the ground around the grenade (only the points that are on screen)
            Path ring = new Path();
            boolean started = false, all = true;
            for (int k = 0; k < 16; k++) {
                int o = 5 + k * 3;
                if (cur[o + 2] < 0.5f) { all = false; started = false; continue; }
                if (!started) { ring.moveTo(cur[o], cur[o + 1]); started = true; }
                else ring.lineTo(cur[o], cur[o + 1]);
            }
            if (all) { ring.close(); c.drawPath(ring, pGrenFill); }
            if (started) c.drawPath(ring, pGrenStroke);

            // Small warning pill under the enemy counter
            float w = 150f * density, h = 20f * density;
            float cx = getWidth() / 2f;
            android.graphics.RectF box = new android.graphics.RectF(cx - w / 2f, warnTop, cx + w / 2f, warnTop + h);
            c.drawRoundRect(box, h / 2f, h / 2f, pWarnBg);
            c.drawRoundRect(box, h / 2f, h / 2f, pGrenStroke);
            pWarnText.setColor(Color.rgb(255, 90, 70));
            pWarnText.setAntiAlias(true);
            pWarnText.setTextAlign(Paint.Align.CENTER);
            pWarnText.setTypeface(font(getContext()));
            pWarnText.setTextSize(h * 0.55f);
            c.drawText(String.format("GRENADE  %.0f m", cur[4]), cx, warnTop + h * 0.72f, pWarnText);
        }

        // Always-on footer: expiry (bottom-left, cyan) and watermark (bottom-right, yellow)
        private void drawFooter(Canvas c, float density) {
            float side = 22f * density, bottom = getHeight() - 14f * density;
            float ts = 12f * density;
            pExpiry.setColor(Color.rgb(0, 229, 255));
            pExpiry.setTextSize(ts);
            pExpiry.setTypeface(font(getContext()));
            pExpiry.setAntiAlias(true);
            pExpiry.setShadowLayer(3f, 0, 0, Color.BLACK);
            pExpiry.setTextAlign(Paint.Align.LEFT);
            c.drawText(expiryText(), side, bottom, pExpiry);

            pWater.setColor(Color.rgb(255, 212, 0));
            pWater.setTextSize(ts);
            pWater.setTypeface(font(getContext()));
            pWater.setAntiAlias(true);
            pWater.setShadowLayer(3f, 0, 0, Color.BLACK);
            pWater.setTextAlign(Paint.Align.RIGHT);
            c.drawText("ZEROKILL | 4.7", getWidth() - side, bottom, pWater);
        }

        // Expiry text, refreshed every 5 s. Server value is read as IST.
        private String expiryText() {
            long now = System.currentTimeMillis();
            if (now - expiryMs > 5000 || expiryCache.isEmpty()) {
                expiryMs = now;
                expiryCache = buildExpiry();
            }
            return expiryCache;
        }

        private String buildExpiry() {
            try {
                String raw = MainActivity.exdate();
                if (raw == null || raw.isEmpty() || raw.equals("NULL")) return "Expiry: --";
                java.util.TimeZone ist = java.util.TimeZone.getTimeZone("Asia/Kolkata");
                java.text.SimpleDateFormat in = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US);
                in.setTimeZone(ist);
                java.util.Date d = in.parse(raw);
                java.text.SimpleDateFormat out = new java.text.SimpleDateFormat("EEEE, yyyy-MM-dd, hh:mma z", java.util.Locale.US);
                out.setTimeZone(ist);
                return out.format(d);
            } catch (Throwable t) {
                return "Expiry: --";
            }
        }

        // Arrow on a rectangle inset from the screen edges, pointing toward the enemy's direction
        private void drawEdgeArrow(Canvas c, float[] d, boolean bot, float density) {
            pArrow.setColor(bot ? Color.WHITE : Color.RED);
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
        private void drawCounter(Canvas c, int enemies, int bots, float density, float cy, float h,
                                 boolean connected) {
            pCounter.setTextSize(h * 0.55f);
            pSep.setTextSize(h * 0.55f);
            java.util.ArrayList<String> parts = new java.util.ArrayList<>();
            java.util.ArrayList<Integer> dots = new java.util.ArrayList<>();
            if (!connected) {
                parts.add("Waiting"); dots.add(Color.GRAY);
            } else if (enemies == 0 && bots == 0) {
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

    // Service lifecycle
    private WindowManager wm;
    private View          mainContainer;  // single WM view holding icon+menu
    private View          iconView;       // floating logo shown when menu closed
    private View          menuPanel;      // the actual menu
    private ESPView       espView;
    private WindowManager.LayoutParams mainLp;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        EsterLog.init(this);
        EsterLog.log("onCreate() START");
        registerBpmListener();
        try {
            startForegroundSelf();
            EsterLog.log("startForeground OK");
        } catch (Exception e) { EsterLog.err("startForeground", e); }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        int[] dim = getScreenSize();
        EsterLog.log("screen=" + dim[0] + "x" + dim[1]);
        try {
            getReady(dim[0], dim[1]);
            EsterLog.log("getReady() OK — socket server thread started");
        } catch (Exception e) { EsterLog.err("getReady", e); }
        launchWatchdog();
        try {
            addESP(dim[0], dim[1]);
            EsterLog.log("addESP OK");
        } catch (Exception e) { EsterLog.err("addESP", e); }
        try {
            addFloatingMenu();
            EsterLog.log("addFloatingMenu OK — service fully started");
        } catch (Exception e) { EsterLog.err("addFloatingMenu", e); }
        EsterLog.log("onCreate() END");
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
        String channelId = "ester_overlay";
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
                        EsterLog.log("BPM listener: pkg=" + packageName + " pid=" + pid + " bpid=" + bpid);

                    }
                    @Override
                    public void onProcessDied(String packageName) {
                        EsterLog.log("BPM listener: died pkg=" + packageName);
                    }
                });
            EsterLog.log("registerBpmListener OK");
        } catch (Exception e) { EsterLog.err("registerBpmListener", e); }
    }

    private void launchWatchdog() {
        watchdogRunning = true;
        new Thread(() -> {
            int logTick = 0;
            while (watchdogRunning) {
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                boolean connected = isConnected();
                if (connected && !wasConnected) EsterLog.log("SOCK CONNECTED! players=" + getPlayerCount());
                if (!connected && wasConnected) EsterLog.log("SOCK DISCONNECTED");
                wasConnected = connected;
                if (++logTick >= 5) {
                    EsterLog.log("watchdog connected=" + connected + " players=" + (connected ? getPlayerCount() : -1));
                    logTick = 0;
                }
            }
        }, "zk-watchdog").start();
    }

    // Closing the app from recents ends the overlay (icon, menu and ESP are removed in onDestroy)
    @Override public void onTaskRemoved(Intent rootIntent) {
        EsterLog.log("onTaskRemoved() — stopping overlay");
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        uiH.removeCallbacks(statusTick);
        EsterLog.log("onDestroy() — service being killed");
        watchdogRunning = false;
        stopHack();
        if (espView      != null) try { wm.removeView(espView);      } catch (Exception ignored) {}
        if (mainContainer!= null) try { wm.removeView(mainContainer);} catch (Exception ignored) {}
        EsterLog.close();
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
        espView.showWeapon  = cfg("isweapon");
        espView.showHeadDot = cfg("ishead");
        espView.showAlert   = cfg("isalert");
        espView.showCounter = cfg("iscounter");
        espView.showVehicle = cfg("isvehicle");
        espView.showGrenade = cfg("isgrenade");
        EsterLog.log("ESPView flags restored: line=" + espView.showLine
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

    // Single-view floating menu (icon + panel in one WM view)
    private void addFloatingMenu() {
        mainLp = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT);
        mainLp.gravity = Gravity.TOP | Gravity.START;
        mainLp.x = 10;
        int shortPxLp = Math.min(getResources().getDisplayMetrics().widthPixels,
                                 getResources().getDisplayMetrics().heightPixels);
        mainLp.y = Math.min(dp(200), shortPxLp / 4);

        FrameLayout container = new FrameLayout(this);

        // Floating icon (shown when menu collapsed)
        iconView = buildIcon();
        iconView.setVisibility(View.VISIBLE);
        container.addView(iconView);

        // Menu panel (shown when expanded)
        try {
            menuPanel = buildMenuPanel();
        } catch (Exception e) {
            EsterLog.err("buildMenuPanel", e);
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
        iv.setImageResource(R.drawable.ester_menu_icon);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setAdjustViewBounds(false);
        int sz = dp(56);
        iv.setLayoutParams(new FrameLayout.LayoutParams(sz, sz));
        return iv;
    }

    // Menu theme
    private static final int C_BG     = 0xF2101217;
    private static final int C_PANEL  = 0xFF14161D;
    private static final int C_CARD   = 0xFF1B1E27;
    private static final int C_ACCENT = 0xFFFF4D1A;
    private static final int C_TEXT   = 0xFFEDEDED;
    private static final int C_SUB    = 0xFF8A8F9C;
    private static final int C_TRACK  = 0xFF2C3040;
    private static final int C_OK     = 0xFF3DDC84;

    interface Cb { void run(int v); }
    interface Bool { void run(boolean on); }

    private TextView statusTv;
    private final android.os.Handler uiH =
        new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable statusTick = new Runnable() {
        @Override public void run() {
            if (statusTv != null) {
                boolean ok = false;
                try { ok = isConnected(); } catch (Throwable t) { ok = false; }
                statusTv.setText(ok ? "\u25CF Game connected" : "\u25CF Waiting for game");
                statusTv.setTextColor(ok ? C_OK : C_SUB);
            }
            uiH.postDelayed(this, 1000);
        }
    };

    private View buildMenuPanel() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundFill(C_BG, dp(18), 0x40FF4D1A));
        root.setPadding(dp(12), dp(10), dp(12), dp(12));
        root.setMinimumWidth(dp(300));

        // Header: logo, title + live status, EXIT, collapse
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ester_menu_icon);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        header.addView(logo, new LinearLayout.LayoutParams(dp(34), dp(34)));

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setPadding(dp(8), 0, 0, 0);
        titleBox.addView(text("ZEROKILL", 15, C_TEXT, true));
        statusTv = text("\u25CF Waiting for game", 10, C_SUB, false);
        titleBox.addView(statusTv);
        header.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnExit = chip("EXIT", 0x33FF4D1A, C_ACCENT);
        btnExit.setOnClickListener(v -> stopSelf());
        header.addView(btnExit);

        TextView btnMin = chip("\u2014", C_CARD, C_TEXT);
        btnMin.setOnClickListener(v -> {
            menuPanel.setVisibility(View.GONE);
            iconView.setVisibility(View.VISIBLE);
        });
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(34), dp(28));
        mp.leftMargin = dp(6);
        header.addView(btnMin, mp);
        root.addView(header);

        // Segmented tab bar
        final String[] names = {"Visual", "Aim", "Memory"};
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setBackground(roundFill(C_PANEL, dp(12), 0));
        tabBar.setPadding(dp(3), dp(3), dp(3), dp(3));

        // Game is landscape: the menu must fit the short side of the screen, the rest scrolls
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int shortPx = Math.min(dm.widthPixels, dm.heightPixels);
        int pageH = Math.max(dp(150), Math.min(dp(380), shortPx - dp(170)));

        final ScrollView[] pages = new ScrollView[names.length];
        final TextView[]   tabs  = new TextView[names.length];
        FrameLayout body = new FrameLayout(this);
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            ScrollView sv = new ScrollView(this);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(i == 0 ? buildVisualTab() : i == 1 ? buildAimTab() : buildMemoryTab());
            sv.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            body.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, pageH));
            pages[i] = sv;

            TextView t = text(names[i], 12, C_SUB, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(7), 0, dp(7));
            t.setOnClickListener(v -> {
                for (int j = 0; j < names.length; j++) {
                    pages[j].setVisibility(j == idx ? View.VISIBLE : View.GONE);
                    styleTab(tabs[j], j == idx);
                }
            });
            tabs[i] = t;
            styleTab(t, i == 0);
            tabBar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbp.topMargin = dp(10);
        root.addView(tabBar, tbp);
        root.addView(body, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        uiH.post(statusTick);
        return root;
    }

    // Tab contents

    private LinearLayout buildVisualTab() {
        LinearLayout page = pageLayout();

        LinearLayout info = card(page, "RADAR & ALERTS");
        addToggle(info, "Edge arrows", "Enemy red, bot white, off-screen",
                  "isalert", ESP_DEFAULT_ON.contains("isalert"), on -> visual(9, on));
        addToggle(info, "Enemy counter", "Top pill: enemies and bots in 300 m",
                  "iscounter", ESP_DEFAULT_ON.contains("iscounter"), on -> visual(20, on));
        LinearLayout esp = card(page, "PLAYER ESP");
        addToggle(esp, "ESP line",   null, "isline",     ESP_DEFAULT_ON.contains("isline"),     on -> visual(2, on));
        addToggle(esp, "Box",        null, "isBox",      ESP_DEFAULT_ON.contains("isBox"),      on -> visual(3, on));
        addToggle(esp, "Skeleton",   null, "isskeleton", ESP_DEFAULT_ON.contains("isskeleton"), on -> visual(4, on));
        addToggle(esp, "Head dot",   null, "ishead",     ESP_DEFAULT_ON.contains("ishead"),     on -> visual(8, on));
        addToggle(esp, "Name tag",   null, "isName",     ESP_DEFAULT_ON.contains("isName"),     on -> visual(7, on));
        addToggle(esp, "Health bar", null, "ishealth",   ESP_DEFAULT_ON.contains("ishealth"),   on -> visual(6, on));
        addToggle(esp, "Weapon name", null, "isweapon", ESP_DEFAULT_ON.contains("isweapon"), on -> visual(21, on));
        addToggle(esp, "Distance",   null, "isdistance", ESP_DEFAULT_ON.contains("isdistance"), on -> visual(5, on));
        LinearLayout vg = card(page, "VEHICLE & GRENADE");
        addToggle(vg, "Vehicle name & location", "Name and distance of vehicles", "isvehicle", ESP_DEFAULT_ON.contains("isvehicle"), on -> visual(12, on));
        addToggle(vg, "Grenade warning", "Blast circle, removed after the blast", "isgrenade", ESP_DEFAULT_ON.contains("isgrenade"), on -> visual(11, on));

        return page;
    }

    private LinearLayout buildAimTab() {
        LinearLayout page = pageLayout();

        LinearLayout main = card(page, "AIMBOT");
        addToggle(main, "Aimbot", "Turns your view to the target", "aim_on", false, on -> {
            memory(3, on);
            if (espView != null) espView.aimOn = on;
        });
        addSegment(main, "Target bone", "aim_target", new String[]{"Head", "Chest", "Legs"}, 0,
                   v -> Target(v));
        addSlider(main, "Range (FOV)", "aim_range", 40, 600, 300, 1f, "%.0f px", true, v -> {
            Range(v);
            if (espView != null) espView.fovR = v;
        });
        addSlider(main, "Max distance", "aim_dist", 10, 500, 200, 1f, "%.0f m", true,
                  v -> { distances((float) v); ESPView.aimDistM = (float) v; });
        addSlider(main, "Smoothness", "aim_smooth", 1, 10, 4, 1f, "%.0f", true,
                  v -> Smoothness((float) v));
        addSlider(main, "Aim speed", "aim_speed", 10, 300, 100, 1f, "%.0f", true,
                  v -> AimingSpeed((float) v));

        LinearLayout opt = card(page, "OPTIONS");
        addToggle(opt, "Ignore bots", "Aim only at real players", "aim_nobot", false,
                  on -> SettingAim(3, on));
        addToggle(opt, "Show FOV circle", null, "aim_fov", true, on -> {
            if (espView != null) espView.showFov = on;
        });
        return page;
    }

    private LinearLayout buildMemoryTab() {
        LinearLayout page = pageLayout();

        LinearLayout cross = card(page, "CROSSHAIR");
        addToggle(cross, "Small crosshair", null, "smallcross", false, on -> memory(2, on));

        LinearLayout view = card(page, "VIEW");
        addToggle(view, "Wide view", null, "wideview_sw", false, on -> memory(4, on));
        addSlider(view, "Wide view amount", "getwideview", 0, 8, 0, 1f, "%.0f", false,
                  v -> WideView(v));
        return page;
    }

    // Actions

    private void visual(int code, boolean on) {
        if (code != 20) SettingValue(code, on);   // counter is drawn in Java only
        if (espView == null) return;
        switch (code) {
            case 2:  espView.showLine    = on; break;
            case 3:  espView.showBox     = on; break;
            case 4:  espView.showSkel    = on; break;
            case 5:  espView.showDist    = on; break;
            case 6:  espView.showHealth  = on; break;
            case 7:  espView.showName    = on; break;
            case 8:  espView.showHeadDot = on; break;
            case 9:  espView.showAlert   = on; break;
            case 11: espView.showGrenade = on; break;
            case 12: espView.showVehicle = on; break;
            case 20: espView.showCounter = on; break;
            case 21: espView.showWeapon  = on; break;
        }
    }

    private void memory(int code, boolean on) {
        SettingMemory(code, on);
    }

    // UI building blocks

    private LinearLayout pageLayout() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(2), dp(10), dp(2), dp(6));
        return ll;
    }

    private LinearLayout card(LinearLayout page, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundFill(C_CARD, dp(14), 0));
        c.setPadding(dp(12), dp(10), dp(12), dp(8));
        TextView t = text(title, 10, C_ACCENT, true);
        t.setLetterSpacing(0.12f);
        t.setPadding(0, 0, 0, dp(4));
        c.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        page.addView(c, lp);
        return c;
    }

    private void addToggle(LinearLayout card, String label, String sub, String key,
                           boolean def, Bool apply) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(text(label, 13, C_TEXT, false));
        if (sub != null) txt.addView(text(sub, 10, C_SUB, false));
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean on = sp().getBoolean(key, def);
        Switch sw = new Switch(this);
        styleSwitch(sw);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, v) -> {
            sp().edit().putBoolean(key, v).apply();
            apply.run(v);
        });
        row.addView(sw);
        card.addView(row);
        apply.run(on);   // push saved state to native / ESP view
    }

    private void addSlider(LinearLayout card, String label, String key, int min, int max, int def,
                           float scale, String fmt, boolean pushNow, Cb apply) {
        int saved = Math.max(min, Math.min(max, sp().getInt(key, def)));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(label, 13, C_TEXT, false);
        TextView val  = text(String.format(fmt, saved * scale), 12, C_ACCENT, true);
        head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(val);

        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(saved - min);
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(C_ACCENT));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(C_ACCENT));
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(C_TRACK));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) {
                int v = p + min;
                val.setText(String.format(fmt, v * scale));
                sp().edit().putInt(key, v).apply();
                apply.run(v);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });

        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(6);
        card.addView(head, hp);
        card.addView(sb);
        if (pushNow) apply.run(saved);
    }

    private void addSegment(LinearLayout card, String label, String key, String[] opts,
                            int def, Cb apply) {
        int saved = sp().getInt(key, def);
        TextView lbl = text(label, 13, C_TEXT, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        card.addView(lbl, lp);

        LinearLayout seg = new LinearLayout(this);
        seg.setBackground(roundFill(C_PANEL, dp(10), 0));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        final TextView[] btns = new TextView[opts.length];
        for (int i = 0; i < opts.length; i++) {
            final int idx = i;
            TextView b = text(opts[i], 12, C_SUB, true);
            b.setGravity(Gravity.CENTER);
            b.setPadding(0, dp(6), 0, dp(6));
            b.setOnClickListener(v -> {
                sp().edit().putInt(key, idx).apply();
                for (int j = 0; j < btns.length; j++) styleSeg(btns[j], j == idx);
                apply.run(idx);
            });
            btns[i] = b;
            styleSeg(b, i == saved);
            seg.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp2.topMargin = dp(4);
        sp2.bottomMargin = dp(6);
        card.addView(seg, sp2);
        apply.run(saved);   // push saved target
    }

    private void styleSwitch(Switch sw) {
        int[][] st = { { android.R.attr.state_checked }, {} };
        sw.setThumbTintList(new android.content.res.ColorStateList(st,
            new int[]{ C_ACCENT, 0xFF6B7080 }));
        sw.setTrackTintList(new android.content.res.ColorStateList(st,
            new int[]{ 0x88FF4D1A, C_TRACK }));
    }

    private void styleTab(TextView t, boolean sel) {
        t.setBackground(roundFill(sel ? C_ACCENT : Color.TRANSPARENT, dp(9), 0));
        t.setTextColor(sel ? 0xFFFFFFFF : C_SUB);
    }

    private void styleSeg(TextView t, boolean sel) {
        t.setBackground(roundFill(sel ? C_ACCENT : Color.TRANSPARENT, dp(8), 0));
        t.setTextColor(sel ? 0xFFFFFFFF : C_SUB);
    }

    private TextView text(String s, int sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setTypeface(font(this));
        return t;
    }

    private TextView chip(String s, int fill, int color) {
        TextView t = text(s, 11, color, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), dp(5), dp(10), dp(5));
        t.setBackground(roundFill(fill, dp(9), 0));
        return t;
    }

    private android.graphics.drawable.GradientDrawable roundFill(int fill, int radius, int stroke) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    // Icon touch: drag the whole WM view, tap to open menu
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

    // Utils
    @SuppressWarnings("deprecation")
    private int overlayType() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
    }

    private int dp(int v) {
        return (int)(v * getResources().getDisplayMetrics().density + 0.5f);
    }

}
