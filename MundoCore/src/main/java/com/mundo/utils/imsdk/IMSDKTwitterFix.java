package com.mundo.utils.imsdk;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;

/**
 * Routes IMSDK (iTop) Twitter login to the Twitter SDK path, which uses native X app SSO,
 * instead of browser/WebView login.
 *
 * TwitterLogin.login2Channel() calls refreshLoginMode() on every login, and that picks web when
 * IMSDK_TWITTER_LOGIN_USING_WEB is true. The value is read from IMSDKConfigManager's
 * mUserConfigCache / mConfigCache first, then from the app's manifest meta-data
 * (getApplicationInfo(GET_META_DATA)), so both sources are forced to false.
 */
public final class IMSDKTwitterFix {

    private static final String TAG = "IMSDKTwitterFix";
    private static final String KEY_USING_WEB = "IMSDK_TWITTER_LOGIN_USING_WEB";
    private static final String CONFIG_CLASS = "com.itop.imsdk.android.api.config.IMSDKConfig";
    private static final String MANAGER_CLASS = "com.itop.imsdk.android.base.config.IMSDKConfigManager";
    private static final String[] CACHE_FIELDS = {"mUserConfigCache", "mConfigCache"};

    private static volatile boolean sStarted;
    private static volatile boolean sMetaLogged;

    private IMSDKTwitterFix() {
    }

    public static void patchMetaData(ApplicationInfo info) {
        if (info == null || info.metaData == null || !info.metaData.containsKey(KEY_USING_WEB)) return;
        info.metaData.putBoolean(KEY_USING_WEB, false);
        if (!sMetaLogged) {
            sMetaLogged = true;
            Log.w(TAG, info.packageName + ": meta-data " + KEY_USING_WEB + " -> false");
        }
    }

    public static void apply(Application app) {
        if (sStarted || app == null) return;
        sStarted = true;
        final ClassLoader cl = app.getClassLoader();
        Thread t = new Thread(() -> watchConfigCache(cl), TAG);
        t.setDaemon(true);
        t.start();
    }

    // Server config can land in the cache at any time and wins over meta-data, so keep enforcing.
    @SuppressWarnings("rawtypes")
    private static void watchConfigCache(ClassLoader cl) {
        Field implField;
        Field lockField;
        Field[] caches = new Field[CACHE_FIELDS.length];
        try {
            implField = Class.forName(CONFIG_CLASS, false, cl).getDeclaredField("mConfigImpl");
            implField.setAccessible(true);
            Class<?> mgr = Class.forName(MANAGER_CLASS, false, cl);
            lockField = mgr.getDeclaredField("locked");
            lockField.setAccessible(true);
            for (int i = 0; i < CACHE_FIELDS.length; i++) {
                caches[i] = mgr.getDeclaredField(CACHE_FIELDS[i]);
                caches[i].setAccessible(true);
            }
        } catch (ClassNotFoundException e) {
            return;
        } catch (Throwable e) {
            Log.w(TAG, "IMSDK layout not recognised, cache override disabled: " + e);
            return;
        }
        Log.w(TAG, "IMSDK detected, enforcing " + KEY_USING_WEB + "=false");
        try {
            while (true) {
                Object manager = implField.get(null);
                if (manager != null) {
                    Object lock = lockField.get(Modifier.isStatic(lockField.getModifiers()) ? null : manager);
                    for (Field f : caches) {
                        Map cache = (Map) f.get(manager);
                        if (cache != null) override(cache, f.getName(), lock != null ? lock : manager);
                    }
                }
                Thread.sleep(manager == null ? 1000 : 3000);
            }
        } catch (InterruptedException ignored) {
        } catch (Throwable e) {
            Log.w(TAG, "cache override stopped: " + e);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void override(Map cache, String name, Object lock) {
        synchronized (lock) {
            Object cur = cache.get(KEY_USING_WEB);
            // IMSDKConfig.getOrMetaData() parses the cached string with Boolean.valueOf().
            if (cur != null && Boolean.parseBoolean(String.valueOf(cur))) {
                cache.put(KEY_USING_WEB, "false");
                Log.w(TAG, name + ": " + KEY_USING_WEB + "=" + cur + " -> false");
            }
        }
    }
}
