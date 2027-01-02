package com.mundo.proxy.facebook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.text.TextUtils;

import com.mundo.MundoCore;
import com.mundo.utils.Slog;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Facebook login for guest apps, done in the phone's browser.
 *
 * 1. The guest's Facebook SDK opens a login page whose redirect_uri is fbconnect://cct.PACKAGE.
 *    {@link #toBrowserIntent} turns that into a start of {@link FacebookBrowserActivity}.
 * 2. FacebookBrowserActivity stays in the guest's task and opens the page in the browser.
 * 3. The browser hands the redirect to {@link FacebookReturnActivity}, a real installed activity.
 * 4. {@link #deliver} starts the guest's com.facebook.CustomTabActivity with it.
 *
 * Redirect addresses carry login tokens: never log or store them.
 */
public final class FacebookWebLogin {
    private static final String TAG = "FacebookWebLogin";

    /** The activity in every Facebook SDK that receives the redirect. */
    private static final String SDK_RECEIVER = "com.facebook.CustomTabActivity";
    /** The redirect scheme that is the same for every app, so our manifest can listen for it. */
    private static final String SHARED_SCHEME = "fbconnect";
    /** The scheme an app makes from its own Facebook app id. */
    private static final Pattern APP_SCHEME = Pattern.compile("fb\\d+");

    static final String EXTRA_PAGE = "fb_login_page";
    static final String EXTRA_BROWSER = "fb_login_browser";
    static final String EXTRA_GUEST = "fb_login_guest";
    static final String EXTRA_USER_ID = "fb_login_user_id";
    static final String EXTRA_CALLER = "fb_login_caller";

    private FacebookWebLogin() { }

    // ---- Called in the guest process ----

    /** Returns the start of our browser step if this intent opens a Facebook login page, else null. */
    public static Intent toBrowserIntent(Intent intent, String guestPackage, int userId, IBinder caller) {
        if (intent == null || guestPackage == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return null;
        }
        Uri page = intent.getData();
        if (page == null || !"https".equalsIgnoreCase(page.getScheme()) || returnAddressOf(page) == null) {
            return null;
        }
        Intent open = new Intent();
        open.setClassName(MundoCore.getHostPkg(), FacebookBrowserActivity.class.getName());
        open.addFlags(intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
        open.putExtra(EXTRA_PAGE, page.toString());
        open.putExtra(EXTRA_BROWSER, intent.getPackage());
        open.putExtra(EXTRA_GUEST, guestPackage);
        open.putExtra(EXTRA_USER_ID, userId);
        Bundle binder = new Bundle();
        binder.putBinder(EXTRA_CALLER, caller);
        open.putExtras(binder);
        return open;
    }

    /** True if an app is asking who receives a Facebook redirect address. */
    public static boolean isReturnAddressQuery(Intent intent) {
        return intent != null && intent.getComponent() == null
                && Intent.ACTION_VIEW.equals(intent.getAction()) && isReturnAddress(intent.getData());
    }

    /** fbconnect:// is always in our manifest. An app's own fb123:// may not be. */
    public static boolean isAlwaysReturnable(Uri address) {
        return SHARED_SCHEME.equalsIgnoreCase(address.getScheme());
    }

    /** True if this intent asks the installed Facebook app, not the browser, to do the login. */
    public static boolean isFacebookAppLogin(Intent intent) {
        if (intent == null) return false;
        ComponentName component = intent.getComponent();
        return "com.facebook.platform.PLATFORM_SERVICE".equals(intent.getAction())
                || (component != null && "com.facebook.katana.ProxyAuth".equals(component.getClassName()));
    }

    /** The guest's own activities that receive this redirect address. */
    public static List<ResolveInfo> findReceivers(Uri address, String guestPackage, int userId) {
        return MundoCore.getBPackageManager().queryIntentActivities(
                redirectIntent(address, guestPackage), 0, null, userId);
    }

    // ---- Called in the host's main process ----

    /** Remembers which guest is waiting for the redirect of this page. */
    static boolean remember(Uri page, String guestPackage, int userId) {
        Uri address = returnAddressOf(page);
        if (address == null || TextUtils.isEmpty(guestPackage)) return false;
        File file = new File(waitingDir(), guestPackage);
        try {
            waitingDir().mkdirs();
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
                out.writeUTF(guestPackage);
                out.writeInt(userId);
                out.writeUTF(keyOf(address));
            }
            return true;
        } catch (IOException e) {
            Slog.e(TAG, "Could not note the waiting app", e);
            return false;
        }
    }

    /** The browser was closed, so nobody is waiting any more. */
    static void forget(String guestPackage) {
        if (!TextUtils.isEmpty(guestPackage)) new File(waitingDir(), guestPackage).delete();
    }

    /** Passes a redirect to the guest that is waiting for it. Each login is answered once. */
    static void deliver(Uri redirect, IBinder caller) {
        if (!isReturnAddress(redirect)) return;
        Waiting guest = takeWaiting(keyOf(redirect));
        if (guest == null) {
            Slog.w(TAG, "A Facebook redirect came back, but no app is waiting for it");
            return;
        }
        Intent intent = redirectIntent(redirect, guest.packageName);
        ResolveInfo receiver = MundoCore.getBPackageManager().resolveActivity(intent, 0, null, guest.userId);
        if (receiver != null && receiver.activityInfo != null) {
            intent.setClassName(receiver.activityInfo.packageName, receiver.activityInfo.name);
        } else {
            intent.setClassName(guest.packageName, SDK_RECEIVER);
        }
        int result = MundoCore.getBActivityManager().startActivityAms(
                guest.userId, intent, null, caller, null, -1, 0, null);
        Slog.d(TAG, "Facebook login returned to " + guest.packageName + ", result " + result);
    }

    /** The browser to use: the one the app asked for if it is there, else the phone's default. */
    static String chooseBrowser(Context context, String wanted) {
        PackageManager pm = context.getPackageManager();
        // An address without a host matches browsers only, not apps that claim facebook.com links.
        Intent web = new Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo preferred = pm.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY);
        String preferredPackage = preferred == null ? null : preferred.activityInfo.packageName;
        String first = null;
        boolean preferredIsBrowser = false;
        for (ResolveInfo info : pm.queryIntentActivities(web, PackageManager.MATCH_ALL)) {
            String name = info.activityInfo.packageName;
            if (name.equals(wanted)) return wanted;
            if (name.equals(preferredPackage)) preferredIsBrowser = true;
            if (first == null) first = name;
        }
        return preferredIsBrowser ? preferredPackage : first;
    }

    // ---- Shared ----

    private static boolean isReturnAddress(Uri uri) {
        String scheme = uri == null ? null : uri.getScheme();
        return scheme != null
                && (SHARED_SCHEME.equalsIgnoreCase(scheme) || APP_SCHEME.matcher(scheme).matches());
    }

    /** The redirect_uri of a login page, or null if the page does not return through Facebook's SDK. */
    private static Uri returnAddressOf(Uri page) {
        if (page == null || !page.isHierarchical()) return null;
        String value = page.getQueryParameter("redirect_uri");
        Uri address = value == null ? null : Uri.parse(value);
        return isReturnAddress(address) ? address : null;
    }

    /** Scheme and host only, so nothing secret is kept. Browsers may change their case. */
    private static String keyOf(Uri address) {
        return (address.getScheme() + "://" + address.getAuthority()).toLowerCase(java.util.Locale.ROOT);
    }

    private static Intent redirectIntent(Uri address, String guestPackage) {
        return new Intent(Intent.ACTION_VIEW, address)
                .addCategory(Intent.CATEGORY_DEFAULT)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(guestPackage);
    }

    private static File waitingDir() {
        return new File(MundoCore.getContext().getFilesDir(), "facebook_login_waiting");
    }

    private static Waiting takeWaiting(String key) {
        File[] files = waitingDir().listFiles();
        if (files == null) return null;
        Waiting newest = null;
        for (File file : files) {
            try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                Waiting waiting = new Waiting(file, in.readUTF(), in.readInt());
                if (key.equals(in.readUTF())
                        && (newest == null || file.lastModified() > newest.file.lastModified())) {
                    newest = waiting;
                }
            } catch (IOException e) {
                Slog.e(TAG, "Could not read a waiting app", e);
            }
        }
        if (newest != null) newest.file.delete();
        return newest;
    }

    private static final class Waiting {
        final File file;
        final String packageName;
        final int userId;

        Waiting(File file, String packageName, int userId) {
            this.file = file;
            this.packageName = packageName;
            this.userId = userId;
        }
    }
}
