package com.suda1088.agent2api;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceResponse;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.content.ContextCompat;

import com.example.liquidglass.LiquidGlassView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android 原生控制台：独立首页/设置导航、状态与诊断；上游桌面面板可在 WebView 或浏览器单独打开。
 * 官方手机面板不包含在本 APK 的产品范围内。
 */
public class MainActivity extends AppCompatActivity {

    public static final String ACTION_STATE = "com.suda1088.agent2api.STATE";

    private TextView statusText;
    private View statusDot;
    private TextView urlLocal;
    private TextView urlApi;
    private TextView urlLan;
    private MaterialButton btnToggle;
    private MaterialButton btnOpenApp;
    private MaterialButton btnOpenBrowser;
    private MaterialSwitch swLan;
    private TextView statusDetail;
    private TextView batteryState;
    private View settingsContent;
    private View homeContent;
    private View bottomNav;
    private MaterialButton btnNavHome;
    private MaterialButton btnNavSettings;
    private View webToolbar;
    private MaterialSwitch swAutostart;
    private LinearProgressIndicator progress;
    private FrameLayout webContainer;
    private LinearLayout panel;
    private WebView webView;
    private TextView panelHint;
    private TextView errorDetail;
    private TextView versionView;
    private long lastPanelProbeMs;
    private boolean activityVisible;
    private Dialog activeDialog;

    private boolean bindUi = false;
    private boolean receiverRegistered;
    private boolean panelProbeInFlight;
    private boolean panelPageFailed;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final Runnable refreshTick = new Runnable() {
        @Override public void run() {
            if (!activityVisible || isFinishing() || isDestroyed()) return;
            refresh();
            uiHandler.postDelayed(this, 1500);
        }
    };
    private boolean alive() { return !isFinishing() && !isDestroyed(); }
    private void postUi(Runnable action) {
        uiHandler.post(() -> { if (alive()) action.run(); });
    }

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
            if (GatewayService.isRunning()) maybeRequestNotificationPermission();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Config.clearRetiredTunnelConfig(this);
        boolean reducedEffects = Config.prefs(this).getBoolean("reduced_effects", false);
        try {
            setContentView(reducedEffects ? R.layout.activity_main_fallback : R.layout.activity_main);
        } catch (RuntimeException | LinkageError renderingFailure) {
            Config.prefs(this).edit().putBoolean("reduced_effects", true).apply();
            try { setContentView(R.layout.activity_main_fallback); }
            catch (RuntimeException | LinkageError fallbackFailure) {
                new android.os.Handler(Looper.getMainLooper()).post(() -> {
                    if (!isFinishing()) Toast.makeText(this, "控制台界面加载失败；网关服务不会因页面重建而停止。可查看系统崩溃日志。", Toast.LENGTH_LONG).show();
                });
                throw fallbackFailure;
            }
        }
        // Android 15 enforces edge-to-edge: apply system/IME insets once to the root.
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        View content = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(content);

        bindViews();
        enableGlass();
        bindListeners();
        loadConfigToUi();

