package top.niunaijun.blackbox.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.preference.PreferenceManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * Remote log link, same wire shape as the lspbox log link: log lines go
 * into a queue and a background thread posts them in batches to the link
 * as plain text (Content-Type text/plain; charset=utf-8), one line per
 * entry with an "MM-dd HH:mm:ss" timestamp prefix. The link is also kept
 * in shared storage (/sdcard/vgb/log-link.txt) so guest-side components
 * and modules can read it and post their own lines the same way.
 * Lines carry exception types, call-site class names, versions and
 * package names only; account data and credential material never leave.
 */
public final class RemoteLogReporter {
    private static final String TAG = "RemoteLog";
    public static final String KEY_URL = "remote_log_url";
    public static final String KEY_ENABLED = "remote_log_enabled";
    private static final File LINK_FILE = new File("/sdcard/vgb/log-link.txt");

    private static final BlockingQueue<String> logQueue = new LinkedBlockingQueue<>();
    private static volatile boolean logPosterStarted;
    private static volatile boolean logcatStarted;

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
        String value = url == null ? "" : url.trim();
        prefs(context).edit().putString(KEY_URL, value).apply();
        writeLinkFile(value);
        Slog.d(TAG, "dbg remote log link updated set=" + !value.isEmpty());
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(KEY_URL).apply();
        writeLinkFile("");
        Slog.d(TAG, "dbg remote log link cleared");
    }

    /** Keep a shared-storage copy of the link for other components. */
    private static void writeLinkFile(String link) {
        new Thread(() -> {
            try {
                File dir = LINK_FILE.getParentFile();
                if (dir != null) dir.mkdirs();
                Files.write(LINK_FILE.toPath(), link.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                Slog.w(TAG, "dbg remote log link file write failed err="
                        + t.getClass().getSimpleName());
            }
        }, "remote-log-link-file").start();
    }

    private static String stamp() {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
    }

    private static void postLogLine(String line) {
        logQueue.offer(line);
        if (!logPosterStarted) {
            synchronized (RemoteLogReporter.class) {
                if (!logPosterStarted) {
                    logPosterStarted = true;
                    Thread t = new Thread(RemoteLogReporter::logPosterLoop, "vgb-log-poster");
                    t.setDaemon(true);
                    t.start();
                }
            }
        }
    }

    private static void logPosterLoop() {
        while (true) {
            try {
                String first = logQueue.take();
                StringBuilder batch = new StringBuilder(first);
                String next;
                while ((next = logQueue.poll()) != null) {
                    batch.append("\n").append(next);
                }
                Context context = BlackBoxCore.getContext();
                if (context == null || !isEnabled(context)) continue;
                String link = getUrl(context).trim();
                if (link.isEmpty()) continue;
                HttpURLConnection conn =
                        (HttpURLConnection) new URL(link).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(batch.toString().getBytes(StandardCharsets.UTF_8));
                }
                int code = conn.getResponseCode();
                conn.disconnect();
                Slog.d(TAG, "dbg remote log posted code=" + code
                        + " bytes=" + batch.length());
                startLogcatStream();
            } catch (Throwable t) {
                Slog.w(TAG, "dbg remote log post failed err="
                        + t.getClass().getSimpleName());
            }
        }
    }

    private static String headerLine(Context context, String event) {
        StringBuilder sb = new StringBuilder();
        sb.append(stamp()).append(" VGB event=").append(event);
        sb.append(" device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL);
        sb.append(" sdk=").append(Build.VERSION.SDK_INT);
        sb.append(" release=").append(Build.VERSION.RELEASE);
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            sb.append(" app=").append(context.getPackageName());
            sb.append(" version=").append(info.versionName);
            sb.append(" versionCode=").append(info.getLongVersionCode());
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    /**
     * Stream this app's logcat (body and guest processes share the uid)
     * to the link as plain lines, so device-side failures are visible
     * without a cable. Own poster lines are skipped to avoid feedback.
     */
    private static void startLogcatStream() {
        if (logcatStarted) return;
        synchronized (RemoteLogReporter.class) {
            if (logcatStarted) return;
            logcatStarted = true;
        }
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Context context = BlackBoxCore.getContext();
                    if (context == null || !isEnabled(context)) {
                        Thread.sleep(5000);
                        continue;
                    }
                    final String since = new SimpleDateFormat("MM-dd HH:mm:ss",
                            Locale.US).format(new Date());
                    Process process = Runtime.getRuntime().exec(new String[]{
                            "logcat", "-v", "time", "-T", "1"});
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream(),
                                    StandardCharsets.UTF_8))) {
                        String line;
                        int sent = 0;
                        while ((line = reader.readLine()) != null) {
                            if (line.length() < 14
                                    || line.substring(0, 14).compareTo(since) < 0) {
                                continue;
                            }
                            if (line.contains(TAG) || line.contains("vgb-log-poster")) {
                                continue;
                            }
                            String lower = line.toLowerCase(Locale.US);
                            if (!(lower.contains("finsky") || lower.contains("authenticator")
                                    || lower.contains("account") || lower.contains("exception")
                                    || lower.contains("error") || lower.contains("blackbox")
                                    || lower.contains("vending") || lower.contains("gms")
                                    || lower.contains("sign") || lower.contains("activity")
                                    || lower.contains("intent") || lower.contains("fatal"))) {
                                continue;
                            }
                            if (logQueue.size() > 4000) continue;
                            postLogLine(stamp() + " VGBLC " + line);
                            sent++;
                        }
                    }
                    int exit = process.waitFor();
                    postLogLine(stamp() + " VGB event=logcat_stream_exit code=" + exit);
                    process.destroy();
                } catch (Throwable err) {
                    postLogLine(stamp() + " VGB event=logcat_stream_error err="
                            + err.getClass().getSimpleName());
                }
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ignored) {
                }
            }
        }, "vgb-logcat-stream");
        t.setDaemon(true);
        t.start();
    }

    /** Queue an aggregate event as log lines; dropped when not configured. */
    public static void report(String event, Map<String, String> fields) {
        Context context = BlackBoxCore.getContext();
        if (context == null || !isEnabled(context)) return;
        StringBuilder line = new StringBuilder(headerLine(context, event));
        if (fields != null) {
            for (Map.Entry<String, String> e : fields.entrySet()) {
                line.append(' ').append(e.getKey()).append('=').append(e.getValue());
            }
        }
        postLogLine(line.toString());
        startLogcatStream();
    }

    /** Manual "send now": aggregate summary of recent logcat exceptions. */
    public static void sendSummary(String caption, Runnable onDone) {
        Context context = BlackBoxCore.getContext();
        if (context == null) {
            if (onDone != null) onDone.run();
            return;
        }
        new Thread(() -> {
            try {
                postLogLine(headerLine(context, "summary")
                        + " caption=" + (caption == null ? "" : caption));
                for (String line : aggregateLogcat()) {
                    postLogLine(stamp() + " VGB " + line);
                }
            } catch (Exception e) {
                Slog.w(TAG, "dbg remote log summary failed err="
                        + e.getClass().getSimpleName());
            } finally {
                if (onDone != null) onDone.run();
            }
        }, "remote-log-summary").start();
    }

    private static final Pattern EXCEPTION = Pattern.compile(
            "([a-zA-Z_$][\\w$]*(?:\\.[a-zA-Z_$][\\w$]*)+(?:Exception|Error))");
    private static final Pattern FRAME = Pattern.compile(
            "at\\s+([a-zA-Z_$][\\w$.]*)\\.[a-zA-Z_$<>][\\w$<>]*\\(");

    /** Count exception types and their first call-site class; no raw lines leave. */
    static List<String> aggregateLogcat() {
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
        List<String> out = new ArrayList<>();
        counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(30)
                .forEach(e -> {
                    StringBuilder sb = new StringBuilder();
                    sb.append("exception type=").append(e.getKey());
                    sb.append(" count=").append(e.getValue());
                    String site = sites.get(e.getKey());
                    if (site != null) sb.append(" site=").append(site);
                    out.add(sb.toString());
                });
        if (out.isEmpty()) out.add("exception none");
        return out;
    }
}
