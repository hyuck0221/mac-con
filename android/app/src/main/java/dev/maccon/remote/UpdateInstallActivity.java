package dev.maccon.remote;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

public final class UpdateInstallActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state == null && AppUpdate.INSTALL_RESULT.equals(getIntent().getAction())) handleResult(getIntent());
        finish();
    }

    private void handleResult(Intent result) {
        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            getSystemService(NotificationManager.class).cancel(UpdateInstallReceiver.INSTALL_CONFIRMATION);
            Intent confirmation = confirmation(result);
            if (confirmation != null) {
                try {
                    startActivity(confirmation);
                    return;
                } catch (ActivityNotFoundException | SecurityException ignored) {
                    // Report a failure if Android cannot open the installer screen.
                }
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            Toast.makeText(this, "맥컨을 업데이트했습니다.", Toast.LENGTH_SHORT).show();
            return;
        } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(this, "업데이트 설치를 취소했습니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Android에서 업데이트를 설치하지 못했습니다.", Toast.LENGTH_LONG).show();
    }

    @SuppressWarnings("deprecation")
    private static Intent confirmation(Intent result) {
        return Build.VERSION.SDK_INT >= 33 ? result.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                : result.getParcelableExtra(Intent.EXTRA_INTENT);
    }
}
