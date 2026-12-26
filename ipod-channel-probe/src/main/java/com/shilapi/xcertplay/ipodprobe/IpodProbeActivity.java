package com.shilapi.xcertplay.ipodprobe;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Standalone car-side probe for the Pioneer iPod/CarPlay audio channel.
 *
 * It never writes the vendor source table. It only:
 *  - reads MediaController state through reflection,
 *  - dumps the vendor Java API surface,
 *  - resolves native MediaManager symbols (read-only),
 *  - plays a bundled 20 s 48 kHz stereo PCM WAV through different stream/token combinations.
 */
public final class IpodProbeActivity extends Activity {
    private static final String TAG = "IpodChannelProbe";
    private static final int DISPLAY_FRONT = 1;
    private static final int SOURCE_IPOD = 203;
    private static final int SOURCE_MEDIA = 300;
    private static final String TOKEN_IPOD = "mediamanager.source.name.ipod";
    private static final String TOKEN_WECARFLOW = "com.tencent.wecarflow.media";
    private static final int STREAM_FRONT = 11;
    private static final int STREAM_REAR = 12;

    private static volatile IpodProbeActivity instance;

    private TextView logView;
    private TextView statusView;
    private TextView autoStatusView;
    private TextView autoProgressView;
    private TextView autoRecentView;
    private TextView wifiAdbStatusView;
    private LinearLayout manualPanel;
    private Button manualToggle;
    private CheckBox loopBox;
    private CheckBox focusBox;
    private File logFile;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object logLock = new Object();

    private Object mediaController;
    private Class<?> mediaControllerClass;
    private WavData wavData;

    private volatile boolean playing;
    private volatile boolean busy;
    private volatile boolean abortMatrix;
    private volatile AudioTrack track;
    private Thread writerThread;
    private volatile int activeStream = -1;
    private volatile String activeToken = "";
    private volatile boolean standardFocusRequested;
    private final AudioManager.OnAudioFocusChangeListener focusListener =
            change -> append("AUDIO standard focus change=" + change);

