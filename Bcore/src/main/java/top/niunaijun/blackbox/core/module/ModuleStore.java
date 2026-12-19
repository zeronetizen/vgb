package top.niunaijun.blackbox.core.module;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Module store: the body-side library of module packages.
 *
 * Layout under the body files directory:
 *   files/modules/registry.json   one record per module
 *   files/modules/<package>.apk   copied module package
 *
 * A record holds package, name, version, entry class, scope list,
 * enabled flag and the stored file name. The directory is derived
 * from the virtual root parent (the body data directory) so the same
 * real path is reached from the service process and from a guest
 * process after file redirection is live; redirection rules cover
 * guest package paths only, never the body files directory.
 */
public final class ModuleStore {

    static final String TAG = "ModuleStore";

    public static final String META_ENTRY = "module.entry";
    public static final String META_SCOPE = "module.scope";
    public static final String META_NAME = "module.name";

    public static final class Record {
        public String packageName;
        public String name;
        public String version;
        public String entry;
        public List<String> scope = new ArrayList<>();
        public boolean enabled;
        public String file;
        /** Space ids this module applies to; empty means all spaces. */
        public List<Integer> users = new ArrayList<>();

        public boolean inScope(String guestPackage) {
            return scope.contains(guestPackage);
        }

        public boolean inSpace(int userId) {
            return users.isEmpty() || users.contains(userId);
        }
    }

    private ModuleStore() {
    }

    public static File dir() {
        File bodyData = BEnvironment.getVirtualRoot().getParentFile();
        return new File(bodyData, "files/modules");
    }

    private static File registryFile() {
        return new File(dir(), "registry.json");
    }

