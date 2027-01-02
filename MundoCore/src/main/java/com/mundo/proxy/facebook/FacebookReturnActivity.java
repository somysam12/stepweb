package com.mundo.proxy.facebook;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.mundo.utils.Slog;

/**
 * The browser opens this when Facebook redirects to fbconnect://. If the same app is also really
 * installed, Android asks the user which one to use, and they pick the host app.
 */
public class FacebookReturnActivity extends Activity {
    private static final String TAG = "FacebookReturn";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState == null) handle(getIntent());
        finish();
    }

    private void handle(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        try {
            FacebookWebLogin.deliver(intent.getData(), FacebookBrowserActivity.currentCaller());
        } catch (RuntimeException e) {
            // The type only: a message could quote the address, which carries the login token.
            Slog.e(TAG, "Could not return the login: " + e.getClass().getSimpleName());
        }
        FacebookBrowserActivity.finishCurrent();
    }
}
