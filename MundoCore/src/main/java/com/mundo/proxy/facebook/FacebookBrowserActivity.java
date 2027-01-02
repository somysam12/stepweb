package com.mundo.proxy.facebook;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;

import com.mundo.utils.Slog;

/**
 * Opens a guest's Facebook login page in the browser and waits in the guest's task.
 *
 * While it is on top, the Facebook SDK's own activity below it stays paused. That matters: the
 * SDK reports "cancelled" as soon as its activity resumes without an answer, which would happen
 * when the guest's task comes back to the front just before the answer is delivered.
 */
public class FacebookBrowserActivity extends Activity {
    private static final String TAG = "FacebookBrowser";

    // FacebookReturnActivity runs in this same process and on this same thread.
    private static FacebookBrowserActivity sCurrent;

    private String mGuestPackage;
    private boolean mLeft;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mGuestPackage = getIntent().getStringExtra(FacebookWebLogin.EXTRA_GUEST);
        if (savedInstanceState != null) {
            mLeft = true; // the browser was opened before this activity was recreated
            return;
        }
        sCurrent = this;
        if (!openBrowser()) {
            FacebookWebLogin.forget(mGuestPackage);
            finish(); // the guest's SDK sees a cancelled login
        }
    }

    private boolean openBrowser() {
        String url = getIntent().getStringExtra(FacebookWebLogin.EXTRA_PAGE);
        if (url == null) return false;
        Uri page = Uri.parse(url);
        int userId = getIntent().getIntExtra(FacebookWebLogin.EXTRA_USER_ID, 0);
        if (!FacebookWebLogin.remember(page, mGuestPackage, userId)) return false;

        Intent browser = new Intent(Intent.ACTION_VIEW, page);
        browser.setPackage(FacebookWebLogin.chooseBrowser(
                this, getIntent().getStringExtra(FacebookWebLogin.EXTRA_BROWSER)));
        // An empty session is what makes a browser show the page as a custom tab.
        Bundle session = new Bundle();
        session.putBinder("android.support.customtabs.extra.SESSION", null);
        browser.putExtras(session);
        // Its own task, so the browser is not left on top of the guest afterwards.
        browser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(browser);
            return true;
        } catch (RuntimeException e) {
            Slog.e(TAG, "No browser could open the login page: " + e.getClass().getSimpleName());
            return false;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        mLeft = true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mLeft) {
            // Either the browser was closed, or the answer has already been delivered above us.
            FacebookWebLogin.forget(mGuestPackage);
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        if (sCurrent == this) sCurrent = null;
        super.onDestroy();
    }

    /** The guest activity that opened the login page, or null if this process was restarted. */
    static IBinder currentCaller() {
        if (sCurrent == null) return null;
        Bundle extras = sCurrent.getIntent().getExtras();
        return extras == null ? null : extras.getBinder(FacebookWebLogin.EXTRA_CALLER);
    }

    /** Needed in split screen, where this activity may never pause or resume. */
    static void finishCurrent() {
        if (sCurrent != null) sCurrent.finish();
    }
}
