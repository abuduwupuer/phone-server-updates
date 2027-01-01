package com.phoneserver.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.phoneserver.app.core.AdminCore;
import com.phoneserver.app.core.ErrorCore;
import com.phoneserver.app.core.DashboardCore;
import com.phoneserver.app.core.BackupCore;
import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.EasyCore;
import com.phoneserver.app.core.GuideCore;
import com.phoneserver.app.core.MariaDbCore;
import com.phoneserver.app.core.SiteDiagCore;
import com.phoneserver.app.core.DomainCore;
import com.phoneserver.app.core.NetCore;
import com.phoneserver.app.core.PhpCgiCore;
import com.phoneserver.app.core.UiPalette;
import com.phoneserver.app.core.HttpServerCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;
import com.phoneserver.app.core.SelfCheckCore;
import com.phoneserver.app.core.SetupCore;
import com.phoneserver.app.core.UpdateCore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;

/**
 * Tabbed Chinese UI. v2.2: easy mode by default (首页 / 我的网站 /
 * 帮助, three-step wizard for beginners); advanced mode keeps the six
 * full tabs (服务器 / 站点 / 数据库 / 域名 / 日志 / 工具).
 * Programmatic views (no third-party UI dependencies).
 */
public class MainActivity extends Activity {

    private static final int REQ_PICK_ZIP = 42;
    private static final int REQ_NOTIF = 43;
    private static final int REQ_IMPORT_DB = 44;
    private static final int REQ_EXPORT_DB = 45;
    private static final int REQ_EXPORT_SITE = 46;
    private static final int REQ_IMPORT_BACKUP = 47;
    private static final int REQ_IMPORT_SQL = 48;
    private static final int REQ_EXPORT_DB_SQL = 49;
    private static final int REQ_IMPORT_DB_EASY = 50;
    private static final int REQ_PHONE_MOVE_EXPORT = 51;
    private static final int REQ_PHONE_MOVE_IMPORT = 52;
    private static final int REQ_PICK_SITE_ICON = 53;
    private static final int REQ_SCAN_MOVE = 54;
    private com.phoneserver.app.core.PhoneMoveLanCore.Payload
            pendingLanMovePayload;
    private File pendingLanMovePart;
    private String pendingIconSiteId = null;
    private String pendingPhoneMovePassword = "";
    private String pendingSqlDatabase = null;
    // v2.6.0 backup flow state
    private String pendingExportSiteId = null;
    private String pendingRestoreTargetId = null;
    private boolean pendingRestoreHasTarget = false;
    private File pendingExportDbSql = null;
    private String pendingExportMariaDb = null;
    private SiteStore.Site pendingDbImportSite = null;
    private File pendingDbImportDbFile = null;
    private String pendingDbImportMariaDb = null;
    private String lastRedeploySnapshotSiteId = null;
    private long lastRedeploySnapshotAt = 0;
    private ToolsUi toolsUi;

    private SiteStore store;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String redeploySiteId = null;
    private final java.util.concurrent.atomic.AtomicBoolean importBusy =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean importCancelled =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile Thread importThread;
    private volatile InputStream importStream;
    private volatile AlertDialog importProgressDialog;
    private volatile Runnable importTimeoutRunnable;
    private volatile EasyCore.UploadPhase uploadPhase =
            EasyCore.UploadPhase.IDLE;

    private boolean alive() { return !isDestroyed() && !isFinishing(); }

    @Override
    protected void onSaveInstanceState(android.os.Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", currentTab);
        out.putString("redeploySiteId", redeploySiteId);
    }
    private File pendingExportDb = null;
    private DatabaseUi databaseUi;
    private DomainUi domainUi;
    private PhpUi phpUi;

    private final LinearLayout[] panels = new LinearLayout[14];
    private final boolean[] panelBuilt = new boolean[14];
    private LinearLayout crashBannerCard;
    private TextView crashBannerText;
    private String lastStatusSig;
    private final LinearLayout[] tabItems = new LinearLayout[14];
    private final UiKit.IconView[] tabIcons = new UiKit.IconView[14];
    private final TextView[] tabLabels = new TextView[14];
    // v4.1 stage 2 sub-pages + professional pay/monitor pages.
    private MonitorCenterUi monitorCenterUi;
    private CapabilityUi capabilityUi;
    private CapabilityUi mpayUi;
    private int subPageReturnTab = EasyCore.TAB_HOME;
    private LinearLayout navItemsRow;
    private UiKit.PulseDot headDot;
    private TextView headState, headSite, headSpeed, headSpeedNote, headVisits, headUptime;
    private TextView headServer, headServerNote;
    private boolean easyMode = true;
    private View navIndicator;
    private FrameLayout navBar;
    private ScrollView mainScroll;
    private SiteStore.Site cachedSite;
    private String cachedSiteId;
    private long cachedSiteAt;
    private int currentTab = 0;
    private UiKit.PulseDot statusDot;
    private UiKit.PulseDot publicDot;
    private TextView uptimeVal;
    private TextView requestsVal;
    private TextView bytesVal;
    private long shownRequests = -1;

    private TextView statusText;
    private TextView localAddressText;
    private TextView lanAddressText;
    private TextView statsText;
    private TextView currentSiteText;
    private Button startStopBtn;
    private TextView publicStatusText;
    private TextView publicUrlText;
    private Button publicToggleBtn;
    private Button publicSwitchBtn;
    private Button easySwitchBtn;
    private LinearLayout siteListLayout;
    private TextView logText;
    private Button logToggleBtn;
    private boolean logExpanded = false;
    private EditText portEdit;
    private EditText passwordEdit;
    private Switch localhostSwitch;
    private Switch listingSwitch;
    private Switch autostartSwitch;
    private Switch keepAwakeSwitch;

    // Easy-mode home views (built lazily with panel 6)
    private UiKit.PulseDot easyDot;
    private TextView easyStatusText;
    private TextView easyStepText;
    private TextView quickPowerLabel;
    private TextView quickPublicLabel;
    private Button easyPrimaryBtn;
    private Button easyPowerBtn;
    private Button easyUploadBtn;
    private Button easySitesUploadBtn;
    private TextView easyDbSummaryText;
    private TextView easyBackupText;
    private String easyBackupSiteId = "";
    private long easyBackupLoadAt = 0;
    private TextView homeSetupText;
    private TextView mineBackupText;
    // v2.8 server workbench dashboard + house ad slots.
    private TextView dashSiteText;
    private TextView dashSummaryText;
    private final TextView[] dashValues = new TextView[12];
    private final TextView[] dashNotes = new TextView[12];
    // v4.1 workbench hero + overview cards.
    private UiKit.ServerVisualView heroVisual;
    private TextView heroStateText;
    private TextView heroErrorText;
    private Button heroStartBtn;
    private Button heroManageBtn;
    private Button heroStopBtn;
    private TextView sitesOverviewText;
    private TextView aiOverviewText;
    private long cpuSampleAt;
    private long cpuSampleMs;
    private String cpuText = "";
    private String networkText = "";
    // v4.1 payment / monitor page framework values.
    private TextView payPageText;
    private TextView payPageAnomalyText;
    private TextView monitorPageText;
    private TextView dashSpeedNote;
    private TextView dashVisitNote;
    private TextView historyText;
    private TextView dashStartStopLabel;
    private long dashSlowAt;
    private String dashDbText = "";
    private String dashBackupText = "";
    private long dashStorageFree = -1;
    private long dashMemUsed = -1;
    private long dashMemTotal = -1;
    private View mineBadgeDot;
    // v2.9.1 optional app lock overlay (default off, UI only).
    private FrameLayout rootFrame;
    // v2.9.1: small tabs at the top of each bottom page.
    private final java.util.Map<Integer, LinearLayout> subTabBars =
            new java.util.HashMap<>();
    private final java.util.Map<Integer, java.util.List<TextView>>
            subTabChips = new java.util.HashMap<>();
    private final java.util.Map<Integer,
            java.util.List<java.util.List<View>>> subTabGroups =
            new java.util.HashMap<>();
    private final java.util.Map<Integer, Integer> subTabSel =
            new java.util.HashMap<>();
    private View accountOverlay;
    private TextView accountCardText;
    private TextView fingerprintCardText;
    // v2.6.4: must-enable settings checklist + heartbeat line.
    private LinearLayout setupCard;
    private TextView setupTitleText;
    private LinearLayout setupListLayout;
    private TextView setupHeartbeatText;
    private boolean setupExpanded = true;
    // v2.6.5 in-app update card + flow state.
    private TextView updateStatusText;
    private TextView helpUpdateStatusText;
    private UpdateCore.Manifest pendingUpdateManifest;
    private java.io.File downloadedUpdateApk;
    private boolean awaitingInstallPermission;
    private AlertDialog updateProgressDialog;
    private ProgressBar updateProgressBar;
    private TextView updateProgressText;
    private String lastSetupSig = "";
    // v2.6.6 beginner shop-opening guide.
    private AlertDialog guideDialog;
    private GuideCore.State guideState;
    private TextView guideEntryText;
    private long easyDbLoadAt;
    private String easyDbSiteId = "";
    private TextView easyHintText;
    private LinearLayout easyAddressCard;
    private TextView easyAddressText;
    private TextView easyAddressCaption;
    private android.widget.ImageView easyQrView;
    private boolean qrOpen;
    private String easyQrUrl = "";
    private LinearLayout easySiteListLayout;
    private String lastEasySig;

    // Site settings
    private android.widget.ImageView siteIconPreview;
    private TextView siteIconStatusText;
    private Button siteIconDeleteBtn;
    private String heroIconSiteId = null;
    private long heroIconCheckedAt = 0;
    private boolean heroIconForce = true;
    private EditText siteNameEdit;
    private EditText indexFileEdit;
    private EditText custom404Edit;
    private EditText sitePasswordEdit;
    private Switch spaSwitch;
    private Switch corsSwitch;
    private Switch sitePasswordSwitch;

    private int tickCount = 0;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            // Only the visible tab gets per-second work. Other tabs
            // refresh on entry (showTab), so scrolling a long page
            // never competes with invisible status updates.
            // v2.10.1: staying on a page must not freeze its numbers
            // (dashboard visits/payments, tools runtimes, update
            // state) — refresh the visible page, throttled where
            // the refresh does file checks.
            tickCount++;
            try {
            if (tickCount % 60 == 0) {
                // Real metric sample (1/min) + widget snapshot.
                MetricsStore.collect(MainActivity.this, false);
            }
            refreshHeader(); // top bar stays live on every tab
            if (currentTab == 0 || currentTab == EasyCore.TAB_HOME) {
                refreshStatus();
                // refreshStatus signature-gates the full path; the
                // dashboard numbers still move every second.
                refreshDashboard(currentSiteCached());
                if (tickCount % 15 == 0) {
                    loadEasyDbSummary(currentSiteCached());
                    refreshSetupCard();
                }
            } else if (currentTab == EasyCore.TAB_MY_SITES
                    && domainUi != null) {
                domainUi.refresh();
            } else if (currentTab == EasyCore.TAB_MONITOR
                    && tickCount % 5 == 0) {
                if (toolsUi != null) toolsUi.refresh();
                refreshMonitorPage();
            } else if (currentTab == EasyCore.TAB_MINE
                    && tickCount % 5 == 0) {
                refreshUpdateCards();
                refreshSetupCard();
            }
            } catch (Throwable e) {
                // A refresh bug must not crash the app every
                // second; log once in a while and keep ticking.
                if (tickCount % 60 == 1) {
                    try {
                        AppState.appendLog(MainActivity.this,
                                "界面刷新出错（已拦下）：" + e);
                    } catch (Throwable ignored) { }
                }
            }
            handler.postDelayed(this, 1000);
        }
    };

    /**
     * v2.10.1: record uncaught crashes into 服务器→运行记录 before the
     * system kills the process, so a crash leaves evidence the
     * user can screenshot instead of vanishing silently. The
     * previous handler still runs (we do not swallow crashes).
     */
    private void installCrashLogger() {
        // Also installed by PhoneServerApplication for
        // no-Activity process starts; idempotent.
        PhoneServerApplication.installCrashLogger(this);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiKit.language(this);
        UiKit.applyAppTheme(this);
        installCrashLogger();
        LegacyCleanup.runOnce(this);
        store = new SiteStore(getFilesDir(), AppState.phpRuntimeAvailable(this),
                    AppState.javaRuntimeAvailable(this));
        easyMode = AppState.easyMode(this);
        if (savedInstanceState != null) {
            redeploySiteId = savedInstanceState.getString("redeploySiteId");
        }
        ensureSampleSite();
        buildUi();
        if (savedInstanceState != null) {
            int tab = savedInstanceState.getInt("tab", -1);
            if (tab >= 0) showTab(EasyCore.migrateTab(tab));
        }
        requestNotificationPermission();
        refreshAll();
        // v2.9.1: no forced login. A single-device account cannot
        // sync to a new phone, so the app opens straight into the
        // workbench; only users who turned the optional app lock
        // on themselves see the unlock page. Upgrading v2.9.0
        // accounts default to unlocked, data untouched.
        if (AccountManager.needsUnlock(this)) {
            showAccountGate();
        } else {
            postLoginInit();
        }
    }

    private void postLoginInit() {
        // v6.6.6 audit fix #12: MPay left on before a restart
        // comes back on its own when the app opens; MPay the
        // user stopped stays stopped.
        new Thread(() -> {
            String restored =
                    CapabilityRunner.restoreMpayIfWanted(this);
            if (restored != null) {
                handler.post(() -> { if (alive()) refreshAll(); });
            }
        }, "mpay-restore").start();
        if (!AppState.onboardingSeen(this)) {
            handler.postDelayed(() -> {
                if (alive() && accountOverlay == null) showOnboarding();
            }, 400);
        } else {
            handler.postDelayed(() -> {
                if (alive() && accountOverlay == null) maybePromptGuide();
            }, 900);
        }
        // v2.6.5: update deep link / notification tap.
        handler.postDelayed(() -> {
            if (alive() && accountOverlay == null) {
                handleUpdateIntent(getIntent());
                handleOpenPageIntent(getIntent());
            }
        }, 600);
    }

    private void showAccountGate() {
        if (rootFrame == null || accountOverlay != null) return;
        AccountUi ui = new AccountUi(this, () -> {
            if (accountOverlay != null && rootFrame != null) {
                rootFrame.removeView(accountOverlay);
            }
            accountOverlay = null;
            refreshAccountCard();
            refreshAll();
            postLoginInit();
        });
        accountOverlay = ui.build();
        rootFrame.addView(accountOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Back from another tab returns to 首页 instead of leaving the app. */
    @Override
    public void onBackPressed() {
        if (accountOverlay == null
                && (currentTab == EasyCore.PANEL_AI_WORKSPACE
                        || currentTab == EasyCore.PANEL_CAPABILITY
                        || currentTab == 0)) {
            showTab(subPageReturnTab);
            return;
        }
        if (accountOverlay == null && currentTab != EasyCore.TAB_HOME) {
            showTab(EasyCore.TAB_HOME);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // v6.4.0: deep links never bypass the app lock.
        if (AccountManager.needsUnlock(this)) {
            showAccountGate();
            return;
        }
        if (accountOverlay == null) {
            handleUpdateIntent(intent);
            handleOpenPageIntent(intent);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v6.4.0: background-return auto-lock.
        if (accountOverlay == null
                && (AccountManager.checkRelock(this)
                        || AccountManager.needsUnlock(this))) {
            showAccountGate();
        }
        handler.removeCallbacks(ticker);
        handler.post(ticker);
        refreshAll();
        // v2.6.5: daily silent update check (notifies only),
        // and coming back from the install-permission page
        // reopens the update dialog so the user just taps download.
        UpdateManager.maybeAutoCheck(this);
        refreshUpdateCards();
        if (guideDialog != null && guideDialog.isShowing()) {
            handler.postDelayed(() -> {
                if (alive() && guideDialog != null
                        && guideDialog.isShowing()) {
                    guideAdvanceIfSettled();
                }
            }, 350);
        }
        if (awaitingInstallPermission
                && pendingUpdateManifest != null
                && UpdateManager.canInstall(this)) {
            awaitingInstallPermission = false;
            handler.postDelayed(() -> {
                if (alive()) {
                    showUpdateAvailableDialog(pendingUpdateManifest,
                            UpdateCore.Decision.UPDATE_AVAILABLE);
                }
            }, 400);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        AccountManager.markBackgrounded(this);
        handler.removeCallbacks(ticker);
        // v2.10.7: persist visit counts when leaving the app.
        VisitStats.flushAsync(this);
    }

    private void ensureSampleSite() {
        try {
            List<SiteStore.Site> sites = store.listSites();
            if (sites.isEmpty()) {
                SiteStore.Site sample = store.createSampleSite();
                AppState.setCurrentSiteId(this, sample.id);
            } else if (store.loadSite(AppState.currentSiteId(this)) == null) {
                AppState.setCurrentSiteId(this, sites.get(0).id);
            }
            // Existing sample sites from older versions get the demo DB too.
            for (SiteStore.Site s : sites) {
                if ("示例站点".equals(s.name)) {
                    SiteStore.ensureSampleDatabase(s.dataDir);
                }
            }
        } catch (Exception e) {
            AppState.appendLog(this, ErrorCore.plain("创建示例站点失败", e));
        }
    }

    // ---- UI construction -------------------------------------------------

    /** Brand bar (v4.1): logo, Phone Server, version, live state,
        notification + settings entries; metrics row below keeps
        speed value + rating, today's external visits, uptime. */
    private View buildStatusHeader() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        box.setBackground(UiKit.glassStrong(this, 22));
        box.setElevation(dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(8), dp(16), dp(4));
        box.setLayoutParams(lp);

        // v4.1.1: brand on ONE compact horizontal line. The old
        // weighted brand column was squeezed by state + 3x48dp icon
        // buttons into a vertical stack ("Pho/ne/Ser/ver"). Brand
        // row now owns the full width; state/site/icons sit on the
        // row below so nothing can squeeze the name.
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo = UiKit.logoView(this, 34);
        logo.setContentDescription("VEYR 标志，点回工作台");
        logo.setClickable(true);
        logo.setFocusable(true);
        logo.setOnClickListener(v -> showTab(EasyCore.TAB_HOME));
        UiKit.pressable(logo);
        top.addView(logo);
        String ver = "";
        try {
            ver = getPackageManager().getPackageInfo(
                    getPackageName(), 0).versionName;
        } catch (Exception ignored) { }
        TextView brandName = UiKit.label(this,
                "VEYR Server"
                        + (ver.isEmpty() ? "" : " v" + ver),
                16, true, UiKit.textPrimary(this));
        brandName.setSingleLine(true);
        brandName.setEllipsize(null);
        if (Build.VERSION.SDK_INT >= 26) {
            brandName.setAutoSizeTextTypeUniformWithConfiguration(
                    12, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        brandLp.leftMargin = dp(9);
        brandName.setLayoutParams(brandLp);
        top.addView(brandName);
        box.addView(top);

        LinearLayout stateRow = new LinearLayout(this);
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        stateRow.setPadding(0, dp(4), 0, 0);
        headDot = new UiKit.PulseDot(this);
        stateRow.addView(headDot);
        headState = UiKit.label(this, "已停止", 13.5f, true,
                UiKit.textPrimary(this));
        headState.setSingleLine(true);
        headState.setPadding(dp(2), 0, dp(6), 0);
        stateRow.addView(headState);
        headSite = UiKit.label(this, "", 12, false,
                UiKit.textMuted(this));
        headSite.setSingleLine(true);
        headSite.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headSite.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stateRow.addView(headSite);
        FrameLayout search = UiKit.iconButton(this,
                UiKit.ICON_GLOBE, "全局搜索");
        search.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        search.setOnClickListener(v -> SearchNotifyUi.showSearch(
                this, this::goTarget));
        stateRow.addView(search);
        FrameLayout bell = UiKit.iconButton(this, UiKit.ICON_BELL,
                "通知中心");
        bell.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        bell.setOnClickListener(v ->
                SearchNotifyUi.showNotifications(this,
                        this::goTarget));
        stateRow.addView(bell);
        FrameLayout settings = UiKit.iconButton(this,
                UiKit.ICON_SETTINGS, "外观与设置");
        settings.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        settings.setOnClickListener(v -> showTabSub(EasyCore.TAB_MINE,
                com.phoneserver.app.core.SubTabCore.MINE_APPEARANCE));
        stateRow.addView(settings);
        box.addView(stateRow);

        // Three metrics share one row at EQUAL width; the
        // server status strip gets its own full-width row below.
        LinearLayout metrics = new LinearLayout(this);
        metrics.setPadding(0, dp(6), 0, 0);
        headSpeed = headerMetric(metrics,
                DashboardCore.LABEL_HEAD_SPEED, true, 1f);
        headVisits = headerMetric(metrics,
                DashboardCore.LABEL_HEAD_VISITS, false, 1f);
        headUptime = headerMetric(metrics, "已运行", false, 1f);
        box.addView(metrics);
        View serverCell = buildHeadServerCell();
        LinearLayout.LayoutParams serverLp =
                (LinearLayout.LayoutParams) serverCell.getLayoutParams();
        serverLp.topMargin = dp(8);
        box.addView(serverCell);
        return box;
    }

    private TextView headerMetric(LinearLayout row, String name,
            boolean speedNote, float weight) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, weight));
        TextView nameView = UiKit.label(this, name, 11, false,
                UiKit.textMuted(this));
        nameView.setSingleLine(true);
        nameView.setEllipsize(null);
        if (Build.VERSION.SDK_INT >= 26) {
            nameView.setAutoSizeTextTypeUniformWithConfiguration(
                    9, 11, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        cell.addView(nameView);
        TextView value = UiKit.label(this, DashboardCore.MISSING, 15, true,
                UiKit.accent(this));
        value.setSingleLine(true);
        value.setEllipsize(null);
        if (Build.VERSION.SDK_INT >= 26) {
            value.setAutoSizeTextTypeUniformWithConfiguration(
                    12, 15, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        value.setFontFeatureSettings("tnum");
        cell.addView(value);
        if (speedNote) {
            // v3.4.7: rating on its own small line under the value,
            // so it can never squeeze into the next column.
            headSpeedNote = UiKit.label(this, "", 11, false,
                    UiKit.textMuted(this));
            headSpeedNote.setSingleLine(true);
            headSpeedNote.setEllipsize(null);
            if (Build.VERSION.SDK_INT >= 26) {
                headSpeedNote.setAutoSizeTextTypeUniformWithConfiguration(
                        9, 11, 1,
                        android.util.TypedValue.COMPLEX_UNIT_SP);
            }
            cell.addView(headSpeedNote);
        }
        row.addView(cell);
        return value;
    }

    /** v6.0.0 server status strip under the header metrics:
     *  running state + public-access state, tap into 服务器. */
    private View buildHeadServerCell() {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.HORIZONTAL);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setMinimumHeight(dp(48));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cell.setLayoutParams(lp);
        cell.setPadding(dp(12), dp(8), dp(12), dp(8));
        cell.setBackground(UiKit.glass(this, 14));
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setContentDescription("服务器状态，点进服务器页");
        cell.setOnClickListener(v -> showTab(EasyCore.TAB_SERVER));
        UiKit.pressable(cell);
        TextView name = UiKit.label(this, "服务器", 11, false,
                UiKit.textMuted(this));
        name.setSingleLine(true);
        name.setEllipsize(null);
        cell.addView(name);
        headServer = UiKit.label(this, DashboardCore.MISSING, 15, true,
                UiKit.textMuted(this));
        headServer.setSingleLine(true);
        headServer.setEllipsize(null);
        LinearLayout.LayoutParams hpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hpLp.leftMargin = dp(10);
        headServer.setLayoutParams(hpLp);
        if (Build.VERSION.SDK_INT >= 26) {
            headServer.setAutoSizeTextTypeUniformWithConfiguration(
                    12, 15, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        cell.addView(headServer);
        headServerNote = UiKit.label(this, "", 11, false,
                UiKit.textMuted(this));
        headServerNote.setSingleLine(true);
        headServerNote.setEllipsize(null);
        headServerNote.setGravity(Gravity.END);
        LinearLayout.LayoutParams hnLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hnLp.leftMargin = dp(10);
        headServerNote.setLayoutParams(hnLp);
        headServerNote.setFontFeatureSettings("tnum");
        if (Build.VERSION.SDK_INT >= 26) {
            headServerNote.setAutoSizeTextTypeUniformWithConfiguration(
                    9, 11, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        cell.addView(headServerNote);
        return cell;
    }

    private void refreshHeader() {
        if (headState == null) return;
        boolean running = ServerService.isRunning();
        SiteStore.Site site = currentSiteCached();
        boolean online = ServerService.tunnelState()
                == ServerService.TunnelState.ON;
        long latency = online ? ServerService.tunnelLatencyMs() : -1;
        UiKit.setTextIfChanged(headState, running ? "运行中" : "已停止");
        headDot.setState(running ? UiKit.success(this) : UiKit.danger(this),
                running);
        UiKit.setTextIfChanged(headSite, site == null ? "还没有网站"
                : site.name + (running ? (online ? " · 外网已开" : " · 未开外网")
                        : ""));
        UiKit.setTextIfChanged(headSpeed, latency > 0
                ? DashboardCore.formatLatency(latency) : DashboardCore.MISSING);
        if (headSpeedNote != null) {
            // v3.7.0: rating + when it was measured, so a stale
            // reading never poses as the current speed.
            UiKit.setTextIfChanged(headSpeedNote, latency > 0
                    ? DashboardCore.speedNoteText(latency, "",
                            ServerService.tunnelLatencyAtMs(),
                            System.currentTimeMillis()) : "");
        }
        UiKit.setTextIfChanged(headVisits,
                String.valueOf(VisitStats.todayExternal(this)));
        UiKit.setTextIfChanged(headUptime, running
                ? DashboardCore.formatUptimeSec(ServerService.uptimeMs() / 1000)
                : DashboardCore.MISSING);
        refreshHeadServer(running, online);
    }

    private void refreshHeadServer(boolean running, boolean online) {
        if (headServer == null) return;
        UiKit.setTextIfChanged(headServer,
                running ? "运行中" : "已停止");
        headServer.setTextColor(running ? UiKit.success(this)
                : UiKit.textMuted(this));
        UiKit.setTextIfChanged(headServerNote, !running ? "点这里启动"
                : online ? "外网已开" : "外网未开");
        headServerNote.setTextColor(online ? UiKit.success(this)
                : UiKit.textMuted(this));
    }

    private int dp(int v) { return UiKit.dp(this, v); }

    private void buildUi() {
        // Edge-to-edge (enforced at targetSdk 35): draw the flat canvas
        // behind transparent system bars, but pad the content by the
        // STABLE insets so the header never hides under the status bar
        // (v1.3.1 screenshot: logo/title overlapped status icons).
        // Stable insets exclude the keyboard, so v1.3's "content pushed
        // far away" keyboard-inset bug cannot come back.
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        int barFlags = UiKit.isDark(this) ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(
                getWindow().getDecorView().getSystemUiVisibility() | barFlags);

        FrameLayout frame = new FrameLayout(this);
        rootFrame = frame;
        frame.addView(UiKit.backgroundView(this));

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        frame.addView(outer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        outer.setOnApplyWindowInsetsListener((v, insets) -> {
            // Bottom: max of nav bar and keyboard so inputs are not
            // hidden behind the IME (edge-to-edge disables auto-resize).
            int bottom = Math.max(insets.getStableInsetBottom(),
                    insets.getSystemWindowInsetBottom());
            v.setPadding(insets.getStableInsetLeft(),
                    insets.getStableInsetTop(),
                    insets.getStableInsetRight(), bottom);
            return insets;
        });
        outer.requestApplyInsets();

        outer.addView(buildStatusHeader());
        buildSubTabBars(outer);

        ScrollView scroll = new ScrollView(this);
        mainScroll = scroll;
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int side = Math.max(16,
                (getResources().getConfiguration().screenWidthDp - 600) / 2);
        root.setPadding(dp(side), dp(4), dp(side), dp(24));
        scroll.addView(root);
        outer.addView(scroll);

        for (int i = 0; i < panels.length; i++) {
            panels[i] = new LinearLayout(this);
            panels[i].setOrientation(LinearLayout.VERTICAL);
            root.addView(panels[i]);
        }
        // First frame builds only the home tab of the current mode.
        // Every other panel builds on first entry via ensurePanel.
        ensurePanel(EasyCore.homeTab(easyMode));

        // Standard flat bottom navigation: hairline top border via
        // card surface, selected = primary icon+label on a light tint.
        LinearLayout navWrap = new LinearLayout(this);
        navWrap.setOrientation(LinearLayout.VERTICAL);
        navWrap.setPadding(0, 0, 0, 0);
        navBar = new FrameLayout(this);
        navBar.setBackground(UiKit.glassStrong(this, 0));
        navBar.setElevation(dp(6));
        navBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));
        navIndicator = new View(this);
        int acc = UiKit.accent(this);
        navIndicator.setBackground(UiKit.solid(Color.argb(
                UiKit.isDark(this) ? 46 : 36, Color.red(acc),
                Color.green(acc), Color.blue(acc)), dp(16)));
        FrameLayout.LayoutParams indLp = new FrameLayout.LayoutParams(dp(60), dp(50));
        indLp.gravity = Gravity.CENTER_VERTICAL;
        indLp.leftMargin = dp(4);
        navIndicator.setLayoutParams(indLp);
        navBar.addView(navIndicator);
        navItemsRow = new LinearLayout(this);
        navItemsRow.setOrientation(LinearLayout.HORIZONTAL);
        navItemsRow.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        rebuildNavItems();
        navBar.addView(navItemsRow);
        navWrap.addView(navBar);
        outer.addView(navWrap);

        setContentView(frame);
        showTab(EasyCore.homeTab(easyMode));
        // V5.0: first-run AI/manual choice + due local patrol.
        navBar.post(() -> {
            AiButler2Ui.maybeShowFirstWizard(this);
            AiButler2Ui.maybeOpsCheck(this);
            CapabilityRunner.maybeAutoWebDav(this);
        });
        navBar.post(() -> moveNavIndicator(currentTab, false));
    }

    private void moveNavIndicator(int idx, boolean animate) {
        if (navBar == null || navBar.getWidth() == 0) return;
        int[] visible = EasyCore.visibleTabs(easyMode);
        int pos = 0;
        for (int i = 0; i < visible.length; i++) {
            if (visible[i] == idx) pos = i;
        }
        float itemW = navBar.getWidth() / (float) visible.length;
        float targetX = itemW * pos + (itemW - navIndicator.getWidth()) / 2f
                - dp(4);
        if (animate && UiKit.animationsOn(this)) {
            navIndicator.animate().cancel();
            navIndicator.animate().translationX(targetX).setDuration(200)
                    .setInterpolator(new android.view.animation
                            .DecelerateInterpolator(1.4f)).start();
        } else {
            navIndicator.setTranslationX(targetX);
        }
    }

    /** Build a tab's panel on first entry only. */
    private void ensurePanel(int idx) {
        if (idx < 0 || idx >= panels.length || panels[idx] == null) return;
        if (panelBuilt[idx]) return;
        panelBuilt[idx] = true;
        // v6.5.2: drop any half-built children from a failed
        // earlier attempt, or retrying stacks duplicate cards
        // (安全中心/换手机搬家 each twice) and the sub-tab
        // grouping below never gets registered.
        panels[idx].removeAllViews();
        try {
        switch (idx) {
            case 0: buildServerPanel(panels[0]); break;
            case 1: buildSitesPanel(panels[1]); break;
            case 2:
                databaseUi = new DatabaseUi(this, store,
                        new DatabaseUi.FileActions() {
                    @Override public void pickImportDatabase(DatabaseUi ui) {
                        pickFile(REQ_IMPORT_DB, "*/*");
                    }
                    @Override public void exportDatabase(File dbFile) {
                        pendingExportDb = dbFile;
                        createDocument(REQ_EXPORT_DB, dbFile.getName());
                    }
                    @Override public void exportDatabaseSql(File dbFile) {
                        pendingExportDbSql = dbFile;
                        pendingExportMariaDb = null;
                        String base = dbFile.getName().replaceAll(
                                "\\.(db|sqlite|sqlite3)$", "");
                        createDocument(REQ_EXPORT_DB_SQL, base + ".sql");
                    }
                });
                panels[2].addView(databaseUi.build());
                break;
            case 3:
                domainUi = new DomainUi(this, this::refreshStatus);
                panels[3].addView(domainUi.build());
                break;
            case 4: buildLogsPanel(panels[4]); break;
            case 5:
                toolsUi = new ToolsUi(this, store, (ui, database) -> {
                    pendingSqlDatabase = database;
                    pickFile(REQ_IMPORT_SQL, "*/*");
                });
                panels[5].addView(toolsUi.build());
                break;
            case EasyCore.PANEL_MONITOR_OVERVIEW:
                buildMonitorPanel(panels[idx]); break;
            case EasyCore.PANEL_AI_WORKSPACE:
                new AiWorkspaceUi(this,
                        () -> showTab(subPageReturnTab),
                        () -> AutoShopUi.start(this))
                        .build(panels[idx]);
                break;
            case EasyCore.PANEL_CAPABILITY:
                capabilityUi = new CapabilityUi(this,
                        new CapabilityUi.Nav() {
                    @Override public void back() {
                        showTab(subPageReturnTab);
                    }
                    @Override public void monitorRuntime() {
                        showTabSub(EasyCore.TAB_MONITOR,
                                com.phoneserver.app.core
                                        .SubTabCore
                                        .MONITOR_RUNTIME);
                    }
                    @Override public void monitorFiles() {
                        showTabSub(EasyCore.TAB_MONITOR,
                                com.phoneserver.app.core
                                        .SubTabCore.MONITOR_FILES);
                    }
                    @Override public void sitesBackup() {
                        showTabSub(EasyCore.TAB_MY_SITES,
                                com.phoneserver.app.core
                                        .SubTabCore.SITES_BACKUP);
                    }
                    @Override public void ai() {
                        showTab(EasyCore.TAB_AI);
                    }
                });
                capabilityUi.build(panels[idx]);
                break;
            case EasyCore.TAB_MPAY:
                mpayUi = new CapabilityUi(this,
                        new CapabilityUi.Nav() {
                    @Override public void back() {
                        showTab(EasyCore.TAB_HOME);
                    }
                    @Override public void monitorRuntime() {
                        showTabSub(EasyCore.TAB_MONITOR,
                                com.phoneserver.app.core
                                        .SubTabCore
                                        .MONITOR_RUNTIME);
                    }
                    @Override public void monitorFiles() {
                        showTabSub(EasyCore.TAB_MONITOR,
                                com.phoneserver.app.core
                                        .SubTabCore.MONITOR_FILES);
                    }
                    @Override public void sitesBackup() {
                        showTabSub(EasyCore.TAB_MY_SITES,
                                com.phoneserver.app.core
                                        .SubTabCore.SITES_BACKUP);
                    }
                    @Override public void ai() {
                        showTab(EasyCore.TAB_AI);
                    }
                }, true);
                mpayUi.build(panels[idx]);
                break;
            case EasyCore.TAB_HOME: buildEasyHomePanel(panels[idx]); break;
            case EasyCore.TAB_MY_SITES: buildEasySitesPanel(panels[idx]); break;
            case EasyCore.TAB_HELP: buildEasyHelpPanel(panels[idx]); break;
            default: break;
        }
        registerPanelSubTabs(idx);
        UiKit.styleTree(this, panels[idx]);
        } catch (Throwable e) {
            // A page-builder failure (damaged site config, OOM
            // building a heavy page) must not crash the tap.
            // Allow a retry on next entry instead of leaving a
            // half-built page marked built.
            panelBuilt[idx] = false;
            panels[idx].removeAllViews();
            try {
                AppState.appendLog(this, "打开页面出错（已拦下）："
                        + e);
            } catch (Throwable ignored) { }
            UiKit.toast(this, "这个页面打开时出了点问题，"
                    + "已记在服务器→运行记录。再点一次试试，"
                    + "还不行把记录截图发我。");
        }
    }

    // ---- v2.9.1 small tabs -------------------------------------------
    // Each bottom page shows a row of small tabs at the top; only
    // the selected group is visible, so no page is one long scroll.
    // Groups are containers: inner views keep their own state-driven
    // visibility (e.g. the address card) untouched.

    private void buildSubTabBars(LinearLayout outer) {
        for (int tab : EasyCore.NAV_TABS) {
            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setPadding(dp(16), dp(8), dp(16), dp(2));
            String[] labels =
                    com.phoneserver.app.core.SubTabCore.labels(tab);
            java.util.List<TextView> chips = new java.util.ArrayList<>();
            for (int i = 0; i < labels.length; i++) {
                final int sub = i;
                TextView chip = UiKit.label(this, labels[i], 14, true,
                        UiKit.textMuted(this));
                chip.setGravity(Gravity.CENTER);
                chip.setSingleLine(false); // v4.0.0 wrap, never clip
                chip.setPadding(dp(6), dp(9), dp(6), dp(9));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) lp.leftMargin = dp(8);
                chip.setLayoutParams(lp);
                chip.setClickable(true);
                chip.setFocusable(true);
                chip.setOnClickListener(v -> selectSubTab(tab, sub));
                UiKit.pressable(chip);
                chips.add(chip);
                bar.addView(chip);
            }
            bar.setVisibility(View.GONE);
            if (labels.length == 0) bar.setTag("no-subtabs");
            subTabBars.put(tab, bar);
            subTabChips.put(tab, chips);
            outer.addView(bar);
            restyleSubTabBar(tab);
        }
    }

    private int selectedSubTab(int tab) {
        Integer sel = subTabSel.get(tab);
        if (sel == null) {
            sel = com.phoneserver.app.core.SubTabCore.clamp(tab,
                    AppState.safeInt(this, 
                            com.phoneserver.app.core.SubTabCore
                                    .prefKey(tab), 0));
            subTabSel.put(tab, sel);
        }
        return sel;
    }

    private void restyleSubTabBar(int tab) {
        java.util.List<TextView> chips = subTabChips.get(tab);
        if (chips == null) return;
        int sel = selectedSubTab(tab);
        for (int i = 0; i < chips.size(); i++) {
            TextView chip = chips.get(i);
            boolean on = i == sel;
            chip.setBackground(on
                    ? UiKit.gradient(UiKit.accentGradient(this), dp(999))
                    : UiKit.glass(this, 999));
            chip.setTextColor(on ? Color.WHITE
                    : UiKit.textMuted(this));
        }
    }

    private void selectSubTab(int tab, int sub) {
        sub = com.phoneserver.app.core.SubTabCore.clamp(tab, sub);
        subTabSel.put(tab, sub);
        AppState.prefs(this).edit().putInt(
                com.phoneserver.app.core.SubTabCore.prefKey(tab),
                sub).apply();
        restyleSubTabBar(tab);
        applySubTabs(tab);
        if (mainScroll != null) mainScroll.scrollTo(0, 0);
    }

    /** Jump to a bottom page and land on a specific small tab. */
    private void showTabSub(int tab, int sub) {
        subTabSel.put(tab,
                com.phoneserver.app.core.SubTabCore.clamp(tab, sub));
        AppState.prefs(this).edit().putInt(
                com.phoneserver.app.core.SubTabCore.prefKey(tab),
                subTabSel.get(tab)).apply();
        showTab(tab);
    }

    private void applySubTabs(int tab) {
        java.util.List<java.util.List<View>> groups =
                subTabGroups.get(tab);
        if (groups == null) return;
        int sel = selectedSubTab(tab);
        for (int i = 0; i < groups.size(); i++) {
            for (View v : groups.get(i)) {
                v.setVisibility(i == sel ? View.VISIBLE : View.GONE);
            }
        }
    }

    private void registerSubTabView(int tab, int sub, View v) {
        java.util.List<java.util.List<View>> groups =
                subTabGroups.get(tab);
        if (groups == null) {
            groups = new java.util.ArrayList<>();
            for (int i = 0; i < com.phoneserver.app.core.SubTabCore
                    .count(tab); i++) {
                groups.add(new java.util.ArrayList<>());
            }
            subTabGroups.put(tab, groups);
        }
        if (sub >= 0 && sub < groups.size()
                && !groups.get(sub).contains(v)) {
            groups.get(sub).add(v);
        }
    }

    /**
     * Re-parent a panel's children into one container per small tab.
     * assign[i] = small-tab index for child i; children beyond the
     * array go to defaultGroup so nothing can be lost.
     */
    private void groupChildren(int tab, LinearLayout parent,
                               int[] assign, int defaultGroup) {
        // v6.5.2: forget boxes registered by an earlier grouping
        // of this same parent (retry after a failed build).
        java.util.List<java.util.List<View>> oldGroups =
                subTabGroups.get(tab);
        if (oldGroups != null) {
            for (java.util.List<View> g : oldGroups) {
                g.removeIf(v -> v.getTag() instanceof String
                        && ((String) v.getTag())
                                .startsWith("subtab-box-")
                        && v.getParent() == null);
            }
        }
        int n = parent.getChildCount();
        java.util.List<View> children = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) children.add(parent.getChildAt(i));
        parent.removeAllViews();
        int count = com.phoneserver.app.core.SubTabCore.count(tab);
        LinearLayout[] boxes = new LinearLayout[count];
        for (int g = 0; g < count; g++) {
            boxes[g] = new LinearLayout(this);
            boxes[g].setOrientation(LinearLayout.VERTICAL);
            boxes[g].setTag("subtab-box-" + tab + "-" + g);
            parent.addView(boxes[g]);
            registerSubTabView(tab, g, boxes[g]);
        }
        for (int i = 0; i < n; i++) {
            int g = i < assign.length ? assign[i] : defaultGroup;
            if (g < 0 || g >= count) g = defaultGroup;
            boxes[g].addView(children.get(i));
        }
    }

    /** Assign a freshly built panel to its small tab(s). */
    private void registerPanelSubTabs(int idx) {
        switch (idx) {
            case EasyCore.TAB_HOME:
                // Workbench: hero/upload/wizard/quick/cockpit/
                // sites/AI | address/check | guide/setup
                groupChildren(idx, panels[idx], new int[]{
                        0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 2, 1}, 0);
                break;
            case EasyCore.TAB_MY_SITES:
                registerSubTabView(idx,
                        com.phoneserver.app.core.SubTabCore.SITES_MINE,
                        panels[idx]);
                break;
            case 1:
                // section label/site settings/PHP | backup card
                groupChildren(EasyCore.TAB_MY_SITES, panels[idx],
                        new int[]{0, 0, 0, 3}, 0);
                break;
            case 2:
                registerSubTabView(EasyCore.TAB_MY_SITES,
                        com.phoneserver.app.core.SubTabCore.SITES_DB,
                        panels[idx]);
                break;
            case 3:
                registerSubTabView(EasyCore.TAB_MY_SITES,
                        com.phoneserver.app.core.SubTabCore.SITES_DOMAIN,
                        panels[idx]);
                break;
            case EasyCore.TAB_MONITOR:
                if (panels[idx].getChildCount() > 0
                        && panels[idx].getChildAt(0)
                                instanceof LinearLayout) {
                    // Server cards: maria/php/java/engine and
                    // multi-site -> runtime; ftp/editor/composer/
                    // mail/web -> files.
                    groupChildren(idx,
                            (LinearLayout) panels[idx].getChildAt(0),
                            new int[]{1, 1, 1, 1, 2, 2, 2, 2, 2, 1},
                            2);
                }
                break;
            case 4:
                registerSubTabView(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore.MONITOR_LOGS,
                        panels[idx]);
                break;
            case EasyCore.PANEL_MONITOR_OVERVIEW:
                registerSubTabView(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore
                                .MONITOR_OVERVIEW,
                        panels[idx]);
                break;
            case EasyCore.TAB_MINE:
                // update/lock/move | setup/backup | appearance |
                // help/FAQ | advanced/about (child order in
                // buildEasyHelpPanel; v6.5.2 update first)
                groupChildren(idx, panels[idx], new int[]{
                        0, 0, 0, 1, 1, 2, 3, 3, 4, 4}, 4);
                break;
            default:
                break;
        }
    }

    private void showTab(int idx) {
        idx = EasyCore.migrateTab(idx);
        int[] group = EasyCore.panelsForTab(idx);
        for (int pi : group) ensurePanel(pi);
        currentTab = idx;
        if (mainScroll != null) mainScroll.scrollTo(0, 0);
        java.util.Set<Integer> shown = new java.util.HashSet<>();
        for (int pi : group) shown.add(pi);
        for (int i = 0; i < panels.length; i++) {
            panels[i].setVisibility(shown.contains(i)
                    ? View.VISIBLE : View.GONE);
        }
        for (java.util.Map.Entry<Integer, LinearLayout> e
                : subTabBars.entrySet()) {
            boolean show = e.getKey() == idx
                    && !"no-subtabs".equals(e.getValue().getTag());
            e.getValue().setVisibility(show
                    ? View.VISIBLE : View.GONE);
        }
        restyleSubTabBar(idx);
        applySubTabs(idx);
        for (int t : EasyCore.NAV_TABS) {
            if (tabIcons[t] == null) continue;
            boolean sel = t == idx;
            tabIcons[t].setColor(sel ? UiKit.accent(this)
                    : UiKit.textMuted(this));
            UiKit.setTextColorIfChanged(tabLabels[t],
                    sel ? UiKit.accent(this) : UiKit.textMuted(this));
            tabLabels[t].setTypeface(sel
                    ? Typeface.create("sans-serif-medium", Typeface.BOLD)
                    : Typeface.DEFAULT);
        }
        moveNavIndicator(idx, true);
        refreshUpdateBadge();
        UiKit.animateIn(panels[group[0]]);
        if (idx == EasyCore.TAB_HOME) {
            refreshCrashBanner();
            lastStatusSig = null;
            refreshStatus();
        } else if (idx == EasyCore.TAB_MY_SITES) {
            refreshEasySiteList();
            if (panelBuilt[1]) { refreshSiteList(); loadSiteSettingsIntoUi(); }
            if (databaseUi != null) databaseUi.refresh();
            if (domainUi != null) domainUi.refresh();
        } else if (idx == EasyCore.TAB_MONITOR) {
            if (toolsUi != null) toolsUi.refresh();
            refreshMonitorPage();
            refreshLogs();
        } else if (idx == EasyCore.TAB_MPAY) {
            if (mpayUi != null) mpayUi.refresh();
        } else if (idx == EasyCore.TAB_MINE) {
            refreshAccountCard();
            refreshUpdateCards();
            refreshSetupCard();
            updateMineBackupText();
        }
    }

    /** Advanced server settings live under 我的 as a sub-page. */
    private void showAdvancedServer() {
        ensurePanel(0);
        currentTab = 0;
        if (mainScroll != null) mainScroll.scrollTo(0, 0);
        for (int i = 0; i < panels.length; i++) {
            panels[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
        }
        for (LinearLayout bar : subTabBars.values()) {
            bar.setVisibility(View.GONE);
        }
        lastStatusSig = null;
        refreshStatus();
    }

    /** v4.1 stage 2: independent sub-page (AI workspace /
        capability centre) over the five-tab navigation. */
    private void showSubPage(int panel) {
        if (currentTab != panel
                && currentTab != EasyCore.PANEL_AI_WORKSPACE
                && currentTab != EasyCore.PANEL_CAPABILITY) {
            subPageReturnTab = EasyCore.migrateTab(currentTab);
        }
        ensurePanel(panel);
        currentTab = panel;
        if (mainScroll != null) mainScroll.scrollTo(0, 0);
        for (int i = 0; i < panels.length; i++) {
            panels[i].setVisibility(i == panel
                    ? View.VISIBLE : View.GONE);
        }
        for (LinearLayout bar : subTabBars.values()) {
            bar.setVisibility(View.GONE);
        }
        if (panel == EasyCore.PANEL_CAPABILITY
                && capabilityUi != null) {
            try {
                capabilityUi.refresh();
            } catch (Throwable e) {
                try {
                    AppState.appendLog(this,
                            "能力中心刷新出错（已拦下）：" + e);
                } catch (Throwable ignored) { }
                UiKit.toast(this, "能力中心刷新出了点问题，"
                        + "已记在服务器→运行记录。");
            }
        }
        UiKit.animateIn(panels[panel]);
    }

    /** Global-search / notification-centre navigation targets. */
    private void goTarget(String target) {
        if (target == null) return;
        switch (target) {
            case "ai":
                showTab(EasyCore.TAB_AI); break;
            case "mpay":
                showTab(EasyCore.TAB_MPAY); break;
            case "capability":
                showSubPage(EasyCore.PANEL_CAPABILITY); break;
            case "sites": showTab(EasyCore.TAB_MY_SITES); break;
            case "sites-db":
                showTabSub(EasyCore.TAB_MY_SITES,
                        com.phoneserver.app.core.SubTabCore
                                .SITES_DB);
                break;
            case "sites-domain":
                showTabSub(EasyCore.TAB_MY_SITES,
                        com.phoneserver.app.core.SubTabCore
                                .SITES_DOMAIN);
                break;
            case "sites-backup":
                showTabSub(EasyCore.TAB_MY_SITES,
                        com.phoneserver.app.core.SubTabCore
                                .SITES_BACKUP);
                break;
            case "home-address":
                showTabSub(EasyCore.TAB_HOME,
                        com.phoneserver.app.core.SubTabCore
                                .HOME_ADDRESS);
                break;
            case "monitor-runtime":
                showTabSub(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore
                                .MONITOR_RUNTIME);
                break;
            case "monitor-files":
                showTabSub(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore
                                .MONITOR_FILES);
                break;
            case "monitor-logs":
                showTabSub(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore
                                .MONITOR_LOGS);
                break;
            case "mine-common":
                showTabSub(EasyCore.TAB_MINE,
                        com.phoneserver.app.core.SubTabCore
                                .MINE_COMMON);
                break;
            case "mine-appearance":
                showTabSub(EasyCore.TAB_MINE,
                        com.phoneserver.app.core.SubTabCore
                                .MINE_APPEARANCE);
                break;
            case "advanced": showAdvancedServer(); break;
            case "notify-switches": showNotifySwitches(); break;
            default: showTab(EasyCore.TAB_HOME); break;
        }
    }

    /** Launcher shortcut / widget deep link: open_page extra. */
    private void handleOpenPageIntent(Intent intent) {
        if (intent == null) return;
        String page = intent.getStringExtra("open_page");
        if (page == null || page.isEmpty()) return;
        intent.removeExtra("open_page");
        switch (page) {
            case "server": case "monitor":
                showTab(EasyCore.TAB_SERVER); break;
            case "ai":
                showTab(EasyCore.TAB_AI); break;
            case "mpay":
                showTab(EasyCore.TAB_MPAY); break;
            case "capability":
                showSubPage(EasyCore.PANEL_CAPABILITY); break;
            case "search":
                SearchNotifyUi.showSearch(this, this::goTarget);
                break;
            case "notify":
                SearchNotifyUi.showNotifications(this,
                        this::goTarget);
                break;
            default: break;
        }
    }

    // v2.2 mode switching + easy panels. The marked block below is
    // beginner copy: tests scan it for unexplained jargon.

    private void goAdvanced(int tab) {
        // v2.7: old advanced tabs now live inside the four pages.
        if (tab == 0) { showAdvancedServer(); return; }
        showTab(EasyCore.migrateTab(tab));
    }

    private void rebuildNavItems() {
        if (navItemsRow == null) return;
        navItemsRow.removeAllViews();
        int[] icons = {UiKit.ICON_GRID, UiKit.ICON_GLOBE,
                UiKit.ICON_SERVER, UiKit.ICON_QR,
                UiKit.ICON_SPARK, UiKit.ICON_USER};
        for (int i = 0; i < EasyCore.NAV_TABS.length; i++) {
            int idx = EasyCore.NAV_TABS[i];
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            item.setClickable(true);
            item.setFocusable(true);
            UiKit.IconView iv = UiKit.icon(this, icons[i], 21,
                    UiKit.textMuted(this));
            TextView tv = UiKit.label(this, EasyCore.NAV_LABELS[i],
                    12.5f, false, UiKit.textMuted(this));
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(false);
            tv.setPadding(0, dp(3), 0, 0);
            FrameLayout iconWrap = new FrameLayout(this);
            iconWrap.setLayoutParams(new LinearLayout.LayoutParams(
                    dp(30), dp(26)));
            UiKit.IconView iv2 = iv;
            FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(
                    dp(21), dp(21), Gravity.CENTER);
            iv2.setLayoutParams(ivLp);
            iconWrap.addView(iv2);
            if (idx == EasyCore.TAB_MINE) {
                mineBadgeDot = new View(this);
                mineBadgeDot.setBackground(UiKit.solid(
                        UiKit.danger(this), dp(4)));
                FrameLayout.LayoutParams dotLp =
                        new FrameLayout.LayoutParams(dp(8), dp(8),
                                Gravity.TOP | Gravity.END);
                mineBadgeDot.setLayoutParams(dotLp);
                mineBadgeDot.setVisibility(View.GONE);
                iconWrap.addView(mineBadgeDot);
            }
            item.addView(iconWrap);
            item.addView(tv);
            final int target = idx;
            item.setOnClickListener(v -> showTab(target));
            UiKit.pressable(item);
            tabItems[idx] = item;
            tabIcons[idx] = iv;
            tabLabels[idx] = tv;
            navItemsRow.addView(item);
        }
    }

    // EASY-UI-BEGIN
    private boolean hasRealSite(SiteStore.Site site) {
        if (site == null) return false;
        if (!"示例站点".equals(site.name)) return true;
        return AppState.safeBoolean(this, "easyHasSite", false);
    }

    private EasyCore.Step currentStep(SiteStore.Site site) {
        return EasyCore.wizardStep(hasRealSite(site),
                ServerService.isRunning(),
                ServerService.tunnelState().name());
    }

    /** v6.5.2: after a crash, the workbench top says so and
        jumps straight to the run log. Hidden when no crash is
        pending. Falls back to scanning the run log so crashes
        recorded by older versions also surface once. */
    private void buildCrashBanner(LinearLayout root) {
        crashBannerCard = UiKit.card(this, root, "上次崩溃提示");
        crashBannerText = UiKit.label(this, "", 14, false,
                UiKit.textPrimary(this));
        crashBannerText.setSingleLine(false);
        crashBannerText.setPadding(0, dp(8), 0, 0);
        crashBannerCard.addView(crashBannerText);
        LinearLayout row = UiKit.row(this);
        Button logBtn = UiKit.smallButton(this, "看运行记录");
        logBtn.setSingleLine(false);
        logBtn.setOnClickListener(v -> {
            AppState.ackCrash(this);
            refreshCrashBanner();
            showTabSub(EasyCore.TAB_MONITOR,
                    com.phoneserver.app.core.SubTabCore
                            .MONITOR_LOGS);
        });
        Button okBtn = UiKit.smallButton(this, "知道了");
        okBtn.setSingleLine(false);
        okBtn.setOnClickListener(v -> {
            AppState.ackCrash(this);
            refreshCrashBanner();
        });
        row.addView(logBtn);
        row.addView(okBtn);
        crashBannerCard.addView(row);
        crashBannerCard.setVisibility(View.GONE);
        refreshCrashBanner();
    }

    private void refreshCrashBanner() {
        if (crashBannerCard == null) return;
        try {
            long at = AppState.crashPendingAt(this);
            String summary = AppState.crashPendingSummary(this);
            if (!com.phoneserver.app.core.CrashCore.shouldShow(
                    at, AppState.crashAckAt(this))) {
                // Older versions only logged the crash: surface
                // it once, then ack so it does not nag forever.
                String line = com.phoneserver.app.core.CrashCore
                        .lastCrashLine(
                                AppState.readLogLines(this, 200));
                if (!line.isEmpty()
                        && AppState.crashAckAt(this) == 0
                        && at == 0) {
                    summary = line;
                    at = 1;
                }
            }
            boolean show = at > 0;
            crashBannerCard.setVisibility(
                    show ? View.VISIBLE : View.GONE);
            if (show && crashBannerText != null) {
                UiKit.setTextIfChanged(crashBannerText,
                        com.phoneserver.app.core.CrashCore
                                .bannerText(summary));
            }
        } catch (Throwable ignored) {
            crashBannerCard.setVisibility(View.GONE);
        }
    }

    private void buildEasyHomePanel(LinearLayout root) {
        buildCrashBanner(root);
        // v4.1 hero: server main visual bound to real state, then
        // start / manage / stop. Stop asks first; a failed start
        // shows the real error line under the visual.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(18), dp(14), dp(18), dp(18));
        hero.setBackground(UiKit.glassStrong(this, 24));
        hero.setElevation(dp(3));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        heroLp.topMargin = dp(10);
        hero.setLayoutParams(heroLp);

        heroVisual = new UiKit.ServerVisualView(this);
        LinearLayout.LayoutParams visualLp =
                new LinearLayout.LayoutParams(dp(196), dp(168));
        visualLp.gravity = Gravity.CENTER_HORIZONTAL;
        heroVisual.setLayoutParams(visualLp);
        hero.addView(heroVisual);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER);
        easyDot = new UiKit.PulseDot(this);
        statusRow.addView(easyDot);
        heroStateText = UiKit.label(this, "", 17, true,
                UiKit.textPrimary(this));
        heroStateText.setGravity(Gravity.CENTER);
        statusRow.addView(heroStateText);
        hero.addView(statusRow);

        easyStatusText = UiKit.label(this, "", 14, false,
                UiKit.textMuted(this));
        easyStatusText.setGravity(Gravity.CENTER);
        easyStatusText.setPadding(dp(6), dp(6), dp(6), 0);
        hero.addView(easyStatusText);

        heroErrorText = UiKit.label(this, "", 13, false,
                UiKit.textPrimary(this));
        heroErrorText.setGravity(Gravity.CENTER);
        heroErrorText.setPadding(dp(6), dp(8), dp(6), 0);
        heroErrorText.setVisibility(View.GONE);
        hero.addView(heroErrorText);

        easyStepText = UiKit.label(this, "", 12.5f, false,
                UiKit.textMuted(this));
        easyStepText.setGravity(Gravity.CENTER);
        easyStepText.setPadding(0, dp(8), 0, 0);
        hero.addView(easyStepText);

        dashSiteText = UiKit.label(this, "", 13, false,
                UiKit.textMuted(this));
        dashSiteText.setGravity(Gravity.CENTER);
        dashSiteText.setPadding(0, dp(4), 0, 0);
        hero.addView(dashSiteText);
        dashSummaryText = UiKit.label(this, "", 13, false,
                UiKit.textMuted(this));
        dashSummaryText.setGravity(Gravity.CENTER);
        dashSummaryText.setPadding(dp(6), dp(4), dp(6), 0);
        hero.addView(dashSummaryText);

        LinearLayout powerRow = UiKit.row(this);
        heroStartBtn = UiKit.smallButton(this, "启动");
        heroStartBtn.setOnClickListener(v -> {
            if (!ServerService.isRunning()) startSitePlain();
        });
        heroManageBtn = UiKit.smallButton(this, "管理");
        heroManageBtn.setOnClickListener(v -> {
            SiteStore.Site site = currentSiteCached();
            if (site == null) {
                UiKit.toast(this, "还没有网站，先选你的源码 zip。");
                pickZip(null);
            } else {
                openSiteAdmin(site);
            }
        });
        heroStopBtn = UiKit.smallButton(this, "停止");
        heroStopBtn.setOnClickListener(v -> toggleServerPower());
        powerRow.addView(heroStartBtn);
        powerRow.addView(heroManageBtn);
        powerRow.addView(heroStopBtn);
        hero.addView(powerRow);
        // Legacy field kept for refresh paths that still touch it.
        easyPowerBtn = heroStartBtn;
        root.addView(hero);

        // Persistent upload entry, always visible in every step.
        easyUploadBtn = UiKit.secondaryBigButton(this, "上传源码 zip");
        easyUploadBtn.setOnClickListener(v -> pickZip(null));
        root.addView(easyUploadBtn);

        // Wizard next-step button + hint stay on the workbench:
        // beginners see the one next action without hunting.
        easyPrimaryBtn = UiKit.bigButton(this, "第 1 步：选择源码 zip",
                Color.parseColor("#1565C0"));
        easyPrimaryBtn.setOnClickListener(v -> easyPrimaryAction());
        root.addView(easyPrimaryBtn);
        easyHintText = UiKit.label(this, "", 14, false,
                UiKit.textMuted(this));
        easyHintText.setPadding(dp(6), dp(10), dp(6), 0);
        root.addView(easyHintText);


        buildQuickGrid(root);
        buildDashboard(root);
        buildSitesOverview(root);
        buildAiOverview(root);

        easyAddressCard = UiKit.card(this, root, "网站网址");
        easyAddressCaption = UiKit.label(this, "", 13, false,
                UiKit.textMuted(this));
        easyAddressCard.addView(easyAddressCaption);
        easyAddressText = UiKit.label(this, "", 16, true,
                UiKit.accentBlue(this));
        easyAddressText.setTextIsSelectable(true);
        UiKit.styleAddress(this, easyAddressText);
        easyAddressCard.addView(easyAddressText);
        easyQrView = new android.widget.ImageView(this);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(
                dp(168), dp(168));
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        qrLp.topMargin = dp(14);
        easyQrView.setLayoutParams(qrLp);
        easyAddressCard.addView(easyQrView);
        easyQrView.setVisibility(View.GONE);
        Button qrBtn = UiKit.smallButton(this, "显示二维码");
        qrBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        qrBtn.setOnClickListener(v -> {
            qrOpen = !qrOpen;
            easyQrView.setVisibility(qrOpen ? View.VISIBLE : View.GONE);
            qrBtn.setText(qrOpen ? "收起二维码" : "显示二维码");
        });
        easyAddressCard.addView(qrBtn);
        LinearLayout addrRow = UiKit.row(this);
        Button copyBtn = UiKit.smallButton(this, "复制网址");
        copyBtn.setOnClickListener(v -> copyEasyAddress());
        Button shareBtn = UiKit.smallButton(this, "发给别人");
        shareBtn.setOnClickListener(v -> shareEasyAddress());
        Button openBtn = UiKit.smallButton(this, "自己先看看");
        openBtn.setOnClickListener(v -> openInBrowser());
        addrRow.addView(copyBtn);
        addrRow.addView(shareBtn);
        addrRow.addView(openBtn);
        easyAddressCard.addView(addrRow);
        easySwitchBtn = UiKit.smallButton(this, "测速换最快的网址");
        easySwitchBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        easySwitchBtn.setOnClickListener(v -> switchPublicChannel());
        easyAddressCard.addView(easySwitchBtn);

        buildGuideCard(root);
        LinearLayout setupLine = UiKit.card(this, root, "稳定运行检查");
        homeSetupText = UiKit.label(this, "", 14, false,
                UiKit.textMuted(this));
        homeSetupText.setPadding(0, dp(8), 0, 0);
        setupLine.addView(homeSetupText);
        Button setupGoBtn = UiKit.smallButton(this, "去「我的」里开好");
        setupGoBtn.setOnClickListener(v -> showTabSub(EasyCore.TAB_MINE,
                    com.phoneserver.app.core.SubTabCore.MINE_CHECK));
        setupLine.addView(setupGoBtn);

        LinearLayout moreRow = UiKit.row(this);
        Button checkBtn = UiKit.smallButton(this, "打不开？检查一下");
        checkBtn.setOnClickListener(v -> runSelfCheck());
        moreRow.addView(checkBtn);
        root.addView(moreRow);
    }

    /** Website overview: counts + current site, quick switch /
        create / upload. Counts are real; see refreshWorkbench. */
    private void buildSitesOverview(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "网站概览");
        sitesOverviewText = UiKit.label(this, "", 14, false,
                UiKit.textPrimary(this));
        sitesOverviewText.setPadding(0, dp(8), 0, 0);
        card.addView(sitesOverviewText);
        LinearLayout row = UiKit.row(this);
        Button switchBtn = UiKit.smallButton(this, "切换网站");
        switchBtn.setOnClickListener(v -> showTab(EasyCore.TAB_MY_SITES));
        Button createBtn = UiKit.smallButton(this, "上传源码");
        createBtn.setOnClickListener(v -> pickZip(null));
        Button openBtn = UiKit.smallButton(this, "打开网站");
        openBtn.setOnClickListener(v -> openInBrowser());
        row.addView(switchBtn);
        row.addView(createBtn);
        row.addView(openBtn);
        card.addView(row);
    }

    /** AI butler entry card: last check time/state, opens the
        read-only butler. */
    private void buildAiOverview(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "AI 智能管家");
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(8), 0, 0);
        line.addView(UiKit.icon(this, UiKit.ICON_SPARK, 22,
                UiKit.accent(this)));
        aiOverviewText = UiKit.label(this,
                AiButlerUi.lastDiagnosisLine(this), 14, false,
                UiKit.textPrimary(this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(10);
        aiOverviewText.setLayoutParams(lp);
        line.addView(aiOverviewText);
        card.addView(line);
        Button autoBtn = UiKit.bigButton(this,
                com.phoneserver.app.core.AutoShopCore.ENTRY_LABEL
                        + "（上传源码，其余管家自己做）",
                Color.parseColor("#00897B"));
        autoBtn.setSingleLine(false);
        autoBtn.setOnClickListener(v -> AutoShopUi.start(this));
        card.addView(autoBtn);
        Button openBtn = UiKit.smallButton(this, "打开 AI 管家");
        openBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        openBtn.setOnClickListener(v -> showTab(EasyCore.TAB_AI));
        card.addView(openBtn);
        card.setClickable(true);
        card.setOnClickListener(v -> showTab(EasyCore.TAB_AI));
    }

    // ---- v4.1 data cockpit -------------------------------------------
    // Real numbers only: anything we cannot read shows 暂不可用.
    private void buildDashboard(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "服务器工作台");
        String[] names = {"今日外部访问", "累计外部访问",
                "运行状态", "已运行",
                "网站数", "本应用 CPU",
                "整机内存占用", "手机剩余空间",
                "网络", "公网状态",
                DashboardCore.LABEL_SPEED, "最近备份"};
        android.content.res.Configuration cfg =
                getResources().getConfiguration();
        int cols = cfg.screenWidthDp < 340 || cfg.fontScale >= 1.3f
                ? 1 : 2;
        for (int row = 0; row * cols < names.length; row++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lineLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lineLp.topMargin = dp(row == 0 ? 12 : 10);
            line.setLayoutParams(lineLp);
            for (int col = 0; col < cols; col++) {
                int i = row * cols + col;
                if (i >= names.length) {
                    View spacer = new View(this);
                    spacer.setLayoutParams(new LinearLayout.LayoutParams(
                            0, 1, 1f));
                    line.addView(spacer);
                    continue;
                }
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(dp(12), dp(10), dp(12), dp(10));
                cell.setBackground(UiKit.glass(this, 16));
                cell.setElevation(dp(1));
                LinearLayout.LayoutParams cellLp =
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col == 1) cellLp.leftMargin = dp(10);
                cell.setLayoutParams(cellLp);
                TextView name = UiKit.label(this, names[i], 12.5f,
                        false, UiKit.textMuted(this));
                cell.addView(name);
                dashValues[i] = UiKit.label(this, "暂不可用", 16, true,
                        UiKit.textPrimary(this));
                dashValues[i].setPadding(0, dp(4), 0, 0);
                dashValues[i].setFontFeatureSettings("tnum");
                cell.addView(dashValues[i]);
                dashNotes[i] = UiKit.label(this, "", 11, false,
                        UiKit.textMuted(this));
                dashNotes[i].setPadding(0, dp(2), 0, 0);
                cell.addView(dashNotes[i]);
                line.addView(cell);
            }
            card.addView(line);
        }
        dashSpeedNote = dashNotes[10];
        dashVisitNote = dashNotes[0];
        LinearLayout entryRow = UiKit.row(this);
        Button serverEntryBtn = UiKit.smallButton(this, "服务器");
        serverEntryBtn.setOnClickListener(v -> showTab(EasyCore.TAB_SERVER));
        Button monitorEntryBtn = UiKit.smallButton(this, "运行记录");
        monitorEntryBtn.setOnClickListener(v -> showTabSub(
                EasyCore.TAB_MONITOR,
                com.phoneserver.app.core.SubTabCore.MONITOR_LOGS));
        Button aiEntryBtn = UiKit.smallButton(this, "AI 智能管家");
        aiEntryBtn.setOnClickListener(v -> showTab(EasyCore.TAB_AI));
        entryRow.addView(serverEntryBtn);
        entryRow.addView(monitorEntryBtn);
        entryRow.addView(aiEntryBtn);
        card.addView(entryRow);
        LinearLayout entryRow2 = UiKit.row(this);
        Button payEntryBtn = UiKit.smallButton(this, "MPay");
        payEntryBtn.setOnClickListener(v ->
                showTab(EasyCore.TAB_MPAY));
        Button capEntryBtn = UiKit.smallButton(this, "能力中心");
        capEntryBtn.setOnClickListener(v ->
                showSubPage(EasyCore.PANEL_CAPABILITY));
        Button searchEntryBtn = UiKit.smallButton(this, "全局搜索");
        searchEntryBtn.setOnClickListener(v ->
                SearchNotifyUi.showSearch(this, this::goTarget));
        Button notifyEntryBtn = UiKit.smallButton(this, "通知中心");
        notifyEntryBtn.setOnClickListener(v ->
                SearchNotifyUi.showNotifications(this,
                        this::goTarget));
        entryRow2.addView(payEntryBtn);
        entryRow2.addView(capEntryBtn);
        entryRow2.addView(searchEntryBtn);
        entryRow2.addView(notifyEntryBtn);
        card.addView(entryRow2);
    }

    private void buildQuickGrid(LinearLayout root) {
        // All 12 quick actions kept, upload first, grouped into
        // collapsible glass groups; every cell opens the thing
        // itself. Order inside groups follows daily use:
        // 上传源码 / 启动停止 / 打开网站 / 外网 / 进入后台 /
        // 复制网址 / 发给别人 / AI管家 / 备份恢复 / 新手向导 /
        // 检查更新 / 打不开检查.
        LinearLayout card = UiKit.card(this, root, "快捷操作");
        String[] groupNames = {"常用", "网站", "维护"};
        String[][] labels = {
                {"上传源码", "启动网站", "打开网站", "开外网"},
                {"进入后台", "复制网址", "发给别人", "AI管家"},
                {"备份恢复", "新手向导", "检查更新", "打不开检查"}};
        int[][] icons = {
                {UiKit.ICON_UPLOAD, UiKit.ICON_PLAY,
                        UiKit.ICON_EXTERNAL, UiKit.ICON_WIFI},
                {UiKit.ICON_GLOBE, UiKit.ICON_COPY,
                        UiKit.ICON_SHARE, UiKit.ICON_SPARK},
                {UiKit.ICON_SHIELD, UiKit.ICON_CHECK,
                        UiKit.ICON_REFRESH, UiKit.ICON_ACTIVITY}};
        final int[][] actions = {{1, 0, 8, 9}, {2, 3, 10, 4},
                {5, 6, 7, 11}};
        for (int g = 0; g < groupNames.length; g++) {
            final int group = g;
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(dp(4), dp(12), dp(4), dp(2));
            head.setClickable(true);
            head.setFocusable(true);
            TextView headText = UiKit.label(this, groupNames[g], 13,
                    true, UiKit.textMuted(this));
            headText.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(headText);
            UiKit.IconView chevron = UiKit.icon(this,
                    UiKit.ICON_CHEVRON, 18, UiKit.textMuted(this));
            head.addView(chevron);
            card.addView(head);

            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.VERTICAL);
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            for (int col = 0; col < 4; col++) {
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                cell.setPadding(dp(2), dp(9), dp(2), dp(9));
                cell.setBackground(UiKit.glass(this, 16));
                cell.setClickable(true);
                cell.setFocusable(true);
                UiKit.pressable(cell);
                LinearLayout.LayoutParams cellLp =
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (col > 0) cellLp.leftMargin = dp(8);
                cell.setLayoutParams(cellLp);
                cell.addView(UiKit.icon(this, icons[g][col], 22,
                        UiKit.accent(this)));
                TextView tv = UiKit.label(this, labels[g][col], 12.5f,
                        false, UiKit.textPrimary(this));
                tv.setGravity(Gravity.CENTER);
                tv.setPadding(0, dp(6), 0, 0);
                cell.addView(tv);
                if (g == 0 && col == 1) quickPowerLabel = tv;
                if (g == 0 && col == 3) quickPublicLabel = tv;
                final int action = actions[g][col];
                cell.setOnClickListener(v -> quickAction(action));
                line.addView(cell);
            }
            body.addView(line);
            card.addView(body);

            String prefKey = "quick_group_open_" + group;
            boolean open = AppState.safeBoolean(this, prefKey, true);
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            chevron.setRotation(open ? 180f : 0f);
            head.setContentDescription(groupNames[g]
                    + (open ? "，点收起" : "，点展开"));
            head.setOnClickListener(v -> {
                boolean nowOpen = body.getVisibility() != View.VISIBLE;
                body.setVisibility(nowOpen
                        ? View.VISIBLE : View.GONE);
                chevron.setRotation(nowOpen ? 180f : 0f);
                head.setContentDescription(groupNames[group]
                        + (nowOpen ? "，点收起" : "，点展开"));
                AppState.prefs(this).edit()
                        .putBoolean(prefKey, nowOpen).apply();
            });
            UiKit.pressable(head);
        }
    }


    /**
     * v2.10: every quick button opens the thing itself, never just
     * a tab the user then has to search. 检查更新 runs the
     * check, no-site cases open the file
     * picker instead of only toasting.
     */
    private void quickAction(int action) {
        SiteStore.Site site = currentSiteCached();
        switch (action) {
            case 0:
                if (ServerService.isRunning()) {
                    toggleServerPower();
                } else if (site == null) {
                    UiKit.toast(this, "还没有网站，先选你的源码 zip。");
                    pickZip(null);
                } else {
                    startSitePlain();
                }
                break;
            case 1: pickZip(null); break;
            case 2:
                if (site == null) {
                    UiKit.toast(this, "还没有网站，先选你的源码 zip。");
                    pickZip(null);
                } else {
                    openSiteAdmin(site);
                }
                break;
            case 3: copyEasyAddress(); break;
            case 4: showTab(EasyCore.TAB_AI); break;
            case 5:
                if (site == null) {
                    UiKit.toast(this, "还没有网站，先选你的源码 zip。");
                    pickZip(null);
                } else {
                    showBackupDialog(site);
                }
                break;
            case 6: openGuide(); break;
            case 7: checkForUpdate(true); break;
            case 8: openInBrowser(); break;
            case 9: togglePublicAccess(); break;
            case 10: shareEasyAddress(); break;
            case 11: runSelfCheck(); break;
            default: break;
        }
    }

    private void refreshDashboard(SiteStore.Site site) {
        if (dashValues[0] == null) return;
        boolean running = ServerService.isRunning();
        // Persistent counts, shown even while stopped. Headline =
        // external visitors; local preview stays in the note line.
        long visitsToday = VisitStats.todayExternal(this);
        long visitsTotal = VisitStats.totalExternal(this);
        long visitsLocal = VisitStats.todayLocal(this);
        UiKit.setTextIfChanged(dashValues[0],
                DashboardCore.formatCount(visitsToday));
        UiKit.setTextIfChanged(dashValues[1],
                DashboardCore.formatCount(visitsTotal));
        if (dashVisitNote != null) {
            UiKit.setTextIfChanged(dashVisitNote,
                    com.phoneserver.app.core.VisitStatsCore.NOTE
                            + (visitsLocal > 0
                                    ? " · 本机打开 " + visitsLocal
                                            + " 次（不算在内）"
                                    : ""));
        }
        UiKit.setTextIfChanged(dashValues[2],
                running ? "运行中" : "已停止");
        UiKit.setTextIfChanged(dashValues[3], running
                ? DashboardCore.formatUptimeSec(
                        ServerService.uptimeMs() / 1000) : "—");
        UiKit.setTextIfChanged(dashNotes[2],
                site == null ? "还没有网站" : "当前「" + site.name + "」");
        UiKit.setTextIfChanged(dashNotes[3], running ? "" : "点启动网站");
        long latency = ServerService.tunnelState()
                == ServerService.TunnelState.ON
                ? ServerService.tunnelLatencyMs() : -1;
        String provider = ServerService.tunnelProviderLabel();
        UiKit.setTextIfChanged(dashValues[10], latency > 0
                ? DashboardCore.formatLatency(latency) : "暂不可用");
        if (dashSpeedNote != null) {
            UiKit.setTextIfChanged(dashSpeedNote, latency > 0
                    ? DashboardCore.speedNoteText(latency, provider,
                            ServerService.tunnelLatencyAtMs(),
                            System.currentTimeMillis())
                    : (running ? "公网开启后测速" : "网站未启动"));
        }
        // Public state, straight from the real tunnel state.
        ServerService.TunnelState tunnel = ServerService.tunnelState();
        String publicText;
        String publicNote = "";
        switch (tunnel) {
            case ON:
                publicText = "已开启";
                publicNote = provider == null ? "" : provider;
                break;
            case CONNECTING:
                publicText = "正在开启";
                publicNote = ServerService.tunnelProgress();
                break;
            case FAILED:
                publicText = "开启失败";
                publicNote = ServerService.tunnelRetryNote();
                if (publicNote == null || publicNote.isEmpty()) {
                    publicNote = ServerService.tunnelError();
                }
                break;
            default:
                publicText = running ? "未开启" : "未开启";
                publicNote = running ? "别人还打不开" : "网站未启动";
                break;
        }
        UiKit.setTextIfChanged(dashValues[9], publicText);
        UiKit.setTextIfChanged(dashNotes[9],
                publicNote == null ? "" : publicNote);
        UiKit.setTextIfChanged(dashSiteText, site == null
                ? "还没有网站，上传源码 zip 就能上线。"
                : "当前网站「" + site.name + "」"
                        + (running ? " · 已运行 "
                                + DashboardCore.formatUptimeSec(
                                        ServerService.uptimeMs() / 1000)
                                : " · 已停止"));
        UiKit.setTextIfChanged(dashSummaryText,
                DashboardCore.todaySummary(visitsToday, latency));
        if (tickCount % 5 == 0 || sitesOverviewText != null
                && sitesOverviewText.getText().length() == 0) {
            refreshWorkbenchExtras(site);
        }
        // Slow metrics at most every 15s, off the scroll path.
        long now = System.currentTimeMillis();
        if (now - dashSlowAt < 15_000) {
            applySlowDash();
            return;
        }
        dashSlowAt = now;
        final SiteStore.Site target = site;
        new Thread(() -> {
            try {
                android.os.StatFs fs = new android.os.StatFs(
                        getFilesDir().getAbsolutePath());
                dashStorageFree = fs.getAvailableBytes();
            } catch (Exception ignored) { }
            try {
                android.app.ActivityManager am =
                        (android.app.ActivityManager)
                                getSystemService(ACTIVITY_SERVICE);
                android.app.ActivityManager.MemoryInfo mi =
                        new android.app.ActivityManager.MemoryInfo();
                if (am != null) {
                    am.getMemoryInfo(mi);
                    dashMemTotal = mi.totalMem;
                    dashMemUsed = mi.totalMem - mi.availMem;
                }
            } catch (Exception ignored) { }
            // Own-process CPU share of total capacity, sampled
            // over the slow interval. First sample has no delta,
            // so it stays 暂不可用 instead of inventing a number.
            try {
                long cpuMs = android.os.Process.getElapsedCpuTime();
                long at = System.currentTimeMillis();
                if (cpuSampleAt > 0 && at > cpuSampleAt
                        && cpuMs >= cpuSampleMs) {
                    int cores = Math.max(1,
                            Runtime.getRuntime().availableProcessors());
                    double pct = (cpuMs - cpuSampleMs) * 100.0
                            / ((at - cpuSampleAt) * cores);
                    cpuText = String.format(java.util.Locale.ROOT,
                            "%.1f%%", Math.min(100.0, pct));
                }
                cpuSampleAt = at;
                cpuSampleMs = cpuMs;
            } catch (Exception ignored) { }
            networkText = readNetworkText();
            String backup = "";
            if (target != null) {
                try {
                    java.io.File latest =
                            store.latestSnapshot(target.id);
                    backup = latest != null
                            ? BackupCore.formatWhenShort(
                                    latest.lastModified())
                            : "还没有";
                } catch (Exception ignored) { }
            }
            dashBackupText = backup;
            runOnUiThread(() -> { if (alive()) applySlowDash(); });
        }, "dash-slow").start();
        applySlowDash();
    }

    /** Sites / AI overview cards (real data, throttled
        by the caller because they touch files). */
    private void refreshWorkbenchExtras(SiteStore.Site site) {
        try {
            java.util.List<SiteStore.Site> sites = store.listSites();
            int total = sites.size();
            int runningCount = (ServerService.isRunning() ? 1 : 0)
                    + V2Manager.extraSiteCount();
            if (runningCount > total) runningCount = total;
            String err = ServerService.lastError();
            int abnormal = !ServerService.isRunning()
                    && err != null && !err.isEmpty() && total > 0
                    ? 1 : 0;
            int stopped = Math.max(0, total - runningCount - abnormal);
            UiKit.setTextIfChanged(dashValues[4], total + " 个");
            UiKit.setTextIfChanged(dashNotes[4], site == null
                    ? "还没有当前网站" : "当前「" + site.name + "」");
            if (sitesOverviewText != null) {
                UiKit.setTextIfChanged(sitesOverviewText, total == 0
                        ? "还没有网站。上传源码 zip 就能上线。"
                        : "共 " + total + " 个 · 运行 " + runningCount
                                + " · 停止 " + stopped
                                + " · 异常 " + abnormal
                                + (site == null ? ""
                                        : "\n当前网站「" + site.name
                                                + "」"));
            }
        } catch (Exception ignored) {
            UiKit.setTextIfChanged(dashValues[4], "暂不可用");
            if (sitesOverviewText != null) {
                UiKit.setTextIfChanged(sitesOverviewText,
                        "网站列表暂时读不到，稍后再看。");
            }
        }
        if (aiOverviewText != null) {
            UiKit.setTextIfChanged(aiOverviewText,
                    AiButlerUi.lastDiagnosisLine(this));
        }
    }

    /** Current network kind from the system, or 暂不可用. */
    private String readNetworkText() {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager)
                            getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return "";
            android.net.Network net = cm.getActiveNetwork();
            if (net == null) return "无网络";
            android.net.NetworkCapabilities caps =
                    cm.getNetworkCapabilities(net);
            if (caps == null) return "";
            String kind;
            if (caps.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                kind = "Wi-Fi";
            } else if (caps.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) {
                kind = "移动网络";
            } else if (caps.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) {
                kind = "有线网络";
            } else if (caps.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                kind = "VPN";
            } else {
                kind = "已连接";
            }
            boolean validated = caps.hasCapability(
                    android.net.NetworkCapabilities
                            .NET_CAPABILITY_VALIDATED);
            return kind + (validated ? " · 已联网" : " · 未确认联网");
        } catch (Exception e) {
            return "";
        }
    }

    private void applySlowDash() {
        if (dashValues[5] == null) return;
        UiKit.setTextIfChanged(dashValues[5],
                cpuText.isEmpty() ? "暂不可用" : cpuText);
        UiKit.setTextIfChanged(dashNotes[5], "占整机算力");
        String mem = DashboardCore.memoryText(dashMemUsed, dashMemTotal);
        UiKit.setTextIfChanged(dashValues[6],
                DashboardCore.MISSING.equals(mem) ? "暂不可用" : mem);
        UiKit.setTextIfChanged(dashNotes[6], dashMemTotal > 0
                ? DashboardCore.memoryDetailText(
                        dashMemUsed, dashMemTotal) : "");
        UiKit.setTextIfChanged(dashValues[7], dashStorageFree >= 0
                ? DashboardCore.formatBytes(dashStorageFree)
                : "暂不可用");
        if (networkText.isEmpty()) networkText = readNetworkText();
        UiKit.setTextIfChanged(dashValues[8],
                networkText.isEmpty() ? "暂不可用" : networkText);
        UiKit.setTextIfChanged(dashValues[11],
                dashBackupText.isEmpty() ? "暂不可用" : dashBackupText);
        UiKit.setTextIfChanged(dashNotes[11],
                "还没有".equals(dashBackupText)
                        ? "先导出一份整站备份" : "");
    }


    private void refreshUpdateBadge() {
        if (mineBadgeDot == null) return;
        int available = AppState.safeInt(this, "update_available_code", 0);
        boolean show = available
                > UpdateManager.currentVersionCode(this);
        mineBadgeDot.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private String easyDisplayAddress() {
        String pub = ServerService.tunnelUrl();
        if (ServerService.tunnelState() == ServerService.TunnelState.ON
                && pub != null && !pub.isEmpty()) {
            // v6.6.2: only share fixed domain when sync really
            // succeeded for this tunnel; else share tunnel URL.
            if (FreeDomainSync.syncedForCurrent(this, pub))
                return "https://" + FreeDomainSync.domain(this);
            return pub;
        }
        String lan = lanAddress();
        return lan != null ? lan : localAddress();
    }

    private void refreshEasyHome() {
        if (easyStatusText == null) return;
        SiteStore.Site site = currentSiteCached();
        EasyCore.Step step = currentStep(site);
        UiKit.setTextIfChanged(easyStatusText,
                EasyCore.statusSentence(step,
                        site == null ? "" : site.name));
        easyDot.setState(EasyCore.statusIsGood(step)
                ? UiKit.success(this)
                : step == EasyCore.Step.PUBLIC_FAILED
                        ? UiKit.danger(this) : UiKit.warning(this),
                ServerService.isRunning());
        int cur = EasyCore.stepNumber(step);
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < EasyCore.STEP_LABELS.length; i++) {
            if (i > 0) steps.append("   →   ");
            steps.append(i + 1 < cur ? "✓ " : (i + 1) + ". ");
            steps.append(EasyCore.STEP_LABELS[i]);
        }
        UiKit.setTextIfChanged(easyStepText, steps.toString());
        UiKit.setTextIfChanged(easyPrimaryBtn,
                EasyCore.primaryButtonText(step));
        boolean running = ServerService.isRunning();
        boolean noSite = step == EasyCore.Step.CHOOSE_ZIP;
        // Hero visual + state bound to the real server state:
        // running full color, stopped dimmed, failure orange-red
        // with the real reason under it.
        String lastErr = ServerService.lastError();
        boolean failed = !running && lastErr != null
                && !lastErr.isEmpty();
        boolean publicFailed = step == EasyCore.Step.PUBLIC_FAILED;
        if (heroVisual != null) {
            // v4.2.8: hologram bound to the real phase --
            // starting wakes up, stopping decelerates, a failed
            // start never shows the running animation.
            heroVisual.setState(failed || publicFailed
                    ? UiKit.ServerVisualView.STATE_ERROR
                    : ServerService.isStopping()
                            ? UiKit.ServerVisualView.STATE_STOPPING
                            : ServerService.isStarting()
                                    ? UiKit.ServerVisualView
                                            .STATE_STARTING
                                    : running
                                            ? ServerService
                                                    .tunnelState()
                                                    == ServerService
                                                            .TunnelState
                                                            .CONNECTING
                                                    ? UiKit
                                                            .ServerVisualView
                                                            .STATE_CONNECTING
                                                    : UiKit
                                                            .ServerVisualView
                                                            .STATE_RUNNING
                                            : UiKit.ServerVisualView
                                                    .STATE_STOPPED);
            heroVisual.setNetwork(
                    ServerService.tunnelState()
                            == ServerService.TunnelState.ON,
                    ServerService.tunnelLatencyMs());
            updateHeroSiteIcon(site);
        }
        if (heroStateText != null) {
            UiKit.setTextIfChanged(heroStateText, failed
                    ? "启动失败" : publicFailed ? "公网没开起来"
                    : ServerService.isStopping() ? "停止中"
                    : ServerService.isStarting() ? "启动中"
                    : running ? "运行中"
                    : noSite ? "还没有网站" : "已停止");
        }
        if (heroErrorText != null) {
            String reason = failed ? lastErr
                    : publicFailed ? ServerService.tunnelError() : "";
            if (reason == null) reason = "";
            UiKit.setTextIfChanged(heroErrorText, reason);
            heroErrorText.setVisibility(reason.isEmpty()
                    ? View.GONE : View.VISIBLE);
        }
        if (heroStartBtn != null) {
            UiKit.setTextIfChanged(heroStartBtn,
                    running ? "已启动" : "启动");
            heroStartBtn.setEnabled(!running && !noSite
                    && !ServerService.isStarting()
                    && !ServerService.isStopping());
        }
        if (heroStopBtn != null) {
            heroStopBtn.setEnabled(running);
        }
        if (heroManageBtn != null) {
            heroManageBtn.setEnabled(!noSite);
        }
        if (quickPowerLabel != null) {
            UiKit.setTextIfChanged(quickPowerLabel,
                    running ? "停止网站" : "启动网站");
        }
        if (quickPublicLabel != null) {
            UiKit.setTextIfChanged(quickPublicLabel,
                    ServerService.tunnelState()
                            == ServerService.TunnelState.ON
                            ? "关外网" : "开外网");
        }
        // Hero already carries start; the wizard button covers the
        // other steps, so do not show start twice.
        easyPrimaryBtn.setVisibility(step == EasyCore.Step.START_SITE
                ? View.GONE : View.VISIBLE);
        String hint = EasyCore.stepHint(step);
        if (site != null && "JAVA".equals(site.type)
                && (JavaManager.isBusy() || !JavaManager.isRunning())) {
            String js = JavaManager.statusSentence();
            if (js != null && !js.isEmpty()) hint = js;
        }
        UiKit.setTextIfChanged(easyHintText, hint);
        if (easyUploadBtn != null) {
            easyUploadBtn.setVisibility(
                    EasyCore.uploadEntryVisible(step)
                            ? View.VISIBLE : View.GONE);
            boolean importing = uploadPhase
                    == EasyCore.UploadPhase.IMPORTING;
            UiKit.setTextIfChanged(easyUploadBtn, importing
                    ? "正在把网站放进来…"
                    : EasyCore.uploadButtonText(hasRealSite(site)));
            easyUploadBtn.setEnabled(!importing);
        }
        refreshSetupCard();
        refreshDashboard(site);
        loadEasyDbSummary(site);
        updateEasyBackupText(site);
        boolean showAddress = ServerService.isRunning();
        // Keep the card visible when stopped: hiding it left the
        // 网址 small tab nearly empty with no explanation.
        easyAddressCard.setVisibility(View.VISIBLE);
        if (!showAddress) {
            UiKit.setTextIfChanged(easyAddressCaption,
                    "网站还没启动，启动后这里会显示别人能打开的网址。");
            UiKit.setTextIfChanged(easyAddressText, "—");
            if (easyQrView != null) {
                easyQrView.setVisibility(View.GONE);
            }
            if (easySwitchBtn != null) {
                easySwitchBtn.setVisibility(View.GONE);
            }
            easyQrUrl = "";
            return;
        }
        if (easyQrView != null) easyQrView.setVisibility(qrOpen ? View.VISIBLE : View.GONE);
        String addr = easyDisplayAddress();
        boolean pub = ServerService.tunnelState()
                == ServerService.TunnelState.ON;
        if (easySwitchBtn != null) {
            easySwitchBtn.setVisibility(pub
                    && !"custom".equals(ServerService.tunnelProviderId())
                    ? View.VISIBLE : View.GONE);
        }
        UiKit.setTextIfChanged(easyAddressCaption, pub
                ? (ServerService.tunnelVisitorScreen()
                        ? "别人打开的网址（" + ServerService.tunnelLatencyNote()
                          + "；不想有提示页就点下面「测速换最快的网址」）"
                        : "别人打开的网址（" + ServerService.tunnelLatencyNote()
                          + "，不在同一 Wi-Fi 也能打开）")
                : lanAddress() != null
                        ? "同一 Wi-Fi 的人打开的网址"
                        : "这台手机自己打开的网址");
        UiKit.setTextIfChanged(easyAddressText, addr);
        if (!addr.equals(easyQrUrl)) {
            easyQrUrl = addr;
            final String target = addr;
            new Thread(() -> {
                try {
                    android.graphics.Bitmap bmp =
                            UiKit.qrBitmap(this, target, 168);
                    runOnUiThread(() -> {
                        if (alive() && target.equals(easyQrUrl)) {
                            easyQrView.setImageBitmap(bmp);
                        }
                    });
                } catch (Exception ignored) { }
            }, "easy-qr").start();
        }
    }

    /** Home switch: start the current site, or stop it after a confirm. */
    private void toggleServerPower() {
        if (!ServerService.isRunning()) {
            startSitePlain();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("停止网站？")
                .setMessage("停止后别人就打不开了。")
                .setPositiveButton("停止", (d, w) -> {
                    ServerService.stop(this);
                    handler.postDelayed(this::refreshStatus, 600);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void easyPrimaryAction() {
        SiteStore.Site site = currentSiteCached();
        EasyCore.Step step = currentStep(site);
        switch (step) {
            case CHOOSE_ZIP:
                pickZip(null);
                break;
            case START_SITE:
                startSitePlain();
                break;
            case RUNNING_LOCAL:
            case PUBLIC_FAILED:
                togglePublicAccess();
                break;
            case PUBLIC_CONNECTING:
                togglePublicAccess();
                break;
            case RUNNING_PUBLIC:
            default:
                copyEasyAddress();
                break;
        }
    }

    private void copyEasyAddress() {
        String addr = easyDisplayAddress();
        if (!UiKit.copyText(this, "网站网址", addr)) {
            UiKit.toast(this, "复制没成功，长按网址手动复制一下："
                    + addr);
            return;
        }
        boolean publicOn = ServerService.tunnelState()
                == ServerService.TunnelState.ON
                && (addr.equals(ServerService.tunnelUrl())
                    || (FreeDomainSync.syncedForCurrent(this,
                            ServerService.tunnelUrl())
                        && addr.equals("https://"
                            + FreeDomainSync.domain(this))));
        if (publicOn) {
            UiKit.toast(this, "网址已复制，粘贴发给别人就行：" + addr);
        } else if (!ServerService.isRunning()) {
            UiKit.toast(this, "已复制 " + addr
                    + "，但网站还没启动，别人现在打不开。"
                    + "先点「启动网站」，再开「别人也能打开」。");
        } else {
            UiKit.toast(this, "已复制 " + addr
                    + "，这个只有同一 Wi-Fi 的人能打开。"
                    + "要发给外地顾客，先开「别人也能打开」生成网址。");
        }
    }

    private void shareEasyAddress() {
        ShareKit.shareText(this, "我的网站：" + easyDisplayAddress(),
                "把网址发给别人");
    }

    private void buildEasySitesPanel(LinearLayout root) {
        // v2.5.1: same plain wording as home, always at the top.
        easySitesUploadBtn = UiKit.bigButton(this, "上传源码 zip",
                Color.parseColor("#1565C0"));
        easySitesUploadBtn.setOnClickListener(v -> pickZip(null));
        root.addView(easySitesUploadBtn);
        TextView tip = UiKit.label(this,
                "选源码 zip 就行，剩下的 APP 自己配好。", 14, false,
                UiKit.textMuted(this));
        tip.setPadding(dp(6), dp(10), dp(6), 0);
        root.addView(tip);
        LinearLayout card = UiKit.card(this, root, "我的网站");
        easySiteListLayout = new LinearLayout(this);
        easySiteListLayout.setOrientation(LinearLayout.VERTICAL);
        card.addView(easySiteListLayout);
    }

    private void refreshEasySiteList() {
        if (easySiteListLayout == null) return;
        easySiteListLayout.removeAllViews();
        List<SiteStore.Site> sites = store.listSites();
        String currentId = AppState.currentSiteId(this);
        if (sites.isEmpty()) {
            easySiteListLayout.addView(UiKit.emptyState(this,
                    UiKit.ICON_GLOBE, "还没有网站",
                    "点上面的按钮，选你的源码 zip。"));
            return;
        }
        for (SiteStore.Site site : sites) {
            boolean isCurrent = site.id.equals(currentId);
            LinearLayout rowBox = new LinearLayout(this);
            rowBox.setOrientation(LinearLayout.VERTICAL);
            rowBox.setPadding(dp(16), dp(14), dp(16), dp(12));
            rowBox.setBackground(UiKit.glass(this, 20));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(12);
            rowBox.setLayoutParams(rowLp);
            LinearLayout nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            // v4.2.0: the site's own icon beside its name
            // (manual > favicon > default 手机服务器 icon).
            nameRow.addView(siteIconView(site, 44));
            TextView nameTv = UiKit.label(this, site.name, 16, true,
                    UiKit.textPrimary(this));
            LinearLayout.LayoutParams easyNameLp =
                    new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            easyNameLp.leftMargin = dp(10);
            nameTv.setLayoutParams(easyNameLp);
            nameRow.addView(nameTv);
            if (isCurrent) {
                nameRow.addView(UiKit.chip(this, "正在用这个",
                        UiKit.success(this)));
            }
            rowBox.addView(nameRow);
            TextView sub = UiKit.label(this,
                    site.canRun ? "可以正常打开" : "还差一点，点检查看看",
                    13, false, UiKit.textMuted(this));
            sub.setPadding(0, dp(4), 0, 0);
            rowBox.addView(sub);
            LinearLayout btnRow = UiKit.row(this);
            Button useBtn = UiKit.smallButton(this,
                    isCurrent ? "正在用这个" : "用这个网站");
            useBtn.setEnabled(!isCurrent);
            useBtn.setOnClickListener(v -> {
                AppState.setCurrentSiteId(this, site.id);
                AppState.prefs(this).edit()
                        .putBoolean("easyHasSite", true).apply();
                refreshAll();
                refreshEasySiteList();
                UiKit.toast(this, ServerService.isRunning()
                        ? "已换成「" + site.name + "」，回工作台重新启动后生效。"
                        : "已换成「" + site.name + "」，回工作台点启动。");
            });
            Button renewBtn = UiKit.smallButton(this, "换新源码");
            renewBtn.setOnClickListener(v -> pickZip(site.id));
            Button delBtn = UiKit.smallButton(this, "删除");
            delBtn.setOnClickListener(v -> confirmDelete(site));
            btnRow.addView(useBtn);
            btnRow.addView(renewBtn);
            btnRow.addView(delBtn);
            rowBox.addView(btnRow);
            // v2.5.3: every site gets its own admin + data entry.
            LinearLayout adminRow = UiKit.row(this);
            Button adminBtn = UiKit.smallButton(this, "进入网站后台");
            adminBtn.setOnClickListener(v -> openSiteAdmin(site));
            adminBtn.setOnLongClickListener(v -> {
                showAdminSettings(site, null);
                return true;
            });
            Button dbBtn = UiKit.smallButton(this, "看数据库");
            dbBtn.setOnClickListener(v -> showEasyDatabase(site));
            Button adminSetBtn = UiKit.smallButton(this, "后台设置");
            adminSetBtn.setOnClickListener(
                    v -> showAdminSettings(site, null));
            Button filesBtn = UiKit.smallButton(this, "文件");
            filesBtn.setOnClickListener(v -> showFiles(site));
            adminRow.addView(adminBtn);
            adminRow.addView(dbBtn);
            adminRow.addView(adminSetBtn);
            adminRow.addView(filesBtn);
            rowBox.addView(adminRow);
            LinearLayout backupRow = UiKit.row(this);
            Button backupBtn = UiKit.smallButton(this, "备份 / 恢复");
            backupBtn.setOnClickListener(v -> showBackupDialog(site));
            backupRow.addView(backupBtn);
            Button iconBtn = UiKit.smallButton(this, "网站图标");
            iconBtn.setOnClickListener(v -> {
                if (SiteIcon.hasManual(site)) {
                    new AlertDialog.Builder(this)
                            .setTitle("「" + site.name + "」的网站图标")
                            .setMessage("现在用的是你手动上传的图标，"
                                    + "工作台和网站列表都显示这张图。")
                            .setPositiveButton("换一张",
                                    (d, w) -> pickSiteIcon(site))
                            .setNeutralButton("删除，恢复默认",
                                    (d, w) ->
                                            confirmDeleteSiteIcon(site))
                            .setNegativeButton("取消", null)
                            .show();
                } else {
                    pickSiteIcon(site);
                }
            });
            backupRow.addView(iconBtn);
            rowBox.addView(backupRow);
            easySiteListLayout.addView(rowBox);
        }
        // Deleted sites keep their auto backups; offer them back here.
        java.util.List<String> orphans = store.orphanSnapshotSiteIds();
        if (!orphans.isEmpty()) {
            TextView orphanTitle = UiKit.label(this,
                    "已删除网站的自动备份（还能恢复回来）", 14, true,
                    UiKit.textPrimary(this));
            orphanTitle.setPadding(dp(4), dp(16), dp(4), dp(4));
            easySiteListLayout.addView(orphanTitle);
            for (String orphanId : orphans) {
                java.io.File latest = store.latestSnapshot(orphanId);
                if (latest == null) continue;
                String label = "恢复自动备份";
                try {
                    BackupCore.Preview pv = BackupCore.inspect(latest);
                    label = "恢复「" + pv.siteName + "」· "
                            + BackupCore.formatWhenShort(pv.createdAt);
                } catch (Exception ignored) { }
                Button restoreBtn = UiKit.smallButton(this, label);
                restoreBtn.setGravity(Gravity.START
                        | Gravity.CENTER_VERTICAL);
                restoreBtn.setOnClickListener(v ->
                        confirmRestoreFile(latest, null, false));
                easySiteListLayout.addView(restoreBtn);
            }
        }
    }

    // ---- v4.2.0 网站图标 -------------------------------------------
    // Manual upload > site favicon > default 手机服务器 icon.
    // Resolution/decoding runs off-main and is cached in SiteIcon;
    // the hero re-checks at most every 15s (or immediately after
    // upload/delete/deploy via heroIconForce) so the 1s ticker
    // does no file IO for the icon.

    private void updateHeroSiteIcon(SiteStore.Site site) {
        if (heroVisual == null) return;
        String siteId = site == null ? "" : site.id;
        long now = System.currentTimeMillis();
        if (!heroIconForce && siteId.equals(heroIconSiteId)
                && now - heroIconCheckedAt < 15_000) {
            return;
        }
        heroIconForce = false;
        heroIconSiteId = siteId;
        heroIconCheckedAt = now;
        if (site == null) {
            heroVisual.setSiteIcon(null, "服务器状态图");
            return;
        }
        new Thread(() -> {
            SiteIcon.Resolved resolved = SiteIcon.resolve(store, site);
            runOnUiThread(() -> {
                if (!alive() || heroVisual == null) return;
                if (!site.id.equals(AppState.currentSiteId(this))) {
                    return; // switched away while decoding
                }
                heroVisual.setSiteIcon(resolved.bitmap,
                        resolved.bitmap == null
                                ? "服务器状态图"
                                : "网站图标：" + site.name);
            });
        }, "site-icon-hero").start();
    }

    /** Rounded site-icon thumb for list rows / settings preview.
        Shows the default 手机服务器 icon until (unless) the
        site's own icon decodes -- never blank. */
    private android.widget.ImageView siteIconView(
            SiteStore.Site site, int sizeDp) {
        android.widget.ImageView iv =
                new android.widget.ImageView(this);
        int s = dp(sizeDp);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(s, s);
        iv.setLayoutParams(lp);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(4), dp(4), dp(4), dp(4));
        iv.setBackground(UiKit.glass(this, 14));
        iv.setContentDescription(site.name + " 的网站图标");
        try {
            iv.setImageDrawable(getDrawable(R.mipmap.ic_launcher));
        } catch (Throwable ignored) { }
        if (site != null) {
            iv.setTag(site.id);
            new Thread(() -> {
                SiteIcon.Resolved resolved =
                        SiteIcon.resolve(store, site);
                if (resolved.bitmap == null) return;
                runOnUiThread(() -> {
                    if (!alive()) return;
                    if (site.id.equals(iv.getTag())) {
                        iv.setImageBitmap(resolved.bitmap);
                    }
                });
            }, "site-icon-thumb").start();
        }
        return iv;
    }

    /** Pick an image as this site's manual icon. */
    private void pickSiteIcon(SiteStore.Site site) {
        if (site == null) {
            UiKit.toast(this, "还没有网站，先上传源码。");
            return;
        }
        pendingIconSiteId = site.id;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        try {
            startActivityForResult(intent, REQ_PICK_SITE_ICON);
        } catch (Exception e) {
            pendingIconSiteId = null;
            UiKit.toast(this, "打不开相册选择，请先把图标图片存到相册再试。");
        }
    }

    private void handleSiteIconPicked(Uri uri) {
        String siteId = pendingIconSiteId;
        pendingIconSiteId = null;
        SiteStore.Site site = siteId == null ? null
                : store.loadSite(siteId);
        if (site == null) {
            UiKit.toast(this, "这个网站不在了，图标没有保存。");
            return;
        }
        AlertDialog progress = loadingDialog("正在保存网站图标…", 120_000);
        new Thread(() -> {
            String err;
            try (InputStream in = getContentResolver()
                    .openInputStream(uri)) {
                String mime = getContentResolver().getType(uri);
                err = SiteIcon.saveManualIcon(site, in, mime);
            } catch (Throwable e) {
                err = "读取这张图失败，请重新从相册选一次。";
            }
            final String result = err;
            runOnUiThread(() -> {
                dismissQuietly(progress);
                if (!alive()) return;
                if (result != null) {
                    new AlertDialog.Builder(this)
                            .setTitle("网站图标没保存上")
                            .setMessage(result)
                            .setPositiveButton("知道了", null)
                            .show();
                    return;
                }
                heroIconForce = true;
                refreshAll();
                refreshEasySiteList();
                if (panelBuilt[1]) loadSiteSettingsIntoUi();
                UiKit.toast(this, "网站图标已保存，工作台和网站列表"
                        + "马上显示这张图。");
            });
        }, "site-icon-save").start();
    }

    private void confirmDeleteSiteIcon(SiteStore.Site site) {
        if (site == null || !SiteIcon.hasManual(site)) return;
        new AlertDialog.Builder(this)
                .setTitle("删除手动上传的网站图标？")
                .setMessage("删掉后恢复成网站自己的图标；网站本身没有"
                        + "图标时，显示默认的手机服务器图标。")
                .setPositiveButton("删除，恢复默认", (d, w) -> {
                    SiteIcon.deleteManual(site);
                    heroIconForce = true;
                    refreshAll();
                    refreshEasySiteList();
                    if (panelBuilt[1]) loadSiteSettingsIntoUi();
                    UiKit.toast(this, "已删除手动图标，恢复默认显示。");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateEasyBackupText(SiteStore.Site site) {
        if (easyBackupText == null) return;
        if (site == null) {
            UiKit.setTextIfChanged(easyBackupText, "");
            return;
        }
        long now = System.currentTimeMillis();
        if (site.id.equals(easyBackupSiteId)
                && now - easyBackupLoadAt < 15_000) return;
        easyBackupSiteId = site.id;
        easyBackupLoadAt = now;
        java.io.File latest = store.latestSnapshot(site.id);
        String text = latest != null
                ? "最近自动备份：" + BackupCore.formatWhen(
                        latest.lastModified())
                        + "（保留最近 5 份）。覆盖安装不会丢；"
                        + "不要卸载、不要清数据，重要数据点上面"
                        + "「备份 / 恢复」导出存好。"
                : "还没有自动备份，启动网站后每天会自动留一份。"
                        + "重要数据先点上面「备份 / 恢复」导出存好；"
                        + "不要卸载、不要清数据。";
        UiKit.setTextIfChanged(easyBackupText, text);
    }

    // ---- site admin + data (v2.5.3) -----------------------------------
    //
    // One tap into the site's own admin login page, and one tap to
    // see where its data lives. The admin entrance is detected from
    // the site files; a hand-typed entrance is remembered per site.

    private String adminPathFor(SiteStore.Site site) {
        if (site == null) return null;
        String manual = AppState.safeString(this, "adminPath_" + site.id, "");
        if (manual != null && !manual.isEmpty()) return manual;
        return AdminCore.detectAdminPath(site.filesDir);
    }

    private boolean hasAdminCreds(SiteStore.Site site) {
        return site != null
                && !SecureStore.get(this,
                        SecureStore.adminUserKey(site.id)).isEmpty()
                && !SecureStore.get(this,
                        SecureStore.adminPassKey(site.id)).isEmpty();
    }

    private boolean adminAutoEnabled(SiteStore.Site site) {
        return site != null && AppState.safeBoolean(this, "adminAutoLogin_" + site.id, true);
    }

    private void openSiteAdmin(SiteStore.Site site) {
        if (site == null) {
            UiKit.toast(this, "还没有网站，先上传源码 zip。");
            return;
        }
        String path = adminPathFor(site);
        if (path == null) {
            UiKit.toast(this, "没找到这个网站的后台入口，"
                    + "在「后台设置」里填一下，比如 admin/login.php。");
            showAdminSettings(site, () -> openSiteAdmin(site));
            return;
        }
        // v2.5.5: first time with no saved account, offer to fill
        // it once so later entries log in by themselves. Skipping
        // is fine: manual login still works and we stop asking.
        boolean setupSeen = AppState.safeBoolean(this, "adminSetupSeen_" + site.id, false);
        if (!hasAdminCreds(site) && !setupSeen) {
            new AlertDialog.Builder(this)
                    .setTitle("「" + site.name + "」的后台")
                    .setMessage("先填一次后台账号密码，以后点"
                            + "「进入网站后台」就自动登录，"
                            + "不用每次都填。也可以不填，"
                            + "自己手动登录。")
                    .setPositiveButton("现在填一次", (d, w) ->
                            showAdminSettings(site,
                                    () -> openSiteAdmin(site)))
                    .setNeutralButton("直接手动登录", (d, w) -> {
                        AppState.prefs(this).edit().putBoolean(
                                "adminSetupSeen_" + site.id, true)
                                .apply();
                        proceedOpenAdmin(site, path);
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        proceedOpenAdmin(site, path);
    }

    /** Start/switch the server as needed, then open the admin
        inside the app (auto-login happens in AdminWebActivity). */
    private void proceedOpenAdmin(SiteStore.Site site, String path) {
        boolean switched = !site.id.equals(AppState.currentSiteId(this));
        if (switched) {
            AppState.setCurrentSiteId(this, site.id);
            AppState.prefs(this).edit()
                    .putBoolean("easyHasSite", true).apply();
            cachedSiteAt = 0;
        }
        Runnable open = () -> launchAdminWeb(site, path);
        if (ServerService.isRunning() && !switched) {
            open.run();
        } else if (ServerService.isRunning()) {
            UiKit.toast(this, "正在换成「" + site.name
                    + "」并打开它的后台，稍等几秒…");
            ServerService.restart(this);
            waitServerReady(site.name, open);
        } else {
            UiKit.toast(this, "网站还没启动，正在先启动，"
                    + "稍等几秒自动打开后台…");
            ServerService.start(this);
            waitServerReady(null, open);
        }
        refreshAll();
    }

    private void launchAdminWeb(SiteStore.Site site, String path) {
        Intent it = new Intent(this, AdminWebActivity.class);
        it.putExtra(AdminWebActivity.EXTRA_SITE_ID, site.id);
        it.putExtra(AdminWebActivity.EXTRA_SITE_NAME, site.name);
        it.putExtra(AdminWebActivity.EXTRA_URL,
                AdminCore.adminUrl(localAddress(), path));
        it.putExtra(AdminWebActivity.EXTRA_AUTO,
                adminAutoEnabled(site) && hasAdminCreds(site));
        try {
            startActivity(it);
        } catch (Exception e) {
            UiKit.toast(this, ErrorCore.plain("打不开后台", e));
        }
    }

    /**
     * 「后台设置」: admin entrance (auto-detected, editable), admin
     * account and password (encrypted on this phone; v4.2.3 the
     * password field has a show/hide eye — hidden by default and
     * left empty so saving keeps the saved password, tapping 显示
     * decrypts the saved password into the field as plain text),
     * auto-login switch, and a clear button.
     * afterSave runs after a successful save (may be null).
     */
    private void showAdminSettings(SiteStore.Site site,
                                   Runnable afterSave) {
        if (site == null) {
            UiKit.toast(this, "还没有网站，先上传源码 zip。");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        TextView intro = UiKit.label(this,
                "填一次这个网站的后台账号密码，以后点"
                        + "「进入网站后台」就自动登录。账号密码只"
                        + "加密存在这台手机里，不会发给别人。",
                13.5f, false, UiKit.textMuted(this));
        box.addView(intro);

        box.addView(UiKit.label(this, "后台入口", 14, true,
                UiKit.textPrimary(this)));
        EditText pathInput = new EditText(this);
        UiKit.styleInput(this, pathInput);
        pathInput.setHint("比如 admin/login.php");
        String curPath = adminPathFor(site);
        if (curPath != null) pathInput.setText(curPath);
        pathInput.setSingleLine(true);
        box.addView(pathInput);

        box.addView(UiKit.label(this, "管理员账号", 14, true,
                UiKit.textPrimary(this)));
        EditText userInput = new EditText(this);
        UiKit.styleInput(this, userInput);
        userInput.setHint("后台登录用的账号");
        userInput.setText(SecureStore.get(this,
                SecureStore.adminUserKey(site.id)));
        userInput.setSingleLine(true);
        box.addView(userInput);

        box.addView(UiKit.label(this, "管理员密码", 14, true,
                UiKit.textPrimary(this)));
        EditText passInput = new EditText(this);
        UiKit.styleInput(this, passInput);
        boolean hasPass = !SecureStore.get(this,
                SecureStore.adminPassKey(site.id)).isEmpty();
        passInput.setHint(hasPass
                ? "已保存，留空不改" : "后台登录用的密码");
        // v4.2.3: hidden by default; the eye button beside the
        // field toggles plain text. The field still starts empty
        // when a password is saved, so 保存 with it left empty
        // keeps the saved password (留空不改, unchanged).
        passInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passInput.setSingleLine(true);
        LinearLayout passRow = new LinearLayout(this);
        passRow.setOrientation(LinearLayout.HORIZONTAL);
        passRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams passLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        passLp.topMargin = dp(8);
        passLp.bottomMargin = dp(12);
        passInput.setLayoutParams(passLp);
        passRow.addView(passInput);
        Button passEye = UiKit.smallButton(this, "显示");
        // setText directly: UiKit.clean strips a leading emoji.
        passEye.setText("👁 显示");
        passEye.setContentDescription("显示密码");
        passEye.setMinWidth(dp(84));
        LinearLayout.LayoutParams eyeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        eyeLp.leftMargin = dp(8);
        eyeLp.topMargin = dp(8);
        eyeLp.bottomMargin = dp(12);
        passEye.setLayoutParams(eyeLp);
        passRow.addView(passEye);
        box.addView(passRow);
        boolean[] passShown = {false};
        // True while the field holds the decrypted saved password
        // exactly as filled by 显示; hiding then clears it back to
        // empty so 留空不改 still applies. An edited password is
        // kept (masked) so 保存 stores the edit, encrypted.
        boolean[] passFromSaved = {false};
        passEye.setOnClickListener(v -> {
            android.graphics.Typeface face = passInput.getTypeface();
            if (!passShown[0]) {
                if (passInput.getText().toString().isEmpty()) {
                    String saved = SecureStore.get(this,
                            SecureStore.adminPassKey(site.id));
                    if (!saved.isEmpty()) {
                        passInput.setText(saved);
                        passFromSaved[0] = true;
                    }
                }
                passInput.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType
                                .TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                passShown[0] = true;
                passEye.setText("🙈 隐藏");
                passEye.setContentDescription("隐藏密码");
            } else {
                passInput.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                passShown[0] = false;
                passEye.setText("👁 显示");
                passEye.setContentDescription("显示密码");
                if (passFromSaved[0] && passInput.getText().toString()
                        .equals(SecureStore.get(this,
                                SecureStore.adminPassKey(site.id)))) {
                    passInput.setText("");
                    passInput.setHint("已保存，留空不改");
                    passFromSaved[0] = false;
                }
            }
            if (face != null) passInput.setTypeface(face);
            passInput.setSelection(passInput.getText().length());
        });

        LinearLayout switchRow = new LinearLayout(this);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView switchLabel = UiKit.label(this, "自动登录",
                14, true, UiKit.textPrimary(this));
        switchLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        switchRow.addView(switchLabel);
        Switch autoSwitch = new Switch(this);
        autoSwitch.setChecked(adminAutoEnabled(site));
        switchRow.addView(autoSwitch);
        box.addView(switchRow);
        TextView switchHint = UiKit.label(this,
                "关掉后打开后台要自己填账号密码。",
                12.5f, false, UiKit.textMuted(this));
        switchHint.setPadding(0, dp(4), 0, 0);
        box.addView(switchHint);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("「" + site.name + "」后台设置")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNeutralButton("清除账号密码", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(v -> {
                        String rawPath = pathInput.getText()
                                .toString().trim();
                        String path = rawPath.isEmpty() ? null
                                : AdminCore.normalizeAdminPath(rawPath);
                        if (!rawPath.isEmpty() && path == null) {
                            UiKit.toast(this, "后台入口没看懂，"
                                    + "填网址后面那一段就行，"
                                    + "比如 admin/login.php。");
                            return;
                        }
                        if (path != null) {
                            AppState.prefs(this).edit().putString(
                                    "adminPath_" + site.id, path)
                                    .apply();
                        }
                        String user = userInput.getText()
                                .toString().trim();
                        String pass = passInput.getText().toString();
                        if (!user.isEmpty()) {
                            SecureStore.put(this,
                                    SecureStore.adminUserKey(site.id),
                                    user);
                        }
                        if (!pass.isEmpty()) {
                            SecureStore.put(this,
                                    SecureStore.adminPassKey(site.id),
                                    pass);
                        }
                        AppState.prefs(this).edit()
                                .putBoolean("adminAutoLogin_" + site.id,
                                        autoSwitch.isChecked())
                                .putBoolean("adminSetupSeen_" + site.id,
                                        true)
                                .apply();
                        dialog.dismiss();
                        UiKit.toast(this, hasAdminCreds(site)
                                && autoSwitch.isChecked()
                                ? "已保存，以后点「进入网站后台」"
                                        + "就自动登录。"
                                : "已保存。");
                        if (afterSave != null) afterSave.run();
                    });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                    .setOnClickListener(v -> {
                        SecureStore.remove(this,
                                SecureStore.adminUserKey(site.id));
                        SecureStore.remove(this,
                                SecureStore.adminPassKey(site.id));
                        userInput.setText("");
                        passInput.setText("");
                        passInput.setHint("后台登录用的密码");
                        passShown[0] = false;
                        passFromSaved[0] = false;
                        passInput.setInputType(InputType.TYPE_CLASS_TEXT
                                | InputType
                                        .TYPE_TEXT_VARIATION_PASSWORD);
                        passEye.setText("👁 显示");
                        passEye.setContentDescription("显示密码");
                        UiKit.toast(this, "账号密码已清除，"
                                + "以后打开后台要自己填。");
                    });
        });
        dialog.show();
    }

    /** Home card one-liner: where the current site's data lives.
        Loaded off the main thread, at most every 15 seconds. */
    private void loadEasyDbSummary(SiteStore.Site site) {
        if (easyDbSummaryText == null) return;
        if (site == null) {
            UiKit.setTextIfChanged(easyDbSummaryText,
                    "网站的用户、订单、商品都存在这台手机里。");
            return;
        }
        long now = System.currentTimeMillis();
        if (site.id.equals(easyDbSiteId) && now - easyDbLoadAt < 15_000) {
            return;
        }
        easyDbSiteId = site.id;
        easyDbLoadAt = now;
        final SiteStore.Site target = site;
        new Thread(() -> {
            String text;
            try {
                java.util.List<DbCore.DbFile> dbs =
                        DbCore.preferLiveDatabases(DbCore.discover(
                                store.siteDirOf(target), target.filesDir,
                                target.dataDir));
                if (!dbs.isEmpty()) {
                    DbCore.DbFile d = dbs.get(0);
                    int tables = -1;
                    try {
                        tables = DatabaseManager.listTables(d.file).size();
                    } catch (Exception ignored) { }
                    text = AdminCore.dbSummarySentence(d.name,
                            DbCore.sizeWithWal(d.file), tables);
                } else {
                    String dbName = siteDbName(target);
                    text = dbName != null && !dbName.isEmpty()
                            ? AdminCore.namedDbSummarySentence(dbName, -1)
                            : "这个网站还没有存数据的地方，"
                                    + "打开网站用一用就会有了。";
                }
            } catch (Exception e) {
                text = "网站的用户、订单、商品都存在这台手机里。";
            }
            final String shown = text;
            runOnUiThread(() -> {
                if (alive() && easyDbSummaryText != null
                        && target.id.equals(easyDbSiteId)) {
                    UiKit.setTextIfChanged(easyDbSummaryText, shown);
                }
            });
        }, "easy-db-summary").start();
    }

    private String siteDbName(SiteStore.Site site) {
        try {
            String raw = SecureStore.get(this,
                    SecureStore.siteEnvKey(site.id));
            if (raw == null) return null;
            return DbCore.parseEnv(raw).get("DB_NAME");
        } catch (Exception e) {
            return null;
        }
    }

    private static final class EasyDbState {
        SiteStore.Site site;
        java.util.List<DbCore.DbFile> dbs = new java.util.ArrayList<>();
        int dbIndex;
        String namedDb;
        java.util.List<String[]> namedTables = new java.util.ArrayList<>();
    }

    private void showEasyDatabase(SiteStore.Site site) {
        if (site == null) {
            UiKit.toast(this, "还没有网站，先上传源码 zip。");
            return;
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(12), dp(20), dp(12));
        content.addView(UiKit.label(this, "正在找这个网站的数据…",
                14, false, UiKit.textMuted(this)));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        new AlertDialog.Builder(this)
                .setTitle("「" + site.name + "」的数据库")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
        final EasyDbState state = new EasyDbState();
        state.site = site;
        new Thread(() -> {
            String error = null;
            try {
                state.dbs = DbCore.preferLiveDatabases(DbCore.discover(
                        store.siteDirOf(site), site.filesDir, site.dataDir));
                if (state.dbs.isEmpty()) {
                    state.namedDb = siteDbName(site);
                    if (state.namedDb != null && !state.namedDb.isEmpty()) {
                        if (!V2Manager.mariaRunning()) {
                            String err = V2Manager.startMaria(this);
                            if (err != null) error = err;
                        }
                        if (error == null) {
                            String out = V2Manager.mariaQuery(this,
                                    "SELECT TABLE_NAME, TABLE_ROWS FROM "
                                            + "information_schema.TABLES WHERE "
                                            + "TABLE_SCHEMA = '"
                                            + state.namedDb.replace("'", "''")
                                            + "' ORDER BY TABLE_NAME");
                            for (String line : out.split("\\r?\\n")) {
                                String[] parts = line.split("\\t", -1);
                                if (parts.length >= 1
                                        && !parts[0].trim().isEmpty()) {
                                    state.namedTables.add(new String[]{
                                            parts[0].trim(),
                                            parts.length > 1
                                                    ? parts[1].trim() : ""});
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                error = ErrorCore.plain("读取失败", e);
            }
            final String shownError = error;
            runOnUiThread(() -> {
                if (alive()) {
                    renderEasyDbTables(content, state, shownError);
                }
            });
        }, "easy-db-load").start();
    }

    private void renderEasyDbTables(LinearLayout content,
                                    EasyDbState state, String error) {
        content.removeAllViews();
        if (error != null && !error.isEmpty()) {
            content.addView(UiKit.label(this,
                    "没能打开数据库：" + error, 14, false,
                    UiKit.textPrimary(this)));
            return;
        }
        if (!state.dbs.isEmpty()) {
            DbCore.DbFile d = state.dbs.get(state.dbIndex);
            final int[] tableCount = {-1};
            content.addView(UiKit.label(this, "正在读取…", 14, false,
                    UiKit.textMuted(this)));
            new Thread(() -> {
                java.util.List<DatabaseManager.TableInfo> tables;
                try {
                    tables = DatabaseManager.listTables(d.file);
                    tableCount[0] = tables.size();
                } catch (Exception e) {
                    tables = null;
                }
                final java.util.List<DatabaseManager.TableInfo> shown =
                        tables;
                runOnUiThread(() -> {
                    if (!alive()) return;
                    content.removeAllViews();
                    content.addView(UiKit.label(this,
                            AdminCore.dbSummarySentence(d.name,
                                    DbCore.sizeWithWal(d.file), tableCount[0])
                                    + "点表名看里面的内容，"
                                    + "这里只能看、不能改。",
                            14, false, UiKit.textMuted(this)));
                    addEasyDbBackupButtons(content, state);
                    if (state.dbs.size() > 1) {
                        for (int i = 0; i < state.dbs.size(); i++) {
                            final int idx = i;
                            Button pick = UiKit.smallButton(this,
                                    (i == state.dbIndex ? "正在看 · " : "")
                                            + state.dbs.get(i).name);
                            pick.setOnClickListener(v -> {
                                state.dbIndex = idx;
                                renderEasyDbTables(content, state, null);
                            });
                            content.addView(pick);
                        }
                    }
                    if (shown == null) {
                        content.addView(UiKit.label(this,
                                "这个数据库读不出来，可能文件坏了。",
                                14, false, UiKit.textPrimary(this)));
                        return;
                    }
                    if (shown.isEmpty()) {
                        content.addView(UiKit.label(this,
                                "里面还没有表。打开网站用一用，"
                                        + "注册、加商品之后这里就有内容了。",
                                14, false, UiKit.textPrimary(this)));
                        return;
                    }
                    for (DatabaseManager.TableInfo t : shown) {
                        Button b = UiKit.smallButton(this,
                                AdminCore.friendlyTableLabel(t.name)
                                        + " · " + t.rowCount + " 条");
                        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                        b.setOnClickListener(v ->
                                showEasyDbRows(content, state, t.name));
                        content.addView(b);
                    }
                });
            }, "easy-db-tables").start();
            return;
        }
        if (state.namedDb != null && !state.namedDb.isEmpty()) {
            content.addView(UiKit.label(this,
                    AdminCore.namedDbSummarySentence(state.namedDb,
                            state.namedTables.size())
                            + "点表名看里面的内容，这里只能看、不能改。",
                    14, false, UiKit.textMuted(this)));
            addEasyDbBackupButtons(content, state);
            if (state.namedTables.isEmpty()) {
                content.addView(UiKit.label(this,
                        "里面还没有表。打开网站用一用，"
                                + "注册、加商品之后这里就有内容了。",
                        14, false, UiKit.textPrimary(this)));
                return;
            }
            for (String[] t : state.namedTables) {
                String count = t[1].isEmpty() || "NULL".equals(t[1])
                        ? "" : " · 约 " + t[1] + " 条";
                Button b = UiKit.smallButton(this,
                        AdminCore.friendlyTableLabel(t[0]) + count);
                b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                final String table = t[0];
                b.setOnClickListener(v ->
                        showEasyDbRows(content, state, table));
                content.addView(b);
            }
            return;
        }
        content.addView(UiKit.label(this,
                "这个网站还没有存数据的地方。打开网站用一用，"
                        + "注册、加商品之后，再回来这里就能看到。",
                14, false, UiKit.textPrimary(this)));
        addEasyDbBackupButtons(content, state);
    }

    private void addEasyDbBackupButtons(LinearLayout content,
                                        EasyDbState state) {
        LinearLayout row = UiKit.row(this);
        Button exportBtn = UiKit.smallButton(this, "导出数据");
        exportBtn.setOnClickListener(v ->
                showDatabaseBackupDialog(state.site));
        Button importBtn = UiKit.smallButton(this, "导入数据");
        importBtn.setOnClickListener(v ->
                showDatabaseBackupDialog(state.site));
        row.addView(exportBtn);
        row.addView(importBtn);
        content.addView(row);
    }

    private void showEasyDbRows(LinearLayout content, EasyDbState state,
                                String table) {
        content.removeAllViews();
        content.addView(UiKit.label(this, "正在读取「"
                + AdminCore.friendlyTableLabel(table) + "」…",
                14, false, UiKit.textMuted(this)));
        new Thread(() -> {
            java.util.List<String> cols = new java.util.ArrayList<>();
            java.util.List<java.util.List<String>> rows =
                    new java.util.ArrayList<>();
            String note = "";
            try {
                if (!state.dbs.isEmpty()) {
                    DatabaseManager.Page page = DatabaseManager.browse(
                            state.dbs.get(state.dbIndex).file, table,
                            "", 20, 0);
                    for (int i = 1; i < page.columns.size(); i++) {
                        cols.add(page.columns.get(i));
                    }
                    for (java.util.List<String> r : page.rows) {
                        java.util.List<String> row =
                                new java.util.ArrayList<>();
                        for (int i = 1; i < r.size(); i++) row.add(r.get(i));
                        rows.add(row);
                    }
                    note = "一共 " + page.totalRows + " 条"
                            + (page.totalRows > rows.size()
                                    ? "，这里先看前 " + rows.size()
                                            + " 条，更多在「网站」页下面的数据库里看。"
                                    : "。");
                } else {
                    String db = state.namedDb.replace("'", "''");
                    String tb = table.replace("'", "''");
                    String colOut = V2Manager.mariaQuery(this,
                            "SELECT COLUMN_NAME FROM "
                                    + "information_schema.COLUMNS WHERE "
                                    + "TABLE_SCHEMA = '" + db
                                    + "' AND TABLE_NAME = '" + tb
                                    + "' ORDER BY ORDINAL_POSITION");
                    for (String line : colOut.split("\\r?\\n")) {
                        if (!line.trim().isEmpty()) cols.add(line.trim());
                    }
                    String quoted = "`" + table.replace("`", "``") + "`";
                    String out = V2Manager.mariaQuery(this,
                            "SELECT * FROM " + quoted + " LIMIT 20",
                            state.namedDb);
                    if (!out.trim().isEmpty()) {
                        for (String line : out.split("\\r?\\n", -1)) {
                            if (line.isEmpty() && rows.isEmpty()) continue;
                            rows.add(java.util.Arrays.asList(
                                    line.split("\\t", -1)));
                        }
                    }
                    note = "这里先看前 " + rows.size()
                            + " 条，更多在「网站」页下面的数据库里看。";
                }
            } catch (Exception e) {
                note = ErrorCore.plain("没读出来", e);
            }
            final String shownNote = note;
            runOnUiThread(() -> {
                if (!alive()) return;
                content.removeAllViews();
                Button back = UiKit.smallButton(this, "← 回到表列表");
                back.setOnClickListener(v ->
                        renderEasyDbTables(content, state, null));
                content.addView(back);
                TextView title = UiKit.label(this,
                        AdminCore.friendlyTableLabel(table), 16, true,
                        UiKit.textPrimary(this));
                title.setPadding(0, dp(10), 0, 0);
                content.addView(title);
                content.addView(UiKit.label(this, shownNote, 13, false,
                        UiKit.textMuted(this)));
                if (rows.isEmpty()) {
                    content.addView(UiKit.label(this,
                            "这张表还是空的。", 14, false,
                            UiKit.textPrimary(this)));
                    return;
                }
                int n = 0;
                for (java.util.List<String> row : rows) {
                    n++;
                    StringBuilder sb = new StringBuilder("第 ")
                            .append(n).append(" 条\n");
                    for (int i = 0; i < row.size(); i++) {
                        String col = i < cols.size() ? cols.get(i) : "";
                        String val = row.get(i);
                        if (val == null || val.isEmpty()
                                || "NULL".equals(val)) {
                            val = "（空）";
                        } else if (val.length() > 80) {
                            val = val.substring(0, 80) + "…";
                        }
                        if (!col.isEmpty()) sb.append(col).append("：");
                        sb.append(val).append("\n");
                    }
                    TextView tv = UiKit.label(this, sb.toString().trim(),
                            13.5f, false, UiKit.textPrimary(this));
                    tv.setTextIsSelectable(true);
                    tv.setPadding(dp(12), dp(10), dp(12), dp(10));
                    tv.setBackground(UiKit.glass(this, 14));
                    LinearLayout.LayoutParams lp =
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = dp(10);
                    tv.setLayoutParams(lp);
                    content.addView(tv);
                }
            });
        }, "easy-db-rows").start();
    }

    /**
     * v6.4.0 安全中心: system biometric + lock-screen credential.
     * No VEYR password for new setups; a legacy password lock from
     * older versions stays only as a fallback until removed.
     */
    private void buildAccountCard(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "安全中心");
        accountCardText = UiKit.label(this, "", 15, true,
                UiKit.textPrimary(this));
        accountCardText.setPadding(0, dp(10), 0, 0);
        card.addView(accountCardText);
        TextView note = UiKit.label(this,
                "应用锁用手机自己的指纹、人脸或锁屏密码验证，"
                        + "不用另设 VEYR 密码。VEYR 不保存指纹、"
                        + "人脸或锁屏密码。锁住时网站照常运行。",
                13, false, UiKit.textMuted(this));
        note.setPadding(0, dp(8), 0, 0);
        note.setLineSpacing(0, 1.4f);
        card.addView(note);
        fingerprintCardText = UiKit.label(this, "", 13.5f, false,
                UiKit.textMuted(this));
        fingerprintCardText.setPadding(0, dp(10), 0, 0);
        fingerprintCardText.setLineSpacing(0, 1.5f);
        card.addView(fingerprintCardText);

        LinearLayout row = UiKit.row(this);
        Button toggleBtn = UiKit.smallButton(this, "启用应用锁");
        toggleBtn.setId(0x7f0a2901);
        toggleBtn.setOnClickListener(v -> toggleSystemLock());
        row.addView(toggleBtn);
        Button lockNowBtn = UiKit.smallButton(this, "立即锁定");
        lockNowBtn.setOnClickListener(v -> {
            if (AccountManager.anyLockEnabled(this)) {
                AccountManager.lockNow(this);
                showTab(EasyCore.TAB_HOME);
                showAccountGate();
            } else {
                UiKit.toast(this, "应用锁是关着的，先启用才能锁定。");
            }
        });
        row.addView(lockNowBtn);
        card.addView(row);

        LinearLayout row2 = UiKit.row(this);
        Button bioBtn = UiKit.smallButton(this, "指纹/人脸：开");
        bioBtn.setId(0x7f0a2910);
        bioBtn.setOnClickListener(v -> toggleSecurityMethod(true));
        row2.addView(bioBtn);
        Button credBtn = UiKit.smallButton(this, "锁屏密码：开");
        credBtn.setId(0x7f0a2911);
        credBtn.setOnClickListener(v -> toggleSecurityMethod(false));
        row2.addView(credBtn);
        card.addView(row2);

        LinearLayout row3 = UiKit.row(this);
        Button everyBtn = UiKit.smallButton(this, "每次打开验证：开");
        everyBtn.setId(0x7f0a2912);
        everyBtn.setOnClickListener(v -> {
            AccountManager.setLockEveryOpen(this,
                    !AccountManager.lockEveryOpen(this));
            refreshAccountCard();
        });
        row3.addView(everyBtn);
        Button bgBtn = UiKit.smallButton(this, "后台返回验证：开");
        bgBtn.setId(0x7f0a2913);
        bgBtn.setOnClickListener(v -> {
            AccountManager.setLockOnBackground(this,
                    !AccountManager.lockOnBackground(this));
            refreshAccountCard();
        });
        row3.addView(bgBtn);
        card.addView(row3);

        LinearLayout row4 = UiKit.row(this);
        Button autoBtn = UiKit.smallButton(this, "自动锁定：1 分钟");
        autoBtn.setId(0x7f0a2914);
        autoBtn.setOnClickListener(v -> {
            int next = com.phoneserver.app.core.SecurityCore
                    .nextAutoLockMinutes(
                            AccountManager.autoLockMinutes(this));
            AccountManager.setAutoLockMinutes(this, next);
            refreshAccountCard();
            UiKit.toast(this, "自动锁定：" + com.phoneserver.app.core
                    .SecurityCore.autoLockLabel(next));
        });
        row4.addView(autoBtn);
        Button settingsBtn = UiKit.smallButton(this, "去手机设置");
        settingsBtn.setOnClickListener(v -> {
            if (!BiometricLock.openBiometricEnroll(this)) {
                UiKit.toast(this,
                        "打不开系统设置，请手动打开「设置 → 安全」。");
            }
        });
        row4.addView(settingsBtn);
        card.addView(row4);

        if (AccountManager.hasAccount(this)) {
            TextView legacy = UiKit.label(this,
                    "旧版应用锁密码还在，可作兜底；"
                            + "启用系统验证后会自动停用旧密码锁。",
                    12.5f, false, UiKit.textMuted(this));
            legacy.setPadding(0, dp(12), 0, 0);
            legacy.setLineSpacing(0, 1.4f);
            card.addView(legacy);
            LinearLayout legacyRow = UiKit.row(this);
            Button changeBtn = UiKit.smallButton(this, "修改旧密码");
            changeBtn.setOnClickListener(v ->
                    AccountUi.showChangePasswordDialog(this));
            legacyRow.addView(changeBtn);
            Button deleteBtn = UiKit.smallButton(this, "删除旧账号");
            deleteBtn.setOnClickListener(v ->
                    AccountUi.showVerifyDialog(this, "删除旧账号？",
                            "只删旧版应用锁账号和密码，"
                                    + "网站数据不受影响。",
                            () -> {
                                AccountManager.deleteAccount(this);
                                refreshAccountCard();
                                UiKit.toast(this, "旧账号已删除。");
                            }));
            legacyRow.addView(deleteBtn);
            card.addView(legacyRow);
        }
        try {
            refreshAccountCard();
        } catch (Throwable ignored) { }
    }

    private void refreshAccountCard() {
        if (accountCardText == null) return;
        boolean systemOn = AccountManager.systemLockEnabled(this);
        boolean legacyOn = AccountManager.appLockEnabled(this);
        UiKit.setTextIfChanged(accountCardText,
                systemOn ? "应用锁：已开启（系统验证）"
                        : legacyOn ? "应用锁：已开启（旧版密码）"
                        : "应用锁：已关闭");
        int cap = BiometricLock.capability(this);
        boolean hasFingerprint =
                BiometricLock.hasFingerprintHardware(this);
        boolean hasFace = BiometricLock.hasFaceHardware(this);
        if (fingerprintCardText != null) {
            UiKit.setTextIfChanged(fingerprintCardText,
                    com.phoneserver.app.core.SecurityCore
                            .fingerprintLine(hasFingerprint, hasFace, cap)
                            + "\n" + com.phoneserver.app.core.SecurityCore
                            .faceLine(hasFace, hasFingerprint, cap)
                            + "\n" + com.phoneserver.app.core.SecurityCore
                            .deviceCredentialLine(
                                    BiometricLock.isDeviceSecure(this)));
        }
        setCardButton(0x7f0a2901,
                systemOn ? "关闭应用锁" : "启用应用锁");
        setCardButton(0x7f0a2910, "指纹/人脸："
                + (AccountManager.biometricEnabled(this) ? "开" : "关"));
        setCardButton(0x7f0a2911, "锁屏密码："
                + (AccountManager.deviceCredentialEnabled(this)
                        ? "开" : "关"));
        setCardButton(0x7f0a2912, "每次打开验证："
                + (AccountManager.lockEveryOpen(this) ? "开" : "关"));
        setCardButton(0x7f0a2913, "后台返回验证："
                + (AccountManager.lockOnBackground(this) ? "开" : "关"));
        setCardButton(0x7f0a2914, "自动锁定："
                + com.phoneserver.app.core.SecurityCore.autoLockLabel(
                        AccountManager.autoLockMinutes(this)));
    }

    private void setCardButton(int id, String text) {
        View v = findViewById(id);
        if (v instanceof Button) {
            UiKit.setTextIfChanged((Button) v, text);
        }
    }

    /** Verify with the system first, then run the change. */
    private void verifySystemThen(Runnable action) {
        BiometricLock.promptSystem(this, "验证身份",
                "验证后修改安全设置",
                AccountManager.biometricEnabled(this),
                AccountManager.deviceCredentialEnabled(this),
                new BiometricLock.Callback() {
                    @Override public void onSuccess() { action.run(); }
                    @Override public void onError(int code) {
                        UiKit.toast(MainActivity.this,
                                com.phoneserver.app.core.SecurityCore
                                        .systemErrorText(code));
                    }
                    @Override public void onFailed() {
                        UiKit.toast(MainActivity.this,
                                "没认出来，再试一次。");
                    }
                });
    }

    private void toggleSystemLock() {
        if (AccountManager.systemLockEnabled(this)) {
            verifySystemThen(() -> {
                AccountManager.setSystemLockEnabled(this, false);
                refreshAccountCard();
                UiKit.toast(this, "应用锁已关闭。");
            });
            return;
        }
        if (!BiometricLock.isDeviceSecure(this)) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("先设置手机锁屏密码")
                    .setMessage("这台手机还没设置 PIN、图案或密码，"
                            + "没有可验证的锁屏。先去手机设置里"
                            + "设置锁屏密码，再回来启用应用锁。")
                    .setPositiveButton("去手机设置", (d, w) -> {
                        if (!BiometricLock.openSecuritySettings(this)) {
                            UiKit.toast(this, "请手动打开"
                                    + "「设置 → 安全」设置锁屏密码。");
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        int cap = BiometricLock.capability(this);
        boolean bio = cap == com.phoneserver.app.core
                .FingerprintCore.CAP_OK;
        if (!com.phoneserver.app.core.SecurityCore
                .canEnableSystemLock(true, bio, cap, true)) {
            UiKit.toast(this, "现在没有可用的验证方式。");
            return;
        }
        BiometricLock.promptSystem(this, "启用应用锁",
                "验证一次确认是你本人，之后打开 VEYR 要验证",
                bio, true, new BiometricLock.Callback() {
                    @Override public void onSuccess() {
                        AccountManager.setBiometricEnabled(
                                MainActivity.this, bio);
                        AccountManager.setDeviceCredentialEnabled(
                                MainActivity.this, true);
                        AccountManager.setSystemLockEnabled(
                                MainActivity.this, true);
                        // Migrate off the legacy VEYR password lock.
                        if (AccountManager.appLockEnabled(
                                MainActivity.this)) {
                            AccountManager.setAppLockEnabled(
                                    MainActivity.this, false);
                            AccountManager.setFingerprintEnabled(
                                    MainActivity.this, false);
                        }
                        refreshAccountCard();
                        UiKit.toast(MainActivity.this,
                                "应用锁已开启，下次打开用指纹、"
                                        + "人脸或锁屏密码验证。");
                    }
                    @Override public void onError(int code) {
                        UiKit.toast(MainActivity.this,
                                com.phoneserver.app.core.SecurityCore
                                        .systemErrorText(code));
                    }
                    @Override public void onFailed() {
                        UiKit.toast(MainActivity.this,
                                "没认出来，再试一次。");
                    }
                });
    }

    private void toggleSecurityMethod(boolean biometric) {
        boolean bioAfter = biometric
                ? !AccountManager.biometricEnabled(this)
                : AccountManager.biometricEnabled(this);
        boolean credAfter = biometric
                ? AccountManager.deviceCredentialEnabled(this)
                : !AccountManager.deviceCredentialEnabled(this);
        if (!com.phoneserver.app.core.SecurityCore
                .methodChangeAllowed(
                        AccountManager.systemLockEnabled(this),
                        bioAfter, credAfter)) {
            UiKit.toast(this,
                    "至少保留一种验证方式，不然会进不去。");
            return;
        }
        if (biometric && bioAfter
                && BiometricLock.capability(this)
                        != com.phoneserver.app.core
                                .FingerprintCore.CAP_OK) {
            UiKit.toast(this, "指纹/人脸现在不可用："
                    + com.phoneserver.app.core.FingerprintCore
                            .capabilityText(
                                    BiometricLock.capability(this))
                    + "。去手机设置录入后再开。");
            return;
        }
        Runnable apply = () -> {
            AccountManager.setBiometricEnabled(this, bioAfter);
            AccountManager.setDeviceCredentialEnabled(this, credAfter);
            refreshAccountCard();
        };
        if (AccountManager.systemLockEnabled(this)) {
            verifySystemThen(apply);
        } else {
            apply.run();
        }
    }

    /**
     * v4.2.2 换手机搬家重做: one-sentence status, big pack/import
     * buttons, long explanation folded behind 说明.
     */
    private void buildPhoneMoveCard(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "换手机搬家");
        // v6.5.2: the site count query sits before every button;
        // if it threw, the card had no buttons （打不开）, the
        // update card after it never built, and retrying stacked
        // duplicate cards. Query failure now only changes the
        // status line; buttons always build.
        String status;
        try {
            java.util.List<SiteStore.Site> movable =
                    PhoneMoveManager.sites(store);
            long est = PhoneMoveManager.estimatedBytes(store);
            status = movable.isEmpty()
                    ? "还没有自己的网站，有网站后这里能一键打包搬走。"
                    : "现在有 " + movable.size() + " 个网站，约 "
                            + HttpServerCore.humanSize(est)
                            + "，打包发到新手机导入就能全部恢复。";
        } catch (Throwable e) {
            try {
                AppState.appendLog(this,
                        "换手机搬家网站查询出错（已拦下）：" + e);
            } catch (Throwable ignored) { }
            status = "网站数量暂时没检测到（已记运行记录），"
                    + "下面按钮照常能用。";
        }
        TextView note = UiKit.label(this, status, 14.5f, true,
                UiKit.textPrimary(this));
        note.setPadding(0, dp(10), 0, 0);
        note.setLineSpacing(0, 1.4f);
        card.addView(note);
        UiKit.riskHelp(this, card, "move-pack",
                "搬家包里有全部数据，像保管密码一样保管它。",
                com.phoneserver.app.core.PhoneMoveCore.intro()
                        + "包里有全部网站文件、数据库、"
                        + "全部设置，还有固定网址配置和 Cloudflare "
                        + "令牌、后台自动登录、数据库"
                        + "连接等全部密码密钥，新手机导入后不用"
                        + "重新填，固定网址自动同步"
                        + "自动恢复。设了搬家密码，密钥就随整包"
                        + "加密（AES-GCM），导入输密码解密；"
                        + "不设密码密钥是明文，打包前会明确警告"
                        + "并要你确认。包还带校验和，损坏的包"
                        + "导入时会被拒绝、不会恢复一半。大小不卡"
                        + "小上限：只要新手机剩余空间够，整站加"
                        + "数据都能搬，打包和导入都有真实进度、"
                        + "能取消。只有通知使用权、电池优化、"
                        + "自启动这些系统开关要在新手机重新打开。");
        // v4.2.5 扫码搬家 first: same Wi-Fi direct transfer, no
        // file picking (the route that kept failing the user).
        Button scanSendBtn = UiKit.bigButton(this,
                "扫码搬家：我是旧手机，生成二维码", 0);
        scanSendBtn.setOnClickListener(v -> startLanMoveSend());
        card.addView(scanSendBtn);
        Button scanRecvBtn = UiKit.secondaryBigButton(this,
                "扫码搬家：我是新手机，扫码接收");
        scanRecvBtn.setOnClickListener(v -> startLanMoveScan());
        card.addView(scanRecvBtn);
        Button exportBtn = UiKit.secondaryBigButton(this,
                "打包发到新手机（搬家包文件）");
        exportBtn.setOnClickListener(v -> showPhoneMoveExportDialog());
        card.addView(exportBtn);
        Button importBtn = UiKit.secondaryBigButton(this,
                "从旧手机导入（选搬家包文件）");
        importBtn.setOnClickListener(v -> pickFile(REQ_PHONE_MOVE_IMPORT, "*/*"));
        card.addView(importBtn);
        // v2.10.6: 分享这个软件本身到另一台手机（扫码/蓝牙/微信），
        // 和搬家包是两回事：这个只发软件，搬家包发网站和数据。
        LinearLayout shareRow = UiKit.row(this);
        Button shareAppBtn = UiKit.smallButton(this,
                "分享这个软件到另一台手机");
        shareAppBtn.setOnClickListener(v -> showShareAppDialog());
        shareRow.addView(shareAppBtn);
        card.addView(shareRow);
    }

    // ---- v2.10.6 分享这个软件 ----

    private String appVersionName() {
        try {
            return getPackageManager().getPackageInfo(
                    getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private File installedApkFile() {
        try {
            String src = getApplicationInfo().sourceDir;
            return src == null ? null : new File(src);
        } catch (Exception e) {
            return null;
        }
    }

    private LinearLayout shareDialogBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        return box;
    }

    private void addShareNote(LinearLayout box, String text) {
        TextView note = UiKit.label(this, text, 13.5f, false,
                UiKit.textMuted(this));
        note.setLineSpacing(0, 1.45f);
        note.setPadding(0, dp(8), 0, 0);
        box.addView(note);
    }

    private Button addShareOption(LinearLayout box, String title,
                                  String sub, Runnable action) {
        Button btn = UiKit.smallButton(this, title);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(v -> action.run());
        box.addView(btn);
        if (sub != null && !sub.isEmpty()) {
            TextView s = UiKit.label(this, sub, 12.5f, false,
                    UiKit.textMuted(this));
            s.setPadding(dp(4), dp(2), 0, 0);
            box.addView(s);
        }
        return btn;
    }

    /** 分享这个软件: three routes, tap opens that route directly. */
    private void showShareAppDialog() {
        if (!alive()) return;
        LinearLayout box = shareDialogBox();
        File apk = installedApkFile();
        String size = apk != null && apk.isFile()
                ? com.phoneserver.app.core.AppShareCore
                        .humanSize(apk.length())
                : "约 135 MB";
        addShareNote(box, "把「VEYR Server」软件本身发到另一台手机安装"
                + "（安装包 " + size + "）。对方装好后，再用上面的"
                + "搬家包把网站和数据搬过去。选一种方式：");
        AlertDialog[] holder = new AlertDialog[1];
        addShareOption(box, "扫码下载（同一 Wi-Fi，最快）",
                "两台手机连同一个 Wi-Fi，对方扫码用浏览器下载，"
                        + "不用流量、不用开 VPN。",
                () -> {
                    holder[0].dismiss();
                    showShareAppLanDialog();
                });
        addShareOption(box, "扫码下载（有网就行）",
                "不在同一个 Wi-Fi 也能下，对方扫码用浏览器下载"
                        + "最新版，不用开 VPN，要用对方的流量或 Wi-Fi。",
                () -> {
                    holder[0].dismiss();
                    showShareAppOnlineDialog();
                });
        addShareOption(box, "蓝牙 / 微信发送安装包",
                "把安装包文件发过去。包比较大，蓝牙会比较慢，"
                        + "微信可能限制大文件，能扫码就优先扫码。",
                () -> {
                    holder[0].dismiss();
                    shareAppApkFile();
                });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        holder[0] = new AlertDialog.Builder(this)
                .setTitle("分享这个软件")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();
        holder[0].show();
    }

    /** Route 1: same-Wi-Fi QR, temporary one-file LAN server. */
    private void showShareAppLanDialog() {
        if (!alive()) return;
        NetCore.LanPick pick = AppState.lanPick();
        if (pick == null || pick.vpnOnly) {
            new AlertDialog.Builder(this)
                    .setTitle("先连上 Wi-Fi")
                    .setMessage("这台手机现在没连 Wi-Fi（或者只有"
                            + " VPN 地址），另一台手机扫码也打不开。\n\n"
                            + "把两台手机连到同一个 Wi-Fi 再试；"
                            + "没有 Wi-Fi 就用「扫码下载（有网就行）」，"
                            + "对方有网就能下。")
                    .setPositiveButton("用有网扫码", (d, w) ->
                            showShareAppOnlineDialog())
                    .setNegativeButton("知道了", null)
                    .show();
            return;
        }
        File apk = installedApkFile();
        if (apk == null || !apk.isFile()) {
            UiKit.toast(this, "没找到本机安装包，改用「扫码下载"
                    + "（有网就行）」吧。");
            showShareAppOnlineDialog();
            return;
        }
        final com.phoneserver.app.core.AppShareCore.ShareServer server =
                new com.phoneserver.app.core.AppShareCore.ShareServer(
                        apk, appVersionName(), pick.ip,
                        com.phoneserver.app.core.AppShareCore.LAN_TTL_MS);
        try {
            server.start();
        } catch (Exception e) {
            UiKit.toast(this, "临时下载没开起来，改用「扫码下载"
                    + "（有网就行）」吧。");
            showShareAppOnlineDialog();
            return;
        }
        LinearLayout box = shareDialogBox();
        addShareNote(box, "让另一台手机连同一个 Wi-Fi，用相机或浏览器"
                + "扫下面的码，打开页面点「下载安装包」，下完点文件"
                + "安装。提示不允许安装时，按页面里的说明允许浏览器"
                + "安装就行。");
        android.widget.ImageView qr = UiKit.qrImage(
                this, server.url(pick.ip), 220);
        if (qr != null) box.addView(qr);
        addShareNote(box, "二维码 10 分钟内有效；关掉这个窗口下载就"
                + "停了。只提供这个软件的安装包，不会把你的网站和"
                + "数据发出去。");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("扫码下载（同一 Wi-Fi）")
                .setView(scroll)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setOnDismissListener(d -> server.close());
        dialog.show();
    }

    /** Route 2: online QR to the latest release mirror route. */
    private void showShareAppOnlineDialog() {
        if (!alive()) return;
        LinearLayout box = shareDialogBox();
        addShareNote(box, "让另一台手机用相机或浏览器扫下面的码，"
                + "直接下载最新版安装包，不用连同一个 Wi-Fi，"
                + "也不用开 VPN。下完点文件安装；提示不允许安装时，"
                + "允许浏览器安装再回来装。");
        android.widget.ImageView qr = UiKit.qrImage(this,
                com.phoneserver.app.core.AppShareCore
                        .onlineDownloadUrl(), 220);
        if (qr != null) box.addView(qr);
        addShareNote(box, "安装包约 135 MB，对方最好连 Wi-Fi 下，"
                + "用流量会比较费。装好后软件里能正常检查更新。");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("扫码下载（有网就行）")
                .setView(scroll)
                .setNegativeButton("关闭", null)
                .show();
    }

    /** Route 3: copy installed APK and system-share it. */
    private void shareAppApkFile() {
        File src = installedApkFile();
        if (src == null || !src.isFile()) {
            UiKit.toast(this, "没找到本机安装包，改用扫码下载吧。");
            return;
        }
        String version = appVersionName();
        AlertDialog progress = loadingDialog(
                "正在准备安装包，请稍等…", 180_000);
        new Thread(() -> {
            try {
                File out = new File(BackupFileProvider.shareDir(this),
                        com.phoneserver.app.core.AppShareCore
                                .apkFileName(version));
                if (!out.isFile() || out.length() != src.length()) {
                    File tmp = new File(out.getParentFile(),
                            out.getName() + ".part");
                    try (InputStream in = new java.io
                                    .BufferedInputStream(
                                    new java.io.FileInputStream(src));
                         OutputStream os = new java.io
                                    .BufferedOutputStream(
                                    new FileOutputStream(tmp))) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            os.write(buf, 0, n);
                        }
                    }
                    if (!tmp.renameTo(out)) {
                        tmp.delete();
                        throw new java.io.IOException("copy failed");
                    }
                }
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    ShareKit.shareFile(this, out,
                            "application/vnd.android.package-archive",
                            "发送 VEYR Server 安装包");
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    UiKit.toast(this, "安装包没准备好，改用扫码"
                            + "下载吧（同一 Wi-Fi 扫码最快）。");
                });
            }
        }, "share-app-apk").start();
    }

    /**
     * v4.2.2 real progress dialog for phone-move pack/import: stage +
     * percent + bytes done/total from actual streaming work, with
     * a working cancel button. Never a fake spinner for big files.
     */
    private final class PhoneMoveProgress implements
            com.phoneserver.app.core.BackupCore.Progress {
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        private final AlertDialog dialog;
        private final ProgressBar bar;
        private final TextView label;
        private volatile long lastUiMs;
        private volatile int lastPct = -2;

        PhoneMoveProgress(String title) {
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(24), dp(18), dp(24), dp(8));
            label = UiKit.label(MainActivity.this, "正在准备…",
                    14.5f, false, UiKit.textPrimary(MainActivity.this));
            label.setLineSpacing(0, 1.4f);
            box.addView(label);
            bar = new ProgressBar(MainActivity.this, null,
                    android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setIndeterminate(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
            lp.topMargin = dp(14);
            bar.setLayoutParams(lp);
            box.addView(bar);
            dialog = new AlertDialog.Builder(MainActivity.this)
                    .setTitle(title)
                    .setView(box)
                    .setCancelable(false)
                    .setNegativeButton("取消", (d, w) -> {
                        cancelled.set(true);
                        label.setText("正在取消…");
                    })
                    .create();
            dialog.show();
        }

        @Override
        public boolean isCancelled() { return cancelled.get(); }

        @Override
        public void onProgress(String stage, long done, long total) {
            int pct = com.phoneserver.app.core.BackupCore
                    .progressPercent(done, total);
            long now = System.currentTimeMillis();
            if (pct == lastPct && now - lastUiMs < 300) return;
            lastPct = pct;
            lastUiMs = now;
            runOnUiThread(() -> {
                if (!alive() || !dialog.isShowing()) return;
                if (pct >= 0) {
                    bar.setIndeterminate(false);
                    bar.setProgress(pct);
                    label.setText(stage + " " + pct + "%（"
                            + HttpServerCore.humanSize(done) + " / "
                            + HttpServerCore.humanSize(total) + "）");
                } else {
                    bar.setIndeterminate(true);
                    label.setText(stage + "（已处理 "
                            + HttpServerCore.humanSize(done) + "）");
                }
            });
        }

        void dismiss() {
            runOnUiThread(() -> dismissQuietly(dialog));
        }
    }

    /** Picked-file size for progress/space checks, 0 when unknown. */
    private long uriSize(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(
                uri, new String[]{
                        android.provider.OpenableColumns.SIZE},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(
                        android.provider.OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) { }
        return 0;
    }

    private void showPhoneMoveExportDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView note = UiKit.label(this,
                "把全部网站、数据库、固定网址和令牌、"
                        + "密钥、后台自动登录和全部设置打成一个"
                        + "搬家包，新手机导入后不用重新填。强烈建议"
                        + "设搬家密码：密钥会随整包加密，导入时输"
                        + "同样的密码解密，记牢它。不设密码的话"
                        + "密钥是明文，会先警告并要你确认。包里有"
                        + "全部数据和密钥，不要发给不相干的人。",
                13.5f, false, UiKit.textMuted(this));
        note.setLineSpacing(0, 1.4f);
        box.addView(note);
        EditText pwEt = new EditText(this);
        pwEt.setHint("搬家密码（可不填，至少 6 位）");
        pwEt.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(this, pwEt);
        UiKit.styleInput(this, pwEt);
        box.addView(pwEt);
        EditText confirmEt = new EditText(this);
        confirmEt.setHint("再填一次搬家密码");
        confirmEt.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(this, confirmEt);
        UiKit.styleInput(this, confirmEt);
        box.addView(confirmEt);
        AlertDialog[] holder = new AlertDialog[1];
        java.util.function.Supplier<String> readPassword = () -> {
            String pw = pwEt.getText().toString();
            if (!pw.isEmpty() && pw.length() < 6) {
                UiKit.toast(this, "搬家密码至少 6 位，或者留空不设。");
                return null;
            }
            if (!pw.equals(confirmEt.getText().toString())) {
                UiKit.toast(this, "两次填的搬家密码不一样。");
                return null;
            }
            return pw;
        };
        // No password = secrets plaintext in the pack.
        // Explicit warning + confirmation before either route.
        java.util.function.BiConsumer<String, Runnable> gated =
                (pw, action) -> {
                    if (!pw.isEmpty()) {
                        action.run();
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("没设密码，密钥是明文")
                            .setMessage(com.phoneserver.app.core
                                    .PhoneMoveCore.plainWarning())
                            .setPositiveButton("我知道风险，继续打包",
                                    (d, w) -> action.run())
                            .setNegativeButton("回去设密码", null)
                            .show();
                };
        Button saveBtn = UiKit.smallButton(this, "保存到手机「下载」");
        saveBtn.setOnClickListener(v -> {
            String pw = readPassword.get();
            if (pw == null) return;
            gated.accept(pw, () -> {
                pendingPhoneMovePassword = pw;
                holder[0].dismiss();
                createDocument(REQ_PHONE_MOVE_EXPORT,
                        com.phoneserver.app.core.PhoneMoveCore
                                .fileName(
                                        System.currentTimeMillis(),
                                        !pw.isEmpty()));
            });
        });
        box.addView(saveBtn);
        Button shareBtn = UiKit.smallButton(this, "发给自己（微信 / 文件）");
        shareBtn.setOnClickListener(v -> {
            String pw = readPassword.get();
            if (pw == null) return;
            gated.accept(pw, () -> {
                holder[0].dismiss();
                sharePhoneMovePack(pw);
            });
        });
        box.addView(shareBtn);
        holder[0] = new AlertDialog.Builder(this)
                .setTitle("打包换手机搬家包")
                .setView(box)
                .setNegativeButton("取消", null)
                .create();
        holder[0].show();
    }

    private void sharePhoneMovePack(String password) {
        PhoneMoveProgress progress = new PhoneMoveProgress("正在打包搬家包");
        new Thread(() -> {
            File out = null;
            File writing = null;
            try {
                out = new File(BackupFileProvider.shareDir(this),
                        com.phoneserver.app.core.PhoneMoveCore.fileName(
                                System.currentTimeMillis(),
                                !password.isEmpty()));
                // Write to a temp name, rename only when
                // complete -- a cancelled/failed pack never leaves
                // a half file that looks like a finished pack.
                writing = new File(out.getParentFile(),
                        out.getName() + ".writing");
                try (OutputStream os = new FileOutputStream(writing)) {
                    PhoneMoveManager.exportPack(
                            this, store, os, password, progress);
                }
                if (!writing.renameTo(out)) {
                    throw new java.io.IOException(
                            "打包好了但保存位置写不进去，"
                                    + "换「保存到手机「下载」」再试。");
                }
                final File doneFile = out;
                runOnUiThread(() -> {
                    progress.dismiss();
                    File out2 = doneFile;
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("搬家包打包好了")
                            .setMessage("文件：" + out2.getName() + "（"
                                    + HttpServerCore.humanSize(out2.length())
                                    + "）\n\n点「发送」发到新手机，"
                                    + "新手机装好 VEYR Server 后，"
                                    + "在「我的 → 换手机搬家」点"
                                    + "「从旧手机导入」选这个文件"
                                    + (password.isEmpty() ? "。"
                                            : "，再输搬家密码。")
                                    + (password.isEmpty()
                                            ? "\n\n里面有全部数据和明文"
                                                    + "密钥，只发给自己"
                                                    + "的新手机，搬完立刻"
                                                    + "删掉这个文件。"
                                            : "\n\n里面有全部数据和加密"
                                                    + "的密钥，不要发给"
                                                    + "不相干的人。"))
                            .setPositiveButton("发送", (d, w) ->
                                    ShareKit.shareFile(this, out2,
                                            "application/octet-stream",
                                            "把搬家包发到新手机"))
                            .setNegativeButton("先不发", null)
                            .show();
                });
            } catch (Throwable e) {
                // Throwable, not Exception -- an
                // OutOfMemoryError while packing used to kill the
                // whole app (user: 打包发微信全是闪退).
                if (writing != null) {
                    try { writing.delete(); } catch (Exception ignored) { }
                }
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (alive()) UiKit.toast(this,
                            ErrorCore.plain("打包搬家包失败", e)
                                    + "。手机剩余空间和内存不够时"
                                    + "容易这样，清一清再试，"
                                    + "或者选「保存到手机「下载」」。");
                });
            }
        }, "phone-move-share").start();
    }

    private void handlePhoneMoveExport(Uri uri) {
        String password = pendingPhoneMovePassword;
        pendingPhoneMovePassword = "";
        PhoneMoveProgress progress = new PhoneMoveProgress("正在打包搬家包");
        new Thread(() -> {
            try (OutputStream os = getContentResolver()
                    .openOutputStream(uri)) {
                if (os == null) throw new Exception("打不开保存位置。");
                PhoneMoveManager.exportPack(this, store, os,
                        password, progress);
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (alive()) UiKit.toast(this,
                            "搬家包已保存。发到新手机后，"
                                    + "在「我的 → 换手机搬家」导入。");
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (alive()) UiKit.toast(this,
                            ErrorCore.plain("保存搬家包失败", e)
                                    + "。刚才选的那个文件没打完，"
                                    + "删掉它，重新打包一次。");
                });
            }
        }, "phone-move-export").start();
    }

    /** Name/size/type of a picked file, for failure dialogs+log. */
    private String pickedInfo(Uri uri, File localCopy) {
        String name = queryDisplayName(uri);
        long size = localCopy != null && localCopy.isFile()
                ? localCopy.length() : uriSize(uri);
        String type = null;
        try { type = getContentResolver().getType(uri); }
        catch (Exception ignored) { }
        StringBuilder sb = new StringBuilder();
        sb.append("文件：").append(name == null || name.isEmpty()
                ? "（没名字）" : name);
        sb.append("\n大小：").append(size > 0
                ? HttpServerCore.humanSize(size) : "不知道");
        sb.append("\n类型：").append(type == null || type.isEmpty()
                ? "文件管理器没报" : type);
        if (localCopy != null && localCopy.isFile()) {
            sb.append("\n实际格式：").append(
                    com.phoneserver.app.core.PhoneMoveCore.kindText(
                            com.phoneserver.app.core.PhoneMoveCore
                                    .sniff(localCopy)));
        }
        return sb.toString();
    }

    private void handlePhoneMovePicked(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) { }
        PhoneMoveProgress progress = new PhoneMoveProgress("正在读取搬家包");
        new Thread(() -> {
            File tmp = null;
            try {
                // No small fixed cap -- judged by free
                // space inside copyToCache/import; 8 GB is only
                // the anti-bomb ceiling.
                tmp = BackupManager.copyToCache(this, uri, "phone-move",
                        com.phoneserver.app.core.PhoneMoveCore
                                .MAX_UNCOMPRESSED,
                        progress, uriSize(uri));
                final File pack = tmp;
                boolean encrypted =
                        com.phoneserver.app.core.PhoneMoveCore
                                .isEncrypted(pack);
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (!alive()) { pack.delete(); return; }
                    if (encrypted) {
                        LinearLayout box = new LinearLayout(this);
                        box.setOrientation(LinearLayout.VERTICAL);
                        box.setPadding(dp(20), dp(8), dp(20), 0);
                        EditText pwEt = new EditText(this);
                        pwEt.setHint("搬家密码");
                        pwEt.setInputType(
                                android.text.InputType.TYPE_CLASS_TEXT
                                        | android.text.InputType
                                                .TYPE_TEXT_VARIATION_PASSWORD);
                        UiKit.addSecretEye(this, pwEt);
                        UiKit.styleInput(this, pwEt);
                        box.addView(pwEt);
                        new AlertDialog.Builder(this)
                                .setTitle("输入搬家密码")
                                .setView(box)
                                .setPositiveButton("导入", (d, w) ->
                                        doPhoneMoveImport(pack,
                                                pwEt.getText().toString(),
                                                pickedInfo(uri, pack)))
                                .setNegativeButton("取消",
                                        (d, w) -> pack.delete())
                                .setOnCancelListener(d -> pack.delete())
                                .show();
                    } else {
                        doPhoneMoveImport(pack, "",
                                pickedInfo(uri, pack));
                    }
                });
            } catch (Exception e) {
                String info = pickedInfo(uri, tmp);
                try {
                    AppState.appendLog(this, "搬家导入失败（读取文件"
                            + "这一步）：" + info.replace('\n', ' ')
                            + "；" + e);
                } catch (Exception ignored) { }
                if (tmp != null) tmp.delete();
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("搬家包读不了")
                            .setMessage(info
                                    + "\n卡在哪一步：读取文件\n\n"
                                    + ErrorCore.plain("没成功", e))
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "phone-move-pick").start();
    }

    private void doPhoneMoveImport(File pack, String password,
                                   String info) {
        PhoneMoveProgress progress = new PhoneMoveProgress("正在导入搬家包");
        new Thread(() -> {
            try {
                PhoneMoveManager.Result out =
                        PhoneMoveManager.importPack(
                                this, store, pack, password, progress);
                runOnUiThread(() -> {
                    progress.dismiss();
                    pack.delete();
                    if (!alive()) return;
                    refreshAll();
                    showTab(EasyCore.TAB_HOME);
                    new AlertDialog.Builder(this)
                            .setTitle("搬家完成")
                            .setMessage("已恢复 "
                                    + out.restoredNames.size()
                                    + " 个网站："
                                    + String.join("、", out.restoredNames)
                                    + "\n数据约 "
                                    + HttpServerCore.humanSize(
                                            out.restoredBytes)
                                    + (out.checksumVerified
                                            ? "，校验和核对通过"
                                            : "（旧版搬家包，没有校验和）")
                                    + "。\n" + out.verifyText
                                    + (out.mariaNote.isEmpty() ? ""
                                            : "\n" + out.mariaNote)
                                    + (out.packHasSecrets
                                            ? "\n\n固定网址配置、Cloudflare "
                                                    + "令牌、后台自动"
                                                    + "登录、数据库连接和"
                                                    + "全部设置都已恢复（"
                                                    + out.secretsRestored
                                                    + " 项密码密钥），"
                                                    + "不用重新填。"
                                            : "\n\n这是旧版搬家包，里面"
                                                    + "没有密码密钥："
                                                    + "数据库连接、固定"
                                                    + "网址令牌、后台自动"
                                                    + "登录需要重新填一次。")
                                    + (out.autoNote.isEmpty() ? ""
                                            : "\n" + out.autoNote)
                                    + "\n\n还要在这台手机上重新打开的"
                                    + "（系统开关，搬不过来）："
                                    + "\n· 电池优化、自启动、通知"
                                    + "（到「我的」稳定运行检查里打开）"
                                    + "\n· 网站后台登录（用原来的账号密码，"
                                    + "自动登录已恢复的话不用输）")
                            .setPositiveButton("知道了", null)
                            .show();
                });
            } catch (Exception e) {
                try {
                    AppState.appendLog(this, "搬家导入失败："
                            + info.replace('\n', ' ') + "；" + e);
                } catch (Exception ignored) { }
                runOnUiThread(() -> {
                    progress.dismiss();
                    pack.delete();
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("搬家包导入不了")
                            // v6.6.4 audit fix #10: no blanket
                            // "数据没有动" here -- importPack
                            // appends the truthful written-state
                            // (partial writes named, or untouched
                            // only when nothing landed yet).
                            .setMessage(info + "\n\n"
                                    + ErrorCore.plain("没成功", e)
                                    + "\n\n把这个弹窗截图发我，"
                                    + "我照着上面写的原因修。")
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "phone-move-import").start();
    }

    // ---- v4.2.5 扫码搬家 (same Wi-Fi direct transfer) ----

    /** Old phone: pack encrypted, serve on LAN, show QR. */
    private void startLanMoveSend() {
        if (!alive()) return;
        if (PhoneMoveManager.sites(store).isEmpty()) {
            UiKit.toast(this, "还没有自己的网站，有网站了再搬家。");
            return;
        }
        NetCore.LanPick pick = AppState.lanPick();
        if (pick == null || pick.vpnOnly) {
            new AlertDialog.Builder(this)
                    .setTitle("先连上 Wi-Fi")
                    .setMessage("这台手机现在没连 Wi-Fi（或者只有"
                            + " VPN 地址），新手机扫码也连不上。\n\n"
                            + "把两台手机连到同一个 Wi-Fi 再试。"
                            + "没有 Wi-Fi 就用下面的「打包发到"
                            + "新手机」发搬家包文件。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        final String host = pick.ip;
        final String password = com.phoneserver.app.core
                .PhoneMoveLanCore.newPassword(null);
        PhoneMoveProgress progress =
                new PhoneMoveProgress("正在打包（加密）");
        new Thread(() -> {
            File pack = new File(getCacheDir(),
                    "phone-move-lan-" + System.nanoTime() + ".pack");
            try {
                try (OutputStream os = new FileOutputStream(pack)) {
                    PhoneMoveManager.exportPack(
                            this, store, os, password, progress);
                }
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (!alive()) { pack.delete(); return; }
                    showLanMoveQr(pack, host, password);
                });
            } catch (Throwable e) {
                pack.delete();
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (alive()) UiKit.toast(this,
                            ErrorCore.plain("打包失败", e)
                                    + "。清一清手机空间再试。");
                });
            }
        }, "phone-move-lan-pack").start();
    }

    private void showLanMoveQr(File pack, String host,
                               String password) {
        LinearLayout box = shareDialogBox();
        addShareNote(box, "让新手机连同一个 Wi-Fi，打开手机服务器"
                + "「我的 → 换手机搬家」，点「我是新手机，扫码接收」"
                + "扫下面的码，就会直接传过去，不用选文件。"
                + "数据是加密传输的，二维码 30 分钟内有效、"
                + "只能用一次，别让别人扫。");
        TextView state = UiKit.label(this,
                "等待新手机扫码…（约 "
                        + HttpServerCore.humanSize(pack.length())
                        + "）",
                14.5f, true, UiKit.textPrimary(this));
        state.setPadding(0, dp(10), 0, 0);
        final com.phoneserver.app.core.PhoneMoveLanCore.MoveServer[]
                holder = new com.phoneserver.app.core
                        .PhoneMoveLanCore.MoveServer[1];
        com.phoneserver.app.core.PhoneMoveLanCore.Listener listener =
                new com.phoneserver.app.core.PhoneMoveLanCore
                        .Listener() {
                    @Override
                    public void onState(String text) {
                        runOnUiThread(() -> {
                            if (alive()) state.setText(text);
                        });
                    }

                    @Override
                    public void onSent(long sent, long total) {
                        int pct = total > 0
                                ? (int) (sent * 100 / total) : 0;
                        runOnUiThread(() -> {
                            if (alive()) state.setText(
                                    "正在传输 " + pct + "%（"
                                            + HttpServerCore
                                                    .humanSize(sent)
                                            + " / "
                                            + HttpServerCore
                                                    .humanSize(total)
                                            + "），别关这个窗口。");
                        });
                    }
                };
        com.phoneserver.app.core.PhoneMoveLanCore.MoveServer server =
                new com.phoneserver.app.core.PhoneMoveLanCore
                        .MoveServer(pack, host,
                                com.phoneserver.app.core
                                        .PhoneMoveLanCore.TTL_MS,
                                listener);
        holder[0] = server;
        try {
            server.start();
        } catch (Exception e) {
            pack.delete();
            UiKit.toast(this, ErrorCore.plain("直传没开起来", e)
                    + "。确认连着 Wi-Fi 再试。");
            return;
        }
        android.widget.ImageView qr = UiKit.qrImage(
                this, server.qrText(host, password), 240);
        if (qr != null) box.addView(qr);
        box.addView(state);
        addShareNote(box, "传到一半断了不用重来：新手机会自动"
                + "重试续传；实在不行让新手机再扫一次这个码。"
                + "关掉这个窗口传输就停了。");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("扫码搬家（旧手机）")
                .setView(scroll)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setOnDismissListener(d -> {
            server.close();
            pack.delete();
        });
        dialog.show();
    }

    /** New phone: open scanner. */
    private void startLanMoveScan() {
        if (!alive()) return;
        try {
            startActivityForResult(
                    new Intent(this, QrScanActivity.class),
                    REQ_SCAN_MOVE);
        } catch (Exception e) {
            UiKit.toast(this, ErrorCore.plain("扫码打不开", e));
        }
    }

    private void handleLanMoveScanned(String text) {
        com.phoneserver.app.core.PhoneMoveLanCore.Payload payload =
                com.phoneserver.app.core.PhoneMoveLanCore
                        .parsePayload(text);
        if (payload == null) {
            new AlertDialog.Builder(this)
                    .setTitle("这不是搬家二维码")
                    .setMessage("请扫旧手机上「扫码搬家：我是旧手机，"
                            + "生成二维码」刚生成的那个码。")
                    .setPositiveButton("重新扫码",
                            (d, w) -> startLanMoveScan())
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        pendingLanMovePayload = payload;
        pendingLanMovePart = new File(getCacheDir(),
                "phone-move-lan-recv.part");
        downloadLanMove();
    }

    private void downloadLanMove() {
        final com.phoneserver.app.core.PhoneMoveLanCore.Payload
                payload = pendingLanMovePayload;
        final File part = pendingLanMovePart;
        if (payload == null || part == null) return;
        PhoneMoveProgress progress =
                new PhoneMoveProgress("正在接收搬家数据");
        new Thread(() -> {
            try {
                com.phoneserver.app.core.PhoneMoveLanCore.download(
                        payload, part,
                        new com.phoneserver.app.core.PhoneMoveLanCore
                                .Progress() {
                            @Override
                            public boolean isCancelled() {
                                return progress.isCancelled();
                            }

                            @Override
                            public void onProgress(long done,
                                                   long total) {
                                progress.onProgress("正在接收",
                                        done, total);
                            }
                        }, 8, 1500);
                File pack = new File(getCacheDir(),
                        "phone-move-lan-recv.pack");
                if (pack.exists()) pack.delete();
                if (!part.renameTo(pack)) {
                    throw new java.io.IOException(
                            "接收完了但保存不了，清一清空间再重试。");
                }
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (!alive()) { pack.delete(); return; }
                    pendingLanMovePayload = null;
                    pendingLanMovePart = null;
                    doPhoneMoveImport(pack, payload.password,
                            "来源：扫码直传（同一 Wi-Fi）\n大小："
                                    + HttpServerCore.humanSize(
                                            pack.length()));
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    progress.dismiss();
                    if (!alive()) return;
                    boolean cancelled = e.getMessage() != null
                            && e.getMessage().startsWith("已取消");
                    if (cancelled) {
                        part.delete();
                        pendingLanMovePayload = null;
                        pendingLanMovePart = null;
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("接收没成功")
                            .setMessage(ErrorCore.plain("没成功", e)
                                    + "\n\n现在的数据没有动。")
                            .setPositiveButton("重试接收",
                                    (d, w) -> downloadLanMove())
                            .setNeutralButton("重新扫码", (d, w) -> {
                                part.delete();
                                pendingLanMovePayload = null;
                                pendingLanMovePart = null;
                                startLanMoveScan();
                            })
                            .setNegativeButton("取消", (d, w) -> {
                                part.delete();
                                pendingLanMovePayload = null;
                                pendingLanMovePart = null;
                            })
                            .show();
                });
            }
        }, "phone-move-lan-recv").start();
    }

    /** v2.7 我的: update, setup checklist, backup overview, help,
        about, advanced settings. Update lives only here. */
    /** Appearance: deep / light / follow-system + limited accent
        choices. Persisted; changing either rebuilds the UI so every
        glass surface, dialog and icon follows at once. */
    private void buildAppearanceCard(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "外观");
        TextView themeTitle = UiKit.label(this, "主题", 14, true,
                UiKit.textPrimary(this));
        themeTitle.setPadding(0, dp(10), 0, 0);
        card.addView(themeTitle);
        LinearLayout themeRow = UiKit.row(this);
        int mode = UiKit.themeMode(this);
        for (int i = 0; i < com.phoneserver.app.core.UiPalette
                .THEME_LABELS.length; i++) {
            final int value = i;
            Button b = UiKit.smallButton(this,
                    com.phoneserver.app.core.UiPalette
                            .THEME_LABELS[i]);
            UiKit.setChipSelected(this, b, mode == value);
            b.setOnClickListener(v -> {
                if (UiKit.themeMode(this) == value) return;
                UiKit.setThemeMode(this, value);
                UiKit.toast(this, "主题已切换。");
                recreate();
            });
            themeRow.addView(b);
        }
        card.addView(themeRow);
        TextView langTitle = UiKit.label(this, "语言", 14, true,
                UiKit.textPrimary(this));
        langTitle.setPadding(0, dp(14), 0, 0);
        card.addView(langTitle);
        LinearLayout langRow = UiKit.row(this);
        String curLang = UiKit.language(this);
        for (int i = 0; i < com.phoneserver.app.core.I18nCore.CODES.length; i++) {
            final String code = com.phoneserver.app.core.I18nCore.CODES[i];
            Button b = UiKit.smallButton(this,
                    com.phoneserver.app.core.I18nCore.LABELS[i]);
            UiKit.setChipSelected(this, b, code.equals(curLang));
            b.setOnClickListener(v -> {
                if (code.equals(UiKit.language(this))) return;
                UiKit.setLanguage(this, code);
                UiKit.toast(this, "语言已切换。");
                recreate();
            });
            langRow.addView(b);
        }
        card.addView(langRow);
        TextView langNote = UiKit.label(this,
                com.phoneserver.app.core.I18nCore.coverageNote(),
                12.5f, false, UiKit.textMuted(this));
        langNote.setPadding(0, dp(4), 0, 0);
        card.addView(langNote);
        TextView accentTitle = UiKit.label(this, "强调色", 14, true,
                UiKit.textPrimary(this));
        accentTitle.setPadding(0, dp(14), 0, 0);
        card.addView(accentTitle);
        TextView accentNote = UiKit.label(this,
                "按钮、选中状态和主视觉光环会跟着变，文字对比度都合格。",
                12.5f, false, UiKit.textMuted(this));
        accentNote.setPadding(0, dp(4), 0, 0);
        card.addView(accentNote);
        int accent = UiKit.accentIndex(this);
        for (int row = 0; row < 2; row++) {
            LinearLayout accentRow = UiKit.row(this);
            for (int col = 0; col < 3; col++) {
                final int index = row * 3 + col;
                Button b = UiKit.smallButton(this,
                        com.phoneserver.app.core.UiPalette
                                .ACCENT_LABELS[index]);
                UiKit.setChipSelected(this, b, accent == index);
                b.setOnClickListener(v -> {
                    if (UiKit.accentIndex(this) == index) return;
                    UiKit.setAccentIndex(this, index);
                    UiKit.toast(this, "强调色已切换。");
                    recreate();
                });
                accentRow.addView(b);
            }
            card.addView(accentRow);
        }
        // v4.1 stage 2: lightweight animations can be turned off.
        TextView animTitle = UiKit.label(this, "轻量动画", 14, true,
                UiKit.textPrimary(this));
        animTitle.setPadding(0, dp(14), 0, 0);
        card.addView(animTitle);
        Switch animSwitch = new Switch(this);
        animSwitch.setText("开启轻量动画（页面淡入、按钮按压、"
                + "导航指示）");
        animSwitch.setTextSize(14);
        animSwitch.setTextColor(UiKit.textPrimary(this));
        animSwitch.setChecked(UiKit.animationsOn(this));
        animSwitch.setPadding(0, dp(8), 0, dp(4));
        UiKit.styleSwitch(this, animSwitch);
        card.addView(animSwitch);
        animSwitch.setOnCheckedChangeListener((v, on) -> {
            UiKit.setAnimationsOn(this, on);
            UiKit.toast(this, on ? "轻量动画已开启。"
                    : "轻量动画已关闭，界面直接切换。");
        });
        TextView widgetNote = UiKit.label(this,
                "桌面小组件：长按桌面空白处添加小组件，选"
                        + "「手机服务器状态」，能看服务器在线、"
                        + "当前网站状态；长按 APP 图标"
                        + "有 AI管家/服务器/搜索快捷方式。",
                12.5f, false, UiKit.textMuted(this));
        widgetNote.setSingleLine(false);
        widgetNote.setPadding(0, dp(10), 0, 0);
        card.addView(widgetNote);
    }

    /** v6.5.2: one card failing must not kill the rest of
        我的 (that is how the update card vanished and duplicate
        half-built cards stacked up). Failed card shows a short
        hint; grouping/sub-tabs still register. */
    private void safeMineCard(LinearLayout root, String name,
                              Runnable build) {
        int before = root.getChildCount();
        try {
            build.run();
        } catch (Throwable e) {
            // Drop the half-built card so exactly one card
            // (the hint) remains and grouping stays aligned.
            while (root.getChildCount() > before) {
                root.removeViewAt(root.getChildCount() - 1);
            }
            try {
                AppState.appendLog(this, "我的页「" + name
                        + "」打开出错（已拦下）：" + e);
            } catch (Throwable ignored) { }
            try {
                LinearLayout card = UiKit.card(this, root, name);
                TextView hint = UiKit.label(this,
                        "这一项暂时没检测到（已记运行记录），"
                                + "其它功能照常能用。",
                        14, false, UiKit.textMuted(this));
                hint.setSingleLine(false);
                hint.setPadding(0, dp(8), 0, 0);
                card.addView(hint);
            } catch (Throwable ignored) { }
        }
    }

    private void buildEasyHelpPanel(LinearLayout root) {
        // v6.5.2: 软件更新 first — first thing seen on 我的→常用，
        // before 安全中心/换手机搬家. Child order must stay in
        // sync with registerPanelSubTabs TAB_MINE grouping:
        // update/account/move | setup/backup | appearance |
        // help/faq | advanced/about.
        safeMineCard(root, "软件更新", () -> buildUpdateCard(root));
        safeMineCard(root, "安全中心", () -> buildAccountCard(root));
        safeMineCard(root, "换手机搬家",
                () -> buildPhoneMoveCard(root));
        safeMineCard(root, "稳定运行检查",
                () -> buildSetupCard(root));
        safeMineCard(root, "备份总览", () -> {
            LinearLayout backupCard = UiKit.card(this, root, "备份总览");
            mineBackupText = UiKit.label(this, "", 14, false,
                    UiKit.textMuted(this));
            mineBackupText.setPadding(0, dp(8), 0, 0);
            backupCard.addView(mineBackupText);
            Button backupGoBtn = UiKit.smallButton(this,
                    "去「网站」里备份 / 恢复");
            backupGoBtn.setOnClickListener(v -> showTabSub(
                    EasyCore.TAB_MY_SITES,
                    com.phoneserver.app.core.SubTabCore.SITES_BACKUP));
            backupCard.addView(backupGoBtn);
        });
        safeMineCard(root, "外观", () -> buildAppearanceCard(root));
        safeMineCard(root, "帮助", () -> {
            LinearLayout guideCard = UiKit.card(this, root, "帮助");
            TextView guideText = UiKit.label(this,
                    "三步：选源码 zip、点启动、复制网址发给别人。",
                    14.5f, false, UiKit.textMuted(this));
            guideText.setPadding(0, dp(10), 0, 0);
            guideCard.addView(guideText);
            Button replayBtn = UiKit.smallButton(this, "再看一遍新手引导");
            replayBtn.setOnClickListener(v -> showOnboarding());
            guideCard.addView(replayBtn);
            Button shopGuideBtn = UiKit.smallButton(this, "新手新手向导");
            shopGuideBtn.setOnClickListener(v -> openGuide());
            guideCard.addView(shopGuideBtn);
        });
        safeMineCard(root, "常见问题", () -> {
            LinearLayout faqCard = UiKit.card(this, root, "常见问题");
            for (EasyCore.Faq faq : EasyCore.FAQS) {
                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, dp(12), 0, 0);
                Button qBtn = UiKit.smallButton(this, faq.question + "  ⌄");
                qBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                item.addView(qBtn);
                LinearLayout answerBox = new LinearLayout(this);
                answerBox.setOrientation(LinearLayout.VERTICAL);
                answerBox.setVisibility(View.GONE);
                TextView aTv = UiKit.label(this, faq.answer, 14.5f, false,
                        UiKit.textMuted(this));
                aTv.setPadding(dp(4), dp(10), dp(4), 0);
                aTv.setLineSpacing(0, 1.35f);
                answerBox.addView(aTv);
                if (!faq.actionLabel.isEmpty()) {
                    Button actBtn = UiKit.smallButton(this, faq.actionLabel);
                    actBtn.setOnClickListener(v -> faqAction(faq.actionId));
                    answerBox.addView(actBtn);
                }
                item.addView(answerBox);
                qBtn.setOnClickListener(v -> {
                    boolean open = answerBox.getVisibility() != View.VISIBLE;
                    answerBox.setVisibility(open ? View.VISIBLE : View.GONE);
                    UiKit.setTextIfChanged(qBtn,
                            faq.question + (open ? "  ⌃" : "  ⌄"));
                });
                faqCard.addView(item);
            }
        });
        safeMineCard(root, "高级设置", () -> {
            LinearLayout advCard = UiKit.card(this, root, "高级设置");
            TextView advText = UiKit.label(this,
                    "网址后面的数字、访问密码、开机自启、PHP 调试这些"
                            + "一般不用改的设置在这里。网站自己的设置、"
                            + "数据库、固定网址在「网站」页；传文件、"
                            + "改代码、运行环境在「服务器」页。",
                    14, false, UiKit.textMuted(this));
            advText.setPadding(0, dp(10), 0, 0);
            advCard.addView(advText);
            Button advBtn = UiKit.smallButton(this, "服务器高级设置");
            advBtn.setOnClickListener(v -> showAdvancedServer());
            advCard.addView(advBtn);
        });
        safeMineCard(root, "关于", () -> {
            LinearLayout aboutCard = UiKit.card(this, root, "关于");
            String ver = "";
            try {
                ver = getPackageManager().getPackageInfo(
                        getPackageName(), 0).versionName;
            } catch (Exception ignored) { }
            TextView aboutText = UiKit.label(this,
                    "VEYR Server v" + ver
                            + " · MOBILE SERVER · AI OPERATIONS"
                            + "。把这台手机变成小服务器：上传源码 zip，"
                            + "APP 自动配好，点启动就能把网址发给别人打开。"
                            + "覆盖安装保留全部网站和数据，不要卸载、"
                            + "不要清除全部数据。",
                    14, false, UiKit.textMuted(this));
            aboutText.setPadding(0, dp(10), 0, 0);
            aboutCard.addView(aboutText);
        });
    }

    private void updateMineBackupText() {
        if (mineBackupText == null) return;
        SiteStore.Site site = currentSiteCached();
        String text;
        if (site == null) {
            text = "还没有网站。放好网站后，这里会显示最近一次自动备份。";
        } else {
            // v6.6.3 audit fix #9: read the real snapshots for the
            // current site every time 我的 is opened. A read failure
            // says so plainly instead of showing a generic status
            // that looks like a backup exists.
            try {
                text = BackupCore.backupOverviewText(site.name,
                        store.listSnapshots(site.id));
            } catch (Throwable e) {
                text = "当前网站「" + site.name
                        + "」的备份状态没检测到，先点下面去「网站」"
                        + "里看备份 / 恢复。";
                try {
                    AppState.appendLog(this, "备份总览读取失败（已拦下）："
                            + e);
                } catch (Throwable ignored) { }
            }
        }
        UiKit.setTextIfChanged(mineBackupText, text);
        updateEasyBackupText(site);
    }

    private void faqAction(String actionId) {
        if ("self-check".equals(actionId)) {
            runSelfCheck();
        } else if ("go-home".equals(actionId)) {
            showTab(EasyCore.TAB_HOME);
        } else if ("go-sites".equals(actionId)) {
            showTab(EasyCore.TAB_MY_SITES);
        } else if ("go-mine".equals(actionId)) {
            showTab(EasyCore.TAB_HELP);
        } else if ("battery".equals(actionId)) {
            openBatterySettings();
        } else if ("advanced".equals(actionId)) {
            goAdvanced(0);
        }
    }

    private void showOnboarding() {
        final int[] page = {0};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(20), dp(24), dp(8));
        TextView title = UiKit.label(this, "", 20, true,
                UiKit.textPrimary(this));
        box.addView(title);
        TextView body = UiKit.label(this, "", 15.5f, false,
                UiKit.textMuted(this));
        body.setPadding(0, dp(14), 0, dp(6));
        body.setLineSpacing(0, 1.45f);
        box.addView(body);
        TextView dots = UiKit.label(this, "", 13, false,
                UiKit.accentBlue(this));
        dots.setGravity(Gravity.CENTER);
        box.addView(dots);
        Runnable render = () -> {
            title.setText(EasyCore.ONBOARDING[page[0]][0]);
            body.setText(EasyCore.ONBOARDING[page[0]][1]);
            StringBuilder d = new StringBuilder();
            for (int i = 0; i < EasyCore.ONBOARDING.length; i++) {
                d.append(i == page[0] ? "● " : "○ ");
            }
            dots.setText(d.toString().trim());
        };
        render.run();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(box)
                .setNegativeButton("跳过", (d, w) -> {
                    AppState.setOnboardingSeen(this);
                    maybePromptGuide();
                })
                .setPositiveButton("下一步", null)
                .create();
        dialog.setOnShowListener(d -> {
            Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setOnClickListener(v -> {
                if (page[0] < EasyCore.ONBOARDING.length - 1) {
                    page[0]++;
                    render.run();
                    if (page[0] == EasyCore.ONBOARDING.length - 1) {
                        next.setText("开始用");
                    }
                } else {
                    AppState.setOnboardingSeen(this);
                    dialog.dismiss();
                    maybePromptGuide();
                }
            });
        });
        dialog.setOnCancelListener(d -> AppState.setOnboardingSeen(this));
        dialog.show();
    }

    // ---- v2.6.5: update inside the app, no manual APK hunting ----

    private void buildUpdateCard(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "软件更新");
        updateStatusText = UiKit.label(this, "", 14, false,
                UiKit.textMuted(this));
        updateStatusText.setPadding(0, dp(10), 0, 0);
        updateStatusText.setSingleLine(false);
        card.addView(updateStatusText);
        LinearLayout row = UiKit.row(this);
        Button checkBtn = UiKit.smallButton(this, "检查更新");
        checkBtn.setSingleLine(false);
        checkBtn.setOnClickListener(v -> checkForUpdate(true));
        Button setBtn = UiKit.smallButton(this, "更新设置");
        setBtn.setSingleLine(false);
        setBtn.setOnClickListener(v -> showUpdateSettings());
        row.addView(checkBtn);
        row.addView(setBtn);
        card.addView(row);
        refreshUpdateCards();
    }

    private void refreshUpdateCards() {
        String text = UpdateCore.currentVersionText(
                UpdateManager.currentVersionName(this),
                UpdateManager.currentVersionCode(this));
        if (UpdateManager.autoCheck(this)) {
            text += "。APP 每天自己检查新版本，"
                    + "有新版本会通知你，点开就能下载安装，"
                    + "不用再自己找安装包。";
        } else {
            text += "。点「检查更新」看看有没有新版本，"
                    + "有的话在 APP 里直接下载安装。";
        }
        if (updateStatusText != null) {
            UiKit.setTextIfChanged(updateStatusText, text);
        }
        if (helpUpdateStatusText != null) {
            UiKit.setTextIfChanged(helpUpdateStatusText, text);
        }
    }

    // ---- v2.6.4: settings that must be on for a stable site ----

    private void buildSetupCard(LinearLayout root) {
        setupCard = UiKit.card(this, root, "稳定运行检查");
        setupTitleText = UiKit.label(this, "", 15, true,
                UiKit.textPrimary(this));
        setupTitleText.setPadding(0, dp(8), 0, 0);
        setupCard.addView(setupTitleText);
        setupHeartbeatText = UiKit.label(this, "", 12.5f, false,
                UiKit.textMuted(this));
        setupHeartbeatText.setPadding(0, dp(4), 0, 0);
        setupCard.addView(setupHeartbeatText);
        setupListLayout = new LinearLayout(this);
        setupListLayout.setOrientation(LinearLayout.VERTICAL);
        setupCard.addView(setupListLayout);
        LinearLayout setupBtnRow = UiKit.row(this);
        Button notifyBtn = UiKit.smallButton(this, "通知开关");
        notifyBtn.setOnClickListener(v -> showNotifySwitches());
        setupBtnRow.addView(notifyBtn);
        setupCard.addView(setupBtnRow);
        Button toggle = UiKit.smallButton(this, "展开 / 收起");
        toggle.setOnClickListener(v -> {
            setupExpanded = !setupExpanded;
            lastSetupSig = "";
            refreshSetupCard();
        });
        setupCard.addView(toggle);
    }

    private boolean[] setupDoneStates() {
        boolean[] done = new boolean[SetupCore.Item.values().length];
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        done[SetupCore.Item.BATTERY.ordinal()] = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
        android.app.NotificationManager nm =
                getSystemService(android.app.NotificationManager.class);
        if (nm != null && !nm.areNotificationsEnabled()) notif = false;
        done[SetupCore.Item.NOTIFICATION.ordinal()] = notif;
        done[SetupCore.Item.AUTOSTART.ordinal()] =
                AppState.safeBoolean(this, "setup_autostart_done", false);
        done[SetupCore.Item.WAKE_WIFI.ordinal()] =
                AppState.keepAwake(this)
                || AppState.safeBoolean(this, "setup_wake_done", false);
        boolean bgData = true;
        try {
            android.net.ConnectivityManager cm = getSystemService(
                    android.net.ConnectivityManager.class);
            if (cm != null && Build.VERSION.SDK_INT >= 24) {
                bgData = cm.getRestrictBackgroundStatus()
                        != android.net.ConnectivityManager
                                .RESTRICT_BACKGROUND_STATUS_ENABLED;
            }
        } catch (Exception ignored) { }
        done[SetupCore.Item.BACKGROUND_DATA.ordinal()] = bgData
                || AppState.safeBoolean(this, "setup_bgdata_done", false);
        return done;
    }

    private void refreshSetupCard() {
        boolean[] done = setupDoneStates();
        int missing = SetupCore.missingCount(done);
        if (homeSetupText != null) {
            UiKit.setTextIfChanged(homeSetupText, missing == 0
                    ? "都开好了，服务器能稳定运行。"
                    : "还差 " + missing + " 项没开，网站可能被系统停掉。");
        }
        if (setupCard == null || setupListLayout == null) return;
        String heartbeat = heartbeatLine();
        String sig = missing + "|" + java.util.Arrays.toString(done)
                + "|" + setupExpanded + "|" + heartbeat;
        if (sig.equals(lastSetupSig)) return;
        lastSetupSig = sig;
        UiKit.setTextIfChanged(setupTitleText, SetupCore.cardTitle(missing));
        UiKit.setTextIfChanged(setupHeartbeatText, heartbeat);
        setupListLayout.removeAllViews();
        if (!setupExpanded && missing == 0) return;
        if (!setupExpanded) {
            TextView t = UiKit.label(this,
                    "点下面「展开 / 收起」看还差哪几项，逐项点「去设置」开好。",
                    13, false, UiKit.textMuted(this));
            t.setPadding(0, dp(6), 0, 0);
            setupListLayout.addView(t);
            return;
        }
        for (SetupCore.Item item : SetupCore.Item.values()) {
            boolean ok = done[item.ordinal()];
            TextView line = UiKit.label(this,
                    (ok ? "✓ " : "× ") + item.title
                            + (ok ? "（已开好）" : "\n" + item.why),
                    13.5f, false,
                    ok ? UiKit.textMuted(this) : UiKit.textPrimary(this));
            line.setPadding(0, dp(8), 0, 0);
            setupListLayout.addView(line);
            if (!ok) {
                LinearLayout row = UiKit.row(this);
                Button go = UiKit.smallButton(this, item.actionLabel);
                go.setOnClickListener(v -> openSetupItem(item));
                row.addView(go);
                if (item == SetupCore.Item.AUTOSTART
                        || item == SetupCore.Item.WAKE_WIFI
                        || item == SetupCore.Item.BACKGROUND_DATA) {
                    Button mark = UiKit.smallButton(this, "我开好了");
                    mark.setOnClickListener(v -> {
                        markSetupDone(item);
                        lastSetupSig = "";
                        refreshSetupCard();
                    });
                    row.addView(mark);
                }
                setupListLayout.addView(row);
            }
        }
    }

    private String heartbeatLine() {
        String health = ServerService.isRunning()
                ? "网站运行中" : "网站未启动";
        long lat = ServerService.tunnelLatencyMs();
        if (ServerService.tunnelState() == ServerService.TunnelState.ON
                && lat >= 0) {
            health += "，别人打开延迟约 " + lat + " 毫秒";
        }
        return "心跳：" + health + "。";
    }

    private void markSetupDone(SetupCore.Item item) {
        String key = item == SetupCore.Item.AUTOSTART
                ? "setup_autostart_done"
                : item == SetupCore.Item.WAKE_WIFI
                        ? "setup_wake_done" : "setup_bgdata_done";
        AppState.prefs(this).edit().putBoolean(key, true).apply();
        UiKit.toast(this, "好，这一项记为已开好。");
    }

    private void openSetupItem(SetupCore.Item item) {
        try {
            switch (item) {
                case BATTERY:
                    openBatterySettings();
                    return;
                case NOTIFICATION:
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(
                                    Manifest.permission.POST_NOTIFICATIONS)
                                    != PackageManager.PERMISSION_GRANTED) {
                        requestNotificationPermission();
                    } else {
                        startActivity(new Intent(
                                Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE,
                                        getPackageName()));
                    }
                    return;
                case AUTOSTART:
                    openAutostartSettings();
                    return;
                case WAKE_WIFI:
                    AppState.prefs(this).edit()
                            .putBoolean("keepAwake", true).apply();
                    UiKit.toast(this, "已打开保持唤醒。再到系统设置里把"
                            + " Wi-Fi 休眠设为「始终保持连接」，"
                            + "开好后回来点「我开好了」。");
                    lastSetupSig = "";
                    refreshSetupCard();
                    return;
                case BACKGROUND_DATA:
                default:
                    startActivity(new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                    UiKit.toast(this, "在「流量使用」里允许后台数据，"
                            + "开好后回来点「我开好了」。");
                    return;
            }
        } catch (Exception e) {
            try {
                startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
                UiKit.toast(this, "打不开系统设置，请手动到设置里找「VEYR Server」。");
            }
        }
    }

    private void openAutostartSettings() {
        // vivo / iQOO OriginOS first, then common vendors, then app page.
        String[][] targets = {
                {"com.vivo.permissionmanager",
                 "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.iqoo.secure",
                 "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                {"com.vivo.abe",
                 "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"},
                {"com.miui.securitycenter",
                 "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.huawei.systemmanager",
                 "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.coloros.safecenter",
                 "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
        };
        for (String[] t : targets) {
            try {
                Intent i = new Intent();
                i.setClassName(t[0], t[1]);
                startActivity(i);
                UiKit.toast(this, "找到「手机服务器」，打开自启动和后台弹出，"
                        + "开好后回来点「我开好了」。");
                return;
            } catch (Exception ignored) { }
        }
        try {
            startActivity(new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            UiKit.toast(this, "在应用信息里打开自启动、后台弹出，"
                    + "开好后回来点「我开好了」。");
        } catch (Exception ignored) {
            UiKit.toast(this, "请到系统设置的应用管理里找「VEYR Server」，"
                    + "打开自启动和后台弹出。");
        }
    }

    /** Remind once per trigger when must-enable items are missing. */
    private void maybeRemindSetup(String trigger) {
        boolean[] done = setupDoneStates();
        int missing = SetupCore.missingCount(done);
        if (missing == 0) return;
        String key = "setup_reminded_" + trigger;
        if (AppState.safeBoolean(this, key, false)) return;
        AppState.prefs(this).edit().putBoolean(key, true).apply();
        StringBuilder msg = new StringBuilder(
                "有几项没开好，网站可能被系统关掉：\n");
        for (SetupCore.Item item : SetupCore.Item.values()) {
            if (!done[item.ordinal()]) {
                msg.append("\n· ").append(item.title);
            }
        }
        msg.append("\n\n去「我的」页「稳定运行检查」，逐项点「去设置」开好就行。");
        new AlertDialog.Builder(this)
                .setTitle(SetupCore.cardTitle(missing))
                .setMessage(msg.toString())
                .setNegativeButton("知道了", null)
                .setPositiveButton("现在去开", (d, w) -> {
                    showTabSub(EasyCore.TAB_MINE,
                            com.phoneserver.app.core.SubTabCore
                                    .MINE_CHECK);
                    setupExpanded = true;
                    lastSetupSig = "";
                    refreshSetupCard();
                })
                .show();
    }


    private void showNotifySwitches() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        String[][] rows = {
                {"网址变化通知", Notify.KEY_NOTIFY_CHANNEL},
                {"系统提醒通知", Notify.KEY_NOTIFY_SYSTEM},
        };
        for (String[] r : rows) {
            Switch sw = new Switch(this);
            sw.setText(r[0]);
            sw.setTextSize(14);
            sw.setChecked(Notify.isEnabled(this, r[1]));
            final String key = r[1];
            sw.setOnCheckedChangeListener((b, on) ->
                    Notify.setEnabled(this, key, on));
            box.addView(sw);
        }
        TextView tip = UiKit.label(this,
                "常驻通知是网站运行的标志，关不掉；上面这些可以自己选。",
                12.5f, false, UiKit.textMuted(this));
        tip.setPadding(0, dp(8), 0, 0);
        box.addView(tip);
        new AlertDialog.Builder(this)
                .setTitle("通知开关")
                .setView(box)
                .setPositiveButton("好了", null)
                .show();
    }

    // ---- v2.6.6: beginner shop-opening guide, one question ----
    // Professional step-by-step: each screen asks one thing, the
    // button does it, settled steps are auto-checked and skipped,
    // progress is saved so leaving and coming back resumes.

    private void buildGuideCard(LinearLayout root) {
        LinearLayout card = UiKit.card(this, root, "新手新手向导");
        guideEntryText = UiKit.label(this, "", 14, false,
                UiKit.textMuted(this));
        guideEntryText.setPadding(0, dp(10), 0, 0);
        card.addView(guideEntryText);
        Button autoBtn = UiKit.bigButton(this,
                com.phoneserver.app.core.AutoShopCore.ENTRY_LABEL
                        + "（上传源码，其余管家自己做）",
                Color.parseColor("#00897B"));
        autoBtn.setSingleLine(false);
        autoBtn.setOnClickListener(v -> AutoShopUi.start(this));
        card.addView(autoBtn);
        Button openBtn = UiKit.bigButton(this, "开始新手向导",
                Color.parseColor("#1565C0"));
        openBtn.setOnClickListener(v -> openGuide());
        card.addView(openBtn);
        refreshGuideEntry();
    }

    private void refreshGuideEntry() {
        if (guideEntryText == null) return;
        GuideCore.State st = loadGuideState();
        GuideCore.Facts f = guideFacts();
        String text;
        if (st.finished) {
            text = "已走完一遍。网站、网址、后台、备份"
                    + "都配好了；想再检查一遍随时点开。";
        } else if (st.settledCount(f) > 0 || st.index > 0) {
            text = "上次走到一半，已保存进度（"
                    + st.progressText(f) + "）。点开接着走，"
                    + "做好的会自动跳过。";
        } else {
            text = "每步只做一件事：源码、网址、启动、"
                    + "必要设置、对外打开、后台、备份。"
                    + "一步一步来，不用自己找设置。";
        }
        UiKit.setTextIfChanged(guideEntryText, text);
    }

    private void maybePromptGuide() {
        if (AppState.safeBoolean(this, "guide_prompted", false)) {
            return;
        }
        AppState.prefs(this).edit()
                .putBoolean("guide_prompted", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("新手新手向导")
                .setMessage("每步只做一件事：有没有源码、"
                        + "有没有网址名字、启动、必要设置、"
                        + "让别人打开、进后台、备份。\n\n"
                        + "做好的会自动跳过，中途退出下次接着走。")
                .setPositiveButton("现在开始", (d, w) -> openGuide())
                .setNegativeButton("以后再说", null)
                .show();
    }

    private GuideCore.State loadGuideState() {
        return GuideCore.State.decode(
                AppState.safeInt(this, "guide_index", 0),
                AppState.safeString(this, "guide_done", ""),
                AppState.safeString(this, "guide_skipped", ""),
                AppState.safeBoolean(this, "guide_finished", false));
    }

    private void saveGuideState() {
        if (guideState == null) return;
        AppState.prefs(this).edit()
                .putInt("guide_index", guideState.index)
                .putString("guide_done", guideState.encodeDone())
                .putString("guide_skipped", guideState.encodeSkipped())
                .putBoolean("guide_finished", guideState.finished)
                .apply();
        refreshGuideEntry();
    }

    private GuideCore.Facts guideFacts() {
        GuideCore.Facts f = new GuideCore.Facts();
        SiteStore.Site site = currentSiteCached();
        f.hasSite = hasRealSite(site);
        f.hasDomain = "custom".equals(AppState.domainMode(this))
                && !AppState.customDomain(this).trim().isEmpty();
        f.running = ServerService.isRunning();
        f.setupDone = setupDoneStates();
        f.publicOn = ServerService.tunnelState()
                == ServerService.TunnelState.ON;
        f.adminReady = hasAdminCreds(site);
        f.hasBackup = site != null
                && store.latestSnapshot(site.id) != null;
        return f;
    }

    /** Open the guide: 3-second opening screen, then the first
        unsettled question (settled steps auto-skip). */
    private void openGuide() {
        guideState = loadGuideState();
        GuideCore.Facts f = guideFacts();
        if (!guideState.finished) {
            guideState.index = guideState.nextUnsettled(
                    guideState.index, f);
            saveGuideState();
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setTag("guide-box");
        box.setPadding(dp(24), dp(24), dp(24), dp(16));
        ScrollView guideScroll = new ScrollView(this);
        guideScroll.addView(box);
        guideDialog = new AlertDialog.Builder(this)
                .setView(guideScroll)
                .setCancelable(true)
                .create();
        guideDialog.setOnCancelListener(d -> {
            saveGuideState();
            UiKit.toast(this, "进度已保存，下次点「新手新手向导」接着走。");
        });
        guideDialog.show();
        renderGuideIntro(box, 3);
    }

    /**
     * v2.10: no countdown splash. The guide opens on a plain intro
     * with one 开始 button, so the shortcut lands on the function
     * itself (the old 3-second colored countdown was exactly the
     * kind of decoration the user asked to remove).
     */
    private void renderGuideIntro(LinearLayout box, int secondsLeft) {
        if (guideDialog == null || !guideDialog.isShowing()) return;
        box.removeAllViews();
        TextView title = UiKit.label(this, GuideCore.INTRO_LINES[0],
                20, true, UiKit.textPrimary(this));
        box.addView(title);
        for (int i = 1; i < GuideCore.INTRO_LINES.length; i++) {
            TextView line = UiKit.label(this, GuideCore.INTRO_LINES[i],
                    14.5f, false, UiKit.textMuted(this));
            line.setPadding(0, dp(8), 0, 0);
            box.addView(line);
        }
        TextView progress = UiKit.label(this,
                guideState.progressText(guideFacts()),
                13.5f, false, UiKit.textMuted(this));
        progress.setPadding(0, dp(14), 0, 0);
        box.addView(progress);
        Button nowBtn = UiKit.smallButton(this,
                guideState.index > 0 ? "继续向导" : "开始向导");
        nowBtn.setOnClickListener(v -> renderGuideStep(box));
        box.addView(nowBtn);
    }

    /** After returning from system settings / other screens, if the
        current question is now settled, check it and move on. */
    private void guideAdvanceIfSettled() {
        if (guideState == null) guideState = loadGuideState();
        GuideCore.Facts f = guideFacts();
        GuideCore.Step cur = GuideCore.STEPS[guideState.index];
        if (cur != GuideCore.Step.DONE
                && guideState.isSettled(cur, f)
                && !guideState.skipped.contains(cur)) {
            UiKit.toast(this, "✓ " + cur.title + "，已完成。");
            guideState.completeCurrent(f);
            saveGuideState();
        }
        if (guideDialog != null && guideDialog.isShowing()) {
            android.view.View decor = guideDialog.getWindow()
                    .getDecorView();
            LinearLayout box = findGuideBox(decor);
            if (box != null) renderGuideStep(box);
        }
    }

    private LinearLayout findGuideBox(android.view.View v) {
        if (v instanceof LinearLayout
                && "guide-box".equals(v.getTag())) {
            return (LinearLayout) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                LinearLayout r = findGuideBox(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private void renderGuideStep(LinearLayout box) {
        if (guideDialog == null || !guideDialog.isShowing()) return;
        box.setTag("guide-box");
        if (guideState == null) guideState = loadGuideState();
        GuideCore.Facts f = guideFacts();
        GuideCore.Step step = GuideCore.STEPS[guideState.index];
        boolean settled = step != GuideCore.Step.DONE
                && guideState.isSettled(step, f);
        box.removeAllViews();

        // Progress bar: settled share of the 12 work steps.
        LinearLayout barOuter = new LinearLayout(this);
        barOuter.setOrientation(LinearLayout.HORIZONTAL);
        barOuter.setBackground(UiKit.solid(
                UiKit.surfaceMuted(this), dp(4)));
        barOuter.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));
        View barFill = new View(this);
        barFill.setBackground(UiKit.solid(UiKit.accent(this), dp(4)));
        int settledN = guideState.settledCount(f);
        barFill.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT,
                guideState.workStepCount() == 0 ? 0
                        : (float) settledN
                                / guideState.workStepCount()));
        View barRest = new View(this);
        barRest.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT,
                1f - (guideState.workStepCount() == 0 ? 0
                        : (float) settledN
                                / guideState.workStepCount())));
        barOuter.addView(barFill);
        barOuter.addView(barRest);
        box.addView(barOuter);
        TextView prog = UiKit.label(this,
                guideState.progressText(f)
                        + (settled ? " · 这一项已完成 ✓" : ""),
                12.5f, false, UiKit.textMuted(this));
        prog.setPadding(0, dp(8), 0, 0);
        box.addView(prog);

        TextView kicker = UiKit.label(this, step.kicker, 13, true,
                UiKit.accentBlue(this));
        kicker.setPadding(0, dp(16), 0, 0);
        box.addView(kicker);
        TextView title = UiKit.label(this, step.title, 24, true,
                UiKit.textPrimary(this));
        title.setPadding(0, dp(6), 0, 0);
        title.setLineSpacing(0, 1.25f);
        box.addView(title);
        TextView body = UiKit.label(this, guideStepBody(step, f),
                15.5f, false, UiKit.textMuted(this));
        body.setPadding(0, dp(10), 0, dp(6));
        body.setLineSpacing(0, 1.45f);
        box.addView(body);

        if (step == GuideCore.Step.DONE) {
            SiteStore.Site site = currentSiteCached();
            for (String line : GuideCore.summaryLines(f,
                    ServerService.tunnelUrl(),
                    site == null ? "" : site.name)) {
                TextView tv = UiKit.label(this, line, 14.5f, false,
                        UiKit.textPrimary(this));
                tv.setPadding(0, dp(6), 0, 0);
                tv.setTextIsSelectable(true);
                box.addView(tv);
            }
        }

        Button primary = UiKit.bigButton(this, step.primary,
                Color.parseColor("#1565C0"));
        primary.setOnClickListener(v -> guidePrimary(box, step));
        box.addView(primary);
        if (!step.secondary.isEmpty()) {
            Button secondary = UiKit.secondaryBigButton(this,
                    step.secondary);
            secondary.setOnClickListener(
                    v -> guideSecondary(box, step));
            box.addView(secondary);
        }
        if (settled) {
            Button next = UiKit.secondaryBigButton(this, "下一题");
            next.setOnClickListener(v -> {
                guideState.completeCurrent(guideFacts());
                saveGuideState();
                renderGuideStep(box);
            });
            box.addView(next);
        }

        LinearLayout navRow = UiKit.row(this);
        if (guideState.index > 0) {
            Button backBtn = UiKit.smallButton(this, "上一步");
            backBtn.setOnClickListener(v -> {
                guideState.back();
                saveGuideState();
                renderGuideStep(box);
            });
            navRow.addView(backBtn);
        }
        if (step != GuideCore.Step.DONE) {
            Button skipBtn = UiKit.smallButton(this, "跳过这步");
            skipBtn.setOnClickListener(v -> {
                guideState.skipCurrent(guideFacts());
                saveGuideState();
                renderGuideStep(box);
            });
            navRow.addView(skipBtn);
        }
        Button exitBtn = UiKit.smallButton(this, "先退出");
        exitBtn.setOnClickListener(v -> {
            saveGuideState();
            guideDialog.dismiss();
            UiKit.toast(this, "进度已保存，下次点「新手新手向导」接着走。");
        });
        navRow.addView(exitBtn);
        box.addView(navRow);
    }

    private String guideStepBody(GuideCore.Step step, GuideCore.Facts f) {
        switch (step) {
            case PUBLIC:
                if (f.publicOn) {
                    return "网址已生成：" + ServerService.tunnelUrl()
                            + "\n复制发给别人，对方用浏览器就能打开。"
                            + "手机要一直开机、联网。";
                }
                return step.body;
            default:
                SetupCore.Item item = step.setupItem();
                if (item != null) {
                    return item.title + "。\n" + item.why
                            + "\n点「去设置」开好，回来会自动打勾"
                            + "并进入下一步。";
                }
                return step.body;
        }
    }

    private void guideCompleteAndNext(LinearLayout box) {
        guideState.completeCurrent(guideFacts());
        saveGuideState();
        renderGuideStep(box);
    }

    private void guidePrimary(LinearLayout box, GuideCore.Step step) {
        switch (step) {
            case SOURCE:
                guideDialog.dismiss();
                pickZip(null);
                UiKit.toast(this, "选好源码 zip 放进来后，"
                        + "回工作台点「新手新手向导」接着走。");
                break;
            case DOMAIN:
                guideDialog.dismiss();
                goAdvanced(3);
                UiKit.toast(this, "在这里配固定网址。配好后回工作台，"
                        + "点「新手新手向导」接着走。");
                break;
            case START:
                if (ServerService.isRunning()) {
                    guideCompleteAndNext(box);
                } else {
                    startSitePlain();
                    handler.postDelayed(() -> {
                        if (alive() && guideDialog != null
                                && guideDialog.isShowing()) {
                            guideAdvanceIfSettled();
                        }
                    }, 2500);
                    UiKit.toast(this, "正在启动，稍等几秒…");
                }
                break;
            case SETUP_BATTERY:
            case SETUP_NOTIFICATION:
            case SETUP_AUTOSTART:
            case SETUP_WAKE:
                openSetupItem(step.setupItem());
                if (step == GuideCore.Step.SETUP_WAKE) {
                    handler.postDelayed(() -> {
                        if (alive() && guideDialog != null
                                && guideDialog.isShowing()) {
                            guideAdvanceIfSettled();
                        }
                    }, 600);
                }
                break;
            case PUBLIC:
                if (ServerService.tunnelState()
                        == ServerService.TunnelState.ON) {
                    copyEasyAddress();
                } else if (ServerService.tunnelState()
                        == ServerService.TunnelState.CONNECTING) {
                    UiKit.toast(this, "网址正在生成，稍等几秒…");
                } else if (!ServerService.isRunning()) {
                    UiKit.toast(this, "网站还没启动，先回上一步启动。");
                } else {
                    togglePublicAccess();
                    handler.postDelayed(() -> {
                        if (alive() && guideDialog != null
                                && guideDialog.isShowing()) {
                            guideAdvanceIfSettled();
                        }
                    }, 3000);
                }
                break;
            case ADMIN: {
                SiteStore.Site site = currentSiteCached();
                if (site == null) {
                    UiKit.toast(this, "还没有网站，先回第一步。");
                } else {
                    guideDialog.dismiss();
                    openSiteAdmin(site);
                    UiKit.toast(this, "看完后台回来，"
                            + "点「新手新手向导」接着走。");
                }
                break;
            }
            case BACKUP: {
                SiteStore.Site site = currentSiteCached();
                if (site == null) {
                    UiKit.toast(this, "还没有网站，先回第一步。");
                } else {
                    guideDialog.dismiss();
                    showBackupDialog(site);
                    UiKit.toast(this, "导出整站备份存好后，"
                            + "回来点「新手新手向导」看汇总。");
                }
                break;
            }
            case DONE:
            default:
                guideState.finished = true;
                saveGuideState();
                guideDialog.dismiss();
                showTab(EasyCore.TAB_HOME);
                break;
        }
    }

    private void guideSecondary(LinearLayout box, GuideCore.Step step) {
        switch (step) {
            case SOURCE:
                installBundledTemplate(box);
                break;
            case DOMAIN:
                UiKit.toast(this, "好，先用免费生成的网址，"
                        + "第 9 步会生成。");
                guideCompleteAndNext(box);
                break;
            case PUBLIC:
                copyEasyAddress();
                break;
            case ADMIN: {
                SiteStore.Site site = currentSiteCached();
                if (site == null) {
                    UiKit.toast(this, "还没有网站，先回第一步。");
                } else {
                    showAdminSettings(site, () -> {
                        if (guideDialog != null
                                && guideDialog.isShowing()) {
                            guideAdvanceIfSettled();
                        }
                    });
                }
                break;
            }
            case DONE:
                guideState.restart();
                saveGuideState();
                renderGuideStep(box);
                break;
            default:
                break;
        }
    }

    /** No source? Install the built-in blank PHP template.
     *  v6.5.5: the old bundled faka template asset was removed in
     *  v6.0.0, so this entry always failed. Generate the same
     *  blank PHP template the template centre uses instead; no
     *  asset file is needed and nothing can go missing. */
    private void installBundledTemplate(LinearLayout box) {
        UiKit.toast(this, "正在装空白 PHP 网站模板，稍等…");
        new Thread(() -> {
            String msg = CapabilityRunner.deployBlankTemplate(this, true);
            boolean ok = msg != null && msg.startsWith("模板装好了");
            if (ok) {
                AppState.prefs(this).edit()
                        .putBoolean("easyHasSite", true).apply();
                AppState.appendLog(this,
                        "向导装好空白 PHP 网站模板");
            }
            runOnUiThread(() -> {
                if (!alive()) return;
                if (!ok) {
                    if (AutoShopUi.onDeployFailed(this,
                            "空白 PHP 网站模板没装上")) {
                        return;
                    }
                    UiKit.toast(this, EasyCore.errorText(
                            "模板没装上",
                            "点「有，上传源码 zip」自己选源码，"
                                    + "或者稍后再试。"));
                    return;
                }
                refreshAll();
                if (AutoShopUi.onDeployDone(this)) {
                    showTab(EasyCore.TAB_HOME);
                    return;
                }
                UiKit.toast(this, "空白 PHP 网站模板装好了，"
                        + "不用填任何设置。");
                if (guideDialog != null
                        && guideDialog.isShowing()) {
                    guideCompleteAndNext(box);
                }
            });
        }, "guide-template").start();
    }

    // EASY-UI-END

    // ---- v2.6.5: in-app update flow (dialogs; logic in
    // core/UpdateCore, network/file/install in UpdateManager) ----

    /** Deep link phoneserver://update or the notification tap:
     *  check right away against the built-in address. v2.10.2:
     *  any address parameter on the link is ignored, so a link
     *  cannot redirect updates to another source. */
    private void handleUpdateIntent(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null) {
            if (UpdateCore.isUpdateDeepLink(data.toString())) {
                UiKit.toast(this, UpdateCore.checkingText());
                checkForUpdate(true);
                return;
            }
            if ("phoneserver".equals(data.getScheme())) {
                UiKit.toast(this, "这个链接不对或已过期，"
                        + "让我重新发一个。");
                return;
            }
        }
        if (intent.getBooleanExtra(
                UpdateManager.EXTRA_OPEN_UPDATE, false)) {
            intent.removeExtra(UpdateManager.EXTRA_OPEN_UPDATE);
            if (downloadedUpdateApk != null
                    && downloadedUpdateApk.isFile()
                    && pendingUpdateManifest != null) {
                showInstallReadyDialog();
            } else {
                checkForUpdate(true);
            }
        }
    }

    private void checkForUpdate(boolean manual) {
        String url = UpdateManager.manifestUrl(this);
        if (url == null || url.isEmpty()) {
            if (!manual) return;
            new AlertDialog.Builder(this)
                    .setTitle("检查更新")
                    .setMessage(UpdateCore.currentVersionText(
                            UpdateManager.currentVersionName(this),
                            UpdateManager.currentVersionCode(this))
                            + "\n\n" + UpdateCore.noManifestUrlText())
                    .setPositiveButton("打开更新设置",
                            (d, w) -> showUpdateSettings())
                    .setNegativeButton("知道了", null)
                    .show();
            return;
        }
        if (manual) UiKit.toast(this, UpdateCore.checkingText());
        UpdateManager.check(this, url, (manifest, decision, error) ->
                handler.post(() -> {
                    if (!alive()) return;
                    if (error != null) {
                        if (!manual) return;
                        new AlertDialog.Builder(this)
                                .setTitle("检查更新没成功")
                                .setMessage(error)
                                .setPositiveButton("再试一次",
                                        (d, w) -> checkForUpdate(true))
                                .setNeutralButton("更新设置",
                                        (d, w) -> showUpdateSettings())
                                .setNegativeButton("关闭", null)
                                .show();
                        return;
                    }
                    if (decision == UpdateCore.Decision.UP_TO_DATE) {
                        AppState.prefs(this).edit().remove(
                                "update_available_code").apply();
                        refreshUpdateBadge();
                        if (!manual) return;
                        new AlertDialog.Builder(this)
                                .setTitle("检查更新")
                                .setMessage(UpdateCore.upToDateText(
                                        UpdateManager
                                                .currentVersionName(this)))
                                .setPositiveButton("好了", null)
                                .show();
                        return;
                    }
                    pendingUpdateManifest = manifest;
                    AppState.prefs(this).edit().putInt(
                            "update_available_code",
                            manifest.versionCode).apply();
                    refreshUpdateBadge();
                    showUpdateAvailableDialog(manifest, decision);
                }));
    }

    private void showUpdateAvailableDialog(
            UpdateCore.Manifest manifest,
            UpdateCore.Decision decision) {
        String body = UpdateCore.updateAvailableBody(manifest,
                UpdateManager.currentVersionName(this));
        if (decision == UpdateCore.Decision.UPDATE_FORCED) {
            body += "\n\n你现在的版本比较旧，这次建议直接更新。";
        }
        if (UpdateManager.wifiOnly(this)
                && !UpdateManager.onWifi(this)) {
            body += "\n\n提醒：你设置了只用 Wi-Fi 下载，"
                    + "现在没连 Wi-Fi，点下载会先让你确认用流量。";
        }
        if (!UpdateManager.canInstall(this)) {
            body += "\n\n" + UpdateCore.installPermissionText();
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(UpdateCore.updateAvailableTitle(manifest))
                .setMessage(body)
                .setPositiveButton("下载并安装",
                        (d, w) -> confirmUpdateDownload(manifest));
        if (decision == UpdateCore.Decision.UPDATE_FORCED) {
            builder.setNegativeButton("先不更新", null);
        } else {
            builder.setNegativeButton("以后再说", null);
        }
        builder.show();
    }

    private void confirmUpdateDownload(UpdateCore.Manifest manifest) {
        pendingUpdateManifest = manifest;
        if (!UpdateManager.canInstall(this)) {
            awaitingInstallPermission = true;
            new AlertDialog.Builder(this)
                    .setTitle("先允许安装新版本")
                    .setMessage(UpdateCore.installPermissionText())
                    .setPositiveButton("去允许", (d, w) -> {
                        try {
                            startActivity(UpdateManager
                                    .installPermissionIntent(this));
                        } catch (Exception e) {
                            UiKit.toast(this, "打不开那个设置页面，"
                                    + "请到手机设置里搜「安装未知应用」，"
                                    + "允许 VEYR Server。");
                        }
                    })
                    .setNegativeButton("先不更新", (d, w) ->
                            awaitingInstallPermission = false)
                    .show();
            return;
        }
        if (UpdateManager.wifiOnly(this)
                && !UpdateManager.onWifi(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("现在没连 Wi-Fi")
                    .setMessage("你设置了只用 Wi-Fi 下载更新。"
                            + "新版本约 "
                            + UpdateCore.formatSize(manifest.size)
                            + "，用流量下载会消耗流量。继续吗？")
                    .setPositiveButton("用流量下载",
                            (d, w) -> startUpdateDownload(manifest))
                    .setNegativeButton("等连上 Wi-Fi", null)
                    .show();
            return;
        }
        startUpdateDownload(manifest);
    }

    /** Snapshot the site first, then background download with a
     *  progress dialog the user may dismiss (notification keeps
     *  showing progress; completion notifies + offers install). */
    private void startUpdateDownload(UpdateCore.Manifest manifest) {
        if (UpdateManager.isDownloading()) {
            UiKit.toast(this, "已经在下载了，看通知栏进度。");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(8));
        updateProgressText = UiKit.label(this,
                "正在先备份你的网站…", 15, false,
                UiKit.textPrimary(this));
        box.addView(updateProgressText);
        updateProgressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        updateProgressBar.setMax(100);
        updateProgressBar.setIndeterminate(true);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(14);
        updateProgressBar.setLayoutParams(barLp);
        box.addView(updateProgressBar);
        updateProgressDialog = new AlertDialog.Builder(this)
                .setTitle("更新到 v" + manifest.versionName)
                .setView(box)
                .setPositiveButton("后台下载", null)
                .setNegativeButton("取消下载", (d, w) ->
                        UpdateManager.cancelDownload())
                .setCancelable(false)
                .create();
        updateProgressDialog.show();

        new Thread(() -> {
            String snapshotText =
                    UpdateManager.snapshotBeforeUpdate(this);
            handler.post(() -> {
                if (!alive()) return;
                if (updateProgressText != null) {
                    updateProgressText.setText(snapshotText
                            + "\n\n开始下载新版本…");
                }
            });
            UpdateManager.download(this, manifest,
                    new UpdateManager.DownloadListener() {
                        @Override
                        public void onProgress(int percent, long done,
                                               long total) {
                            handler.post(() -> {
                                if (!alive()) return;
                                if (updateProgressBar != null) {
                                    updateProgressBar
                                            .setIndeterminate(
                                                    percent < 0);
                                    if (percent >= 0) {
                                        updateProgressBar
                                                .setProgress(percent);
                                    }
                                }
                                if (updateProgressText != null) {
                                    updateProgressText.setText(
                                            UpdateCore.downloadingText(
                                                    percent, done,
                                                    total)
                                            + "\n下完会自动检查文件，"
                                            + "没问题就弹出安装。");
                                }
                            });
                        }

                        @Override
                        public void onStatus(String text) {
                            handler.post(() -> {
                                if (!alive()) return;
                                if (updateProgressText != null) {
                                    updateProgressText.setText(text);
                                }
                            });
                        }

                        @Override
                        public void onDone(java.io.File apk,
                                           boolean verified,
                                           String error) {
                            handler.post(() -> {
                                if (updateProgressDialog != null
                                        && updateProgressDialog
                                                .isShowing()) {
                                    updateProgressDialog.dismiss();
                                }
                                if (!alive()) return;
                                if (verified && apk != null) {
                                    downloadedUpdateApk = apk;
                                    pendingUpdateManifest = manifest;
                                    showInstallReadyDialog();
                                } else {
                                    new AlertDialog.Builder(
                                            MainActivity.this)
                                            .setTitle("下载没完成")
                                            .setMessage(error == null
                                                    ? "稍后再试一次，"
                                                            + "会接着下。"
                                                    : error)
                                            .setPositiveButton(
                                                    "继续下载",
                                                    (d, w) ->
                                                            startUpdateDownload(
                                                                    manifest))
                                            .setNegativeButton(
                                                    "关闭", null)
                                            .show();
                                }
                            });
                        }
                    });
        }, "update-snapshot").start();
    }

    private void showInstallReadyDialog() {
        String ver = pendingUpdateManifest == null ? ""
                : pendingUpdateManifest.versionName;
        new AlertDialog.Builder(this)
                .setTitle("新版本下载好了")
                .setMessage("v" + ver + " 已下载并检查通过。"
                        + "点「安装新版本」，手机会弹出安装确认，"
                        + "再点「安装」就行。网站、商品、订单都在，"
                        + "不用重新上传；更新前也已自动备份。")
                .setPositiveButton("安装新版本", (d, w) -> {
                    if (downloadedUpdateApk != null
                            && !UpdateManager.install(this,
                                    downloadedUpdateApk)) {
                        UiKit.toast(this, "打不开安装页面，"
                                + "请确认已允许本应用安装新版本。");
                    }
                })
                .setNegativeButton("稍后安装", null)
                .show();
    }

    /**
     * Update settings (v2.10.2): current version + two switches
     * only. The update address used to be shown here in plain
     * text and editable; the user asked for that entry to be
     * removed entirely so other installers can neither see nor
     * change where updates come from.
     */
    private void showUpdateSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(12), dp(24), dp(4));
        TextView intro = UiKit.label(this,
                UpdateCore.currentVersionText(
                        UpdateManager.currentVersionName(this),
                        UpdateManager.currentVersionCode(this))
                        + "\n有新版本时 APP 会通知你，点开就能"
                        + "在 APP 里下载安装，网站和数据都在，"
                        + "不用自己找安装包。",
                14, false, UiKit.textMuted(this));
        intro.setLineSpacing(0, 1.35f);
        box.addView(intro);
        Switch autoSwitch = new Switch(this);
        autoSwitch.setText("每天自动检查新版本（有新版通知我）");
        autoSwitch.setChecked(UpdateManager.autoCheck(this));
        autoSwitch.setPadding(0, dp(14), 0, 0);
        box.addView(autoSwitch);
        Switch wifiSwitch = new Switch(this);
        wifiSwitch.setText("只用 Wi-Fi 下载更新（省流量）");
        wifiSwitch.setChecked(UpdateManager.wifiOnly(this));
        wifiSwitch.setPadding(0, dp(10), 0, 0);
        box.addView(wifiSwitch);

        new AlertDialog.Builder(this)
                .setTitle("更新设置")
                .setView(box)
                .setPositiveButton("保存并检查", (d, w) -> {
                    saveUpdateSettings(autoSwitch, wifiSwitch);
                    checkForUpdate(true);
                })
                .setNeutralButton("只保存", (d, w) -> {
                    saveUpdateSettings(autoSwitch, wifiSwitch);
                    UiKit.toast(this, "更新设置已保存。");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveUpdateSettings(Switch autoSwitch,
                                    Switch wifiSwitch) {
        UpdateManager.setAutoCheck(this, autoSwitch.isChecked());
        UpdateManager.setWifiOnly(this, wifiSwitch.isChecked());
        refreshUpdateCards();
    }


    private LinearLayout statBox(String caption) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(6), dp(10), dp(6), dp(10));
        box.setBackground(UiKit.solid(UiKit.surfaceMuted(this), dp(10)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(8);
        box.setLayoutParams(lp);
        TextView val = UiKit.label(this, "—", 16, true, UiKit.textPrimary(this));
        val.setGravity(Gravity.CENTER);
        box.addView(val);
        TextView cap = UiKit.label(this, caption, 11.5f, false, UiKit.textMuted(this));
        cap.setGravity(Gravity.CENTER);
        cap.setPadding(0, dp(2), 0, 0);
        box.addView(cap);
        box.setTag(val);
        return box;
    }

    private void buildMonitorPanel(LinearLayout root) {
        monitorCenterUi = new MonitorCenterUi(this,
                new MonitorCenterUi.Nav() {
            @Override public void logs() {
                showTabSub(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore
                                .MONITOR_LOGS);
            }
            @Override public void runtime() {
                showTabSub(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore
                                .MONITOR_RUNTIME);
            }
            @Override public void files() {
                showTabSub(EasyCore.TAB_MONITOR,
                        com.phoneserver.app.core.SubTabCore
                                .MONITOR_FILES);
            }
            @Override public void ai() {
                showTab(EasyCore.TAB_AI);
            }
            @Override public void capability() {
                showSubPage(EasyCore.PANEL_CAPABILITY);
            }
        });
        monitorCenterUi.build(root);
    }

    private void refreshMonitorPage() {
        if (monitorCenterUi != null) monitorCenterUi.refresh();
    }

    private void buildServerPanel(LinearLayout root) {
        // ---- Hero dashboard card ----
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(16), dp(16), dp(16), dp(16));
        hero.setBackground(UiKit.glass(this, 14));
        hero.setElevation(0);
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        heroLp.topMargin = dp(10);
        hero.setLayoutParams(heroLp);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new UiKit.PulseDot(this);
        statusRow.addView(statusDot);
        statusText = UiKit.label(this, "已停止", 18, true, UiKit.textPrimary(this));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = dp(8);
        statusText.setLayoutParams(stLp);
        statusRow.addView(statusText);
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                0, 1, 1f));
        statusRow.addView(spacer);
        statusRow.addView(UiKit.chip(this, "同一 Wi-Fi + 别人也能打开", UiKit.textMuted(this)));
        hero.addView(statusRow);

        currentSiteText = UiKit.label(this, "", 13, false,
                UiKit.textMuted(this));
        currentSiteText.setPadding(0, dp(8), 0, 0);
        hero.addView(currentSiteText);

        LinearLayout statsRow = new LinearLayout(this);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(16);
        statsRow.setLayoutParams(srLp);
        LinearLayout upBox = statBox("运行时长");
        LinearLayout reqBox = statBox("今日/总外部访问");
        LinearLayout bytesBox = statBox("已发送");
        ((LinearLayout.LayoutParams) bytesBox.getLayoutParams()).rightMargin = 0;
        uptimeVal = (TextView) upBox.getTag();
        requestsVal = (TextView) reqBox.getTag();
        requestsVal.setTextSize(13);
        bytesVal = (TextView) bytesBox.getTag();
        statsRow.addView(upBox);
        statsRow.addView(reqBox);
        statsRow.addView(bytesBox);
        hero.addView(statsRow);

        statsText = UiKit.label(this, "", 12.5f, false,
                UiKit.textMuted(this));
        statsText.setPadding(0, dp(8), 0, 0);
        hero.addView(statsText);
        root.addView(hero);

        // Primary actions
        startStopBtn = UiKit.bigButton(this, "启动网站",
                Color.parseColor("#1565C0"));
        startStopBtn.setOnClickListener(v -> toggleServer());
        root.addView(startStopBtn);
        Button uploadBtn = UiKit.bigButton(this, "上传源码 zip",
                Color.parseColor("#2E7D32"));
        uploadBtn.setOnClickListener(v -> pickZip(null));
        root.addView(uploadBtn);
        Button sampleBtn = UiKit.smallButton(this, "先用示例网站试试");
        sampleBtn.setOnClickListener(v -> useSampleSite());
        LinearLayout sampleRow = UiKit.row(this);
        sampleRow.setGravity(Gravity.CENTER_HORIZONTAL);
        sampleRow.addView(sampleBtn);
        root.addView(sampleRow);

        // ---- Address card ----
        LinearLayout addrCard = UiKit.card(this, root, "网站网址");
        UiKit.help(this, addrCard, "server-address",
                "本机地址是这台手机自己打开用的；局域网地址给同一 Wi-Fi "
                + "下的电脑/手机打开。打不开或空白时点下面的「本机自检」，"
                + "它会告诉你服务器和 PHP 哪一步出了问题。");
        addrCard.addView(addressBlock("这台手机自己打开的网址", true));
        addrCard.addView(addressBlock("同一 Wi-Fi 的人打开的网址", false));
        LinearLayout addrRow = UiKit.row(this);
        Button copyBtn = UiKit.smallButton(this, "复制网址");
        copyBtn.setOnClickListener(v -> copyAddress());
        Button openBtn = UiKit.smallButton(this, "自己先看看");
        openBtn.setOnClickListener(v -> openInBrowser());
        Button restartBtn = UiKit.smallButton(this, "重新启动网站");
        restartBtn.setOnClickListener(v -> {
            saveSettingsFromUi();
            ServerService.restart(this);
            UiKit.toast(this, "正在重新启动网站…");
        });
        addrRow.addView(copyBtn);
        addrRow.addView(openBtn);
        addrRow.addView(restartBtn);
        addrCard.addView(addrRow);
        Button selfCheckBtn = UiKit.smallButton(this,
                "打不开或空白？检查一下");
        selfCheckBtn.setOnClickListener(v -> runSelfCheck());
        addrCard.addView(selfCheckBtn);
        // v2.5.3: straight into the current site's own admin.
        // v2.5.5: plus 后台设置 for the auto-login account.
        LinearLayout adminRow = UiKit.row(this);
        Button adminBtn = UiKit.smallButton(this, "进入网站后台");
        adminBtn.setOnClickListener(v -> openSiteAdmin(currentSiteCached()));
        adminBtn.setOnLongClickListener(v -> {
            SiteStore.Site s = currentSiteCached();
            if (s != null) showAdminSettings(s, null);
            return true;
        });
        Button adminSetBtn = UiKit.smallButton(this, "后台设置");
        adminSetBtn.setOnClickListener(v -> {
            SiteStore.Site s = currentSiteCached();
            if (s == null) {
                UiKit.toast(this, "还没有网站，先上传源码 zip。");
            } else {
                showAdminSettings(s, null);
            }
        });
        adminRow.addView(adminBtn);
        adminRow.addView(adminSetBtn);
        addrCard.addView(adminRow);

        // ---- Public access card ----
        LinearLayout publicCard = UiKit.card(this, root, "让别人也能打开（不用同一 Wi-Fi）");
        UiKit.riskHelp(this, publicCard, "server-public",
                "开启前建议设置访问密码。",
                "不用同一个 Wi-Fi：开启后生成外网网址，任何网络都能打开。"
                + "没有域名时先试访客直接进网站、无提示页的通道"
                + "（localhost.run、Cloudflare、tunnelmole、bore），"
                + "都连不上才用有提示页的 Serveo、Pinggy"
                + "（访客第一次会先看到英文提示页，点 Enter site 就能进，"
                + "这是免费通道的规定关不掉）；开启时会先给各条通道"
                + "测速选最快的，运行中会探活、断了自动换、快到期提前换新网址；"
                + "免费通道服务器在国外，慢的时候关掉 VPN、换 Wi-Fi/流量对比；"
                + "有自己的域名去「域名」页配置固定网址，固定网址没有提示页。"
                + "开启前强烈建议设置访问密码。");
        LinearLayout pubStatusRow = UiKit.row(this);
        publicDot = new UiKit.PulseDot(this);
        pubStatusRow.addView(publicDot);
        publicStatusText = UiKit.label(this, "未开启", 17, true,
                UiKit.textMuted(this));
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.leftMargin = dp(6);
        publicStatusText.setLayoutParams(psLp);
        pubStatusRow.addView(publicStatusText);
        publicCard.addView(pubStatusRow);
        publicUrlText = UiKit.label(this, "", 14.5f, true, UiKit.accentBlue(this));
        publicUrlText.setTextIsSelectable(true);
        UiKit.styleAddress(this, publicUrlText);
        publicCard.addView(publicUrlText);
        publicToggleBtn = UiKit.bigButton(this, "让别人也能打开",
                Color.parseColor("#EF6C00"));
        publicToggleBtn.setOnClickListener(v -> togglePublicAccess());
        publicCard.addView(publicToggleBtn);
        LinearLayout publicRow = UiKit.row(this);
        Button copyPublicBtn = UiKit.smallButton(this, "复制网址");
        copyPublicBtn.setOnClickListener(v -> copyPublicAddress());
        Button sharePublicBtn = UiKit.smallButton(this, "发给别人");
        sharePublicBtn.setOnClickListener(v -> sharePublicAddress());
        Button domainBtn = UiKit.smallButton(this, "固定网址设置");
        domainBtn.setOnClickListener(v -> showTabSub(EasyCore.TAB_MY_SITES,
                    com.phoneserver.app.core.SubTabCore.SITES_DOMAIN));
        publicRow.addView(copyPublicBtn);
        publicRow.addView(sharePublicBtn);
        publicRow.addView(domainBtn);
        publicCard.addView(publicRow);
        publicSwitchBtn = UiKit.smallButton(this,
                "测速换最快（网址会变）");
        publicSwitchBtn.setOnClickListener(v -> switchPublicChannel());
        publicSwitchBtn.setVisibility(View.GONE);
        publicCard.addView(publicSwitchBtn);
        Button diagBtn = UiKit.smallButton(this,
                "连不上？检查一下卡在哪");
        diagBtn.setOnClickListener(v -> runTunnelDiag());
        publicCard.addView(diagBtn);

        // ---- Settings card ----
        LinearLayout settingsCard = UiKit.card(this, root, "网站设置（一般不用改）");
        settingsCard.addView(UiKit.label(this, "网址后面的数字（端口，一般不用改，比如 8080）",
                14, false, UiKit.textMuted(this)));
        portEdit = new EditText(this);
        portEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        portEdit.setText(String.valueOf(AppState.port(this)));
        settingsCard.addView(portEdit);
        settingsCard.addView(UiKit.label(this,
                "访问密码（留空 = 不用密码；每个网站也能单独设，在「站点」页）",
                14, false, UiKit.textMuted(this)));
        passwordEdit = new EditText(this);
        passwordEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passwordEdit.setText(AppState.password(this));
        passwordEdit.setHint("不填则知道地址的人都能打开（外网尤其建议设置）");
        UiKit.addSecretEye(this, passwordEdit);
        settingsCard.addView(passwordEdit);
        localhostSwitch = addSwitch(settingsCard,
                "只让这台手机打开（更安全，别人打不开）", AppState.localhostOnly(this));
        listingSwitch = addSwitch(settingsCard,
                "没有首页时列出文件（目录列表）", AppState.directoryListing(this));
        autostartSwitch = addSwitch(settingsCard,
                "开机自动启动网站（重启手机后自己恢复）", AppState.autostart(this));
        keepAwakeSwitch = addSwitch(settingsCard,
                "息屏也不睡（保持唤醒，更耗电）", AppState.keepAwake(this));
        Button saveBtn = UiKit.smallButton(this, "保存设置（重新启动后生效）");
        saveBtn.setOnClickListener(v -> {
            saveSettingsFromUi();
            UiKit.toast(this, "设置已保存。服务器运行中时，点「重启服务器」生效。");
            refreshStatus();
        });
        settingsCard.addView(saveBtn);
        Button batteryBtn = UiKit.smallButton(this, "电池优化设置");
        batteryBtn.setOnClickListener(v -> openBatterySettings());
        settingsCard.addView(batteryBtn);
        // v6.9.0 个人商城长期运行模式
        Switch longRunSwitch = addSwitch(settingsCard,
                "个人商城长期运行模式（PHP 2-3 进程/每日DB备份/每周完整备份/温度磁盘告警）",
                AppState.safeBoolean(this,
                        com.phoneserver.app.core.LongRunCore.PREF_MODE,
                        false));
        longRunSwitch.setOnCheckedChangeListener((v, checked) -> {
            AppState.prefs(this).edit().putBoolean(
                    com.phoneserver.app.core.LongRunCore.PREF_MODE,
                    checked).apply();
            UiKit.toast(this, checked
                    ? "长期运行模式已开，重启服务器后 PHP 进程数生效；"
                      + "请同时开开机自启并允许电池优化豁免。"
                    : "长期运行模式已关，重启服务器生效。");
            if (checked) BackupManager.maybeDailySnapshot(this);
        });
        Button workersBtn = UiKit.smallButton(this, "PHP 常驻进程："
                + com.phoneserver.app.core.LongRunCore.clampWorkers(
                        AppState.safeInt(this,
                                com.phoneserver.app.core.LongRunCore
                                        .PREF_WORKERS, 2))
                + " 个（点按切换 2/3）");
        workersBtn.setOnClickListener(v -> {
            int cur = com.phoneserver.app.core.LongRunCore
                    .clampWorkers(AppState.safeInt(this,
                            com.phoneserver.app.core.LongRunCore
                                    .PREF_WORKERS, 2));
            int next = cur == 2 ? 3 : 2;
            AppState.prefs(this).edit().putInt(
                    com.phoneserver.app.core.LongRunCore.PREF_WORKERS,
                    next).apply();
            workersBtn.setText("PHP 常驻进程：" + next
                    + " 个（点按切换 2/3）");
            UiKit.toast(this, "已设为 " + next
                    + " 个，重启服务器生效。商城慢可试 3 个，发热选 2 个。");
        });
        settingsCard.addView(workersBtn);
        Button longRunHealthBtn = UiKit.smallButton(this,
                "一键健康检查（长期运行）");
        longRunHealthBtn.setOnClickListener(v -> showLongRunHealth());
        settingsCard.addView(longRunHealthBtn);
        UiKit.help(this, settingsCard, "server-settings",
                "如果服务器经常自己停掉，请把「VEYR Server」设为不优化/允许后台运行。"
                + "不同品牌手机名字可能叫“自启动管理”“后台耗电管理”。");

        // ---- PHP runtime card ----
        LinearLayout phpCard = UiKit.card(this, root, "PHP（网站运行环境）");
        boolean phpReady = AppState.phpRuntimeAvailable(this);
        phpCard.addView(UiKit.label(this,
                phpReady ? "已内置 PHP " + PhpCgiCore.PHP_VERSION
                        + "，PHP 源码 zip 上传后启动就能直接运行"
                        : "这台手机的架构不支持 PHP 运行组件（只支持 64 位 ARM 手机）",
                15, true, UiKit.textPrimary(this)));
        UiKit.help(this, phpCard, "server-php-runtime",
                "已带扩展：" + PhpCgiCore.EXTENSIONS + "。"
                + PhpCgiCore.MISSING_EXTENSIONS + "。"
                + "需要 MySQL 的站点，APP 会自动在手机里启动数据库并建好库。"
                + "内存、上传上限、时区、OPcache、伪静态、定时任务都在「站点」页的"
                + "「PHP 设置」里按站点配置。常驻进程池让页面打开更快。"
                + "出于安全，exec/system 等执行系统命令的函数默认禁用。");
        Switch phpDebugSwitch = addSwitch(phpCard,
                "显示详细报错（调试模式，重新启动后生效；给别人用时请关掉）",
                AppState.phpDebug(this));
        phpDebugSwitch.setOnCheckedChangeListener((v, checked) -> {
            AppState.setPhpDebug(this, checked);
            UiKit.toast(this, checked
                    ? "调试模式已开，重启服务器后 PHP 报错会显示在页面上"
                    : "调试模式已关，重启服务器生效");
        });
        Button phpLogBtn = UiKit.smallButton(this, "查看出错记录");
        phpLogBtn.setOnClickListener(v -> showPhpErrorLog());
        phpCard.addView(phpLogBtn);
    }

    private void showPhpErrorLog() {
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
        String text;
        if (site == null) {
            text = "还没有当前站点。";
        } else {
            java.util.List<String> lines =
                    PhpCgiCore.readErrorLogTail(site.dataDir, 100);
            text = lines.isEmpty()
                    ? "还没有 PHP 错误记录。PHP 页面正常运行时这里是空的。"
                    : String.join("\n", lines);
        }
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setPadding(dp(20), dp(12), dp(20), dp(12));
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle("PHP 错误日志（最近 100 行）")
                .setView(sv)
                .setPositiveButton("知道了", null)
                .show();
    }

    private Switch addSwitch(LinearLayout parent, String text, boolean checked) {
        Switch sw = new Switch(this);
        sw.setText(text);
        sw.setChecked(checked);
        UiKit.styleSwitch(this, sw);
        parent.addView(sw);
        return sw;
    }


    /** One address block: small caption line, URL on its own line below
        so the port is never split across lines ("…:80\n80/"). */
    private LinearLayout addressBlock(String caption, boolean local) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(12), 0, 0);
        box.addView(UiKit.label(this, caption, 12.5f, false,
                UiKit.textMuted(this)));
        TextView url = UiKit.label(this, "", 14.5f, true,
                UiKit.accentBlue(this));
        url.setTextIsSelectable(true);
        UiKit.styleAddress(this, url);
        url.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        url.setHyphenationFrequency(
                android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        box.addView(url);
        if (local) localAddressText = url; else lanAddressText = url;
        return box;
    }

    private void buildSitesPanel(LinearLayout root) {
        // v2.7: site list lives above (easy sites); here only the
        // current site's settings, PHP settings and backup.
        TextView sec = UiKit.label(this, "当前网站的详细设置",
                15, true, UiKit.textPrimary(this));
        sec.setPadding(dp(4), dp(18), dp(4), 0);
        root.addView(sec);

        LinearLayout cfgCard = UiKit.card(this, root, "这个网站的设置");
        UiKit.help(this, cfgCard, "sites-settings",
                "保存后重启服务器生效。环境变量和数据库连接配置在「数据库」页管理。");
        cfgCard.addView(UiKit.label(this, "站点名称", 14, false, UiKit.textMuted(this)));
        siteNameEdit = new EditText(this);
        cfgCard.addView(siteNameEdit);
        // v4.2.0 网站图标: preview + source + manual upload/delete.
        cfgCard.addView(UiKit.label(this, "网站图标", 14, false,
                UiKit.textMuted(this)));
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);
        iconRow.setPadding(0, dp(8), 0, dp(4));
        siteIconPreview = new android.widget.ImageView(this);
        int previewSize = dp(56);
        siteIconPreview.setLayoutParams(new LinearLayout.LayoutParams(
                previewSize, previewSize));
        siteIconPreview.setScaleType(
                android.widget.ImageView.ScaleType.FIT_CENTER);
        siteIconPreview.setPadding(dp(5), dp(5), dp(5), dp(5));
        siteIconPreview.setBackground(UiKit.glass(this, 16));
        siteIconPreview.setContentDescription("当前网站图标");
        try {
            siteIconPreview.setImageDrawable(
                    getDrawable(R.mipmap.ic_launcher));
        } catch (Throwable ignored) { }
        iconRow.addView(siteIconPreview);
        LinearLayout iconTextCol = new LinearLayout(this);
        iconTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams iconTextLp =
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        iconTextLp.leftMargin = dp(12);
        iconTextCol.setLayoutParams(iconTextLp);
        siteIconStatusText = UiKit.label(this,
                "上传源码后会自动用网站自己的图标；没有的话可以"
                        + "手动上传一张，工作台中间和网站列表都会显示。",
                13, false, UiKit.textMuted(this));
        siteIconStatusText.setSingleLine(false);
        iconTextCol.addView(siteIconStatusText);
        LinearLayout iconBtnRow = UiKit.row(this);
        Button iconUploadBtn = UiKit.smallButton(this,
                "上传网站图标");
        iconUploadBtn.setOnClickListener(v -> {
            SiteStore.Site site =
                    store.loadSite(AppState.currentSiteId(this));
            pickSiteIcon(site);
        });
        siteIconDeleteBtn = UiKit.smallButton(this, "删除，恢复默认");
        siteIconDeleteBtn.setOnClickListener(v -> {
            SiteStore.Site site =
                    store.loadSite(AppState.currentSiteId(this));
            confirmDeleteSiteIcon(site);
        });
        iconBtnRow.addView(iconUploadBtn);
        iconBtnRow.addView(siteIconDeleteBtn);
        iconTextCol.addView(iconBtnRow);
        iconRow.addView(iconTextCol);
        cfgCard.addView(iconRow);
        cfgCard.addView(UiKit.label(this, "首页文件（留空自动找 index.html）",
                14, false, UiKit.textMuted(this)));
        indexFileEdit = new EditText(this);
        indexFileEdit.setHint("比如 index.html 或 home.html");
        cfgCard.addView(indexFileEdit);
        cfgCard.addView(UiKit.label(this, "自定义 404 页面文件",
                14, false, UiKit.textMuted(this)));
        custom404Edit = new EditText(this);
        custom404Edit.setHint("比如 404.html");
        cfgCard.addView(custom404Edit);
        spaSwitch = addSwitch(cfgCard,
                "单页应用模式（SPA：找不到的路径都打开首页，适合 Vue/React 打包站）", false);
        corsSwitch = addSwitch(cfgCard,
                "允许跨域访问（CORS：别的网站也能请求这个站点的接口/文件）", false);
        // v3.7.0 CORS warning: with this on, ANY website a
        // visitor opens can call this site's APIs from their
        // browser. Needed only for split front/back ends.
        TextView corsWarn = UiKit.label(this,
                "警告：打开跨域后，任何网站都能在访客浏览器里请求"
                + "这个站点的接口。商城、后台类站点不要开；"
                + "只有前后端分开部署、接口要给别的域名调用时才开。",
                12.5f, false, UiKit.warning(this));
        corsWarn.setPadding(0, dp(4), 0, dp(4));
        corsWarn.setSingleLine(false);
        cfgCard.addView(corsWarn);
        sitePasswordSwitch = addSwitch(cfgCard,
                "这个站点单独设访问密码（覆盖全局密码）", false);
        cfgCard.addView(UiKit.label(this, "站点访问密码（加密保存）",
                14, false, UiKit.textMuted(this)));
        sitePasswordEdit = new EditText(this);
        sitePasswordEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        sitePasswordEdit.setHint("点右眼显示已保存的，留空不改");
        UiKit.addSecretEye(this, sitePasswordEdit,
                () -> SecureStore.get(this, SecureStore.sitePasswordKey(
                        AppState.currentSiteId(this))));
        cfgCard.addView(sitePasswordEdit);
        Button saveCfgBtn = UiKit.bigButton(this, "保存站点设置",
                Color.parseColor("#1565C0"));
        saveCfgBtn.setOnClickListener(v -> saveSiteSettings());
        cfgCard.addView(saveCfgBtn);

        // Per-site PHP settings / rewrite / cron / logs / phpinfo.
        phpUi = new PhpUi(this, store);
        phpUi.buildCard(root);

        LinearLayout backupCard = UiKit.card(this, root, "备份 / 换手机恢复");
        UiKit.help(this, backupCard, "sites-backup",
                "导出当前站点整站备份 zip（含网站文件、上传图片、"
                + "活数据库 SQLite/MariaDB SQL、站点设置和表行数清单；"
                + "不含 Keystore 里的密码和密钥）。导入恢复会先预览"
                + "站点名/日期/商品用户订单行数，确认后先自动留当前"
                + "快照再原子恢复。每天启动自动留一份快照，保留最近 5 份。");
        LinearLayout backupRow = UiKit.row(this);
        Button exportBtn = UiKit.smallButton(this, "导出当前站点备份");
        exportBtn.setOnClickListener(v -> {
            SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
            if (site == null) {
                UiKit.toast(this, "还没有站点");
                return;
            }
            pendingExportSiteId = site.id;
            createDocument(REQ_EXPORT_SITE, BackupCore.exportFileName(
                    site.name, System.currentTimeMillis()));
        });
        Button importBtn = UiKit.smallButton(this, "导入恢复备份");
        importBtn.setOnClickListener(v -> {
            pendingRestoreTargetId = AppState.currentSiteId(this);
            pendingRestoreHasTarget = true;
            pickFile(REQ_IMPORT_BACKUP, "*/*");
        });
        Button autoBtn = UiKit.smallButton(this, "自动备份 / 恢复");
        autoBtn.setOnClickListener(v -> {
            SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
            if (site == null) UiKit.toast(this, "还没有站点");
            else showBackupDialog(site);
        });
        backupRow.addView(exportBtn);
        backupRow.addView(importBtn);
        backupRow.addView(autoBtn);
        backupCard.addView(backupRow);
    }

    private void buildLogsPanel(LinearLayout root) {
        LinearLayout logsCard = UiKit.card(this, root, "运行记录（运行日志）");
        UiKit.help(this, logsCard, "logs-run",
                "访问记录、外网开关、错误原因都在这里。Token 和密码不会写进日志。");
        // v2.9.2: the box is as tall as its content. Empty is one
        // short line; entries grow it a few lines at a time, and
        // past the collapsed limit only the newest few show until
        // the user expands. It never starts out long.
        logText = UiKit.label(this, "暂无记录", 12, false,
                UiPalette.LOG_TEXT);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setPadding(dp(14), dp(10), dp(14), dp(10));
        logText.setLineSpacing(0, 1.45f);
        android.graphics.drawable.GradientDrawable codeBg =
                new android.graphics.drawable.GradientDrawable();
        codeBg.setColor(UiPalette.LOG_BG);
        codeBg.setCornerRadius(dp(12));
        codeBg.setStroke(1, UiKit.stroke(this));
        logText.setBackground(codeBg);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        logLp.topMargin = dp(12);
        logText.setLayoutParams(logLp);
        logsCard.addView(logText);
        LinearLayout logRow = UiKit.row(this);
        Button refreshLogBtn = UiKit.smallButton(this, "刷新记录");
        refreshLogBtn.setOnClickListener(v -> refreshLogs());
        logToggleBtn = UiKit.smallButton(this, "展开全部");
        logToggleBtn.setVisibility(View.GONE);
        logToggleBtn.setOnClickListener(v -> {
            logExpanded = !logExpanded;
            refreshLogs();
        });
        Button clearLogBtn = UiKit.smallButton(this, "清空记录");
        clearLogBtn.setOnClickListener(v -> {
            AppState.clearLog(this);
            logExpanded = false;
            refreshLogs();
        });
        logRow.addView(refreshLogBtn);
        logRow.addView(logToggleBtn);
        logRow.addView(clearLogBtn);
        logsCard.addView(logRow);
        // v3.7.0 persisted history (访问/通道/探活/备份/
        // 异常): survives restarts, newest first, grows with
        // content like the log box above.
        TextView historyTitle = UiKit.label(this,
                "历史事件（访问 / 通道 / 探活 / 备份 / 异常）",
                14, true, UiKit.textPrimary(this));
        historyTitle.setPadding(0, dp(16), 0, 0);
        historyTitle.setSingleLine(false);
        logsCard.addView(historyTitle);
        historyText = UiKit.label(this, "暂无历史事件", 12, false,
                UiKit.textMuted(this));
        historyText.setPadding(0, dp(6), 0, 0);
        historyText.setSingleLine(false);
        historyText.setLineSpacing(0, 1.45f);
        logsCard.addView(historyText);
        Button historyBtn = UiKit.smallButton(this, "刷新历史事件");
        historyBtn.setOnClickListener(v -> refreshHistory());
        historyBtn.setSingleLine(false);
        logsCard.addView(historyBtn);
        // v4.0.0: same read-only butler, reachable where the
        // evidence (history + logs) already is.
        Button aiDiagBtn = UiKit.smallButton(this,
                "AI 智能管家诊断（只读）");
        aiDiagBtn.setSingleLine(false);
        aiDiagBtn.setOnClickListener(v -> showTab(EasyCore.TAB_AI));
        logsCard.addView(aiDiagBtn);
        // v2.9.2: the old 使用说明 card under the log made this
        // page long even with no records; that copy lives in
        // 我的→帮助 now, so the record page is just the record.
    }

    // ---- site settings ----------------------------------------------------

    private void loadSiteSettingsIntoUi() {
        if (siteNameEdit == null) return;
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
        if (site == null) {
            siteNameEdit.setText("");
            return;
        }
        SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
        siteNameEdit.setText(site.name);
        indexFileEdit.setText(cfg.indexFile);
        custom404Edit.setText(cfg.custom404);
        spaSwitch.setChecked(cfg.spaMode);
        corsSwitch.setChecked(cfg.cors);
        sitePasswordSwitch.setChecked(cfg.useSitePassword);
        sitePasswordEdit.setText("");
        if (phpUi != null) phpUi.load();
        refreshSiteIconSettings(site);
    }

    /** Preview + source line in 当前网站设置 (async decode). */
    private void refreshSiteIconSettings(SiteStore.Site site) {
        if (siteIconPreview == null || site == null) return;
        siteIconPreview.setTag(site.id);
        try {
            siteIconPreview.setImageDrawable(
                    getDrawable(R.mipmap.ic_launcher));
        } catch (Throwable ignored) { }
        if (siteIconDeleteBtn != null) {
            siteIconDeleteBtn.setEnabled(SiteIcon.hasManual(site));
        }
        new Thread(() -> {
            SiteIcon.Resolved resolved = SiteIcon.resolve(store, site);
            runOnUiThread(() -> {
                if (!alive() || siteIconPreview == null) return;
                if (!site.id.equals(siteIconPreview.getTag())) return;
                if (resolved.bitmap != null) {
                    siteIconPreview.setImageBitmap(resolved.bitmap);
                }
                if (siteIconStatusText != null) {
                    siteIconStatusText.setText(
                            com.phoneserver.app.core.SiteIconCore
                                    .sourceLabel(resolved.source)
                            + "。上传源码后会自动用网站自己的图标；"
                            + "手动上传的优先，删掉就恢复默认。"
                            + "大图会自动压缩，备份和换手机搬家"
                            + "会一起带走。");
                }
                if (siteIconDeleteBtn != null) {
                    siteIconDeleteBtn.setEnabled(
                            SiteIcon.hasManual(site));
                }
            });
        }, "site-icon-settings").start();
    }

    private void saveSiteSettings() {
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
        if (site == null) {
            UiKit.toast(this, "还没有站点");
            return;
        }
        String indexErr = SiteConfig.validateRelativeFile(
                indexFileEdit.getText().toString(), true);
        String e404Err = SiteConfig.validateRelativeFile(
                custom404Edit.getText().toString(), true);
        if (indexErr != null || e404Err != null) {
            UiKit.toast(this, indexErr != null ? indexErr : e404Err);
            return;
        }
        String newName = siteNameEdit.getText().toString().trim();
        if (!newName.isEmpty() && !newName.equals(site.name)) {
            store.renameSite(site.id, newName);
        }
        SiteConfig cfg = SiteConfig.load(store.siteDirOf(site));
        cfg.indexFile = indexFileEdit.getText().toString().trim();
        cfg.custom404 = custom404Edit.getText().toString().trim();
        if (cfg.custom404.isEmpty()) cfg.custom404 = "404.html";
        cfg.spaMode = spaSwitch.isChecked();
        cfg.cors = corsSwitch.isChecked();
        cfg.useSitePassword = sitePasswordSwitch.isChecked();
        String typedPass = sitePasswordEdit.getText().toString();
        try {
            cfg.save(store.siteDirOf(site));
        } catch (Exception e) {
            UiKit.toast(this, ErrorCore.plain("保存失败", e));
            return;
        }
        if (!typedPass.isEmpty()) {
            if (!SecureStore.put(this, SecureStore.sitePasswordKey(site.id), typedPass)) {
                UiKit.toast(this, "站点密码加密保存失败，没有存上，请重试。");
                return;
            }
            sitePasswordEdit.setText("");
        }
        if (!cfg.useSitePassword) {
            // Keep the stored password for later; it is simply not applied.
        }
        AppState.appendLog(this, "已保存站点设置：" + site.name
                + "（SPA=" + cfg.spaMode + "，CORS=" + cfg.cors + "）");
        refreshAll();
        UiKit.toast(this, ServerService.isRunning()
                ? "站点设置已保存，点「重启服务器」生效"
                : "站点设置已保存");
    }

    // ---- server actions ----------------------------------------------------

    private void toggleServer() {
        if (ServerService.isRunning()) {
            ServerService.stop(this);
            UiKit.toast(this, "正在停止网站…");
            handler.postDelayed(this::refreshStatus, 600);
        } else {
            startSitePlain();
        }
    }

    /** Start with zero choices: free address number is picked
        automatically when the saved one is taken by another app. */
    private void startSitePlain() {
        if (ServerService.tunnelRetrying()) {
            // Already opted in and auto-retrying: retry now, no
            // confirmation dialog again.
            ServerService.tunnelOn(this);
            UiKit.toast(this, "正在重新尝试各条外网通道…");
            handler.postDelayed(this::refreshStatus, 600);
            return;
        }
        saveSettingsFromUi();
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
        if (site == null) {
            UiKit.toast(this, EasyCore.errorText(
                    "还没有网站", "先选你的源码 zip。"));
            return;
        }
        ensureFreePort();
        if (!site.canRun) {
            new AlertDialog.Builder(this)
                    .setTitle("这个网站还差一点")
                    .setMessage(site.note + "\n\n仍然启动吗？能打开的部分"
                            + "会正常显示，缺东西的页面会给出说明。")
                    .setPositiveButton("仍然启动", (d, w) -> {
                        ServerService.start(this);
                        BackupManager.maybeDailySnapshot(this);
                        handler.postDelayed(this::refreshStatus, 600);
                    })
                    .setNegativeButton("先不启动", null)
                    .show();
            return;
        }
        ServerService.start(this);
        BackupManager.maybeDailySnapshot(this);
        maybeRemindSetup("start");
        UiKit.toast(this, "正在启动网站，稍等几秒…");
        handler.postDelayed(this::refreshStatus, 600);
    }

    private void ensureFreePort() {
        if (ServerService.isRunning()) return;
        int port = AppState.port(this);
        if (portFree(port)) return;
        for (int p = 8080; p <= 8099; p++) {
            if (p != port && portFree(p)) {
                AppState.prefs(this).edit().putInt("port", p).apply();
                if (portEdit != null) portEdit.setText(String.valueOf(p));
                AppState.appendLog(this,
                        "地址数字 " + port + " 被占用，已自动换成 " + p);
                UiKit.toast(this, "原来的地址数字被别的软件占了，"
                        + "已自动换一个，网址以页面显示为准。");
                return;
            }
        }
    }

    private boolean portFree(int port) {
        try (java.net.ServerSocket ss = new java.net.ServerSocket()) {
            ss.setReuseAddress(false);
            ss.bind(new java.net.InetSocketAddress(port));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void togglePublicAccess() {
        ServerService.TunnelState st = ServerService.tunnelState();
        if (st == ServerService.TunnelState.ON
                || st == ServerService.TunnelState.CONNECTING) {
            ServerService.tunnelOff(this);
            UiKit.toast(this, "正在关闭，别人马上就打不开了…");
            handler.postDelayed(this::refreshStatus, 600);
            return;
        }
        saveSettingsFromUi();
        SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
        if (site == null) {
            UiKit.toast(this, EasyCore.errorText("还没有网站", "先选你的源码 zip。"));
            return;
        }
        boolean custom = "custom".equals(AppState.domainMode(this));
        boolean hasPassword = !AppState.password(this).trim().isEmpty();
        String msg = "开启后，任何知道网址的人都能打开你的网站，不用连同一个 Wi-Fi。\n\n"
                + (custom
                    ? "· 使用你的固定域名：" + AppState.customDomain(this) + "\n"
                    : "· 免费网址每次重启都会变（想固定网址去「域名」页配自己的域名）\n")
                + "· 手机必须一直开机、联网，关机网站就停\n"
                + "· 敏感文件仍会被拦截，但网站本身是公开的\n"
                + (hasPassword
                    ? "· 你已设置访问密码，访客需要输入密码\n"
                    : "· 你还没设置访问密码，强烈建议先设置\n")
                + "\n确定开启吗？";
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("让别人也能打开？")
                .setMessage(msg)
                .setNegativeButton("取消", null);
        if (hasPassword) {
            b.setPositiveButton("开启", (d, w) -> enablePublicAccess());
        } else {
            b.setPositiveButton("先设密码", (d, w) -> {
                goAdvanced(0);
                handler.postDelayed(() -> {
                    if (passwordEdit != null) passwordEdit.requestFocus();
                }, 350);
                UiKit.toast(this, "在下面填访问密码，点保存，再回来开启。");
            });
            b.setNeutralButton("不设密码，直接开启", (d, w) -> enablePublicAccess());
        }
        b.show();
    }

    private void enablePublicAccess() {
        saveSettingsFromUi();
        AppState.appendLog(this, "用户开启别人也能打开");
        ServerService.tunnelOn(this);
        maybeRemindSetup("public");
        UiKit.toast(this, "正在生成网址，一般十几秒到一分钟，出来会显示在页面上…");
        handler.postDelayed(this::refreshStatus, 800);
    }

    private void switchPublicChannel() {
        if (ServerService.tunnelState() != ServerService.TunnelState.ON) {
            UiKit.toast(this, "先开启外网访问，再换通道。");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("测速换最快？")
                .setMessage("会给各条免费通道测速，换到当前最快的一条"
                        + "重新生成网址（优先访客直接进网站、没有提示页的）。"
                        + "新网址出来后要重新发给别人。确定换吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("测速换最快", (d, w) -> {
                    ServerService.tunnelSwitch(this);
                    UiKit.toast(this, "正在换通道，新网址出来会显示在页面上…");
                    handler.postDelayed(this::refreshStatus, 800);
                })
                .show();
    }

    private String publicAddressOrToast() {
        String url = ServerService.tunnelUrl();
        if (url == null || url.isEmpty()) {
            UiKit.toast(this, EasyCore.errorText("网址还没生成", "先点「让别人也能打开」，等它显示已开启。"));
            return null;
        }
        return url;
    }

    private void copyPublicAddress() {
        String url = publicAddressOrToast();
        if (url == null) return;
        if (UiKit.copyText(this, "手机服务器外网地址", url)) {
            UiKit.toast(this, "网址已复制，粘贴发给别人就行：" + url);
        } else {
            UiKit.toast(this, "复制没成功，长按网址手动复制一下：" + url);
        }
    }

    private void sharePublicAddress() {
        String url = publicAddressOrToast();
        if (url == null) return;
        ShareKit.shareText(this, "我的网站：" + url, "把网址发给别人");
    }

    private void useSampleSite() {
        new Thread(() -> {
            try {
                SiteStore.Site sample = store.createSampleSite();
                SiteStore.ensureSampleDatabase(sample.dataDir);
                AppState.setCurrentSiteId(this, sample.id);
                AppState.prefs(this).edit()
                        .putBoolean("easyHasSite", true).apply();
                runOnUiThread(() -> {
                    if (!alive()) return;
                    refreshAll();
                    UiKit.toast(this, "已换成示例网站，回工作台点「启动网站」看看。");
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    if (alive()) UiKit.toast(this, ErrorCore.plain(
                            "示例站点创建失败",
                            e instanceof Exception ? (Exception) e
                                    : new Exception(e)));
                });
            }
        }).start();
    }


    /** Rounded loading dialog. Cancelable, and a watchdog dismisses it
        after timeoutMs so the spinner can never spin forever. */
    private AlertDialog loadingDialog(String message) {
        return loadingDialog(message, 120_000);
    }

    private AlertDialog loadingDialog(String message, long timeoutMs) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(24), dp(22), dp(24), dp(22));
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(
                android.content.res.ColorStateList.valueOf(UiKit.accent(this)));
        box.addView(spinner);
        TextView tv = UiKit.label(this, message, 15.5f, false,
                UiKit.textPrimary(this));
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.leftMargin = dp(16);
        tv.setLayoutParams(tvLp);
        box.addView(tv);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(box).setCancelable(true).create();
        dialog.show();
        handler.postDelayed(() -> {
            if (dialog.isShowing() && alive()) {
                dismissQuietly(dialog);
                UiKit.toast(this, "处理超时了：文件可能太大或已损坏。"
                        + "如果站点已经出现在「站点」页，就是处理完了；"
                        + "没有的话换个文件再试。");
                refreshAll();
            }
        }, timeoutMs);
        return dialog;
    }

    private void dismissQuietly(AlertDialog d) {
        try {
            if (d != null && d.isShowing() && !isFinishing()) d.dismiss();
        } catch (Exception ignored) { }
    }

    // ---- file picking --------------------------------------------------------

    private void pickZip(String redeployId) {
        // v2.6.0 anti-loss: replacing source keeps data/ (live db),
        // and we still snapshot first so any surprise is rollback-able.
        if (redeployId != null
                && !(redeployId.equals(lastRedeploySnapshotSiteId)
                        && System.currentTimeMillis()
                                - lastRedeploySnapshotAt < 600_000)) {
            SiteStore.Site site = store.loadSite(redeployId);
            if (site != null) {
                new AlertDialog.Builder(this)
                        .setTitle("换新源码？")
                        .setMessage("只换网站文件，原来的用户、订单、"
                                + "商品等数据会保留，不会丢。\n\n"
                                + "换之前 APP 会先自动留一份整站备份，"
                                + "万一新源码有问题，能在「备份 / 恢复」"
                                + "里恢复回来。")
                        .setPositiveButton("先备份，再选新源码", (d, w) ->
                                createSnapshotUi(site, "换源码前自动备份",
                                        () -> {
                                            lastRedeploySnapshotSiteId =
                                                    redeployId;
                                            lastRedeploySnapshotAt =
                                                    System.currentTimeMillis();
                                            pickZip(redeployId);
                                        }))
                        .setNegativeButton("取消", null)
                        .show();
                return;
            }
        }
        pickZipInternal(redeployId);
    }

    private void pickZipInternal(String redeployId) {
        redeploySiteId = redeployId;
        uploadPhase = EasyCore.nextUploadPhase(uploadPhase,
                EasyCore.UploadEvent.PICK);
        refreshEasyHome();
        pickFile(REQ_PICK_ZIP, "*/*");
    }

    private void pickFile(int requestCode, String type) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(type);
        // v2.5.1: no MIME-type whitelist for zip picks. Some
        // file managers report .zip files with odd MIME types, and
        // the whitelist greyed the user's source out entirely.
        // Accept any file; handleZipPicked validates zip content
        // and explains in plain language when it is not a zip.
        try {
            startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            UiKit.toast(this, ErrorCore.plain("打不开文件选择器", e));
        }
    }

    private void createDocument(int requestCode, String fileName) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(requestCode == REQ_EXPORT_SITE
                        || requestCode == REQ_PHONE_MOVE_EXPORT
                        ? "application/octet-stream"
                : requestCode == REQ_EXPORT_DB_SQL ? "text/plain"
                : "application/octet-stream");
        intent.putExtra(Intent.EXTRA_TITLE, fileName);
        try {
            startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            UiKit.toast(this, ErrorCore.plain("打不开保存位置选择", e));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // v6.4.0: pre-API-30 lock-screen credential result.
        if (BiometricLock.handleActivityResult(
                requestCode, resultCode)) {
            return;
        }
        if (requestCode == REQ_SCAN_MOVE) {
            if (resultCode == RESULT_OK && data != null) {
                handleLanMoveScanned(data.getStringExtra("payload"));
            }
            return;
        }
        if (requestCode == REQ_PICK_SITE_ICON) {
            if (resultCode == RESULT_OK && data != null
                    && data.getData() != null) {
                handleSiteIconPicked(data.getData());
            } else {
                pendingIconSiteId = null;
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            pendingExportSiteId = null;
            pendingRestoreTargetId = null;
            pendingRestoreHasTarget = false;
            pendingExportDbSql = null;
            pendingExportMariaDb = null;
            pendingDbImportSite = null;
            pendingDbImportDbFile = null;
            pendingDbImportMariaDb = null;
            if (requestCode == REQ_PICK_ZIP) {
                uploadPhase = EasyCore.nextUploadPhase(uploadPhase,
                        EasyCore.UploadEvent.PICK_CANCELLED);
                redeploySiteId = null;
                refreshEasyHome();
                AutoShopUi.onDeployCancelled(this);
            }
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            if (requestCode == REQ_PICK_ZIP) {
                uploadPhase = EasyCore.nextUploadPhase(uploadPhase,
                        EasyCore.UploadEvent.PICK_CANCELLED);
                redeploySiteId = null;
                refreshEasyHome();
                AutoShopUi.onDeployCancelled(this);
            }
            return;
        }
        switch (requestCode) {
            case REQ_PICK_ZIP:
                handleZipPicked(uri);
                break;
            case REQ_IMPORT_BACKUP:
                handleBackupPicked(uri);
                break;
            case REQ_IMPORT_DB:
                handleDbImportPicked(uri);
                break;
            case REQ_EXPORT_DB:
                handleDbExport(uri);
                break;
            case REQ_EXPORT_SITE:
                handleSiteExport(uri);
                break;
            case REQ_IMPORT_SQL:
                handleSqlPicked(uri);
                break;
            case REQ_EXPORT_DB_SQL:
                handleDbExportSql(uri);
                break;
            case REQ_IMPORT_DB_EASY:
                handleEasyDbImportPicked(uri);
                break;
            case REQ_PHONE_MOVE_EXPORT:
                handlePhoneMoveExport(uri);
                break;
            case REQ_PHONE_MOVE_IMPORT:
                handlePhoneMovePicked(uri);
                break;
            default:
                break;
        }
    }

    private void handleSqlPicked(Uri uri) {
        String database = pendingSqlDatabase;
        pendingSqlDatabase = null;
        if (database == null || toolsUi == null) return;
        new Thread(() -> {
            try {
                File tmp = new File(getCacheDir(), "import.sql");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new IllegalStateException("读不到这个文件。");
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                handler.post(() -> {
                    if (!alive() || toolsUi == null) return;
                    ensurePanel(5);
                    toolsUi.importSqlFile(database, tmp);
                });
            } catch (Exception e) {
                handler.post(() -> UiKit.toast(this,
                        ErrorCore.plain("读取 .sql 文件失败", e)));
            }
        }, "sql-import").start();
    }

    /** Cancellable import progress. Cancel/timeout close the input
        stream and interrupt the worker so the spinner can never
        outlive the work (v2.5.1). */
    private AlertDialog importProgressDialog(final String targetId) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(24), dp(22), dp(24), dp(22));
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(
                android.content.res.ColorStateList.valueOf(UiKit.accent(this)));
        box.addView(spinner);
        TextView tv = UiKit.label(this,
                "正在把网站放进来并自动配好，请稍等…", 15, false,
                UiKit.textPrimary(this));
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.leftMargin = dp(16);
        tv.setLayoutParams(tvLp);
        box.addView(tv);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消", (d, w) -> cancelImport(false))
                .create();
        dialog.show();
        importProgressDialog = dialog;
        Runnable timeout = () -> {
            if (importBusy.get() && alive()) cancelImport(true);
        };
        importTimeoutRunnable = timeout;
        handler.postDelayed(timeout, 180_000);
        return dialog;
    }

    private void cancelImport(boolean timedOut) {
        importCancelled.set(true);
        uploadPhase = EasyCore.nextUploadPhase(uploadPhase,
                timedOut ? EasyCore.UploadEvent.TIMED_OUT
                        : EasyCore.UploadEvent.CANCELLED);
        InputStream in = importStream;
        if (in != null) {
            try { in.close(); } catch (Exception ignored) { }
        }
        Thread t = importThread;
        if (t != null) t.interrupt();
        if (importTimeoutRunnable != null) {
            handler.removeCallbacks(importTimeoutRunnable);
            importTimeoutRunnable = null;
        }
        dismissQuietly(importProgressDialog);
        importProgressDialog = null;
        importBusy.set(false);
        refreshAll();
        refreshEasyHome();
        if (alive()) {
            new AlertDialog.Builder(this)
                    .setTitle(timedOut ? "处理超时了" : "已取消")
                    .setMessage(timedOut
                            ? "这个文件处理了太久，可能太大或已损坏。"
                                    + "点「重新选择」换个文件再试；"
                                    + "如果网站已经出现在「我的网站」里，"
                                    + "就是已经放好了。"
                            : "这次没有把网站放进来。"
                                    + "想继续就点「重新选择」。")
                    .setPositiveButton("重新选择",
                            (d, w) -> pickZip(null))
                    .setNegativeButton("知道了", null)
                    .show();
        }
    }

    private void finishImportUi(AlertDialog progress) {
        if (importTimeoutRunnable != null) {
            handler.removeCallbacks(importTimeoutRunnable);
            importTimeoutRunnable = null;
        }
        importBusy.set(false);
        importStream = null;
        importThread = null;
        dismissQuietly(progress);
        if (importProgressDialog == progress) importProgressDialog = null;
    }

    private void handleZipPicked(Uri uri) {
        if (!importBusy.compareAndSet(false, true)) {
            UiKit.toast(this, "上一个文件还在处理中，等它完成再导入。");
            return;
        }
        importCancelled.set(false);
        uploadPhase = EasyCore.nextUploadPhase(
                uploadPhase == EasyCore.UploadPhase.PICKING
                        ? uploadPhase : EasyCore.UploadPhase.PICKING,
                EasyCore.UploadEvent.SELECTED);
        refreshEasyHome();
        String displayName = queryDisplayName(uri);
        String targetId = redeploySiteId;
        redeploySiteId = null;
        AlertDialog progress = importProgressDialog(targetId);
        Thread worker = new Thread(() -> {
            try {
                // Validate zip content, not the file-manager MIME
                // type: any file may be picked, non-zips get a
                // plain-language explanation and a retry button.
                byte[] head = new byte[4];
                int headLen = 0;
                try (InputStream hin =
                             getContentResolver().openInputStream(uri)) {
                    if (hin == null) {
                        throw new IllegalStateException("读不到这个文件。");
                    }
                    while (headLen < 4) {
                        int n = hin.read(head, headLen, 4 - headLen);
                        if (n < 0) break;
                        headLen += n;
                    }
                }
                String pickError = EasyCore.zipPickError(displayName,
                        java.util.Arrays.copyOf(head, headLen));
                // A move pack picked here used to be extracted as
                // a "site" and fail with a generic 处理不了 after
                // copying 100+ MB. Recognise it up front and
                // point at the right entry instead.
                try (InputStream sin = getContentResolver()
                        .openInputStream(uri)) {
                    if (sin != null) {
                        String kind = com.phoneserver.app.core
                                .PhoneMoveCore.sniffStream(sin);
                        String route = com.phoneserver.app.core
                                .PhoneMoveCore.kindRouteText(kind);
                        if (!route.isEmpty()) {
                            throw new IllegalArgumentException(
                                    "「" + displayName + "」"
                                            + route);
                        }
                        if (pickError == null
                                && com.phoneserver.app.core
                                        .PhoneMoveCore
                                        .KIND_NOT_ZIP.equals(kind)) {
                            pickError = EasyCore.zipPickError(
                                    displayName, new byte[4]);
                        }
                    }
                } catch (IllegalArgumentException e) {
                    throw e;
                } catch (Exception ignored) { }
                if (pickError != null) {
                    throw new IllegalArgumentException(pickError);
                }
                if (importCancelled.get()) return;
                SiteStore.ImportResult imported;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IllegalStateException("读不到这个文件。");
                    importStream = in;
                    imported = store.importZip(in, displayName, targetId);
                } catch (IllegalArgumentException | java.util.zip.ZipException e) {
                    if (importCancelled.get()) return;
                    // Windows-made zips often carry GBK file names that
                    // UTF-8 decoding rejects; retry once with GBK.
                    try (InputStream in2 = getContentResolver().openInputStream(uri)) {
                        if (in2 == null) throw e;
                        importStream = in2;
                        imported = store.importZip(in2, displayName, targetId,
                                java.nio.charset.Charset.forName("GBK"));
                        imported.warnings.add("这个 zip 的文件名是 GBK 编码，已自动按中文编码解压。");
                    }
                } finally {
                    importStream = null;
                }
                if (importCancelled.get()) return;
                final SiteStore.ImportResult result = imported;
                AppState.setCurrentSiteId(this, result.site.id);
                AppState.prefs(this).edit()
                        .putBoolean("easyHasSite", true).apply();
                AppState.appendLog(this, "已放好网站： " + result.site.name
                        + "（" + result.site.typeLabel + "，"
                        + result.site.fileCount + " 个文件）");
                // v6.8.0: scan first, then user chooses manual or
                // evidence-based auto. Nothing is applied/defaulted
                // before the choice (AutoShop is explicit full-auto).
                SiteDiagCore.Diag diag =
                        SiteDiagCore.diagnose(result.site.filesDir);
                com.phoneserver.app.core.AdaptCore.Plan plan =
                        com.phoneserver.app.core.AdaptCore.scan(result.site.filesDir);
                boolean isJava = "JAVA".equals(result.site.type);
                runOnUiThread(() -> {
                    if (importCancelled.get()) return;
                    uploadPhase = EasyCore.nextUploadPhase(uploadPhase,
                            EasyCore.UploadEvent.SUCCEEDED);
                    finishImportUi(progress);
                    if (!alive()) return;
                    refreshAll();
                    if (AutoShopUi.isWaitingDeploy()) { applyAdaptChoice(result, diag, plan, true, isJava); return; }
                    showTab(EasyCore.TAB_HOME);
                    new AlertDialog.Builder(this)
                        .setTitle("源码查完了，选适配方式")
                        .setMessage(com.phoneserver.app.core.AdaptCore.choiceText(plan)
                            + (result.warnings.isEmpty()?"":"\n\n提醒："+String.join("\n· ",result.warnings)))
                        .setPositiveButton("2 系统全自动适配", (d,w)->applyAdaptChoice(result,diag,plan,true,isJava))
                        .setNegativeButton("1 用户自行配置", (d,w)->applyAdaptChoice(result,diag,plan,false,isJava))
                        .setCancelable(false).show();
                });
            } catch (Throwable e) {
                if (importCancelled.get()) return;
                try {
                    AppState.appendLog(this, "导入失败： " + e);
                } catch (Throwable ignored) { }
                runOnUiThread(() -> {
                    if (importCancelled.get()) return;
                    uploadPhase = EasyCore.nextUploadPhase(uploadPhase,
                            EasyCore.UploadEvent.FAILED);
                    finishImportUi(progress);
                    if (!alive()) return;
                    refreshEasyHome();
                    if (AutoShopUi.onDeployFailed(this,
                            "这个 zip 处理不了")) {
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("这个文件没放进来")
                            .setMessage(EasyCore.errorText(
                                    ErrorCore.plain("这个 zip 处理不了",
                                            e instanceof Exception
                                                    ? (Exception) e
                                                    : new Exception(
                                                            "文件太大或手机内存不够，"
                                                            + "先关掉其他 APP 再试。")),
                                    "确认选的是源码 .zip 文件、文件没损坏，"
                                            + "再选一次。"))
                            .setPositiveButton("重新选择",
                                    (d, w) -> pickZip(targetId))
                            .setNegativeButton("知道了", null)
                            .show();
                });
            }
        }, "zip-import");
        importThread = worker;
        worker.start();
    }

    private void applyAdaptChoice(SiteStore.ImportResult result,
            SiteDiagCore.Diag diag,
            com.phoneserver.app.core.AdaptCore.Plan plan,
            boolean auto, boolean isJava) {
        new Thread(() -> {
            String dbInfo=null; java.util.List<String> done=new java.util.ArrayList<>();
            try {
                SiteConfig cfg=SiteConfig.load(store.siteDirOf(result.site));
                if (auto) done=com.phoneserver.app.core.AdaptCore.applyAuto(cfg,plan);
                else cfg.adaptMode="manual";
                cfg.save(store.siteDirOf(result.site));
            } catch(Exception ignored){}
            if (auto && plan.needsMysql && !plan.hasSqlite && !isJava)
                dbInfo=autoSetupDatabase(result.site);
            String note;
            if (isJava) note="Java 项目："+(auto?"已按源码检测准备，启动时构建并配数据库/缓存。":"手动模式：APP未自动改配置，去服务器页自行确认。");
            else if (auto) note="系统全自动适配完成。已按查到的实际情况配："
                +(done.isEmpty()?"没有可自动配的确定项":String.join("、",done))
                +"。查不到的没有默认，见待确认。";
            else note="用户自行配置：APP没有自动改 PHP 版本、伪静态和数据库。去「服务器」页选 PHP 版本/伪静态，数据库在「网站→数据库」自己配，确认后再启动。";
            final String finalNote=note, finalDb=dbInfo;
            runOnUiThread(() -> {
                if(!alive())return; refreshAll();
                if (AutoShopUi.onDeployDone(this)) { showTab(EasyCore.TAB_HOME); return; }
                showTab(EasyCore.TAB_HOME);
                StringBuilder msg=new StringBuilder("网站「"+result.site.name+"」放好了。\n\n"+finalNote+"\n\n"+plan.report());
                if(finalDb!=null)msg.append("\n\n").append(finalDb);
                if(!result.warnings.isEmpty()){msg.append("\n\n提醒：");for(String w:result.warnings)msg.append("\n· ").append(w);}
                AlertDialog.Builder b=new AlertDialog.Builder(this)
                    .setTitle(auto?"全自动适配完成":"手动配置").setMessage(msg.toString());
                if(!auto){
                    b.setPositiveButton("去服务器页配置",(d,w)->showTab(EasyCore.TAB_SERVER));
                    b.setNegativeButton("稍后再说",null);
                }else if(!ServerService.isRunning()){
                    b.setPositiveButton("现在启动",(d,w)->{startSitePlain();showTab(EasyCore.TAB_HOME);});
                    b.setNegativeButton("回工作台",(d,w)->showTab(EasyCore.TAB_HOME));
                }else{
                    b.setPositiveButton("重新启动生效",(d,w)->{saveSettingsFromUi();ServerService.restart(this);showTab(EasyCore.TAB_HOME);});
                    b.setNegativeButton("稍后再说",null);
                }
                b.show();
            });
        },"adapt-choice").start();
    }

    /**
     * Create the site's database automatically and hand the connection
     * to the site through its saved settings. Returns plain text for
     * the result page (including what to type into an install page),
     * or null when it could not be done. Blocking: call off the UI
     * thread. Reuses the saved password so redeploys keep working.
     */
    private String autoSetupDatabase(SiteStore.Site site) {
        try {
            String err = V2Manager.startMaria(this);
            if (err != null) {
                AppState.appendLog(this, "自动建数据库失败：" + err);
                return null;
            }
            String dbName = EasyCore.autoDbName(site.id, site.name);
            java.util.LinkedHashMap<String, String> env = DbCore.parseEnv(
                    SecureStore.get(this, SecureStore.siteEnvKey(site.id)));
            String pw = env.getOrDefault("DB_PASS", "");
            if (!pw.matches("[A-Za-z0-9]{8,}")) {
                pw = MariaDbCore.generatePassword(20);
            }
            V2Manager.mariaQuery(this,
                    MariaDbCore.createDatabaseSql(dbName, dbName, pw));
            env.put("DB_HOST", "127.0.0.1");
            env.put("DB_PORT", "3306");
            env.put("DB_NAME", dbName);
            env.put("DB_USER", dbName);
            env.put("DB_PASS", pw);
            SecureStore.put(this, SecureStore.siteEnvKey(site.id),
                    DbCore.serializeEnv(env));
            AppState.appendLog(this, "已自动建好数据库：" + dbName);
            // Field names match common install wizards one-to-one
            // (数据库地址/端口/数据库名/用户名/密码/表前缀), so the
            // user can copy each line into the matching box.
            return "网站存数据的地方已经建好并填给网站了。"
                    + "如果网站打开后还要填安装页，就照下面逐格填：\n"
                    + "数据库地址：127.0.0.1\n"
                    + "端口：3306\n"
                    + "数据库名：" + dbName + "\n"
                    + "用户名：" + dbName + "\n"
                    + "密码：" + pw + "\n"
                    + "表前缀：保持安装页默认的不要改\n"
                    + "这组信息以后也能在「网站 → 数据库 → "
                    + "编辑全部环境变量」里再看到。";
        } catch (Exception e) {
            AppState.appendLog(this, ErrorCore.plain("自动建数据库失败", e));
            return null;
        }
    }

    // ---- whole-site backup / restore (v2.6.0) ------------------------------
    //
    // Beginner entry: simple home card + my-sites per site. Export goes
    // through the system save dialog (Downloads) or share sheet (send
    // to yourself); restore previews site/date/table counts, snapshots
    // the current site first, then swaps atomically and verifies.

    private Button backupDialogButton(LinearLayout content, String label,
                                      Runnable action) {
        Button b = UiKit.smallButton(this, label);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> action.run());
        content.addView(b);
        return b;
    }

    private void showBackupDialog(SiteStore.Site site) {
        if (site == null) {
            UiKit.toast(this, "还没有网站，先上传源码 zip。");
            return;
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(12), dp(20), dp(12));
        File latest = store.latestSnapshot(site.id);
        content.addView(UiKit.label(this,
                "整站备份包含网站文件、上传的图片、"
                        + "用户/订单/商品等全部数据和站点设置。\n"
                        + (latest != null
                                ? "最近自动备份：" + BackupCore.formatWhen(
                                        latest.lastModified())
                                        + "（APP 内保留最近 5 份）。"
                                : "还没有自动备份，启动网站后每天会自动留一份。")
                        + "\n覆盖安装新版本不会丢数据；卸载 APP 或清除"
                        + "全部数据会丢，所以重要数据请导出一份存到"
                        + "手机「下载」或发给自己。",
                14, false, UiKit.textMuted(this)));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        AlertDialog[] holder = new AlertDialog[1];
        backupDialogButton(content, "导出整站备份（存到手机「下载」）", () -> {
            holder[0].dismiss();
            pendingExportSiteId = site.id;
            createDocument(REQ_EXPORT_SITE, BackupCore.exportFileName(
                    site.name, System.currentTimeMillis()));
        });
        backupDialogButton(content, "发给自己留一份（微信 / 文件）", () -> {
            holder[0].dismiss();
            shareSiteBackup(site);
        });
        backupDialogButton(content, "导入备份恢复到这个网站", () -> {
            holder[0].dismiss();
            pendingRestoreTargetId = site.id;
            pendingRestoreHasTarget = true;
            pickFile(REQ_IMPORT_BACKUP, "*/*");
        });
        backupDialogButton(content, "导入备份恢复成一个新网站", () -> {
            holder[0].dismiss();
            pendingRestoreTargetId = null;
            pendingRestoreHasTarget = false;
            pickFile(REQ_IMPORT_BACKUP, "*/*");
        });
        backupDialogButton(content, "立即留一份自动备份", () -> {
            holder[0].dismiss();
            createSnapshotUi(site, "手动留一份", null);
        });
        backupDialogButton(content, "单独导出 / 导入数据库", () -> {
            holder[0].dismiss();
            showDatabaseBackupDialog(site);
        });
        List<File> snapshots = store.listSnapshots(site.id);
        if (!snapshots.isEmpty()) {
            TextView title = UiKit.label(this,
                    "自动备份（点一份恢复，恢复前会先备份现在的样子）",
                    14, true, UiKit.textPrimary(this));
            title.setPadding(0, dp(16), 0, 0);
            content.addView(title);
            for (File snap : snapshots) {
                backupDialogButton(content,
                        "恢复 · " + BackupCore.formatWhenShort(
                                snap.lastModified()) + " · "
                                + HttpServerCore.humanSize(snap.length()),
                        () -> {
                            holder[0].dismiss();
                            confirmRestoreFile(snap, site, false);
                        });
            }
        }
        TextView note = UiKit.label(this,
                "备份里没有 APP 加密保存的密码和密钥，恢复后要重新填一次。"
                        + "备份文件里有全部数据，请像保管密码一样保管。",
                12.5f, false, UiKit.textMuted(this));
        note.setPadding(0, dp(14), 0, 0);
        content.addView(note);
        holder[0] = new AlertDialog.Builder(this)
                .setTitle("「" + site.name + "」备份 / 恢复")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .create();
        holder[0].show();
    }

    private void createSnapshotUi(SiteStore.Site site, String reason,
                                  Runnable after) {
        AlertDialog progress = loadingDialog(
                "正在留整站备份，请稍等…", 600_000);
        new Thread(() -> {
            try {
                File snap = BackupManager.createSnapshot(
                        this, store, site, reason);
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    easyBackupLoadAt = 0;
                    refreshAll();
                    UiKit.toast(this, "已留整站备份："
                            + BackupCore.formatWhen(snap.lastModified())
                            + "（保留最近 5 份）");
                    if (after != null) after.run();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    AlertDialog.Builder b = new AlertDialog.Builder(this)
                            .setTitle("备份没留成")
                            .setMessage(ErrorCore.plain("原因", e)
                                    + "\n\n原网站没有动。检查手机剩余空间"
                                    + "后，在「备份 / 恢复」里再试一次。"
                                    + (after != null
                                            ? "\n换新源码本来就保留数据，"
                                                    + "也可以不备份直接继续。"
                                            : ""))
                            .setPositiveButton("知道了", null);
                    if (after != null) {
                        b.setNeutralButton("不备份，继续",
                                (d, w) -> after.run());
                    }
                    b.show();
                });
            }
        }, "site-snapshot").start();
    }

    private void shareSiteBackup(SiteStore.Site site) {
        AlertDialog progress = loadingDialog(
                "正在打包整站备份，请稍等…", 600_000);
        new Thread(() -> {
            try {
                File out = new File(BackupFileProvider.shareDir(this),
                        BackupCore.exportFileName(site.name,
                                System.currentTimeMillis()));
                try (OutputStream os = new FileOutputStream(out)) {
                    BackupManager.exportSite(this, store, site, os, "export");
                }
                AppState.appendLog(this, "已打包整站备份待分享：" + site.name);
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("备份打包好了")
                            .setMessage("文件：" + out.getName() + "（"
                                    + HttpServerCore.humanSize(out.length())
                                    + "）\n\n点「发送」，选微信发给自己，"
                                    + "或存到手机文件里。以后恢复时在"
                                    + "「备份 / 恢复」里选这个文件。\n\n"
                                    + "里面有全部数据，不要发给不相干的人。")
                            .setPositiveButton("发送", (d, w) ->
                                    ShareKit.shareFile(this, out,
                                            "application/zip",
                                            "把整站备份发给自己"))
                            .setNegativeButton("先不发", null)
                            .show();
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    UiKit.toast(this, ErrorCore.plain("打包备份失败", e)
                            + "。清一清手机空间再试，"
                            + "或者选「保存到手机「下载」」。");
                });
            }
        }, "site-backup-share").start();
    }

    /** Fill preview table counts for legacy backups without a manifest. */
    private void enrichPreview(File backupZip, BackupCore.Preview preview) {
        if (!preview.tableCounts.isEmpty()) return;
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(
                backupZip, java.nio.charset.StandardCharsets.UTF_8)) {
            String sqliteEntry = null;
            for (String e : preview.sqliteEntries) {
                if (e.startsWith("data/")) { sqliteEntry = e; break; }
            }
            if (sqliteEntry == null && !preview.sqliteEntries.isEmpty()) {
                sqliteEntry = preview.sqliteEntries.get(0);
            }
            if (sqliteEntry != null) {
                java.util.zip.ZipEntry entry = zf.getEntry(sqliteEntry);
                if (entry != null) {
                    File tmp = new File(getCacheDir(),
                            "preview-db-" + System.nanoTime() + ".db");
                    try (InputStream in = zf.getInputStream(entry);
                         OutputStream os = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    try {
                        for (DatabaseManager.TableInfo t
                                : DatabaseManager.listTables(tmp)) {
                            preview.tableCounts.put(t.name, t.rowCount);
                        }
                    } finally {
                        tmp.delete();
                    }
                }
            }
            if (preview.tableCounts.isEmpty() && preview.hasMariaSql) {
                java.util.zip.ZipEntry entry =
                        zf.getEntry(BackupCore.MARIA_SQL_ENTRY);
                // Preview counts only: 16MB cap, the ByteArray +
                // String copies of a 64MB dump can OOM the phone.
                if (entry != null && entry.getSize() < 16L * 1024 * 1024) {
                    try (InputStream in = zf.getInputStream(entry)) {
                        java.io.ByteArrayOutputStream bos =
                                new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                        preview.tableCounts.putAll(
                                BackupCore.parseMariaDumpCounts(
                                        bos.toString("UTF-8")));
                    }
                }
            }
        } catch (Throwable ignored) { }
    }

    private String previewText(BackupCore.Preview pv, File backupZip) {
        StringBuilder sb = new StringBuilder();
        sb.append("网站：").append(pv.siteName).append('\n');
        sb.append("备份时间：").append(BackupCore.formatWhen(pv.createdAt))
                .append('\n');
        sb.append("备份大小：")
                .append(HttpServerCore.humanSize(backupZip.length()))
                .append('\n');
        // v3.7.0: checksum verification already ran in inspect();
        // say plainly whether this backup could be verified.
        sb.append("完整性校验：").append(pv.checksumVerified
                        ? "已通过（" + pv.checksumEntries
                                + " 个文件 SHA-256 逐个对上）"
                        : "旧备份没有校验和，无法核对是否损坏，"
                                + "恢复后请打开网站确认数据")
                .append('\n');
        sb.append("数据：").append("mariadb".equals(pv.dbType)
                        ? "数据库（MariaDB）"
                        : "sqlite+mariadb".equals(pv.dbType)
                                ? "数据库文件 + MariaDB"
                                : "sqlite".equals(pv.dbType)
                                        ? "数据库文件" : "没有数据库")
                .append('\n');
        if (!pv.tableCounts.isEmpty()) {
            sb.append("\n里面有多少数据：\n");
            int shown = 0;
            for (java.util.Map.Entry<String, Long> e
                    : BackupCore.sortedCounts(pv.tableCounts)) {
                if (shown++ >= 12) {
                    sb.append("· …还有 ")
                            .append(pv.tableCounts.size() - 12)
                            .append(" 张表\n");
                    break;
                }
                sb.append("· ").append(AdminCore.friendlyTableLabel(e.getKey()))
                        .append("（").append(e.getKey()).append("）：")
                        .append(e.getValue() < 0 ? "?" : e.getValue())
                        .append(" 条\n");
            }
        } else {
            sb.append("\n这个备份没有数据清单，恢复后打开网站确认。\n");
        }
        return sb.toString().trim();
    }

    /** Preview + confirm, then restore. deleteAfter for cache copies. */
    private void confirmRestoreFile(File backupZip,
                                    SiteStore.Site targetSite,
                                    boolean deleteAfter) {
        AlertDialog progress = loadingDialog("正在检查备份文件…", 120_000);
        new Thread(() -> {
            try {
                String kind = com.phoneserver.app.core.PhoneMoveCore
                        .sniff(backupZip);
                String route = com.phoneserver.app.core.PhoneMoveCore
                        .kindRouteText(kind);
                if (com.phoneserver.app.core.PhoneMoveCore
                        .KIND_MOVE_ZIP.equals(kind)
                        || com.phoneserver.app.core.PhoneMoveCore
                                .KIND_MOVE_ENCRYPTED.equals(kind)) {
                    throw new java.io.IOException(route);
                }
                BackupCore.Preview pv = BackupCore.inspect(backupZip);
                enrichPreview(backupZip, pv);
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) {
                        if (deleteAfter) backupZip.delete();
                        return;
                    }
                    AlertDialog.Builder b = new AlertDialog.Builder(this)
                            .setTitle("恢复这个备份？")
                            .setMessage(previewText(pv, backupZip)
                                    + "\n\n"
                                    + (targetSite != null
                                            ? "将恢复到「" + targetSite.name
                                                    + "」，现在的样子会先"
                                                    + "自动备份，恢复错了能"
                                                    + "在「备份 / 恢复」的"
                                                    + "自动备份里回滚。"
                                            : "将恢复成一个新网站，"
                                                    + "现在的网站不会动。")
                                    + "\n恢复后会自动启动并验证首页。")
                            .setNegativeButton("取消", (d, w) -> {
                                if (deleteAfter) backupZip.delete();
                            });
                    b.setPositiveButton(targetSite != null
                                    ? "恢复到这个网站" : "恢复成新网站",
                            (d, w) -> doRestore(backupZip, targetSite,
                                    deleteAfter));
                    if (targetSite != null) {
                        b.setNeutralButton("恢复成新网站",
                                (d, w) -> doRestore(backupZip, null,
                                        deleteAfter));
                    }
                    b.setOnCancelListener(d -> {
                        if (deleteAfter) backupZip.delete();
                    });
                    b.show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (deleteAfter) backupZip.delete();
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("这个文件恢复不了")
                            .setMessage(ErrorCore.plain("没成功", e))
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "backup-preview").start();
    }

    private void doRestore(File backupZip, SiteStore.Site targetSite,
                           boolean deleteAfter) {
        if (!importBusy.compareAndSet(false, true)) {
            UiKit.toast(this, "上一个文件还在处理中，等它完成再恢复。");
            if (deleteAfter) backupZip.delete();
            return;
        }
        AlertDialog progress = loadingDialog(
                "正在恢复整站备份（先备份现在的样子，再恢复并启动验证）…",
                900_000);
        new Thread(() -> {
            try {
                BackupManager.RestoreOutcome outcome = BackupManager.restore(
                        this, store, backupZip, targetSite);
                runOnUiThread(() -> {
                    importBusy.set(false);
                    dismissQuietly(progress);
                    if (deleteAfter) backupZip.delete();
                    if (!alive()) return;
                    cachedSiteAt = 0;
                    easyBackupLoadAt = 0;
                    refreshAll();
                    showTab(EasyCore.TAB_HOME);
                    StringBuilder msg = new StringBuilder();
                    msg.append("「").append(outcome.site.name)
                            .append("」已恢复。\n");
                    msg.append(previewText(outcome.preview, backupZip))
                            .append("\n\n");
                    if (!outcome.mariaNote.isEmpty()) {
                        msg.append(outcome.mariaNote).append('\n');
                    }
                    msg.append(outcome.verifyText).append('\n');
                    if (outcome.rollbackSnapshot != null) {
                        msg.append("恢复前的样子已自动备份（")
                                .append(BackupCore.formatWhen(
                                        outcome.rollbackSnapshot
                                                .lastModified()))
                                .append("），想回去就在「备份 / 恢复」"
                                        + "的自动备份里选它。\n");
                    }
                    msg.append("APP 加密保存的密码和密钥不在备份里，"
                            + "后台自动登录等需要重新填一次。");
                    new AlertDialog.Builder(this)
                            .setTitle("恢复完成")
                            .setMessage(msg.toString())
                            .setPositiveButton("知道了", null)
                            .show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    importBusy.set(false);
                    dismissQuietly(progress);
                    if (deleteAfter) backupZip.delete();
                    if (!alive()) return;
                    refreshAll();
                    new AlertDialog.Builder(this)
                            .setTitle("恢复失败")
                            .setMessage(ErrorCore.plain(
                                    "这个备份文件处理不了", e)
                                    + "\n\n恢复前的自动备份还在"
                                    + "「备份 / 恢复」的自动备份里，"
                                    + "可以选它恢复回来。")
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "site-restore").start();
    }

    // ---- separate database export / import (v2.6.0) ------------------------

    private void showDatabaseBackupDialog(SiteStore.Site site) {
        if (site == null) {
            UiKit.toast(this, "还没有网站，先上传源码 zip。");
            return;
        }
        AlertDialog progress = loadingDialog("正在找这个网站的数据库…",
                120_000);
        new Thread(() -> {
            List<DbCore.DbFile> dbs;
            String namedDb;
            try {
                dbs = BackupManager.liveDatabases(store, site);
                namedDb = BackupManager.siteDbName(this, site.id);
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (alive()) UiKit.toast(this, "找数据库时出了点问题，"
                            + "已记在服务器→运行记录。");
                });
                try {
                    AppState.appendLog(this, "找数据库出错（已拦下）："
                            + e);
                } catch (Throwable ignored) { }
                return;
            }
            runOnUiThread(() -> {
                dismissQuietly(progress);
                if (!alive()) return;
                LinearLayout content = new LinearLayout(this);
                content.setOrientation(LinearLayout.VERTICAL);
                content.setPadding(dp(20), dp(12), dp(20), dp(12));
                content.addView(UiKit.label(this,
                        "单独导出数据库，换手机或留底都行。"
                                + "导入恢复前会自动备份当前数据库，"
                                + "导错了能回滚。",
                        14, false, UiKit.textMuted(this)));
                ScrollView scroll = new ScrollView(this);
                scroll.addView(content);
                AlertDialog[] holder = new AlertDialog[1];
                for (DbCore.DbFile d : dbs) {
                    TextView label = UiKit.label(this,
                            "数据库文件：" + d.name + "（"
                                    + HttpServerCore.humanSize(
                                            DbCore.sizeWithWal(d.file))
                                    + "）",
                            14, true, UiKit.textPrimary(this));
                    label.setPadding(0, dp(14), 0, 0);
                    content.addView(label);
                    backupDialogButton(content, "导出数据库文件", () -> {
                        holder[0].dismiss();
                        pendingExportDb = d.file;
                        createDocument(REQ_EXPORT_DB, d.name);
                    });
                    backupDialogButton(content, "导出 SQL 文字版", () -> {
                        holder[0].dismiss();
                        pendingExportDbSql = d.file;
                        pendingExportMariaDb = null;
                        String base = d.name.replaceAll(
                                "\\.(db|sqlite|sqlite3)$", "");
                        createDocument(REQ_EXPORT_DB_SQL, base + ".sql");
                    });
                }
                if (namedDb != null) {
                    TextView label = UiKit.label(this,
                            "数据库：" + namedDb + "（MariaDB）",
                            14, true, UiKit.textPrimary(this));
                    label.setPadding(0, dp(14), 0, 0);
                    content.addView(label);
                    backupDialogButton(content, "导出 SQL 文字版", () -> {
                        holder[0].dismiss();
                        pendingExportDbSql = null;
                        pendingExportMariaDb = namedDb;
                        createDocument(REQ_EXPORT_DB_SQL, namedDb
                                + "-数据库-" + new java.text.SimpleDateFormat(
                                        "yyyyMMdd-HHmm", Locale.ROOT)
                                        .format(new java.util.Date())
                                + ".sql");
                    });
                }
                if (dbs.isEmpty() && namedDb == null) {
                    content.addView(UiKit.label(this,
                            "这个网站还没有数据库。打开网站用一用，"
                                    + "注册、加商品之后再来导出。",
                            14, false, UiKit.textPrimary(this)));
                }
                TextView importTitle = UiKit.label(this, "导入恢复",
                        14, true, UiKit.textPrimary(this));
                importTitle.setPadding(0, dp(16), 0, 0);
                content.addView(importTitle);
                backupDialogButton(content,
                        "导入数据库文件或 SQL 恢复", () -> {
                            holder[0].dismiss();
                            pendingDbImportSite = site;
                            pendingDbImportDbFile = dbs.isEmpty()
                                    ? null : dbs.get(0).file;
                            pendingDbImportMariaDb = namedDb;
                            pickFile(REQ_IMPORT_DB_EASY, "*/*");
                        });
                holder[0] = new AlertDialog.Builder(this)
                        .setTitle("「" + site.name + "」数据库导出 / 导入")
                        .setView(scroll)
                        .setPositiveButton("关闭", null)
                        .create();
                holder[0].show();
            });
        }, "db-backup-dialog").start();
    }

    private void handleDbExportSql(Uri uri) {
        File sqliteFile = pendingExportDbSql;
        String mariaDb = pendingExportMariaDb;
        pendingExportDbSql = null;
        pendingExportMariaDb = null;
        if (sqliteFile == null && mariaDb == null) {
            UiKit.toast(this, "要导出的数据库不见了");
            return;
        }
        AlertDialog progress = loadingDialog("正在导出数据库…", 600_000);
        new Thread(() -> {
            try {
                try (OutputStream out =
                             getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException("写不进去");
                    if (mariaDb != null) {
                        String err = V2Manager.startMaria(this);
                        if (err != null) {
                            throw new IllegalStateException(err);
                        }
                        File tmp = new File(getCacheDir(),
                                "export-maria-" + System.nanoTime()
                                        + ".sql");
                        try {
                            V2Manager.mariaDump(this, mariaDb, tmp);
                            // Stream it: reading a big dump into a
                            // String + getBytes copy OOM-crashes.
                            try (InputStream in =
                                         new java.io.FileInputStream(tmp)) {
                                byte[] buf = new byte[32768];
                                int n;
                                while ((n = in.read(buf)) > 0) {
                                    out.write(buf, 0, n);
                                }
                            }
                        } finally {
                            tmp.delete();
                        }
                    } else {
                        out.write(DatabaseManager.dumpSql(sqliteFile)
                                .getBytes(java.nio.charset
                                        .StandardCharsets.UTF_8));
                    }
                }
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (alive()) UiKit.toast(this,
                            "数据库已导出为 SQL，里面有全部数据，请妥善保管。");
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (alive()) UiKit.toast(this, ErrorCore.plain(
                            "导出失败",
                            e instanceof Exception ? (Exception) e
                                    : new Exception(
                                            "数据库太大了，手机内存不够。"
                                            + "改用「导出数据库文件」试试。")));
                });
            }
        }, "db-export-sql").start();
    }

    private void handleEasyDbImportPicked(Uri uri) {
        SiteStore.Site site = pendingDbImportSite;
        File targetDb = pendingDbImportDbFile;
        String mariaDb = pendingDbImportMariaDb;
        pendingDbImportSite = null;
        pendingDbImportDbFile = null;
        pendingDbImportMariaDb = null;
        if (site == null) return;
        AlertDialog progress = loadingDialog("正在检查要导入的数据…",
                180_000);
        new Thread(() -> {
            File tmp = null;
            try {
                tmp = BackupManager.copyToCache(this, uri, "db-import",
                        500L * 1024 * 1024);
                boolean isSqlite = DbCore.isSqliteFile(tmp);
                String sqlText = null;
                String preview;
                if (isSqlite) {
                    String integrity = null;
                    try {
                        integrity = DatabaseManager.integrityCheck(tmp);
                    } catch (Exception ignored) { }
                    if (integrity != null && !"ok".equals(integrity)) {
                        throw new IllegalStateException(
                                "这个数据库文件不完整（检查没通过），"
                                        + "已取消，原数据库没有动。");
                    }
                    StringBuilder sb = new StringBuilder("数据库文件，里面有：\n");
                    int shown = 0;
                    for (DatabaseManager.TableInfo t
                            : DatabaseManager.listTables(tmp)) {
                        if (shown++ >= 12) break;
                        sb.append("· ")
                                .append(AdminCore.friendlyTableLabel(t.name))
                                .append("（").append(t.name).append("）：")
                                .append(t.rowCount).append(" 条\n");
                    }
                    preview = sb.toString().trim();
                } else {
                    sqlText = BackupManager.readTextFile(tmp,
                            64L * 1024 * 1024);
                    List<String> statements =
                            BackupCore.splitSqlStatements(sqlText);
                    if (statements.isEmpty()) {
                        throw new IllegalStateException(
                                "这个文件既不是数据库文件，也不是 SQL 数据，"
                                        + "已取消，原数据库没有动。");
                    }
                    java.util.Map<String, Long> counts =
                            BackupCore.parseMariaDumpCounts(sqlText);
                    StringBuilder sb = new StringBuilder(
                            "SQL 数据文件，共 " + statements.size()
                                    + " 条语句");
                    if (!counts.isEmpty()) {
                        sb.append("，里面有：\n");
                        int shown = 0;
                        for (java.util.Map.Entry<String, Long> e
                                : BackupCore.sortedCounts(counts)) {
                            if (shown++ >= 12) break;
                            sb.append("· ")
                                    .append(AdminCore.friendlyTableLabel(
                                            e.getKey()))
                                    .append("（").append(e.getKey())
                                    .append("）：约 ").append(e.getValue())
                                    .append(" 条\n");
                        }
                    }
                    preview = sb.toString().trim();
                }
                final File importFile = tmp;
                final String importSql = sqlText;
                final boolean importIsSqlite = isSqlite;
                final String shownPreview = preview;
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) { importFile.delete(); return; }
                    new AlertDialog.Builder(this)
                            .setTitle("导入恢复数据库？")
                            .setMessage(shownPreview + "\n\n将导入到「"
                                    + site.name + "」"
                                    + (targetDb != null
                                            ? "的数据库 " + targetDb.getName()
                                            : mariaDb != null
                                                    ? "的数据库 " + mariaDb
                                                    : "")
                                    + "。当前数据库会先自动备份，"
                                    + "导入错了能回滚。")
                            .setPositiveButton("导入恢复", (d, w) ->
                                    doDbImport(site, targetDb, mariaDb,
                                            importFile, importSql,
                                            importIsSqlite))
                            .setNegativeButton("取消",
                                    (d, w) -> importFile.delete())
                            .setOnCancelListener(d -> importFile.delete())
                            .show();
                });
            } catch (Throwable e) {
                if (tmp != null) tmp.delete();
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("这个文件导入不了")
                            .setMessage(ErrorCore.plain("没成功",
                                    e instanceof Exception
                                            ? (Exception) e
                                            : new Exception(
                                                    "文件太大了（SQL 上限 64MB），"
                                                    + "或手机内存不够。"
                                                    + "原数据库没有动。")))
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "db-import-preview").start();
    }

    private void doDbImport(SiteStore.Site site, File targetDb,
                            String mariaDb, File importFile, String sqlText,
                            boolean isSqlite) {
        AlertDialog progress = loadingDialog(
                "正在导入数据库（先自动备份当前数据库）…", 900_000);
        new Thread(() -> {
            try {
                boolean wasRunning = ServerService.isRunning()
                        && site.id.equals(AppState.currentSiteId(this));
                if (wasRunning) {
                    ServerService.stop(this);
                    long deadline = System.currentTimeMillis() + 8000;
                    while (ServerService.isRunning()
                            && System.currentTimeMillis() < deadline) {
                        Thread.sleep(200);
                    }
                }
                File backupDir = new File(site.dataDir, "db-backups");
                String note;
                if (isSqlite) {
                    if (targetDb == null && mariaDb != null) {
                        throw new IllegalStateException(
                                "这个网站用的是 MariaDB 数据库，"
                                        + "不能导入数据库文件，请导入 SQL。");
                    }
                    File target = targetDb != null ? targetDb
                            : new File(site.dataDir, "database.sqlite3");
                    if (target.isFile()) {
                        DatabaseManager.checkpoint(target);
                    }
                    File backup = DbCore.importDatabase(
                            importFile, target, backupDir);
                    note = "数据库文件已导入"
                            + (backup != null
                                    ? "，原数据库已自动备份。" : "。");
                } else if (targetDb != null) {
                    if (sqlText.contains("MariaDB dump")
                            || sqlText.contains("MySQL dump")) {
                        throw new IllegalStateException(
                                "这是 MariaDB/MySQL 的 SQL，"
                                        + "这个网站的数据库文件用不了，"
                                        + "原数据库没有动。");
                    }
                    DatabaseManager.checkpoint(targetDb);
                    DbCore.backupDatabase(targetDb, backupDir, 5);
                    int ran = DatabaseManager.importSql(targetDb, sqlText);
                    note = "SQL 已导入（" + ran
                            + " 条语句），原数据库已自动备份。";
                } else if (mariaDb != null) {
                    if (sqlText.contains("手机服务器数据库导出（SQLite）")) {
                        throw new IllegalStateException(
                                "这是数据库文件的 SQL，这个网站用的是 "
                                        + "MariaDB，用不了，原数据库没有动。");
                    }
                    String err = V2Manager.startMaria(this);
                    if (err != null) throw new IllegalStateException(err);
                    backupDir.mkdirs();
                    File dump = new File(backupDir, "maria-" + mariaDb
                            + "-" + new java.text.SimpleDateFormat(
                                    "yyyyMMdd-HHmmss", Locale.ROOT)
                                    .format(new java.util.Date()) + ".sql");
                    V2Manager.mariaDump(this, mariaDb, dump);
                    V2Manager.mariaImport(this, mariaDb, importFile);
                    note = "SQL 已导入 MariaDB，原数据库已自动备份为 "
                            + dump.getName() + "。";
                } else {
                    throw new IllegalStateException(
                            "这个网站还没有数据库，先打开网站用一用，"
                                    + "或用整站备份恢复。");
                }
                String verify = wasRunning
                        ? BackupManager.startAndVerify(this, site) : "";
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    importFile.delete();
                    if (!alive()) return;
                    easyDbLoadAt = 0;
                    refreshAll();
                    new AlertDialog.Builder(this)
                            .setTitle("导入完成")
                            .setMessage(note
                                    + (verify.isEmpty() ? "" : "\n" + verify))
                            .setPositiveButton("知道了", null)
                            .show();
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    importFile.delete();
                    if (!alive()) return;
                    refreshAll();
                    new AlertDialog.Builder(this)
                            .setTitle("导入失败")
                            .setMessage(ErrorCore.plain("导入失败",
                                    e instanceof Exception
                                            ? (Exception) e
                                            : new Exception(
                                                    "文件太大了或手机内存不够。"
                                                    + "当前数据库的自动备份还在。"))
                                    + "\n\n当前数据库的自动备份在网站数据区"
                                    + " db-backups 里，可以恢复回来。")
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "db-import").start();
    }

    private void handleBackupPicked(Uri uri) {
        String targetId = pendingRestoreHasTarget
                ? pendingRestoreTargetId : null;
        pendingRestoreTargetId = null;
        pendingRestoreHasTarget = false;
        SiteStore.Site target = targetId == null ? null
                : store.loadSite(targetId);
        AlertDialog progress = loadingDialog("正在读取备份文件…", 180_000);
        new Thread(() -> {
            try {
                File tmp = BackupManager.copyToCache(this, uri,
                        "restore-backup",
                        SiteStore.MAX_TOTAL_UNCOMPRESSED,
                        null, uriSize(uri));
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) { tmp.delete(); return; }
                    confirmRestoreFile(tmp, target, true);
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("这个文件恢复不了")
                            .setMessage(ErrorCore.plain("没成功",
                                    e instanceof Exception
                                            ? (Exception) e
                                            : new Exception(
                                                    "备份文件太大了或手机内存不够，"
                                                    + "现在的网站没有动。")))
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "backup-picked").start();
    }

    private void handleDbImportPicked(Uri uri) {
        // Advanced database tab: SQLite file or SQL, both auto-backup
        // the current database first (DatabaseUi does the swap).
        new Thread(() -> {
            File tmp = null;
            try {
                tmp = BackupManager.copyToCache(this, uri, "db-import",
                        500L * 1024 * 1024);
                final File importFile = tmp;
                if (DbCore.isSqliteFile(importFile)) {
                    String integrity = null;
                    try {
                        integrity = DatabaseManager.integrityCheck(importFile);
                    } catch (Exception ignored) { }
                    if (integrity != null && !"ok".equals(integrity)) {
                        importFile.delete();
                        runOnUiThread(() -> UiKit.toast(this,
                                "这个文件不是完好的 SQLite 数据库"
                                + "（完整性检查没通过），已取消，原数据库没动。"));
                        return;
                    }
                    runOnUiThread(() -> {
                        if (!alive()) { importFile.delete(); return; }
                        new AlertDialog.Builder(this)
                            .setTitle("导入替换当前数据库？")
                            .setMessage("当前数据库会先自动备份，"
                                    + "再被导入的文件替换。")
                            .setPositiveButton("导入替换", (d, w) -> {
                                if (databaseUi != null) {
                                    databaseUi.importFromFile(importFile);
                                } else {
                                    importFile.delete();
                                }
                            })
                            .setNegativeButton("取消",
                                    (d, w) -> importFile.delete())
                            .show();
                    });
                } else {
                    String sql = BackupManager.readTextFile(importFile,
                            64L * 1024 * 1024);
                    if (BackupCore.splitSqlStatements(sql).isEmpty()) {
                        importFile.delete();
                        runOnUiThread(() -> UiKit.toast(this,
                                "这个文件既不是 SQLite 数据库，也不是 SQL，"
                                + "已取消，原数据库没动。"));
                        return;
                    }
                    runOnUiThread(() -> {
                        if (!alive()) { importFile.delete(); return; }
                        new AlertDialog.Builder(this)
                            .setTitle("导入 SQL 替换当前数据库？")
                            .setMessage("当前数据库会先自动备份，"
                                    + "再导入这个 SQL。导入失败会自动回滚。")
                            .setPositiveButton("导入替换", (d, w) -> {
                                if (databaseUi != null) {
                                    databaseUi.importSqlFromFile(importFile);
                                } else {
                                    importFile.delete();
                                }
                            })
                            .setNegativeButton("取消",
                                    (d, w) -> importFile.delete())
                            .show();
                    });
                }
            } catch (Throwable e) {
                if (tmp != null) tmp.delete();
                runOnUiThread(() -> {
                    if (alive()) UiKit.toast(this, ErrorCore.plain(
                            "读取导入文件失败",
                            e instanceof Exception ? (Exception) e
                                    : new Exception(
                                            "文件太大了（SQL 上限 64MB），"
                                            + "或手机内存不够。"
                                            + "原数据库没有动。")));
                });
            }
        }, "db-import-advanced").start();
    }

    private void handleDbExport(Uri uri) {
        File src = pendingExportDb;
        pendingExportDb = null;
        if (src == null || !src.isFile()) {
            UiKit.toast(this, "要导出的数据库不见了");
            return;
        }
        new Thread(() -> {
            try {
                // Flush WAL first so the exported file is complete.
                DatabaseManager.checkpoint(src);
                try (OutputStream out =
                             getContentResolver().openOutputStream(uri);
                     InputStream in = new java.io.FileInputStream(src)) {
                    if (out == null) throw new IllegalStateException("写不进去");
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                runOnUiThread(() -> {
                    if (alive()) UiKit.toast(this,
                            "数据库已导出：" + src.getName()
                                    + "，里面有全部数据，请妥善保管。");
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    if (alive()) UiKit.toast(this, ErrorCore.plain(
                            "导出失败",
                            e instanceof Exception ? (Exception) e
                                    : new Exception(e)));
                });
            }
        }, "db-export").start();
    }

    private void handleSiteExport(Uri uri) {
        String siteId = pendingExportSiteId;
        pendingExportSiteId = null;
        SiteStore.Site site = siteId != null ? store.loadSite(siteId)
                : store.loadSite(AppState.currentSiteId(this));
        if (site == null) {
            UiKit.toast(this, "还没有站点");
            return;
        }
        AlertDialog progress = loadingDialog(
                "正在打包整站备份，请稍等…", 600_000);
        new Thread(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("写不进去");
                BackupManager.exportSite(this, store, site, out, "export");
                AppState.appendLog(this, "已导出整站备份：" + site.name);
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (!alive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("整站备份已导出")
                            .setMessage("「" + site.name + "」的整站备份"
                                    + "已存好，里面有网站文件、图片"
                                    + "和全部数据（用户、订单、商品）。\n\n"
                                    + "请像保管密码一样保管这个文件。"
                                    + "以后恢复：点「备份 / 恢复」→"
                                    + "「导入备份恢复」，选这个文件。")
                            .setPositiveButton("知道了", null)
                            .show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    dismissQuietly(progress);
                    if (alive()) UiKit.toast(this,
                            ErrorCore.plain("导出失败", e));
                });
            }
        }, "site-export").start();
    }

    private String queryDisplayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(
                uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) { }
        String seg = uri.getLastPathSegment();
        return seg != null ? seg : "我的站点";
    }

    private void saveSettingsFromUi() {
        if (portEdit == null) return;
        int port = AppState.port(this);
        try {
            int p = Integer.parseInt(portEdit.getText().toString().trim());
            if (p >= 1024 && p <= 65535) port = p;
            else UiKit.toast(this, "端口要在 1024–65535 之间，已保留原来的 " + port);
        } catch (Exception ignored) {
            UiKit.toast(this, "端口没看懂，已保留原来的 " + port);
        }
        portEdit.setText(String.valueOf(port));
        AppState.setPassword(this, passwordEdit.getText().toString());
        AppState.prefs(this).edit()
                .putInt("port", port)
                .putBoolean("localhostOnly", localhostSwitch.isChecked())
                .putBoolean("directoryListing", listingSwitch.isChecked())
                .putBoolean("autostart", autostartSwitch.isChecked())
                .putBoolean("keepAwake", keepAwakeSwitch.isChecked())
                .apply();
    }

    private String localAddress() {
        return "http://127.0.0.1:" + AppState.port(this) + "/";
    }

    private String lanAddress() {
        if (AppState.localhostOnly(this)) return null;
        NetCore.LanPick pick = AppState.lanPick();
        if (pick == null || pick.vpnOnly) return null;
        return "http://" + pick.ip + ":" + AppState.port(this) + "/";
    }

    private void copyAddress() {
        String addr = lanAddress() != null ? lanAddress() : localAddress();
        if (UiKit.copyText(this, "手机服务器地址", addr)) {
            UiKit.toast(this, "地址已复制：" + addr);
        } else {
            UiKit.toast(this, "复制没成功，长按地址手动复制一下：" + addr);
        }
    }

    private void openInBrowser() {
        openBrowserPath("");
    }

    /** Open a path on this site in the browser, starting the server
        first when needed (v2.5.3: also used for the site admin). */
    private void openBrowserPath(String path) {
        String url = path == null || path.isEmpty()
                ? localAddress()
                : AdminCore.adminUrl(localAddress(), path);
        if (ServerService.isRunning()) {
            launchBrowser(url);
            return;
        }
        // Don't send the user to a dead address: start first, then
        // open once the server is actually listening.
        UiKit.toast(this, "网站还没启动，正在先启动，稍等几秒自动打开…");
        ServerService.start(this);
        openBrowserPathWhenReady(path, null);
    }

    /** Wait until the server runs (as expectSiteName when given,
        after a site switch + restart), then open the path. Bounded:
        gives up with a plain message instead of spinning forever. */
    private void openBrowserPathWhenReady(String path, String expectSiteName) {
        waitServerReady(expectSiteName, () -> launchBrowser(
                path == null || path.isEmpty()
                        ? localAddress()
                        : AdminCore.adminUrl(localAddress(), path)));
    }

    /** Bounded wait for the server, then run on the UI thread. */
    private void waitServerReady(String expectSiteName, Runnable then) {
        new Thread(() -> {
            boolean ready = false;
            for (int i = 0; i < 60; i++) {
                if (ServerService.isRunning()
                        && (expectSiteName == null
                                || expectSiteName.equals(
                                        ServerService.runningSiteName()))) {
                    ready = true;
                    break;
                }
                try { Thread.sleep(250); }
                catch (InterruptedException e) { return; }
            }
            final boolean ok = ready;
            runOnUiThread(() -> {
                if (!alive()) return;
                if (ok) {
                    then.run();
                } else {
                    String err = ServerService.lastError();
                    UiKit.toast(this, err != null && !err.isEmpty()
                            ? "网站没启动成功：" + err
                            : "网站启动得有点慢，稍等几秒再点一次。");
                }
            });
        }, "open-after-start").start();
    }

    private void launchBrowser(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            UiKit.toast(this, ErrorCore.plain("打不开浏览器", e));
        }
    }

    /**
     * 外网通道诊断: DNS/TCP/SSH-banner/TLS per provider, copyable
     * report so one screenshot localizes the blocked stage.
     */
    private void runTunnelDiag() {
        UiKit.toast(this, "正在诊断外网通道，约需 10-30 秒…");
        new Thread(() -> {
            String report;
            try {
                report = TunnelDiag.run();
            } catch (Exception e) {
                report = "诊断本身出错：" + e.getClass().getSimpleName()
                        + ": " + e.getMessage();
            }
            final String finalReport = report;
            AppState.appendLog(this, "外网通道诊断完成");
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                android.widget.ScrollView scroll =
                        new android.widget.ScrollView(this);
                TextView tv = new TextView(this);
                tv.setText(finalReport);
                tv.setTextIsSelectable(true);
                tv.setPadding(dp(16), dp(12), dp(16), dp(12));
                scroll.addView(tv);
                new AlertDialog.Builder(this)
                        .setTitle("外网通道诊断结果")
                        .setView(scroll)
                        .setPositiveButton("复制结果", (d, w) -> {
                            UiKit.toast(this, UiKit.copyText(this,
                                    "外网通道诊断", finalReport)
                                    ? "诊断结果已复制，发给开发者即可"
                                    : "复制没成功，长按上面的文字手动复制。");
                        })
                        .setNegativeButton("关闭", null)
                        .show();
            });
        }, "tunnel-diag").start();
    }

    /**
     * 本机自检: real loopback request to the homepage, interpreted in
     * plain Chinese (server listening? status? bytes? PHP executed?
     * newest PHP error?) with a next step. Runs off the main thread.
     */
    private void runSelfCheck() {
        UiKit.toast(this, "正在本机自检，稍等…");
        final boolean running = ServerService.isRunning();
        final int port = AppState.port(this);
        new Thread(() -> {
          try {
            SelfCheckCore.Probe probe = null;
            long homepageMs = -1;
            if (running) {
                long t0 = System.currentTimeMillis();
                probe = probeHomepage(port);
                homepageMs = System.currentTimeMillis() - t0;
            }
            SiteStore.Site site = store.loadSite(AppState.currentSiteId(this));
            boolean phpSite = site != null && "PHP".equals(site.type);
            String lastPhpError = "";
            if (site != null) {
                java.util.List<String> lines =
                        PhpCgiCore.readErrorLogTail(site.dataDir, 5);
                if (!lines.isEmpty()) lastPhpError = lines.get(lines.size() - 1);
            }
            String report = SelfCheckCore.diagnose(running, probe, phpSite,
                    AppState.phpRuntimeAvailable(this), lastPhpError);
            if (running && probe != null && probe.connected
                    && probe.status >= 200 && probe.status < 300
                    && !probe.bodySnippet.isEmpty()) {
                java.util.List<String> refs = SelfCheckCore.extractLocalRefs(
                        probe.bodySnippet, "/");
                java.util.List<String[]> rows = new java.util.ArrayList<>();
                int limit = Math.min(refs.size(), 14);
                for (int i = 0; i < limit; i++) {
                    String ref = refs.get(i);
                    SelfCheckCore.Probe rp = probePath(port, ref);
                    rows.add(new String[]{ref,
                            String.valueOf(rp.connected ? rp.status : -1),
                            String.valueOf(rp.bodyBytes)});
                }
                report += SelfCheckCore.assetReport(rows);
            }
            if (site != null) {
                SiteConfig scfg = SiteConfig.load(store.siteDirOf(site));
                report += SelfCheckCore.phpReport(phpSite,
                        AppState.phpRuntimeAvailable(this), scfg.phpPool,
                        scfg.phpOpcache, homepageMs,
                        com.phoneserver.app.core.SiteDiagCore
                                .diagnose(site.filesDir).summary());
            }
            AppState.appendLog(this, "本机自检：" + report.replace("\n", " "));
            final String finalReport = report;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                TextView tv = new TextView(this);
                tv.setText(finalReport);
                tv.setTextSize(14f);
                tv.setPadding(dp(20), dp(12), dp(20), dp(12));
                tv.setTextIsSelectable(true);
                ScrollView sv = new ScrollView(this);
                sv.addView(tv);
                new AlertDialog.Builder(this)
                        .setTitle("本机自检结果")
                        .setView(sv)
                        .setPositiveButton("知道了", null)
                        .setNeutralButton("浏览器打开首页",
                                (d, w) -> openInBrowser())
                        .show();
            });
          } catch (Throwable e) {
            try {
                AppState.appendLog(this, "本机自检出错（已拦下）："
                        + e);
            } catch (Throwable ignored) { }
            runOnUiThread(() -> {
                if (alive()) UiKit.toast(this,
                        "自检没跑完，已记在服务器→运行记录。"
                        + "网站本身不受影响。");
            });
          }
        }, "self-check").start();
    }

    private SelfCheckCore.Probe probeHomepage(int port) {
        return probePath(port, "/");
    }

    private SelfCheckCore.Probe probePath(int port, String path) {
        SelfCheckCore.Probe probe = new SelfCheckCore.Probe();
        java.net.Socket socket = new java.net.Socket();
        try {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(15000);
            OutputStream out = socket.getOutputStream();
            String safePath = path.replace(" ", "%20")
                    .replace("\r", "").replace("\n", "");
            out.write(("GET " + safePath + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nAccept: text/html,*/*\r\n"
                    + "User-Agent: PhoneServer-SelfCheck\r\n"
                    + "Connection: close\r\n\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            int n;
            while ((n = in.read(chunk)) >= 0) {
                buf.write(chunk, 0, n);
                if (buf.size() > 1024 * 1024) break;
            }
            return SelfCheckCore.parseResponse(buf.toByteArray());
        } catch (Exception e) {
            probe.connectError = e.getMessage() != null
                    ? e.getMessage() : String.valueOf(e);
            return probe;
        } finally {
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    /** v6.9.0 one-tap long-run health check: live readings only. */
    private void showLongRunHealth() {
        com.phoneserver.app.core.LongRunCore.Status s =
                new com.phoneserver.app.core.LongRunCore.Status();
        s.modeOn = AppState.safeBoolean(this,
                com.phoneserver.app.core.LongRunCore.PREF_MODE, false);
        s.workers = AppState.safeInt(this,
                com.phoneserver.app.core.LongRunCore.PREF_WORKERS, 2);
        s.webRunning = ServerService.isRunning();
        s.phpRunning = s.webRunning
                && AppState.phpRuntimeAvailable(this);
        s.dbRunning = V2Manager.mariaRunning();
        s.tunnelOn = ServerService.tunnelState()
                == ServerService.TunnelState.ON;
        s.tunnelError = ServerService.tunnelError();
        s.domain = AppState.customDomain(this);
        s.webPort = AppState.port(this);
        s.uptimeMs = ServerService.uptimeMs();
        s.autostartOn = AppState.autostart(this);
        s.lastDbBackupMs = AppState.safeLong(this,
                "longrun_last_db_backup", 0);
        s.lastFullBackupMs = AppState.safeLong(this,
                "longrun_last_full_backup", 0);
        try {
            java.io.File bin = new java.io.File(
                    getApplicationInfo().nativeLibraryDir,
                    "libcloudflared.so");
            s.cloudflaredBundled = bin.isFile();
        } catch (Throwable ignored) { }
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(POWER_SERVICE);
            s.batteryExempt = pm != null
                    && pm.isIgnoringBatteryOptimizations(
                            getPackageName());
        } catch (Throwable ignored) { }
        try {
            android.content.Intent bat = registerReceiver(null,
                    new android.content.IntentFilter(
                            android.content.Intent
                                    .ACTION_BATTERY_CHANGED));
            if (bat != null) s.tempTenthsC = bat.getIntExtra(
                    android.os.BatteryManager.EXTRA_TEMPERATURE, -1);
        } catch (Throwable ignored) { }
        try {
            android.os.StatFs fs = new android.os.StatFs(
                    getFilesDir().getAbsolutePath());
            s.diskFreeMb = fs.getAvailableBytes() / (1024 * 1024);
        } catch (Throwable ignored) { }
        try {
            com.phoneserver.app.core.MonitorCore.Sample sample =
                    MetricsStore.readNow(this);
            s.cpuMemText = "CPU（本应用占整机）"
                    + (sample.cpuPct < 0 ? "暂不可用"
                            : sample.cpuPct + "%")
                    + "，整机内存占用 "
                    + (sample.memPct < 0 ? "暂不可用"
                            : sample.memPct + "%");
        } catch (Throwable ignored) { }
        try {
            com.phoneserver.app.core.SiteStore.Site site =
                    store.loadSite(AppState.currentSiteId(this));
            if (site != null) {
                s.siteRoot = site.filesDir.getAbsolutePath();
                s.logDir = new java.io.File(site.dataDir,
                        "php").getAbsolutePath();
                com.phoneserver.app.core.SiteConfig cfg =
                        com.phoneserver.app.core.SiteConfig.load(
                                store.siteDirOf(site));
                if (cfg != null) s.memoryMb = cfg.phpMemoryMb;
            }
        } catch (Throwable ignored) { }
        StringBuilder sb = new StringBuilder();
        for (String line : com.phoneserver.app.core.LongRunCore
                .statusLines(s, System.currentTimeMillis())) {
            sb.append("· ").append(line).append("\n");
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("长期运行健康检查")
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null)
                .show();
    }

    private void openBatterySettings() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                UiKit.toast(this, "已经是不优化状态了，服务器不容易被系统杀掉。");
                return;
            }
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                UiKit.toast(this, "请到系统设置里手动允许「VEYR Server」后台运行。");
            }
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    // ---- refresh ---------------------------------------------------------

    /** Light refresh: only the visible tab is rebuilt. v1.3 rebuilt the
        site list, re-read logs and refreshed the domain page on every
        resume, all on the main thread. */
    private void refreshAll() {
        heroIconForce = true; // site/icon may have just changed
        refreshHeader();
        cachedSiteAt = 0; // force site re-read after data-changing actions
        lastStatusSig = null;
        refreshStatus();
        if (currentTab == EasyCore.TAB_MY_SITES) {
            refreshEasySiteList();
            if (panelBuilt[1]) loadSiteSettingsIntoUi();
            if (domainUi != null) domainUi.refresh();
        } else if (currentTab == EasyCore.TAB_MONITOR && panelBuilt[4]) {
            refreshLogs();
        }
    }

    /** Current site, cached 5s so the 1s ticker does no file IO. */
    private SiteStore.Site currentSiteCached() {
        String id = AppState.currentSiteId(this);
        long now = System.currentTimeMillis();
        if (cachedSite != null && id.equals(cachedSiteId)
                && now - cachedSiteAt < 5000) {
            return cachedSite;
        }
        cachedSite = store.loadSite(id);
        cachedSiteId = id;
        cachedSiteAt = now;
        return cachedSite;
    }

    // ---- v4.2.9 AI管家全自动开店 bridges (AutoShopUi) ----
    SiteStore.Site autoShopCurrentSite() {
        // Bypass the 5s cache: right after a deploy it is stale.
        return store.loadSite(AppState.currentSiteId(this));
    }

    boolean autoShopHasRealSite(SiteStore.Site site) {
        return hasRealSite(site);
    }

    SiteStore autoShopStore() { return store; }

    void autoShopPickZip() { pickZip(null); }

    void autoShopInstallTemplate() { installBundledTemplate(null); }

    void autoShopGoDomain() { goAdvanced(3); }

    void autoShopPrepareStart() {
        saveSettingsFromUi();
        ensureFreePort();
    }

    void autoShopRefresh() { refreshAll(); }

    private void refreshStatus() {
        if (statusText == null && easyStatusText == null) return;
        boolean running = ServerService.isRunning();
        SiteStore.Site site = currentSiteCached();
        // Signature gate: when nothing but the clock/counters moved,
        // update only those three numbers and return. The full path
        // (address strings, public-status switch, prefs reads) runs
        // on real state changes, not every second.
        String sig = running + "|" + (site == null ? "" : site.id)
                + "|" + AppState.port(this)
                + "|" + AppState.localhostOnly(this)
                + "|" + ServerService.tunnelState()
                + "|" + ServerService.tunnelUrl()
                + "|" + ServerService.tunnelError()
                + "|" + ServerService.tunnelProgress()
                + "|" + AppState.domainMode(this)
                + "|" + AppState.customDomain(this)
                + "|" + ServerService.lastError();
        if (sig.equals(lastStatusSig)) {
            if (running && uptimeVal != null) {
                long upSec = ServerService.uptimeMs() / 1000;
                UiKit.setTextIfChanged(uptimeVal, String.format(Locale.ROOT,
                        "%d:%02d:%02d", upSec / 3600,
                        (upSec % 3600) / 60, upSec % 60));
                UiKit.setTextIfChanged(requestsVal,
                        DashboardCore.visitText(
                                VisitStats.todayExternal(this),
                                VisitStats.totalExternal(this)));
                UiKit.setTextIfChanged(bytesVal, HttpServerCore.humanSize(
                        ServerService.bytesServed()));
            }
            return;
        }
        lastStatusSig = sig;
        if (statusText != null && running) {
            UiKit.setTextIfChanged(statusText, "运行中");
            statusDot.setState(UiKit.success(this), true);
            UiKit.setTextIfChanged(startStopBtn, "停止网站");
            long upSec = ServerService.uptimeMs() / 1000;
            UiKit.setTextIfChanged(uptimeVal, String.format(Locale.ROOT,
                    "%d:%02d:%02d", upSec / 3600, (upSec % 3600) / 60, upSec % 60));
            UiKit.setTextIfChanged(requestsVal,
                    DashboardCore.visitText(
                            VisitStats.todayExternal(this),
                            VisitStats.totalExternal(this)));
            UiKit.setTextIfChanged(bytesVal,
                    HttpServerCore.humanSize(ServerService.bytesServed()));
            UiKit.setTextIfChanged(statsText, "");
        } else if (statusText != null) {
            UiKit.setTextIfChanged(statusText, "已停止");
            statusDot.setState(UiKit.danger(this), false);
            UiKit.setTextIfChanged(startStopBtn, "启动网站");
            UiKit.setTextIfChanged(uptimeVal, "—");
            UiKit.setTextIfChanged(requestsVal,
                    DashboardCore.visitText(
                            VisitStats.todayExternal(this),
                            VisitStats.totalExternal(this)));
            UiKit.setTextIfChanged(bytesVal, "—");
            String err = ServerService.lastError();
            UiKit.setTextIfChanged(statsText, err != null && !err.isEmpty()
                    ? "上次启动失败：" + err : "");
        }
        if (currentSiteText != null) {
            UiKit.setTextIfChanged(currentSiteText, site == null
                    ? "当前网站：还没有（先选源码 zip）"
                    : "当前网站：" + site.name + "（" + site.typeLabel + "，"
                    + site.fileCount + " 个文件，"
                    + HttpServerCore.humanSize(site.totalBytes) + "）");
        }
        if (localAddressText != null) {
            UiKit.setTextIfChanged(localAddressText, localAddress());
        }
        String lan = lanAddress();
        NetCore.LanPick pick = AppState.lanPick();
        if (lanAddressText != null) UiKit.setTextIfChanged(
                lanAddressText, lan != null ? lan
                : AppState.localhostOnly(this)
                ? "仅本机模式，其他设备打不开"
                : pick != null && pick.vpnOnly
                ? "未检测到 Wi-Fi 地址（现在只有 VPN 地址 " + pick.ip
                        + "，同一 Wi-Fi 的设备打不开；连上 Wi-Fi 后这里会自动显示）"
                : "未检测到，请确认已连 Wi-Fi");
        refreshPublicStatus();
        refreshEasyHome();
    }

    private void refreshPublicStatus() {
        if (publicStatusText == null) return;
        if (publicSwitchBtn != null) {
            publicSwitchBtn.setVisibility(
                    ServerService.tunnelState() == ServerService.TunnelState.ON
                    && !"custom".equals(ServerService.tunnelProviderId())
                    ? View.VISIBLE : View.GONE);
        }
        ServerService.TunnelState st = ServerService.tunnelState();
        boolean custom = DomainCore.isCustomConfigured(
                AppState.domainMode(this), AppState.customDomain(this));
        switch (st) {
            case ON:
                boolean fixedOk = FreeDomainSync.syncedForCurrent(
                        this, ServerService.tunnelUrl());
                boolean fixedBad = FreeDomainSync.configured(this)
                        && !fixedOk;
                UiKit.setTextIfChanged(publicStatusText, fixedBad
                        ? "已开启 · 固定域名还没同步成功"
                        : custom
                        ? "已开启 · 固定网址 · 没有提示页"
                        : "已开启 · " + ServerService.tunnelSpeedNote());
                UiKit.setTextColorIfChanged(publicStatusText, UiKit.textPrimary(this));
                publicDot.setState(fixedBad ? UiKit.warning(this)
                        : UiKit.success(this), true);
                UiKit.setTextIfChanged(publicUrlText,
                        (fixedOk
                            ? "https://" + FreeDomainSync.domain(this)
                                + "\n（打开自动跳到商城，通道网址："
                                + ServerService.tunnelUrl() + "）"
                            : fixedBad
                            ? ServerService.tunnelUrl()
                                + "\n固定域名 https://"
                                + FreeDomainSync.domain(this)
                                + " 还没同步成功，现在别发这个，"
                                + "先发上面通道网址。\n同步状态："
                                + FreeDomainSync.status(this)
                            : ServerService.tunnelUrl())
                        + (ServerService.tunnelLimitNote().isEmpty() ? ""
                            : "\n" + ServerService.tunnelLimitNote()));
                UiKit.setTextIfChanged(publicToggleBtn, "关闭（别人就打不开了）");
                break;
            case CONNECTING:
                UiKit.setTextIfChanged(publicStatusText, "连接中…");
                UiKit.setTextColorIfChanged(publicStatusText, UiKit.textPrimary(this));
                publicDot.setState(UiKit.warning(this), true);
                String progress = ServerService.tunnelProgress();
                UiKit.setTextIfChanged(publicUrlText,
                        (progress == null || progress.isEmpty()
                            ? "正在生成网址…" : progress)
                        + "可以点「取消开启」停下。");
                UiKit.setTextIfChanged(publicToggleBtn, "取消开启");
                break;
            case FAILED:
                boolean retrying = ServerService.tunnelRetrying();
                UiKit.setTextIfChanged(publicStatusText,
                        retrying ? "暂时连不上，自动重试中" : "开启失败");
                UiKit.setTextColorIfChanged(publicStatusText, UiKit.textPrimary(this));
                publicDot.setState(retrying ? UiKit.warning(this)
                        : UiKit.danger(this), retrying);
                String err = ServerService.tunnelError();
                UiKit.setTextIfChanged(publicUrlText,
                        (retrying ? ServerService.tunnelRetryNote()
                                + "\n" : "")
                        + (err != null && !err.isEmpty()
                        ? err : "请检查网络后重试。"));
                UiKit.setTextIfChanged(publicToggleBtn,
                        retrying ? "不等了，现在就重试"
                                : "再试一次生成网址");
                break;
            default:
                UiKit.setTextIfChanged(publicStatusText, "未开启");
                UiKit.setTextColorIfChanged(publicStatusText, UiKit.textMuted(this));
                publicDot.setState(UiKit.textMuted(this), false);
                // One short line; the long version lives in the
                // folded 「说明」above (v2.0 showed it as a blue
                // paragraph — the screenshot complaint).
                UiKit.setTextIfChanged(publicUrlText, custom
                        ? "固定网址：" + AppState.customDomain(this)
                        : "开启后自动生成网址，别人不用连你家 Wi-Fi 也能打开");
                UiKit.setTextIfChanged(publicToggleBtn, "让别人也能打开");
                break;
        }
    }

    private void refreshSiteList() {
        if (siteListLayout == null) return;
        siteListLayout.removeAllViews();
        List<SiteStore.Site> sites = store.listSites();
        String currentId = AppState.currentSiteId(this);
        if (sites.isEmpty()) {
            siteListLayout.addView(UiKit.emptyState(this, UiKit.ICON_GLOBE,
                    "还没有站点",
                    "点上面的「上传源码 zip」，把你的网站放进来。"));
            return;
        }
        for (SiteStore.Site site : sites) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16), dp(14), dp(16), dp(12));
            row.setBackground(UiKit.glass(this, 20));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(12);
            row.setLayoutParams(rowLp);
            boolean isCurrent = site.id.equals(currentId);
            LinearLayout nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            nameRow.addView(siteIconView(site, 40));
            TextView nameTv = UiKit.label(this,
                    site.name + "  ·  " + site.typeLabel,
                    16, true, UiKit.textPrimary(this));
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nameLp.leftMargin = dp(10);
            nameTv.setLayoutParams(nameLp);
            nameRow.addView(nameTv);
            if (isCurrent) {
                nameRow.addView(UiKit.chip(this, "当前", UiKit.success(this)));
            }
            row.addView(nameRow);
            row.addView(UiKit.label(this,
                    site.fileCount + " 个文件 · "
                            + HttpServerCore.humanSize(site.totalBytes)
                            + (site.canRun ? " · 可直接运行" : " · 还不能完整运行"),
                    13, false, UiKit.textMuted(this)));
            TextView note = UiKit.label(this, site.note, 13, false,
                    UiKit.textMuted(this));
            note.setPadding(0, dp(4), 0, 0);
            row.addView(note);
            LinearLayout btnRow = UiKit.row(this);
            Button useBtn = UiKit.smallButton(this, isCurrent ? "当前站点" : "设为当前");
            useBtn.setEnabled(!isCurrent);
            useBtn.setOnClickListener(v -> {
                AppState.setCurrentSiteId(this, site.id);
                refreshAll();
                UiKit.toast(this, ServerService.isRunning()
                        ? "已切换站点，点「重启服务器」后生效。"
                        : "已切换到「" + site.name + "」");
            });
            Button filesBtn = UiKit.smallButton(this, "文件");
            filesBtn.setOnClickListener(v -> showFiles(site));
            Button dbBtn = UiKit.smallButton(this, "数据库");
            dbBtn.setOnClickListener(v -> {
                AppState.setCurrentSiteId(this, site.id);
                refreshAll();
                showTab(EasyCore.TAB_MY_SITES);
            });
            Button redeployBtn = UiKit.smallButton(this, "重新部署");
            redeployBtn.setOnClickListener(v -> pickZip(site.id));
            Button deleteBtn = UiKit.smallButton(this, "删除");
            deleteBtn.setOnClickListener(v -> confirmDelete(site));
            btnRow.addView(useBtn);
            btnRow.addView(filesBtn);
            btnRow.addView(dbBtn);
            btnRow.addView(redeployBtn);
            btnRow.addView(deleteBtn);
            row.addView(btnRow);
            siteListLayout.addView(row);
        }
    }

    private void showFiles(SiteStore.Site site) {
        if (site == null) return;
        new Thread(() -> {
          try {
            List<String> files = store.listFiles(site, 300);
            StringBuilder sb = new StringBuilder();
            for (String f : files) sb.append(f).append("\n");
            if (files.size() >= 300) sb.append("…（只显示前 300 项）");
            if (files.isEmpty()) sb.append("（没有文件）");
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                new AlertDialog.Builder(this)
                    .setTitle(site.name + " 的文件")
                    .setMessage(sb.toString())
                    .setPositiveButton("关闭", null)
                    .show();
            });
          } catch (Throwable e) {
            runOnUiThread(() -> {
                if (alive()) UiKit.toast(this,
                        "列文件时出了点问题，网站不受影响。");
            });
          }
        }).start();
    }

    private void confirmDelete(SiteStore.Site site) {
        new AlertDialog.Builder(this)
                .setTitle("删除网站「" + site.name + "」？")
                .setMessage("删除前 APP 会先自动留一份整站备份，"
                        + "备份不会跟着网站一起删，以后能在「我的网站」"
                        + "下面的「已删除网站的自动备份」里恢复回来。\n\n"
                        + "但自动备份只在这台手机里。卸载 APP 或清除"
                        + "全部数据，备份也会没。重要网站请先点"
                        + "「备份 / 恢复」导出一份存到「下载」或发给自己。")
                .setPositiveButton("先备份，再删除", (d, w) -> {
                    AlertDialog progress = loadingDialog(
                            "正在留整站备份，然后删除…", 600_000);
                    new Thread(() -> {
                        File snap = null;
                        String snapError = null;
                        try {
                            snap = BackupManager.createSnapshot(this, store,
                                    site, "删除前自动备份");
                        } catch (Exception e) {
                            snapError = ErrorCore.plain("备份没留成", e);
                        }
                        if (snapError != null) {
                            final String err = snapError;
                            runOnUiThread(() -> {
                                dismissQuietly(progress);
                                if (!alive()) return;
                                new AlertDialog.Builder(this)
                                        .setTitle("备份没留成")
                                        .setMessage("原因：" + err
                                                + "\n\n没有备份就删除，"
                                                + "数据就找不回来了。"
                                                + "还要删除吗？")
                                        .setPositiveButton("仍要删除",
                                                (d2, w2) -> doDeleteSite(
                                                        site, null))
                                        .setNegativeButton("先不删", null)
                                        .show();
                            });
                            return;
                        }
                        final File kept = snap;
                        runOnUiThread(() -> {
                            dismissQuietly(progress);
                            doDeleteSite(site, kept);
                        });
                    }, "delete-snapshot").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doDeleteSite(SiteStore.Site site, File keptSnapshot) {
        boolean wasCurrent = site.id.equals(AppState.currentSiteId(this));
        if (wasCurrent && ServerService.isRunning()) ServerService.stop(this);
        UiKit.toast(this, "正在删除「" + site.name + "」…");
        new Thread(() -> {
          try {
            store.deleteSite(site.id);
            SecureStore.remove(this, SecureStore.siteEnvKey(site.id));
            SecureStore.remove(this, SecureStore.sitePasswordKey(site.id));
            if (wasCurrent) {
                List<SiteStore.Site> rest = store.listSites();
                AppState.setCurrentSiteId(this,
                        rest.isEmpty() ? "" : rest.get(0).id);
            }
            AppState.appendLog(this, "已删除站点：" + site.name
                    + (keptSnapshot != null
                            ? "（整站自动备份已保留，可恢复）" : ""));
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                cachedSiteAt = 0;
                easyBackupLoadAt = 0;
                refreshAll();
                refreshEasySiteList();
                UiKit.toast(this, keptSnapshot != null
                        ? "已删除「" + site.name + "」，自动备份已保留，"
                                + "在「我的网站」下面能恢复。"
                        : "已删除「" + site.name + "」");
            });
          } catch (Throwable e) {
            try {
                AppState.appendLog(this, "删除站点出错（已拦下）："
                        + e);
            } catch (Throwable ignored) { }
            runOnUiThread(() -> {
                if (alive()) {
                    refreshAll();
                    UiKit.toast(this, "删除时出了点问题，"
                            + "已记在服务器→运行记录。先确认网站还在不在，"
                            + "自动备份在「我的网站」下面能恢复。");
                }
            });
          }
        }, "site-delete").start();
    }

    private void refreshHistory() {
        if (historyText == null) return;
        java.util.List<String> lines = HistoryLog.displayLines(
                this, 30);
        UiKit.setTextIfChanged(historyText, lines.isEmpty()
                ? "暂无历史事件（有人访问、通道变化后"
                        + "会记在这里，重启不丢）"
                : String.join("\n", lines));
    }

    private void refreshLogs() {
        refreshHistory();
        if (logText == null) return;
        // v2.9.2: was readLogLines(80) all rendered at once, so
        // the card started out a screenful long even when the
        // entries were nothing the user cared about. Now the box
        // grows with content: empty is one line, a few entries
        // show in full, more show the newest few + expand.
        List<String> lines = com.phoneserver.app.core.ListDisplayCore
                .nonBlank(AppState.readLogLines(this,
                        com.phoneserver.app.core.ListDisplayCore
                                .LOG_EXPANDED));
        UiKit.setTextIfChanged(logText,
                com.phoneserver.app.core.ListDisplayCore
                        .logText(lines, logExpanded));
        if (logToggleBtn != null) {
            boolean show = com.phoneserver.app.core.ListDisplayCore
                    .needsToggle(lines.size(),
                            com.phoneserver.app.core.ListDisplayCore
                                    .LOG_COLLAPSED);
            logToggleBtn.setVisibility(
                    show ? View.VISIBLE : View.GONE);
            if (show) {
                logToggleBtn.setText(
                        com.phoneserver.app.core.ListDisplayCore
                                .toggleLabel(lines.size(), logExpanded,
                                        com.phoneserver.app.core
                                                .ListDisplayCore
                                                .LOG_COLLAPSED));
            }
        }
    }
}
