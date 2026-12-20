package top.niunaijun.blackbox.core.system.pm;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ConfigurationInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.InstrumentationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Build;

import java.util.HashSet;
import java.util.Set;

import black.android.content.pm.BRApplicationInfoL;
import black.android.content.pm.BRApplicationInfoN;
import black.android.content.pm.BRPackageParserSigningDetails;
import black.android.content.pm.BRSigningInfo;
import black.android.content.res.BRAssetManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.utils.ArrayUtils;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.PackageParserCompat;


@SuppressLint({"SdCardPath", "NewApi"})
public class PackageManagerCompat {

    private static final java.util.Map<String, PackageParser.SigningDetails>
            sSigningCache = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, String[][]> sSplitCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Split fields come from the space app split directory: every file
     * there that parses as a split of this package is listed in
     * splitSourceDirs with its split name, matching native answers.
     */
    /**
     * Identify a split file: returns {packageName, splitName} or null.
     * Archive info answers null for some split shapes, so fall back to
     * the package parser used for base registration.
     */
    public static String[] splitInfo(java.io.File file) {
        try {
            PackageInfo info = BlackBoxCore.getPackageManager()
                    .getPackageArchiveInfo(file.getAbsolutePath(), 0);
            if (info != null && info.splitNames != null && info.splitNames.length > 0) {
                return new String[]{info.packageName, info.splitNames[0]};
            }
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Method parseLite = PackageParser.class
                    .getMethod("parseApkLite", java.io.File.class, int.class);
            Object lite = parseLite.invoke(null, file, 0);
            if (lite != null) {
                String pkg = (String) lite.getClass().getField("packageName").get(lite);
                String splitName = (String) lite.getClass().getField("splitName").get(lite);
                top.niunaijun.blackbox.utils.Slog.d("PackageManagerCompat",
                        "apk lite file=" + file.getName() + " pkg=" + pkg
                                + " split=" + splitName);
                if (pkg != null && splitName != null && !splitName.isEmpty()) {
                    return new String[]{pkg, splitName};
                }
            }
        } catch (Throwable t) {
            top.niunaijun.blackbox.utils.Slog.w("PackageManagerCompat",
                    "apk lite failed file=" + file.getName() + ": " + t);
        }
        try {
            PackageParser parser =
                    top.niunaijun.blackbox.utils.compat.PackageParserCompat.createParser(file);
            PackageParser.Package parsed =
                    top.niunaijun.blackbox.utils.compat.PackageParserCompat
                            .parsePackage(parser, file, 0);
            if (parsed != null && parsed.splitNames != null
                    && parsed.splitNames.length > 0) {
                return new String[]{parsed.packageName, parsed.splitNames[0]};
            }
            top.niunaijun.blackbox.utils.Slog.d("PackageManagerCompat",
                    "split parse no split file=" + file.getName()
                            + " pkg=" + (parsed == null ? null : parsed.packageName)
                            + " splits=" + (parsed == null ? null
                                    : java.util.Arrays.toString(parsed.splitNames)));
        } catch (Throwable t) {
            top.niunaijun.blackbox.utils.Slog.w("PackageManagerCompat",
                    "split parse failed file=" + file.getName() + ": " + t);
        }
        return null;
    }

