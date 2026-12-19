package top.niunaijun.blackbox.fake.service;

import android.content.pm.ApplicationInfo;

import java.io.File;

import dalvik.system.PathClassLoader;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Parent loader for guest processes. The androidx credential
 * package resolves through the body classpath so guest requests
 * land on the body credential store wiring; every other class
 * falls through to the boot loader and then the guest dex.
 *
 * This loader must sit in the parent chain of the loader that
 * defines guest classes: a wrapper around the guest loader is
 * not enough, because references from a guest class resolve
 * through its defining loader, never through a wrapper held
 * elsewhere. wrapGuest therefore builds a fresh guest dex
 * loader with this loader as its parent.
 */
public class CredentialClassLoader extends ClassLoader {

    private static final String TAG = "CredentialClassLoader";
    private final ClassLoader mBodyLoader;

    public CredentialClassLoader(ClassLoader parent) {
        super(parent);
        mBodyLoader = BlackBoxCore.class.getClassLoader();
    }

    /**
     * Build the guest dex loader. Call before directory path
     * answers flip to logical shapes, while ApplicationInfo
     * still carries real file paths.
     */
    public static ClassLoader wrapGuest(ApplicationInfo ai,
                                        ClassLoader original) {
        StringBuilder dexPath = new StringBuilder();
        if (ai.sourceDir != null) {
            dexPath.append(ai.sourceDir);
        }
        if (ai.splitSourceDirs != null) {
            for (String split : ai.splitSourceDirs) {
                if (split == null) continue;
                if (dexPath.length() > 0) {
                    dexPath.append(File.pathSeparator);
                }
                dexPath.append(split);
            }
        }
        ClassLoader boot = original == null ? null
                : original.getParent();
        CredentialClassLoader parent = new CredentialClassLoader(boot);
        PathClassLoader guest = new PathClassLoader(
                dexPath.toString(), ai.nativeLibraryDir, parent);
        Slog.d(TAG, "guest loader wrapped pkg=" + ai.packageName
                + " dexEntries="
                + dexPath.toString().split(File.pathSeparator).length
                + " nativeLibDir=" + ai.nativeLibraryDir);
        return guest;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {
        if (name.startsWith("androidx.credentials.")) {
            try {
                Class<?> clazz = mBodyLoader.loadClass(name);
                if (name.endsWith("CredentialProviderPlayServicesImpl")
                        || name.endsWith(".CredentialManager")) {
                    Slog.d(TAG, "credential class from body: " + name);
                }
                if (resolve) resolveClass(clazz);
                return clazz;
            } catch (ClassNotFoundException e) {
                Slog.w(TAG, "body classpath missing " + name
                        + ", guest copy used");
            }
        }
        return super.loadClass(name, resolve);
    }
}