        // Preserve first-install auto-start; only explicit Stop suppresses future relaunch.
        boolean hasLaunched = getPreferences(MODE_PRIVATE).getBoolean("hasLaunchedGateway", false);
        if (savedInstanceState == null && !GatewayService.hasExplicitStop(this)
                && (Config.shouldRun(this)
                    || FirstLaunchPolicy.shouldStart(hasLaunched, Config.shouldRun(this), false)
                    || GatewayService.shouldRetryLastFailure(this))) {
            // Mark only after the service accepted the foreground start request.
            GatewayService.start(this);
            if ("starting".equals(GatewayService.state())) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("hasLaunchedGateway", true).apply();
            }
        }
        if (savedInstanceState != null && savedInstanceState.getBoolean("settingsPage")) {
            showSettingsPage(true);
        }
        refresh();
    }

    /** Keep the renderer limited to the single gateway hero surface. */
    private void enableGlass() {
        int[] glassIds = { R.id.glassStatus };
        for (int id : glassIds) {
            View surface = findViewById(id);
            if (surface instanceof LiquidGlassView) {
                LiquidGlassView glass = (LiquidGlassView) surface;
                try {
                    glass.setEnableDynamicBackground(false);
                    glass.setCollectFrameStats(false);
                    glass.setDownsampleScale(3);
                } catch (RuntimeException | LinkageError failure) {
                    // Keep the control surface usable when a device's shader/blur path fails.
                    glass.setBackgroundResource(R.drawable.bg_input);
                }
            }
        }
    }

    private void bindViews() {
        statusText = findViewById(R.id.statusText);
        statusDot = findViewById(R.id.statusDot);
        urlLocal = findViewById(R.id.urlLocal);
        urlApi = findViewById(R.id.urlApi);
        urlLan = findViewById(R.id.urlLan);
        btnToggle = findViewById(R.id.btnToggle);
        btnOpenApp = findViewById(R.id.btnOpenApp);
        btnOpenBrowser = findViewById(R.id.btnOpenBrowser);
        swLan = findViewById(R.id.swLan);
        statusDetail = findViewById(R.id.tvStatusDetail);
        batteryState = findViewById(R.id.tvBatteryState);
        settingsContent = findViewById(R.id.settingsContent);
        homeContent = findViewById(R.id.homeContent);
        bottomNav = findViewById(R.id.bottomNav);
        btnNavHome = findViewById(R.id.btnNavHome);
        btnNavSettings = findViewById(R.id.btnNavSettings);
        webToolbar = findViewById(R.id.webToolbar);
        swAutostart = findViewById(R.id.swAutostart);
        progress = findViewById(R.id.progress);
        webContainer = findViewById(R.id.webContainer);
        panel = findViewById(R.id.panel);
        panelHint = findViewById(R.id.tvPanelHint);
        errorDetail = findViewById(R.id.tvErrorDetail);

        versionView = findViewById(R.id.tvVersion);
        versionView.setText("上游版本 " + BuildConfig.VERSION_NAME);
        TextView headerVersion = findViewById(R.id.tvHeaderVersion);
        headerVersion.setText("v" + BuildConfig.VERSION_NAME);
    }

    private void bindListeners() {
        findViewById(R.id.btnToggle).setOnClickListener(v -> {
            String state = GatewayService.state();
            if ("running".equals(state) || "starting".equals(state) || "retrying".equals(state)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("hasLaunchedGateway", true).apply();
                GatewayService.stop(this);
            } else {
                GatewayService.start(this);
                if ("starting".equals(GatewayService.state())) {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("hasLaunchedGateway", true).apply();
                }
            }
            refresh();
        });
        btnOpenApp.setOnClickListener(v -> openPanel(true));
        btnOpenBrowser.setOnClickListener(v -> openPanel(false));
        btnNavHome.setOnClickListener(v -> showSettingsPage(false));
        btnNavSettings.setOnClickListener(v -> showSettingsPage(true));
        findViewById(R.id.btnStopExit).setOnClickListener(v -> confirmStopAndExit());
        findViewById(R.id.btnClosePanel).setOnClickListener(v -> showPanel(false, null));

        swLan.setOnCheckedChangeListener((button, checked) -> {
            if (bindUi) return;
            // Do not commit a setting or expose a socket before confirmation.
            bindUi = true;
            swLan.setChecked(Config.exposeLan(this));
            bindUi = false;
            showAppDialog(checked ? "允许局域网访问" : "改为仅本机访问",
                (checked ? "同一网络中的设备将可以连接手机网关。请先设好管理员和强密码，仅在可信网络使用。" : "其他设备将无法通过手机 IP 访问网关。")
                    + (GatewayService.isRunning() ? "\n\n应用设置会重启网关，并中断正在进行的请求。" : "\n\n新设置会在下次启动网关时生效。"),
                "取消", null, "应用设置", () -> {
                    Config.setExposeLan(this, checked);
                    bindUi = true; swLan.setChecked(checked); bindUi = false;
                    if (GatewayService.isRunning() || "starting".equals(GatewayService.state()) || "retrying".equals(GatewayService.state())) GatewayService.restart(this);
                    refresh();
                }, checked);
        });
        swAutostart.setOnCheckedChangeListener((button, checked) -> {
            if (!bindUi) {
                Config.setAutostart(this, checked);
                if (checked) toast("已开启；仍需在系统设置中允许后台与自启动");
            }
        });
        findViewById(R.id.btnBattery).setOnClickListener(v -> requestIgnoreBatteryOptimization());
        findViewById(R.id.btnLogs).setOnClickListener(v -> showLogs());
        View headerMore = findViewById(R.id.btnHeaderMore);
        if (headerMore != null) headerMore.setOnClickListener(v -> {
            androidx.appcompat.widget.PopupMenu more = new androidx.appcompat.widget.PopupMenu(this, v);
            onCreateOptionsMenu(more.getMenu());
            more.setOnMenuItemClickListener(this::onOptionsItemSelected);
            more.show();
        });
        View settingsMore = findViewById(R.id.btnMore);
        if (settingsMore != null) settingsMore.setOnClickListener(v -> {
            boolean reduced = !Config.prefs(this).getBoolean("reduced_effects", false);
            Config.prefs(this).edit().putBoolean("reduced_effects", reduced).apply();
            toast(reduced ? "已切换为简化视觉效果" : "已恢复玻璃主状态效果");
            recreate();
        });
        findViewById(R.id.btnCopyHome).setOnClickListener(v -> {
            copyToClipboard(NativeRuntime.homeDir(this).getAbsolutePath());
            toast("已复制数据目录");
        });
        View.OnClickListener copyUrl = v -> {
            String value = ((TextView) v).getText().toString();
            if (value.startsWith("http://") || value.startsWith("https://")) {
                copyToClipboard(value); toast("已复制地址");
            }
        };
        urlLocal.setOnClickListener(copyUrl);
        urlApi.setOnClickListener(copyUrl);
        urlLan.setOnClickListener(copyUrl);
    }

    private boolean isSettingsPage() { return settingsContent.getVisibility() == View.VISIBLE; }

    private void showSettingsPage(boolean show) {
        if (webContainer.getVisibility() == View.VISIBLE) {
            showPanel(false, null);
        }
        homeContent.setVisibility(show ? View.GONE : View.VISIBLE);
        settingsContent.setVisibility(show ? View.VISIBLE : View.GONE);
        versionView.setVisibility(show ? View.GONE : View.VISIBLE);
        btnNavHome.setBackgroundResource(show ? R.drawable.bg_nav_item_pressed : R.drawable.bg_nav_item_selected);
        btnNavSettings.setBackgroundResource(show ? R.drawable.bg_nav_item_selected : R.drawable.bg_nav_item_pressed);
        btnNavHome.setSelected(!show);
        btnNavSettings.setSelected(show);
        btnNavHome.setContentDescription(show ? "首页" : "首页，当前页面");
        btnNavSettings.setContentDescription(show ? "设置，当前页面" : "设置");
        bottomNav.setVisibility(View.VISIBLE);
    }

    private void loadConfigToUi() {
        bindUi = true;
        swLan.setChecked(Config.exposeLan(this));
        swAutostart.setChecked(Config.autostart(this));
        bindUi = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityVisible = true;
        IntentFilter filter = new IntentFilter(ACTION_STATE);
        ContextCompat.registerReceiver(this, stateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;
        uiHandler.removeCallbacks(refreshTick);
        refreshTick.run();
    }

    @Override
    protected void onPause() {
        activityVisible = false;
        uiHandler.removeCallbacks(refreshTick);
        try {
            if (receiverRegistered) unregisterReceiver(stateReceiver);
            receiverRegistered = false;
        } catch (IllegalArgumentException ignored) {
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (webContainer.getVisibility() == View.VISIBLE) {
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
                return;
            }
            showPanel(false, null);
            return;
        }
        if (isSettingsPage()) {
            showSettingsPage(false);
            return;
        }
        super.onBackPressed();
    }

    private void refresh() {
        if (!alive()) return;
        boolean running = GatewayService.isRunning();
        String state = GatewayService.state();
        boolean busy = "starting".equals(state) || "retrying".equals(state);
        boolean error = "error".equals(state) || "failed".equals(state);
        statusDot.setBackgroundResource(running ? R.drawable.dot_on : error ? R.drawable.dot_err : R.drawable.dot_off);
        statusText.setText(running ? "网关运行中" : "starting".equals(state) ? "正在启动" : "retrying".equals(state) ? "正在恢复" : error ? "需要处理" : "已停止");
        String detail = GatewayService.lastError();
        statusDetail.setText(detail.isEmpty() ? (running ? "本机服务在线 · 可打开管理面板" : busy ? "正在检查本机服务，请稍候；你可以随时停止。" : "点击启动，让手机成为你的 AI 网关。") : detail);
        if ("retrying".equals(state)) {
            java.util.regex.Matcher retryDetail = java.util.regex.Pattern.compile("(\\d+) 秒后重试（(\\d+/4)）").matcher(detail);
            if (retryDetail.find()) statusDetail.setText("网关异常 · " + retryDetail.group(2) + " 次恢复中 · " + retryDetail.group(1) + " 秒后重试");
        }
        errorDetail.setVisibility(!detail.isEmpty() && (error || "retrying".equals(state)) ? View.VISIBLE : View.GONE);
        errorDetail.setText(!detail.isEmpty() ? detail : "");
        btnToggle.setText(running || busy ? "停止网关" : error ? "重新尝试" : "启动网关");
        btnOpenApp.setEnabled(running);
        btnOpenBrowser.setEnabled(running);
        btnOpenApp.setAlpha(running ? 1f : 0.55f);
        btnOpenBrowser.setAlpha(running ? 1f : 0.55f);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        urlLocal.setText(NetInfo.localUrl());
        urlApi.setText(NetInfo.localUrl() + "/v1");
        urlLocal.setAlpha(running ? 1f : 0.5f);
        urlApi.setAlpha(running ? 1f : 0.5f);
        urlLocal.setEnabled(running);
        urlApi.setEnabled(running);

        if (Config.exposeLan(this) && running) {
            String lan = NetInfo.lanUrl(this);
            urlLan.setText(lan == null ? "尚未取得局域网地址" : lan);
            urlLan.setVisibility(View.VISIBLE);
            urlLan.setEnabled(lan != null);
        } else {
            urlLan.setText(Config.exposeLan(this) ? "网关启动后显示局域网地址" : "局域网尚未就绪 · 仅本机可访问");
            urlLan.setVisibility(View.VISIBLE);
            urlLan.setEnabled(false);
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        batteryState.setText(pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())
            ? "电池优化已豁免；系统仍可能限制后台服务。"
            : "建议允许不受限制的电池使用，并在系统中允许自启动。前台服务不等于永不退出。");
        if (running) {
            maybeRequestNotificationPermission();
            maybeShowSetupTip();
            probePanelStatus();
        } else panelHint.setVisibility(View.GONE);
    }

    /**
     * 探一下管理面板的登录状态（GET /api/panel/status，无需鉴权），
     * 帮用户判断登录页该显示「创建账号」还是「登录」。60 秒内只探一次，
     * 探不到就悄悄隐藏，不打扰。
     */
    private void probePanelStatus() {
        long now = System.currentTimeMillis();
        if (panelProbeInFlight || now - lastPanelProbeMs < 60_000) {
            return;
        }
        lastPanelProbeMs = now;
        panelProbeInFlight = true;
        io.execute(() -> {
            String hint = null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL("http://127.0.0.1:" + Config.PORT + "/api/panel/status").openConnection();
                conn.setConnectTimeout(2000);
                conn.setReadTimeout(2000);
                conn.setRequestMethod("GET");
                if (conn.getResponseCode() == 200) {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                        String line;
                        while ((line = r.readLine()) != null && sb.length() < 32768) {
                            sb.append(line);
                        }
                    }
                    JSONObject json = new JSONObject(sb.toString());
                    boolean registered = json.optBoolean("registered", false);
                    boolean captcha = json.optBoolean("captchaEnabled", false);
                    hint = registered
                            ? "面板：已有管理员账号，直接登录即可" + (captcha ? "（登录有人机校验）" : "")
                            : "面板：还没创建管理员账号，点「应用内打开」去创建（密码至少 8 位）";
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
            final String text = hint;
            postUi(() -> {
                panelProbeInFlight = false;
                if (!activityVisible || !GatewayService.isRunning() || text == null) {
                    panelHint.setVisibility(View.GONE);
                } else {
                    panelHint.setText(text);
                    panelHint.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private void maybeShowSetupTip() {
        if (!activityVisible || isFinishing() || isSettingsPage() || !GatewayService.isRunning()
                || getPreferences(MODE_PRIVATE).getBoolean("setupTipShown", false)
                || (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED
                    && !getPreferences(MODE_PRIVATE).getBoolean("notificationPermissionAsked", false))) {
            return;
        }
        getPreferences(MODE_PRIVATE).edit().putBoolean("setupTipShown", true).apply();
        showAppDialog("欢迎使用 Agent2API",
                "网关已经在手机本机启动。首次使用请打开管理面板并创建管理员账号（密码至少 8 位）。\n\n默认仅本机可访问；局域网访问需你在设置中主动开启。",
                "稍后", null, "打开管理面板", () -> openPanel(true), false);
    }

    /**
     * 打开上游桌面管理面板（/）。官方手机面板不纳入本 APK，保持独立使用。
     */
    private void openPanel(boolean inApp) {
        if (!GatewayService.isRunning()) {
            toast("网关未运行，先启动");
            return;
        }
        String url = NetInfo.localUrl() + "/";
        if (inApp) {
            showPanel(true, url);
        } else {
            openExternal(Uri.parse(url));
        }
    }

    private void showPanel(boolean show, String url) {
        if (show) {
            if (webView == null) {
                try {
                    webView = new WebView(this);
                } catch (RuntimeException | LinkageError failure) {
                    showAppDialog("内嵌面板不可用", "可更新 Android System WebView，或改用系统浏览器打开。网关服务会继续运行。",
                        "关闭", null, "浏览器打开", () -> openPanel(false), false);
                    return;
                }
                WebSettings s = webView.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setAllowFileAccess(false);
                s.setAllowContentAccess(false);
                s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
                s.setMediaPlaybackRequiresUserGesture(true);
                s.setLoadWithOverviewMode(true);
                s.setUseWideViewPort(true);
                webView.getSettings().setSupportMultipleWindows(true);
                webView.setWebChromeClient(new WebChromeClient() {
                    @Override public boolean onCreateWindow(WebView view, boolean isDialog,
                                                            boolean isUserGesture, android.os.Message resultMsg) {
                        // The upstream account-login UI intentionally uses window.open().
                        // Android WebView drops that popup unless the host supplies a target;
                        // send the authorized page to the system browser instead.
                        if (!isUserGesture) return false;
                        WebView popup = new WebView(MainActivity.this);
                        popup.getSettings().setJavaScriptEnabled(true);
                        popup.setWebViewClient(new WebViewClient() {
                            @Override public boolean shouldOverrideUrlLoading(WebView child, WebResourceRequest request) {
                                Uri target = request.getUrl();
                                if ("https".equals(target.getScheme()) || "http".equals(target.getScheme())) {
                                    openExternal(target);
                                }
                                child.stopLoading();
                                child.destroy();
                                return true;
                            }
                            @Override public boolean shouldOverrideUrlLoading(WebView child, String url) {
                                Uri target = Uri.parse(url);
                                if ("https".equals(target.getScheme()) || "http".equals(target.getScheme())) openExternal(target);
                                child.stopLoading(); child.destroy(); return true;
                            }
                        });
                        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                        transport.setWebView(popup);
                        resultMsg.sendToTarget();
                        return true;
                    }
                });
                webView.setWebViewClient(new WebViewClient() {
                    @Override public void onPageStarted(WebView view, String target, android.graphics.Bitmap icon) {
                        panelPageFailed = false;
                    }
                    @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                        Uri target = request.getUrl();
                        if (isLocalPanel(target)) return false;
                        if (request.isForMainFrame()) openExternal(target);
                        return true;
                    }
                    @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError failure) {
                        if (request.isForMainFrame()) panelLoadFailed();
                    }
                    @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                        if (request.isForMainFrame() && response.getStatusCode() >= 500) panelLoadFailed();
                    }
                    @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                        // WebView renderer loss must not take down the gateway activity.
                        webContainer.removeView(view);
                        view.destroy(); webView = null;
                        showPanel(false, null);
                        toast("网页渲染进程已结束，网关独立运行，可重新打开面板");
                        return true;
                    }
                });
                webContainer.addView(webView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            }
            webView.onResume();
            webView.loadUrl(url);
            panel.setVisibility(View.GONE);
            webContainer.setVisibility(View.VISIBLE);
            webToolbar.setVisibility(View.VISIBLE);
        } else {
            panel.setVisibility(View.VISIBLE);
            webContainer.setVisibility(View.GONE);
            webToolbar.setVisibility(View.GONE);
            if (webView != null) { webView.stopLoading(); webView.onPause(); }
        }
    }

    private static boolean isLocalPanel(Uri uri) {
        return "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()) && uri.getPort() == Config.PORT;
    }

    private void panelLoadFailed() {
        if (panelPageFailed || !activityVisible || !alive()) return;
        panelPageFailed = true;
        String gatewayState = GatewayService.state();
        String diagnostic = GatewayService.lastError();
        String detail = "这可能只是面板请求失败，不一定代表网关进程已退出。当前服务状态：" + gatewayState
                + (diagnostic.isEmpty() ? "。" : "。\n\n最近状态：" + diagnostic);
        showAppDialog("管理面板连接中断", detail, "返回控制台", () -> showPanel(false, null),
                "重试页面", () -> { if (webView != null) webView.reload(); }, false);
    }

    private void openExternal(Uri uri) {
        if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) {
            toast("已拦截非网页链接"); return;
        }
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); }
        catch (android.content.ActivityNotFoundException | SecurityException unavailable) { toast("没有可用的浏览器"); }
    }

    private void requestIgnoreBatteryOptimization() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) {
            return;
        }
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast("已关闭电池优化");
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (RuntimeException unavailable) { toast("请到系统应用设置中允许不受限制的电池使用"); }
        }
    }

    private void showLogs() {
        File file = NativeRuntime.logFile(this);
        io.execute(() -> {
                    String text;
                    try { text = DiagnosticText.tail(file, 64 * 1024, 200); }
                    catch (Exception failure) { text = "读取失败：" + failure.getClass().getSimpleName(); }
                    String safe = DiagnosticText.redact(text);
                    postUi(() -> {
                        if (!activityVisible) return;
                        showLogsSheet(safe);
                    });
                });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("settingsPage", isSettingsPage());
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        io.shutdownNow();
        if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
        if (webView != null) {
            webContainer.removeView(webView); webView.destroy(); webView = null;
        }
        // Activity destruction is not a request to stop the foreground services.
        super.onDestroy();
    }

    private void maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
                && GatewayService.isRunning()
                && !getPreferences(MODE_PRIVATE).getBoolean("notificationPermissionAsked", false)) {
            showAppDialog("允许运行通知", "网关在后台运行时需要显示前台服务通知。允许后可查看运行状态并从通知栏管理；拒绝后系统仍可能限制后台运行。",
                    "暂不", () -> getPreferences(MODE_PRIVATE).edit().putBoolean("notificationPermissionAsked", true).apply(),
                    "继续", () -> {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("notificationPermissionAsked", true).apply();
                        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 11);
                    }, false);
        }
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("agent2api", text));
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /** App-owned rounded dialog surface; avoids the stock Material title/button template. */
    private Dialog showAppDialog(String title, String message, String secondary, Runnable onSecondary,
                                String primary, Runnable onPrimary, boolean danger) {
        Dialog dialog = new Dialog(this);
        activeDialog = dialog;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(8), dp(22), dp(18));
        GradientDrawable sheet = new GradientDrawable();
        sheet.setColor(getColor(R.color.a2a_surface));
        sheet.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        sheet.setStroke(dp(1), getColor(R.color.a2a_outline));
        root.setBackground(sheet);

        TextView handle = new TextView(this);
        handle.setText("──────");
        handle.setGravity(android.view.Gravity.CENTER);
        handle.setTextColor(getColor(R.color.a2a_outline));
        root.addView(handle, new LinearLayout.LayoutParams(-1, dp(22)));

        TextView eyebrow = new TextView(this);
        eyebrow.setText(danger ? "需要确认" : "AGENT2API  ·  本地控制台");
        eyebrow.setTextSize(12);
        eyebrow.setLetterSpacing(0.04f);
        eyebrow.setTextColor(getColor(danger ? R.color.a2a_error : R.color.a2a_primary));
        root.addView(eyebrow, new LinearLayout.LayoutParams(-1, -2));

        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(20);
        heading.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        heading.setTextColor(getColor(R.color.a2a_text));
        LinearLayout.LayoutParams headingLp = new LinearLayout.LayoutParams(-1, -2);
        headingLp.topMargin = dp(8);
        root.addView(heading, headingLp);

        if (message != null && !message.isEmpty()) {
            TextView body = new TextView(this);
            body.setText(message);
            body.setTextSize(14);
            body.setLineSpacing(dp(3), 1f);
            body.setTextColor(getColor(R.color.a2a_text_secondary));
            body.setTextIsSelectable(false);
            LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(-1, -2);
            bodyLp.topMargin = dp(10);
            root.addView(body, bodyLp);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = dp(20);
        root.addView(actions, actionsLp);
        if (secondary != null) {
            MaterialButton cancel = new MaterialButton(this, null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle);
            cancel.setText(secondary);
            cancel.setTransformationMethod(null);
            cancel.setMinHeight(dp(48));
            cancel.setOnClickListener(v -> {
                dialog.dismiss();
                if (onSecondary != null) onSecondary.run();
            });
            actions.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        if (primary != null) {
            MaterialButton confirm = new MaterialButton(this);
            confirm.setText(primary);
            confirm.setTransformationMethod(null);
            confirm.setMinHeight(dp(48));
            confirm.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    getColor(danger ? R.color.a2a_error : R.color.a2a_primary)));
            confirm.setOnClickListener(v -> {
                dialog.dismiss();
                if (onPrimary != null) onPrimary.run();
            });
            LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (secondary != null) confirmLp.setMarginStart(dp(8));
            actions.addView(confirm, confirmLp);
        }

        dialog.setContentView(root);
        dialog.setCanceledOnTouchOutside(secondary != null);
        dialog.setOnDismissListener(d -> { if (activeDialog == dialog) activeDialog = null; });
        dialog.show();
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.width = android.view.WindowManager.LayoutParams.MATCH_PARENT;
            attrs.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT;
            attrs.gravity = android.view.Gravity.BOTTOM;
            attrs.dimAmount = 0.32f;
            window.setAttributes(attrs);
        }
        return dialog;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void showLogsSheet(String safeText) {
        Dialog dialog = new Dialog(this);
        activeDialog = dialog;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(16), dp(20), dp(16));
        GradientDrawable sheet = new GradientDrawable();
        sheet.setColor(getColor(R.color.a2a_surface));
        sheet.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        sheet.setStroke(dp(1), getColor(R.color.a2a_outline));
        content.setBackground(sheet);
        TextView handle = new TextView(this);
        handle.setText("━━━━━━━━");
        handle.setGravity(android.view.Gravity.CENTER);
        handle.setTextColor(getColor(R.color.a2a_outline));
        content.addView(handle, new LinearLayout.LayoutParams(-1, dp(22)));
        TextView title = new TextView(this);
        title.setText("运行诊断 · 最近 200 行");
        title.setTextSize(18);
        title.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        title.setTextColor(getColor(R.color.a2a_text));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
        titleLp.topMargin = dp(8);
        content.addView(title, titleLp);
        TextView note = new TextView(this);
        note.setText("日志已做常见凭据脱敏；分享前请再次检查。" );
        note.setTextSize(12);
        note.setTextColor(getColor(R.color.a2a_text_secondary));
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(-1, -2);
        noteLp.topMargin = dp(4);
        content.addView(note, noteLp);
        TextView log = new TextView(this);
        log.setText(safeText);
        log.setTextSize(12);
        log.setTextIsSelectable(true);
        log.setTextColor(getColor(R.color.a2a_text));
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setBackgroundResource(R.drawable.bg_section);
        scroll.addView(log, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        scrollLp.topMargin = dp(14);
        content.addView(scroll, scrollLp);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = dp(12);
        content.addView(actions, actionsLp);
        MaterialButton close = new MaterialButton(this);
        close.setText("关闭");
        close.setTransformationMethod(null);
        close.setOnClickListener(v -> dialog.dismiss());
        actions.addView(close, new LinearLayout.LayoutParams(0, dp(48), 1f));
        MaterialButton copy = new MaterialButton(this);
        copy.setText("复制脱敏日志");
        copy.setTransformationMethod(null);
        copy.setBackgroundTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.a2a_primary)));
        copy.setTextColor(Color.WHITE);
        copy.setOnClickListener(v -> {
            copyToClipboard(safeText);
            toast("已复制；分享前请再次检查");
        });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        copyLp.setMarginStart(dp(8));
        actions.addView(copy, copyLp);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> { if (activeDialog == dialog) activeDialog = null; });
        dialog.show();
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            android.view.WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.width = android.view.WindowManager.LayoutParams.MATCH_PARENT;
            attrs.height = Math.min(getResources().getDisplayMetrics().heightPixels - dp(48), dp(680));
            attrs.gravity = android.view.Gravity.BOTTOM;
            attrs.dimAmount = 0.42f;
            window.setAttributes(attrs);
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "停止并退出");
        menu.add(0, 2, 1, Config.prefs(this).getBoolean("reduced_effects", false)
                ? "恢复主状态玻璃效果" : "简化视觉效果");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 2) {
            boolean reduced = !Config.prefs(this).getBoolean("reduced_effects", false);
            Config.prefs(this).edit().putBoolean("reduced_effects", reduced).apply();
            recreate();
            return true;
        }
        if (item.getItemId() == 1) {
            confirmStopAndExit();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void confirmStopAndExit() {
        showAppDialog("停止网关并退出？", "这会立即中断正在进行的网关请求。若只是暂时离开应用，请返回桌面，网关会继续运行。",
                "继续运行", null, "停止并退出", () -> { GatewayService.stop(this); finish(); }, true);
    }
}
