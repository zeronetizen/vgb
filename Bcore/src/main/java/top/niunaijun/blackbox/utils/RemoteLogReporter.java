package top.niunaijun.blackbox.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * Remote log link: when the user sets a URL in settings, aggregate runtime
 * summaries are posted to that URL as JSON. Payloads carry exception types,
 * call-site class names, versions and package names only; account data and
 * credential material are never included.
 */
public final class RemoteLogReporter {
    private static final String TAG = "RemoteLog";
    public static final String KEY_URL = "remote_log_url";
    public static final String KEY_ENABLED = "remote_log_enabled";
    private static final int MAX_ATTEMPTS = 3;
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "remote-log");
        t.setDaemon(true);
        return t;
    });

    private RemoteLogReporter() {
    }

    private static SharedPreferences prefs(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    public static String getUrl(Context context) {
        return prefs(context).getString(KEY_URL, "");
    }

    public static boolean isEnabled(Context context) {
        String url = getUrl(context);
        return url != null && !url.trim().isEmpty()
                && prefs(context).getBoolean(KEY_ENABLED, true);
    }

    public static void setUrl(Context context, String url) {
        prefs(context).edit().putString(KEY_URL, url == null ? "" : url.trim()).apply();
        Slog.d(TAG, "dbg remote log link updated set=" + (url != null && !url.trim().isEmpty()));
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(KEY_URL).apply();
        Slog.d(TAG, "dbg remote log link cleared");
    }

    /** Queue an aggregate event report; silently dropped when not configured. */
    public static void report(String event, Map<String, String> fields) {
        Context context = BlackBoxCore.getContext();
        if (context == null || !isEnabled(context)) return;
        EXEC.execute(() -> {
            try {
                JSONObject body = baseBody(context, event);
                if (fields != null) {
                    JSONObject f = new JSONObject();
                    for (Map.Entry<String, String> e : fields.entrySet()) {
                        f.put(e.getKey(), e.getValue());
                    }
                    body.put("fields", f);
                }
                post(context, body);
            } catch (Exception e) {
                Slog.w(TAG, "dbg remote log report failed event=" + event + " err=" + e.getClass().getSimpleName());
            }
        });
    }

    /** Manual "send now": aggregate summary of recent logcat exceptions. */
    public static void sendSummary(String caption, Runnable onDone) {
        Context context = BlackBoxCore.getContext();
        if (context == null) {
            if (onDone != null) onDone.run();
            return;
        }
        EXEC.execute(() -> {
            try {
                JSONObject body = baseBody(context, "summary");
                body.put("caption", caption == null ? "" : caption);
                body.put("exceptions", aggregateLogcat());
                post(context, body);
            } catch (Exception e) {
                Slog.w(TAG, "dbg remote log summary failed err=" + e.getClass().getSimpleName());
            } finally {
                if (onDone != null) onDone.run();
            }
        });
    }

    private static JSONObject baseBody(Context context, String event) throws Exception {
        JSONObject body = new JSONObject();
        body.put("event", event);
        body.put("ts", System.currentTimeMillis());
        body.put("device", Build.MANUFACTURER + " " + Build.MODEL);
        body.put("sdk", Build.VERSION.SDK_INT);
        body.put("release", Build.VERSION.RELEASE);
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            body.put("appPackage", context.getPackageName());
            body.put("appVersion", info.versionName);
            body.put("appVersionCode", info.getLongVersionCode());
        } catch (Exception ignored) {
        }
        return body;
    }

    private static final Pattern EXCEPTION = Pattern.compile(
            "([a-zA-Z_$][\\w$]*(?:\\.[a-zA-Z_$][\\w$]*)+(?:Exception|Error))");
    private static final Pattern FRAME = Pattern.compile(
            "at\\s+([a-zA-Z_$][\\w$.]*)\\.[a-zA-Z_$<>][\\w$<>]*\\(");

    /** Count exception types and their first call-site class; no raw lines leave. */
    static JSONArray aggregateLogcat() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> sites = new LinkedHashMap<>();
        try {
            Process process = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "1500"});
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                String pendingType = null;
                while ((line = reader.readLine()) != null) {
                    Matcher m = EXCEPTION.matcher(line);
                    if (m.find()) {
                        pendingType = m.group(1);
                        counts.merge(pendingType, 1, Integer::sum);
                        continue;
                    }
                    if (pendingType != null && !sites.containsKey(pendingType)) {
                        Matcher f = FRAME.matcher(line);
                        if (f.find()) {
                            sites.put(pendingType, f.group(1));
                            pendingType = null;
                        }
                    }
                }
            }
            process.destroy();
        } catch (Exception e) {
            Slog.w(TAG, "dbg logcat aggregate failed err=" + e.getClass().getSimpleName());
        }
        JSONArray out = new JSONArray();
        counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(30)
                .forEach(e -> {
                    try {
                        JSONObject item = new JSONObject();
                        item.put("type", e.getKey());
                        item.put("count", e.getValue());
                        String site = sites.get(e.getKey());
                        if (site != null) item.put("site", site);
                        out.put(item);
                    } catch (Exception ignored) {
                    }
                });
        return out;
    }

    private static void post(Context context, JSONObject body) {
        String url = getUrl(context);
        if (url == null || url.trim().isEmpty()) return;
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url.trim()).openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                }
                int code = conn.getResponseCode();
                Slog.d(TAG, "dbg remote log posted attempt=" + attempt + " code=" + code
                        + " bytes=" + payload.length);
                if (code >= 200 && code < 300) return;
            } catch (Exception e) {
                Slog.w(TAG, "dbg remote log post failed attempt=" + attempt
                        + " err=" + e.getClass().getSimpleName());
            } finally {
                if (conn != null) conn.disconnect();
            }
            try {
                Thread.sleep(1000L * attempt);
            } catch (InterruptedException ignored) {
                return;
            }
        }
    }
}
