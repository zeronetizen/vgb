package top.niunaijun.blackbox.core;

import java.io.File;
import java.lang.reflect.Constructor;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

import top.canyie.pine.Pine;
import top.canyie.pine.callback.MethodHook;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Archive path answers: ZipFile/JarFile open archives in native code,
 * bypassing the file system path redirection, so a guest opening an
 * archive under its logical data directory would hit the host path.
 * Rewrite the constructor path argument to the real space directory.
 *
 * Every declared constructor whose first parameter is the archive
 * path (File or String) is covered, public or not: the public
 * ZipFile constructors delegate to a package-private four-argument
 * constructor ZipFile(File, int, Charset, boolean), and JarFile
 * constructors reach that same constructor directly, so hooking only
 * the public ZipFile set misses the actual open. Rewriting is
 * idempotent (a real space path contains "/blackbox/" and passes
 * through unchanged), so a JarFile argument rewritten at the JarFile
 * constructor is not rewritten again at the ZipFile constructor.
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
            int zip = hookArchiveConstructors(ZipFile.class);
            int jar = hookArchiveConstructors(JarFile.class);
            Slog.d(TAG, "dbg zip path answers live zip=" + zip + " jar=" + jar);
        } catch (Throwable t) {
            Slog.w(TAG, "dbg zip path answers unavailable: " + t);
        }
    }

    private static int hookArchiveConstructors(Class<?> archiveClass) {
        int hooked = 0;
        for (Constructor<?> ctor : archiveClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 0
                    || (params[0] != File.class && params[0] != String.class)) {
                continue;
            }
            try {
                hook(ctor);
                hooked++;
                Slog.d(TAG, "dbg zip path ctor " + ctor);
            } catch (Throwable t) {
                Slog.w(TAG, "dbg zip path ctor failed " + ctor + ": " + t);
            }
        }
        return hooked;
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
