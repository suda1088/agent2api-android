package com.suda1088.agent2api;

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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.RadioGroup;
import android.widget.ScrollView;

import androidx.appcompat.app.AlertDialog;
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
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 主界面：状态卡 + 设置 + 内嵌管理面板。
 *
 * 两种浏览方式并存（按需求）：
 *   · 「应用内打开」—— 内置 WebView 加载 http://127.0.0.1:3065/m，全屏面板；
 *   · 「浏览器打开」—— 交给系统浏览器，适合需要多标签 / 复制链接的场景。
 * 局域网与公网地址同样各给一个入口。
 */
public class MainActivity extends AppCompatActivity {

    public static final String ACTION_STATE = "com.suda1088.agent2api.STATE";

    private TextView statusText;
    private View statusDot;
    private TextView urlLocal;
    private TextView urlLan;
    private TextView urlTunnel;
    private MaterialButton btnToggle;
    private MaterialButton btnOpenApp;
    private MaterialButton btnOpenBrowser;
    private MaterialSwitch swLan;
    private RadioGroup tunnelModeGroup;
    private View tokenSection;
    private TextView tunnelState;
    private TextView statusDetail;
    private TextView batteryState;
    private View settingsContent;
    private MaterialButton btnSettings;
    private View webToolbar;
    private EditText etToken;
    private MaterialSwitch swAutostart;
    private LinearProgressIndicator progress;
    private FrameLayout webContainer;
    private LinearLayout panel;
    private WebView webView;
    private TextView panelHint;
    private long lastPanelProbeMs;
    private boolean activityVisible;

