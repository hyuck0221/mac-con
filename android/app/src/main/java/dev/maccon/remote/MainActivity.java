package dev.maccon.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.DigitsKeyListener;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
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
    private static final int BACKGROUND = 0xff141818;
    private static final int SURFACE = 0xff202726;
    private static final int KEY = 0xff2a3431;
    private static final int EDGE = 0xff394541;
    private static final int TEXT = 0xfff0f4ef;
    private static final int MUTED = 0xffb4c0b8;
    private static final int ACCENT = 0xffd6f36d;
    private static final int DARK = 0xff18200d;
    private static final long EXIT_WINDOW_MS = 2000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Discovery.Device> nearby = new LinkedHashMap<>();
    private final List<View> buttons = new ArrayList<>();
    private StoredConfig store;
    private SavedMacs saved = new SavedMacs();
    private Discovery finder;
    private ConnectivityManager.NetworkCallback networkCallback;
    private boolean settings;
    private boolean started;
    private boolean busy;
    private boolean probing;
    private boolean online;
    private long exitUntil;
    private long selectionVersion;
    private Toast exitToast;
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
        store = new StoredConfig(this);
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
        showPage(settings);
        if (unreadable) show("저장된 연결을 읽지 못했습니다.");
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("settings", settings);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        scan();
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { runOnUiThread(() -> { if (started) probe(); }); }
            @Override public void onLost(Network network) { runOnUiThread(() -> { if (started) probe(); }); }
        };
        finder.connectivity.registerDefaultNetworkCallback(networkCallback);
        main.post(poll);
    }

    @Override protected void onStop() {
        started = false;
        main.removeCallbacks(poll);
        finder.stop();
        nearby.clear();
        online = false;
        selectionVersion++;
        updateRemote();
        if (networkCallback != null) finder.connectivity.unregisterNetworkCallback(networkCallback);
        networkCallback = null;
        cancelExit();
        super.onStop();
    }

    @Override protected void onDestroy() {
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
        deviceLabel = null;
        feedback = null;
        nearbyList = null;
        buttons.clear();

        ScrollView scroll = new ScrollView(this);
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
            outer.setPadding(dp(22) + left, dp(14) + top, dp(22) + right, dp(22) + bottom);
            return insets;
        });
        LinearLayout content = column();
        outer.addView(content, new LinearLayout.LayoutParams(-1, -2));
        outer.addOnLayoutChangeListener((v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            int width = Math.min(dp(520), outer.getWidth() - outer.getPaddingLeft() - outer.getPaddingRight());
            if (width > 0 && content.getLayoutParams().width != width) {
                content.getLayoutParams().width = width;
                content.requestLayout();
            }
        });
        if (settings) settings(content);
        else remote(content);
        feedback = text("", 13, MUTED, false);
        feedback.setGravity(Gravity.CENTER);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        add(content, feedback, 13);
        setContentView(scroll);
        scroll.requestApplyInsets();
        updateRemote();
    }

    private void remote(LinearLayout content) {
        LinearLayout top = row();
        TextView title = text("맥컨", 32, TEXT, true);
        title.setLetterSpacing(-0.04f);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(iconButton("설정", Symbol.GEAR, () -> showPage(true)), square(48));
        content.addView(top);

        LinearLayout selector = actionRow("Mac 선택");
        selector.setMinimumHeight(dp(64));
        selector.setPadding(dp(14), dp(9), dp(13), dp(9));
        selector.setBackground(ripple(SURFACE, 17, EDGE));
        selector.addView(new RemoteIcon(this, Symbol.MAC, MUTED), square(24));
        LinearLayout labels = column();
        deviceLabel = text("", 16, TEXT, true);
        deviceLabel.setSingleLine();
        deviceLabel.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(deviceLabel);
        LinearLayout status = row();
        connectionDot = new View(this);
        status.addView(connectionDot, square(6));
        connectionLabel = text("", 12, MUTED, false);
        LinearLayout.LayoutParams light = new LinearLayout.LayoutParams(-2, -2);
        light.leftMargin = dp(6);
        status.addView(connectionLabel, light);
        labels.addView(status);
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, -2, 1);
        middle.leftMargin = dp(11);
        selector.addView(labels, middle);
        selector.addView(new RemoteIcon(this, Symbol.DOWN, MUTED), square(22));
        selector.setOnClickListener(v -> dropdown(v));
        add(content, selector, 13);

        add(content, section("화면"), 22);
        LinearLayout power = row();
        weighted(power, control(Symbol.SCREEN_OFF, "화면 끄기", "sleep", false), dp(78), 0, 1);
        weighted(power, control(Symbol.SCREEN_ON, "화면 켜기", "wake", true), dp(78), 10, 1);
        add(content, power, 8);

        add(content, section("조절"), 20);
        LinearLayout adjust = row();
        volumeGauge = new LevelGauge("Mac 볼륨");
        brightnessGauge = new LevelGauge("밝기");
        weighted(adjust, rocker("Mac 볼륨", Symbol.SOUND, "volume-up", "volume-down", volumeGauge, true), -2, 0, 1);
        weighted(adjust, rocker("밝기", Symbol.SUN, "brightness-up", "brightness-down", brightnessGauge, false), -2, 10, 1);
        add(content, adjust, 8);

        add(content, section("재생"), 20);
        LinearLayout playback = row();
        playback.setPadding(dp(8), dp(8), dp(8), dp(8));
        playback.setBackground(shape(SURFACE, 23, EDGE));
        weighted(playback, control(Symbol.PREVIOUS, "이전 곡", "previous", false), dp(67), 0, 1);
        weighted(playback, control(Symbol.PLAY_PAUSE, "재생 / 일시정지", "play-pause", true), dp(67), 8, 1.45f);
        weighted(playback, control(Symbol.NEXT, "다음 곡", "next", false), dp(67), 8, 1);
        add(content, playback, 8);

        LinearLayout mediaVolume = row();
        mediaVolume.setPadding(dp(12), dp(8), dp(8), dp(8));
        mediaVolume.setBackground(shape(SURFACE, 19, EDGE));
        mediaVolume.addView(new RemoteIcon(this, Symbol.SOUND, MUTED), square(20));
        weighted(mediaVolume, text("미디어 볼륨", 14, TEXT, true), -2, 8, 1);
        View lower = control(Symbol.MINUS, "미디어 볼륨 낮추기", "media-volume-down", false, false);
        View raise = control(Symbol.PLUS, "미디어 볼륨 높이기", "media-volume-up", false, false);
        mediaVolume.addView(lower, square(48));
        LinearLayout.LayoutParams raiseSpace = square(48);
        raiseSpace.leftMargin = dp(7);
        mediaVolume.addView(raise, raiseSpace);
        add(content, mediaVolume, 8);
    }

    private LinearLayout rocker(String label, Symbol icon, String up, String down, LevelGauge gauge, boolean sound) {
        LinearLayout panel = row();
        panel.setPadding(dp(9), dp(9), dp(9), dp(9));
        panel.setBackground(shape(SURFACE, 19, EDGE));
        LinearLayout controls = column();
        LinearLayout heading = row();
        heading.addView(new RemoteIcon(this, icon, MUTED), square(19));
        LinearLayout.LayoutParams labelSpace = new LinearLayout.LayoutParams(-2, -2);
        labelSpace.leftMargin = dp(6);
        heading.addView(text(label, 14, TEXT, true), labelSpace);
        controls.addView(heading);
        LinearLayout row = row();
        weighted(row, control(Symbol.MINUS, label + " 낮추기", down, false, false), dp(49), 0, 1);
        weighted(row, control(Symbol.PLUS, label + " 높이기", up, false, false), dp(49), 7, 1);
        add(controls, row, 9);
        if (sound) add(controls, control(Symbol.MUTE, "음소거", "mute", false, true, true), 7);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setMinimumHeight(dp(152));
        weighted(panel, controls, -2, 0, 1);
        LinearLayout.LayoutParams meterSpace = new LinearLayout.LayoutParams(-2, -2);
        meterSpace.leftMargin = dp(5);
        panel.addView(gauge, meterSpace);
        return panel;
    }

    private final class LevelGauge extends LinearLayout {
        private final String label;
        private final TextView reading;
        private final ClipDrawable fill;

        LevelGauge(String label) {
            super(MainActivity.this);
            this.label = label;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setMinimumWidth(dp(36));
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);

            reading = text("", 11, TEXT, true);
            reading.setGravity(Gravity.CENTER);
            reading.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(reading);

            View track = new View(MainActivity.this);
            fill = new ClipDrawable(shape(ACCENT, 5, 0), Gravity.BOTTOM, ClipDrawable.VERTICAL);
            track.setBackground(new LayerDrawable(new Drawable[] {
                    shape(EDGE, 5, 0), fill
            }));
            LinearLayout.LayoutParams trackSpace = new LinearLayout.LayoutParams(dp(10), dp(73));
            trackSpace.topMargin = dp(6);
            addView(track, trackSpace);
        }

        void update(int level, boolean muted) {
            boolean available = level >= 0 && level <= 100;
            String value = available ? level + "%" : "—";
            reading.setText(value);
            fill.setLevel(available ? level * 100 : 0);
            fill.setAlpha(muted ? 100 : 255);
            setContentDescription(label + " " + (available ? value + (muted ? ", 음소거됨" : "") : "값을 확인할 수 없음"));
        }
    }

    private LinearLayout control(Symbol symbol, String title, String action, boolean accent) {
        return control(symbol, title, action, accent, true, false);
    }

    private LinearLayout control(Symbol symbol, String title, String action, boolean accent, boolean showLabel) {
        return control(symbol, title, action, accent, showLabel, false);
    }

    private LinearLayout control(Symbol symbol, String title, String action, boolean accent, boolean showLabel, boolean inline) {
        LinearLayout button = actionRow(title);
        button.setOrientation(inline ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(48));
        button.setBackground(ripple(accent ? ACCENT : KEY, 14, 0));
        int foreground = accent ? DARK : TEXT;
        button.addView(new RemoteIcon(this, symbol, foreground), square(inline ? 18 : 25));
        if (showLabel) {
            TextView label = text(title, 11, foreground, true);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
            if (inline) space.leftMargin = dp(6);
            else space.topMargin = dp(4);
            button.addView(label, space);
        }
        button.setOnClickListener(v -> send(action));
        buttons.add(button);
        return button;
    }

    private void updateRemote() {
        if (deviceLabel == null) return;
        SavedMacs.Mac mac = saved.find(saved.active);
        deviceLabel.setText(mac == null ? "Mac 선택" : mac.name);
        connectionLabel.setText(mac == null ? "연결된 Mac 없음" : online ? "연결됨" : probing ? "연결 확인 중" : "연결되지 않음");
        connectionDot.setBackground(shape(online ? ACCENT : 0xff78847e, 4, 0));
        volumeGauge.update(online ? volumeLevel : -1, online && muted);
        brightnessGauge.update(online ? brightnessLevel : -1, false);
        for (View button : buttons) {
            button.setEnabled(mac != null && online && !busy);
            button.setAlpha(button.isEnabled() ? 1f : .45f);
        }
    }

    private void dropdown(View anchor) {
        cancelExit();
        if (saved.entries.isEmpty()) {
            showPage(true);
            return;
        }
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

    private void settings(LinearLayout content) {
        LinearLayout heading = row();
        heading.addView(iconButton("리모컨으로 돌아가기", Symbol.BACK, () -> showPage(false)), square(48));
        TextView title = text("설정", 30, TEXT, true);
        LinearLayout.LayoutParams titleSpace = new LinearLayout.LayoutParams(-2, -2);
        titleSpace.leftMargin = dp(13);
        heading.addView(title, titleSpace);
        content.addView(heading);

        add(content, section("저장된 Mac"), 23);
        if (saved.entries.isEmpty()) {
            add(content, text("저장된 Mac이 없습니다.", 14, MUTED, false), 11);
        }
        for (SavedMacs.Mac mac : saved.entries) {
            String subtitle = mac.id.equals(saved.active) ? "선택됨" : mac.endpoints.isEmpty() ? "" : mac.endpoints.get(0).label();
            add(content, deviceRow(mac.name, subtitle, () -> choose(mac, true), () -> confirmRemove(mac)), 8);
        }

        LinearLayout scanHeader = row();
        scanHeader.addView(section("동일 네트워크"), new LinearLayout.LayoutParams(0, -2, 1));
        scanHeader.addView(iconButton("다시 검색", Symbol.REFRESH, this::refresh), square(48));
        add(content, scanHeader, 16);
        nearbyList = column();
        add(content, nearbyList, 3);
        updateNearby();

        LinearLayout manual = actionRow("주소로 연결");
        manual.setMinimumHeight(dp(53));
        manual.setPadding(dp(13), dp(8), dp(13), dp(8));
        manual.setBackground(ripple(KEY, 13, EDGE));
        manual.addView(new RemoteIcon(this, Symbol.ADD, ACCENT), square(24));
        TextView label = text("주소로 연결", 15, TEXT, true);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
        space.leftMargin = dp(9);
        manual.addView(label, space);
        manual.setOnClickListener(v -> manual());
        add(content, manual, 13);
    }

    private LinearLayout deviceRow(String name, String detail, Runnable select, Runnable remove) {
        LinearLayout row = row();
        row.setPadding(dp(11), dp(5), dp(6), dp(5));
        row.setBackground(shape(SURFACE, 13, EDGE));
        LinearLayout entry = actionRow(name + (detail.isEmpty() ? "" : ", " + detail));
        entry.setMinimumHeight(dp(51));
        entry.setPadding(dp(2), 0, dp(6), 0);
        entry.addView(new RemoteIcon(this, Symbol.MAC, MUTED), square(23));
        LinearLayout labels = column();
        labels.addView(text(name, 15, TEXT, true));
        if (!detail.isEmpty()) labels.addView(text(detail, 12, MUTED, false));
        LinearLayout.LayoutParams label = new LinearLayout.LayoutParams(0, -2, 1);
        label.leftMargin = dp(10);
        entry.addView(labels, label);
        entry.setBackground(ripple(SURFACE, 10, 0));
        entry.setOnClickListener(v -> select.run());
        row.addView(entry, new LinearLayout.LayoutParams(0, -2, 1));
        if (remove != null) row.addView(iconButton(name + " 삭제", Symbol.REMOVE, remove), square(48));
        return row;
    }

    private void updateNearby() {
        if (nearbyList == null) return;
        nearbyList.removeAllViews();
        if (nearby.isEmpty()) {
            add(nearbyList, text(discoveryMessage.isEmpty() ? "검색된 Mac이 없습니다." : discoveryMessage, 14, MUTED, false), 3);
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

    private void select(Discovery.Device device) {
        if (busy) return;
        SavedMacs.Mac mac = saved.find(device.id);
        if (mac == null) mac = saved.find(device.endpoint);
        if (mac != null) {
            pair(device, "", mac);
            return;
        }
        EditText code = field("6자리 숫자", "");
        code.setKeyListener(DigitsKeyListener.getInstance("0123456789"));
        code.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(device.name)
                .setMessage("Mac 터미널에 표시된 숫자 6자리를 입력하세요.")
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
        dialog.show();
    }

    private void pair(Discovery.Device device, String pin, SavedMacs.Mac previous) {
        run("Mac 연결 확인 중…", () -> {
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
        new AlertDialog.Builder(this).setTitle(mac.name + "을(를) 삭제할까요?")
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
                }).show();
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
        dialog.show();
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
        if (!started || mac == null || busy || probing) return;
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
        if (mac == null || !online || busy) return;
        long version = selectionVersion;
        List<RemoteApi.Endpoint> endpoints = candidates(mac);
        run("Mac에 명령을 보내는 중…", () -> {
            Connection connection = connect(mac, endpoints);
            // A lost response must not repeat relative changes or playback toggles.
            return RemoteApi.call(connection.endpoint, mac.credential.key,
                    mac.credential.client, action, connection.instance);
        }, result -> {
            if (version != selectionVersion) return;
            if (result.has("mediaVolume")) {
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

    private <T> void run(String message, Callable<T> task, Consumer<T> success) {
        if (busy) return;
        busy = true;
        updateRemote();
        show(message);
        worker.submit(() -> {
            try {
                T value = task.call();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    updateRemote();
                    success.accept(value);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    busy = false;
                    updateRemote();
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

    private void show(String message) {
        if (feedback == null) return;
        feedback.setText(message);
        feedback.setVisibility(View.VISIBLE);
    }

    private EditText field(String hint, String value) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(value);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        return input;
    }

    private LinearLayout dialogBody(View... fields) {
        LinearLayout body = column();
        body.setPadding(dp(22), dp(10), dp(22), 0);
        for (View field : fields) body.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return body;
    }

    private LinearLayout iconButton(String description, Symbol symbol, Runnable click) {
        LinearLayout button = actionRow(description);
        button.setGravity(Gravity.CENTER);
        button.setBackground(ripple(SURFACE, 15, EDGE));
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
        TextView view = text(label, 15, MUTED, true);
        view.setAccessibilityHeading(true);
        return view;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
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
        return new RippleDrawable(ColorStateList.valueOf(0x37c2dbbd), shape(color, radius, stroke), null);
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
