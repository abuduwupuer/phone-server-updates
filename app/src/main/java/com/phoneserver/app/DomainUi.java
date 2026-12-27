package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.phoneserver.app.core.DomainCore;
import com.phoneserver.app.core.FreeDomainCore;
import com.phoneserver.app.core.ErrorCore;

import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;

/**
 * 「域名」tab: free auto-generated URL vs own fixed domain via a named
 * Cloudflare Tunnel. Token is Keystore-encrypted and never logged.
 */
public final class DomainUi {

    private final Activity activity;
    private final Runnable onChanged;

    private TextView freeStatus;
    private TextView freeUrl;
    private LinearLayout freeQrBox;
    private Button freeModeBtn;
    private Button customModeBtn;
    private LinearLayout freeSection;
    private LinearLayout customSection;
    private EditText domainEdit;
    private EditText tokenEdit;
    private TextView savedTokenText;
    private TextView checkResultText;
    private LinearLayout customQrBox;
    private String shownFreeQrUrl = null;
    private String shownCustomQrUrl = null;
    private String lastRefreshSig = null;
    private String cachedTokenMask = null;
    private EditText freeDomainEdit;
    private EditText freeTokenEdit;
    private EditText freeSecretEdit;
    private TextView freeSyncStatus;

    public DomainUi(Activity activity, Runnable onChanged) {
        this.activity = activity;
        this.onChanged = onChanged;
    }

    public View build() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout modeCard = UiKit.card(activity, root, "固定网址（域名）与临时网址");
        UiKit.help(activity, modeCard, "domain-mode",
                "两种方式二选一：\n"
                + "· 没有域名：APP 自动生成外网网址，马上能用，但每次重启网址会变。\n"
                + "· 有自己的域名：填域名和 Token，网址固定不变，比如 https://www.example.com，发给谁都一样，访客打开直接进网站，没有提示页。");
        LinearLayout modeRow = UiKit.row(activity);
        freeModeBtn = UiKit.smallButton(activity, "无域名（自动生成）");
        freeModeBtn.setOnClickListener(v -> switchMode("free"));
        customModeBtn = UiKit.smallButton(activity, "自有域名（固定网址）");
        customModeBtn.setOnClickListener(v -> switchMode("custom"));
        modeRow.addView(freeModeBtn);
        modeRow.addView(customModeBtn);
        modeCard.addView(modeRow);

        // ---- free mode ----
        freeSection = new LinearLayout(activity);
        freeSection.setOrientation(LinearLayout.VERTICAL);
        root.addView(freeSection);
        LinearLayout freeCard = UiKit.card(activity, freeSection, "免费网址（自动生成）");
        UiKit.riskHelp(activity, freeCard, "domain-free",
                "免费网址重启会变，到期会自动换新网址。",
                "不用账号、不用域名。点开启后 APP 先试访客直接进网站、"
                + "无提示页的通道（localhost.run、Cloudflare），连不上再用"
                + "Pinggy、Serveo（访客第一次先看到英文提示页，点 Enter site "
                + "就能进，免费通道关不掉，可在服务器页点「换一条通道」）、bore。"
                + "注意：免费网址每次重启都会变，Pinggy 约 60 分钟、Serveo 约 10 分钟到期，"
                + "到期会自动换新网址，记得重新发给别人。");
        LinearLayout freeStatusRow = UiKit.row(activity);
        freeStatus = UiKit.statusBadge(activity, "未开启", UiKit.textMuted(activity));
        freeStatusRow.addView(freeStatus);
        freeCard.addView(freeStatusRow);
        freeUrl = UiKit.label(activity, "", 14.5f, true, UiKit.accentBlue(activity));
        freeUrl.setTextIsSelectable(true);
        UiKit.styleAddress(activity, freeUrl);
        freeCard.addView(freeUrl);
        freeQrBox = new LinearLayout(activity);
        freeQrBox.setOrientation(LinearLayout.VERTICAL);
        freeCard.addView(freeQrBox);
        Button toggle = UiKit.bigButton(activity, "开启 / 关闭外网访问",
                Color.parseColor("#EF6C00"));
        toggle.setOnClickListener(v -> toggleTunnel());
        freeCard.addView(toggle);
        LinearLayout row = UiKit.row(activity);
        Button copy = UiKit.smallButton(activity, "复制网址");
        copy.setOnClickListener(v -> copyText(currentPublicUrl(), "外网网址已复制"));
        Button share = UiKit.smallButton(activity, "分享网址");
        share.setOnClickListener(v -> shareText(currentPublicUrl()));
        Button open = UiKit.smallButton(activity, "打开网址");
        open.setOnClickListener(v -> openUrl(currentPublicUrl()));
        row.addView(copy);
        row.addView(share);
        row.addView(open);
        freeCard.addView(row);

