package top.niunaijun.blackbox.core.feed;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.GmsCore;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import top.niunaijun.blackbox.utils.RemoteLogReporter;
import top.niunaijun.blackbox.utils.Slog;

/**
 * External package feed entry: a companion installer hands over a downloaded
 * package file and it is registered into a space here, without installing
 * anything on the host. Results are broadcast back to the caller package.
 */
public class FeedInstallActivity extends Activity {
    private static final String TAG = "FeedInstall";
    public static final String ACTION_INSTALL = "top.niunaijun.blackbox.action.INSTALL_TO_SPACE";
    public static final String ACTION_SET_LOG = "top.niunaijun.blackbox.action.SET_REMOTE_LOG";
    public static final String ACTION_QUERY = "top.niunaijun.blackbox.action.QUERY_SPACE";
    public static final String ACTION_RESULT = "top.niunaijun.blackbox.action.FEED_RESULT";

    /** Signing certificate of the verified Google component packages. */
    private static final java.util.Set<String> GOOGLE_CERT_SHA256 = new java.util.HashSet<>(
            java.util.Arrays.asList(
                    "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
                    "7ce83c1b71f3d572fed04c8d40c5cb10ff75e6d87d9df6fbd53f0468c2905053"));

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String action = intent == null ? "" : intent.getAction();
        Slog.d(TAG, "dbg feed entry action=" + action);
        new Thread(() -> {
            try {
                if (ACTION_INSTALL.equals(action)) {
                    handleInstall(intent);
                } else if (ACTION_SET_LOG.equals(action)) {
                    String url = intent.getStringExtra("url");
                    RemoteLogReporter.setUrl(this, url);
                    reply(intent, true, "remote log link updated", null);
                    RemoteLogReporter.report("log_link_set", null);
                } else if (ACTION_QUERY.equals(action)) {
                    handleQuery(intent);
                } else {
                    reply(intent, false, "unknown action", null);
                }
            } catch (Exception e) {
                Slog.w(TAG, "dbg feed entry failed err=" + e.getClass().getSimpleName());
                reply(intent, false, e.getClass().getSimpleName(), null);
            } finally {
                runOnUiThread(this::finish);
            }
        }, "feed-install").start();
    }

    private void handleInstall(Intent intent) throws Exception {
        Uri uri = intent.getData();
        if (uri == null) uri = intent.getParcelableExtra("apkUri");
        int userId = intent.getIntExtra("userId", 0);
        boolean systemInstall = intent.getBooleanExtra("systemInstall", false);
        if (uri == null) {
            reply(intent, false, "missing package uri", null);
            return;
        }
        File dir = new File(getCacheDir(), "feed");
        if (!dir.exists()) dir.mkdirs();
        File apk = new File(dir, "feed-" + System.currentTimeMillis() + ".apk");
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(apk)) {
            if (in == null) throw new IllegalStateException("cannot open package uri");
            byte[] buffer = new byte[64 * 1024];
            int len;
            while ((len = in.read(buffer)) != -1) out.write(buffer, 0, len);
        }
        PackageInfo info = getPackageManager().getPackageArchiveInfo(
                apk.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (info == null) {
            info = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        }
        if (info == null) {
            reply(intent, false, "unreadable package bytes=" + apk.length(), null);
            return;
        }
        String pkg = info.packageName;
        Slog.d(TAG, "dbg feed install pkg=" + pkg + " version=" + info.versionName
                + " user=" + userId + " system=" + systemInstall + " bytes=" + apk.length());
        if (GmsCore.isGoogleAppOrService(pkg) && !hasGoogleSignature(info)) {
            Slog.w(TAG, "dbg feed install rejected signer mismatch pkg=" + pkg);
            reply(intent, false, "signer mismatch for component package", pkg);
            return;
        }
        InstallResult result = systemInstall
                ? BlackBoxCore.get().installPackageFileAsSystem(apk, userId)
                : BlackBoxCore.get().installPackageAsUser(apk, userId);
        boolean ok = result != null && result.success;
        Slog.d(TAG, "dbg feed install done pkg=" + pkg + " success=" + ok
                + " msg=" + (result == null ? "null" : result.msg));
        Map<String, String> fields = new HashMap<>();
        fields.put("package", pkg);
        fields.put("user", String.valueOf(userId));
        fields.put("success", String.valueOf(ok));
        RemoteLogReporter.report("feed_install", fields);
        reply(intent, ok, result == null ? "no result" : result.msg, pkg);
        //noinspection ResultOfMethodCallIgnored
        apk.delete();
    }

    private void handleQuery(Intent intent) throws Exception {
        int userId = intent.getIntExtra("userId", 0);
        String packages = intent.getStringExtra("packages");
        JSONArray out = new JSONArray();
        if (packages != null) {
            for (String pkg : packages.split(",")) {
                pkg = pkg.trim();
                if (pkg.isEmpty()) continue;
                JSONObject item = new JSONObject();
                item.put("package", pkg);
                item.put("installed", BlackBoxCore.get().isInstalled(pkg, userId));
                out.put(item);
            }
        }
        Intent reply = baseReply(intent, true, "query ok", null);
        reply.putExtra("spacePackages", out.toString());
        reply.putExtra("userId", userId);
        sendBroadcast(reply);
        Slog.d(TAG, "dbg feed query user=" + userId + " count=" + out.length());
    }

    private boolean hasGoogleSignature(PackageInfo info) {
        try {
            if (info.signingInfo == null) return false;
            Signature[] signers = info.signingInfo.getApkContentsSigners();
            if (signers == null) return false;
            for (Signature signer : signers) {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray());
                StringBuilder sb = new StringBuilder();
                for (byte b : digest) sb.append(String.format("%02x", b));
                if (GOOGLE_CERT_SHA256.contains(sb.toString())) return true;
            }
        } catch (Exception e) {
            Slog.w(TAG, "dbg signer check failed err=" + e.getClass().getSimpleName());
        }
        return false;
    }

    private Intent baseReply(Intent request, boolean success, String msg, String pkg) {
        Intent reply = new Intent(ACTION_RESULT);
        String replyPackage = request.getStringExtra("replyPackage");
        if (replyPackage != null && !replyPackage.isEmpty()) reply.setPackage(replyPackage);
        reply.putExtra("success", success);
        reply.putExtra("msg", msg == null ? "" : msg);
        reply.putExtra("entryId", request.getStringExtra("entryId"));
        reply.putExtra("package", pkg);
        reply.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
        return reply;
    }

    private void reply(Intent request, boolean success, String msg, String pkg) {
        sendBroadcast(baseReply(request, success, msg, pkg));
    }
}