    private boolean bindUi = false;
    private boolean receiverRegistered;
    private boolean panelProbeInFlight;
    private boolean tunnelDraftDirty;
    private int tunnelDraftMode;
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
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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
        requestNotificationPermission();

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
        if (savedInstanceState != null && savedInstanceState.getBoolean("settingsExpanded")) {
            setSettingsExpanded(true);
        }
        // Never put a Cloudflare token into the Activity saved-state Bundle.
        // On recreation, reload the committed setting; unsaved credential drafts must be re-entered.
        if (savedInstanceState != null && savedInstanceState.getBoolean("tunnelDraftDirty")) {
            bindUi = true;
            tunnelModeGroup.check(savedInstanceState.getInt("tunnelDraftMode", savedTunnelModeId()));
            etToken.setText("");
            tokenSection.setVisibility(tunnelModeGroup.getCheckedRadioButtonId() == R.id.tunnelToken ? View.VISIBLE : View.GONE);
            bindUi = false;
            tunnelDraftDirty = true;
        } else saveTunnelDraft();
        refresh();
    }

    /** Only the compact brand/hero surfaces use glass; the detailed controls are ordinary cards. */
    private void enableGlass() {
        int[] glassIds = {
                R.id.glassHeader, R.id.glassStatus, R.id.glassLan,
                R.id.glassTunnel, R.id.glassKeepalive, R.id.glassDiag,
        };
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
        urlLan = findViewById(R.id.urlLan);
        urlTunnel = findViewById(R.id.urlTunnel);
        btnToggle = findViewById(R.id.btnToggle);
        btnOpenApp = findViewById(R.id.btnOpenApp);
        btnOpenBrowser = findViewById(R.id.btnOpenBrowser);
        swLan = findViewById(R.id.swLan);
        tunnelModeGroup = findViewById(R.id.tunnelModeGroup);
        tokenSection = findViewById(R.id.tokenSection);
        tunnelState = findViewById(R.id.tvTunnelState);
        statusDetail = findViewById(R.id.tvStatusDetail);
        batteryState = findViewById(R.id.tvBatteryState);
        settingsContent = findViewById(R.id.settingsContent);
        btnSettings = findViewById(R.id.btnSettings);
        webToolbar = findViewById(R.id.webToolbar);
        etToken = findViewById(R.id.etToken);
        swAutostart = findViewById(R.id.swAutostart);
        progress = findViewById(R.id.progress);
        webContainer = findViewById(R.id.webContainer);
        panel = findViewById(R.id.panel);
        panelHint = findViewById(R.id.tvPanelHint);

        TextView version = findViewById(R.id.tvVersion);
        version.setText("上游版本 " + BuildConfig.VERSION_NAME);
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
        btnSettings.setOnClickListener(v -> setSettingsExpanded(settingsContent.getVisibility() != View.VISIBLE));
        findViewById(R.id.btnClosePanel).setOnClickListener(v -> showPanel(false, null));

        swLan.setOnCheckedChangeListener((button, checked) -> {
            if (bindUi) return;
            // Do not commit a setting or expose a socket before confirmation.
            bindUi = true;
            swLan.setChecked(Config.exposeLan(this));
            bindUi = false;
            new AlertDialog.Builder(this)
                .setTitle(checked ? "允许局域网访问？" : "改为仅本机访问？")
                .setMessage((checked ? "同一网络的设备将可以连接手机网关。请先设好管理员和强密码，仅在可信网络使用。" : "其他设备将无法通过手机 IP 访问网关。")
                    + (GatewayService.isRunning() ? "\n\n应用设置会重启网关，中断正在进行的请求。" : "\n\n下次启动网关时生效。"))
                .setPositiveButton("应用", (d,w) -> {
                    Config.setExposeLan(this, checked);
                    bindUi = true; swLan.setChecked(checked); bindUi = false;
                    if (GatewayService.isRunning() || "starting".equals(GatewayService.state()) || "retrying".equals(GatewayService.state())) GatewayService.restart(this);
                    refresh();
                }).setNegativeButton("取消", null).show();
        });
        // Radio selection is a draft; saving is an explicit, single operation.
        tunnelModeGroup.setOnCheckedChangeListener((group, id) -> {
            tokenSection.setVisibility(id == R.id.tunnelToken ? View.VISIBLE : View.GONE);
            if (!bindUi) tunnelDraftDirty = id != savedTunnelModeId();
        });
        etToken.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!bindUi) tunnelDraftDirty = true;
            }
            @Override public void afterTextChanged(android.text.Editable e) {}
        });
        findViewById(R.id.btnSaveTunnel).setOnClickListener(v -> applyTunnelSettings());
        findViewById(R.id.btnSettings).setOnClickListener(v -> setSettingsExpanded(settingsContent.getVisibility() != View.VISIBLE));
        swAutostart.setOnCheckedChangeListener((button, checked) -> {
            if (!bindUi) {
                Config.setAutostart(this, checked);
                if (checked) toast("已开启；仍需在系统设置中允许后台与自启动");
            }
        });
        findViewById(R.id.btnBattery).setOnClickListener(v -> requestIgnoreBatteryOptimization());
        findViewById(R.id.btnLogs).setOnClickListener(v -> showLogs());
        findViewById(R.id.btnMore).setOnClickListener(v -> {
            androidx.appcompat.widget.PopupMenu more = new androidx.appcompat.widget.PopupMenu(this, v);
            onCreateOptionsMenu(more.getMenu());
            more.setOnMenuItemClickListener(this::onOptionsItemSelected);
            more.show();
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
        urlLan.setOnClickListener(copyUrl);
        urlTunnel.setOnClickListener(copyUrl);
    }

    private void setSettingsExpanded(boolean expanded) {
        settingsContent.setVisibility(expanded ? View.VISIBLE : View.GONE);
        btnSettings.setText(expanded ? "收起设置" : "连接与运行设置");
        btnSettings.setContentDescription(expanded ? "收起连接与运行设置" : "展开连接与运行设置");
    }

    private void applyTunnelSettings() {
        int selected = tunnelModeGroup.getCheckedRadioButtonId();
        String mode = selected == R.id.tunnelQuick ? "quick" : selected == R.id.tunnelToken ? "token" : "off";
        String token = etToken.getText().toString().trim();
        if ("token".equals(mode) && token.isEmpty()) token = Config.tunnelToken(this).trim();
        if ("token".equals(mode) && token.isEmpty()) {
            etToken.setError("请填写命名隧道 token"); etToken.requestFocus(); return;
        }
        final String selectedToken = token;
        Runnable apply = () -> {
            // Do not overwrite an existing credential while merely disabling the tunnel.
            Config.saveTunnel(this, mode, "token".equals(mode) ? selectedToken : null);
            etToken.clearFocus();
            if ("off".equals(mode)) {
                TunnelService.stop(this);
                etToken.setText("");
                toast("公网访问已关闭");
            } else if (GatewayService.isRunning()) {
                TunnelService.restart(this);
                toast("已应用，正在建立隧道");
            } else {
                toast("已保存，启动网关后建立隧道");
            }
            etToken.setText("");
            tunnelDraftDirty = false;
            refresh();
        };
        if (!"off".equals(mode)) {
            new AlertDialog.Builder(this).setTitle("开启公网访问？")
                .setMessage("隧道会暴露完整管理面板和 API。请先创建管理员并设置强密码；固定隧道建议再启用 Cloudflare Access。应用后将重建现有隧道。")
                .setPositiveButton("确认应用", (d,w) -> {
                    apply.run(); tunnelDraftDirty = false; saveTunnelDraft();
                }).setNegativeButton("取消", (d,w) -> { tunnelDraftDirty = false; restoreTunnelDraft(); }).show();
        } else { apply.run(); tunnelDraftDirty = false; saveTunnelDraft(); }
    }

    private int savedTunnelModeId() {
        String mode = Config.tunnelMode(this);
        return "quick".equals(mode) ? R.id.tunnelQuick : "token".equals(mode) ? R.id.tunnelToken : R.id.tunnelOff;
    }
    private void saveTunnelDraft() {
        tunnelDraftMode = tunnelModeGroup.getCheckedRadioButtonId();
        // Never keep a duplicate copy of the credential in Activity-owned Strings.
    }
    private void restoreTunnelDraft() {
        bindUi = true;
        tunnelModeGroup.check(savedTunnelModeId());
        etToken.setText("");
        tokenSection.setVisibility("token".equals(Config.tunnelMode(this)) ? View.VISIBLE : View.GONE);
        bindUi = false;
    }

    private void loadConfigToUi() {
        bindUi = true;
        swLan.setChecked(Config.exposeLan(this));
        String mode = Config.tunnelMode(this);
        tunnelModeGroup.check("quick".equals(mode) ? R.id.tunnelQuick : "token".equals(mode) ? R.id.tunnelToken : R.id.tunnelOff);
        etToken.setText("");
        tokenSection.setVisibility("token".equals(mode) ? View.VISIBLE : View.GONE);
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
        checkForUpdate();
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
            showPanel(false, null);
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
        statusText.setText(running ? "网关已就绪" : "starting".equals(state) ? "正在启动网关" : "retrying".equals(state) ? "正在恢复连接" : error ? "启动需要处理" : "网关已停止");
        String detail = GatewayService.lastError();
        statusDetail.setText(detail.isEmpty() ? (running ? "本机服务在线 · 可打开管理面板" : busy ? "正在检查本机服务，请稍候；你可以随时停止。" : "点击启动，让手机成为你的 AI 网关。") : detail);
        btnToggle.setText(running || busy ? "停止网关" : error ? "重新尝试" : "启动网关");
        btnOpenApp.setEnabled(running);
        btnOpenBrowser.setEnabled(running);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        urlLocal.setText(NetInfo.localUrl());
        urlLocal.setAlpha(running ? 1f : 0.5f);
        urlLocal.setEnabled(running);

        if (Config.exposeLan(this) && running) {
            String lan = NetInfo.lanUrl(this);
            urlLan.setText(lan == null ? "尚未取得局域网地址" : lan);
            urlLan.setVisibility(View.VISIBLE);
            urlLan.setEnabled(lan != null);
        } else {
            urlLan.setText("局域网访问未启用");
            urlLan.setVisibility(View.VISIBLE);
            urlLan.setEnabled(false);
        }
        boolean connected = TunnelService.isRunning();
        String tunnel = TunnelService.publicUrl();
        // Never show a saved quick-tunnel URL as live after a restart.
        if (connected && tunnel != null && !tunnel.isEmpty()) {
            urlTunnel.setText(tunnel);
            urlTunnel.setVisibility(View.VISIBLE);
            urlTunnel.setEnabled(true);
        } else {
            urlTunnel.setText(connected ? "固定域名请在 Cloudflare 控制台查看" : "暂无可用公网地址");
            urlTunnel.setVisibility(View.VISIBLE);
            urlTunnel.setEnabled(false);
        }
        String tunnelError = TunnelService.lastError();
        String tunnelRunState = TunnelService.state();
        String tunnelStatus;
        switch (tunnelRunState) {
            case "running":
                tunnelStatus = TunnelService.isRunning()
                    ? "隧道已连接 · 仍需在 Cloudflare 验证域名可访问"
                    : "正在恢复连接";
                break;
            case "starting":
                tunnelStatus = running ? "正在建立隧道连接" : "等待网关就绪后再建立隧道";
                break;
            case "retrying":
                tunnelStatus = "隧道连接中断，正在自动重试";
                break;
            case "error":
                tunnelStatus = "隧道自动重试已暂停";
                break;
            default:
                tunnelStatus = "off".equals(Config.tunnelMode(this))
                    ? "公网访问已关闭" : "隧道尚未启动";
                break;
        }
        if (!tunnelError.isEmpty()) tunnelStatus += "\n" + tunnelError;
        tunnelState.setText(tunnelStatus);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        batteryState.setText(pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())
            ? "电池优化已豁免；系统仍可能限制后台服务。"
            : "建议允许不受限制的电池使用，并在系统中允许自启动。前台服务不等于永不退出。");
        if (running) {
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

    /** 网关第一次跑起来时弹一次操作提示，之后不再打扰。 */
    private void maybeShowSetupTip() {
        if (!activityVisible || isFinishing()) {
            return;
        }
        if (getPreferences(MODE_PRIVATE).getBoolean("setupTipShown", false)) {
            return;
        }
        getPreferences(MODE_PRIVATE).edit().putBoolean("setupTipShown", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("首次使用提示")
                .setMessage("管理面板第一次打开要创建管理员账号（密码至少 8 位），创建成功会直接进入面板。\n\n如果已经创建过账号，面板会显示登录界面，直接用那个账号登录。\n\n点按钮没反应时：先确认按钮不是灰色的，等页面加载完再点；也可以去「诊断 → 查看网关日志」里找原因。")
                .setPositiveButton("知道了", null)
                .show();
    }

    /**
     * 自动匹配官方版：每天最多查一次。官方出了比当前新的版本，
     * 且我们仓库已有对应构建时，弹一次更新提醒；查不到、没新版、
     * 或者我们的对应构建还没好（CI 每天 03:00 UTC 同步一次），都悄悄跳过。
     */
    private void checkForUpdate() {
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
        if (today.equals(prefs.getString("update_last_attempt", ""))) {
            return;
        }
        prefs.edit().putString("update_last_attempt", today).apply();
        io.execute(() -> {
            String officialTag = fetchLatestTag("aimod-cc", "Agent2API");
            if (officialTag == null) {
                return;
            }
            String official = tagToVersion(officialTag);
            String installed = BuildConfig.VERSION_NAME;
            if (official.isEmpty() || compareVersions(official, installed) <= 0) {
                return;
            }
            String ourTag = fetchLatestTag("suda1088", "agent2api-android");
            String ours = tagToVersion(ourTag);
            if (ours.isEmpty() || compareVersions(ours, official) < 0) {
                return; // 我们的对应构建还没好，等 CI 同步，明天再提醒
            }
            SharedPreferences p = getPreferences(MODE_PRIVATE);
            if (official.equals(p.getString("update_ignored_version", ""))) {
                return;
            }
            if (today.equals(p.getString("update_ignored_date", ""))) {
                return;
            }
            postUi(() -> showUpdateDialog(official));
        });
    }

    private void showUpdateDialog(String version) {
        if (!activityVisible || isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 v" + version)
                .setMessage("官方已发布 v" + version + "，我们的对应版本已同步构建完成，是否更新？")
                .setItems(new String[]{"立即更新", "取消", "今日不再提醒", "忽略该版本"}, (d, which) -> {
                    SharedPreferences prefs = getPreferences(MODE_PRIVATE);
                    String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
                    switch (which) {
                        case 0:
                            openExternal(Uri.parse("https://github.com/suda1088/agent2api-android/releases/latest"));
                            break;
                        case 2:
                            prefs.edit().putString("update_ignored_date", today).apply();
                            break;
                        case 3:
                            prefs.edit().putString("update_ignored_version", version).apply();
                            break;
                        default:
                            break; // 取消：什么都不记，下次检查再提醒
                    }
                })
                .show();
    }

    /** 跟随重定向拿到 releases/latest 的最终 tag，如 v3.6.9，失败返回 null（不用 API，不吃限流）。 */
    private static String fetchLatestTag(String owner, String repo) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://github.com/" + owner + "/" + repo + "/releases/latest").openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) {
                return null;
            }
            String path = conn.getURL().getPath(); // /owner/repo/releases/tag/vX.Y.Z
            int idx = path.lastIndexOf("/tag/");
            if (idx < 0) {
                return null;
            }
            return path.substring(idx + 5);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** "v3.6.9-android" -> "3.6.9"；解析失败返回 ""。 */
    private static String tagToVersion(String tag) {
        if (tag == null) {
            return "";
        }
        String v = tag.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        int dash = v.indexOf('-');
        if (dash >= 0) {
            v = v.substring(0, dash);
        }
        return v;
    }

    /** "3.6.9" 与 "3.6.10" 按数字段比较，返回 >0 表示 a 更新。 */
    private static int compareVersions(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int y = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (x != y) {
                return x - y;
            }
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 打开管理面板：完整网关面板（根路径 /，桌面版全功能），
     * 不用移动版 /m —— /m 是精简版管理面板，缺功能（比如插件安装），
     * 登录后跳转也容易卡住；完整面板用 cookie 会话，登录后直接进。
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
                    new AlertDialog.Builder(this).setTitle("系统 WebView 不可用")
                        .setMessage("可更新 Android System WebView，或改用浏览器打开；网关会继续运行。")
                        .setPositiveButton("浏览器打开", (d,w) -> openPanel(false))
                        .setNegativeButton("关闭", null).show();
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
                webView.setWebChromeClient(new WebChromeClient());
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
        new AlertDialog.Builder(this).setTitle("管理面板暂时不可用")
            .setMessage("这不一定是网关崩溃。可重试页面，或返回控制台查看状态与日志。")
            .setPositiveButton("重试", (d,w) -> { if (webView != null) webView.reload(); })
            .setNegativeButton("返回控制台", (d,w) -> showPanel(false, null)).show();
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
        new AlertDialog.Builder(this).setTitle("运行诊断")
            .setItems(new String[]{"网关日志", "隧道日志"}, (dialog, which) -> {
                File file = which == 0 ? NativeRuntime.logFile(this)
                    : new File(NativeRuntime.homeDir(this), "logs/tunnel.log");
                io.execute(() -> {
                    String text;
                    try { text = DiagnosticText.tail(file, 64 * 1024, 200); }
                    catch (Exception failure) { text = "读取失败：" + failure.getClass().getSimpleName(); }
                    String safe = DiagnosticText.redact(text);
                    postUi(() -> {
                        if (!activityVisible) return;
                        TextView content = new TextView(this);
                        int pad = (int)(20 * getResources().getDisplayMetrics().density);
                        content.setPadding(pad,pad,pad,pad);
                        content.setTextSize(12); content.setTextIsSelectable(true); content.setText(safe);
                        ScrollView scroll = new ScrollView(this); scroll.addView(content);
                        new AlertDialog.Builder(this).setTitle(which == 0 ? "网关日志 · 最近 200 行" : "隧道日志 · 最近 200 行")
                            .setView(scroll).setPositiveButton("复制已脱敏日志", (d,w) -> {
                                copyToClipboard(safe); toast("已做常见凭据脱敏，分享前请再次检查");
                            }).setNegativeButton("关闭", null).show();
                    });
                });
            }).setNegativeButton("关闭", null).show();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("settingsExpanded", settingsContent.getVisibility() == View.VISIBLE);
        state.putBoolean("tunnelDraftDirty", tunnelDraftDirty);
        state.putInt("tunnelDraftMode", tunnelModeGroup.getCheckedRadioButtonId());
        // Cloudflare credentials are deliberately excluded from saved Activity state.
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        io.shutdownNow();
        if (webView != null) {
            webContainer.removeView(webView); webView.destroy(); webView = null;
        }
        // Activity destruction is not a request to stop the foreground services.
        super.onDestroy();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 11);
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

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "停止并退出");
        menu.add(0, 2, 1, "简化视觉效果")
            .setCheckable(true).setChecked(Config.prefs(this).getBoolean("reduced_effects", false));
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
            new AlertDialog.Builder(this).setTitle("停止并退出？")
                .setMessage("会中断网关请求并关闭公网隧道。仅返回桌面不会停止服务。")
                .setPositiveButton("停止并退出", (d,w) -> { GatewayService.stop(this); finish(); })
                .setNegativeButton("取消", null).show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
