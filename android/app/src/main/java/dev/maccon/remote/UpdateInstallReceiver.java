package dev.maccon.remote;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;

public final class UpdateInstallReceiver extends BroadcastReceiver {
    private static final String CHANNEL = "maccon_updates";
    static final int INSTALL_CONFIRMATION = 1;
    static final int INSTALL_COMPLETE = 2;

    @Override public void onReceive(Context context, Intent result) {
        if (!AppUpdate.INSTALL_RESULT.equals(result.getAction())) return;
        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        Intent screen = new Intent(context, UpdateInstallActivity.class)
                .setAction(AppUpdate.INSTALL_RESULT)
                .putExtras(result)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            notify(context, notifications, screen, INSTALL_CONFIRMATION,
                    "맥컨 업데이트 설치", "눌러서 Android에서 설치를 확인하세요.");
        } else {
            notifications.cancel(INSTALL_CONFIRMATION);
            if (status == PackageInstaller.STATUS_SUCCESS) {
                notify(context, notifications, screen, INSTALL_COMPLETE,
                        "맥컨 업데이트 완료", "눌러서 새 버전의 맥컨을 여세요.");
            }
        }
        context.startActivity(screen);
    }

    private void notify(Context context, NotificationManager notifications, Intent screen, int id,
                        String title, String message) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "앱 업데이트",
                NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(context, id, screen,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        notifications.notify(id, new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(message)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }
}
