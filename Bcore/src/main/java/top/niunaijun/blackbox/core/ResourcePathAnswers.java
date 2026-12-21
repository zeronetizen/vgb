package top.niunaijun.blackbox.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import top.canyie.pine.Pine;
import top.canyie.pine.callback.MethodHook;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Resource path answers: asset loading opens package files in
 * native code, bypassing file path redirection, so a guest
 * asking for resources through its logical package path
 * (/data/app/<pkg>/base.apk) would hit the host path. Rewrite
 * path arguments at every entry of the resource load chain
 * (ResourcesManager top-level entry, its asset supplier load,
 * and the ApkAssets load/constructor entries) to the real
 * space copy, the same mapping file access already uses.
 */
public final class ResourcePathAnswers {
    private static final String TAG = "ResourcePathAnswers";
    private static volatile boolean sInstalled;

    private ResourcePathAnswers() {
    }

    public static synchronized void install() {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        try {
            Pine.ensureInitialized();
            int hooked = 0;
            hooked += hookMethods("android.app.ResourcesManager",
                    new String[]{"getTopLevelResources",
                            "loadApkAssets",
                            "createApkAssetsSupplierNotLocked",
                            "getResourcesForApplication"});
            hooked += hookMethods("android.content.res.ApkAssets",
                    new String[]{"loadFromPath", "loadOverlayFromPath"});
            hooked += hookConstructors("android.content.res.ApkAssets");
            hooked += hookResourceOwners();
            Slog.w(TAG, "resource path answers live entries=" + hooked);
        } catch (Throwable t) {
            Slog.w(TAG, "resource path answers unavailable: " + t);
        }
    }

