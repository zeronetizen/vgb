package top.niunaijun.blackbox.installer;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Catalog list manager: entries for the body, components, modules and tools,
 * each downloadable/updatable; component packages are fed into a space
 * instead of being installed on the host.
 */
public class MainActivity extends Activity {
    private static final String TAG = "Installer";
    private static final String CATALOG_URL =
            "https://github.com/zeronetizen/vgb/releases/download/ci-latest/catalog.json";
    private static final String VGB_PKG = "top.niunaijun.blackbox";
    private static final String FEED_ACTIVITY =
            "top.niunaijun.blackbox.core.feed.FeedInstallActivity";
    private static final String ACTION_RESULT = "top.niunaijun.blackbox.action.FEED_RESULT";

    static final class Entry {
        String id, name, pkg, versionName, url, sha256, kind, fileName;
        long versionCode, size;
        boolean systemInstall;
        String status = "";
        int progress = -1;
    }

    private final List<Entry> entries = new ArrayList<>();
    private final DownloadEngine engine = new DownloadEngine();
    private EntryAdapter adapter;
    private TextView header;
    private EditText logLinkInput;
    private SharedPreferences records;

    private final BroadcastReceiver resultReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String entryId = intent.getStringExtra("entryId");
            boolean success = intent.getBooleanExtra("success", false);
            String msg = intent.getStringExtra("msg");
            String spacePackages = intent.getStringExtra("spacePackages");
            Log.d(TAG, "dbg feed result entry=" + entryId + " success=" + success + " msg=" + msg);
            if (spacePackages != null) {
                applySpaceQuery(spacePackages);
                return;
            }
            for (Entry e : entries) {
                if (e.id.equals(entryId)) {
                    e.progress = -1;
                    if (success) {
                        records.edit().putLong("installed_" + e.id, e.versionCode).apply();
                        e.status = "installed " + e.versionName;
                    } else {
                        e.status = "failed: " + msg;
                    }
                }
            }
            refreshStatuses();
            toast((success ? "Done: " : "Failed: ") + entryId + " " + msg);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        records = getSharedPreferences("installer_records", MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        header = new TextView(this);
        header.setText("VGB Installer - loading catalog...");
        header.setTextSize(16);
        root.addView(header);

        LinearLayout logRow = new LinearLayout(this);
        logLinkInput = new EditText(this);
        logLinkInput.setHint("Remote log link URL");
        logLinkInput.setSingleLine(true);
        logLinkInput.setText(records.getString("log_link", ""));
        logRow.addView(logLinkInput, new LinearLayout.LayoutParams(0, -2, 1));
        Button setLog = new Button(this);
        setLog.setText("Set log link");
        setLog.setOnClickListener(v -> setRemoteLogLink());
        logRow.addView(setLog);
        root.addView(logRow);

        LinearLayout actionRow = new LinearLayout(this);
        Button refresh = new Button(this);
        refresh.setText("Refresh catalog");
        refresh.setOnClickListener(v -> loadCatalog());
        actionRow.addView(refresh);
        Button check = new Button(this);
        check.setText("Space check");
        check.setOnClickListener(v -> querySpace());
        actionRow.addView(check);
        root.addView(actionRow);

        ListView list = new ListView(this);
        adapter = new EntryAdapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        registerReceiver(resultReceiver, new IntentFilter(ACTION_RESULT),
                Context.RECEIVER_EXPORTED);
        loadCatalog();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(resultReceiver);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatuses();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private void toast(String text) {
        runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_LONG).show());
    }

    private void loadCatalog() {
        Executors.newSingleThreadExecutor().execute(() -> {
            String json = fetchCatalog();
            runOnUiThread(() -> {
                try {
                    parseCatalog(json);
                    header.setText("VGB Installer - " + entries.size() + " entries");
                    refreshStatuses();
                    querySpace();
                } catch (Exception e) {
                    header.setText("Catalog error: " + e.getMessage());
                    Log.w(TAG, "dbg catalog parse failed err=" + e.getClass().getSimpleName());
                }
            });
        });
    }

    private String fetchCatalog() {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(CATALOG_URL).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            if (conn.getResponseCode() == 200) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) sb.append(line);
                }
                records.edit().putString("catalog_cache", sb.toString()).apply();
                Log.d(TAG, "dbg catalog fetched bytes=" + sb.length());
                return sb.toString();
            }
        } catch (Exception e) {
            Log.w(TAG, "dbg catalog fetch failed err=" + e.getClass().getSimpleName());
        }
        String cached = records.getString("catalog_cache", null);
        if (cached != null) return cached;
        try (InputStream in = getAssets().open("catalog.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "{\"entries\":[]}";
        }
    }

    private void parseCatalog(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray array = root.getJSONArray("entries");
        entries.clear();
        for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.getJSONObject(i);
            Entry e = new Entry();
            e.id = o.getString("id");
            e.name = o.optString("name", e.id);
            e.pkg = o.optString("package", "");
            e.versionName = o.optString("versionName", "");
            e.versionCode = o.optLong("versionCode", 0);
            e.url = o.getString("url");
            e.sha256 = o.optString("sha256", "");
            e.size = o.optLong("size", 0);
            e.kind = o.optString("kind", "host");
            e.systemInstall = o.optBoolean("systemInstall", false);
            // Component builds for newer hosts declare minSdk above
            // older hosts; use the Android 11 variant there.
            if (Build.VERSION.SDK_INT < 33 && o.has("url11")) {
                e.versionName = o.optString("versionName11", e.versionName);
                e.versionCode = o.optLong("versionCode11", e.versionCode);
                e.url = o.getString("url11");
                e.sha256 = o.optString("sha256_11", e.sha256);
                e.size = o.optLong("size11", e.size);
            }
            e.fileName = e.id + ".apk";
            entries.add(e);
        }
        Log.d(TAG, "dbg catalog entries=" + entries.size());
    }

    private long hostVersionCode(String pkg) {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(pkg, 0);
            return info.getLongVersionCode();
        } catch (Exception e) {
            return -1;
        }
    }

    private void refreshStatuses() {
        for (Entry e : entries) {
            if (e.progress >= 0) continue;
            if ("space".equals(e.kind)) {
                long installed = records.getLong("installed_" + e.id, -1);
                e.status = installed < 0 ? "not in space"
                        : installed >= e.versionCode ? "in space " + e.versionName
                        : "update available";
            } else {
                long host = hostVersionCode(e.pkg);
                String seenSha = records.getString("installed_sha_" + e.id, "");
                e.status = host < 0 ? "not installed"
                        : host < e.versionCode ? "update available"
                        : !seenSha.isEmpty() && !seenSha.equals(e.sha256) ? "update available"
                        : "installed";
            }
        }
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void applySpaceQuery(String spacePackages) {
        try {
            JSONArray array = new JSONArray(spacePackages);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                String pkg = o.getString("package");
                boolean installed = o.optBoolean("installed", false);
                for (Entry e : entries) {
                    if ("space".equals(e.kind) && e.pkg.equals(pkg)) {
                        if (installed && records.getLong("installed_" + e.id, -1) < 0) {
                            records.edit().putLong("installed_" + e.id, e.versionCode).apply();
                        }
                        if (!installed) {
                            records.edit().remove("installed_" + e.id).apply();
                        }
                    }
                }
            }
            refreshStatuses();
            toast("Space check done");
        } catch (Exception e) {
            Log.w(TAG, "dbg space query apply failed err=" + e.getClass().getSimpleName());
        }
    }

    private boolean vgbPresent() {
        return hostVersionCode(VGB_PKG) >= 0;
    }

    private void querySpace() {
        if (!vgbPresent() || entries.isEmpty()) return;
        StringBuilder packages = new StringBuilder();
        for (Entry e : entries) {
            if ("space".equals(e.kind)) {
                if (packages.length() > 0) packages.append(',');
                packages.append(e.pkg);
            }
        }
        if (packages.length() == 0) return;
        Intent intent = new Intent("top.niunaijun.blackbox.action.QUERY_SPACE");
        intent.setClassName(VGB_PKG, FEED_ACTIVITY);
        intent.putExtra("userId", 0);
        intent.putExtra("packages", packages.toString());
        intent.putExtra("replyPackage", getPackageName());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Log.w(TAG, "dbg space query launch failed err=" + e.getClass().getSimpleName());
        }
    }

    private void setRemoteLogLink() {
        String url = logLinkInput.getText().toString().trim();
        records.edit().putString("log_link", url).apply();
        if (!vgbPresent()) {
            toast("VGB not installed yet; link saved");
            return;
        }
        Intent intent = new Intent("top.niunaijun.blackbox.action.SET_REMOTE_LOG");
        intent.setClassName(VGB_PKG, FEED_ACTIVITY);
        intent.putExtra("url", url);
        intent.putExtra("entryId", "remote_log");
        intent.putExtra("replyPackage", getPackageName());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private void onEntryAction(Entry entry) {
        if ("space".equals(entry.kind) && !vgbPresent()) {
            toast("Install VGB first");
            return;
        }
        entry.progress = 0;
        entry.status = "downloading";
        adapter.notifyDataSetChanged();
        File dest = new File(new File(getCacheDir(), "downloads"), entry.fileName);
        engine.download(entry.url, dest, entry.sha256, new DownloadEngine.Listener() {
            @Override
            public void onProgress(long done, long total) {
                int pct = total > 0 ? (int) (done * 100 / total) : 0;
                if (pct != entry.progress) {
                    entry.progress = pct;
                    runOnUiThread(() -> adapter.notifyDataSetChanged());
                }
            }

            @Override
            public void onDone(File file) {
                runOnUiThread(() -> installEntry(entry, file));
            }

            @Override
            public void onError(String error) {
                entry.progress = -1;
                entry.status = "download failed: " + error;
                runOnUiThread(() -> adapter.notifyDataSetChanged());
            }
        });
    }

    private Uri shareUri(File file) {
        return Uri.parse("content://top.niunaijun.blackbox.installer.files/" + file.getName());
    }

    private void installEntry(Entry entry, File file) {
        Log.d(TAG, "dbg install entry=" + entry.id + " kind=" + entry.kind);
        if ("space".equals(entry.kind)) {
            Intent intent = new Intent("top.niunaijun.blackbox.action.INSTALL_TO_SPACE");
            intent.setClassName(VGB_PKG, FEED_ACTIVITY);
            intent.setDataAndType(shareUri(file), "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra("userId", 0);
            intent.putExtra("systemInstall", entry.systemInstall);
            intent.putExtra("entryId", entry.id);
            intent.putExtra("replyPackage", getPackageName());
            entry.status = "installing into space";
            adapter.notifyDataSetChanged();
            startActivity(intent);
            return;
        }
        entry.progress = -1;
        records.edit().putString("installed_sha_" + entry.id, entry.sha256).apply();
        if (Build.VERSION.SDK_INT >= 26
                && !getPackageManager().canRequestPackageInstalls()) {
            toast("Allow installs from this app, then tap again");
            Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            startActivity(settings);
            entry.status = "waiting install permission";
            adapter.notifyDataSetChanged();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(shareUri(file), "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        entry.status = "installing";
        adapter.notifyDataSetChanged();
        startActivity(intent);
    }

    private final class EntryAdapter extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Entry getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Entry e = getItem(position);
            LinearLayout row;
            TextView title;
            TextView detail;
            ProgressBar bar;
            Button action;
            if (convertView == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(8), dp(8), dp(8), dp(8));
                LinearLayout top = new LinearLayout(MainActivity.this);
                LinearLayout texts = new LinearLayout(MainActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                title = new TextView(MainActivity.this);
                title.setTextSize(16);
                title.setTag("title");
                detail = new TextView(MainActivity.this);
                detail.setTag("detail");
                texts.addView(title);
                texts.addView(detail);
                top.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
                action = new Button(MainActivity.this);
                action.setTag("action");
                top.addView(action);
                row.addView(top);
                bar = new ProgressBar(MainActivity.this, null,
                        android.R.attr.progressBarStyleHorizontal);
                bar.setTag("bar");
                bar.setMax(100);
                row.addView(bar);
            } else {
                row = (LinearLayout) convertView;
                title = row.findViewWithTag("title");
                detail = row.findViewWithTag("detail");
                bar = row.findViewWithTag("bar");
                action = row.findViewWithTag("action");
            }
            title.setText(e.name);
            String sizeText = e.size > 0
                    ? String.format(Locale.US, " %.1f MB", e.size / 1048576.0) : "";
            detail.setText(e.pkg + "  " + e.versionName + sizeText + "\n" + e.status
                    + (e.progress >= 0 ? " " + e.progress + "%" : ""));
            bar.setVisibility(e.progress >= 0 ? View.VISIBLE : View.GONE);
            bar.setProgress(Math.max(0, e.progress));
            action.setText(e.status != null && e.status.startsWith("update") ? "Update"
                    : e.progress >= 0 ? "..." : "Download");
            action.setEnabled(e.progress < 0);
            action.setOnClickListener(v -> onEntryAction(e));
            return row;
        }
    }
}
