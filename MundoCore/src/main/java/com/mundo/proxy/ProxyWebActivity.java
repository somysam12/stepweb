package com.mundo.proxy;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.util.HashMap;
import java.util.Map;
import com.mundo.R;

public class ProxyWebActivity extends Activity {

    public static final String TAG = "ProxyWebActivity";

    private WebView mWebView;

    private static final Map<String, String> TOKEN_MAP = new HashMap<>();

    public static final String GOOGLE   = "google";
    public static final String WECHAT   = "wechat";
    public static final String QQ       = "qq";

    private static void setToken(String key, String value) {
        if (key != null && value != null) {
            TOKEN_MAP.put(key, value);
        }
    }

    public static String getToken(String key) {
        return TOKEN_MAP.get(key);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_webview);

        mWebView = findViewById(R.id.webView);
        initWebView(mWebView);

        String url = getIntent().getStringExtra("url");
        if (url != null) {
            mWebView.loadUrl(url);
        }
    }

    private void initWebView(WebView webView) {

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setDatabaseEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString("Mozilla/5.0 (Linux; Android 14; Pixel 8) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Chrome/126.0.0.0 Mobile Safari/537.36");

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient());

        webView.setWebViewClient(new WebViewClient() {

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.contains("google.com")) {
                    setToken(GOOGLE, url);
                    Log.i(TAG, "Google login detected");
                }
                else if (url.contains("wechat.com")) {
                    setToken(WECHAT, url);
                    Log.i(TAG, "WeChat login detected");
                }
                else if (url.contains("qq.com")) {
                    setToken(QQ, url);
                    Log.i(TAG, "QQ login detected");
                }

                return false;
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (mWebView != null) {
            mWebView.destroy();
        }
        super.onDestroy();
    }
}