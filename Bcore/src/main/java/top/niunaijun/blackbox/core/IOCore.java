package top.niunaijun.blackbox.core;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.os.Process;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.TrieTree;


@SuppressLint("SdCardPath")
public class IOCore {
    public static final String TAG = "IOCore";

    private static final IOCore sIOCore = new IOCore();
    private static final TrieTree mTrieTree = new TrieTree();
    private static final TrieTree sBlackTree = new TrieTree();
    private final Map<String, String> mRedirectMap = new LinkedHashMap<>();

    private static final Map<String, Map<String, String>> sCachePackageRedirect = new HashMap<>();

    public static IOCore get() {
        return sIOCore;
    }

    private static volatile boolean sRedirectEnabled = false;

    public static boolean isRedirectEnabled() {
        return sRedirectEnabled;
    }

    
    public void addRedirect(String origPath, String redirectPath) {
        if (TextUtils.isEmpty(origPath) || TextUtils.isEmpty(redirectPath) || mRedirectMap.get(origPath) != null)
            return;
        
        mTrieTree.add(origPath);
        mRedirectMap.put(origPath, redirectPath);
        File redirectFile = new File(redirectPath);
        if (!redirectFile.exists()) {
            FileUtils.mkdirs(redirectPath);
        }
        NativeCore.addIORule(origPath, redirectPath);
    }

    public void addBlackRedirect(String path) {
        if (TextUtils.isEmpty(path))
            return;
        sBlackTree.add(path);
        NativeCore.addIOBlackRule(path);
    }

    public String redirectPath(String path) {
        if (TextUtils.isEmpty(path))
            return path;
        if (path.contains("/blackbox/")) {
            return path;
        }
        String search = sBlackTree.search(path);
        if (!TextUtils.isEmpty(search))
            return search;

        
        String key = mTrieTree.search(path);
        if (!TextUtils.isEmpty(key))
            path = splicePrefix(path, key, mRedirectMap.get(key));

        return path;
    }

    // Replace only the matched prefix. A plain String.replace would also
    // rewrite later occurrences of the same logical prefix, which mirror
    // paths contain (for example a lock file under cacheDir mirroring the
    // database path), producing a bogus nested real path.
    private static String splicePrefix(String path, String key, String value) {
        if (key == null || value == null || !path.startsWith(key)) {
            return path;
        }
        if (path.length() > key.length() && path.charAt(key.length()) != '/') {
            return path;
        }
        return value + path.substring(key.length());
    }

    /** Map a real space path back to its logical shape for answers. */
    public String unredirectPath(String path) {
        if (TextUtils.isEmpty(path)) {
            return path;
        }
        for (Map.Entry<String, String> e : mRedirectMap.entrySet()) {
            String real = e.getValue();
            if (path.equals(real) || path.startsWith(real + "/")) {
                return e.getKey() + path.substring(real.length());
            }
        }
        return path;
    }

    public File redirectPath(File path) {
        if (path == null)
            return null;
        String pathStr = path.getAbsolutePath();
        return new File(redirectPath(pathStr));
    }

    public String redirectPath(String path, Map<String, String> rule) {
        if (TextUtils.isEmpty(path))
            return path;

        
        String key = mTrieTree.search(path);
        if (!TextUtils.isEmpty(key))
            path = splicePrefix(path, key, rule.get(key));

        return path;
    }

    public File redirectPath(File path, Map<String, String> rule) {
        if (path == null)
            return null;
        String pathStr = path.getAbsolutePath();
        return new File(redirectPath(pathStr, rule));
    }

    

