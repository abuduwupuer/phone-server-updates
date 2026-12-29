package com.phoneserver.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.phoneserver.app.core.AdminLoginCore;
import com.phoneserver.app.core.ErrorCore;

/**
 * v2.5.5: the site's own admin, inside the app. Opening it from
 * 「进入网站后台」 lands here instead of the external browser so
 * saved admin credentials can be filled automatically.
 *
 * Boundaries:
 *  - auto-fill only ever runs on a loopback page of this phone's
 *    own site (AdminLoginCore.isLocalSiteUrl), once per opening;
 *  - navigation stays on the local site; any other link is handed
 *    to the real browser, so credentials cannot be phished by a
 *    page that wanders off-site;
 *  - captcha / second-factor forms are filled but not submitted;
 *  - a failed auto-login is reported once, in plain language,
 *    with no retry loop.
 */
public class AdminWebActivity extends Activity {

    public static final String EXTRA_SITE_ID = "siteId";
    public static final String EXTRA_SITE_NAME = "siteName";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_AUTO = "autoLogin";

    private WebView web;
    private ProgressBar progress;
    private TextView titleText;
    private String siteId;
    private String siteName;
    private String startUrl;
    private boolean autoEnabled;
    private boolean triedAutoFill;
    private boolean submitted;
    private boolean reportedStillOnLogin;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiKit.applyAppTheme(this);
        super.onCreate(savedInstanceState);
        siteId = getIntent().getStringExtra(EXTRA_SITE_ID);
        siteName = getIntent().getStringExtra(EXTRA_SITE_NAME);
        startUrl = getIntent().getStringExtra(EXTRA_URL);
        autoEnabled = getIntent().getBooleanExtra(EXTRA_AUTO, false);
        if (startUrl == null || !AdminLoginCore.isLocalSiteUrl(startUrl)) {
            UiKit.toast(this, "这个后台地址不对，先回 APP 检查一下。");
            finish();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.surface(this));
        // v2.5.9: targetSdk 35 forces edge-to-edge; without stable
        // insets this toolbar drew under the status bar and overlapped
        // the clock/battery/VPN icons (user screenshot 2026-12-25).
        // MainActivity already padded; this Activity never did.
        UiKit.applyEdgeToEdge(this, root);

