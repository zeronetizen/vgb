package top.niunaijun.blackbox.core;

import java.io.File;
import java.lang.reflect.Constructor;
import java.nio.charset.Charset;
import java.util.zip.ZipFile;

import top.canyie.pine.Pine;
import top.canyie.pine.callback.MethodHook;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Archive path answers: ZipFile/JarFile open archives in native code,
 * bypassing the file system path redirection, so a guest opening an
 * archive under its logical data directory would hit the host path.
 * Rewrite the constructor path argument to the real space directory;
 * JarFile constructors reach the same ZipFile constructors.
 */
public final class ZipPathAnswers {
    private static final String TAG = "ZipPathAnswers";
    private static volatile boolean sInstalled;

    private ZipPathAnswers() {
    }

    public static synchronized void install() {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        try {
            Pine.ensureInitialized();
            hook(ZipFile.class.getConstructor(File.class));
            hook(ZipFile.class.getConstructor(File.class, int.class));
            hook(ZipFile.class.getConstructor(File.class, int.class, Charset.class));
            hook(ZipFile.class.getConstructor(String.class));
            hook(ZipFile.class.getConstructor(String.class, Charset.class));
            Slog.d(TAG, "dbg zip path answers live");
        } catch (Throwable t) {
            Slog.w(TAG, "dbg zip path answers unavailable: " + t);
        }
    }

    private static void hook(Constructor<?> ctor) {
        Pine.hook(ctor, new MethodHook() {
            @Override
            public void beforeCall(Pine.CallFrame frame) {
                try {
                    if (!IOCore.isRedirectEnabled() || frame.args.length == 0) {
                        return;
                    }
                    Object arg = frame.args[0];
                    if (arg instanceof File) {
                        File redirected = IOCore.get().redirectPath((File) arg);
                        if (!redirected.equals(arg)) {
                            Slog.d(TAG, "dbg zip path " + arg + " -> " + redirected);
                            frame.args[0] = redirected;
                        }
                    } else if (arg instanceof String) {
                        String redirected = IOCore.get().redirectPath((String) arg);
                        if (!redirected.equals(arg)) {
                            Slog.d(TAG, "dbg zip path " + arg + " -> " + redirected);
                            frame.args[0] = redirected;
                        }
                    }
                } catch (Throwable t) {
                    Slog.w(TAG, "dbg zip path rewrite failed: " + t);
                }
            }
        });
    }
}
