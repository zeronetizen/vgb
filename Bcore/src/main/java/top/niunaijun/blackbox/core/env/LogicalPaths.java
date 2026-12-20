package top.niunaijun.blackbox.core.env;

import android.content.pm.ApplicationInfo;
import android.os.Build;

import java.io.File;
import java.util.Locale;

import black.android.content.pm.BRApplicationInfoN;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Device info answer surface for directory paths: guests see the same
 * logical path shapes as a native install (/data/user/0/<pkg>,
 * /storage/emulated/0/...). Real files stay under the host private
 * directory; IOCore redirection maps logical paths back to real ones
 * for actual file access.
 */
public class LogicalPaths {
    private static final String TAG = "LogicalPaths";

    public static String dataDir(String packageName, int userId) {
        return String.format(Locale.CHINA, "/data/user/%d/%s", userId, packageName);
    }

    public static String deDataDir(String packageName, int userId) {
        return String.format(Locale.CHINA, "/data/user_de/%d/%s", userId, packageName);
    }

    public static File externalRoot(int userId) {
        return new File(String.format(Locale.CHINA, "/storage/emulated/%d", userId));
    }

    /**
     * Map a real space path to its logical shape. Paths that do not carry
     * the space real prefix are returned unchanged.
     */
    public static String toLogical(String path, String packageName, int userId) {
        if (path == null || packageName == null) {
            return path;
        }
        String realData = BEnvironment.getDataDir(packageName, userId).getAbsolutePath();
        if (path.equals(realData) || path.startsWith(realData + "/")) {
            return dataDir(packageName, userId) + path.substring(realData.length());
        }
        String realDe = BEnvironment.getDeDataDir(packageName, userId).getAbsolutePath();
        if (path.equals(realDe) || path.startsWith(realDe + "/")) {
            return deDataDir(packageName, userId) + path.substring(realDe.length());
        }
        String realExternal = BEnvironment.getExternalUserDir(userId).getAbsolutePath();
        if (path.equals(realExternal) || path.startsWith(realExternal + "/")) {
            return externalRoot(userId).getAbsolutePath() + path.substring(realExternal.length());
        }
        String realApp = BEnvironment.getAppDir(packageName).getAbsolutePath();
        if (path.equals(realApp) || path.startsWith(realApp + "/")) {
            return "/data/app/" + packageName + path.substring(realApp.length());
        }
        return path;
    }

    /**
     * Map a logical guest path back to the real space path, for parameters
     * the guest hands to services running outside the guest process.
     */
    public static String toReal(String path, String packageName, int userId) {
        if (path == null) {
            return null;
        }
        if (packageName != null) {
            String logicalData = dataDir(packageName, userId);
            if (path.equals(logicalData) || path.startsWith(logicalData + "/")) {
                return BEnvironment.getDataDir(packageName, userId).getAbsolutePath()
                        + path.substring(logicalData.length());
            }
            String legacyData = "/data/data/" + packageName;
            if (path.equals(legacyData) || path.startsWith(legacyData + "/")) {
                return BEnvironment.getDataDir(packageName, userId).getAbsolutePath()
                        + path.substring(legacyData.length());
            }
            String logicalDe = deDataDir(packageName, userId);
            if (path.equals(logicalDe) || path.startsWith(logicalDe + "/")) {
                return BEnvironment.getDeDataDir(packageName, userId).getAbsolutePath()
                        + path.substring(logicalDe.length());
            }
        }
        if (packageName != null) {
            String logicalApp = "/data/app/" + packageName;
            if (path.equals(logicalApp)
                    || path.startsWith(logicalApp + "/")) {
                return BEnvironment.getAppDir(packageName)
                        .getAbsolutePath()
                        + path.substring(logicalApp.length());
            }
        }
        String logicalExternal = externalRoot(userId).getAbsolutePath();
        if (path.equals(logicalExternal) || path.startsWith(logicalExternal + "/")) {
            return BEnvironment.getExternalUserDir(userId).getAbsolutePath()
                    + path.substring(logicalExternal.length());
        }
        if (path.equals("/sdcard") || path.startsWith("/sdcard/")) {
            return BEnvironment.getExternalUserDir(userId).getAbsolutePath()
                    + path.substring("/sdcard".length());
        }
        return path;
    }

    /**
     * Rewrite the path fields of a space ApplicationInfo to logical shapes
     * before it is handed to a guest. Only fields carrying the real space
     * prefix change; native-install shapes pass through.
     */
    public static void rewriteApplicationInfo(ApplicationInfo ai, int userId) {
        if (ai == null || ai.packageName == null) {
            return;
        }
        String pkg = ai.packageName;
        ai.dataDir = toLogical(ai.dataDir, pkg, userId);
        ai.sourceDir = toLogical(ai.sourceDir, pkg, userId);
        ai.publicSourceDir = toLogical(ai.publicSourceDir, pkg, userId);
        ai.nativeLibraryDir = toLogical(ai.nativeLibraryDir, pkg, userId);
        if (ai.splitSourceDirs != null) {
            for (int i = 0; i < ai.splitSourceDirs.length; i++) {
                ai.splitSourceDirs[i] = toLogical(ai.splitSourceDirs[i], pkg, userId);
            }
        }
        try {
            java.lang.reflect.Field publicSplits =
                    ApplicationInfo.class.getField("publicSplitSourceDirs");
            String[] values = (String[]) publicSplits.get(ai);
            if (values != null) {
                for (int i = 0; i < values.length; i++) {
                    values[i] = toLogical(values[i], pkg, userId);
                }
            }
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ai.deviceProtectedDataDir = toLogical(ai.deviceProtectedDataDir, pkg, userId);
            try {
                if (BRApplicationInfoN.get(ai)._check_deviceEncryptedDataDir() != null) {
                    BRApplicationInfoN.get(ai)._set_deviceEncryptedDataDir(ai.deviceProtectedDataDir);
                }
                if (BRApplicationInfoN.get(ai)._check_credentialEncryptedDataDir() != null) {
                    BRApplicationInfoN.get(ai)._set_credentialEncryptedDataDir(ai.dataDir);
                }
                if (BRApplicationInfoN.get(ai)._check_deviceProtectedDataDir() != null) {
                    BRApplicationInfoN.get(ai)._set_deviceProtectedDataDir(ai.deviceProtectedDataDir);
                }
                if (BRApplicationInfoN.get(ai)._check_credentialProtectedDataDir() != null) {
                    BRApplicationInfoN.get(ai)._set_credentialProtectedDataDir(ai.dataDir);
                }
            } catch (Throwable t) {
                Slog.w(TAG, "hidden data dir fields not rewritten for " + pkg + ": " + t);
            }
        }
        Slog.d(TAG, "path answers for " + pkg + ": dataDir=" + ai.dataDir
                + " deviceProtectedDataDir=" + ai.deviceProtectedDataDir);
    }
}