        // Compact standard toolbar (56dp): back icon / title
        // (ellipsized) / refresh + open-in-browser icons. The old
        // full text buttons squeezed the title to a few characters.
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(UiKit.dp(this, 4), 0, UiKit.dp(this, 4), 0);
        FrameLayout backBtn = UiKit.iconButton(this, UiKit.ICON_BACK, "返回");
        backBtn.setOnClickListener(v -> {
            if (web != null && web.canGoBack()) web.goBack();
            else finish();
        });
        bar.addView(backBtn);
        titleText = UiKit.label(this,
                (siteName == null ? "网站" : siteName) + " · 后台",
                17, true, UiKit.textPrimary(this));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = UiKit.dp(this, 4);
        titleLp.rightMargin = UiKit.dp(this, 4);
        titleText.setLayoutParams(titleLp);
        titleText.setSingleLine(true);
        titleText.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(titleText);
        FrameLayout refreshBtn = UiKit.iconButton(
                this, UiKit.ICON_REFRESH, "刷新");
        refreshBtn.setOnClickListener(v -> {
            if (web != null) web.reload();
        });
        bar.addView(refreshBtn);
        FrameLayout browserBtn = UiKit.iconButton(
                this, UiKit.ICON_EXTERNAL, "浏览器打开");
        browserBtn.setOnClickListener(v -> {
            String url = web != null && web.getUrl() != null
                    ? web.getUrl() : startUrl;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(url)));
            } catch (Exception e) {
                UiKit.toast(this, ErrorCore.plain("打不开浏览器", e));
            }
        });
        bar.addView(browserBtn);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 56)));

        // Hairline under the toolbar, same stroke as cards.
        View divider = new View(this);
        divider.setBackgroundColor(UiKit.stroke(this));
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));

        progress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(android.view.View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 3)));

        try {
            web = new WebView(this);
        } catch (Throwable e) {
            // vivo WebView component updating/disabled can throw
            // MissingWebViewPackageException here; that must not
            // take the whole app down with it.
            UiKit.toast(this, "手机的网页组件暂时打不开，"
                    + "请稍后再进后台，或用浏览器打开后台网址。");
            finish();
            return;
        }
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        // The admin is this phone's own site; never let the page
        // reach local files through the WebView.
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        try {
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance()
                    .setAcceptThirdPartyCookies(web, true);
        } catch (Throwable ignored) { }

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int p) {
                progress.setProgress(p);
                progress.setVisibility(p >= 100
                        ? android.view.View.GONE
                        : android.view.View.VISIBLE);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.trim().isEmpty()) {
                    titleText.setText(title.trim());
                }
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                                                    WebResourceRequest req) {
                String url = req.getUrl().toString();
                if (AdminLoginCore.isLocalSiteUrl(url)) return false;
                // Anything off this phone's site goes to the real
                // browser; the admin view itself never leaves.
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse(url)));
                } catch (Exception ignored) { }
                return true;
            }

            @Override
            public boolean onRenderProcessGone(WebView view,
                    android.webkit.RenderProcessGoneDetail detail) {
                // Default (false) kills the whole app process when
                // the renderer is reclaimed under memory pressure
                // (PHP + tunnel + VPN resident). Returning true
                // keeps the app alive; drop the dead view and
                // tell the user to re-enter.
                try {
                    if (view != null && view.getParent() != null) {
                        ((ViewGroup) view.getParent()).removeView(view);
                    }
                    if (view != null) view.destroy();
                } catch (Throwable ignored) { }
                if (web == view) web = null;
                if (!isFinishing() && !isDestroyed()) {
                    UiKit.toast(AdminWebActivity.this,
                            "后台页面被系统回收了，网站还在运行。"
                            + "返回再点一次「进入后台」就行。");
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                maybeAutoFill(url);
                if (submitted && !reportedStillOnLogin) {
                    checkStillOnLogin(url);
                }
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        web.loadUrl(startUrl);
    }

    private void maybeAutoFill(String url) {
        if (web == null || isFinishing() || isDestroyed()) return;
        String user = siteId == null ? ""
                : SecureStore.get(this, SecureStore.adminUserKey(siteId));
        String pass = siteId == null ? ""
                : SecureStore.get(this, SecureStore.adminPassKey(siteId));
        if (!AdminLoginCore.shouldAutoFill(url, autoEnabled,
                !user.isEmpty(), !pass.isEmpty(), triedAutoFill)) {
            return;
        }
        triedAutoFill = true;
        web.evaluateJavascript(
                AdminLoginCore.buildAutoFillScript(user, pass),
                value -> {
                    if (isFinishing() || isDestroyed()) return;
                    String result = value == null ? ""
                            : value.replace("\"", "").trim();
                    if ("submitted".equals(result)) submitted = true;
                    String msg = AdminLoginCore.resultMessage(result);
                    if (msg != null) UiKit.toast(this, msg);
                });
    }

    /** After an auto-submit, one plain note if login is still up. */
    private void checkStillOnLogin(String url) {
        if (web == null || isFinishing() || isDestroyed()) return;
        if (!AdminLoginCore.isLocalSiteUrl(url)) return;
        web.evaluateJavascript(
                AdminLoginCore.buildHasLoginFormScript(), value -> {
                    if (isFinishing() || isDestroyed()) return;
                    String v = value == null ? ""
                            : value.replace("\"", "").trim();
                    if ("1".equals(v) && !reportedStillOnLogin) {
                        reportedStillOnLogin = true;
                        UiKit.toast(this,
                                AdminLoginCore.STILL_ON_LOGIN_MESSAGE);
                    }
                });
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            try {
                web.stopLoading();
                if (web.getParent() != null) {
                    ((ViewGroup) web.getParent()).removeView(web);
                }
                web.destroy();
            } catch (Throwable ignored) { }
            web = null;
        }
        super.onDestroy();
    }
}