    static void fillSplitFields(ApplicationInfo ai, String packageName) {
        try {
            java.io.File splitDir = BEnvironment.getAppSplitDir(packageName);
            java.io.File[] files = splitDir.listFiles((dir, name) -> name.endsWith(".apk"));
            if (files == null || files.length == 0) {
                ai.splitSourceDirs = null;
                ai.splitNames = null;
                return;
            }
            String cacheKey = packageName + "@" + splitDir.lastModified() + ":" + files.length;
            String[][] cached = sSplitCache.get(cacheKey);
            if (cached == null) {
                java.util.List<String> dirs = new java.util.ArrayList<>();
                java.util.List<String> names = new java.util.ArrayList<>();
                java.util.Arrays.sort(files,
                        java.util.Comparator.comparing(java.io.File::getName));
                for (java.io.File file : files) {
                    String[] split = splitInfo(file);
                    if (split != null && packageName.equals(split[0])) {
                        dirs.add(file.getAbsolutePath());
                        names.add(split[1]);
                    }
                }
                cached = new String[][]{
                        dirs.toArray(new String[0]), names.toArray(new String[0])};
                sSplitCache.clear();
                sSplitCache.put(cacheKey, cached);
            }
            ai.splitSourceDirs = cached[0].length == 0 ? null : cached[0].clone();
            ai.splitNames = cached[1].length == 0 ? null : cached[1].clone();
            try {
                java.lang.reflect.Field publicSplits =
                        ApplicationInfo.class.getField("publicSplitSourceDirs");
                publicSplits.set(ai, ai.splitSourceDirs == null
                        ? null : ai.splitSourceDirs.clone());
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            ai.splitSourceDirs = null;
            ai.splitNames = null;
        }
    }

    // Full signing details parsed from the package file, cached per
    // path. The stored record only keeps current signers.
    private static PackageParser.SigningDetails parsedSigningDetails(BPackage p) {
        try {
            if (p.baseCodePath == null) return null;
            PackageParser.SigningDetails parsed = sSigningCache.get(p.baseCodePath);
            if (parsed == null) {
                java.io.File apk = new java.io.File(p.baseCodePath);
                if (!apk.exists()) return null;
                PackageParser parser = PackageParserCompat.createParser(apk);
                PackageParser.Package parsedPkg =
                        PackageParserCompat.parsePackage(parser, apk, 0);
                PackageParserCompat.collectCertificates(parser, parsedPkg,
                        PackageManager.GET_SIGNING_CERTIFICATES);
                parsed = parsedPkg.mSigningDetails;
                if (parsed != null) {
                    sSigningCache.put(p.baseCodePath, parsed);
                }
            }
            return parsed;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // Legacy signature answers follow platform semantics: for a
    // rotated signer the oldest certificate in the lineage is
    // answered, so long-standing verifiers keep matching.
    private static android.content.pm.Signature[] legacySignatures(BPackage p) {
        PackageParser.SigningDetails parsed = parsedSigningDetails(p);
        if (parsed != null && parsed.pastSigningCertificates != null
                && parsed.pastSigningCertificates.length > 1) {
            return new android.content.pm.Signature[]{
                    parsed.pastSigningCertificates[0]};
        }
        return p.mSignatures;
    }

    public static PackageInfo generatePackageInfo(BPackageSettings ps, int flags, BPackageUserState state, int userId) {
        if (ps == null) {
            return null;
        }
        BPackage p = ps.pkg;
        if (p != null) {
            PackageInfo packageInfo = null;
            try {
                packageInfo = generatePackageInfo(p, flags, 0, 0, state, userId);
            } catch (Throwable ignored) {
            }
            return packageInfo;
        }
        return null;
    }

    public static PackageInfo generatePackageInfo(BPackage p, int flags, long firstInstallTime, long lastUpdateTime, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            return null;
        }

        PackageInfo pi = new PackageInfo();
        pi.packageName = p.packageName;
        pi.versionCode = p.mVersionCode;
        pi.versionName = p.mVersionName;
        pi.sharedUserId = p.mSharedUserId;
        pi.sharedUserLabel = p.mSharedUserLabel;
        pi.applicationInfo = generateApplicationInfo(p, flags, state, userId);

        pi.firstInstallTime = firstInstallTime;
        pi.lastUpdateTime = lastUpdateTime;
        if (!p.requestedPermissions.isEmpty()) {
            String[] requestedPermissions = new String[p.requestedPermissions.size()];
            p.requestedPermissions.toArray(requestedPermissions);
            pi.requestedPermissions = requestedPermissions;
        }

        if ((flags & PackageManager.GET_GIDS) != 0) {
            pi.gids = new int[]{};
        }
        if ((flags & PackageManager.GET_CONFIGURATIONS) != 0) {
            int N = p.configPreferences != null ? p.configPreferences.size() : 0;
            if (N > 0) {
                pi.configPreferences = new ConfigurationInfo[N];
                p.configPreferences.toArray(pi.configPreferences);
            }
            N = p.reqFeatures != null ? p.reqFeatures.size() : 0;
            if (N > 0) {
                pi.reqFeatures = new FeatureInfo[N];
                p.reqFeatures.toArray(pi.reqFeatures);
            }
        }
        if ((flags & PackageManager.GET_ACTIVITIES) != 0) {
            pi.activities = null;
            final int N = p.activities.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Activity a = p.activities.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId);
                }
                pi.activities = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_RECEIVERS) != 0) {
            pi.receivers = null;
            final int N = p.receivers.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Activity a = p.receivers.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId);
                }
                pi.receivers = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_SERVICES) != 0) {
            pi.services = null;
            final int N = p.services.size();
            if (N > 0) {
                int num = 0;
                final ServiceInfo[] res = new ServiceInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Service s = p.services.get(i);
                    
                    ServiceInfo serviceInfo = generateServiceInfo(s, flags, state, userId);
                    if(serviceInfo == null) continue;
                    if ((flags & PackageManager.GET_META_DATA) != 0) {
                        if(serviceInfo.metaData != null){
                            res[num++] = serviceInfo;
                        }
                    }else{
                        res[num++] = serviceInfo;
                    }
                }
                pi.services = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_PROVIDERS) != 0) {
            pi.providers = null;
            final int N = p.providers.size();
            if (N > 0) {
                int num = 0;
                final ProviderInfo[] res = new ProviderInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Provider pr = p.providers.get(i);
                    ProviderInfo providerInfo = generateProviderInfo(pr, flags, state, userId);
                    if (providerInfo != null) {
                        res[num++] = providerInfo;
                    }
                }
                pi.providers = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_INSTRUMENTATION) != 0) {
            pi.instrumentation = null;
            int N = p.instrumentation.size();
            if (N > 0) {
                pi.instrumentation = new InstrumentationInfo[N];
                for (int i = 0; i < N; i++) {
                    pi.instrumentation[i] = generateInstrumentationInfo(
                            p.instrumentation.get(i), flags);
                }
            }
        }
        if ((flags & PackageManager.GET_PERMISSIONS) != 0) {
            pi.permissions = null;
            int N = p.permissions.size();
            if (N > 0) {
                pi.permissions = new PermissionInfo[N];
                for (int i = 0; i < N; i++) {
                    pi.permissions[i] = generatePermissionInfo(p.permissions.get(i), flags);
                }
            }
            pi.requestedPermissions = null;
            N = p.requestedPermissions.size();
            if (N > 0) {
                pi.requestedPermissions = new String[N];
                pi.requestedPermissionsFlags = new int[N];
                for (int i = 0; i < N; i++) {
                    final String perm = p.requestedPermissions.get(i);
                    pi.requestedPermissions[i] = perm;
                    




                }
            }
        }
        PackageInfo base = null;
        try {
            base = BlackBoxCore.getContext().getPackageManager().getPackageInfo(p.packageName, flags);
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        if ((flags & PackageManager.GET_SIGNATURES) != 0) {
            if (base == null) {
                pi.signatures = legacySignatures(p);
            } else {
                pi.signatures = base.signatures;
            }
        }
        if (BuildCompat.isPie()) {
            if ((flags & PackageManager.GET_SIGNING_CERTIFICATES) != 0) {
                if (base == null) {
                    PackageParser.SigningDetails signingDetails = PackageParser.SigningDetails.UNKNOWN;
                    android.content.pm.Signature[] current = p.mSigningDetails.signatures;
                    android.content.pm.Signature[] history = null;
                    // Verifiers check the signing certificate history
                    // for rotated signers; the stored record only keeps
                    // current signers, so read the full details from
                    // the package file (cached per path).
                    try {
                        if (p.baseCodePath != null) {
                            PackageParser.SigningDetails parsed =
                                    sSigningCache.get(p.baseCodePath);
                            if (parsed == null) {
                                java.io.File apk = new java.io.File(p.baseCodePath);
                                if (apk.exists()) {
                                    PackageParser parser =
                                            PackageParserCompat.createParser(apk);
                                    PackageParser.Package parsedPkg =
                                            PackageParserCompat.parsePackage(parser, apk, 0);
                                    PackageParserCompat.collectCertificates(parser, parsedPkg,
                                                    PackageManager.GET_SIGNING_CERTIFICATES);
                                    parsed = parsedPkg.mSigningDetails;
                                    if (parsed != null) {
                                        sSigningCache.put(p.baseCodePath, parsed);
                                    }
                                }
                            }
                            if (parsed != null) {
                                if (parsed.signatures != null
                                        && parsed.signatures.length > 0) {
                                    current = parsed.signatures;
                                }
                                history = parsed.pastSigningCertificates;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    BRPackageParserSigningDetails.get(signingDetails)
                            ._set_signatures(current);
                    BRPackageParserSigningDetails.get(signingDetails)
                            ._set_pastSigningCertificates(history);
                    // History only parcels with scheme version 3+.
                    try {
                        java.lang.reflect.Field schemeField =
                                signingDetails.getClass().getDeclaredField(
                                        "signatureSchemeVersion");
                        schemeField.setAccessible(true);
                        schemeField.setInt(signingDetails,
                                history != null ? 3 : 0);
                    } catch (Throwable ignored) {
                    }
                    top.niunaijun.blackbox.utils.Slog.d("PackageManagerCompat", "signing answer pkg="
                            + p.packageName + " signers="
                            + (current != null ? current.length : -1)
                            + " history="
                            + (history != null ? history.length : -1));
                    pi.signingInfo = BRSigningInfo.get()._new(signingDetails);
                } else {
                    pi.signingInfo = base.signingInfo;
                }
            }
        }
        return pi;
    }

    public static ActivityInfo generateActivityInfo(BPackage.Activity a, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, a.info.applicationInfo)) {
            return null;
        }
        
        ActivityInfo ai = new ActivityInfo(a.info);
        ai.metaData = a.metaData;
        ai.processName = BPackageManagerService.fixProcessName(ai.packageName, ai.processName);
        ai.applicationInfo = generateApplicationInfo(a.owner, flags, state, userId);
        return ai;
    }

    public static ServiceInfo generateServiceInfo(BPackage.Service s, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, s.info.applicationInfo)) {
            return null;
        }
        
        ServiceInfo si = new ServiceInfo(s.info);
        si.metaData = s.metaData;
        si.processName = BPackageManagerService.fixProcessName(si.packageName, si.processName);
        si.applicationInfo = generateApplicationInfo(s.owner, flags, state, userId);
        return si;
    }

    public static ProviderInfo generateProviderInfo(BPackage.Provider p, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.info.applicationInfo)) {
            return null;
        }
        
        ProviderInfo pi = new ProviderInfo(p.info);
        if (pi.authority == null)
            return null;
        pi.metaData = p.metaData;
        pi.processName = BPackageManagerService.fixProcessName(pi.packageName, pi.processName);
        if ((flags & PackageManager.GET_URI_PERMISSION_PATTERNS) == 0) {
            pi.uriPermissionPatterns = null;
        }
        pi.applicationInfo = generateApplicationInfo(p.owner, flags, state, userId);
        return pi;
    }

    public static PermissionInfo generatePermissionInfo(
            BPackage.Permission p, int flags) {
        if (p == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return p.info;
        }
        PermissionInfo pi = new PermissionInfo(p.info);
        pi.metaData = p.metaData;
        return pi;
    }

    public static InstrumentationInfo generateInstrumentationInfo(
            BPackage.Instrumentation i, int flags) {
        if (i == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return i.info;
        }
        InstrumentationInfo ii = new InstrumentationInfo(i.info);
        ii.metaData = i.metaData;
        return ii;
    }

    public static ApplicationInfo generateApplicationInfo(BPackage p, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            return null;
        }
        ApplicationInfo baseApplication;
        try {
            baseApplication = BlackBoxCore.getPackageManager().getApplicationInfo(BlackBoxCore.getHostPkg(), flags);
        } catch (Exception e) {
            return null;
        }
        String sourceDir = p.baseCodePath;
        if (p.applicationInfo == null) {
            p.applicationInfo = BlackBoxCore.getPackageManager()
                    .getPackageArchiveInfo(sourceDir, 0).applicationInfo;
        }
        ApplicationInfo ai = new ApplicationInfo(p.applicationInfo);
        if ((flags & PackageManager.GET_META_DATA) != 0) {
            ai.metaData = p.mAppMetaData;
        }
        ai.dataDir = BEnvironment.getDataDir(ai.packageName, userId).getAbsolutePath();
        // Archive-parsed ApplicationInfo carries no native library dir;
        // leaving it null breaks class loader creation for package
        // contexts of system-form packages. Space packages all own a
        // library directory under the space layout.
        ai.nativeLibraryDir = BEnvironment.getAppLibDir(ai.packageName).getAbsolutePath();
        if (p.installOption.isFlag(InstallOption.FLAG_SYSTEM)) {
            // System-form space packages answer with the system flag,
            // matching their install form.
            ai.flags |= ApplicationInfo.FLAG_SYSTEM;
        }
        ai.processName = BPackageManagerService.fixProcessName(p.packageName, ai.packageName);
        ai.publicSourceDir = sourceDir;
        ai.sourceDir = sourceDir;
        ai.uid = top.niunaijun.blackbox.core.system.user.BUserHandle.getUid(userId, p.mExtras.appId);
        fillSplitFields(ai, p.packageName);


        if (BuildCompat.isL()) {
            BRApplicationInfoL.get(ai)._set_primaryCpuAbi(Build.CPU_ABI);
            BRApplicationInfoL.get(ai)._set_scanPublicSourceDir(BRApplicationInfoL.get(baseApplication).scanPublicSourceDir());
            BRApplicationInfoL.get(ai)._set_scanSourceDir(BRApplicationInfoL.get(baseApplication).scanSourceDir());
        }
        if (BuildCompat.isN()) {
            ai.deviceProtectedDataDir = BEnvironment.getDeDataDir(p.packageName, userId).getAbsolutePath();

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
        }
        fixJar(ai, p);
        return ai;
    }

    private static boolean checkUseInstalledOrHidden(int flags, BPackageUserState state,
                                                     ApplicationInfo appInfo) {
        if (AppSystemEnv.isBlackPackage(appInfo.packageName))
            return false;
        
        if (!state.installed || state.hidden) {
            return false;
        }
        return true;
    }

    private static void fixJar(ApplicationInfo info, BPackage p) {
        String APACHE_LEGACY_JAR = "/system/framework/org.apache.http.legacy.boot.jar";
        String APACHE_LEGACY_JAR_Q = "/system/framework/org.apache.http.legacy.jar";
        Set<String> sharedLibraryFileList = new HashSet<>();
        if (BuildCompat.isQ()) {
            if (!FileUtils.isExist(APACHE_LEGACY_JAR_Q)) {
                sharedLibraryFileList.add(APACHE_LEGACY_JAR);
            } else {
                sharedLibraryFileList.add(APACHE_LEGACY_JAR_Q);
            }
        } else {
            sharedLibraryFileList.add(APACHE_LEGACY_JAR);
        }





        // Declared uses-library entries resolve to framework
        // jars the same way the platform resolves them for a
        // native install.
        java.util.List<String> declared = new java.util.ArrayList<>();
        if (p.usesLibraries != null) declared.addAll(p.usesLibraries);
        if (p.usesOptionalLibraries != null) {
            declared.addAll(p.usesOptionalLibraries);
        }
        String[] roots = {"/system/framework/", "/system_ext/framework/",
                "/product/framework/", "/vendor/framework/"};
        for (String name : declared) {
            if (name == null || name.isEmpty()) continue;
            for (String root : roots) {
                java.io.File jar = new java.io.File(root + name + ".jar");
                if (jar.exists()) {
                    sharedLibraryFileList.add(jar.getAbsolutePath());
                    break;
                }
            }
        }
        info.sharedLibraryFiles = sharedLibraryFileList.toArray(new String[]{});
    }

    public static Resources getResources(Context context, ApplicationInfo appInfo) {
        BPackageSettings ps = BPackageManagerService.get().getBPackageSetting(appInfo.packageName);
        if (ps != null) {
            AssetManager assets = BRAssetManager.get()._new();
            BRAssetManager.get(assets).addAssetPath(ps.pkg.baseCodePath);
            Resources hostRes = context.getResources();
            return new Resources(assets, hostRes.getDisplayMetrics(), hostRes.getConfiguration());
        }
        return null;
    }
}