        // ---- custom domain mode ----
        customSection = new LinearLayout(activity);
        customSection.setOrientation(LinearLayout.VERTICAL);
        root.addView(customSection);
        LinearLayout customCard = UiKit.card(activity, customSection, "自有域名（固定网址）");
        UiKit.riskHelp(activity, customCard, "domain-custom",
                "Token 相当于钥匙，不要发给任何人。",
                "配置步骤（只需做一次）：\n"
                + "1. 把你的域名托管到 Cloudflare（在域名注册商处把 DNS 服务器改成 Cloudflare 给的）。\n"
                + "2. 打开 Cloudflare 控制台 → Zero Trust → Networks → Tunnels → Create a tunnel，起个名字。\n"
                + "3. 在隧道里添加 Public Hostname：填你的域名（如 www.example.com），"
                + "Service 选 HTTP，地址填 localhost:" + AppState.port(activity) + "（和 APP 设置里的端口一致）。\n"
                + "4. Cloudflare 会显示一串长长的 Token，复制下来粘贴到下面。\n"
                + "5. 点「保存并开启」，以后网址固定是 https://你的域名，重启也不变。\n"
                + "Token 相当于钥匙，不要发给别人；APP 会加密保存它，也不会写进日志。");
        customCard.addView(UiKit.label(activity, "你的域名", 14, false, UiKit.textMuted(activity)));
        domainEdit = new EditText(activity);
        domainEdit.setHint("比如 www.example.com");
        domainEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        domainEdit.setText(AppState.customDomain(activity));
        customCard.addView(domainEdit);
        customCard.addView(UiKit.label(activity, "Cloudflare 隧道 Token", 14, false, UiKit.textMuted(activity)));
        tokenEdit = new EditText(activity);
        tokenEdit.setHint("粘贴那串长长的 Token（留空表示不修改已保存的）");
        tokenEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        customCard.addView(tokenEdit);
        savedTokenText = UiKit.hint(activity, "");
        customCard.addView(savedTokenText);

        Button saveStart = UiKit.bigButton(activity, "保存并开启固定域名",
                Color.parseColor("#2E7D32"));
        saveStart.setOnClickListener(v -> saveAndStartCustom());
        customCard.addView(saveStart);

        LinearLayout checkRow = UiKit.row(activity);
        Button dnsBtn = UiKit.smallButton(activity, "检测域名解析");
        dnsBtn.setOnClickListener(v -> checkDns());
        Button httpsBtn = UiKit.smallButton(activity, "检测 HTTPS 能否打开");
        httpsBtn.setOnClickListener(v -> checkHttps());
        Button deleteBtn = UiKit.smallButton(activity, "删除域名配置");
        deleteBtn.setOnClickListener(v -> confirmDeleteConfig());
        checkRow.addView(dnsBtn);
        checkRow.addView(httpsBtn);
        checkRow.addView(deleteBtn);
        customCard.addView(checkRow);
        checkResultText = UiKit.hint(activity, "");
        customCard.addView(checkResultText);
        customQrBox = new LinearLayout(activity);
        customQrBox.setOrientation(LinearLayout.VERTICAL);
        customCard.addView(customQrBox);
        LinearLayout customRow = UiKit.row(activity);
        Button copyCustom = UiKit.smallButton(activity, "复制域名网址");
        copyCustom.setOnClickListener(v -> {
            String d = domainEdit.getText().toString().trim();
            if (d.isEmpty()) { UiKit.toast(activity, "先填写并保存你的域名"); return; }
            copyText(DomainCore.httpsUrl(d), "域名网址已复制");
        });
        Button shareCustom = UiKit.smallButton(activity, "分享域名网址");
        shareCustom.setOnClickListener(v -> {
            String d = domainEdit.getText().toString().trim();
            if (d.isEmpty()) { UiKit.toast(activity, "先填写并保存你的域名"); return; }
            shareText(DomainCore.httpsUrl(d));
        });
        customRow.addView(copyCustom);
        customRow.addView(shareCustom);
        customCard.addView(customRow);

