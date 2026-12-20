package top.niunaijun.blackbox.core;

import java.lang.reflect.Method;

import top.canyie.pine.Pine;
import top.canyie.pine.callback.MethodHook;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Resource path answers: asset loading opens package files in
 * native code, bypassing file path redirection, so a guest
 * asking for resources through its logical package path
 * (/data/app/<pkg>/base.apk) would hit the host path. Rewrite
 * the path argument of the asset load entry points to the real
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
            Class<?> apkAssets = Class.forName(
                    "android.content.res.ApkAssets");
            int hooked = 0;
            for (String name : new String[]{
                    "loadFromPath", "loadOverlayFromPath"}) {
                for (Method method : apkAssets.getDeclaredMethods()) {
                    if (!method.getName().equals(name)) continue;
                    Class<?>[] params = method.getParameterTypes();
                    if (params.length == 0 || params[0] != String.class) {
                        continue;
                    }
                    try {
                        hook(method);
                        hooked++;
                    } catch (Throwable t) {
                        Slog.w(TAG, "asset path entry failed "
                                + method + ": " + t);
                    }
                }
            }
            Slog.w(TAG, "resource path answers live entries=" + hooked);
        } catch (Throwable t) {
            Slog.w(TAG, "resource path answers unavailable: " + t);
        }
    }

    private static void hook(Method method) {
        Pine.hook(method, new MethodHook() {
            @Override
            public void beforeCall(Pine.CallFrame frame) {
                try {
                    if (!IOCore.isRedirectEnabled()
                            || frame.args.length == 0
                            || !(frame.args[0] instanceof String)) {
                        return;
                    }
                    String path = (String) frame.args[0];
                    String redirected = IOCore.get().redirectPath(path);
                    if (redirected.equals(path)
                            && path.startsWith("/data/app/")) {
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
                    if (!redirected.equals(path)) {
                        Slog.w(TAG, "asset path " + path
                                + " -> " + redirected);
                        frame.args[0] = redirected;
                    }
                } catch (Throwable t) {
                    Slog.w(TAG, "asset path rewrite failed: " + t);
                }
            }
        });
    }
}
