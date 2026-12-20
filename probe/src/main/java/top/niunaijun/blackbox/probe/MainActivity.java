package top.niunaijun.blackbox.probe;

import android.accounts.AccountManager;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Process;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.widget.TextView;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Device info report: collects standard public API answers into probe.json. */
public class MainActivity extends Activity {
    private static final String TAG = "ProbeResult";

    private interface Getter { Object get() throws Exception; }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("collecting...");
        setContentView(tv);
        new Thread(() -> {
            String status;
            try {
                Log.d(TAG, "dbg collect start pkg=" + getPackageName());
                JSONObject root = collect();
                String json = root.toString(2);
                File out = new File(getFilesDir(), "probe.json");
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(json.getBytes(StandardCharsets.UTF_8));
                }
                Log.d(TAG, "dbg collect wrote " + out.getAbsolutePath() + " bytes=" + json.length());
                // Log in chunks so the full report can be read back from logcat.
                for (int i = 0; i < json.length(); i += 3000) {
                    Log.i(TAG, "chunk " + (i / 3000) + " " + json.substring(i, Math.min(json.length(), i + 3000)));
                }
                Log.i(TAG, "done bytes=" + json.length());
                status = "done: " + out.getAbsolutePath()
                        + " marker=" + moduleMarker();
            } catch (Exception e) {
                Log.e(TAG, "dbg collect failed", e);
                status = "failed: " + e.getClass().getSimpleName();
            }
            final String s = status;
            runOnUiThread(() -> tv.setText(s));
        }).start();
    }

    /** Marker answer; a loaded module may change the value. */
    public String moduleMarker() {
        return "off";
    }

    private JSONObject collect() throws Exception {
        JSONObject root = new JSONObject();
        root.put("build", buildSection());
        root.put("props", propsSection());
        root.put("identity", identitySection());
        root.put("services", servicesSection());
        root.put("files", filesSection());
        return root;
    }

    private void put(JSONObject o, String key, Getter g) {
        try {
            Object v = g.get();
            o.put(key, v == null ? JSONObject.NULL : v);
        } catch (Exception e) {
            try { o.put(key, "error:" + e.getClass().getSimpleName()); } catch (Exception ignored) {}
        }
    }

    private JSONObject buildSection() throws Exception {
        JSONObject o = new JSONObject();
        put(o, "BRAND", () -> Build.BRAND);
        put(o, "MODEL", () -> Build.MODEL);
        put(o, "DEVICE", () -> Build.DEVICE);
        put(o, "PRODUCT", () -> Build.PRODUCT);
        put(o, "MANUFACTURER", () -> Build.MANUFACTURER);
        put(o, "FINGERPRINT", () -> Build.FINGERPRINT);
        put(o, "TAGS", () -> Build.TAGS);
        put(o, "TYPE", () -> Build.TYPE);
        put(o, "SDK_INT", () -> Build.VERSION.SDK_INT);
        put(o, "RELEASE", () -> Build.VERSION.RELEASE);
        put(o, "SECURITY_PATCH", () -> Build.VERSION.SECURITY_PATCH);
        put(o, "SUPPORTED_ABIS", () -> new JSONArray(Arrays.asList(Build.SUPPORTED_ABIS)));
        put(o, "HARDWARE", () -> Build.HARDWARE);
        put(o, "BOARD", () -> Build.BOARD);
        put(o, "BOOTLOADER", () -> Build.BOOTLOADER);
        put(o, "ID", () -> Build.ID);
        put(o, "DISPLAY", () -> Build.DISPLAY);
        put(o, "TIME", () -> Build.TIME);
        return o;
    }

    private String sysProp(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method m = c.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return v == null || ((String) v).isEmpty() ? null : (String) v;
        } catch (Exception e) {
            return "error:" + e.getClass().getSimpleName();
        }
    }

    private JSONObject propsSection() throws Exception {
        String[] keys = {
            "ro.build.fingerprint", "ro.build.id", "ro.build.display.id", "ro.build.type",
            "ro.build.tags", "ro.build.version.sdk", "ro.build.version.release",
            "ro.build.version.security_patch", "ro.build.date.utc",
            "ro.product.brand", "ro.product.model", "ro.product.device", "ro.product.name",
            "ro.product.manufacturer", "ro.product.board", "ro.product.cpu.abi",
            "ro.product.cpu.abilist", "ro.hardware", "ro.boot.hardware",
            "ro.boot.verifiedbootstate", "ro.boot.flash.locked", "ro.boot.vbmeta.device_state",
            "ro.serialno", "ro.boot.serialno"
        };
        JSONObject o = new JSONObject();
        for (String k : keys) {
            String v = sysProp(k);
            // Serial-like values: only presence and length.
            if (k.contains("serialno") && v != null && !v.startsWith("error:")) {
                o.put(k, "present:len=" + v.length());
            } else {
                o.put(k, v == null ? JSONObject.NULL : v);
            }
        }
        return o;
    }

    private boolean writeReadCheck(File dir) throws Exception {
        if (dir == null) return false;
        File f = new File(dir, "probe_write_check.txt");
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write("probe-ok".getBytes(StandardCharsets.UTF_8));
        }
        byte[] buf = new byte[16];
        int n;
        try (FileInputStream fis = new FileInputStream(f)) {
            n = fis.read(buf);
        }
        return "probe-ok".equals(new String(buf, 0, n, StandardCharsets.UTF_8));
    }

    private JSONObject identitySection() throws Exception {
        JSONObject o = new JSONObject();
        put(o, "packageName", this::getPackageName);
        put(o, "moduleMarker", this::moduleMarker);
        put(o, "uid", Process::myUid);
        put(o, "aiUid", () -> getApplicationInfo().uid);
        put(o, "pid", Process::myPid);
        put(o, "processName", () -> {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                if (p.pid == Process.myPid()) return p.processName;
            }
            return null;
        });
        put(o, "cmdline", () -> readFirstLine("/proc/self/cmdline").replace('\0', ' ').trim());
        put(o, "installer", () -> getPackageManager().getInstallerPackageName(getPackageName()));
        put(o, "installSourceInstalling", () -> Build.VERSION.SDK_INT < 30 ? "unavailable:sdk<30"
                : getPackageManager().getInstallSourceInfo(getPackageName()).getInstallingPackageName());
        put(o, "installSourceInitiating", () -> Build.VERSION.SDK_INT < 30 ? "unavailable:sdk<30"
                : getPackageManager().getInstallSourceInfo(getPackageName()).getInitiatingPackageName());
        put(o, "installSourceOriginating", () -> Build.VERSION.SDK_INT < 30 ? "unavailable:sdk<30"
                : getPackageManager().getInstallSourceInfo(getPackageName()).getOriginatingPackageName());
        ApplicationInfo ai = getApplicationInfo();
        put(o, "sourceDir", () -> ai.sourceDir);
        put(o, "dataDir", () -> ai.dataDir);
        put(o, "nativeLibraryDir", () -> ai.nativeLibraryDir);
        put(o, "targetSdk", () -> ai.targetSdkVersion);
        put(o, "minSdk", () -> ai.minSdkVersion);
        return o;
    }

    private JSONObject packageSummary(String pkg) {
        JSONObject o = new JSONObject();
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            o.put("present", true);
            o.put("versionName", pi.versionName == null ? JSONObject.NULL : pi.versionName);
            o.put("versionCode", pi.getLongVersionCode());
            Signature[] sigs = pi.signingInfo == null ? null : pi.signingInfo.getApkContentsSigners();
            if (sigs != null && sigs.length > 0) {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 8; i++) sb.append(String.format("%02x", digest[i]));
                o.put("signerSha256Prefix", sb.toString());
            } else {
                o.put("signerSha256Prefix", JSONObject.NULL);
            }
            if (pi.signingInfo != null) {
                o.put("hasMultipleSigners", pi.signingInfo.hasMultipleSigners());
                o.put("hasPastSigningCertificates",
                        pi.signingInfo.hasPastSigningCertificates());
                Signature[] history = pi.signingInfo.getSigningCertificateHistory();
                StringBuilder hb = new StringBuilder();
                if (history != null) {
                    for (Signature sig : history) {
                        byte[] d = MessageDigest.getInstance("SHA-256")
                                .digest(sig.toByteArray());
                        if (hb.length() > 0) hb.append(",");
                        for (int i = 0; i < 8; i++) hb.append(String.format("%02x", d[i]));
                    }
                }
                o.put("historyCount", history == null ? -1 : history.length);
                o.put("historySha256Prefixes", hb.toString());
            }
            PackageInfo legacy = getPackageManager()
                    .getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            o.put("legacySignatureCount",
                    legacy.signatures == null ? -1 : legacy.signatures.length);
            if (legacy.signatures != null && legacy.signatures.length > 0) {
                byte[] d = MessageDigest.getInstance("SHA-256")
                        .digest(legacy.signatures[0].toByteArray());
                StringBuilder lb = new StringBuilder();
                for (int i = 0; i < 8; i++) lb.append(String.format("%02x", d[i]));
                o.put("legacySignerSha256Prefix", lb.toString());
                o.put("legacySignerBytes", legacy.signatures[0].toByteArray().length);
            }
            if (pi.applicationInfo != null) {
                o.put("appFlags", pi.applicationInfo.flags);
                o.put("appUid", pi.applicationInfo.uid);
            }
        } catch (PackageManager.NameNotFoundException e) {
            try { o.put("present", false); } catch (Exception ignored) {}
        } catch (Exception e) {
            try { o.put("present", "error:" + e.getClass().getSimpleName()); } catch (Exception ignored) {}
        }
        return o;
    }

    private JSONObject servicesSection() throws Exception {
        JSONObject o = new JSONObject();
        o.put("ownPackage", packageSummary(getPackageName()));
        o.put("gmsPackage", packageSummary("com.google.android.gms"));
        o.put("gsfPackage", packageSummary("com.google.android.gsf"));
        o.put("vendingPackage", packageSummary("com.android.vending"));
        JSONObject gms = new JSONObject();
        put(gms, "availabilityCode", () -> GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(this));
        put(gms, "availabilityName", () -> ConnectionResult.class.getSimpleName() + ":"
                + GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this));
        put(gms, "locationClient", () -> LocationServices.getFusedLocationProviderClient(this) != null
                ? "created" : "null");
        put(gms, "verifierPublicSigned", () -> com.google.android.gms.common
                .GoogleSignatureVerifier.getInstance(this)
                .isGooglePublicSignedPackage(getPackageManager()
                        .getPackageInfo("com.google.android.gms",
                                PackageManager.GET_SIGNATURES)));
        put(gms, "verifierOrPlatformSigned", () -> com.google.android.gms.common
                .GoogleSignatureVerifier.getInstance(this)
                .isPackageGoogleSigned("com.google.android.gms"));
        put(gms, "dynamiteCertificates", () -> {
            try {
                com.google.android.gms.dynamite.DynamiteModule module =
                        com.google.android.gms.dynamite.DynamiteModule.load(this,
                                com.google.android.gms.dynamite.DynamiteModule
                                        .PREFER_HIGHEST_OR_LOCAL_VERSION_NO_FORCE_STAGING,
                                "com.google.android.gms.googlecertificates");
                Object impl = module.instantiate(
                        "com.google.android.gms.common.GoogleCertificatesImpl");
                return "loaded:" + impl.getClass().getName();
            } catch (Throwable t) {
                return "error:" + t.getClass().getSimpleName() + ":" + t.getMessage();
            }
        });
        put(gms, "gmsPackageContext", () -> {
            try {
                android.content.Context ctx = createPackageContext(
                        "com.google.android.gms",
                        android.content.Context.CONTEXT_INCLUDE_CODE
                                | android.content.Context.CONTEXT_IGNORE_SECURITY);
                String loader = String.valueOf(ctx.getClassLoader());
                String impl;
                try {
                    Class<?> c = ctx.getClassLoader().loadClass(
                            "com.google.android.gms.chimera.container.DynamiteLoaderImpl");
                    impl = "loaded:" + c.getName();
                } catch (Throwable t) {
                    impl = "error:" + t.getClass().getSimpleName() + ":" + t.getMessage();
                }
                return ctx.getPackageName() + " loader=" + loader + " impl=" + impl
                        + " sourceDir=" + ctx.getApplicationInfo().sourceDir;
            } catch (Throwable t) {
                StringBuilder sb = new StringBuilder("error:")
                        .append(t.getClass().getSimpleName());
                StackTraceElement[] st = t.getStackTrace();
                for (int i = 0; i < Math.min(6, st.length); i++) {
                    sb.append(" @").append(st[i].getClassName())
                            .append(".").append(st[i].getMethodName())
                            .append(":").append(st[i].getLineNumber());
                }
                return sb.toString();
            }
        });
        put(gms, "chimeraProvider", () -> {
            android.content.pm.ProviderInfo pi = getPackageManager()
                    .resolveContentProvider("com.google.android.gms.chimera", 0);
            return pi == null ? "null" : pi.packageName + "/" + pi.name
                    + " flags=" + (pi.applicationInfo == null ? -1
                            : pi.applicationInfo.flags);
        });
        put(gms, "availabilityLight", () -> com.google.android.gms.common
                .GoogleApiAvailabilityLight.getInstance()
                .isGooglePlayServicesAvailable(this, 10000000));
        put(gms, "googleAccountTypePresent", () -> {
            for (android.accounts.AuthenticatorDescription d
                    : AccountManager.get(this).getAuthenticatorTypes()) {
                if ("com.google".equals(d.type)) return true;
            }
            return false;
        });
        put(gms, "pushTokenRequest", () -> {
            // Registration interface call only, with a placeholder sender id;
            // no account is bound and no message is sent.
            if (FirebaseApp.getApps(this).isEmpty()) {
                FirebaseOptions options = new FirebaseOptions.Builder()
                        .setApplicationId("1:1234567890:android:probe")
                        .setApiKey("AIzaSyDUMMYDUMMYDUMMYDUMMYDUMMYDUMMYDUM")
                        .setProjectId("probe-placeholder")
                        .setGcmSenderId("1234567890")
                        .build();
                FirebaseApp.initializeApp(this, options);
            }
            try {
                String token = Tasks.await(FirebaseMessaging.getInstance().getToken(),
                        20, java.util.concurrent.TimeUnit.SECONDS);
                return token == null ? "null" : "received:len=" + token.length();
            } catch (Exception e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                return "error:" + cause.getClass().getSimpleName() + ":" + cause.getMessage();
            }
        });
        o.put("gms", gms);
        put(o, "networkFetch", () -> {
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                    new java.net.URL("https://f-droid.org/").openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            int code = conn.getResponseCode();
            int bytes = 0;
            try (java.io.InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bytes += n;
                    if (bytes > 65536) break;
                }
            }
            return "code=" + code + " bytes>=" + bytes;
        });
        put(o, "loaderResources", () -> {
            ClassLoader loader = getClassLoader();
            JSONObject r = new JSONObject();
            r.put("loaderClass", loader == null ? "null"
                    : loader.getClass().getName());
            r.put("parentClass", loader == null || loader.getParent() == null
                    ? "null" : loader.getParent().getClass().getName());
            r.put("ownIconDrawable", getApplicationInfo().loadIcon(
                    getPackageManager()) != null);
            return r;
        });
        put(o, "imageChain", () -> {
            JSONObject r = new JSONObject();
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                    new java.net.URL("https://www.google.com/images/branding/googlelogo/2x/googlelogo_color_272x92dp.png")
                            .openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "probe-image-check");
            r.put("httpCode", conn.getResponseCode());
            r.put("contentType", String.valueOf(conn.getContentType()));
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    data.write(buf, 0, n);
                }
            }
            byte[] bytes = data.toByteArray();
            r.put("bytes", bytes.length);
            android.graphics.Bitmap bitmap =
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            r.put("decoded", bitmap != null);
            if (bitmap != null) {
                r.put("width", bitmap.getWidth());
                r.put("height", bitmap.getHeight());
                final android.widget.ImageView[] holder = new android.widget.ImageView[1];
                java.util.concurrent.CountDownLatch latch =
                        new java.util.concurrent.CountDownLatch(1);
                runOnUiThread(() -> {
                    android.widget.ImageView view = new android.widget.ImageView(this);
                    view.setImageBitmap(bitmap);
                    view.measure(
                            android.view.View.MeasureSpec.makeMeasureSpec(200,
                                    android.view.View.MeasureSpec.EXACTLY),
                            android.view.View.MeasureSpec.makeMeasureSpec(200,
                                    android.view.View.MeasureSpec.EXACTLY));
                    view.layout(0, 0, 200, 200);
                    holder[0] = view;
                    latch.countDown();
                });
                latch.await(5, java.util.concurrent.TimeUnit.SECONDS);
                r.put("imageViewDrawable", holder[0] != null
                        && holder[0].getDrawable() != null);
                r.put("imageViewIntrinsic", holder[0] == null
                        || holder[0].getDrawable() == null ? -1
                        : holder[0].getDrawable().getIntrinsicWidth());
            }
            java.io.File cacheFile = new java.io.File(getCacheDir(), "image-check.png");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(cacheFile)) {
                fos.write(bytes);
            }
            r.put("cacheRoundTrip", cacheFile.length() == bytes.length);
            r.put("resourceDrawable", getResources().getDrawable(
                    android.R.drawable.ic_dialog_info, getTheme()) != null);
            Log.d(TAG, "dbg imageChain " + r);
            return r;
        });
        put(o, "dnsAndOkHttp", () -> {
            JSONObject r = new JSONObject();
            try {
                java.net.InetAddress[] addrs =
                        java.net.InetAddress.getAllByName("f-droid.org");
                r.put("dnsCount", addrs.length);
                r.put("dnsFirst", addrs.length > 0 ? addrs[0].getHostAddress() : "none");
            } catch (Throwable t) {
                r.put("dnsError", t.getClass().getSimpleName() + ":" + t.getMessage());
            }
            try {
                okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
                        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                        .build();
                okhttp3.Request request = new okhttp3.Request.Builder()
                        .url("https://f-droid.org/repo/icons-640/org.fdroid.fdroid.2030000.png")
                        .build();
                try (okhttp3.Response response = client.newCall(request).execute()) {
                    r.put("okhttpCode", response.code());
                    r.put("okhttpBytes", response.body() == null ? -1
                            : response.body().bytes().length);
                }
            } catch (Throwable t) {
                r.put("okhttpError", t.getClass().getSimpleName() + ":" + t.getMessage());
            }
            Log.d(TAG, "dbg dnsAndOkHttp " + r);
            return r;
        });
        put(o, "diskJournal", () -> {
            JSONObject r = new JSONObject();
            java.io.File dir = new java.io.File(getCacheDir(), "journal-check");
            dir.mkdirs();
            java.io.File journal = new java.io.File(dir, "journal");
            java.io.File tmp = new java.io.File(dir, "journal.tmp");
            java.io.File entry = new java.io.File(dir, "entry.0");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(entry)) {
                fos.write(new byte[4096]);
                fos.getFD().sync();
            }
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                fos.write("journal\n1\n1\nCLEAN entry 4096\n".getBytes("UTF-8"));
                fos.getFD().sync();
            }
            r.put("entryBytes", entry.length());
            r.put("renameOk", tmp.renameTo(journal));
            r.put("journalBytes", journal.length());
            r.put("canonical", journal.getCanonicalPath());
            r.put("files", new JSONArray(java.util.Arrays.asList(
                    dir.list() == null ? new String[0] : dir.list())));
            Log.d(TAG, "dbg diskJournal " + r);
            return r;
        });
        put(o, "iconFetch", () -> {
            JSONObject r = new JSONObject();
            String[] urls = {
                "https://f-droid.org/repo/icons-640/org.fdroid.fdroid.2030000.png",
                "https://f-droid.org/repo/icons/org.fdroid.fdroid.2030000.png",
                "https://f-droid.org/repo/org.fdroid.fdroid/en-US/icon.png"
            };
            okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build();
            for (int i = 0; i < urls.length; i++) {
                try (okhttp3.Response response = client.newCall(
                        new okhttp3.Request.Builder().url(urls[i]).build()).execute()) {
                    byte[] body = response.body() == null ? new byte[0]
                            : response.body().bytes();
                    r.put("code" + i, response.code());
                    r.put("bytes" + i, body.length);
                    r.put("type" + i, String.valueOf(response.header("Content-Type")));
                } catch (Throwable t2) {
                    r.put("error" + i, t2.getClass().getSimpleName()
                            + ":" + t2.getMessage());
                }
            }
            Log.d(TAG, "dbg iconFetch " + r);
            return r;
        });
        put(o, "iconGate", () -> {
            JSONObject r = new JSONObject();
            PackageManager pm = getPackageManager();
            String[] pkgs = {"com.duckduckgo.mobile.android",
                    "org.fdroid.fdroid", getPackageName(),
                    "top.niunaijun.blackbox"};
            for (String pkg : pkgs) {
                JSONObject p = new JSONObject();
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    p.put("found", ai != null);
                    if (ai != null) {
                        p.put("iconRes", ai.icon);
                        p.put("sourceDir", String.valueOf(ai.sourceDir));
                        android.graphics.drawable.Drawable d =
                                ai.loadUnbadgedIcon(pm);
                        p.put("drawable", d == null ? "null"
                                : d.getClass().getSimpleName());
                        if (d != null) {
                            p.put("intrinsic", d.getIntrinsicWidth()
                                    + "x" + d.getIntrinsicHeight());
                            if (Build.VERSION.SDK_INT >= 30) {
                                p.put("isDefaultIcon",
                                        pm.isDefaultApplicationIcon(d));
                            }
                        }
                    }
                } catch (Throwable t) {
                    p.put("error", t.getClass().getSimpleName()
                            + ":" + t.getMessage());
                }
                r.put(pkg, p);
            }
            ConnectivityManager cm = (ConnectivityManager)
                    getSystemService(Context.CONNECTIVITY_SERVICE);
            JSONObject c = new JSONObject();
            Network active = cm.getActiveNetwork();
            c.put("activePresent", active != null);
            NetworkCapabilities caps = active == null ? null
                    : cm.getNetworkCapabilities(active);
            if (caps != null) {
                JSONArray capList = new JSONArray();
                for (int i = 0; i <= 30; i++) {
                    if (caps.hasCapability(i)) capList.put(i);
                }
                c.put("capabilities", capList);
                JSONArray tr = new JSONArray();
                for (int i = 0; i <= 9; i++) {
                    if (caps.hasTransport(i)) tr.put(i);
                }
                c.put("transports", tr);
                c.put("downKbps", caps.getLinkDownstreamBandwidthKbps());
                c.put("upKbps", caps.getLinkUpstreamBandwidthKbps());
            }
            c.put("metered", cm.isActiveNetworkMetered());
            try {
                c.put("restrictBackground", cm.getRestrictBackgroundStatus());
            } catch (Throwable t) {
                c.put("restrictBackgroundError",
                        t.getClass().getSimpleName() + ":" + t.getMessage());
            }
            try {
                android.net.ProxyInfo proxy = cm.getDefaultProxy();
                c.put("defaultProxy", proxy == null ? "null"
                        : proxy.getHost() + ":" + proxy.getPort());
            } catch (Throwable t) {
                c.put("defaultProxyError",
                        t.getClass().getSimpleName() + ":" + t.getMessage());
            }
            android.net.NetworkInfo ani = cm.getActiveNetworkInfo();
            c.put("activeInfo", ani == null ? "null"
                    : ani.getTypeName() + "/connected=" + ani.isConnected()
                    + "/available=" + ani.isAvailable()
                    + "/roaming=" + ani.isRoaming());
            c.put("allNetworks", cm.getAllNetworks().length);
            android.net.LinkProperties lp = active == null ? null
                    : cm.getLinkProperties(active);
            c.put("linkProps", lp == null ? "null"
                    : "iface=" + lp.getInterfaceName()
                    + " dns=" + lp.getDnsServers().size()
                    + " routes=" + lp.getRoutes().size());
            // Default-network callback delivery, as a state-flow style
            // consumer would observe it.
            java.util.List<String> events =
                    java.util.Collections.synchronizedList(
                            new java.util.ArrayList<>());
            ConnectivityManager.NetworkCallback callback =
                    new ConnectivityManager.NetworkCallback() {
                        @Override
                        public void onAvailable(Network network) {
                            events.add("available");
                        }

                        @Override
                        public void onCapabilitiesChanged(Network network,
                                NetworkCapabilities nc) {
                            events.add("caps internet="
                                    + nc.hasCapability(12)
                                    + " notMetered=" + nc.hasCapability(11)
                                    + " validated=" + nc.hasCapability(16));
                        }

                        @Override
                        public void onLost(Network network) {
                            events.add("lost");
                        }

                        @Override
                        public void onUnavailable() {
                            events.add("unavailable");
                        }

                        @Override
                        public void onBlockedStatusChanged(Network network,
                                boolean blocked) {
                            events.add("blocked=" + blocked);
                        }
                    };
            try {
                cm.registerDefaultNetworkCallback(callback);
                c.put("callbackRegistered", true);
            } catch (Throwable t) {
                c.put("callbackRegistered", "error:"
                        + t.getClass().getSimpleName() + ":" + t.getMessage());
            }
            Thread.sleep(3000);
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (Throwable ignored) {
            }
            c.put("callbackEvents", new JSONArray(events));
            r.put("connectivityDetail", c);
            JSONObject proxySel = new JSONObject();
            try {
                java.util.List<java.net.Proxy> selected =
                        java.net.ProxySelector.getDefault().select(
                                new java.net.URI("https://f-droid.org/"));
                JSONArray arr = new JSONArray();
                for (java.net.Proxy px : selected) {
                    arr.put(px.type() + ":" + px.address());
                }
                proxySel.put("selected", arr);
            } catch (Throwable t) {
                proxySel.put("error", t.getClass().getSimpleName()
                        + ":" + t.getMessage());
            }
            for (String key : new String[]{"http.proxyHost", "http.proxyPort",
                    "https.proxyHost", "https.proxyPort"}) {
                proxySel.put(key, String.valueOf(System.getProperty(key)));
            }
            r.put("proxySelector", proxySel);
            android.os.StatFs statFs =
                    new android.os.StatFs(getCacheDir().getAbsolutePath());
            JSONObject sf = new JSONObject();
            sf.put("totalBytes", statFs.getTotalBytes());
            sf.put("availableBytes", statFs.getAvailableBytes());
            sf.put("cacheDir", getCacheDir().getAbsolutePath());
            sf.put("cacheWritable", getCacheDir().canWrite());
            r.put("statFs", sf);
            android.os.PowerManager power = (android.os.PowerManager)
                    getSystemService(Context.POWER_SERVICE);
            JSONObject pw = new JSONObject();
            pw.put("powerSave", power.isPowerSaveMode());
            pw.put("deviceIdle", power.isDeviceIdleMode());
            pw.put("interactive", power.isInteractive());
            r.put("power", pw);
            Log.d(TAG, "dbg iconGate " + r);
            return r;
        });
        put(o, "coilGate", () -> {
            JSONObject r = new JSONObject();
            r.put("appContextClass",
                    getApplicationContext().getClass().getName());
            r.put("activityApplicationClass",
                    getApplication() == null ? "null"
                            : getApplication().getClass().getName());
            r.put("appContextIsActivityApplication",
                    getApplicationContext() == getApplication());
            r.put("probeAppOnCreateCount", ProbeApp.onCreateCount);
            Object singleton = coil3.SingletonImageLoader.get(this);
            r.put("singletonLoaderClass", singleton.getClass().getName());
            r.put("probeAppFactoryCount", ProbeApp.factoryCount);
            r.put("singletonSameViaAppContext",
                    coil3.SingletonImageLoader.get(getApplicationContext())
                            == singleton);
            r.put("activityCacheDir", getCacheDir().getAbsolutePath());
            r.put("appContextCacheDir",
                    getApplicationContext().getCacheDir().getAbsolutePath());
            r.put("appContextFilesDir",
                    getApplicationContext().getFilesDir().getAbsolutePath());
            r.put("appContextDataDir",
                    getApplicationContext().getDataDir().getAbsolutePath());
            r.put("appContextPackage",
                    getApplicationContext().getPackageName());
            JSONArray chain = new JSONArray();
            android.content.Context ctx = this;
            while (ctx instanceof android.content.ContextWrapper) {
                chain.put(ctx.getClass().getName());
                ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
                if (ctx == null) break;
            }
            if (ctx != null) chain.put(ctx.getClass().getName());
            r.put("baseChain", chain);
            ClassLoader tccl = Thread.currentThread().getContextClassLoader();
            r.put("tcclClass", tccl == null ? "null" : tccl.getClass().getName());
            try {
                r.put("tcclOwnClassSame", tccl != null
                        && tccl.loadClass(MainActivity.class.getName())
                                == MainActivity.class);
            } catch (Throwable t) {
                r.put("tcclOwnClassSame", "error:" + t.getClass().getSimpleName());
            }
            for (String svc : new String[]{
                    "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory",
                    "META-INF/services/org.slf4j.spi.SLF4JServiceProvider"}) {
                try {
                    java.util.Enumeration<java.net.URL> urls =
                            tccl == null ? null : tccl.getResources(svc);
                    int n = 0;
                    while (urls != null && urls.hasMoreElements()) {
                        urls.nextElement();
                        n++;
                    }
                    r.put("res:" + svc.substring(18), n);
                } catch (Throwable t) {
                    r.put("res:" + svc.substring(18),
                            "error:" + t.getClass().getSimpleName());
                }
            }
            // Coil3 load of a real icon URL through the default registry
            // (network fetcher + decoders) with an explicit disk cache
            // under cacheDir/coilprobe, mirroring a typical app setup.
            java.io.File coilDir = new java.io.File(
                    getApplicationContext().getCacheDir(), "coilprobe");
            r.put("coilDir", coilDir.getAbsolutePath());
            coil3.ImageLoader.Builder builder =
                    new coil3.ImageLoader.Builder(getApplicationContext())
                            .logger(new coil3.util.DebugLogger(
                                    coil3.util.Logger.Level.Debug));
            try {
                coil3.disk.DiskCache.Builder diskBuilder =
                        new coil3.disk.DiskCache.Builder();
                coil3.disk.DiskCacheKt.directory(diskBuilder, coilDir);
                builder.diskCache(diskBuilder
                        .maxSizeBytes(10L * 1024 * 1024)
                        .build());
                r.put("explicitDiskCache", true);
            } catch (Throwable t) {
                r.put("explicitDiskCacheError",
                        t.getClass().getName() + ":" + t.getMessage());
            }
            coil3.ImageLoader loader = builder.build();
            String url = "https://f-droid.org/repo/org.fdroid.fdroid/en-US/icon.png";
            for (int round = 0; round < 2; round++) {
                final String[] outcome = {"timeout"};
                java.util.concurrent.CountDownLatch latch =
                        new java.util.concurrent.CountDownLatch(1);
                coil3.request.ImageRequest request =
                        new coil3.request.ImageRequest.Builder(
                                getApplicationContext())
                                .data(url)
                                .listener(new coil3.request.ImageRequest.Listener() {
                                    @Override
                                    public void onError(
                                            coil3.request.ImageRequest req,
                                            coil3.request.ErrorResult result) {
                                        Throwable t = result.getThrowable();
                                        StringBuilder sb = new StringBuilder();
                                        while (t != null) {
                                            sb.append(t.getClass().getName())
                                                    .append(":")
                                                    .append(t.getMessage())
                                                    .append(" <- ");
                                            t = t.getCause();
                                        }
                                        outcome[0] = "error:" + sb;
                                        latch.countDown();
                                    }

                                    @Override
                                    public void onSuccess(
                                            coil3.request.ImageRequest req,
                                            coil3.request.SuccessResult result) {
                                        outcome[0] = "success source="
                                                + result.getDataSource()
                                                + " image="
                                                + result.getImage()
                                                        .getClass().getSimpleName();
                                        latch.countDown();
                                    }
                                })
                                .build();
                loader.enqueue(request);
                latch.await(25, java.util.concurrent.TimeUnit.SECONDS);
                r.put("coilLoad" + round, outcome[0]);
            }
            JSONArray files = new JSONArray();
            java.io.File[] listed = coilDir.listFiles();
            if (listed != null) {
                for (java.io.File f : listed) {
                    files.put(f.getName() + ":" + f.length());
                }
            }
            r.put("coilDirFiles", files);
            Log.d(TAG, "dbg coilGate " + r);
            return r;
        });
        put(o, "spaceMarker", () -> {
            JSONObject r = new JSONObject();
            java.io.File marker = new java.io.File(getFilesDir(), "space-marker.txt");
            String existing = "none";
            if (marker.isFile()) {
                byte[] buf = new byte[(int) marker.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(marker)) {
                    int n = in.read(buf);
                    existing = new String(buf, 0, Math.max(n, 0), "UTF-8").trim();
                }
            }
            r.put("existing", existing);
            String value = getApplicationInfo().dataDir;
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(marker)) {
                out.write(value.getBytes("UTF-8"));
            }
            r.put("written", value);
            return r;
        });
        put(o, "accountTypes", () -> {
            AccountManager am = AccountManager.get(this);
            JSONArray arr = new JSONArray();
            for (android.accounts.AuthenticatorDescription d : am.getAuthenticatorTypes()) arr.put(d.type);
            return arr;
        });
        JSONObject tel = new JSONObject();
        TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        put(tel, "networkOperatorName", tm::getNetworkOperatorName);
        put(tel, "networkOperator", tm::getNetworkOperator);
        put(tel, "simState", tm::getSimState);
        put(tel, "phoneType", tm::getPhoneType);
        put(tel, "simOperatorName", tm::getSimOperatorName);
        o.put("telephony", tel);
        JSONObject wifi = new JSONObject();
        put(wifi, "connection", () -> {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wm.getConnectionInfo();
            JSONObject w = new JSONObject();
            w.put("ssidPresent", info != null && info.getSSID() != null && !"<unknown ssid>".equals(info.getSSID()));
            w.put("rssi", info == null ? JSONObject.NULL : info.getRssi());
            w.put("linkSpeed", info == null ? JSONObject.NULL : info.getLinkSpeed());
            w.put("wifiEnabled", wm.isWifiEnabled());
            return w;
        });
        o.put("wifi", wifi);
        put(o, "locationProviders", () -> {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            return new JSONArray(lm.getAllProviders());
        });
        put(o, "sensorTypes", () -> {
            SensorManager sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            JSONArray arr = new JSONArray();
            for (Sensor s : sm.getSensorList(Sensor.TYPE_ALL)) arr.put(s.getType());
            return arr;
        });
        JSONObject notif = new JSONObject();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        put(notif, "areNotificationsEnabled", nm::areNotificationsEnabled);
        put(notif, "channelCount", () -> nm.getNotificationChannels().size());
        put(notif, "importance", nm::getImportance);
        o.put("notifications", notif);
        put(o, "clipboardReadable", () -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData cd = cm.getPrimaryClip();
            return cd != null && cd.getItemCount() > 0;
        });
        JSONObject settings = new JSONObject();
        put(settings, "androidId", () -> {
            String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
            return id == null ? "empty" : "present:len=" + id.length();
        });
        put(settings, "globalAdbEnabled", () -> Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, -1));
        put(settings, "globalDevelopmentSettings", () -> Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, -1));
        put(settings, "globalDeviceName", () -> Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME));
        o.put("settings", settings);
        JSONObject display = new JSONObject();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        put(display, "widthPixels", () -> dm.widthPixels);
        put(display, "heightPixels", () -> dm.heightPixels);
        put(display, "densityDpi", () -> dm.densityDpi);
        put(display, "density", () -> (double) dm.density);
        o.put("display", display);
        put(o, "locale", () -> Locale.getDefault().toLanguageTag());
        put(o, "timeZone", () -> TimeZone.getDefault().getID());
        JSONObject conn = new JSONObject();
        put(conn, "transports", () -> {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return "none";
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null) return "unknown";
            JSONArray arr = new JSONArray();
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) arr.put("wifi");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) arr.put("cellular");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) arr.put("ethernet");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) arr.put("vpn");
            return arr;
        });
        o.put("connectivity", conn);
        JSONObject battery = new JSONObject();
        put(battery, "level", () -> {
            Intent i = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return null;
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            return scale > 0 ? level * 100 / scale : level;
        });
        put(battery, "status", () -> {
            Intent i = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            return i == null ? null : i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        });
        o.put("battery", battery);
        JSONObject lock = new JSONObject();
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        put(lock, "isKeyguardLocked", km::isKeyguardLocked);
        put(lock, "isDeviceSecure", km::isDeviceSecure);
        o.put("keyguard", lock);
        put(o, "biometric", () -> {
            if (Build.VERSION.SDK_INT < 29) return "unavailable:sdk<29";
            Object bm = getSystemService("biometric");
            if (bm == null) return "unavailable:no-service";
            Method m = bm.getClass().getMethod("canAuthenticate", int.class);
            try {
                Object r = m.invoke(bm, 0x000F | 0x8000 /* BIOMETRIC_STRONG | DEVICE_CREDENTIAL */);
                return String.valueOf(r);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable c = e.getCause();
                return "error:" + (c == null ? "unknown" : c.getClass().getSimpleName());
            }
        });
        put(o, "credentialManager", () -> {
            if (Build.VERSION.SDK_INT < 34) return "unavailable:sdk<34";
            Object cm = getSystemService("credential");
            return cm == null ? "unavailable:no-service" : "present:" + cm.getClass().getSimpleName();
        });
        put(o, "keyStore", () -> {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            String alias = "probe_test_key";
            try {
                KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
                android.security.keystore.KeyGenParameterSpec spec =
                    new android.security.keystore.KeyGenParameterSpec.Builder(alias,
                        android.security.keystore.KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(android.security.keystore.KeyProperties.DIGEST_SHA256)
                        .build();
                kpg.initialize(spec);
                kpg.generateKeyPair();
                boolean exists = ks.containsAlias(alias);
                ks.deleteEntry(alias);
                return "ok:EC:exists=" + exists;
            } catch (Exception e) {
                try { if (ks.containsAlias(alias)) ks.deleteEntry(alias); } catch (Exception ignored) {}
                return "error:" + e.getClass().getSimpleName();
            }
        });
        return o;
    }

    private String readFirstLine(String path) throws Exception {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(path), StandardCharsets.UTF_8))) {
            String line = br.readLine();
            return line == null ? "" : line;
        }
    }

    private JSONObject filesSection() throws Exception {
        JSONObject o = new JSONObject();
        put(o, "procStatusUid", () -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/self/status"), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) if (line.startsWith("Uid:")) return line.trim();
            }
            return null;
        });
        put(o, "procStatusGid", () -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/self/status"), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) if (line.startsWith("Gid:")) return line.trim();
            }
            return null;
        });
        put(o, "mountinfoLines", () -> {
            int n = 0;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/self/mountinfo"), StandardCharsets.UTF_8))) {
                while (br.readLine() != null) n++;
            }
            return n;
        });
        put(o, "externalStorageDir", () -> Environment.getExternalStorageDirectory().getAbsolutePath());
        put(o, "externalStorageState", Environment::getExternalStorageState);
        put(o, "externalFilesDir", () -> {
            File f = getExternalFilesDir(null);
            return f == null ? null : f.getAbsolutePath();
        });
        put(o, "externalFilesWritable", () -> {
            File f = getExternalFilesDir(null);
            return f != null && f.canWrite();
        });
        put(o, "filesDir", () -> getFilesDir().getAbsolutePath());
        put(o, "dataDirFile", () -> getDataDir().getAbsolutePath());
        put(o, "cacheDir", () -> getCacheDir().getAbsolutePath());
        put(o, "codeCacheDir", () -> getCodeCacheDir().getAbsolutePath());
        put(o, "deviceProtectedFilesDir", () ->
                createDeviceProtectedStorageContext().getFilesDir().getAbsolutePath());
        put(o, "externalCacheDir", () -> {
            File f = getExternalCacheDir();
            return f == null ? null : f.getAbsolutePath();
        });
        put(o, "obbDir", () -> getObbDir().getAbsolutePath());
        put(o, "externalPublicDownloadDir", () ->
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).getAbsolutePath());
        put(o, "primaryVolumeDir", () -> {
            android.os.storage.StorageManager sm =
                    (android.os.storage.StorageManager) getSystemService(Context.STORAGE_SERVICE);
            File f = sm.getPrimaryStorageVolume().getDirectory();
            return f == null ? null : f.getAbsolutePath();
        });
        put(o, "noBackupFilesDir", () -> getNoBackupFilesDir().getAbsolutePath());
        put(o, "databasePath", () -> getDatabasePath("probe_check.db").getAbsolutePath());
        put(o, "canonicalCacheDir", () -> getCacheDir().getCanonicalPath());
        put(o, "canonicalDataDir", () -> getDataDir().getCanonicalPath());
        put(o, "appDirIcons", () -> getDir("icons", MODE_PRIVATE).getAbsolutePath());
        put(o, "pmDataDir", () -> getPackageManager()
                .getApplicationInfo(getPackageName(), 0).dataDir);
        put(o, "filesDirWriteRead", () -> writeReadCheck(getFilesDir()));
        put(o, "externalFilesWriteRead", () -> writeReadCheck(getExternalFilesDir(null)));
        put(o, "sharedPrefsWriteRead", () -> {
            boolean ok = getSharedPreferences("probe_check", MODE_PRIVATE)
                    .edit().putString("k", "v1").commit();
            return ok && "v1".equals(getSharedPreferences("probe_check", MODE_PRIVATE)
                    .getString("k", null));
        });
        put(o, "databaseWriteRead", () -> {
            android.database.sqlite.SQLiteDatabase db = openOrCreateDatabase(
                    "probe_check.db", MODE_PRIVATE, null);
            db.execSQL("CREATE TABLE IF NOT EXISTS t (v TEXT)");
            db.execSQL("DELETE FROM t");
            db.execSQL("INSERT INTO t VALUES ('v1')");
            android.database.Cursor c = db.rawQuery("SELECT v FROM t", null);
            boolean ok = c.moveToFirst() && "v1".equals(c.getString(0));
            c.close();
            db.close();
            return ok;
        });
        return o;
    }
}