    private static int hookMethods(String className, String[] names) {
        int hooked = 0;
        try {
            Class<?> cls = Class.forName(className);
            for (String name : names) {
                for (Method method : cls.getDeclaredMethods()) {
                    if (!method.getName().equals(name)) continue;
                    if (!hasPathParam(method.getParameterTypes())) continue;
                    try {
                        hook(method);
                        hooked++;
                    } catch (Throwable t) {
                        Slog.w(TAG, "resource entry failed "
                                + method + ": " + t);
                    }
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "resource class unavailable " + className
                    + ": " + t);
        }
        return hooked;
    }

    private static int hookConstructors(String className) {
        int hooked = 0;
        try {
            Class<?> cls = Class.forName(className);
            for (Constructor<?> ctor : cls.getDeclaredConstructors()) {
                if (!hasPathParam(ctor.getParameterTypes())) continue;
                try {
                    Pine.hook(ctor, callback());
                    hooked++;
                } catch (Throwable t) {
                    Slog.w(TAG, "resource ctor failed " + ctor
                            + ": " + t);
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "resource ctor class unavailable "
                    + className + ": " + t);
        }
        return hooked;
    }

    // The asset load entries sit in the boot image; on some
    // releases the rewrite there never fires. The resource
    // owners above them (LoadedApk / ContextImpl) read the
    // package paths from ApplicationInfo, so swap those fields
    // to the real space copy for the duration of the call and
    // restore the logical answers afterwards.
    private static int hookResourceOwners() {
        int hooked = 0;
        String[][] targets = {
                {"android.app.LoadedApk", "getResources"},
                {"android.app.ContextImpl", "getResources"},
                {"android.app.ContextImpl", "createAppContext"},
                {"android.app.ApplicationPackageManager",
                        "getResourcesForApplication"},
        };
        for (String[] target : targets) {
            try {
                Class<?> cls = Class.forName(target[0]);
                for (Method method : cls.getDeclaredMethods()) {
                    if (!method.getName().equals(target[1])) continue;
                    try {
                        Pine.hook(method, ownerCallback());
                        hooked++;
                    } catch (Throwable t) {
                        Slog.w(TAG, "resource owner failed "
                                + method + ": " + t);
                    }
                }
            } catch (Throwable t) {
                Slog.w(TAG, "resource owner class unavailable "
                        + target[0] + ": " + t);
            }
        }
        return hooked;
    }

    private static MethodHook ownerCallback() {
        return new MethodHook() {
            private final java.util.Map<Object, String[]> saved =
                    new java.util.WeakHashMap<>();

            @Override
            public void beforeCall(Pine.CallFrame frame) {
                try {
                    if (!IOCore.isRedirectEnabled()) return;
                    Object info = findApplicationInfo(frame);
                    if (info == null) return;
                    android.content.pm.ApplicationInfo ai =
                            (android.content.pm.ApplicationInfo) info;
                    synchronized (saved) {
                        if (saved.containsKey(ai)) return;
                        saved.put(ai, new String[]{ai.sourceDir,
                                ai.publicSourceDir});
                    }
                    if (ai.sourceDir != null) {
                        String redirected = rewrite(ai.sourceDir);
                        if (!redirected.equals(ai.sourceDir)) {
                            Slog.w(TAG, "resource owner path "
                                    + ai.sourceDir + " -> "
                                    + redirected);
                            ai.sourceDir = redirected;
                        }
                    }
                    if (ai.publicSourceDir != null) {
                        ai.publicSourceDir =
                                rewrite(ai.publicSourceDir);
                    }
                } catch (Throwable t) {
                    Slog.w(TAG, "resource owner rewrite failed: "
                            + t);
                }
            }

            @Override
            public void afterCall(Pine.CallFrame frame) {
                try {
                    Object info = findApplicationInfo(frame);
                    if (info == null) return;
                    android.content.pm.ApplicationInfo ai =
                            (android.content.pm.ApplicationInfo) info;
                    String[] orig;
                    synchronized (saved) {
                        orig = saved.remove(ai);
                    }
                    if (orig != null) {
                        ai.sourceDir = orig[0];
                        ai.publicSourceDir = orig[1];
                    }
                } catch (Throwable ignored) {
                }
            }
        };
    }

    private static Object findApplicationInfo(Pine.CallFrame frame)
            throws Exception {
        for (Object arg : frame.args) {
            if (arg instanceof android.content.pm.ApplicationInfo) {
                return arg;
            }
        }
        Object self = frame.thisObject;
        if (self == null) return null;
        for (String fieldName : new String[]{
                "mApplicationInfo", "mPackageInfo"}) {
            try {
                java.lang.reflect.Field field = self.getClass()
                        .getDeclaredField(fieldName);
                field.setAccessible(true);
                Object value = field.get(self);
                if (value instanceof
                        android.content.pm.ApplicationInfo) {
                    return value;
                }
                if (value != null) {
                    java.lang.reflect.Field inner = value.getClass()
                            .getDeclaredField("mApplicationInfo");
                    inner.setAccessible(true);
                    Object ai = inner.get(value);
                    if (ai instanceof
                            android.content.pm.ApplicationInfo) {
                        return ai;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean hasPathParam(Class<?>[] params) {
        for (Class<?> param : params) {
            if (param == String.class || param == String[].class) {
                return true;
            }
        }
        return false;
    }

    private static void hook(Method method) {
        Pine.hook(method, callback());
    }

    private static MethodHook callback() {
        return new MethodHook() {
            @Override
            public void beforeCall(Pine.CallFrame frame) {
                try {
                    if (!IOCore.isRedirectEnabled()) {
                        return;
                    }
                    for (int i = 0; i < frame.args.length; i++) {
                        Object arg = frame.args[i];
                        if (arg instanceof String) {
                            String redirected = rewrite((String) arg);
                            if (!redirected.equals(arg)) {
                                Slog.w(TAG, "resource path " + arg
                                        + " -> " + redirected);
                                frame.args[i] = redirected;
                            }
                        } else if (arg instanceof String[]) {
                            String[] paths = (String[]) arg;
                            for (int j = 0; j < paths.length; j++) {
                                if (paths[j] == null) continue;
                                String redirected = rewrite(paths[j]);
                                if (!redirected.equals(paths[j])) {
                                    Slog.w(TAG, "resource path "
                                            + paths[j] + " -> "
                                            + redirected);
                                    paths[j] = redirected;
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    Slog.w(TAG, "resource path rewrite failed: " + t);
                }
            }
        };
    }

    private static String rewrite(String path) {
        String redirected = IOCore.get().redirectPath(path);
        if (redirected.equals(path) && path.startsWith("/data/app/")) {
            // Install dirs come in two shapes:
            // /data/app/<pkg>/base.apk and
            // /data/app/~~<hash>/<pkg>-<hash>/base.apk. The space
            // copy lives at <appDir>/<pkg>/base.apk either way.
            String rest = path.substring("/data/app/".length());
            String[] segments = rest.split("/");
            String pkg = null;
            String tail = null;
            if (segments.length >= 2 && segments[0].startsWith("~~")) {
                String dir = segments[1];
                int dash = dir.lastIndexOf('-');
                pkg = dash > 0 ? dir.substring(0, dash) : dir;
                tail = rest.substring(rest.indexOf('/', rest.indexOf('/') + 1));
            } else if (segments.length >= 2) {
                pkg = segments[0];
                tail = rest.substring(rest.indexOf('/'));
            }
            if (pkg != null && tail != null) {
                redirected = top.niunaijun.blackbox.core.env
                        .BEnvironment.getAppDir(pkg)
                        .getAbsolutePath() + tail;
            }
        }
        // A host-cloned package may have no stored space copy;
        // its code path is the host install path itself, which
        // must stay readable instead of pointing at a missing
        // space file.
        if (!redirected.equals(path)
                && !new java.io.File(redirected).exists()
                && new java.io.File(path).exists()) {
            return path;
        }
        return redirected;
    }
}
