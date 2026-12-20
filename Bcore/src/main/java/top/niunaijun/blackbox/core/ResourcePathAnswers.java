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
            String rest = path.substring("/data/app/".length());
            int slash = rest.indexOf('/');
            if (slash > 0) {
                String pkg = rest.substring(0, slash);
                redirected = top.niunaijun.blackbox.core.env
                        .BEnvironment.getAppDir(pkg)
                        .getAbsolutePath()
                        + rest.substring(slash);
            }
        }
        return redirected;
    }
}