        // ---- DNSHE free domain auto-sync (v3.3.0) ----
        LinearLayout syncCard = UiKit.card(activity, root, "免费域名自动更新");
        UiKit.help(activity, syncCard, "domain-freedns",
                "有 DNSHE 免费域名（如 guaguashangcheng.de5.net）就填这里："
                + "外网网址每次变化，APP 自动把免费域名指向新网址，"
                + "顾客永远打开同一个域名。钥匙在 DNSHE 网站「免费域名管理"
                + " → API 管理」创建，把 Key（cfsd_ 开头）和 Secret 两样"
                + "都填进来（adns_ 开头那把是给自有域名的，用不了）。"
                + "钥匙加密保存在手机里，不要发给任何人。"
                + "打开时浏览器可能提示证书不对，点继续访问能进。");
        syncCard.addView(UiKit.label(activity, "免费域名", 14, false, UiKit.textMuted(activity)));
        freeDomainEdit = new EditText(activity);
        freeDomainEdit.setHint("比如 guaguashangcheng.de5.net");
        freeDomainEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        freeDomainEdit.setText(FreeDomainSync.domain(activity));
        syncCard.addView(freeDomainEdit);
        syncCard.addView(UiKit.label(activity, "DNSHE API Key（cfsd_ 开头）", 14, false, UiKit.textMuted(activity)));
        freeTokenEdit = new EditText(activity);
        freeTokenEdit.setHint("粘贴 API Key（留空表示不修改已保存的）");
        freeTokenEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        syncCard.addView(freeTokenEdit);
        syncCard.addView(UiKit.label(activity, "DNSHE API Secret", 14, false, UiKit.textMuted(activity)));
        freeSecretEdit = new EditText(activity);
        freeSecretEdit.setHint("粘贴 API Secret（留空表示不修改已保存的）");
        freeSecretEdit.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        syncCard.addView(freeSecretEdit);
        freeSyncStatus = UiKit.hint(activity, "");
        syncCard.addView(freeSyncStatus);
        Button syncSave = UiKit.bigButton(activity, "保存并立即同步",
                Color.parseColor("#2E7D32"));
        syncSave.setOnClickListener(v -> saveFreeDomain());
        syncCard.addView(syncSave);
        LinearLayout syncRow = UiKit.row(activity);
        Button syncNow = UiKit.smallButton(activity, "立即同步");
        syncNow.setOnClickListener(v -> syncFreeNow());
        Button syncCopy = UiKit.smallButton(activity, "复制免费域名网址");
        syncCopy.setOnClickListener(v -> {
            String d = FreeDomainSync.domain(activity);
            if (d.isEmpty()) { UiKit.toast(activity, "先填写并保存免费域名"); return; }
            copyText(DomainCore.httpsUrl(d), "免费域名网址已复制");
        });
        Button syncDel = UiKit.smallButton(activity, "删除配置");
        syncDel.setOnClickListener(v -> {
            SecureStore.remove(activity, FreeDomainSync.SECRET);
            SecureStore.remove(activity, FreeDomainSync.SECRET2);
            FreeDomainSync.setDomain(activity, "");
            freeDomainEdit.setText(""); freeTokenEdit.setText("");
            freeSecretEdit.setText("");
            lastRefreshSig = null;
            refresh();
            UiKit.toast(activity, "免费域名配置已删除");
        });
        syncRow.addView(syncNow); syncRow.addView(syncCopy); syncRow.addView(syncDel);
        syncCard.addView(syncRow);