    private volatile boolean sequenceRunning;
    private volatile boolean sequenceAborted;
    private volatile Dialog activeDialog;
    private final LinkedBlockingQueue<String> dialogResults = new LinkedBlockingQueue<>();
    private final Map<String, String> autoResults = new LinkedHashMap<>();
    private int originalSource = -1;
    private Object sourceListener;
    private java.lang.ref.WeakReference<Object> sourceListenerRef;
    private int autoStartSeconds = 8;
    private final Runnable autoStartCountdown = new Runnable() {
        @Override
        public void run() {
            if (sequenceRunning) return;
            if (autoStartSeconds <= 0) {
                startAutoSequence();
                return;
            }
            setAutoStatus("自动测试将在 " + autoStartSeconds + " 秒后开始\n可点“立即开始”或“停止测试”");
            autoStartSeconds--;
            mainHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        initLogFile();
        setContentView(buildUi());
        append("iPod Channel Probe v0.1.0");
        append("package=" + getPackageName() + " sdk=" + android.os.Build.VERSION.SDK_INT);
        append("device=" + android.os.Build.MANUFACTURER + "/" + android.os.Build.MODEL + " " + android.os.Build.DISPLAY);
        append("logFile=" + (logFile == null ? "unavailable" : logFile.getAbsolutePath()));
        append("auto sequence: A=401+wecarflow, B=11+ipod, C=203+11+ipod");
        probeControllerQuietly();
        mainHandler.postDelayed(this::maybeAutoEnableWifiAdb, 1200);
        Intent launchIntent = getIntent();
        boolean hasCommand = launchIntent != null && launchIntent.hasExtra("cmd");
        setAutoStatus("等待 adb 指令\n可用: test A/B/C, ask, state, dump, stop");
        if (hasCommand) {
            final Intent command = launchIntent;
            mainHandler.post(() -> handleCommand(command));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleCommand(intent);
    }

    public static IpodProbeActivity getInstance() {
        return instance;
    }

    // ---------------------------------------------------------------- adb control

    public void handleCommand(Intent intent) {
        if (intent == null) return;
        String cmd = intent.getStringExtra("cmd");
        if (cmd == null || cmd.isEmpty()) return;
        append("CMD " + cmd + " extras=" + intent.getExtras());
        switch (cmd) {
            case "state":
            case "read":
                runAsync(this::readState);
                return;
            case "dump":
                runAsync(this::dumpVendorApi);
                return;
            case "native":
                runAsync(this::resolveNativeSymbols);
                return;
            case "devices":
                runAsync(this::logAudioDevices);
                return;
            case "sc":
            case "sourcecontroller":
                runAsync(this::probeSourceController);
                return;
            case "ipod":
                runAsync(this::probeIpodController);
                return;
            case "nativecreate":
                runAsync(() -> appendBlock(NativeProbe.nativeCreateSource()));
                return;
            case "nativeset": {
                int id = intent.getIntExtra("id", SOURCE_IPOD);
                int status = intent.getIntExtra("status", 3);
                runAsync(() -> {
                    appendBlock(NativeProbe.nativeSetSourceStatus(id, status));
                    readState();
                });
                return;
            }
            case "nativeon": {
                int display = intent.getIntExtra("display", DISPLAY_FRONT);
                int id = intent.getIntExtra("id", SOURCE_IPOD);
                runAsync(() -> {
                    appendBlock(NativeProbe.nativeChangeSourceOn(display, id));
                    readState();
                });
                return;
            }
            case "source": {
                int id = intent.getIntExtra("id", Integer.MIN_VALUE);
                if (id == Integer.MIN_VALUE) {
                    append("CMD source missing id");
                } else {
                    runAsync(() -> changeSource(id));
                }
                return;
            }
            case "test": {
                String id = intent.getStringExtra("id");
                int seconds = intent.getIntExtra("seconds", 6);
                int stream = intent.getIntExtra("stream", 0);
                String token = intent.getStringExtra("token");
                boolean noswitch = intent.getBooleanExtra("noswitch", false);
                runSingleTestCommand(id, seconds, stream, token, noswitch);
                return;
            }
            case "auto":
                append("auto test removed; use: test C / ask");
                return;
            case "stop":
                abortSequence("adb-stop");
                return;
            case "summary":
                showSummaryDialog();
                return;
            case "smm":
                runAsync(() -> smmProbe(false));
                return;
            case "smmwrite":
                runAsync(() -> smmProbe(true));
                return;
            case "smm203":
                runAsync(() -> switchTo203AndSmmProbe());
                return;
            case "smmstatus":
                runAsync(this::smmStatusQuick);
                return;
            case "src":
                runAsync(() -> srcProbe(false));
                return;
            case "srcwrite":
                runAsync(() -> srcProbe(true));
                return;
            case "spdprobe":
                runAsync(this::spdProbe);
                return;
            case "spdconnect":
                runAsync(this::spdConnect);
                return;
            case "shell": {
                String shellCmd = intent.getStringExtra("shell");
                if (shellCmd != null && !shellCmd.isEmpty()) {
                    append("SHELL: " + shellCmd);
                    runAsync(() -> execRootShell(shellCmd));
                }
                return;
            }
            case "ask": {
                String q = intent.getStringExtra("q");
                String opts = intent.getStringExtra("opts");
                runAsync(() -> showAskDialog(q, opts));
                return;
            }
            case "inject":
                runAsync(this::runNativeInject);
                return;
            case "injectandcheck":
                runAsync(this::runNativeInjectAndCheck);
                return;
            case "frida":
                runAsync(this::runFridaInject);
                return;
            case "wifiadb":
            case "wifiadb_status":
                runWifiAdb(this::refreshWifiAdbStatus);
                return;
            case "wifiadb_on":
                runWifiAdb(() -> setWifiAdb(true));
                return;
            case "wifiadb_off":
                runWifiAdb(() -> setWifiAdb(false));
                return;
            default:
                append("CMD unknown: " + cmd);
        }
    }

    private void runSingleTestCommand(String id, int seconds, int streamOverride, String tokenOverride) {
        runSingleTestCommand(id, seconds, streamOverride, tokenOverride, false);
    }

    private void runSingleTestCommand(String id, int seconds, int streamOverride, String tokenOverride, boolean noSwitch) {
        if (sequenceRunning) {
            append("CMD test ignored: sequence running");
            setAutoStatus("测试进行中，先 stop");
            return;
        }
        if (busy) {
            append("CMD test ignored: manual task running");
            setAutoStatus("手动任务进行中，稍后再试");
            return;
        }
        String key = (id == null || id.isEmpty()) ? "C" : id.toUpperCase(Locale.US);
        int stream = STREAM_FRONT;
        String token = TOKEN_IPOD;
        String label = "iPod通道";
        if (streamOverride > 0) stream = streamOverride;
        if (tokenOverride != null) token = tokenOverride;
        final int finalStream = stream;
        final String finalToken = token;
        final String finalLabel = label;
        final int duration = Math.max(2, Math.min(20, seconds <= 0 ? 6 : seconds));
        sequenceRunning = true;
        sequenceAborted = false;
        dialogResults.clear();
        originalSource = safeGetCurSource();
        append("CMD single test key=" + key + " stream=" + finalStream
                + " token=" + finalToken + " seconds=" + duration
                + " originalSource=" + originalSource);
        setAutoProgress("单测 " + key);
        setAutoStatus("准备 " + finalLabel);
        new Thread(() -> {
            try {
                if (noSwitch) {
                    append("SKIP source switch (noswitch=true)");
                } else {
                setAutoStatus("切到 203...");
                boolean switched = changeSourceAndVerify(SOURCE_IPOD);
                if (!switched) {
                    synchronized (autoResults) {
                        autoResults.put("C", "SKIPPED_203_FAILED");
                    }
                    append("RESULT\tC\tSKIPPED_203_FAILED");
                    setAutoRecent("最近结果：203 未切换");
                    setAutoStatus("203 切换失败，跳过");
                    appendSummary();
                    return;
                }
                }
                pauseNativePlayer();
                sleep(300);
                TestOutcome outcome = runMeasuredTest(key, finalLabel,
                        finalStream, finalToken, duration);
                String choice = confirmTest(outcome);
                if ("ABORTED".equals(choice)) {
                    finishAborted();
                } else {
                    setAutoProgress("单测完成");
                    setAutoStatus(finalLabel + " 完成：" + choiceLabel(choice));
                    appendSummary();
                }
            } catch (Throwable t) {
                append("CMD test ERROR: " + t);
                setAutoStatus("单测异常：" + t);
            } finally {
                sequenceRunning = false;
                stopPlaybackInternal();
                restoreOriginalSource();
            }
        }, "single-test").start();
    }

    // ---------------------------------------------------------------- UI

    private LinearLayout buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(8));
        root.setBackgroundColor(Color.rgb(14, 17, 22));

        TextView title = new TextView(this);
        title.setText("iPod 通道自动测试");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("启动后不自动测试。用 adb 指令控制；每次播放结束后会弹窗询问你实际听到什么。");
        hint.setTextColor(Color.rgb(150, 160, 170));
        hint.setTextSize(12);
        root.addView(hint);

        autoStatusView = new TextView(this);
        autoStatusView.setTextColor(Color.rgb(255, 209, 102));
        autoStatusView.setTextSize(22);
        autoStatusView.setGravity(Gravity.CENTER);
        autoStatusView.setPadding(dp(8), dp(12), dp(8), dp(12));
        autoStatusView.setText("准备开始...");
        root.addView(autoStatusView);

        autoProgressView = new TextView(this);
        autoProgressView.setTextColor(Color.rgb(190, 200, 210));
        autoProgressView.setTextSize(14);
        autoProgressView.setGravity(Gravity.CENTER);
        autoProgressView.setText("步骤 0/3");
        root.addView(autoProgressView);

        autoRecentView = new TextView(this);
        autoRecentView.setTextColor(Color.rgb(150, 160, 170));
        autoRecentView.setTextSize(12);
        autoRecentView.setGravity(Gravity.CENTER);
        autoRecentView.setText("最近结果：-");
        root.addView(autoRecentView);

        LinearLayout wifiCard = new LinearLayout(this);
        wifiCard.setOrientation(LinearLayout.VERTICAL);
        wifiCard.setBackgroundColor(Color.rgb(22, 28, 36));
        wifiCard.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams wifiCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wifiCardLp.setMargins(0, dp(6), 0, dp(6));
        wifiCard.setLayoutParams(wifiCardLp);
        TextView wifiTitle = new TextView(this);
        wifiTitle.setText("无线 ADB（端口 9911 — 固件防火墙白名单 9911/9912/5656/8721）");
        wifiTitle.setTextColor(Color.rgb(140, 200, 255));
        wifiTitle.setTextSize(12);
        wifiCard.addView(wifiTitle);
        wifiAdbStatusView = new TextView(this);
        wifiAdbStatusView.setTextColor(Color.rgb(220, 230, 240));
        wifiAdbStatusView.setTextSize(14);
        wifiAdbStatusView.setPadding(0, dp(4), 0, dp(4));
        wifiAdbStatusView.setText("状态：检查中…");
        wifiCard.addView(wifiAdbStatusView);
        LinearLayout wifiRow = new LinearLayout(this);
        wifiRow.setOrientation(LinearLayout.HORIZONTAL);
        wifiCard.addView(wifiRow);
        String[] wifiLabels = {"开启无线ADB", "关闭无线ADB", "刷新状态"};
        for (String wifiLabel : wifiLabels) {
            Button wifiButton = new Button(this);
            wifiButton.setText(wifiLabel);
            wifiButton.setAllCaps(false);
            wifiButton.setTextSize(12);
            LinearLayout.LayoutParams wifiLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            wifiLp.setMargins(dp(2), dp(2), dp(2), dp(2));
            wifiButton.setLayoutParams(wifiLp);
            wifiButton.setOnClickListener(v -> {
                if ("开启无线ADB".equals(wifiLabel)) {
                    runWifiAdb(() -> setWifiAdb(true));
                } else if ("关闭无线ADB".equals(wifiLabel)) {
                    runWifiAdb(() -> setWifiAdb(false));
                } else {
                    runWifiAdb(this::refreshWifiAdbStatus);
                }
            });
            wifiRow.addView(wifiButton);
        }
        root.addView(wifiCard);

        Button stopButton = new Button(this);
        stopButton.setText("停止测试并恢复原音源");
        stopButton.setAllCaps(false);
        stopButton.setTextSize(18);
        stopButton.setTextColor(Color.WHITE);
        stopButton.setBackgroundColor(Color.rgb(198, 40, 40));
        stopButton.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        stopButton.setOnClickListener(v -> abortSequence("user-stop"));
        root.addView(stopButton);

        manualToggle = new Button(this);
        manualToggle.setText("手动工具 / 日志（默认隐藏）");
        manualToggle.setAllCaps(false);
        manualToggle.setTextSize(13);
        manualToggle.setOnClickListener(v -> {
            boolean visible = manualPanel.getVisibility() == ViewGroup.VISIBLE;
            manualPanel.setVisibility(visible ? ViewGroup.GONE : ViewGroup.VISIBLE);
            manualToggle.setText(visible ? "手动工具 / 日志（默认隐藏）" : "收起手动工具 / 日志");
        });
        root.addView(manualToggle);

        manualPanel = new LinearLayout(this);
        manualPanel.setOrientation(LinearLayout.VERTICAL);
        manualPanel.setVisibility(ViewGroup.GONE);
        manualPanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(manualPanel);

        statusView = new TextView(this);
        statusView.setTextColor(Color.rgb(255, 209, 102));
        statusView.setTextSize(12);
        statusView.setText("当前 source=- mix=- stream=- token=-");
        manualPanel.addView(statusView);

        ScrollView logScroll = new ScrollView(this);
        logScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        logScroll.setBackgroundColor(Color.BLACK);
        logView = new TextView(this);
        logView.setTextColor(Color.rgb(184, 245, 200));
        logView.setTextSize(11);
        logView.setPadding(dp(8), dp(6), dp(8), dp(6));
        logView.setMovementMethod(new ScrollingMovementMethod());
        logView.setTextIsSelectable(true);
        logScroll.addView(logView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        manualPanel.addView(logScroll);

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        manualPanel.addView(controls);

        addRow(controls, "读取状态", "Dump API", "Native 符号", "音频设备");
        addRow(controls, "切到 203", "恢复 300", "切到 301");
        addRow(controls, "401+wecarflow", "11+ipod", "11+wecarflow");
        addRow(controls, "3+默认", "停止", "跑矩阵", "清屏");
        addRow(controls, "SMM探针(读)", "SMM探针(写)", "切203+SMM", "SMM状态");
        addRow(controls, "源管探针", "源管写203", "切203+源管");
        addRow(controls, "Native注入", "注入+状态");
        addRow(controls, "Frida注入", "Frida+切203");
        addRow(controls, "SPD连接", "SPD+切203");

        loopBox = new CheckBox(this);
        loopBox.setText("循环播放");
        loopBox.setTextColor(Color.WHITE);
        loopBox.setTextSize(13);
        controls.addView(loopBox);

        focusBox = new CheckBox(this);
        focusBox.setText("播放前请求标准音频焦点");
        focusBox.setTextColor(Color.WHITE);
        focusBox.setTextSize(13);
        focusBox.setChecked(true);
        controls.addView(focusBox);

        return root;
    }

    // ---------------------------------------------------------------- wifi adb

    /** 独立线程，避免占用 runAsync 的 busy 标志影响测试流程。 */
    private void runWifiAdb(Runnable task) {
        new Thread(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                append("WIFIADB TASK ERROR: " + t);
            }
        }, "wifiadb-task").start();
    }

    private void setWifiAdbStatusText(String text) {
        mainHandler.post(() -> {
            if (wifiAdbStatusView != null) wifiAdbStatusView.setText(text);
        });
    }

    private String wifiAdbSummary(String ip, boolean listening) {
        return "状态：" + (listening ? "已开启 ✔" : "未开启")
                + "\n地址：" + ip + ":" + WifiAdbController.PORT
                + "\nMac 端：adb connect " + ip + ":" + WifiAdbController.PORT;
    }

    private void refreshWifiAdbStatus() {
        String ip = WifiAdbController.wifiIp(this);
        if (ip.isEmpty()) {
            setWifiAdbStatusText("状态：未连接 Wi-Fi（请先把车机连到与 Mac 相同的网络）");
            append("WIFIADB: no wifi ip");
            return;
        }
        String raw = WifiAdbController.status(this);
        boolean on = WifiAdbController.isListening(raw);
        setWifiAdbStatusText(wifiAdbSummary(ip, on));
        append("WIFIADB status ip=" + ip + " raw=" + raw);
    }

    private void setWifiAdb(boolean enable) {
        String ip = WifiAdbController.wifiIp(this);
        append("WIFIADB " + (enable ? "enable" : "disable") + " ip=" + ip);
        String raw = enable ? WifiAdbController.enable(this) : WifiAdbController.disable(this);
        append("WIFIADB raw=" + raw);
        boolean on = WifiAdbController.isListening(raw);
        setWifiAdbStatusText(ip.isEmpty()
                ? "状态：" + (on ? "已开启 ✔" : "未开启") + "（未连接 Wi-Fi）"
                : wifiAdbSummary(ip, on));
    }

    private void maybeAutoEnableWifiAdb() {
        runWifiAdb(() -> {
            String ip = WifiAdbController.wifiIp(this);
            if (ip.isEmpty()) {
                setWifiAdbStatusText("状态：未连接 Wi-Fi（请先把车机连到与 Mac 相同的网络）");
                append("WIFIADB auto: skipped (no wifi)");
                return;
            }
            String raw = WifiAdbController.status(this);
            if (WifiAdbController.isListening(raw)) {
                append("WIFIADB auto: already listening");
            } else {
                append("WIFIADB auto: enabling on ip=" + ip);
                raw = WifiAdbController.enable(this);
                append("WIFIADB auto raw=" + raw);
            }
            setWifiAdbStatusText(wifiAdbSummary(ip, WifiAdbController.isListening(raw)));
        });
    }

    private void addRow(LinearLayout parent, String... labels) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (String label : labels) {
            Button button = new Button(this);
            button.setText(label);
            button.setAllCaps(false);
            button.setTextSize(13);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            button.setLayoutParams(lp);
            final String action = label;
            button.setOnClickListener(v -> onButton(action));
            row.addView(button);
        }
        parent.addView(row);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private void onButton(String action) {
        switch (action) {
            case "读取状态":
                runAsync(this::readState);
                return;
            case "Dump API":
                runAsync(this::dumpVendorApi);
                return;
            case "Native 符号":
                runAsync(this::resolveNativeSymbols);
                return;
            case "切到 203":
                runAsync(() -> changeSource(SOURCE_IPOD));
                return;
            case "恢复 300":
                runAsync(() -> changeSource(SOURCE_MEDIA));
                return;
            case "切到 301":
                runAsync(() -> changeSource(301));
                return;
            case "401+wecarflow":
                runAsync(() -> playTest(401, TOKEN_WECARFLOW, "401+wecarflow"));
                return;
            case "11+ipod":
                runAsync(() -> playTest(STREAM_FRONT, TOKEN_IPOD, "11+ipod"));
                return;
            case "11+wecarflow":
                runAsync(() -> playTest(STREAM_FRONT, TOKEN_WECARFLOW, "11+wecarflow"));
                return;
            case "3+默认":
                runAsync(() -> playTest(AudioManager.STREAM_MUSIC, null, "3+default"));
                return;
            case "停止":
                if (sequenceRunning) {
                    abortSequence("manual-stop");
                } else {
                    abortMatrix = true;
                    stopPlayback();
                }
                return;
            case "跑矩阵":
                runAsync(this::runMatrix);
                return;
            case "音频设备":
                runAsync(this::logAudioDevices);
                return;
            case "SMM探针(读)":
                runAsync(() -> smmProbe(false));
                return;
            case "SMM探针(写)":
                runAsync(() -> smmProbe(true));
                return;
            case "切203+SMM":
                runAsync(this::switchTo203AndSmmProbe);
                return;
            case "SMM状态":
                runAsync(this::smmStatusQuick);
                return;
            case "源管探针":
                runAsync(() -> srcProbe(false));
                return;
            case "源管写203":
                runAsync(() -> srcProbe(true));
                return;
            case "切203+源管":
                runAsync(this::switchTo203AndSrcProbe);
                return;
            case "Native注入":
                runAsync(this::runNativeInject);
                return;
            case "注入+状态":
                runAsync(this::runNativeInjectAndCheck);
                return;
            case "Frida注入":
                runAsync(this::runFridaInject);
                return;
            case "Frida+切203":
                runAsync(this::runFridaAndSwitch);
                return;
            case "SPD连接":
                runAsync(this::spdConnect);
                return;
            case "SPD+切203":
                runAsync(this::spdConnectAndSwitch);
                return;
            case "清屏":
                if (logView != null) logView.setText("");
                return;
            default:
                append("unknown action: " + action);
        }
    }

    // ---------------------------------------------------------------- auto sequence

    private void setAutoStatus(String text) {
        mainHandler.post(() -> {
            if (autoStatusView != null) autoStatusView.setText(text);
        });
    }

    private void setAutoProgress(String text) {
        mainHandler.post(() -> {
            if (autoProgressView != null) autoProgressView.setText(text);
        });
    }

    private void setAutoRecent(String text) {
        mainHandler.post(() -> {
            if (autoRecentView != null) autoRecentView.setText(text);
        });
    }

    private void dismissActiveDialog() {
        Dialog dialog = activeDialog;
        activeDialog = null;
        if (dialog != null) {
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private void startAutoSequence() {
        if (sequenceRunning) {
            setAutoStatus("自动测试已在运行");
            return;
        }
        if (busy) {
            setAutoStatus("手动任务进行中，稍后再试");
            return;
        }
        mainHandler.removeCallbacks(autoStartCountdown);
        dismissActiveDialog();
        dialogResults.clear();
        synchronized (autoResults) {
            autoResults.clear();
        }
        sequenceRunning = true;
        sequenceAborted = false;
        autoStartSeconds = 0;
        setAutoProgress("步骤 0/3");
        setAutoStatus("自动测试启动...");
        setAutoRecent("最近结果：-");
        new Thread(this::runAutoSequence, "auto-sequence").start();
    }

    private void runAutoSequence() {
        append("AUTO START");
        try {
            readState();
            originalSource = safeGetCurSource();
            append("AUTO originalSource=" + originalSource);
            setAutoStatus("收集厂商 API / native 符号 / SMM 探针...");
            resolveNativeSymbols();
            dumpVendorApi();
            // SMM read probe (non-destructive) as part of auto sequence
            setAutoStatus("SMM 读探针运行中...");
            try {
                String smmResult = NativeProbe.smmProbe(IpodProbeActivity.this, false);
                append("AUTO SMM_PROBE: " + smmResult);
                setAutoRecent("SMM探针: OK");
            } catch (Throwable t) {
                append("AUTO SMM_PROBE ERROR: " + t.getMessage());
                setAutoRecent("SMM探针: " + t.getMessage());
            }
            if (sequenceAborted) {
                finishAborted();
                return;
            }
            boolean source300 = changeSourceAndVerify(SOURCE_MEDIA);
            append("AUTO baseline source300=" + source300);
            if (sequenceAborted) {
                finishAborted();
                return;
            }

            pauseNativePlayer();
            sleep(400);

            setAutoProgress("步骤 1/3");
            TestOutcome a = runMeasuredTest("A", "A 媒体基线 401+wecarflow",
                    401, TOKEN_WECARFLOW, 6);
            String aChoice = confirmTest(a);
            if ("ABORTED".equals(aChoice)) {
                finishAborted();
                return;
            }
            sleep(500);
            pauseNativePlayer();
            sleep(300);

            setAutoProgress("步骤 2/3");
            TestOutcome b = runMeasuredTest("B", "B iPod令牌 11+ipod",
                    STREAM_FRONT, TOKEN_IPOD, 6);
            String bChoice = confirmTest(b);
            if ("ABORTED".equals(bChoice)) {
                finishAborted();
                return;
            }
            sleep(500);

            setAutoProgress("步骤 3/3");
            setAutoStatus("正在尝试切到 203...");
            boolean switched = changeSourceAndVerify(SOURCE_IPOD);
            if (switched) {
                setAutoStatus("已切到 203，播放 11+ipod");
                TestOutcome c = runMeasuredTest("C", "C 203源 11+ipod",
                        STREAM_FRONT, TOKEN_IPOD, 6);
                String cChoice = confirmTest(c);
                if ("ABORTED".equals(cChoice)) {
                    finishAborted();
                    return;
                }
            } else {
                synchronized (autoResults) {
                    autoResults.put("C", "SKIPPED_203_FAILED");
                }
                append("RESULT\tC\tSKIPPED_203_FAILED");
                setAutoRecent("最近结果：C=跳过（203未切换）");
                setAutoStatus("203 切换失败，跳过 C");
                sleep(800);
            }

            restoreOriginalSource();
            appendSummary();
            setAutoProgress("完成");
            setAutoStatus("自动测试完成\n请查看结果弹窗");
            showSummaryDialog();
        } catch (Throwable t) {
            append("AUTO ERROR: " + t);
            setAutoStatus("自动测试异常：" + t);
            try {
                restoreOriginalSource();
            } catch (Throwable ignored) {
            }
        } finally {
            sequenceRunning = false;
            stopPlaybackInternal();
        }
    }

    private void finishAborted() {
        sequenceAborted = true;
        stopPlaybackInternal();
        restoreOriginalSource();
        setAutoProgress("已停止");
        setAutoStatus("已停止，源已恢复\n日志已保存");
        append("AUTO ABORTED");
        appendSummary();
    }

    private void abortSequence(String reason) {
        mainHandler.removeCallbacks(autoStartCountdown);
        dismissActiveDialog();
        sequenceAborted = true;
        dialogResults.offer("ABORT");
        if (!sequenceRunning && !playing) {
            setAutoStatus("已取消");
            append("AUTO CANCEL reason=" + reason);
            return;
        }
        setAutoStatus("正在停止并恢复原音源...");
        new Thread(() -> {
            stopPlayback();
            restoreOriginalSource();
            setAutoProgress("已停止");
            setAutoStatus("已停止，源已恢复\n日志已保存");
            append("AUTO ABORT reason=" + reason);
        }, "auto-abort").start();
    }

    private boolean changeSourceAndVerify(int sourceId) {
        try {
            int before = getCurSource(DISPLAY_FRONT);
            int result = change2Source(DISPLAY_FRONT, sourceId);
            Thread.sleep(700);
            int after = getCurSource(DISPLAY_FRONT);
            append("SOURCE auto request=" + sourceId + " before=" + before
                    + " result=" + result + " after=" + after);
            return after == sourceId;
        } catch (Throwable t) {
            append("SOURCE auto ERROR id=" + sourceId + ": " + t);
            return false;
        }
    }

    private void restoreOriginalSource() {
        int target = originalSource > 0 ? originalSource : SOURCE_MEDIA;
        boolean ok = changeSourceAndVerify(target);
        if (!ok && target != SOURCE_MEDIA) {
            ok = changeSourceAndVerify(SOURCE_MEDIA);
            target = SOURCE_MEDIA;
        }
        append("AUTO restore source=" + target + " ok=" + ok);
        setAutoRecent("已恢复音源: " + (ok ? target : "失败"));
    }

    private TestOutcome runMeasuredTest(String key, String label, int streamType,
                                        String token, int seconds) {
        TestOutcome outcome = new TestOutcome(key, label, streamType, token);
        AudioTrack t = null;
        try {
            if (sequenceAborted) {
                outcome.aborted = true;
                return outcome;
            }
            stopPlaybackInternal();
            WavData wav = loadWav();
            if (wav == null) {
                outcome.error = "wav";
                return outcome;
            }
            int channelMask = wav.channels >= 2
                    ? AudioFormat.CHANNEL_OUT_STEREO
                    : AudioFormat.CHANNEL_OUT_MONO;
            int minBuffer = AudioTrack.getMinBufferSize(
                    wav.sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuffer <= 0) {
                outcome.error = "minBuffer=" + minBuffer;
                return outcome;
            }
            int bufferSize = Math.max(minBuffer * 4, 16384);
            outcome.bufferSize = bufferSize;
            setAutoStatus("正在播放 " + label + "（" + seconds + " 秒）...");
            t = createTrack(streamType, wav.sampleRate, channelMask,
                    AudioFormat.ENCODING_PCM_16BIT, bufferSize);
            if (t == null) {
                outcome.error = "track-create";
                return outcome;
            }
            outcome.trackCreated = true;
            outcome.trackState = t.getState();
            if (token != null) {
                try {
                    Method setTokenName = AudioTrack.class.getMethod("setTokenName", String.class);
                    Object result = setTokenName.invoke(t, token);
                    append("PLAY setTokenName(" + token + ") -> " + result);
                } catch (NoSuchMethodException e) {
                    append("PLAY setTokenName missing on this firmware");
                }
            }
            outcome.actualStream = streamType;
            try {
                Method getStreamType = AudioTrack.class.getMethod("getStreamType");
                Object value = getStreamType.invoke(t);
                if (value instanceof Integer) outcome.actualStream = (Integer) value;
            } catch (Throwable ignored) {
            }
            append("PLAY " + label + " requestedStream=" + streamType
                    + " actualStream=" + outcome.actualStream + " token=" + token
                    + " state=" + outcome.trackState + " buffer=" + bufferSize);
            if (outcome.trackState != AudioTrack.STATE_INITIALIZED) {
                outcome.error = "not-initialized";
                return outcome;
            }
            if (focusBox != null && focusBox.isChecked()) {
                requestStandardFocus();
            }
            t.play();
            outcome.playbackHeadStart = safePlaybackHead(t);
            track = t;
            playing = true;
            CountDownLatch done = new CountDownLatch(1);
            final AudioTrack trackRef = t;
            Thread writer = new Thread(
                    () -> writeMeasured(trackRef, wav.pcm, seconds * 1000L, outcome, done),
                    "measure-writer");
            writerThread = writer;
            writer.start();
            boolean finished = done.await(seconds + 3L, TimeUnit.SECONDS);
            if (!finished) {
                outcome.writeReason = "timeout";
            }
            playing = false;
            try {
                writer.join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            outcome.playbackHeadEnd = safePlaybackHead(t);
            if (outcome.playbackHeadStart >= 0
                    && outcome.playbackHeadEnd >= outcome.playbackHeadStart) {
                outcome.deltaFrames = outcome.playbackHeadEnd - outcome.playbackHeadStart;
            } else {
                outcome.deltaFrames = -1;
            }
            if (outcome.writeReason == null || outcome.writeReason.isEmpty()) {
                outcome.writeReason = "unknown";
            }
            append("MEASURE " + outcome.describe());
            setAutoStatus(label + " 播放结束");
        } catch (Throwable e) {
            outcome.error = e.toString();
            append("MEASURE ERROR " + label + ": " + e);
            setAutoStatus(label + " 异常：" + e);
        } finally {
            outcome.aborted = sequenceAborted;
            if (t != null) {
                try {
                    if (t.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) t.stop();
                } catch (Throwable ignored) {
                }
                try {
                    t.release();
                } catch (Throwable ignored) {
                }
            }
            if (track == t) track = null;
            writerThread = null;
            playing = false;
            abandonStandardFocus();
        }
        return outcome;
    }

    private void writeMeasured(AudioTrack t, byte[] pcm, long durationMs,
                               TestOutcome outcome, CountDownLatch done) {
        long start = SystemClock.elapsedRealtime();
        long total = 0;
        int zeroWrites = 0;
        long maxStallMs = 0;
        long stallStart = 0;
        int offset = 0;
        String reason = "duration";
        try {
            while (true) {
                if (sequenceAborted) {
                    reason = "aborted";
                    break;
                }
                if (track != t) {
                    reason = "replaced";
                    break;
                }
                if (SystemClock.elapsedRealtime() - start >= durationMs) {
                    reason = "duration";
                    break;
                }
                if (offset >= pcm.length) {
                    offset = 0;
                }
                int chunk = Math.min(4096, pcm.length - offset);
                int written = t.write(pcm, offset, chunk, AudioTrack.WRITE_NON_BLOCKING);
                if (written < 0) {
                    reason = "error" + written;
                    break;
                }
                if (written == 0) {
                    zeroWrites++;
                    if (stallStart == 0L) stallStart = SystemClock.elapsedRealtime();
                    long stall = SystemClock.elapsedRealtime() - stallStart;
                    if (stall > maxStallMs) maxStallMs = stall;
                    if (stall > 250L) {
                        reason = "stall";
                        break;
                    }
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        reason = "interrupted";
                        break;
                    }
                    continue;
                }
                stallStart = 0L;
                offset += written;
                total += written;
            }
        } catch (Throwable e) {
            reason = "exception:" + e;
        } finally {
            outcome.bytesWritten = total;
            outcome.zeroWrites = zeroWrites;
            outcome.maxStallMs = maxStallMs;
            outcome.writeReason = reason;
            done.countDown();
        }
    }

    private String confirmTest(TestOutcome outcome) {
        TestOutcome current = outcome;
        while (!sequenceAborted) {
            if (!current.dataConsumed()) {
                logResult(current, "NO_CONSUMPTION");
                setAutoStatus(current.label + "：系统未消费数据，跳过确认");
                sleep(800);
                return "NO_CONSUMPTION";
            }
            setAutoStatus(current.label + "：请确认听到的声音");
            showConfirmDialog(current);
            String choice;
            try {
                choice = dialogResults.poll(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return abortConfirm(current);
            }
            if (choice == null) {
                return abortConfirm(current);
            }
            if ("REPLAY".equals(choice)) {
                setAutoStatus("重播 " + current.label + "...");
                current = runMeasuredTest(current.key, current.label,
                        current.requestedStream, current.token, 6);
                continue;
            }
            if ("ABORT".equals(choice)) {
                return abortConfirm(current);
            }
            logResult(current, choice);
            return choice;
        }
        return abortConfirm(current);
    }

    private String abortConfirm(TestOutcome current) {
        sequenceAborted = true;
        if (current != null && (current.trackCreated || current.bytesWritten > 0)) {
            logResult(current, "CONFIRM_ABORTED");
        }
        return "ABORTED";
    }

    private void logResult(TestOutcome outcome, String choice) {
        String line = "RESULT\t" + outcome.key + "\t" + outcome.label + "\t"
                + choice + "\t" + outcome.describe();
        append(line);
        synchronized (autoResults) {
            autoResults.put(outcome.key, choice);
        }
        setAutoRecent("最近结果：" + outcome.key + " = " + choiceLabel(choice));
    }

    private void appendSummary() {
        StringBuilder sb = new StringBuilder("===== AUTO SUMMARY =====\n");
        synchronized (autoResults) {
            for (String key : new String[]{"A", "B", "C"}) {
                String value = autoResults.get(key);
                if (value == null) value = "NOT_TESTED";
                sb.append(key).append('\t').append(value).append('\n');
            }
        }
        sb.append("log\t").append(logFile == null ? "unavailable" : logFile.getAbsolutePath()).append('\n');
        sb.append("originalSource\t").append(originalSource).append('\n');
        sb.append("abort\t").append(sequenceAborted).append('\n');
        sb.append("========================");
        appendBlock(sb.toString());
    }

    private String summaryText() {
        StringBuilder sb = new StringBuilder();
        synchronized (autoResults) {
            for (String key : new String[]{"A", "B", "C"}) {
                String value = autoResults.get(key);
                sb.append(testLabel(key)).append(": ")
                        .append(choiceLabel(value)).append('\n');
            }
        }
        sb.append('\n').append("日志: ")
                .append(logFile == null ? "unavailable" : logFile.getAbsolutePath());
        if (sequenceAborted) sb.append('\n').append("状态: 已中止");
        return sb.toString();
    }

    private static String testLabel(String key) {
        switch (key) {
            case "A":
                return "A 媒体基线 401+wecarflow";
            case "B":
                return "B iPod令牌 11+ipod";
            case "C":
                return "C 203源 11+ipod";
            default:
                return key;
        }
    }

    private static String choiceLabel(String choice) {
        if (choice == null) return "未测";
        switch (choice) {
            case "HEARD_NORMAL":
                return "有声正常";
            case "HEARD_ABNORMAL":
                return "有声但异常";
            case "HEARD_ONE_SIDE":
                return "只有一边";
            case "HEARD_BEEP2":
                return "听到两声(左)";
            case "HEARD_BEEP5":
                return "听到五声(右)";
            case "HEARD_UNCLEAR":
                return "听到但分辨不清";
            case "NO_SOUND":
                return "没有声音";
            case "NO_CONSUMPTION":
                return "无数据消费";
            case "SKIPPED_203_FAILED":
                return "跳过（203未切换）";
            case "ABORTED":
                return "中止";
            case "CONFIRM_ABORTED":
                return "已测量未确认（中止）";
            default:
                return choice;
        }
    }

    private void showConfirmDialog(TestOutcome outcome) {
        mainHandler.post(() -> {
            if (isFinishing()) {
                dialogResults.offer("ABORT");
                return;
            }
            Dialog dialog = new Dialog(this);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            ScrollView scroll = new ScrollView(this);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(20), dp(18), dp(20), dp(18));
            content.setBackgroundColor(Color.rgb(26, 31, 38));
            scroll.addView(content);

            TextView title = new TextView(this);
            title.setText("测试 " + outcome.label);
            title.setTextColor(Color.WHITE);
            title.setTextSize(22);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            content.addView(title);

            TextView metrics = new TextView(this);
            metrics.setText(outcome.describe());
            metrics.setTextColor(Color.rgb(150, 160, 170));
            metrics.setTextSize(11);
            content.addView(metrics);

            TextView prompt = new TextView(this);
            prompt.setText("请点击你刚才听到的实际表现：");
            prompt.setTextColor(Color.rgb(255, 209, 102));
            prompt.setTextSize(18);
            prompt.setPadding(0, dp(10), 0, dp(6));
            content.addView(prompt);

            addBigDialogButton(content, "听到了：音乐，正常", Color.rgb(46, 125, 50),
                    () -> { dialogResults.offer("HEARD_NORMAL"); dialog.dismiss(); });
            addBigDialogButton(content, "听到了：两声（左声道）", Color.rgb(0, 121, 107),
                    () -> { dialogResults.offer("HEARD_BEEP2"); dialog.dismiss(); });
            addBigDialogButton(content, "听到了：五声（右声道）", Color.rgb(21, 101, 192),
                    () -> { dialogResults.offer("HEARD_BEEP5"); dialog.dismiss(); });
            addBigDialogButton(content, "听到了：异常（卡顿/杂音/叠加）", Color.rgb(239, 108, 0),
                    () -> { dialogResults.offer("HEARD_ABNORMAL"); dialog.dismiss(); });
            addBigDialogButton(content, "听到了，但分辨不清是什么", Color.rgb(96, 125, 139),
                    () -> { dialogResults.offer("HEARD_UNCLEAR"); dialog.dismiss(); });
            addBigDialogButton(content, "没听到任何声音", Color.rgb(198, 40, 40),
                    () -> { dialogResults.offer("NO_SOUND"); dialog.dismiss(); });

            LinearLayout controls = new LinearLayout(this);
            controls.setOrientation(LinearLayout.HORIZONTAL);
            addDialogButton(controls, "重播", Color.rgb(21, 101, 192), "REPLAY", dialog, true);
            addDialogButton(controls, "停止测试", Color.rgb(69, 90, 100), "ABORT", dialog, true);
            content.addView(controls);

            dialog.setContentView(scroll);
            dialog.setCancelable(false);
            dialog.setCanceledOnTouchOutside(false);
            activeDialog = dialog;
            dialog.setOnDismissListener(d -> {
                if (activeDialog == dialog) activeDialog = null;
            });
            dialog.show();
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                lp.gravity = Gravity.CENTER;
                window.setAttributes(lp);
            }
        });
    }

    private void showSummaryDialog() {
        mainHandler.post(() -> {
            if (isFinishing()) return;
            Dialog dialog = new Dialog(this);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(20), dp(18), dp(20), dp(18));
            content.setBackgroundColor(Color.rgb(26, 31, 38));

            TextView title = new TextView(this);
            title.setText("自动测试完成");
            title.setTextColor(Color.WHITE);
            title.setTextSize(22);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            content.addView(title);

            TextView body = new TextView(this);
            body.setText(summaryText());
            body.setTextColor(Color.rgb(220, 225, 230));
            body.setTextSize(15);
            body.setPadding(0, dp(8), 0, dp(10));
            content.addView(body);

            LinearLayout controls = new LinearLayout(this);
            controls.setOrientation(LinearLayout.HORIZONTAL);
            addSummaryButton(controls, "重新测试", Color.rgb(30, 136, 229), () -> {
                dialog.dismiss();
                mainHandler.postDelayed(this::startAutoSequence, 300);
            });
            addSummaryButton(controls, "完成", Color.rgb(69, 90, 100), () -> {
                dialog.dismiss();
                setAutoStatus("完成，日志已保存");
            });
            content.addView(controls);

            dialog.setContentView(content);
            dialog.setCancelable(false);
            dialog.setCanceledOnTouchOutside(false);
            activeDialog = dialog;
            dialog.setOnDismissListener(d -> {
                if (activeDialog == dialog) activeDialog = null;
            });
            dialog.show();
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                lp.gravity = Gravity.CENTER;
                window.setAttributes(lp);
            }
        });
    }

    private void addBigDialogButton(LinearLayout parent, String text, int color, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(22);
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(76));
        lp.setMargins(0, dp(9), 0, dp(9));
        button.setLayoutParams(lp);
        button.setOnClickListener(v -> action.run());
        parent.addView(button);
    }

    private static int pickOptionColor(String text) {
        if (text.contains("没听到") || text.contains("没有")) return Color.rgb(198, 40, 40);
        if (text.contains("分辨不清")) return Color.rgb(96, 125, 139);
        if (text.contains("异常") || text.contains("杂音") || text.contains("卡顿")) return Color.rgb(239, 108, 0);
        if (text.contains("两声")) return Color.rgb(0, 121, 107);
        if (text.contains("五声")) return Color.rgb(21, 101, 192);
        if (text.contains("重播")) return Color.rgb(69, 90, 100);
        return Color.rgb(46, 125, 50);
    }

    private void showAskDialog(String question, String options) {
        final String q = (question == null || question.trim().isEmpty()) ? "刚才听到什么？" : question.trim();
        String[] choices = (options == null || options.trim().isEmpty())
                ? new String[]{"听到了：音乐，正常", "听到了：两声（左声道）", "听到了：五声（右声道）",
                "听到了：异常（卡顿/杂音）", "听到了，但分辨不清是什么", "没听到任何声音", "重播"}
                : options.split("\\|");
        append("ASK: " + q + " opts=" + java.util.Arrays.toString(choices));
        mainHandler.post(() -> {
            if (isFinishing()) return;
            Dialog dialog = new Dialog(this);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(22), dp(22), dp(22), dp(20));
            content.setBackgroundColor(Color.rgb(26, 31, 38));

            TextView title = new TextView(this);
            title.setText(q);
            title.setTextColor(Color.WHITE);
            title.setTextSize(24);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            title.setGravity(Gravity.CENTER);
            content.addView(title);

            TextView hint = new TextView(this);
            hint.setText("点击你刚才实际听到的内容");
            hint.setTextColor(Color.rgb(255, 209, 102));
            hint.setTextSize(16);
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(0, dp(8), 0, dp(6));
            content.addView(hint);

            for (String raw : choices) {
                final String c = raw.trim();
                if (c.isEmpty()) continue;
                addBigDialogButton(content, c, pickOptionColor(c), () -> {
                    append("ANSWER q=" + q + " choice=" + c);
                    dialog.dismiss();
                });
            }
            ScrollView scroll = new ScrollView(this);
            scroll.addView(content);
            dialog.setContentView(scroll);
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(false);
            activeDialog = dialog;
            dialog.setOnDismissListener(d -> { if (activeDialog == dialog) activeDialog = null; });
            dialog.show();
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.94f);
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                lp.gravity = Gravity.CENTER;
                window.setAttributes(lp);
            }
        });
    }

    private void addDialogButton(LinearLayout parent, String text, int color,
                                 String choice, Dialog dialog) {
        addDialogButton(parent, text, color, choice, dialog, false);
    }

    private void addDialogButton(LinearLayout parent, String text, int color,
                                 String choice, Dialog dialog, boolean horizontal) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(horizontal ? 16 : 18);
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = horizontal
                ? new LinearLayout.LayoutParams(0, dp(52), 1f)
                : new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        button.setLayoutParams(lp);
        button.setOnClickListener(v -> {
            dialogResults.offer(choice);
            dialog.dismiss();
        });
        parent.addView(button);
    }

    private void addSummaryButton(LinearLayout parent, String text, int color, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(17);
        button.setTextColor(Color.WHITE);
        button.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(54), 1f);
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        button.setLayoutParams(lp);
        button.setOnClickListener(v -> action.run());
        parent.addView(button);
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void runAsync(Runnable task) {
        if (sequenceRunning) {
            append("auto sequence running; stop first");
            setAutoStatus("自动测试进行中，请先停止");
            return;
        }
        if (busy) {
            append("busy: another task is running");
            return;
        }
        busy = true;
        new Thread(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                append("TASK ERROR: " + t);
                Log.e(TAG, "task failed", t);
            } finally {
                busy = false;
            }
        }, "probe-task").start();
    }

    // ---------------------------------------------------------------- logging

    private void initLogFile() {
        File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        logFile = new File(dir, "ipod-probe.log");
        try (FileOutputStream fos = new FileOutputStream(logFile, false)) {
            String header = "=== iPod Channel Probe "
                    + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                    + " ===\n";
            fos.write(header.getBytes("UTF-8"));
        } catch (Throwable t) {
            Log.e(TAG, "cannot init log file", t);
            logFile = null;
        }
    }

    private String now() {
        return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
    }

    private void append(String message) {
        String line = now() + " " + message;
        Log.i(TAG, message);
        writeFile(line + "\n");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            appendUi(line + "\n");
        } else {
            mainHandler.post(() -> appendUi(line + "\n"));
        }
    }

    private void appendBlock(String block) {
        Log.i(TAG, block);
        writeFile(block + "\n");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            appendUi(block + "\n");
        } else {
            mainHandler.post(() -> appendUi(block + "\n"));
        }
    }

    private void writeFile(String text) {
        if (logFile == null) return;
        synchronized (logLock) {
            try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
                fos.write(text.getBytes("UTF-8"));
            } catch (Throwable ignored) {
            }
        }
    }

    private void appendUi(String text) {
        if (logView == null) return;
        Editable editable = logView.getEditableText();
        if (editable == null) {
            logView.append(text);
        } else {
            if (editable.length() > 200_000) {
                editable.delete(0, 50_000);
            }
            editable.append(text);
        }
        logView.post(() -> {
            if (logView.getParent() instanceof ScrollView) {
                ((ScrollView) logView.getParent()).fullScroll(ScrollView.FOCUS_DOWN);
            }
        });
    }

    private void updateStatus(int source, int mix, int stream, String token) {
        String text = "当前 source=" + source + " mix=" + mix
                + " stream=" + (stream < 0 ? "-" : String.valueOf(stream))
                + " token=" + (token == null || token.isEmpty() ? "-" : token);
        mainHandler.post(() -> {
            if (statusView != null) statusView.setText(text);
        });
    }

    // ---------------------------------------------------------------- MediaController reflection

    private synchronized Object controller() throws Exception {
        if (mediaController == null) {
            mediaControllerClass = Class.forName("jp.pioneer.ceam.MediaManager.MediaController");
            Method getInstance = mediaControllerClass.getMethod("getInstance");
            mediaController = getInstance.invoke(null);
        }
        return mediaController;
    }

    private void probeControllerQuietly() {
        try {
            Object c = controller();
            append("MediaController=" + (c == null ? "null" : c.getClass().getName()));
        } catch (Throwable t) {
            append("MediaController unavailable: " + t);
        }
    }

    private int getCurSource(int display) throws Exception {
        return (Integer) mediaControllerClass.getMethod("getCurSource", int.class)
                .invoke(controller(), display);
    }

    private int getCurMix(int display) throws Exception {
        return (Integer) mediaControllerClass.getMethod("getCurMix", int.class)
                .invoke(controller(), display);
    }

    private int getSourceStatus(int sourceId) throws Exception {
        return (Integer) mediaControllerClass.getMethod("getSourceStatus", int.class)
                .invoke(controller(), sourceId);
    }

    private int[] getSourceList(int display) throws Exception {
        return (int[]) mediaControllerClass.getMethod("getSourceList", int.class)
                .invoke(controller(), display);
    }

    private int change2Source(int display, int sourceId) throws Exception {
        return (Integer) mediaControllerClass.getMethod("change2Source", int.class, int.class)
                .invoke(controller(), display, sourceId);
    }

    private boolean isLastSourceRecovered() throws Exception {
        return (Boolean) mediaControllerClass.getMethod("isLastSourceRecovered")
                .invoke(controller());
    }

    private int safeGetCurSource() {
        try {
            return getCurSource(DISPLAY_FRONT);
        } catch (Throwable t) {
            return -999;
        }
    }

    private int safeGetCurMix() {
        try {
            return getCurMix(DISPLAY_FRONT);
        } catch (Throwable t) {
            return -999;
        }
    }

    private void readState() {
        try {
            int cur = getCurSource(DISPLAY_FRONT);
            int mix = getCurMix(DISPLAY_FRONT);
            String recovered;
            try {
                recovered = String.valueOf(isLastSourceRecovered());
            } catch (Throwable t) {
                recovered = "ERR";
            }
            String list;
            try {
                list = Arrays.toString(getSourceList(DISPLAY_FRONT));
            } catch (Throwable t) {
                list = "ERR:" + t;
            }
            append("STATE curSource=" + cur + " curMix=" + mix + " lastRecovered=" + recovered);
            append("STATE sourceList(1)=" + list);

            int[] ids = {200, 201, 202, 203, 204, 205, 206, 207, 208, 300, 301, 302, 303};
            StringBuilder sb = new StringBuilder("STATE status:");
            for (int id : ids) {
                try {
                    sb.append(' ').append(id).append('=').append(getSourceStatus(id));
                } catch (Throwable t) {
                    sb.append(' ').append(id).append("=ERR");
                }
            }
            append(sb.toString());
            updateStatus(cur, mix, activeStream, activeToken);
        } catch (Throwable t) {
            append("STATE ERROR: " + t);
        }
    }

    private void changeSource(int sourceId) {
        try {
            int before = getCurSource(DISPLAY_FRONT);
            String beforeStatus;
            try {
                beforeStatus = String.valueOf(getSourceStatus(sourceId));
            } catch (Throwable t) {
                beforeStatus = "ERR";
            }
            append("SOURCE request display=1 id=" + sourceId
                    + " before=" + before + " status(" + sourceId + ")=" + beforeStatus);
            int result = change2Source(DISPLAY_FRONT, sourceId);
            Thread.sleep(700);
            int after = getCurSource(DISPLAY_FRONT);
            String afterStatus;
            try {
                afterStatus = String.valueOf(getSourceStatus(sourceId));
            } catch (Throwable t) {
                afterStatus = "ERR";
            }
            append("SOURCE result=" + result + " after=" + after
                    + " status(" + sourceId + ")=" + afterStatus);
            updateStatus(after, safeGetCurMix(), activeStream, activeToken);
        } catch (Throwable t) {
            append("SOURCE ERROR: " + t);
        }
    }

    // ---------------------------------------------------------------- vendor API dump

    private void dumpVendorApi() {
        String[] classes = {
                "jp.pioneer.ceam.MediaManager.MediaController",
                "jp.pioneer.ceam.MediaManager.SourceController",
                "jp.pioneer.ceam.MediaManager.MediaManager",
                "jp.pioneer.ceam.MediaManager.SourceManager",
                "jp.pioneer.ceam.MediaManager.MediaListener",
                "jp.pioneer.ceam.MediaManager.SourceListener",
                "jp.pioneer.ceam.SmartMediaManager.SmartMediaManager",
                "jp.pioneer.ceam.widget.IPODServer.IPODController",
        };
        StringBuilder sb = new StringBuilder("===== VENDOR API DUMP =====\n");
        for (String name : classes) {
            dumpClass(name, sb);
        }
        sb.append("===== AUDIO API =====\n");
        dumpFilteredMethods(AudioTrack.class, new String[]{"Token", "Stream", "PlaybackHead", "Underrun"}, sb);
        dumpFilteredMethods(AudioAttributes.Builder.class, new String[]{"Legacy", "Usage", "Content"}, sb);
        dumpFilteredFields(AudioManager.class, "STREAM_", sb);
        appendBlock(sb.toString());
        append("VENDOR API dump complete");
    }

    private void dumpClass(String name, StringBuilder sb) {
        try {
            Class<?> clazz = Class.forName(name);
            sb.append("CLASS ").append(name)
                    .append(" extends ").append(typeName(clazz.getSuperclass())).append('\n');
            Class<?>[] interfaces = clazz.getInterfaces();
            if (interfaces.length > 0) {
                sb.append("  implements ");
                for (int i = 0; i < interfaces.length; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(interfaces[i].getName());
                }
                sb.append('\n');
            }
            Method[] methods = clazz.getDeclaredMethods();
            Arrays.sort(methods, (a, b) -> {
                int c = a.getName().compareTo(b.getName());
                return c != 0 ? c : Integer.compare(a.getParameterCount(), b.getParameterCount());
            });
            for (Method m : methods) {
                sb.append("  M ").append(Modifier.toString(m.getModifiers())).append(' ')
                        .append(typeName(m.getReturnType())).append(' ').append(m.getName()).append('(');
                Class<?>[] params = m.getParameterTypes();
                for (int i = 0; i < params.length; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(typeName(params[i]));
                }
                sb.append(")\n");
            }
            Field[] fields = clazz.getDeclaredFields();
            for (Field f : fields) {
                sb.append("  F ").append(Modifier.toString(f.getModifiers())).append(' ')
                        .append(typeName(f.getType())).append(' ').append(f.getName());
                if (Modifier.isStatic(f.getModifiers())) {
                    try {
                        f.setAccessible(true);
                        Object value = f.get(null);
                        if (value instanceof Number || value instanceof String || value instanceof Boolean) {
                            sb.append(" = ").append(value);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                sb.append('\n');
            }
        } catch (Throwable t) {
            sb.append("CLASS ").append(name).append(" ERROR: ").append(t).append('\n');
        }
    }

    private void dumpFilteredMethods(Class<?> clazz, String[] keywords, StringBuilder sb) {
        sb.append("CLASS ").append(clazz.getName()).append('\n');
        Method[] methods = clazz.getDeclaredMethods();
        Arrays.sort(methods, (a, b) -> a.getName().compareTo(b.getName()));
        for (Method m : methods) {
            boolean match = false;
            for (String keyword : keywords) {
                if (m.getName().toLowerCase(Locale.US).contains(keyword.toLowerCase(Locale.US))) {
                    match = true;
                    break;
                }
            }
            if (!match) continue;
            sb.append("  M ").append(Modifier.toString(m.getModifiers())).append(' ')
                    .append(typeName(m.getReturnType())).append(' ').append(m.getName()).append('(');
            Class<?>[] params = m.getParameterTypes();
            for (int i = 0; i < params.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(typeName(params[i]));
            }
            sb.append(")\n");
        }
    }

    private void dumpFilteredFields(Class<?> clazz, String prefix, StringBuilder sb) {
        sb.append("CLASS ").append(clazz.getName()).append(" fields starting ").append(prefix).append('\n');
        Field[] fields = clazz.getDeclaredFields();
        Arrays.sort(fields, (a, b) -> a.getName().compareTo(b.getName()));
        for (Field f : fields) {
            if (!f.getName().startsWith(prefix)) continue;
            sb.append("  F ").append(typeName(f.getType())).append(' ').append(f.getName());
            try {
                f.setAccessible(true);
                Object value = f.get(null);
                if (value instanceof Number) sb.append(" = ").append(value);
            } catch (Throwable ignored) {
            }
            sb.append('\n');
        }
    }

    private static String typeName(Class<?> c) {
        if (c == null) return "?";
        if (c.isArray()) return typeName(c.getComponentType()) + "[]";
        return c.getSimpleName();
    }

    // ---------------------------------------------------------------- native symbols

    private void resolveNativeSymbols() {
        try {
            appendBlock(NativeProbe.resolveSymbols());
        } catch (Throwable t) {
            append("NATIVE ERROR: " + t);
        }
    }

    // ---------------------------------------------------------------- SMM probe (root)

    private void smmProbe(boolean destructive) {
        setAutoStatus(destructive ? "SMM 写探针运行中...（需要 root）" : "SMM 读探针运行中...（需要 root）");
        String label = destructive ? "SMM_WRITE" : "SMM_READ";
        append("SMM " + label + " starting...");
        try {
            String result = NativeProbe.smmProbe(this, destructive);
            appendBlock(result);
            setAutoStatus("SMM " + label + " 完成");
        } catch (Throwable t) {
            append("SMM " + label + " ERROR: " + t);
            setAutoStatus("SMM " + label + " 失败: " + t.getMessage());
        }
    }

    private void switchTo203AndSmmProbe() {
        setAutoStatus("切到 203 + SMM 读探针...");
        append("SMM: 先切到 203...");
        try {
            changeSource(SOURCE_IPOD);
            Thread.sleep(1000);
            readState();
            append("SMM: 203 切换完成，开始探针...");
            smmProbe(false);
        } catch (Throwable t) {
            append("SMM 203+probe ERROR: " + t);
            setAutoStatus("SMM 203+probe 失败");
        }
    }

    private void srcProbe(boolean destructive) {
        setAutoStatus(destructive ? "源管写探针运行中..." : "源管读探针运行中...");
        String label = destructive ? "SRC_WRITE" : "SRC_READ";
        append("SRC " + label + " starting...");
        try {
            String result = NativeProbe.srcProbe(this, destructive);
            appendBlock(result);
            // Also read state after destructive probe
            if (destructive) {
                runAsync(this::readState);
            }
            setAutoStatus("SRC " + label + " 完成");
        } catch (Throwable t) {
            append("SRC " + label + " ERROR: " + t);
            setAutoStatus("SRC " + label + " 失败: " + t.getMessage());
        }
    }

    private void switchTo203AndSrcProbe() {
        setAutoStatus("切到 203 + 源管探针...");
        append("SRC: 先切到 203...");
        try {
            changeSource(SOURCE_IPOD);
            Thread.sleep(1000);
            readState();
            srcProbe(false);
        } catch (Throwable t) {
            append("SRC 203+probe ERROR: " + t);
        }
    }

    private void runNativeInject() {
        setAutoStatus("Native注入运行中...");
        append("INJECT starting...");
        try {
            String result = NativeProbe.nativeInject(this);
            appendBlock(result);
            setAutoStatus("注入完成");
        } catch (Throwable t) {
            append("INJECT ERROR: " + t);
            setAutoStatus("注入失败: " + t.getMessage());
        }
    }

    private void execRootShell(String cmd) {
        try {
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(this);
            org.json.JSONObject payload = new org.json.JSONObject()
                .put("action", "SHELL").put("command", cmd).put("arg", "");
            org.json.JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.request(
                this, "PROBE", payload, 15_000, () -> true);
            appendBlock(result.toString(2));
        } catch (Throwable t) {
            append("SHELL ERROR: " + t.getMessage());
        }
    }

    private void spdConnect() {
        setAutoStatus("SPD连接运行中...");
        append("SPD_CONNECT starting...");
        try {
            String result = NativeProbe.spdConnect(this);
            appendBlock(result);
            // Check state after
            runAsync(this::readState);
            setAutoStatus("SPD连接完成");
        } catch (Throwable t) {
            append("SPD_CONNECT ERROR: " + t);
            setAutoStatus("SPD失败: " + t.getMessage());
        }
    }

    private void spdConnectAndSwitch() {
        spdConnect();
        try { Thread.sleep(3000); } catch (Exception ignored) {}
        runAsync(() -> changeSource(SOURCE_IPOD));
        try { Thread.sleep(1000); } catch (Exception ignored) {}
        runAsync(this::readState);
    }

    private void runFridaInject() {
        setAutoStatus("Frida注入运行中...");
        append("FRIDA starting...");
        try {
            String result = NativeProbe.fridaInject(this);
            appendBlock(result);
            setAutoStatus("Frida注入完成");
            // Check state after
            runAsync(this::readState);
        } catch (Throwable t) {
            append("FRIDA ERROR: " + t);
            setAutoStatus("Frida失败: " + t.getMessage());
        }
    }

    private void runFridaAndSwitch() {
        runFridaInject();
        try { Thread.sleep(3000); } catch (Exception ignored) {}
        runAsync(() -> changeSource(SOURCE_IPOD));
        try { Thread.sleep(1000); } catch (Exception ignored) {}
        runAsync(this::readState);
    }

    private void runNativeInjectAndCheck() {
        runNativeInject();
        try { Thread.sleep(2000); } catch (Exception ignored) {}
        runAsync(this::readState);
        try { Thread.sleep(500); } catch (Exception ignored) {}
        // Try switching to 203 after injection
        runAsync(() -> changeSource(SOURCE_IPOD));
    }

    private void spdProbe() {
        setAutoStatus("SPD探针运行中...");
        append("SPD probe starting...");
        try {
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(this);
            org.json.JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.request(
                this, "SPD_PROBE", new org.json.JSONObject(), 30_000, () -> true);
            appendBlock(result.toString(2));
            // Check state after probe
            runAsync(this::readState);
            setAutoStatus("SPD探针完成");
        } catch (Throwable t) {
            append("SPD ERROR: " + t.getMessage());
            setAutoStatus("SPD失败: " + t.getMessage());
        }
    }

    private void smmStatusQuick() {
        setAutoStatus("SMM 快速状态查询...");
        append("SMM quick status starting...");
        try {
            String result = NativeProbe.smmProbe(this, false);
            // Extract sourceStatus from result
            try {
                org.json.JSONObject json = new org.json.JSONObject(result);
                if (json.has("sourceStatus")) {
                    append("SMM sourceStatus: " + json.getJSONObject("sourceStatus").toString(2));
                }
                if (json.has("smmBinderAcquired")) {
                    append("SMM binderAcquired: " + json.getBoolean("smmBinderAcquired"));
                }
                if (json.has("code")) {
                    append("SMM result code: " + json.getString("code"));
                }
            } catch (Exception e) {
                append("SMM parse error: " + e.getMessage());
            }
            setAutoStatus("SMM 状态查询完成");
        } catch (Throwable t) {
            append("SMM status ERROR: " + t);
            setAutoStatus("SMM 状态查询失败: " + t.getMessage());
        }
    }

    private void logAudioDevices() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            append("AUDIO outputSampleRate=" + am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                    + " framesPerBuffer=" + am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER));
            AudioDeviceInfo[] devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : devices) {
                append("AUDIO device id=" + d.getId() + " type=" + d.getType()
                        + " name=" + d.getProductName()
                        + " sampleRates=" + Arrays.toString(d.getSampleRates()));
            }
        } catch (Throwable t) {
            append("AUDIO ERROR: " + t);
        }
    }

    private String call(Object target, String method, Class<?>[] types, Object... args) {
        try {
            Object result = target.getClass().getMethod(method, types).invoke(target, args);
            if (result instanceof Object[]) return Arrays.toString((Object[]) result);
            if (result instanceof int[]) return Arrays.toString((int[]) result);
            if (result instanceof byte[]) return "bytes[" + ((byte[]) result).length + "]";
            return String.valueOf(result);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            return "ERR:" + cause.getClass().getSimpleName()
                    + (cause.getMessage() == null ? "" : ":" + cause.getMessage());
        }
    }

    private void probeSourceController() {
        StringBuilder sb = new StringBuilder("===== SOURCE CONTROLLER =====\n");
        try {
            Class<?> cls = Class.forName("jp.pioneer.ceam.MediaManager.SourceController");
            Object sc = cls.getMethod("getInstance").invoke(null);
            sb.append("instance=").append(sc).append('\n');
            try {
                Class<?> listenerCls = Class.forName("jp.pioneer.ceam.MediaManager.SourceListener");
                if (Looper.myLooper() == null) Looper.prepare();
                java.lang.reflect.Constructor<?> ctor = listenerCls.getDeclaredConstructor();
                ctor.setAccessible(true);
                sourceListener = ctor.newInstance();
                sourceListenerRef = new java.lang.ref.WeakReference<>(sourceListener);
                cls.getMethod("registerListener", java.lang.ref.WeakReference.class)
                        .invoke(sc, sourceListenerRef);
                sb.append("registerListener OK listener=").append(sourceListener).append('\n');
                sleep(800);
            } catch (Throwable t) {
                sb.append("registerListener ERR: ").append(t).append('\n');
            }
            sb.append("getSourceList(1)=")
                    .append(call(sc, "getSourceList", new Class[]{int.class}, 1)).append('\n');
            sb.append("getCurrentSource(1)=")
                    .append(call(sc, "getCurrentSource", new Class[]{int.class}, 1)).append('\n');
            sb.append("getLastSource(1)=")
                    .append(call(sc, "getLastSource", new Class[]{int.class}, 1)).append('\n');
            sb.append("getNextSource(1)=")
                    .append(call(sc, "getNextSource", new Class[]{int.class}, 1)).append('\n');
            String[] names = {"ipod1", "ipod2", "usb1", "tuner", "btaudio", "aux1",
                    "OFF-SOURCE", "aap", "aapsource", "dio", "appradio"};
            for (String name : names) {
                sb.append("name ").append(name)
                        .append(" status=").append(call(sc, "getSourceStatus",
                                new Class[]{String.class}, name))
                        .append(" internal=").append(call(sc, "getInternalSourceStatus",
                                new Class[]{String.class}, name))
                        .append(" existed=").append(call(sc, "isSourceNameExisted",
                                new Class[]{String.class}, name))
                        .append(" frontExisted=").append(call(sc, "isSourceExisted",
                                new Class[]{int.class, String.class}, 1, name))
                        .append('\n');
            }
            sb.append("change2Source(1,ipod1)=").append(call(sc, "change2Source",
                    new Class[]{int.class, String.class}, 1, "ipod1")).append('\n');
            sleep(800);
            sb.append("after current=").append(call(sc, "getCurrentSource",
                            new Class[]{int.class}, 1))
                    .append(" ipod1status=").append(call(sc, "getSourceStatus",
                            new Class[]{String.class}, "ipod1"))
                    .append('\n');
            for (int i = 0; i < 3; i++) {
                sb.append("usbKind(").append(i).append(")=")
                        .append(call(sc, "getUsbKind", new Class[]{int.class}, i)).append('\n');
            }
        } catch (Throwable t) {
            sb.append("SC ERROR: ").append(t).append('\n');
        }
        appendBlock(sb.toString());
    }

    private void probeIpodController() {
        StringBuilder sb = new StringBuilder("===== IPOD CONTROLLER =====\n");
        try {
            Class<?> cls = Class.forName("jp.pioneer.ceam.widget.IPODServer.IPODController");
            Object ic = cls.getMethod("getInstance").invoke(null);
            sb.append("instance=").append(ic).append('\n');
            for (int dev = 0; dev < 2; dev++) {
                sb.append("dev ").append(dev)
                        .append(" auth=").append(call(ic, "getIpodAuthStatus",
                                new Class[]{int.class, Integer.class}, dev, Integer.valueOf(0)))
                        .append(" dataReady=").append(call(ic, "getIpodDataIsReady",
                                new Class[]{int.class, Integer.class}, dev, Integer.valueOf(0)))
                        .append(" dbReady=").append(call(ic, "isDBReady",
                                new Class[]{int.class}, dev))
                        .append(" empty=").append(call(ic, "isIpodEmpty",
                                new Class[]{int.class}, dev))
                        .append(" error=").append(call(ic, "getErrorStatus",
                                new Class[]{int.class, Integer.class}, dev, Integer.valueOf(0)))
                        .append(" play=").append(call(ic, "getPlayStatus",
                                new Class[]{int.class, Integer.class}, dev, Integer.valueOf(0)))
                        .append(" proto=").append(call(ic, "getDeviceProtocolVersion",
                                new Class[]{int.class, Integer.class}, dev, Integer.valueOf(0)))
                        .append(" track=").append(call(ic, "getTrackName",
                                new Class[]{int.class}, dev))
                        .append('\n');
            }
            sb.append("setDBSyncValid(1)=").append(call(ic, "setDBSyncValid",
                    new Class[]{int.class}, 1)).append('\n');
            sleep(300);
            sb.append("authAfter=").append(call(ic, "getIpodAuthStatus",
                    new Class[]{int.class, Integer.class}, 0, Integer.valueOf(0))).append('\n');
            sb.append("trackUp(0)=").append(call(ic, "trackUpDown",
                    new Class[]{int.class, int.class}, 0, 0)).append('\n');
            sb.append("trackDown(1)=").append(call(ic, "trackUpDown",
                    new Class[]{int.class, int.class}, 0, 1)).append('\n');
            sb.append("playPause=").append(call(ic, "playPause",
                    new Class[]{int.class}, 0)).append('\n');
            sleep(300);
            sb.append("playAfter=").append(call(ic, "getPlayStatus",
                    new Class[]{int.class, Integer.class}, 0, Integer.valueOf(0))).append('\n');
        } catch (Throwable t) {
            sb.append("IPOD ERROR: ").append(t).append('\n');
        }
        appendBlock(sb.toString());
    }

    // ---------------------------------------------------------------- WAV playback

    private static final class TestOutcome {
        final String key;
        final String label;
        final int requestedStream;
        final String token;
        int actualStream = -1;
        boolean trackCreated;
        int trackState = -1;
        int bufferSize;
        long bytesWritten;
        long playbackHeadStart = -1;
        long playbackHeadEnd = -1;
        long deltaFrames = -1;
        int zeroWrites;
        long maxStallMs;
        String writeReason = "";
        String error = "";
        boolean aborted;

        TestOutcome(String key, String label, int requestedStream, String token) {
            this.key = key;
            this.label = label;
            this.requestedStream = requestedStream;
            this.token = token;
        }

        boolean dataConsumed() {
            if (!trackCreated || aborted) return false;
            if (writeReason.startsWith("error")
                    || writeReason.startsWith("exception")) {
                return false;
            }
            // Ask the user if we wrote any data or the playback head moved.
            if (deltaFrames > 0) return true;
            if (bytesWritten > 0) return true;
            return false;
        }

        String describe() {
            return "stream=" + requestedStream
                    + " actual=" + actualStream
                    + " token=" + token
                    + " track=" + trackCreated
                    + " bytes=" + bytesWritten
                    + " deltaFrames=" + deltaFrames
                    + " zero=" + zeroWrites
                    + " maxStallMs=" + maxStallMs
                    + " reason=" + writeReason
                    + (error.isEmpty() ? "" : " error=" + error);
        }
    }

    private static final class WavData {
        final byte[] pcm;
        final int sampleRate;
        final int channels;
        final int bitsPerSample;

        WavData(byte[] pcm, int sampleRate, int channels, int bitsPerSample) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.bitsPerSample = bitsPerSample;
        }
    }

    private WavData loadWav() {
        if (wavData != null) return wavData;
        try (InputStream in = getAssets().open("test_music.wav")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) bos.write(buffer, 0, n);
            byte[] all = bos.toByteArray();
            if (all.length < 44
                    || !"RIFF".equals(new String(all, 0, 4, "US-ASCII"))
                    || !"WAVE".equals(new String(all, 8, 4, "US-ASCII"))) {
                throw new IllegalArgumentException("not a RIFF/WAVE file");
            }
            int pos = 12;
            int sampleRate = 48000;
            int channels = 2;
            int bits = 16;
            int dataOffset = -1;
            int dataLength = 0;
            while (pos + 8 <= all.length) {
                String id = new String(all, pos, 4, "US-ASCII");
                int size = le32(all, pos + 4);
                if ("fmt ".equals(id)) {
                    int audioFormat = le16(all, pos + 8);
                    channels = le16(all, pos + 10);
                    sampleRate = le32(all, pos + 12);
                    bits = le16(all, pos + 22);
                    if (audioFormat != 1) {
                        throw new IllegalArgumentException("not PCM, format=" + audioFormat);
                    }
                } else if ("data".equals(id)) {
                    dataOffset = pos + 8;
                    dataLength = Math.min(size, all.length - dataOffset);
                }
                pos += 8 + size + (size & 1);
            }
            if (dataOffset < 0 || dataLength <= 0) {
                throw new IllegalArgumentException("no data chunk");
            }
            byte[] pcm = new byte[dataLength];
            System.arraycopy(all, dataOffset, pcm, 0, dataLength);
            wavData = new WavData(pcm, sampleRate, channels, bits);
            int bytesPerSecond = sampleRate * Math.max(1, channels) * Math.max(1, bits / 8);
            append("WAV loaded rate=" + sampleRate + " ch=" + channels + " bits=" + bits
                    + " bytes=" + dataLength + " durationSec=" + (dataLength / Math.max(1, bytesPerSecond)));
            return wavData;
        } catch (Throwable t) {
            append("WAV ERROR: " + t);
            return null;
        }
    }

    private static int le16(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private void playTest(int streamType, String token, String label) {
        try {
            stopPlaybackInternal();
            WavData wav = loadWav();
            if (wav == null) return;
            if (wav.bitsPerSample != 16) {
                append("PLAY unsupported bits=" + wav.bitsPerSample);
                return;
            }
            int channelMask = wav.channels >= 2
                    ? AudioFormat.CHANNEL_OUT_STEREO
                    : AudioFormat.CHANNEL_OUT_MONO;
            int minBuffer = AudioTrack.getMinBufferSize(
                    wav.sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuffer <= 0) {
                append("PLAY minBuffer invalid=" + minBuffer);
                return;
            }
            int bufferSize = Math.max(minBuffer * 4, 16384);
            AudioTrack newTrack = createTrack(streamType, wav.sampleRate, channelMask,
                    AudioFormat.ENCODING_PCM_16BIT, bufferSize);
            if (newTrack == null) return;

            if (token != null) {
                try {
                    Method setTokenName = AudioTrack.class.getMethod("setTokenName", String.class);
                    Object result = setTokenName.invoke(newTrack, token);
                    append("PLAY setTokenName(" + token + ") -> " + result);
                } catch (NoSuchMethodException e) {
                    append("PLAY setTokenName missing on this firmware");
                }
            }

            int actualStream = streamType;
            try {
                Method getStreamType = AudioTrack.class.getMethod("getStreamType");
                Object value = getStreamType.invoke(newTrack);
                if (value instanceof Integer) actualStream = (Integer) value;
            } catch (Throwable ignored) {
            }

            append("PLAY label=" + label + " requestedStream=" + streamType
                    + " actualStream=" + actualStream + " token=" + token
                    + " state=" + newTrack.getState() + " rate=" + wav.sampleRate
                    + " ch=" + wav.channels + " buffer=" + bufferSize);
            if (newTrack.getState() != AudioTrack.STATE_INITIALIZED) {
                append("PLAY track not initialized");
                newTrack.release();
                return;
            }
            if (focusBox != null && focusBox.isChecked()) {
                requestStandardFocus();
            }
            newTrack.play();
            track = newTrack;
            playing = true;
            activeStream = streamType;
            activeToken = token == null ? "(default)" : token;
            updateStatus(safeGetCurSource(), safeGetCurMix(), activeStream, activeToken);

            final boolean loop = loopBox != null && loopBox.isChecked();
            writerThread = new Thread(() -> writeLoop(newTrack, wav.pcm, label, loop), "ipod-writer");
            writerThread.start();
        } catch (Throwable t) {
            append("PLAY ERROR: " + t);
            Log.e(TAG, "play failed", t);
        }
    }

    private AudioTrack createTrack(int streamType, int sampleRate, int channelMask,
                                   int encoding, int bufferSize) {
        // On this firmware, the legacy AudioTrack constructor routes stream 11/401 to the
        // MIX (navigation) output regardless of token, producing no front-speaker sound.
        // Vendor AudioAttributes with contentType 401 correctly routes to FRONT/SPEAKER.
        // Try attributes first; fall back to legacy only if attributes fail.
        try {
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setContentType(streamType == 11 ? 401 : streamType)
                    .setLegacyStreamType(streamType)
                    .build();
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build();
            AudioTrack candidate = new AudioTrack(attributes, format, bufferSize,
                    AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (candidate.getState() == AudioTrack.STATE_INITIALIZED) {
                append("TRACK attributes contentType=" + attributes.getContentType()
                        + " legacy=" + streamType + " OK");
                return candidate;
            }
            append("TRACK attributes stream=" + streamType + " state=" + candidate.getState());
            candidate.release();
        } catch (Throwable t) {
            append("TRACK attributes stream=" + streamType + " rejected: " + t);
        }
        try {
            AudioTrack candidate = new AudioTrack(streamType, sampleRate, channelMask,
                    encoding, bufferSize, AudioTrack.MODE_STREAM);
            if (candidate.getState() == AudioTrack.STATE_INITIALIZED) {
                append("TRACK legacy stream=" + streamType + " OK");
                return candidate;
            }
            append("TRACK legacy stream=" + streamType + " state=" + candidate.getState());
            candidate.release();
        } catch (Throwable t) {
            append("TRACK legacy stream=" + streamType + " rejected: " + t);
        }
        append("TRACK creation failed stream=" + streamType);
        return null;
    }

    private void writeLoop(AudioTrack audioTrack, byte[] pcm, String label, boolean loop) {
        long startNs = System.nanoTime();
        long lastLogNs = startNs;
        long totalBytes = 0;
        long stallNs = 0;
        int offset = 0;
        String reason = "eof";
        try {
            while (playing && track == audioTrack) {
                if (offset >= pcm.length) {
                    if (loop) {
                        offset = 0;
                    } else {
                        reason = "eof";
                        break;
                    }
                }
                int chunk = Math.min(4096, pcm.length - offset);
                int written = audioTrack.write(pcm, offset, chunk, AudioTrack.WRITE_NON_BLOCKING);
                if (written < 0) {
                    reason = "error" + written;
                    break;
                }
                if (written == 0) {
                    if (stallNs == 0L) stallNs = System.nanoTime();
                    if (System.nanoTime() - stallNs > 250_000_000L) {
                        reason = "stall-timeout";
                        break;
                    }
                    Thread.sleep(5);
                    continue;
                }
                stallNs = 0L;
                offset += written;
                totalBytes += written;
                long now = System.nanoTime();
                if (now - lastLogNs >= 1_000_000_000L) {
                    lastLogNs = now;
                    append("WRITE " + label + " bytes=" + totalBytes
                            + " head=" + safePlaybackHead(audioTrack)
                            + " state=" + audioTrack.getPlayState()
                            + " elapsedMs=" + ((now - startNs) / 1_000_000L));
                }
            }
        } catch (Throwable t) {
            reason = "exception:" + t;
            append("WRITE ERROR " + label + ": " + t);
        } finally {
            append("WRITE END " + label + " reason=" + reason
                    + " bytes=" + totalBytes + " head=" + safePlaybackHead(audioTrack));
            finishPlayback(audioTrack);
        }
    }

    private int safePlaybackHead(AudioTrack audioTrack) {
        try {
            return audioTrack.getPlaybackHeadPosition();
        } catch (Throwable t) {
            return -1;
        }
    }

    private void finishPlayback(AudioTrack audioTrack) {
        playing = false;
        if (track == audioTrack) track = null;
        try {
            if (audioTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) audioTrack.stop();
        } catch (Throwable ignored) {
        }
        try {
            audioTrack.release();
        } catch (Throwable ignored) {
        }
        abandonStandardFocus();
        activeStream = -1;
        activeToken = "";
        updateStatus(safeGetCurSource(), safeGetCurMix(), -1, "");
    }

    private void requestStandardFocus() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            int result = am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
            standardFocusRequested = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            append("AUDIO standard focus request result=" + result);
        } catch (Throwable t) {
            append("AUDIO standard focus ERROR: " + t);
        }
    }

    private void abandonStandardFocus() {
        if (!standardFocusRequested) return;
        standardFocusRequested = false;
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.abandonAudioFocus(focusListener);
            append("AUDIO standard focus abandoned");
        } catch (Throwable t) {
            append("AUDIO standard focus abandon ERROR: " + t);
        }
    }

    private void pauseNativePlayer() {
        try {
            Intent intent = new Intent(Intent.ACTION_MEDIA_BUTTON);
            intent.setPackage("com.tencent.wecarflow");
            intent.putExtra(Intent.EXTRA_KEY_EVENT,
                    new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE));
            sendBroadcast(intent);
            append("AUDIO pause native WeCarFlow player broadcast sent");
        } catch (Throwable t) {
            append("AUDIO pause native player ERROR: " + t);
        }
    }

    private void stopPlaybackInternal() {
        AudioTrack current = track;
        if (current == null && writerThread == null) return;
        playing = false;
        Thread writer = writerThread;
        if (writer != null && writer != Thread.currentThread()) {
            try {
                writer.join(1500);
            } catch (InterruptedException ignored) {
            }
        }
        // The writer's finally block releases the track and clears it. Only release here if
        // no writer owned the track (or it failed before entering the finally block).
        if (current != null && track == current) {
            try {
                if (current.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) current.stop();
            } catch (Throwable ignored) {
            }
            try {
                current.release();
            } catch (Throwable ignored) {
            }
        }
        track = null;
        writerThread = null;
        abandonStandardFocus();
        activeStream = -1;
        activeToken = "";
    }

    private void stopPlayback() {
        stopPlaybackInternal();
        append("PLAY stopped");
        updateStatus(safeGetCurSource(), safeGetCurMix(), -1, "");
    }

    // ---------------------------------------------------------------- matrix

    private void runMatrix() {
        abortMatrix = false;
        append("MATRIX start");
        try {
            readState();
            playFor(401, TOKEN_WECARFLOW, "401+wecarflow", 4);
            if (abortMatrix) return;
            playFor(STREAM_FRONT, TOKEN_IPOD, "11+ipod", 4);
            if (abortMatrix) return;
            playFor(STREAM_FRONT, TOKEN_WECARFLOW, "11+wecarflow", 4);
            if (abortMatrix) return;
            playFor(AudioManager.STREAM_MUSIC, null, "3+default", 4);
            if (abortMatrix) return;

            changeSource(SOURCE_IPOD);
            if (abortMatrix) return;
            readState();
            playFor(STREAM_FRONT, TOKEN_IPOD, "203+11+ipod", 6);
            if (abortMatrix) return;

            changeSource(SOURCE_MEDIA);
            readState();
        } finally {
            stopPlaybackInternal();
            append("MATRIX end abort=" + abortMatrix);
        }
    }

    private void playFor(int streamType, String token, String label, int seconds) {
        playTest(streamType, token, label);
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end && playing && !abortMatrix) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        stopPlayback();
        try {
            Thread.sleep(500);
        } catch (InterruptedException ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacks(autoStartCountdown);
        if (playing) {
            // A system overlay (volume dialog, risk prompt, notification) can pause the
            // activity without the user leaving. Stop the current PCM burst but keep the
            // sequence alive; the confirmation dialog will still be there on return.
            stopPlaybackInternal();
            append("AUTO playback stopped onPause; sequence continues");
            setAutoStatus("已暂停播放，返回后继续确认");
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        append("KEY_DOWN code=" + keyCode + " name=" + android.view.KeyEvent.keyCodeToString(keyCode)
                + " action=" + event.getAction() + " repeat=" + event.getRepeatCount()
                + " flags=" + event.getFlags() + " source=" + event.getSource());
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(autoStartCountdown);
        sequenceAborted = true;
        dialogResults.offer("ABORT");
        abortMatrix = true;
        dismissActiveDialog();
        stopPlaybackInternal();
        if (instance == this) instance = null;
        super.onDestroy();
    }
}