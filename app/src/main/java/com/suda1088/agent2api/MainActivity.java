package com.suda1088.agent2api;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.example.liquidglass.LiquidGlassView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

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
    private MaterialSwitch swTunnelQuick;
    private MaterialSwitch swTunnelToken;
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

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        enableGlass();
        bindListeners();
        loadConfigToUi();
        requestNotificationPermission();

        if (!GatewayService.isRunning() && !Config.shouldRun(this)) {
            // 首次安装自动启动一次；用户点过停止后只看面板，不再偷偷重启。
            boolean firstRun = !getPreferences(MODE_PRIVATE).getBoolean("hasLaunchedGateway", false);
            if (firstRun) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("hasLaunchedGateway", true).apply();
                GatewayService.start(this);
            }
        }
        refresh();
    }

    /**
     * 液态玻璃：六块玻璃视图（顶栏 / 状态卡 / 四张设置卡）都以 #backdrop
     * 为背景来源跨层级采样。背景是一张静止图片，动态背景没有意义还费电，
     * 所以统一关掉 —— 玻璃只在首次捕获一次，滚动时跟着内容走，不再逐帧
     * 重采样（之前开着是卡顿的主因）。滚动卡片再降采样一档，省出来的
     * 帧率比那点模糊细节重要。collectFrameStats 是库自带的帧率统计，
     * 正式包里关掉。
     */
    private void enableGlass() {
        int[] glassIds = {
                R.id.glassHeader, R.id.glassStatus, R.id.glassLan,
                R.id.glassTunnel, R.id.glassKeepalive, R.id.glassDiag,
        };
        for (int id : glassIds) {
            LiquidGlassView glass = findViewById(id);
            if (glass != null) {
                glass.setEnableDynamicBackground(false);
                glass.setCollectFrameStats(false);
            }
        }
        int[] cardIds = {
                R.id.glassLan, R.id.glassTunnel, R.id.glassKeepalive, R.id.glassDiag,
        };
        for (int id : cardIds) {
            LiquidGlassView glass = findViewById(id);
            if (glass != null) {
                glass.setDownsampleScale(3);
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
        swTunnelQuick = findViewById(R.id.swTunnelQuick);
        swTunnelToken = findViewById(R.id.swTunnelToken);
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
        btnToggle.setOnClickListener(v -> {
            if (GatewayService.isRunning() || Config.shouldRun(this)) {
                GatewayService.stop(this);
                TunnelService.stop(this);
                statusText.setText("正在停止…");
            } else {
                GatewayService.start(this);
                statusText.setText("正在启动…");
            }
            progress.setVisibility(View.VISIBLE);
            statusText.postDelayed(this::refresh, 600);
        });

        btnOpenApp.setOnClickListener(v -> openPanel(true));
        btnOpenBrowser.setOnClickListener(v -> openPanel(false));

        swLan.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindUi) {
                return;
            }
            Config.setExposeLan(this, isChecked);
            if (isChecked && GatewayService.isRunning()) {
                new AlertDialog.Builder(this)
                        .setTitle("开启局域网访问")
                        .setMessage("同一 Wi‑Fi 下的设备可以访问手机上的网关。只在可信网络开启；公网请使用隧道。")
                        .setPositiveButton("知道了", null)
                        .show();
            }
            if (GatewayService.isRunning()) {
                new AlertDialog.Builder(this)
                        .setTitle("需要重启网关")
                        .setMessage("切换访问范围后需重启网关生效。现在重启？")
                        .setPositiveButton("重启", (d, w) -> {
                            GatewayService.stop(this);
                            statusText.postDelayed(() -> GatewayService.start(this), 900);
                            progress.setVisibility(View.VISIBLE);
                        })
                        .setNegativeButton("稍后", null)
                        .show();
            }
            refresh();
        });

        swTunnelQuick.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindUi) {
                return;
            }
            if (isChecked) {
                bindUi = true;
                swTunnelToken.setChecked(false);
                bindUi = false;
                etToken.setVisibility(View.GONE);
                Config.setTunnelMode(this, "quick");
                if (GatewayService.isRunning()) {
                    TunnelService.start(this);
                }
            } else {
                Config.setTunnelMode(this, "off");
                TunnelService.stop(this);
            }
            refresh();
        });

        swTunnelToken.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (bindUi) {
                return;
            }
            etToken.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            if (isChecked) {
                bindUi = true;
                swTunnelQuick.setChecked(false);
                bindUi = false;
                Config.setTunnelMode(this, "token");
                String token = etToken.getText().toString().trim();
                if (!token.isEmpty()) {
                    Config.setTunnelToken(this, token);
                    if (GatewayService.isRunning()) {
                        TunnelService.start(this);
                    }
                }
            } else {
                Config.setTunnelMode(this, "off");
                TunnelService.stop(this);
            }
            refresh();
        });

        etToken.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                Config.setTunnelToken(this, etToken.getText().toString().trim());
            }
        });

        swAutostart.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!bindUi) {
                Config.setAutostart(this, isChecked);
            }
        });

        findViewById(R.id.btnBattery).setOnClickListener(v -> requestIgnoreBatteryOptimization());
        findViewById(R.id.btnLogs).setOnClickListener(v -> showLogs());
        findViewById(R.id.btnCopyHome).setOnClickListener(v -> {
            copyToClipboard(NativeRuntime.homeDir(this).getAbsolutePath());
            toast("已复制数据目录");
        });

        // 地址点一下就复制，省得长按选中
        View.OnClickListener copyUrl = v -> {
            copyToClipboard(((TextView) v).getText().toString());
            toast("已复制地址");
        };
        urlLocal.setOnClickListener(copyUrl);
        urlLan.setOnClickListener(copyUrl);
        urlTunnel.setOnClickListener(copyUrl);
    }

    private void loadConfigToUi() {
        bindUi = true;
        swLan.setChecked(Config.exposeLan(this));
        String mode = Config.tunnelMode(this);
        swTunnelQuick.setChecked("quick".equals(mode));
        swTunnelToken.setChecked("token".equals(mode));
        etToken.setText(Config.tunnelToken(this));
        etToken.setVisibility("token".equals(mode) ? View.VISIBLE : View.GONE);
        swAutostart.setChecked(Config.autostart(this));
        bindUi = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityVisible = true;
        IntentFilter filter = new IntentFilter(ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter);
        }
        refresh();
    }

    @Override
    protected void onPause() {
        activityVisible = false;
        try {
            unregisterReceiver(stateReceiver);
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
        boolean running = GatewayService.isRunning();
        statusDot.setBackgroundResource(running ? R.drawable.dot_on : R.drawable.dot_off);
        statusText.setText(running ? "运行中" : "未运行");
        btnToggle.setText(running ? "停止" : "启动");
        progress.setVisibility(View.GONE);

        urlLocal.setText(NetInfo.localUrl());
        urlLocal.setVisibility(View.VISIBLE);

        if (Config.exposeLan(this) && running) {
            String lan = NetInfo.lanUrl(this);
            urlLan.setText(lan == null ? "（未连上局域网）" : lan);
            urlLan.setVisibility(View.VISIBLE);
        } else {
            urlLan.setVisibility(View.GONE);
        }

        String tunnel = TunnelService.publicUrl();
        if (tunnel == null || tunnel.isEmpty()) {
            tunnel = Config.lastTunnelUrl(this);
        }
        if (tunnel != null && !tunnel.isEmpty() && !"off".equals(Config.tunnelMode(this))) {
            urlTunnel.setText(tunnel);
            urlTunnel.setTextColor(getColor(R.color.a2a_tunnel_link));
            urlTunnel.setVisibility(View.VISIBLE);
        } else if (running && !"off".equals(Config.tunnelMode(this))) {
            // 隧道开了但地址还没回来，别让用户以为没开
            urlTunnel.setText("公网隧道连接中…");
            urlTunnel.setTextColor(getColor(R.color.a2a_text_secondary));
            urlTunnel.setVisibility(View.VISIBLE);
        } else {
            urlTunnel.setVisibility(View.GONE);
        }

        if (!running && !GatewayService.lastError().isEmpty()) {
            statusText.setText("异常：" + GatewayService.lastError());
            statusDot.setBackgroundResource(R.drawable.dot_err);
        }

        if (running) {
            probePanelStatus();
            maybeShowSetupTip();
        } else {
            panelHint.setVisibility(View.GONE);
        }
    }

    /**
     * 探一下管理面板的登录状态（GET /api/panel/status，无需鉴权），
     * 帮用户判断登录页该显示「创建账号」还是「登录」。60 秒内只探一次，
     * 探不到就悄悄隐藏，不打扰。
     */
    private void probePanelStatus() {
        long now = System.currentTimeMillis();
        if (now - lastPanelProbeMs < 60_000) {
            return;
        }
        lastPanelProbeMs = now;
        new Thread(() -> {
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
                        while ((line = r.readLine()) != null) {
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
            panelHint.post(() -> {
                if (text == null) {
                    panelHint.setVisibility(View.GONE);
                } else {
                    panelHint.setText(text);
                    panelHint.setVisibility(View.VISIBLE);
                }
            });
        }, "a2a-panel-probe").start();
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
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        }
    }

    private void showPanel(boolean show, String url) {
        if (show) {
            if (webView == null) {
                webView = new WebView(this);
                WebSettings s = webView.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setDatabaseEnabled(true);
                s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                s.setMediaPlaybackRequiresUserGesture(false);
                s.setLoadWithOverviewMode(true);
                s.setUseWideViewPort(true);
                webView.setWebChromeClient(new WebChromeClient());
                webView.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                        Uri target = request.getUrl();
                        if (target.getHost() != null && target.getHost().endsWith("trycloudflare.com")) {
                            startActivity(new Intent(Intent.ACTION_VIEW, target));
                            return true;
                        }
                        return false;
                    }
                });
                webContainer.addView(webView, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            }
            webView.loadUrl(url);
            panel.setVisibility(View.GONE);
            webContainer.setVisibility(View.VISIBLE);
            setTitle("管理面板");
        } else {
            panel.setVisibility(View.VISIBLE);
            webContainer.setVisibility(View.GONE);
            setTitle("Agent2API");
            if (webView != null) {
                webView.loadUrl("about:blank");
            }
        }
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
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void showLogs() {
        File log = NativeRuntime.logFile(this);
        StringBuilder sb = new StringBuilder();
        if (!log.exists()) {
            sb.append("（暂无日志）");
        } else {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(log), "UTF-8"))) {
                List<String> lines = new ArrayList<>();
                String line;
                while ((line = reader.readLine()) != null) {
                    // EasyClash 出口轮询每秒刷一条“不可用”，没装就是噪音，先滤掉再取末尾
                    if (line.contains("EasyClash 出口不可用")) {
                        continue;
                    }
                    lines.add(line);
                }
                int from = Math.max(0, lines.size() - 300);
                for (int i = from; i < lines.size(); i++) {
                    sb.append(lines.get(i)).append('\n');
                }
            } catch (Exception e) {
                sb.append("读取日志失败：").append(e.getMessage());
            }
        }

        new AlertDialog.Builder(this)
                .setTitle("网关日志（末 300 行）")
                .setMessage(sb.toString())
                .setPositiveButton("复制", (d, w) -> copyToClipboard(sb.toString()))
                .setNegativeButton("关闭", null)
                .show();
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
        menu.add(0, 1, 0, "退出");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) {
            GatewayService.stop(this);
            TunnelService.stop(this);
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
