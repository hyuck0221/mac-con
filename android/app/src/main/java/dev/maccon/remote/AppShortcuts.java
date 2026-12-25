package dev.maccon.remote;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class AppShortcuts {
    private static final String ACTION_PREFIX = "dev.maccon.remote.shortcut.";
    private static final String ENTRY_SUFFIX = ".ShortcutEntry";

    record Selection(int limit, Set<Action> actions) {}

    enum Action {
        SCREEN_OFF("sleep", "Mac 화면 끄기"),
        SCREEN_ON("wake", "Mac 화면 켜기"),
        VOLUME_UP("volume-up", "Mac 볼륨 높이기"),
        VOLUME_DOWN("volume-down", "Mac 볼륨 낮추기"),
        MUTE("mute", "Mac 음소거 전환"),
        BRIGHTNESS_UP("brightness-up", "Mac 밝기 높이기"),
        BRIGHTNESS_DOWN("brightness-down", "Mac 밝기 낮추기"),
        PREVIOUS("previous", "이전 곡"),
        PLAY_PAUSE("play-pause", "재생 또는 일시정지"),
        NEXT("next", "다음 곡"),
        MEDIA_VOLUME_UP("media-volume-up", "미디어 볼륨 높이기"),
        MEDIA_VOLUME_DOWN("media-volume-down", "미디어 볼륨 낮추기"),
        TRACKPAD("trackpad", "트랙패드 열기"),
        LEFT_CLICK("pointer/left/0/0", "포인터 왼쪽 클릭"),
        DOUBLE_CLICK("pointer/double/0/0", "포인터 더블 클릭"),
        RIGHT_CLICK("pointer/right/0/0", "포인터 오른쪽 클릭"),
        MAC_SETTINGS("mac-settings", "Mac 선택 및 연결 설정"),
        SCAN_QR("scan-qr", "QR로 Mac 연결"),
        MANUAL_CONNECTION("manual-connection", "주소로 Mac 연결"),
        CHECK_UPDATE("check-update", "맥컨 업데이트 확인");

        final String command;
        final String label;

        Action(String command, String label) {
            this.command = command;
            this.label = label;
        }

        private String id() {
            return command.replace('/', '_');
        }
    }

    private final Context context;
    private final ShortcutManager manager;
    private final SharedPreferences preferences;

    AppShortcuts(Context context) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(ShortcutManager.class);
        preferences = this.context.getSharedPreferences("app_shortcuts", Context.MODE_PRIVATE);
    }

    Action actionFrom(Intent intent) {
        if (intent == null || !entry().equals(intent.getComponent())) return null;
        for (Action action : Action.values()) {
            if ((ACTION_PREFIX + action.id()).equals(intent.getAction())) return action;
        }
        return null;
    }

    private int availableSlots() {
        return Math.max(0, manager.getMaxShortcutCountPerActivity() - manager.getManifestShortcuts().size());
    }

    Selection selection() {
        Set<String> ids = new HashSet<>();
        for (ShortcutInfo shortcut : manager.getDynamicShortcuts()) ids.add(shortcut.getId());
        Set<Action> selected = EnumSet.noneOf(Action.class);
        for (Action action : Action.values()) {
            if (ids.contains(action.id())) selected.add(action);
        }
        return new Selection(availableSlots(), selected);
    }

    void publishDefaults() {
        if (preferences.getBoolean("configured", false)) return;
        List<Action> defaults = List.of(Action.SCAN_QR, Action.SCREEN_OFF, Action.SCREEN_ON, Action.PLAY_PAUSE);
        try {
            publish(defaults.subList(0, Math.min(defaults.size(), availableSlots())));
        } catch (IOException | IllegalStateException error) {
            Log.w("AppShortcuts", "Unable to publish default shortcuts", error);
        }
    }

    void publish(List<Action> actions) throws IOException {
        if (actions.size() > availableSlots()) throw new IOException("선택한 바로가기가 기기의 최대 개수를 초과합니다.");
        List<ShortcutInfo> shortcuts = new ArrayList<>();
        for (Action action : actions) shortcuts.add(info(action));
        if (!manager.setDynamicShortcuts(shortcuts)) {
            throw new IOException("Android가 바로가기 변경을 제한하고 있습니다. 잠시 후 다시 시도해 주세요.");
        }
        preferences.edit().putBoolean("configured", true).apply();
    }

    void pin(Action action) throws IOException {
        pin(info(action));
    }

    void pinPower(boolean restart) throws IOException {
        pin(new ShortcutInfo.Builder(context, restart ? "mac_restart" : "mac_shutdown").build());
    }

    private void pin(ShortcutInfo shortcut) throws IOException {
        if (!manager.isRequestPinShortcutSupported() || !manager.requestPinShortcut(shortcut, null)) {
            throw new IOException("현재 홈 화면에서는 바로가기를 추가할 수 없습니다.");
        }
    }

    private ShortcutInfo info(Action action) {
        Intent intent = new Intent(ACTION_PREFIX + action.id())
                .setComponent(entry())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return new ShortcutInfo.Builder(context, action.id())
                .setActivity(new ComponentName(context, MainActivity.class))
                .setShortLabel(action.label)
                .setIcon(Icon.createWithResource(context, R.drawable.ic_maccon))
                .setIntent(intent)
                .build();
    }

    private ComponentName entry() {
        return new ComponentName(context.getPackageName(), context.getPackageName() + ENTRY_SUFFIX);
    }
}