        refresh();
        return root;
    }

    private void saveFreeDomain() {
        String d = DomainCore.normalizeDomain(freeDomainEdit.getText().toString());
        String err = FreeDomainCore.validateFreeDomain(d);
        if (err != null) { UiKit.toast(activity, err); return; }
        String typed = freeTokenEdit.getText().toString().trim();
        String typedSecret = freeSecretEdit.getText().toString().trim();
        if (!typed.isEmpty()) {
            err = FreeDomainCore.validateCredential(typed, "API Key");
            if (err != null) { UiKit.toast(activity, err); return; }
            if (!SecureStore.put(activity, FreeDomainSync.SECRET, typed)) {
                UiKit.toast(activity, "钥匙加密保存失败，请重试。"); return;
            }
            freeTokenEdit.setText("");
        } else if (!SecureStore.has(activity, FreeDomainSync.SECRET)) {
            UiKit.toast(activity, "先粘贴 DNSHE API Key。"); return;
        }
        if (!typedSecret.isEmpty()) {
            err = FreeDomainCore.validateCredential(typedSecret, "API Secret");
            if (err != null) { UiKit.toast(activity, err); return; }
            if (!SecureStore.put(activity, FreeDomainSync.SECRET2, typedSecret)) {
                UiKit.toast(activity, "钥匙加密保存失败，请重试。"); return;
            }
            freeSecretEdit.setText("");
        } else if (!SecureStore.has(activity, FreeDomainSync.SECRET2)) {
            UiKit.toast(activity, "还要粘贴 DNSHE API Secret，"
                    + "在「免费域名管理 → API 管理」创建时一起给的。"); return;
        }
        FreeDomainSync.setDomain(activity, d);
        AppState.appendLog(activity, "已保存免费域名自动更新：" + d
                + "（钥匙已加密保存）");
        lastRefreshSig = null;
        syncFreeNow();
    }

    private void syncFreeNow() {
        if (!FreeDomainSync.configured(activity)) {
            UiKit.toast(activity, "先填写免费域名、API Key 和 Secret 并保存。"); return;
        }
        String host = FreeDomainCore.tunnelHost(ServerService.tunnelUrl());
        if (host == null) {
            UiKit.toast(activity, "外网网址还没生成，先开启外网访问，"
                    + "生成后会自动同步。");
            refresh(); return;
        }
        freeSyncStatus.setText("正在同步…");
        FreeDomainSync.syncAsync(activity, host, (ok, msg) ->
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) return;
                    lastRefreshSig = null; refresh();
                    UiKit.toast(activity, msg);
                }));
    }

    private boolean isCustom() {
        return "custom".equals(AppState.domainMode(activity));
    }

    private void switchMode(String mode) {
        boolean wasOn = ServerService.tunnelState() == ServerService.TunnelState.ON
                || ServerService.tunnelState() == ServerService.TunnelState.CONNECTING;
        AppState.setDomainMode(activity, mode);
        AppState.appendLog(activity, "外网模式切换为："
                + ("custom".equals(mode) ? "自有域名（固定网址）" : "无域名（自动生成网址）"));
        refresh();
        if (wasOn) {
            ServerService.tunnelRestart(activity);
            UiKit.toast(activity, "正在切换外网模式，稍等网址更新…");
        }
        if (onChanged != null) onChanged.run();
    }

    private void toggleTunnel() {
        ServerService.TunnelState st = ServerService.tunnelState();
        if (st == ServerService.TunnelState.ON
                || st == ServerService.TunnelState.CONNECTING) {
            ServerService.tunnelOff(activity);
            UiKit.toast(activity, "正在关闭外网访问…");
        } else {
            confirmAndEnable();
        }
    }

    private void confirmAndEnable() {
        boolean hasPassword = !AppState.password(activity).trim().isEmpty();
        new AlertDialog.Builder(activity)
                .setTitle("开启外网访问？")
                .setMessage("开启后，任何知道网址的人都能打开你的网站。\n\n"
                        + (hasPassword ? "你已设置访问密码，访客需要输入密码。"
                        : "你还没设置访问密码，建议先去「服务器」页设置。")
                        + "\n手机必须一直开机联网，关机网站就停。")
                .setPositiveButton("开启", (d, w) -> {
                    ServerService.tunnelOn(activity);
                    UiKit.toast(activity, "正在开启，稍等几秒网址会出现…");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveAndStartCustom() {
        String domain = DomainCore.normalizeDomain(domainEdit.getText().toString());
        String domainErr = DomainCore.validateDomain(domain);
        if (domainErr != null) {
            UiKit.toast(activity, domainErr);
            return;
        }
        String typedToken = tokenEdit.getText().toString().trim();
        String existing = SecureStore.get(activity, SecureStore.TUNNEL_TOKEN);
        String token = typedToken.isEmpty() ? existing : typedToken;
        String tokenErr = DomainCore.validateToken(token);
        if (tokenErr != null) {
            UiKit.toast(activity, tokenErr);
            return;
        }
        AppState.setCustomDomain(activity, domain);
        if (!typedToken.isEmpty()) {
            if (!SecureStore.put(activity, SecureStore.TUNNEL_TOKEN, typedToken)) {
                UiKit.toast(activity, "Token 加密保存失败，没有存上。"
                        + "可能是系统加密钥匙失效，请重试或重新粘贴。");
                return;
            }
            tokenEdit.setText("");
        }
        AppState.setDomainMode(activity, "custom");
        lastRefreshSig = null; cachedTokenMask = null;
        AppState.appendLog(activity, "已保存自有域名配置：" + domain
                + "（Token 已加密保存）");
        refresh();
        boolean wasOn = ServerService.tunnelState() == ServerService.TunnelState.ON
                || ServerService.tunnelState() == ServerService.TunnelState.CONNECTING;
        if (wasOn) ServerService.tunnelRestart(activity);
        else confirmAndEnable();
        if (onChanged != null) onChanged.run();
    }

    private void confirmDeleteConfig() {
        new AlertDialog.Builder(activity)
                .setTitle("删除域名配置？")
                .setMessage("会删掉保存的域名和加密保存的 Token，并切回无域名模式。"
                        + "Cloudflare 那边的隧道不会被删，需要时重新粘贴 Token 即可。")
                .setPositiveButton("删除", (d, w) -> {
                    boolean wasOn = ServerService.tunnelState()
                            == ServerService.TunnelState.ON
                            || ServerService.tunnelState()
                            == ServerService.TunnelState.CONNECTING;
                    SecureStore.remove(activity, SecureStore.TUNNEL_TOKEN);
                    AppState.setCustomDomain(activity, "");
                    AppState.setDomainMode(activity, "free");
                    domainEdit.setText("");
                    tokenEdit.setText("");
                    lastRefreshSig = null; cachedTokenMask = null;
                    AppState.appendLog(activity, "已删除自有域名配置，Token 已清除");
                    if (wasOn) ServerService.tunnelRestart(activity);
                    refresh();
                    UiKit.toast(activity, "域名配置已删除");
                    if (onChanged != null) onChanged.run();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void checkDns() {
        String domain = DomainCore.normalizeDomain(domainEdit.getText().toString());
        String err = DomainCore.validateDomain(domain);
        if (err != null) {
            checkResultText.setText(err);
            return;
        }
        checkResultText.setText("正在检测 " + domain + " 的解析…");
        // DNS lookup has no socket timeout; watchdog so the UI never sits
        // at 正在检测 forever.
        final boolean[] done = {false};
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (!done[0]) checkResultText.setText(
                    "检测超时（10 秒没结果）：当前网络 DNS 可能有问题，"
                    + "换个网络再试，或先确认域名已托管到 Cloudflare。");
        }, 10_000);
        new Thread(() -> {
            String result;
            try {
                InetAddress[] addrs = InetAddress.getAllByName(domain);
                StringBuilder sb = new StringBuilder("域名能解析到：");
                for (InetAddress a : addrs) sb.append("\n· ").append(a.getHostAddress());
                sb.append("\n如果解析不到或不是 Cloudflare 的地址，说明域名还没正确托管/指向隧道。");
                result = sb.toString();
            } catch (Exception e) {
                result = ErrorCore.plain("❌ 域名解析失败", e)
                        + "\n检查域名是否已托管到 Cloudflare、隧道 Public Hostname 是否已添加，"
                        + "DNS 生效可能需要等几分钟。";
            }
            String r = result;
            done[0] = true;
            activity.runOnUiThread(() -> checkResultText.setText(r));
        }).start();
    }

    private void checkHttps() {
        String domain = DomainCore.normalizeDomain(domainEdit.getText().toString());
        String err = DomainCore.validateDomain(domain);
        if (err != null) {
            checkResultText.setText(err);
            return;
        }
        String url = DomainCore.httpsUrl(domain);
        checkResultText.setText("正在打开 " + url + " 检测…");
        new Thread(() -> {
            String result;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                if (code >= 200 && code < 400) {
                    result = "" + url + " 能打开（状态码 " + code + "）。"
                            + "说明域名、隧道和手机服务器都通了。";
                } else if (code == 401 || code == 403) {
                    result = "" + url + " 能连通但被拦下（状态码 " + code
                            + "），可能是访问密码或 Cloudflare 拦截，隧道本身是通的。";
                } else if (code == 502 || code == 503 || code == 530) {
                    result = "❌ 域名能到 Cloudflare，但连不上手机（状态码 " + code
                            + "）。确认手机服务器和外网访问都已开启，"
                            + "且隧道 Public Hostname 指向的端口和 APP 端口一致。";
                } else {
                    result = "" + url + " 返回状态码 " + code + "，请打开看看页面内容。";
                }
            } catch (Exception e) {
                result = ErrorCore.plain("❌ 打不开 " + url, e)
                        + "\n先检测域名解析，再确认隧道已开启。";
            } finally {
                if (conn != null) conn.disconnect();
            }
            String r = result;
            activity.runOnUiThread(() -> checkResultText.setText(r));
        }).start();
    }

    private String currentPublicUrl() {
        String url = ServerService.tunnelUrl();
        if (url != null && !url.isEmpty()) return url;
        if (isCustom() && !AppState.customDomain(activity).isEmpty()) {
            return DomainCore.httpsUrl(AppState.customDomain(activity));
        }
        return null;
    }

    private void copyText(String text, String okMsg) {
        if (text == null || text.isEmpty()) {
            UiKit.toast(activity, "网址还没生成，先开启外网访问。");
            return;
        }
        if (UiKit.copyText(activity, "手机服务器网址", text)) {
            UiKit.toast(activity, okMsg + "：" + text);
        } else {
            UiKit.toast(activity, "复制没成功，长按网址手动复制一下："
                    + text);
        }
    }

    private void shareText(String text) {
        if (text == null || text.isEmpty()) {
            UiKit.toast(activity, "网址还没生成，先开启外网访问。");
            return;
        }
        ShareKit.shareText(activity, "我的网站：" + text, "分享网址");
    }

    private void openUrl(String text) {
        if (text == null || text.isEmpty()) {
            UiKit.toast(activity, "网址还没生成，先开启外网访问。");
            return;
        }
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(text)));
        } catch (Exception e) {
            UiKit.toast(activity, ErrorCore.plain("打不开浏览器", e));
        }
    }

    public void refresh() {
        if (freeStatus == null) return;
        // Ticker calls this every second. v1.3 decrypted the token from
        // Keystore, recreated chip drawables and setText (relayout) every
        // call -> main-thread jank while scrolling. Bail out when the
        // visible state signature is unchanged.
        String sig = ServerService.tunnelState() + "|" + ServerService.tunnelUrl()
                + "|" + ServerService.tunnelError() + "|" + isCustom()
                + "|" + ServerService.tunnelProgress()
                + "|" + ServerService.tunnelProviderLabel()
                + "|" + AppState.customDomain(activity)
                + "|" + SecureStore.has(activity, SecureStore.TUNNEL_TOKEN)
                + "|" + FreeDomainSync.domain(activity)
                + "|" + FreeDomainSync.status(activity)
                + "|" + SecureStore.has(activity, FreeDomainSync.SECRET)
                + "|" + SecureStore.has(activity, FreeDomainSync.SECRET2);
        if (sig.equals(lastRefreshSig)) return;
        lastRefreshSig = sig;
        boolean custom = isCustom();
        freeSection.setVisibility(custom ? View.GONE : View.VISIBLE);
        customSection.setVisibility(custom ? View.VISIBLE : View.GONE);
        UiKit.setChipSelected(activity, freeModeBtn, !custom);
        UiKit.setChipSelected(activity, customModeBtn, custom);

        ServerService.TunnelState st = ServerService.tunnelState();
        String url = ServerService.tunnelUrl();
        switch (st) {
            case ON:
                UiKit.setBadge(activity, freeStatus,
                        "已开启 · " + ServerService.tunnelProviderLabel(),
                        UiKit.success(activity));
                UiKit.setTextIfChanged(freeUrl, url
                        + (ServerService.tunnelLimitNote().isEmpty() ? ""
                            : "\n" + ServerService.tunnelLimitNote()));
                break;
            case CONNECTING:
                UiKit.setBadge(activity, freeStatus, "连接中…",
                        UiKit.warning(activity));
                String progress = ServerService.tunnelProgress();
                UiKit.setTextIfChanged(freeUrl,
                        progress == null || progress.isEmpty()
                        ? "正在依次尝试免费通道…" : progress);
                break;
            case FAILED:
                boolean retrying = ServerService.tunnelRetrying();
                UiKit.setBadge(activity, freeStatus,
                        retrying ? "暂时连不上，自动重试中" : "开启失败",
                        retrying ? UiKit.warning(activity)
                                : UiKit.danger(activity));
                String err = ServerService.tunnelError();
                UiKit.setTextIfChanged(freeUrl,
                        (retrying ? ServerService.tunnelRetryNote()
                                + "\n" : "")
                        + (err != null && !err.isEmpty()
                        ? err : "请检查网络后重试。"));
                break;
            default:
                UiKit.setBadge(activity, freeStatus, "未开启",
                        UiKit.textMuted(activity));
                UiKit.setTextIfChanged(freeUrl, "开启后显示外网网址和二维码");
                break;
        }
        String freeQrKey = (st == ServerService.TunnelState.ON && !custom)
                ? url : null;
        if (freeQrKey == null ? shownFreeQrUrl != null
                : !freeQrKey.equals(shownFreeQrUrl)) {
            shownFreeQrUrl = freeQrKey;
            freeQrBox.removeAllViews();
            if (freeQrKey != null && !freeQrKey.isEmpty()) {
                freeQrBox.addView(UiKit.hint(activity, "扫码打开网站："));
                addQrAsync(freeQrBox, freeQrKey, true);
            }
        }

        if (!SecureStore.has(activity, SecureStore.TUNNEL_TOKEN)) {
            cachedTokenMask = null;
            UiKit.setTextIfChanged(savedTokenText, "还没有保存 Token。");
        } else {
            if (cachedTokenMask == null) {
                cachedTokenMask = DomainCore.maskToken(
                        SecureStore.get(activity, SecureStore.TUNNEL_TOKEN));
            }
            UiKit.setTextIfChanged(savedTokenText, "已保存 Token：" + cachedTokenMask);
        }
        if (freeSyncStatus != null) {
            UiKit.setTextIfChanged(freeSyncStatus,
                    FreeDomainSync.configured(activity)
                    ? "已配置：" + FreeDomainSync.domain(activity)
                        + "\n上次同步：" + FreeDomainSync.status(activity)
                    : "还没配置。填好免费域名和钥匙后点保存。");
        }
        String domain = DomainCore.normalizeDomain(AppState.customDomain(activity));
        String customQrKey = (custom && DomainCore.isValidDomain(domain))
                ? DomainCore.httpsUrl(domain) : null;
        if (customQrKey == null ? shownCustomQrUrl != null
                : !customQrKey.equals(shownCustomQrUrl)) {
            shownCustomQrUrl = customQrKey;
            customQrBox.removeAllViews();
            if (customQrKey != null) {
                TextView addr = UiKit.label(activity, customQrKey, 14.5f,
                        true, UiKit.accentBlue(activity));
                addr.setTextIsSelectable(true);
                UiKit.styleAddress(activity, addr);
                customQrBox.addView(addr);
                addQrAsync(customQrBox, customQrKey, false);
            }
        }
    }

    /** QR encode+scale off the UI thread; result dropped if the URL
        changed (or the page went away) while generating. */
    private void addQrAsync(final LinearLayout box, final String key,
                            final boolean free) {
        new Thread(() -> {
            final android.graphics.Bitmap bmp =
                    UiKit.qrBitmap(activity, key, 180);
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed() || activity.isFinishing()) return;
                if (!key.equals(free ? shownFreeQrUrl : shownCustomQrUrl)) {
                    return;
                }
                ImageView qr = UiKit.qrImageView(activity, bmp, 180);
                if (qr != null) box.addView(qr);
            });
        }, "qr-gen").start();
    }
}