    public static synchronized List<Record> list() {
        List<Record> out = new ArrayList<>();
        File f = registryFile();
        if (!f.isFile()) {
            return out;
        }
        try {
            String text = new String(readAll(f), StandardCharsets.UTF_8);
            JSONArray arr = new JSONArray(text);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Record r = new Record();
                r.packageName = o.optString("package");
                r.name = o.optString("name");
                r.version = o.optString("version");
                r.entry = o.optString("entry");
                r.enabled = o.optBoolean("enabled", false);
                r.file = o.optString("file");
                JSONArray users = o.optJSONArray("users");
                if (users != null) {
                    for (int j = 0; j < users.length(); j++) {
                        r.users.add(users.optInt(j));
                    }
                }
                JSONArray scope = o.optJSONArray("scope");
                if (scope != null) {
                    for (int j = 0; j < scope.length(); j++) {
                        r.scope.add(scope.optString(j));
                    }
                }
                if (!r.packageName.isEmpty() && !r.entry.isEmpty()) {
                    out.add(r);
                }
            }
        } catch (Exception e) {
            Slog.w(TAG, "dbg registry read failed: " + e);
        }
        return out;
    }

    private static synchronized void save(List<Record> records) throws Exception {
        File d = dir();
        if (!d.isDirectory() && !d.mkdirs()) {
            throw new IllegalStateException("cannot create " + d);
        }
        JSONArray arr = new JSONArray();
        for (Record r : records) {
            JSONObject o = new JSONObject();
            o.put("package", r.packageName);
            o.put("name", r.name);
            o.put("version", r.version);
            o.put("entry", r.entry);
            o.put("enabled", r.enabled);
            o.put("file", r.file);
            JSONArray scope = new JSONArray();
            for (String s : r.scope) {
                scope.put(s);
            }
            o.put("scope", scope);
            JSONArray users = new JSONArray();
            for (Integer u : r.users) {
                users.put(u.intValue());
            }
            o.put("users", users);
            arr.put(o);
        }
        File tmp = new File(d, "registry.json.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(registryFile())) {
            throw new IllegalStateException("registry rename failed");
        }
        Slog.d(TAG, "dbg registry saved count=" + records.size());
    }

    /**
     * Imports a module from an application installed on the host:
     * validates the module.entry meta-data, copies the package file
     * into the store and upserts the registry record. An existing
     * record keeps its enabled flag; a new one starts enabled.
     */
    public static synchronized Record importFromHost(Context context,
                                                     String packageName)
            throws Exception {
        PackageManager pm = context.getPackageManager();
        PackageInfo info = pm.getPackageInfo(packageName,
                PackageManager.GET_META_DATA);
        ApplicationInfo ai = info.applicationInfo;
        Bundle meta = ai == null ? null : ai.metaData;
        String entry = meta == null ? null : meta.getString(META_ENTRY);
        if (entry == null || entry.isEmpty()) {
            throw new IllegalArgumentException(
                    packageName + " has no " + META_ENTRY + " meta-data");
        }
        Record r = new Record();
        r.packageName = packageName;
        r.entry = entry;
        String scopeText = meta.getString(META_SCOPE);
        if (scopeText != null) {
            for (String s : scopeText.split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) {
                    r.scope.add(t);
                }
            }
        }
        String name = meta.getString(META_NAME);
        r.name = name == null || name.isEmpty()
                ? String.valueOf(pm.getApplicationLabel(ai)) : name;
        r.version = info.versionName == null ? "" : info.versionName;
        r.file = packageName + ".apk";

        File d = dir();
        if (!d.isDirectory() && !d.mkdirs()) {
            throw new IllegalStateException("cannot create " + d);
        }
        File src = new File(ai.sourceDir);
        File tmp = new File(d, r.file + ".tmp");
        copyFile(src, tmp);
        File dst = new File(d, r.file);
        if (dst.exists() && !dst.delete()) {
            throw new IllegalStateException("cannot replace " + dst);
        }
        if (!tmp.renameTo(dst)) {
            throw new IllegalStateException("module copy rename failed");
        }

        List<Record> records = list();
        Record old = find(records, packageName);
        r.enabled = old == null || old.enabled;
        if (old != null) {
            r.users = old.users;
        }
        if (old != null) {
            records.remove(old);
        }
        records.add(r);
        save(records);
        Slog.d(TAG, "dbg import ok package=" + packageName
                + " entry=" + entry + " scope=" + r.scope
                + " version=" + r.version + " enabled=" + r.enabled
                + " bytes=" + dst.length());
        return r;
    }

    public static synchronized boolean setEnabled(String packageName,
                                                  boolean enabled)
            throws Exception {
        List<Record> records = list();
        Record r = find(records, packageName);
        if (r == null) {
            Slog.w(TAG, "dbg setEnabled missing package=" + packageName);
            return false;
        }
        r.enabled = enabled;
        save(records);
        Slog.d(TAG, "dbg setEnabled package=" + packageName
                + " enabled=" + enabled);
        return true;
    }

    public static synchronized boolean setUsers(String packageName,
                                                List<Integer> users)
            throws Exception {
        List<Record> records = list();
        Record r = find(records, packageName);
        if (r == null) {
            return false;
        }
        r.users = new ArrayList<>(users);
        save(records);
        Slog.d(TAG, "dbg setUsers package=" + packageName
                + " users=" + r.users);
        return true;
    }

    public static synchronized boolean delete(String packageName)
            throws Exception {
        List<Record> records = list();
        Record r = find(records, packageName);
        if (r == null) {
            Slog.w(TAG, "dbg delete missing package=" + packageName);
            return false;
        }
        records.remove(r);
        save(records);
        File apk = new File(dir(), r.file);
        boolean removed = !apk.exists() || apk.delete();
        Slog.d(TAG, "dbg delete package=" + packageName
                + " fileRemoved=" + removed);
        return true;
    }

    /** Host applications that declare a module entry. */
    public static List<ApplicationInfo> candidates(Context context) {
        List<ApplicationInfo> out = new ArrayList<>();
        try {
            List<ApplicationInfo> apps = context.getPackageManager()
                    .getInstalledApplications(PackageManager.GET_META_DATA);
            for (ApplicationInfo ai : apps) {
                if (ai.metaData != null
                        && ai.metaData.getString(META_ENTRY) != null) {
                    out.add(ai);
                }
            }
        } catch (Exception e) {
            Slog.w(TAG, "dbg candidates failed: " + e);
        }
        Slog.d(TAG, "dbg candidates count=" + out.size());
        return out;
    }

    private static Record find(List<Record> records, String packageName) {
        for (Record r : records) {
            if (r.packageName.equals(packageName)) {
                return r;
            }
        }
        return null;
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            int n;
            while (off < buf.length
                    && (n = in.read(buf, off, buf.length - off)) > 0) {
                off += n;
            }
            return buf;
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }
}
