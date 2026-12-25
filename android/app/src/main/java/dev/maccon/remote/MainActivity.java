package dev.maccon.remote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.DigitsKeyListener;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import dev.maccon.remote.RemoteIcon.Symbol;

public final class MainActivity extends Activity {
    private static final int WHITE = 0xffffffff;
    private static final int BLUE = 0xff2855ef;
    private int BACKGROUND, SURFACE, KEY, EDGE, TEXT, MUTED, ACCENT, TINT;
    private static final long EXIT_WINDOW_MS = 2000;
    private static final String SHUTDOWN = "shutdown";
    private static final String RESTART = "restart";
    private static final String SHORTCUT_SHUTDOWN = "dev.maccon.remote.action.SHUTDOWN";
    private static final String SHORTCUT_RESTART = "dev.maccon.remote.action.RESTART";
    private static final int INSTALL_SOURCE_REQUEST = 41;
    private static final int UPDATE_NOTIFICATION_REQUEST = 42;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Discovery.Device> nearby = new LinkedHashMap<>();
    private final List<View> buttons = new ArrayList<>();
    private StoredConfig store;
    private AppShortcuts shortcuts;
    private Intent pendingShortcut;
    private AppUpdate updater;
    private AppUpdate.Release updateRelease;
    private String updateDetails = "";
    private boolean waitingForInstallPermission;
    private TextView updateDescription;
    private LinearLayout checkUpdateButton, installUpdateButton;
    private ScrollView pageScroll;
    private SavedMacs saved = new SavedMacs();
    private Discovery finder;
    private ConnectivityManager.NetworkCallback networkCallback;
    private boolean settings;
    private boolean trackpad;
    private volatile long pointerVersion;
    private TrackpadView pad;
    private LinearLayout padKeys, retry;
    private ScrollView padStatus;
    private LinearLayout padHint;
    private TextView padMessage;
    private PointerSession pointer;
    private boolean started;
    private boolean busy;
    private boolean waiting;
    private String pendingAction;
    private LinearLayout waitBadge, padWait;
    private TextView waitText, padName;
    private View padSpinner, padCursor;
    private final Runnable revealWait = () -> {
        waiting = true;
        updateRemote();
    };
    private boolean probing;
    private boolean online;
    private long exitUntil;
    private long selectionVersion;
    private Toast exitToast;
    private LinearLayout selector;
    private View powerButton;
    private AlertDialog powerDialog;
    private TextView deviceLabel;
    private TextView connectionLabel;
    private View connectionDot;
    private TextView feedback;
    private LevelGauge volumeGauge;
    private LevelGauge brightnessGauge;
    private int volumeLevel = -1;
    private int brightnessLevel = -1;
    private boolean muted;
    private LinearLayout nearbyList;
    private String discoveryMessage = "";
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!started) return;
            probe();
            main.postDelayed(this, 6000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BACKGROUND = getColor(R.color.canvas);
        SURFACE = getColor(R.color.panel);
        KEY = getColor(R.color.key);
        EDGE = getColor(R.color.edge);
        TEXT = getColor(R.color.ink);
        MUTED = getColor(R.color.muted);
        ACCENT = getColor(R.color.accent);
        TINT = getColor(R.color.tint);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        store = new StoredConfig(this);
        shortcuts = new AppShortcuts(this);
        updater = new AppUpdate(this);
        finder = new Discovery(this);
        boolean unreadable = false;
        try {
            JSONObject config = store.read();
            saved = SavedMacs.load(config);
            if (config.has("mac") || config.has("tailToken") || config.has("tailClient") || config.has("tailName")) {
                store.save(saved.json());
            }
        } catch (Exception error) { unreadable = true; }
        settings = state != null && state.getBoolean("settings");
        waitingForInstallPermission = state != null && state.getBoolean("installPermission");
        if (state != null && state.getBoolean("trackpad")) showTrackpad();
        else showPage(settings);
        if (unreadable) show("저장된 연결을 읽지 못했습니다.");
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
        if (state == null) pendingShortcut = getIntent();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        pendingShortcut = intent;
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        getSystemService(NotificationManager.class).cancel(UpdateInstallReceiver.INSTALL_COMPLETE);
        Intent intent = pendingShortcut;
        pendingShortcut = null;
        if (intent == null) return;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            connectQr(intent.getDataString());
            return;
        }
        AppShortcuts.Action action = shortcuts.actionFrom(intent);
        if (action == null) openPowerShortcut(intent);
        else openShortcut(action);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("settings", settings);
        state.putBoolean("trackpad", trackpad);
        state.putBoolean("installPermission", waitingForInstallPermission);
    }

    @SuppressWarnings("deprecation")
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        IntentResult scan = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (scan != null) {
            if (scan.getContents() != null) connectQr(scan.getContents());
            return;
        }
        if (requestCode != INSTALL_SOURCE_REQUEST || !waitingForInstallPermission) return;
        waitingForInstallPermission = false;
        if (!getPackageManager().canRequestPackageInstalls()) {
            updateDetails = "업데이트를 설치하려면 맥컨의 앱 설치를 허용해 주세요.";
            renderUpdate();
        } else if (updateRelease != null) {
            installUpdate();
        } else {
            checkForUpdate(true);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != UPDATE_NOTIFICATION_REQUEST) return;
        if (updateRelease == null) checkForUpdate(true);
        else installUpdate();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        worker.execute(shortcuts::publishDefaults);
        if (trackpad) startPointer();
        scan();
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { runOnUiThread(() -> { if (started) probe(); }); }
            @Override public void onLost(Network network) { runOnUiThread(() -> { if (started) probe(); }); }
        };
        finder.connectivity.registerDefaultNetworkCallback(networkCallback);
        main.post(poll);
    }

    @Override protected void onPause() {
        if (pad != null) pad.cancelGesture();
        super.onPause();
    }

    @Override protected void onStop() {
        started = false;
        stopPointer();
        main.removeCallbacks(poll);
        finder.stop();
        nearby.clear();
        updateNearby();
        online = false;
        selectionVersion++;
        updateRemote();
        if (networkCallback != null) finder.connectivity.unregisterNetworkCallback(networkCallback);
        networkCallback = null;
        cancelExit();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (powerDialog != null) powerDialog.dismiss();
        main.removeCallbacks(revealWait);
        worker.shutdownNow();
        super.onDestroy();
    }

    // Android 13+ uses the OnBackInvokedCallback registered above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() {
        if (Build.VERSION.SDK_INT < 33) back();
        else super.onBackPressed();
    }

    private void back() {
        if (trackpad) {
            leaveTrackpad();
            return;
        }
        if (settings) {
            showPage(false);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < exitUntil) {
            cancelExit();
            finishAndRemoveTask();
            return;
        }
        exitUntil = now + EXIT_WINDOW_MS;
        exitToast = Toast.makeText(this, "한 번 더 누르면 앱이 종료됩니다.", Toast.LENGTH_SHORT);
        exitToast.show();
    }

    private void cancelExit() {
        exitUntil = 0;
        if (exitToast != null) exitToast.cancel();
        exitToast = null;
    }

    private void showPage(boolean showSettings) {
        settings = showSettings;
        cancelExit();
        selector = null;
        powerButton = null;
        connectionLabel = null;
        connectionDot = null;
        volumeGauge = null;
        brightnessGauge = null;
        deviceLabel = null;
        updateDescription = null;
        checkUpdateButton = installUpdateButton = null;
        if (feedback != null) feedback.removeCallbacks(hideFeedback);
        feedback = null;
        nearbyList = null;
        buttons.clear();

        FrameLayout root = new FrameLayout(this);
        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        root.addView(scroll);
        waitBadge = row();
        waitBadge.setVisibility(View.GONE);
        waitBadge.setPadding(dp(18), dp(12), dp(18), dp(12));
        waitBadge.setBackground(shape(TEXT, 24, 0));
        waitBadge.setElevation(dp(4));
        waitBadge.addView(spinner(BACKGROUND), square(18));
        waitText = text("", 14, BACKGROUND, true);
        waitText.setPadding(dp(10), 0, 0, 0);
        waitText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        waitBadge.addView(waitText);
        FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(waitBadge, badge);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        LinearLayout outer = column();
        outer.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        scroll.addView(outer);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            int left = 0, right = 0, top = 0, bottom = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = bars.left;
                right = bars.right;
                top = bars.top;
                bottom = bars.bottom;
            }
            root.setPadding(left, top, right, bottom);
            badge.bottomMargin = dp(18);
            outer.setPadding(dp(18), dp(14), dp(18), dp(18));
            return insets;
        });
        LinearLayout content = column();
        outer.addView(content, new LinearLayout.LayoutParams(-1, -2, 1));
        outer.addOnLayoutChangeListener((v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            int width = Math.min(dp(wide() && !settings ? 940 : 520), outer.getWidth() - outer.getPaddingLeft() - outer.getPaddingRight());
            if (width > 0 && content.getLayoutParams().width != width) {
                content.getLayoutParams().width = width;
                content.requestLayout();
            }
        });
        if (settings) settings(content);
        else remote(content);
        feedback = text("", 14, MUTED, false);
        feedback.setGravity(Gravity.CENTER);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        add(content, feedback, 13);
        setContentView(root);
        scroll.requestApplyInsets();
        updateRemote();
    }

    private boolean wide() {
        return getResources().getConfiguration().screenWidthDp >= 680;
    }

    private boolean spacious() {
        return getResources().getConfiguration().screenHeightDp >= (wide() ? 650 : 840);
    }

    private boolean stackControls() {
        android.content.res.Configuration config = getResources().getConfiguration();
        return !wide() && config.screenWidthDp < 240 + 96 * config.fontScale;
    }

    private void remote(LinearLayout content) {
        LinearLayout top = row();
        top.addView(new RemoteIcon(this, Symbol.SIGNAL, ACCENT), square(30));
        TextView title = text("MacCon", 25, TEXT, true);
        title.setLetterSpacing(-.045f);
        weighted(top, title, -2, 8, 1);
        top.addView(iconButton("트랙패드", Symbol.POINTER, this::showTrackpad), square(48));
        LinearLayout.LayoutParams gear = square(48);
        gear.leftMargin = dp(8);
        top.addView(iconButton("설정", Symbol.GEAR, () -> showPage(true)), gear);
        content.addView(top);

        if (saved.entries.isEmpty()) {
            welcome(content);
            return;
        }
        LinearLayout levels = stackControls() ? column() : row();
        volumeGauge = new LevelGauge("Mac 볼륨", Symbol.SOUND, "volume");
        brightnessGauge = new LevelGauge("밝기", Symbol.SUN, "brightness");
        if (stackControls()) {
            add(levels, volumeGauge, 0);
            add(levels, brightnessGauge, 12);
        } else {
            weighted(levels, volumeGauge, -1, 0, 1);
            weighted(levels, brightnessGauge, -1, 12, 1);
        }

        if (wide()) {
            LinearLayout panels = row();
            weighted(panels, devicePanel(), -1, 0, 1);
            weighted(panels, mediaPanel(), -1, 14, 1);
            add(content, panels, 16);
            add(content, levels, 14);
        } else {
            add(content, devicePanel(), 16);
            add(content, levels, 14);
            add(content, mediaPanel(), 14);
        }
    }

    private void showTrackpad() {
        if (busy) return;
        SavedMacs.Mac mac = saved.find(saved.active);
        cancelExit();
        trackpad = true;
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout page = column();
        page.setBackgroundColor(BACKGROUND);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout())
                    : android.graphics.Insets.NONE;
            page.setPadding(bars.left + dp(12), bars.top + dp(8), bars.right + dp(12), bars.bottom + dp(12));
            return insets;
        });
        LinearLayout header = row();
        header.addView(iconButton("리모컨으로 돌아가기", Symbol.BACK, this::leaveTrackpad), square(48));
        LinearLayout labels = column();
        labels.addView(text("트랙패드", 20, TEXT, true));
        padName = text(mac == null ? "연결된 Mac 없음" : mac.name, 13, MUTED, false);
        padName.setSingleLine();
        padName.setEllipsize(TextUtils.TruncateAt.END);
        FrameLayout subtitle = new FrameLayout(this);
        subtitle.addView(padName);
        padWait = row();
        padWait.addView(spinner(ACCENT), square(14));
        TextView pending = text("응답 대기 중", 13, ACCENT, true);
        pending.setSingleLine();
        pending.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        weighted(padWait, pending, -2, 6, 1);
        padWait.setVisibility(View.INVISIBLE);
        subtitle.addView(padWait);
        add(labels, subtitle, 2);
        weighted(header, labels, -2, 12, 1);
        header.addView(iconButton("트랙패드 사용법", Symbol.HELP, () -> present(new AlertDialog.Builder(this)
                .setTitle("트랙패드 사용법")
                .setMessage("한 손가락으로 밀어 포인터를 이동하세요.\n\n한 번 탭하면 클릭, 두 번 탭하면 더블 클릭합니다.\n\n길게 눌러 진동이 오면 손가락을 움직여 드래그하세요.\n\n두 손가락으로 밀면 스크롤하고, 두 손가락으로 탭하면 오른쪽 클릭합니다.")
                .setPositiveButton("확인", null).create())), square(48));
        page.addView(header);

        FrameLayout surface = new FrameLayout(this);
        pad = new TrackpadView(this, () -> padHint.setVisibility(View.GONE), (kind, x, y) -> {
            if (pointer != null) pointer.send(kind, x, y);
        });
        pad.setBackground(shape(SURFACE, 26, EDGE));
        surface.addView(pad);
        padHint = column();
        padHint.setGravity(Gravity.CENTER);
        padHint.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        RemoteIcon hintIcon = new RemoteIcon(this, Symbol.POINTER, ACCENT);
        hintIcon.setBackground(shape(TINT, 32, 0));
        hintIcon.setPadding(dp(15), dp(15), dp(15), dp(15));
        padHint.addView(hintIcon, square(60));
        TextView hint = text("한 손가락으로 이동 · 탭으로 클릭", 15, TEXT, true);
        hint.setGravity(Gravity.CENTER);
        add(padHint, hint, 16);
        TextView scrollHint = text("두 손가락으로 스크롤", 14, MUTED, false);
        scrollHint.setGravity(Gravity.CENTER);
        add(padHint, scrollHint, 6);
        surface.addView(padHint);
        LinearLayout padOverlay = column();
        padOverlay.setGravity(Gravity.CENTER);
        padOverlay.setPadding(dp(14), dp(8), dp(14), dp(8));
        RemoteIcon cursor = new RemoteIcon(this, Symbol.POINTER, ACCENT);
        cursor.setBackground(shape(TINT, 32, 0));
        cursor.setPadding(dp(13), dp(13), dp(13), dp(13));
        padCursor = cursor;
        padOverlay.addView(padCursor, square(60));
        padSpinner = spinner(ACCENT);
        padSpinner.setPadding(dp(10), dp(10), dp(10), dp(10));
        padOverlay.addView(padSpinner, square(60));
        padMessage = text("", 15, TEXT, true);
        padMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        padMessage.setGravity(Gravity.CENTER);
        padMessage.setLineSpacing(dp(4), 1);
        add(padOverlay, padMessage, 14);
        String retryLabel = mac == null ? "Mac 찾기" : "다시 연결";
        retry = actionRow(retryLabel);
        retry.setGravity(Gravity.CENTER);
        retry.setBackground(ripple(BLUE, 16, 0));
        retry.setMinimumHeight(dp(48));
        retry.addView(text(retryLabel, 15, WHITE, true));
        retry.setOnClickListener(v -> {
            if (mac == null) {
                leaveTrackpad();
                showPage(true);
            } else startPointer();
        });
        add(padOverlay, retry, 12);
        padStatus = new ScrollView(this);
        padStatus.setFillViewport(true);
        padStatus.addView(padOverlay);
        surface.addView(padStatus);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-1, 0, 1);
        space.topMargin = dp(12);
        page.addView(surface, space);

        padKeys = row();
        for (String action : new String[] {"left", "right"}) {
            boolean left = action.equals("left");
            String label = left ? "왼쪽 클릭" : "오른쪽 클릭";
            LinearLayout key = actionRow(label);
            key.setGravity(Gravity.CENTER);
            key.setMinimumHeight(dp(58));
            key.setBackground(ripple(left ? BLUE : SURFACE, 18, 0));
            key.addView(text(label, 16, left ? WHITE : TEXT, true));
            key.setOnClickListener(v -> {
                if (pointer == null) return;
                v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                pointer.send(action, 0, 0);
            });
            weighted(padKeys, key, -2, left ? 0 : 10, 1);
        }
        add(page, padKeys, 12);
        setContentView(page);
        page.requestApplyInsets();
        if (started) startPointer();
    }

    private void padState(String message, boolean error) {
        boolean ready = pointer != null;
        pad.setEnabled(ready);
        padSpinner.setVisibility(!ready && !error ? View.VISIBLE : View.GONE);
        padCursor.setVisibility(error ? View.VISIBLE : View.GONE);
        padStatus.setVisibility(ready ? View.GONE : View.VISIBLE);
        padHint.setVisibility(ready ? View.VISIBLE : View.GONE);
        padMessage.setText(message);
        retry.setVisibility(error ? View.VISIBLE : View.GONE);
        padKeys.setAlpha(ready ? 1 : .45f);
        for (int i = 0; i < padKeys.getChildCount(); i++) padKeys.getChildAt(i).setEnabled(ready);
    }

    private void startPointer() {
        SavedMacs.Mac mac = saved.find(saved.active);
        if (!started || !trackpad) return;
        if (mac == null) {
            padState("트랙패드를 사용하려면 Mac을 연결하세요.", true);
            return;
        }
        stopPointer();
        long generation = pointerVersion;
        padState("Mac에 연결 중…", false);
        List<RemoteApi.Endpoint> endpoints = candidates(mac);
        worker.execute(() -> {
            try {
                Connection connection = connect(mac, endpoints);
                if (generation != pointerVersion) return;
                RemoteApi.call(connection.endpoint, mac.credential.key, mac.credential.client,
                        "pointer/ready/0/0", connection.instance);
                main.post(() -> {
                    if (generation != pointerVersion) return;
                    pointer = new PointerSession(worker, connection.endpoint, mac.credential, connection.instance,
                            this::pointerFailed, this::showPointerWait);
                    padState("", false);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (generation == pointerVersion) pointerFailed(error);
                });
            }
        });
    }

    private void showPointerWait(boolean visible) {
        padName.setVisibility(visible ? View.INVISIBLE : View.VISIBLE);
        padWait.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }

    private void pointerFailed(Exception error) {
        stopPointer();
        padState(friendly(error), true);
    }

    private void stopPointer() {
        pointerVersion++;
        if (pointer != null) {
            pointer.close();
            pointer = null;
        }
        if (pad != null) pad.cancelGesture();
    }

    private void leaveTrackpad() {
        stopPointer();
        trackpad = false;
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        pad = null;
        padKeys = padHint = retry = null;
        padStatus = null;
        padMessage = padName = null;
        padWait = null;
        padSpinner = padCursor = null;
        online = false;
        showPage(false);
        probe();
    }

    private void welcome(LinearLayout content) {
        LinearLayout layout = wide() ? row() : column();
        layout.setGravity(Gravity.CENTER);
        View art = new SignalArt(this, true);
        LinearLayout intro = column();
        intro.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView title = text("Mac을 연결하세요", 28, TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setAccessibilityHeading(true);
        add(intro, title, 12);
        TextView copy = text("같은 Wi-Fi에서 Mac을 찾아 화면과 음량,\n미디어 재생을 제어하세요.", 16, MUTED, false);
        copy.setGravity(Gravity.CENTER);
        copy.setLineSpacing(dp(4), 1);
        add(intro, copy, 12);
        LinearLayout start = actionRow("Mac 찾기");
        start.setGravity(Gravity.CENTER);
        start.setMinimumHeight(dp(58));
        start.setBackground(ripple(BLUE, 18, 0));
        start.addView(text("Mac 찾기", 17, WHITE, true));
        start.setOnClickListener(v -> showPage(true));
        add(intro, start, 24);
        add(intro, qrButton(), 10);
        LinearLayout manual = actionRow("주소로 연결");
        manual.setGravity(Gravity.CENTER);
        manual.setMinimumHeight(dp(50));
        manual.setBackground(ripple(BACKGROUND, 16, 0));
        manual.addView(text("주소로 연결", 15, ACCENT, true));
        manual.setOnClickListener(v -> manual());
        add(intro, manual, 6);
        if (wide()) {
            weighted(layout, art, dp(300), 0, 1);
            weighted(layout, intro, -2, 20, 1);
        } else {
            int height = Math.min(320, getResources().getConfiguration().screenHeightDp / 3);
            layout.addView(art, new LinearLayout.LayoutParams(-1, dp(height)));
            add(layout, intro, 0);
        }
        content.addView(layout, new LinearLayout.LayoutParams(-1, -2, 1));
    }

    private View devicePanel() {
        FrameLayout card = new FrameLayout(this);
        card.setBackground(shape(0xff122570, 26, 0));
        card.setClipToOutline(true);
        card.addView(new SignalArt(this, false));
        LinearLayout body = column();
        body.setPadding(dp(16), dp(14), dp(16), dp(16));
        selector = actionRow("Mac 선택");
        selector.setPadding(dp(4), dp(6), dp(4), dp(6));
        selector.setBackground(ripple(0x01000000, 14, 0));
        LinearLayout labels = column();
        LinearLayout status = row();
        connectionDot = new View(this);
        status.addView(connectionDot, square(8));
        connectionLabel = text("", 13, WHITE, true);
        connectionLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        weighted(status, connectionLabel, -2, 7, 1);
        labels.addView(status);
        deviceLabel = text("", 24, WHITE, true);
        deviceLabel.setSingleLine();
        deviceLabel.setEllipsize(TextUtils.TruncateAt.END);
        add(labels, deviceLabel, 4);
        weighted(selector, labels, -2, 0, 1);
        LinearLayout powerControl = actionRow("Mac 전원");
        powerControl.setGravity(Gravity.CENTER);
        powerControl.setBackground(ripple(0x44101b48, 24, 0x55ffffff));
        powerControl.addView(new RemoteIcon(this, Symbol.POWER, WHITE), square(23));
        powerControl.setOnClickListener(v -> showPowerMenu());
        LinearLayout.LayoutParams powerSize = square(48);
        powerSize.rightMargin = dp(8);
        selector.addView(powerControl, powerSize);
        powerButton = powerControl;
        RemoteIcon arrow = new RemoteIcon(this, Symbol.DOWN, WHITE);
        arrow.setBackground(shape(0x44101b48, 30, 0x55ffffff));
        arrow.setPadding(dp(7), dp(7), dp(7), dp(7));
        selector.addView(arrow, square(36));
        selector.setOnClickListener(this::dropdown);
        body.addView(selector);
        LinearLayout power = stackControls() ? column() : row();
        View off = command(Symbol.SCREEN_OFF, "화면 끄기", "sleep", 0x7010205d, WHITE, true);
        View on = command(Symbol.SCREEN_ON, "화면 켜기", "wake", WHITE, 0xff1335aa, true);
        if (stackControls()) {
            add(power, off, 0);
            add(power, on, 10);
        } else {
            weighted(power, off, -2, 0, 1);
            weighted(power, on, -2, 10, 1);
        }
        View spacer = new View(this);
        body.addView(spacer, new LinearLayout.LayoutParams(-1, dp(spacious() ? 54 : 22), 1));
        body.addView(power);
        card.addView(body, new FrameLayout.LayoutParams(-1, wide() ? -1 : -2));
        return card;
    }

    private LinearLayout mediaPanel() {
        LinearLayout media = column();
        media.setPadding(dp(16), dp(14), dp(16), dp(12));
        media.setBackground(shape(SURFACE, 24, 0));
        LinearLayout heading = row();
        heading.addView(new RemoteIcon(this, Symbol.SIGNAL, ACCENT), square(20));
        weighted(heading, section("미디어"), -2, 8, 1);
        media.addView(heading);
        LinearLayout playback = row();
        playback.setGravity(Gravity.CENTER);
        weighted(playback, key(Symbol.PREVIOUS, "이전 곡", "previous", SURFACE), dp(60), 0, 1);
        playback.addView(command(Symbol.PLAY_PAUSE, "재생 또는 일시정지", "play-pause", BLUE, WHITE, false), square(64));
        weighted(playback, key(Symbol.NEXT, "다음 곡", "next", SURFACE), dp(60), 0, 1);
        media.addView(playback, new LinearLayout.LayoutParams(-1, dp(spacious() ? 116 : 88), 1));
        View line = new View(this);
        line.setBackgroundColor(EDGE);
        media.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
        LinearLayout volume = row();
        weighted(volume, text("미디어 볼륨", 15, TEXT, true), -2, 0, 1);
        volume.addView(key(Symbol.MINUS, "미디어 볼륨 낮추기", "media-volume-down", KEY), square(48));
        LinearLayout.LayoutParams space = square(48);
        space.leftMargin = dp(8);
        volume.addView(key(Symbol.PLUS, "미디어 볼륨 높이기", "media-volume-up", KEY), space);
        add(media, volume, 12);
        return media;
    }

    private final class LevelGauge extends LinearLayout {
        private final String label;
        private final TextView reading;
        private final ClipDrawable fill;
        private final LinearLayout mute;

        LevelGauge(String label, Symbol icon, String action) {
            super(MainActivity.this);
            this.label = label;
            setOrientation(VERTICAL);
            setBackground(shape(SURFACE, 24, 0));
            int pad = dp(14);
            setPadding(pad, dp(8), pad, pad);
            LinearLayout heading = row();
            heading.setMinimumHeight(dp(48));
            heading.addView(new RemoteIcon(MainActivity.this, icon, ACCENT), square(21));
            weighted(heading, text(label, 14, TEXT, true), -2, 6, 1);
            addView(heading);
            reading = text("", spacious() ? 38 : 32, TEXT, true);
            reading.setLetterSpacing(-.04f);
            reading.setGravity(Gravity.BOTTOM);
            addView(reading, new LinearLayout.LayoutParams(-1, -2, 1));
            View track = new View(MainActivity.this);
            fill = new ClipDrawable(shape(ACCENT, 4, 0), Gravity.START, ClipDrawable.HORIZONTAL);
            track.setBackground(new LayerDrawable(new Drawable[] {shape(EDGE, 4, 0), fill}));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(7));
            params.topMargin = dp(10);
            addView(track, params);

            LinearLayout keys = row();
            weighted(keys, key(Symbol.MINUS, label + " 낮추기", action + "-down", KEY), dp(spacious() ? 60 : 50), 0, 1);
            weighted(keys, key(Symbol.PLUS, label + " 높이기", action + "-up", KEY), dp(spacious() ? 60 : 50), 7, 1);
            add(this, keys, spacious() ? 26 : 18);
            mute = icon == Symbol.SOUND ? key(Symbol.MUTE, "음소거", "mute", KEY) : null;
            if (mute != null) {
                LinearLayout.LayoutParams slot = square(48);
                heading.setClipChildren(false);
                slot.rightMargin = -dp(6);
                heading.addView(mute, slot);
            }
        }

        void update(int level, boolean muted) {
            boolean available = level >= 0 && level <= 100;
            String value = available ? level + "%" : "—";
            reading.setText(value);
            fill.setLevel(available ? level * 100 : 0);
            fill.setAlpha(muted ? 100 : 255);
            reading.setContentDescription(label + " " + (available ? value : "값을 확인할 수 없음") + (muted ? ", 음소거됨" : ""));
            if (mute != null) {
                mute.setContentDescription(muted ? "음소거 해제" : "음소거");
                mute.setBackground(new android.graphics.drawable.InsetDrawable(
                        ripple(muted ? BLUE : SURFACE, 24, 0), dp(6)));
                ((CommandIcon) mute.getChildAt(0)).setColor(muted ? WHITE : MUTED);
            }
        }
    }

    private LinearLayout key(Symbol symbol, String title, String action, int color) {
        return command(symbol, title, action, color, TEXT, false);
    }

    private ProgressBar spinner(int color) {
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        progress.setIndeterminateTintList(ColorStateList.valueOf(color));
        progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return progress;
    }

    private final class CommandIcon extends FrameLayout {
        final RemoteIcon icon;
        final String action;
        ProgressBar progress;
        int tint;

        CommandIcon(Symbol symbol, String action, int ink) {
            super(MainActivity.this);
            this.action = action;
            this.tint = ink;
            icon = new RemoteIcon(MainActivity.this, symbol, ink);
            addView(icon);
        }

        void setColor(int color) {
            tint = color;
            icon.setColor(color);
            if (progress != null) progress.setIndeterminateTintList(ColorStateList.valueOf(color));
        }

        void setWaiting(boolean active) {
            if (active && progress == null) {
                progress = spinner(tint);
                addView(progress);
            }
            icon.setVisibility(active ? INVISIBLE : VISIBLE);
            if (progress != null) progress.setVisibility(active ? VISIBLE : GONE);
        }
    }

    private LinearLayout command(Symbol symbol, String title, String action, int color, int ink, boolean labeled) {
        LinearLayout button = actionRow(title);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(52));
        button.setBackground(ripple(color, action.equals("play-pause") ? 40 : 16, 0));
        int size = labeled ? 21 : symbol == Symbol.PLAY_PAUSE ? 30 : 24;
        button.addView(new CommandIcon(symbol, action, ink), square(size));
        if (labeled) {
            TextView label = text(title, 14, ink, true);
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
            space.leftMargin = dp(6);
            button.addView(label, space);
        }
        button.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            send(action);
        });
        buttons.add(button);
        return button;
    }

    private void updateRemote() {
        renderUpdate();
        boolean commandWaiting = waiting && pendingAction != null && deviceLabel != null;
        if (waitBadge != null) {
            boolean updatePending = "check-update".equals(pendingAction) || "install-update".equals(pendingAction);
            boolean showBadge = waiting && !commandWaiting && !updatePending;
            waitBadge.setVisibility(showBadge ? View.VISIBLE : View.GONE);
            if (showBadge) waitText.setText(pendingAction == null ? "Mac 연결 확인 중" : "Mac 응답 대기 중");
        }
        if (deviceLabel == null) return;
        SavedMacs.Mac mac = saved.find(saved.active);
        deviceLabel.setText(mac == null ? "Mac 선택" : mac.name);
        connectionLabel.setText(commandWaiting ? "응답 대기 중" : mac == null ? "연결된 Mac 없음" : online ? "연결됨" : probing ? "연결 확인 중" : "연결되지 않음");
        selector.setContentDescription(deviceLabel.getText() + ", " + connectionLabel.getText() + ", Mac 선택");
        connectionDot.setBackground(shape(online && !commandWaiting ? 0xff63f4c2 : 0xffffce77, 4, 0));
        powerButton.setEnabled(mac != null && online && !busy);
        powerButton.setAlpha(online ? 1f : .45f);
        volumeGauge.update(online ? volumeLevel : -1, online && muted);
        brightnessGauge.update(online ? brightnessLevel : -1, false);
        for (View button : buttons) {
            button.setEnabled(mac != null && online && !busy);
            CommandIcon icon = (CommandIcon) ((LinearLayout) button).getChildAt(0);
            boolean active = commandWaiting && icon.action.equals(pendingAction);
            icon.setWaiting(active);
            button.setAlpha(!online ? .45f : commandWaiting && !active ? .62f : 1f);
            if (Build.VERSION.SDK_INT >= 30) button.setStateDescription(active ? "응답 대기 중" : null);
        }
    }

    private void dropdown(View anchor) {
        cancelExit();
        PopupMenu popup = new PopupMenu(this, anchor);
        for (int i = 0; i < saved.entries.size(); i++) {
            SavedMacs.Mac mac = saved.entries.get(i);
            popup.getMenu().add(1, i, i, mac.name).setCheckable(true).setChecked(mac.id.equals(saved.active));
        }
        popup.getMenu().setGroupCheckable(1, true, true);
        popup.setOnMenuItemClickListener(item -> {
            choose(saved.entries.get(item.getItemId()), false);
            return true;
        });
        popup.show();
    }

    private void showPowerMenu() {
        SavedMacs.Mac mac = saved.find(saved.active);
        if (mac == null || !online || busy) return;
        cancelExit();
        presentPower(new AlertDialog.Builder(this)
                .setTitle(mac.name + " 전원")
                .setItems(new CharSequence[]{getText(R.string.mac_shutdown), getText(R.string.mac_restart)},
                        (dialog, choice) -> confirmPower(mac, choice == 0 ? SHUTDOWN : RESTART))
                .setNegativeButton("취소", null));
    }

    private void openPowerShortcut(Intent intent) {
        String action = intent.getAction();
        if (!SHORTCUT_SHUTDOWN.equals(action) && !SHORTCUT_RESTART.equals(action)) return;
        if (trackpad) leaveTrackpad();
        if (settings) showPage(false);
        SavedMacs.Mac mac = saved.find(saved.active);
        if (mac == null || busy) {
            show(mac == null ? "먼저 제어할 Mac을 연결해 주세요." : "처리 중인 명령이 끝난 뒤 다시 시도해 주세요.");
            return;
        }
        confirmPower(mac, SHORTCUT_SHUTDOWN.equals(action) ? SHUTDOWN : RESTART);
    }

    private void openShortcut(AppShortcuts.Action action) {
        if (powerDialog != null) powerDialog.dismiss();
        if (busy) {
            show("처리 중인 명령이 끝난 뒤 다시 시도해 주세요.");
            return;
        }
        if (action == AppShortcuts.Action.TRACKPAD) {
            if (settings) showPage(false);
            if (!trackpad) showTrackpad();
            return;
        }
        if (trackpad) leaveTrackpad();
        switch (action) {
            case SCAN_QR -> scanQr();
            case MAC_SETTINGS -> showPage(true);
            case MANUAL_CONNECTION -> {
                showPage(true);
                manual();
            }
            case CHECK_UPDATE -> {
                showPage(true);
                ScrollView scroll = pageScroll;
                scroll.post(() -> {
                    if (scroll == pageScroll) scroll.fullScroll(View.FOCUS_DOWN);
                });
                checkForUpdate(false);
            }
            default -> {
                if (settings) showPage(false);
                SavedMacs.Mac mac = saved.find(saved.active);
                if (mac == null) show("먼저 제어할 Mac을 연결해 주세요.");
                else send(mac, action.command);
            }
        }
    }

    private void confirmPower(SavedMacs.Mac mac, String action) {
        boolean restart = RESTART.equals(action);
        presentPower(new AlertDialog.Builder(this)
                .setTitle(restart ? R.string.mac_restart : R.string.mac_shutdown)
                .setMessage(mac.name + (restart ? "을(를) 재시동할까요?" : "을(를) 종료할까요?")
                        + "\nMac에서 작업 중인 파일을 먼저 저장해 주세요.")
                .setPositiveButton(restart ? "재시동" : "종료", (dialog, which) -> {
                    if (mac.id.equals(saved.active)) send(mac, action);
                })
                .setNegativeButton("취소", null));
    }

    private void presentPower(AlertDialog.Builder builder) {
        if (powerDialog != null) powerDialog.dismiss();
        AlertDialog dialog = builder.create();
        powerDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (powerDialog == dialog) powerDialog = null;
        });
        present(dialog);
    }

    private void settings(LinearLayout content) {
        LinearLayout heading = row();
        heading.addView(iconButton("리모컨으로 돌아가기", Symbol.BACK, () -> showPage(false)), square(48));
        weighted(heading, text("설정", 25, TEXT, true), -2, 14, 1);
        content.addView(heading);

        LinearLayout shortcutButton = actionRow("앱 바로가기");
        shortcutButton.setMinimumHeight(dp(54));
        shortcutButton.setPadding(dp(16), 0, dp(16), 0);
        shortcutButton.setBackground(ripple(SURFACE, 18, 0));
        weighted(shortcutButton, text("앱 바로가기", 16, TEXT, true), -2, 0, 1);
        shortcutButton.addView(new RemoteIcon(this, Symbol.ADD, ACCENT), square(22));
        shortcutButton.setOnClickListener(v -> shortcutSettings());
        add(content, shortcutButton, 16);

        if (!saved.entries.isEmpty()) {
            add(content, section("저장된 Mac"), 26);
            for (SavedMacs.Mac mac : saved.entries) {
                String subtitle = mac.id.equals(saved.active) ? "선택됨" : mac.endpoints.isEmpty() ? "" : mac.endpoints.get(0).label();
                add(content, deviceRow(mac.name, subtitle, () -> choose(mac, true), () -> confirmRemove(mac)), 10);
            }
        }

        LinearLayout scanHeader = row();
        weighted(scanHeader, section("동일 네트워크"), -2, 0, 1);
        scanHeader.addView(iconButton("다시 검색", Symbol.REFRESH, this::refresh), square(48));
        add(content, scanHeader, 22);
        nearbyList = column();
        add(content, nearbyList, 4);
        updateNearby();

        LinearLayout manual = actionRow("주소로 연결");
        manual.setMinimumHeight(dp(56));
        manual.setGravity(Gravity.CENTER);
        manual.setBackground(ripple(TINT, 18, 0));
        manual.addView(new RemoteIcon(this, Symbol.ADD, ACCENT), square(22));
        TextView label = text("주소로 연결", 16, ACCENT, true);
        label.setPadding(dp(6), 0, 0, 0);
        manual.addView(label);
        manual.setOnClickListener(v -> manual());
        add(content, qrButton(), 12);
        add(content, manual, 10);

        add(content, section("새 Mac 연결 방법"), 32);
        LinearLayout help = column();
        help.setBackground(shape(SURFACE, 20, 0));
        help.setPadding(dp(16), dp(4), dp(16), dp(18));
        String[] steps = {"Mac에서 맥컨 제어 프로그램을 실행하세요.", "같은 Wi-Fi에 연결한 뒤 목록에서 Mac을 선택하세요.",
                "맥컨에 표시된 6자리 코드를 입력하세요."};
        for (int i = 0; i < steps.length; i++) {
            LinearLayout step = row();
            TextView number = text(String.valueOf(i + 1), 13, ACCENT, true);
            number.setGravity(Gravity.CENTER);
            number.setBackground(shape(TINT, 16, 0));
            step.addView(number, square(28));
            TextView description = text(steps[i], 15, TEXT, false);
            description.setLineSpacing(dp(3), 1);
            weighted(step, description, -2, 12, 1);
            add(help, step, 14);
        }
        add(content, help, 12);
        add(content, updatePanel(), 28);
    }

    private View updatePanel() {
        LinearLayout panel = column();
        panel.setBackground(shape(SURFACE, 20, 0));
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        panel.addView(section("앱 버전"));
        add(panel, text("현재 버전 " + updater.versionName(), 16, TEXT, true), 8);
        updateDescription = text("", 14, MUTED, false);
        updateDescription.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(panel, updateDescription, 6);
        checkUpdateButton = updateButton("업데이트 확인", () -> checkForUpdate(false));
        installUpdateButton = updateButton("업데이트", this::installUpdate);
        add(panel, checkUpdateButton, 10);
        add(panel, installUpdateButton, 8);
        renderUpdate();
        return panel;
    }

    private LinearLayout updateButton(String label, Runnable action) {
        LinearLayout button = actionRow(label);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(48));
        button.setBackground(ripple(TINT, 16, 0));
        button.addView(text(label, 15, ACCENT, true));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void renderUpdate() {
        if (updateDescription == null) return;
        String details = "check-update".equals(pendingAction) ? "GitHub 릴리스를 확인 중입니다."
                : "install-update".equals(pendingAction) ? "업데이트를 다운로드하고 확인하는 중입니다."
                : updateDetails;
        updateDescription.setText(details);
        updateDescription.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);
        checkUpdateButton.setEnabled(!busy);
        installUpdateButton.setEnabled(!busy);
        installUpdateButton.setVisibility(updateRelease == null ? View.GONE : View.VISIBLE);
    }

    private void checkForUpdate(boolean installAfterCheck) {
        if (busy) return;
        updateRelease = null;
        updateDetails = "";
        run("check-update", () -> githubRequest(updater::check), release -> {
            updateRelease = release;
            updateDetails = release == null ? "현재 최신 버전입니다." : "설치 가능 버전 " + release.versionName();
            renderUpdate();
            if (release != null && installAfterCheck) installUpdate();
        });
    }

    @SuppressWarnings("deprecation")
    private void installUpdate() {
        AppUpdate.Release release = updateRelease;
        if (release == null || busy) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            updateDetails = "Android 설정에서 이 출처의 앱 설치를 허용해 주세요.";
            renderUpdate();
            try {
                waitingForInstallPermission = true;
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", getPackageName(), null)), INSTALL_SOURCE_REQUEST);
            } catch (android.content.ActivityNotFoundException error) {
                waitingForInstallPermission = false;
                show("Android 설정에서 맥컨의 앱 설치를 허용해 주세요.");
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("askedUpdateNotifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedUpdateNotifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, UPDATE_NOTIFICATION_REQUEST);
            return;
        }
        run("install-update", () -> githubRequest(() -> {
            updater.install(release);
            return null;
        }), ignored -> {
            updateDetails = "Android에 업데이트 설치를 요청했습니다.";
            renderUpdate();
        });
    }

    private <T> T githubRequest(Callable<T> request) throws Exception {
        try {
            return request.call();
        } catch (java.net.UnknownHostException | java.net.SocketTimeoutException | java.net.ConnectException error) {
            throw new IOException("GitHub에 연결할 수 없습니다. 인터넷 연결을 확인해 주세요.", error);
        }
    }

    private void shortcutSettings() {
        present(new AlertDialog.Builder(this)
                .setTitle("앱 바로가기")
                .setItems(new CharSequence[]{"루틴 및 앱 메뉴에 표시", "홈 화면에 추가"}, (dialog, choice) -> {
                    if (choice == 0) run(null, shortcuts::selection, this::choosePublishedShortcuts);
                    else choosePinnedShortcut();
                })
                .setNegativeButton("닫기", null).create());
    }

    private void choosePublishedShortcuts(AppShortcuts.Selection selection) {
        if (!started || !settings || trackpad) return;
        AppShortcuts.Action[] actions = AppShortcuts.Action.values();
        CharSequence[] labels = new CharSequence[actions.length];
        boolean[] checked = new boolean[actions.length];
        for (int i = 0; i < actions.length; i++) {
            labels[i] = actions[i].label;
            checked[i] = selection.actions().contains(actions[i]);
        }
        present(new AlertDialog.Builder(this)
                .setTitle("추가 동작 최대 " + selection.limit() + "개")
                .setMultiChoiceItems(labels, checked, (dialog, which, selected) -> {
                    int count = 0;
                    for (boolean include : checked) if (include) count++;
                    if (selected && count > selection.limit()) {
                        checked[which] = false;
                        ((AlertDialog) dialog).getListView().setItemChecked(which, false);
                        Toast.makeText(this, "다른 동작의 선택을 먼저 해제해 주세요.", Toast.LENGTH_SHORT).show();
                    }
                })
                .setPositiveButton("저장", (dialog, which) -> {
                    List<AppShortcuts.Action> selected = new ArrayList<>();
                    for (int i = 0; i < actions.length; i++) {
                        if (checked[i]) selected.add(actions[i]);
                    }
                    run(null, () -> {
                        shortcuts.publish(selected);
                        return null;
                    }, ignored -> show("앱 바로가기를 저장했습니다."));
                })
                .setNegativeButton("취소", null).create());
    }

    private void choosePinnedShortcut() {
        AppShortcuts.Action[] actions = AppShortcuts.Action.values();
        CharSequence[] labels = new CharSequence[actions.length + 2];
        labels[0] = getText(R.string.mac_shutdown);
        labels[1] = getText(R.string.mac_restart);
        for (int i = 0; i < actions.length; i++) labels[i + 2] = actions[i].label;
        present(new AlertDialog.Builder(this)
                .setTitle("홈 화면에 추가")
                .setItems(labels, (dialog, which) -> run(null, () -> {
                    if (which < 2) shortcuts.pinPower(which == 1);
                    else shortcuts.pin(actions[which - 2]);
                    return null;
                }, ignored -> {}))
                .setNegativeButton("취소", null).create());
    }

    private LinearLayout deviceRow(String name, String detail, Runnable select, Runnable remove) {
        LinearLayout row = row();
        row.setPadding(dp(12), dp(10), dp(10), dp(10));
        row.setBackground(shape(SURFACE, 20, 0));
        LinearLayout entry = actionRow(name + (detail.isEmpty() ? "" : ", " + detail));
        entry.setMinimumHeight(dp(51));
        entry.setPadding(dp(2), 0, dp(6), 0);
        entry.addView(new RemoteIcon(this, Symbol.MAC, ACCENT), square(26));
        LinearLayout labels = column();
        labels.addView(text(name, 15, TEXT, true));
        if (!detail.isEmpty()) add(labels, text(detail, 13, MUTED, false), 4);
        LinearLayout.LayoutParams label = new LinearLayout.LayoutParams(0, -2, 1);
        label.leftMargin = dp(10);
        entry.addView(labels, label);
        entry.setBackground(ripple(SURFACE, 10, 0));
        entry.setOnClickListener(v -> select.run());
        row.addView(entry, new LinearLayout.LayoutParams(0, -2, 1));
        if (remove == null) entry.addView(new RemoteIcon(this, Symbol.ADD, ACCENT), square(22));
        else row.addView(iconButton(name + " 삭제", Symbol.REMOVE, remove), square(48));
        return row;
    }

    private void updateNearby() {
        if (nearbyList == null) return;
        nearbyList.removeAllViews();
        if (nearby.isEmpty()) {
            TextView empty = text(discoveryMessage.isEmpty() ? "아직 발견된 Mac이 없습니다." : discoveryMessage, 15, MUTED, false);
            empty.setBackground(shape(SURFACE, 20, 0));
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(28), dp(16), dp(28));
            add(nearbyList, empty, 6);
        }
        for (Discovery.Device device : nearby.values()) {
            add(nearbyList, deviceRow(device.name, device.endpoint.label(), () -> select(device), null), 6);
        }
    }

    private void scan() {
        finder.start(device -> {
            nearby.put(device.id.isEmpty() ? device.endpoint.label() : device.id, device);
            updateNearby();
            if (!online && device.id.equals(saved.active)) probe();
        }, message -> {
            discoveryMessage = message;
            updateNearby();
        });
    }

    private void refresh() {
        nearby.clear();
        discoveryMessage = "";
        show("주변 Mac을 다시 검색합니다.");
        finder.stop();
        scan();
        updateNearby();
    }

    private void choose(SavedMacs.Mac mac, boolean returnToRemote) {
        if (busy) return;
        String old = saved.active;
        saved.active = mac.id;
        try {
            store.save(saved.json());
        } catch (Exception error) {
            saved.active = old;
            show("Mac 선택을 저장하지 못했습니다.");
            return;
        }
        selectionVersion++;
        online = false;
        if (returnToRemote) showPage(false);
        updateRemote();
        probe();
    }

    private View qrButton() {
        LinearLayout button = actionRow("QR로 Mac 연결");
        button.setMinimumHeight(dp(52));
        button.setGravity(Gravity.CENTER);
        button.setBackground(ripple(TINT, 18, 0));
        button.addView(text("QR로 Mac 연결", 16, ACCENT, true));
        button.setOnClickListener(v -> scanQr());
        return button;
    }

    @SuppressWarnings("deprecation")
    private void scanQr() {
        if (busy) return;
        new IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt("Mac에 표시된 QR 코드를 비춰 주세요.")
                .setBeepEnabled(false).setOrientationLocked(false).initiateScan();
    }

    private void connectQr(String link) {
        if (busy) {
            show("처리 중인 명령이 끝난 뒤 다시 스캔해 주세요.");
            return;
        }
        // Accept only the local IPv4 endpoint, Mac identity and single-use PIN.
        String[] fields = link == null ? new String[0] : link.split("/", -1);
        if (fields.length != 6 || !link.startsWith("maccon://pair/")
                || !fields[3].matches("[0-9.]{7,15}") || !InetAddresses.isNumericAddress(fields[3])
                || !InetAddresses.parseNumericAddress(fields[3]).isSiteLocalAddress()
                || !fields[4].matches("[0-9a-f]{32}") || !fields[5].matches("[0-9]{6}")) {
            show("맥컨에서 발급한 QR 코드를 확인해 주세요.");
            return;
        }
        if (powerDialog != null) powerDialog.dismiss();
        if (trackpad) leaveTrackpad();
        RemoteApi.Endpoint endpoint = new RemoteApi.Endpoint(fields[3], RemoteApi.PORT, RemoteApi.LAN);
        pair(new Discovery.Device(fields[4], "Mac", endpoint), fields[5], saved.find(fields[4]));
    }

    private void select(Discovery.Device device) {
        if (busy) return;
        SavedMacs.Mac mac = saved.find(device.id);
        if (mac == null) mac = saved.find(device.endpoint);
        if (mac != null) {
            pair(device, "", mac);
            return;
        }
        EditText code = field("6자리 숫자", "");
        code.setGravity(Gravity.CENTER);
        code.setLetterSpacing(.24f);
        code.setTextSize(21);
        code.setKeyListener(DigitsKeyListener.getInstance("0123456789"));
        code.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(device.name)
                .setMessage("Mac에 표시된 연결 코드를 입력하세요.")
                .setView(dialogBody(code)).setNegativeButton("취소", null).setPositiveButton("연결", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String pin = code.getText().toString();
            if (!pin.matches("[0-9]{6}")) {
                code.setError("숫자 6자리를 입력해 주세요.");
                return;
            }
            dialog.dismiss();
            pair(device, pin, null);
        }));
        present(dialog);
    }

    private void pair(Discovery.Device device, String pin, SavedMacs.Mac previous) {
        run(null, () -> {
            PairingClient.Credential credential = previous == null
                    ? PairingClient.pair(device.endpoint, pin) : previous.credential;
            JSONObject state = RemoteApi.call(device.endpoint, credential.key, credential.client, "status", "");
            String id = state.getString("id");
            String expected = previous == null ? device.id : previous.id;
            if (!id.matches("[0-9a-f]{32}") || !"macOS".equals(state.optString("os"))
                    || state.optInt("version") != 1 || (!expected.isEmpty() && !id.equals(expected))) {
                throw new IOException("선택한 Mac의 연결 정보를 확인할 수 없습니다.");
            }
            return new SavedMacs.Mac(id, state.getString("name"), credential, Collections.singletonList(device.endpoint));
        }, mac -> {
            try {
                SavedMacs updated = SavedMacs.load(saved.json());
                updated.remember(mac, device.endpoint);
                store.save(updated.json());
                saved = updated;
                selectionVersion++;
                volumeLevel = -1;
                brightnessLevel = -1;
                muted = false;
                online = true;
                showPage(false);
                show("Mac 연결을 저장했습니다.");
                probe();
            } catch (Exception error) { show("연결 정보를 저장하지 못했습니다."); }
        });
    }

    private void confirmRemove(SavedMacs.Mac mac) {
        if (busy) return;
        present(new AlertDialog.Builder(this).setTitle("저장된 Mac 삭제").setMessage(mac.name + " 연결을 삭제하면 다시 연결할 때 코드가 필요합니다.")
                .setNegativeButton("취소", null).setPositiveButton("삭제", (dialog, which) -> {
                    try {
                        SavedMacs copy = SavedMacs.load(saved.json());
                        copy.remove(copy.find(mac.id));
                        store.save(copy.json());
                        boolean changed = !copy.active.equals(saved.active);
                        saved = copy;
                        if (changed) { online = false; selectionVersion++; probe(); }
                        showPage(true);
                    } catch (Exception error) { show("저장된 Mac을 삭제하지 못했습니다."); }
                }).create());
    }

    private void manual() {
        if (busy) return;
        EditText host = field("Mac IP 주소 또는 호스트 이름", "");
        EditText port = field("포트", Integer.toString(RemoteApi.PORT));
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("주소로 연결")
                .setView(dialogBody(host, port)).setNegativeButton("취소", null).setPositiveButton("다음", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                RemoteApi.Endpoint endpoint = new RemoteApi.Endpoint(host.getText().toString(),
                        Integer.parseInt(port.getText().toString()), RemoteApi.MANUAL);
                dialog.dismiss();
                select(new Discovery.Device("", endpoint.host, endpoint));
            } catch (IllegalArgumentException error) {
                host.setError("올바른 주소와 포트를 입력해 주세요.");
            }
        }));
        present(dialog);
    }

    private List<RemoteApi.Endpoint> candidates(SavedMacs.Mac mac) {
        Map<String, RemoteApi.Endpoint> ordered = new LinkedHashMap<>();
        Discovery.Device live = nearby.get(mac.id);
        if (live != null) ordered.put(live.endpoint.label(), live.endpoint);
        for (RemoteApi.Endpoint endpoint : mac.endpoints) ordered.putIfAbsent(endpoint.label(), endpoint);
        return new ArrayList<>(ordered.values());
    }

    private static final class Connection {
        final RemoteApi.Endpoint endpoint;
        final String instance;
        final JSONObject status;

        Connection(RemoteApi.Endpoint endpoint, String instance, JSONObject status) {
            this.endpoint = endpoint;
            this.instance = instance;
            this.status = status;
        }
    }

    private Connection connect(SavedMacs.Mac mac, List<RemoteApi.Endpoint> endpoints) throws Exception {
        Exception last = new IOException("연결 가능한 Mac 주소가 없습니다.");
        for (RemoteApi.Endpoint endpoint : endpoints) {
            try {
                JSONObject status = RemoteApi.call(endpoint, mac.credential.key, mac.credential.client, "status", "");
                String instance = status.getString("instance");
                if (!mac.id.equals(status.optString("id")) || !instance.matches("[0-9a-f]{32}")) {
                    throw new IOException("저장된 Mac과 다른 기기입니다.");
                }
                return new Connection(endpoint, instance, status);
            } catch (Exception error) {
                last = error;
            }
        }
        throw last;
    }

    private void probe() {
        SavedMacs.Mac mac = saved.find(saved.active);
        if (trackpad || !started || mac == null || busy || probing) return;
        probing = true;
        updateRemote();
        long version = selectionVersion;
        List<RemoteApi.Endpoint> endpoints = candidates(mac);
        worker.submit(() -> {
            JSONObject state;
            try { state = connect(mac, endpoints).status; }
            catch (Exception error) { state = null; }
            JSONObject result = state;
            runOnUiThread(() -> {
                probing = false;
                if (isDestroyed() || !started) return;
                if (version == selectionVersion) {
                    online = result != null;
                    volumeLevel = online ? result.optInt("volume", -1) : -1;
                    brightnessLevel = online ? result.optInt("brightness", -1) : -1;
                    muted = online && result.optBoolean("muted");
                    updateRemote();
                } else probe();
            });
        });
    }

    private void send(String action) {
        SavedMacs.Mac mac = saved.find(saved.active);
        if (mac == null || !online) return;
        send(mac, action);
    }

    private void send(SavedMacs.Mac mac, String action) {
        if (busy) return;
        long version = selectionVersion;
        List<RemoteApi.Endpoint> endpoints = candidates(mac);
        run(action, () -> {
            Connection connection = connect(mac, endpoints);
            // Send the command once even if the response is lost.
            return RemoteApi.call(connection.endpoint, mac.credential.key,
                    mac.credential.client, action, connection.instance);
        }, result -> {
            if (version != selectionVersion) return;
            if (SHUTDOWN.equals(action) || RESTART.equals(action)) {
                show(RESTART.equals(action) ? "Mac에 재시동을 요청했습니다." : "Mac에 시스템 종료를 요청했습니다.");
            } else if (result.has("mediaVolume")) {
                show("미디어 볼륨 " + result.optInt("mediaVolume") + "%");
            } else if (result.has("volume")) {
                volumeLevel = result.optInt("volume", -1);
                muted = result.optBoolean("muted");
                show(muted ? "Mac 음소거됨" : "Mac 볼륨 " + volumeLevel + "%");
            } else if (result.has("brightness")) {
                brightnessLevel = result.optInt("brightness", -1);
                show("밝기 " + brightnessLevel + "%");
            } else {
                show("Mac에 명령을 보냈습니다.");
            }
            updateRemote();
        });
    }

    private void finishRequest() {
        main.removeCallbacks(revealWait);
        busy = waiting = false;
        pendingAction = null;
        updateRemote();
    }

    private <T> void run(String action, Callable<T> task, Consumer<T> success) {
        if (busy) return;
        busy = true;
        pendingAction = action;
        feedback.removeCallbacks(hideFeedback);
        feedback.setVisibility(View.GONE);
        updateRemote();
        main.postDelayed(revealWait, 180);
        worker.submit(() -> {
            try {
                T value = task.call();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    finishRequest();
                    success.accept(value);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    finishRequest();
                    show(friendly(error));
                    probe();
                });
            }
        });
    }

    private String friendly(Exception error) {
        if (error instanceof java.net.SocketTimeoutException) return "연결 시간이 초과됐습니다.";
        if (error instanceof java.net.ConnectException || error instanceof java.net.UnknownHostException
                || error instanceof java.net.NoRouteToHostException) return "Mac 제어 프로그램과 주소를 확인해 주세요.";
        String message = error.getMessage();
        return message != null && message.length() <= 170 ? message : "요청을 처리하지 못했습니다.";
    }

    private final Runnable hideFeedback = () -> {
        if (feedback != null) feedback.setVisibility(View.GONE);
    };

    private void show(String message) {
        if (feedback == null) return;
        feedback.setText(message);
        feedback.setVisibility(View.VISIBLE);
        feedback.removeCallbacks(hideFeedback);
        feedback.postDelayed(hideFeedback, 5000);
        TextView notice = feedback;
        notice.post(() -> {
            if (notice != feedback || !notice.getText().toString().equals(message) || !started) return;
            android.graphics.Rect visible = new android.graphics.Rect();
            if (!notice.getGlobalVisibleRect(visible) || visible.height() < notice.getHeight()) {
                notice.setVisibility(View.GONE);
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void present(AlertDialog dialog) {
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(
                shape(SURFACE, 24, 0), dp(16)));
        if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ACCENT);
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(MUTED);
    }

    private EditText field(String hint, String value) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setContentDescription(hint);
        input.setTextSize(16);
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        input.setBackground(shape(KEY, 14, 0));
        input.setPadding(dp(14), dp(14), dp(14), dp(14));
        input.setMinimumHeight(dp(54));
        input.setOnFocusChangeListener((v, focused) -> v.setBackground(shape(KEY, 14, focused ? ACCENT : 0)));
        input.setText(value);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        return input;
    }

    private LinearLayout dialogBody(View... fields) {
        LinearLayout body = column();
        body.setPadding(dp(22), dp(10), dp(22), 0);
        for (View field : fields) {
            if (field instanceof EditText && ((EditText) field).length() > 0) {
                add(body, text(((EditText) field).getHint().toString(), 13, MUTED, true), 14);
            }
            add(body, field, 6);
        }
        return body;
    }

    private LinearLayout iconButton(String description, Symbol symbol, Runnable click) {
        LinearLayout button = actionRow(description);
        button.setGravity(Gravity.CENTER);
        button.setBackground(ripple(SURFACE, 24, 0));
        button.addView(new RemoteIcon(this, symbol, TEXT), square(23));
        button.setOnClickListener(v -> click.run());
        return button;
    }

    private LinearLayout actionRow(String label) {
        LinearLayout row = new LinearLayout(this) {
            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                info.setClassName(android.widget.Button.class.getName());
            }
        };
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setContentDescription(label);
        row.setFocusable(true);
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        return row;
    }

    private TextView section(String label) {
        TextView view = text(label, 17, TEXT, true);
        view.setAccessibilityHeading(true);
        return view;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setIncludeFontPadding(false);
        view.setLetterSpacing(-.02f);
        if (Build.VERSION.SDK_INT >= 33) {
            view.setLineBreakWordStyle(android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE);
        }
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void add(LinearLayout parent, View view, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(view, params);
    }

    private void weighted(LinearLayout parent, View view, int height, int left, float weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, height, weight);
        params.leftMargin = dp(left);
        parent.addView(view, params);
    }

    private LinearLayout.LayoutParams square(int size) {
        return new LinearLayout.LayoutParams(dp(size), dp(size));
    }

    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private RippleDrawable ripple(int color, int radius, int stroke) {
        return new RippleDrawable(ColorStateList.valueOf(0x384b8aff), shape(color, radius, stroke), null);
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
