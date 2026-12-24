package com.zero.esterfucks;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import com.mundo.MundoCore;
import com.mundo.app.configuration.AppLifecycleCallback;
import com.mundo.app.configuration.ClientConfiguration;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.io.File;
import java.io.FileWriter;

@SuppressWarnings({"unused","deprecation"})
public class ArkApplication extends Application {

    static {
        try { System.loadLibrary("ZeroKill"); }
        catch (UnsatisfiedLinkError ignored) {}
    }

    public static native String getSdkKey();
    private static final String TAG = "ArkApp";

    @Override
    protected void attachBaseContext(Context base) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try { HiddenApiBypass.addHiddenApiExemptions("L"); }
            catch (Throwable t) { Log.w(TAG, "HiddenApiBypass: " + t.getMessage()); }
        }
        try { DexDecryptor.install(base); }
        catch (Throwable e) { Log.e(TAG, "Dex: " + e.getMessage()); }
        super.attachBaseContext(base);
        try {
            MundoCore.get().doAttachBaseContext(base, new ClientConfiguration() {
                @Override public String getHostPackageName() { return base.getPackageName(); }
                @Override public boolean isEnableDaemonService() { return false; }
                @Override public boolean requestInstallPackage(File file) { return false; }
            });
        } catch (Exception e) { Log.e(TAG, "attachBaseContext: " + e.getMessage()); }
        // Register lifecycle callback — fires inside the guest process, giving us the real OS PID.
        // Write it to a file so OverlayService (server process) can read it immediately.
        try {
            MundoCore.get().addAppLifecycleCallback(new AppLifecycleCallback() {
                @Override
                public void beforeApplicationOnCreate(String pkgName, String procName,
                                                      Application app, int userId) {
                    if (!"com.pubg.imobile".equals(pkgName) && !"com.vng.pubgmobile".equals(pkgName))
                        return;
                    int myPid = android.os.Process.myPid();
                    Log.d(TAG, "Guest beforeCreate: pkg=" + pkgName + " proc=" + procName
                               + " pid=" + myPid);
                    try {
                        // Write "pkg:pid" so OverlayService can read it
                        File pidFile = new File(base.getFilesDir(), "game_pid.txt");
                        FileWriter fw = new FileWriter(pidFile, false);
                        fw.write(pkgName + ":" + myPid);
                        fw.close();
                    } catch (Exception ignored) {}
                    // Write game type for libgamereader.so to pick up
                    try {
                        int gameType = pkgName.equals("com.pubg.imobile") ? 3
                                     : pkgName.equals("com.vng.pubgmobile") ? 2 : 1;
                        File typeFile = new File(base.getFilesDir(), "gametype.bin");
                        java.io.FileOutputStream fos = new java.io.FileOutputStream(typeFile);
                        fos.write(gameType);
                        fos.close();
                        Log.d(TAG, "wrote gametype=" + gameType + " for pkg=" + pkgName);
                    } catch (Exception ignored) {}
                    // Load the in-game reader into this process
                    try {
                        File grLib = new File(base.getApplicationInfo().nativeLibraryDir, "libgamereader.so");
                        if (grLib.exists()) {
                            System.load(grLib.getAbsolutePath());
                            Log.d(TAG, "libgamereader.so loaded in game process pid=" + myPid);
                        } else {
                            Log.w(TAG, "libgamereader.so not found at " + grLib);
                        }
                    } catch (Throwable e) {
                        Log.e(TAG, "libgamereader load error: " + e.getMessage());
                    }
                }
            });
        } catch (Exception e) { Log.e(TAG, "addLifecycleCallback: " + e.getMessage()); }
        try {
            File lib = new File(base.getFilesDir(), "loader/libbgmi.so");
            Log.d(TAG, "PROCESS START lib=" + lib.exists() + " process=" + getProcessNameCompat(base));
        } catch (Exception ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        installPendingIntentCrashGuard();
        try { MundoCore.get().doCreate(); }
        catch (Exception e) { Log.e(TAG, "MundoCore.doCreate: " + e.getMessage()); }
        try { com.mundo.core.system.api.MetaActivationManager.activateSdk(getSdkKey()); }
        catch (Exception e) { Log.e(TAG, "SDK activation: " + e.getMessage()); }
        try { disableFirebase(); } catch (Exception ignored) {}
    }

    // Mundo SDK on Android 12+ calls PendingIntent.getBroadcast() without FLAG_IMMUTABLE
    // inside a background thread — swallow that specific crash so the game still launches.
    private void installPendingIntentCrashGuard() {
        Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
            if (ex instanceof IllegalArgumentException) {
                String msg = ex.getMessage();
                if (msg != null && msg.contains("FLAG_IMMUTABLE") || msg != null && msg.contains("FLAG_MUTABLE")) {
                    Log.w(TAG, "PendingIntent compat crash swallowed: " + msg);
                    return;
                }
            }
            if (def != null) def.uncaughtException(thread, ex);
        });
    }

    private String getProcessNameCompat(Context base) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) return Application.getProcessName();
            int pid = android.os.Process.myPid();
            android.app.ActivityManager am =
                (android.app.ActivityManager) base.getSystemService(ACTIVITY_SERVICE);
            if (am != null)
                for (android.app.ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses())
                    if (p.pid == pid) return p.processName;
        } catch (Exception ignored) {}
        return "?";
    }

    private void disableFirebase() throws Exception {
        Class<?> fb = Class.forName("com.google.firebase.messaging.FirebaseMessaging");
        java.lang.reflect.Method m = fb.getDeclaredMethod("setAutoInitEnabled", boolean.class);
        m.invoke(fb.getMethod("getInstance").invoke(null), false);
    }
}
