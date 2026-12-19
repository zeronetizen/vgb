package top.niunaijun.blackbox.installtest;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Session install check: writes the bundled tiny base and split files
 * into a PackageInstaller session, commits, then reports whether the
 * tiny package is visible and what its split answers look like.
 * Mode comes from the "mode" intent extra: install, uninstall, status.
 */
public class MainActivity extends Activity {
    private static final String TAG = "InstallTest";
    private static final String ACTION_RESULT =
            "top.niunaijun.blackbox.installtest.RESULT";
    private static final String TINY = "top.niunaijun.blackbox.tiny";

    private TextView mText;
    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -99);
            String pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Log.i(TAG, "result status=" + status + " pkg=" + pkg + " msg=" + msg);
            show("result status=" + status + " pkg=" + pkg + " msg=" + msg
                    + "\n" + statusReport());
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mText = new TextView(this);
        mText.setTextSize(16);
        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        android.widget.Button uninstall = new android.widget.Button(this);
        uninstall.setText("Uninstall tiny");
        uninstall.setOnClickListener(v -> new Thread(() -> {
            try {
                runUninstall();
            } catch (Throwable t) {
                Log.e(TAG, "uninstall failed", t);
                show("uninstall failed " + t);
            }
        }, "installtest-uninstall").start());
        layout.addView(uninstall);
        layout.addView(mText);
        setContentView(layout);
        IntentFilter filter = new IntentFilter(ACTION_RESULT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(mReceiver, filter);
        }
        String mode = getIntent().getStringExtra("mode");
        if (mode == null) {
            mode = "install";
        }
        Log.i(TAG, "start mode=" + mode + " ownPkg=" + getPackageName()
                + " uid=" + android.os.Process.myUid());
        show("mode=" + mode + "\n" + statusReport());
        final String runMode = mode;
        new Thread(() -> {
            try {
                if ("install".equals(runMode)) {
                    runInstall();
                } else if ("uninstall".equals(runMode)) {
                    runUninstall();
                }
            } catch (Throwable t) {
                Log.e(TAG, "run failed mode=" + runMode, t);
                show("failed " + t);
            }
        }, "installtest").start();
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(mReceiver);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private void show(String text) {
        runOnUiThread(() -> mText.setText(text));
        Log.i(TAG, "show " + text.replace('\n', ' '));
    }

    private String statusReport() {
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(TINY, 0);
            return "tiny visible sourceDir=" + ai.sourceDir
                    + " splitNames=" + Arrays.toString(ai.splitNames)
                    + " splitSourceDirs=" + Arrays.toString(ai.splitSourceDirs)
                    + " uid=" + ai.uid;
        } catch (Throwable t) {
            return "tiny not visible: " + t.getClass().getSimpleName();
        }
    }

    private PendingIntent resultIntent() {
        Intent intent = new Intent(ACTION_RESULT).setPackage(getPackageName());
        return PendingIntent.getBroadcast(this, 7, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
    }

    private void runInstall() throws Exception {
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        Log.i(TAG, "mySessions=" + installer.getMySessions().size());
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(TINY);
        int sessionId = installer.createSession(params);
        Log.i(TAG, "session created id=" + sessionId);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            writeAsset(session, "tiny.apk", "base.apk");
            writeAsset(session, "tiny-feature.apk", "split_feature.apk");
            Log.i(TAG, "session names=" + Arrays.toString(session.getNames()));
            session.commit(resultIntent().getIntentSender());
            Log.i(TAG, "session committed id=" + sessionId);
        }
    }

    private void writeAsset(PackageInstaller.Session session, String asset, String name)
            throws Exception {
        try (InputStream in = getAssets().open(asset);
             OutputStream out = session.openWrite(name, 0, -1)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            long total = 0;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                total += read;
            }
            session.fsync(out);
            Log.i(TAG, "wrote " + name + " bytes=" + total);
        }
    }

    private void runUninstall() {
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        Log.i(TAG, "uninstall start pkg=" + TINY);
        installer.uninstall(TINY, resultIntent().getIntentSender());
    }
}