    public void enableRedirect(Context context) {
        Map<String, String> rule = new LinkedHashMap<>();
        Set<String> blackRule = new HashSet<>();
        String packageName = context.getPackageName();

        try {
            ApplicationInfo packageInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName, PackageManager.GET_META_DATA, BlackBoxCore.getUserId());
            int systemUserId = BlackBoxCore.getHostUserId();
            rule.put(String.format("/data/data/%s/lib", packageName), packageInfo.nativeLibraryDir);
            rule.put(String.format("/data/user/%d/%s/lib", systemUserId, packageName), packageInfo.nativeLibraryDir);

            // Rule order decides canonical answers: several logical forms
            // share one real directory, and unredirect picks the first
            // registered form. Register the native canonical shape first:
            // /data/data/<pkg> for space user 0 (the /data/data symlink
            // target), /data/user/<space>/<pkg> for other space users.
            int spaceUserId = BlackBoxCore.getUserId();
            if (spaceUserId == 0) {
                rule.put(String.format("/data/data/%s", packageName), packageInfo.dataDir);
            } else {
                rule.put(String.format("/data/user/%d/%s", spaceUserId, packageName), packageInfo.dataDir);
                rule.put(String.format("/data/data/%s", packageName), packageInfo.dataDir);
            }
            rule.put(String.format("/data/user/%d/%s", systemUserId, packageName), packageInfo.dataDir);
            String deDataDir = BEnvironment.getDeDataDir(packageName, spaceUserId).getAbsolutePath();
            FileUtils.mkdirs(deDataDir);
            rule.put(String.format("/data/user_de/%d/%s", spaceUserId, packageName), deDataDir);
            if (spaceUserId != systemUserId) {
                rule.put(String.format("/data/user_de/%d/%s", systemUserId, packageName), deDataDir);
            }

            
            File profilesRoot = new File(BEnvironment.getVirtualRoot(), "profiles");
            FileUtils.mkdirs(profilesRoot.getAbsolutePath());
            
            rule.put("/data/misc/profiles", profilesRoot.getAbsolutePath());

            File profilesCurDir = new File(profilesRoot, String.format("cur/%d/%s", BlackBoxCore.getUserId(), packageName));
            File profilesRefDir = new File(profilesRoot, String.format("ref/%d/%s", BlackBoxCore.getUserId(), packageName));
            FileUtils.mkdirs(profilesCurDir.getAbsolutePath());
            FileUtils.mkdirs(profilesRefDir.getAbsolutePath());
            rule.put(String.format("/data/misc/profiles/cur/%d/%s", BlackBoxCore.getUserId(), packageName), profilesCurDir.getAbsolutePath());
            rule.put(String.format("/data/misc/profiles/ref/%d/%s", BlackBoxCore.getUserId(), packageName), profilesRefDir.getAbsolutePath());

            {
                // External directory rules are unconditional: asking
                // the framework for an external cache dir here goes
                // through the space volume answer, whose user does
                // not match the host caller for space users above
                // the host user, so it comes back null and the rules
                // would never be installed for those spaces.
                File external = BEnvironment.getExternalUserDir(BlackBoxCore.getUserId());
                FileUtils.mkdirs(BEnvironment.getExternalDataFilesDir(
                        packageName, BlackBoxCore.getUserId())
                        .getAbsolutePath());
                FileUtils.mkdirs(BEnvironment.getExternalDataCacheDir(
                        packageName, BlackBoxCore.getUserId())
                        .getAbsolutePath());
                FileUtils.mkdirs(BEnvironment.getExternalObbDir(
                        packageName, BlackBoxCore.getUserId())
                        .getAbsolutePath());

                
                // Canonical shape first, same ordering rule as dataDir.
                rule.put(String.format("/storage/emulated/%d", BlackBoxCore.getUserId()), external.getAbsolutePath());
                rule.put("/sdcard", external.getAbsolutePath());
                if (BlackBoxCore.getUserId() != systemUserId) {
                    rule.put(String.format("/storage/emulated/%d", systemUserId), external.getAbsolutePath());
                }
                rule.put("/storage/self/primary", external.getAbsolutePath());

                blackRule.add("/sdcard/Pictures");
                blackRule.add(String.format("/storage/emulated/%d/Pictures", systemUserId));
            }
            // Package code paths answer in logical /data/app
            // shape; opening them (resources, archive reads)
            // must land on the real space copy, for this package
            // and every other space package.
            rule.put("/data/app/" + packageName,
                    BEnvironment.getAppDir(packageName)
                            .getAbsolutePath());
            try {
                for (ApplicationInfo spaceApp : BlackBoxCore
                        .getBPackageManager().getInstalledApplications(
                                0, BlackBoxCore.getUserId())) {
                    if (spaceApp == null || spaceApp.packageName == null) {
                        continue;
                    }
                    rule.put("/data/app/" + spaceApp.packageName,
                            BEnvironment.getAppDir(spaceApp.packageName)
                                    .getAbsolutePath());
                    // Cross-package module files live under the
                    // owning package device-encrypted directory and
                    // are opened by path from other space processes;
                    // register the same logical forms for every
                    // space package.
                    rule.put(String.format("/data/user_de/%d/%s",
                                    BlackBoxCore.getUserId(),
                                    spaceApp.packageName),
                            BEnvironment.getDeDataDir(spaceApp.packageName,
                                    BlackBoxCore.getUserId())
                                    .getAbsolutePath());
                    rule.put(String.format("/data/user/%d/%s",
                                    BlackBoxCore.getUserId(),
                                    spaceApp.packageName),
                            BEnvironment.getDataDir(spaceApp.packageName,
                                    BlackBoxCore.getUserId())
                                    .getAbsolutePath());
                }
            } catch (Throwable ignored) {
                rule.put("/data/app/" + packageName,
                        BEnvironment.getAppDir(packageName)
                                .getAbsolutePath());
            }
            if (BlackBoxCore.get().isHideRoot()) {
                hideRoot(rule);
            }
            proc(rule);
        } catch (Exception e) {
            e.printStackTrace();
        }
        for (String key : rule.keySet()) {
            get().addRedirect(key, rule.get(key));
        }
        for (String s : blackRule) {
            get().addBlackRedirect(s);
        }
        NativeCore.enableIO();
        sRedirectEnabled = true;
        Slog.d(TAG, "file redirection live for " + packageName
                + " logical data dir /data/user/" + BlackBoxCore.getUserId() + "/" + packageName);
    }

    private void hideRoot(Map<String, String> rule) {
        rule.put("/system/app/Superuser.apk", "/system/app/Superuser.apk-fake");
        rule.put("/sbin/su", "/sbin/su-fake");
        rule.put("/system/bin/su", "/system/bin/su-fake");
        rule.put("/system/xbin/su", "/system/xbin/su-fake");
        rule.put("/data/local/xbin/su", "/data/local/xbin/su-fake");
        rule.put("/data/local/bin/su", "/data/local/bin/su-fake");
        rule.put("/system/sd/xbin/su", "/system/sd/xbin/su-fake");
        rule.put("/system/bin/failsafe/su", "/system/bin/failsafe/su-fake");
        rule.put("/data/local/su", "/data/local/su-fake");
        rule.put("/su/bin/su", "/su/bin/su-fake");
    }

    private void proc(Map<String, String> rule) {
        int appPid = BlackBoxCore.getAppPid();
        int pid = Process.myPid();
        String selfProc = "/proc/self/";
        String proc = "/proc/" + pid + "/";

        String cmdline = new File(BEnvironment.getProcDir(appPid), "cmdline").getAbsolutePath();
        rule.put(proc + "cmdline", cmdline);
        rule.put(selfProc + "cmdline", cmdline);

        // Device info answer surface: /proc/self/status Uid/Gid lines must
        // agree with the space uid the Java layer reports. Serve a refreshed
        // snapshot with those lines rewritten; other lines pass through.
        File statusFile = new File(BEnvironment.getProcDir(appPid), "status");
        if (writeProcStatus(statusFile)) {
            rule.put(proc + "status", statusFile.getAbsolutePath());
            rule.put(selfProc + "status", statusFile.getAbsolutePath());
            startProcStatusRefresh(statusFile);
            Slog.d(TAG, "proc status view ready: buid=" + BActivityThread.getBUid()
                    + " hostUid=" + BlackBoxCore.getHostUid());
        } else {
            Slog.w(TAG, "proc status view unavailable, leaving host file visible");
        }
    }

    private static volatile boolean sProcStatusRefreshStarted = false;

    private void startProcStatusRefresh(File statusFile) {
        if (sProcStatusRefreshStarted) return;
        sProcStatusRefreshStarted = true;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(2000);
                    writeProcStatus(statusFile);
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable ignored) {
                }
            }
        }, "proc-status-refresh");
        t.setDaemon(true);
        t.start();
    }

    private boolean writeProcStatus(File statusFile) {
        int buid = BActivityThread.getBUid();
        int hostUid = BlackBoxCore.getHostUid();
        StringBuilder sb = new StringBuilder();
        // thread-self is not covered by the redirect rules, so refresh reads
        // the live host file even after redirection is enabled.
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream("/proc/thread-self/status"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("Uid:") || line.startsWith("Gid:")) {
                    String label = line.substring(0, 4);
                    sb.append(label).append('\t').append(buid).append('\t').append(buid)
                            .append('\t').append(buid).append('\t').append(buid).append('\n');
                } else if (line.startsWith("Groups:")) {
                    sb.append(line.replaceAll("\\b" + hostUid + "\\b", String.valueOf(buid))).append('\n');
                } else {
                    sb.append(line).append('\n');
                }
            }
        } catch (Exception e) {
            return false;
        }
        File tmp = new File(statusFile.getParentFile(), "status.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
        return tmp.renameTo(statusFile);
    }
}
