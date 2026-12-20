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
 * elsewhere.
 *
 * installGuest therefore keeps the original guest dex loader
 * (its dex path list, native library search path, shared
 * library loaders and resource association stay exactly as the
 * platform built them) and only inserts this loader into its
 * parent chain. Rebuilding a fresh PathClassLoader from the
 * package paths loses those platform-built associations and
 * shows up as guest resource and image loading side effects,
 * so rebuilding is only the fallback when the parent chain
 * cannot be adjusted.
 */
public class CredentialClassLoader extends ClassLoader {

    private static final String TAG = "CredentialClassLoader";
    private final ClassLoader mBodyLoader;

    public CredentialClassLoader(ClassLoader parent) {
        super(parent);
        mBodyLoader = BlackBoxCore.class.getClassLoader();
    }

    /**
     * Insert the delegating loader into the guest loader parent
     * chain, keeping the original guest loader itself. Call
     * before the guest application is created and before
     * directory path answers flip to logical shapes, while
     * ApplicationInfo still carries real file paths.
     */
    /**
     * Shared library jars load through their own loader in the
     * parent chain, matching the platform shape for a native
     * install: putting a framework jar straight on the guest
     * dex path does not make its classes resolvable.
     */
    private static ClassLoader sharedLibraryLoader(ApplicationInfo ai,
                                                   ClassLoader boot) {
        if (ai.sharedLibraryFiles == null
                || ai.sharedLibraryFiles.length == 0) {
            return boot;
        }
        StringBuilder path = new StringBuilder();
        for (String lib : ai.sharedLibraryFiles) {
            if (lib == null || lib.isEmpty()) continue;
            if (!new File(lib).exists()) continue;
            if (path.length() > 0) path.append(File.pathSeparator);
            path.append(lib);
        }
        if (path.length() == 0) {
            return boot;
        }
        Slog.w(TAG, "shared library loader pkg=" + ai.packageName
                + " jars=" + path);
        return new PathClassLoader(path.toString(), null, boot);
    }

    public static ClassLoader installGuest(ApplicationInfo ai,
                                           ClassLoader original) {
        if (original == null) {
            return wrapGuest(ai, null);
        }
        if (original.getParent() instanceof CredentialClassLoader) {
            Slog.d(TAG, "guest loader already delegated pkg="
                    + ai.packageName);
            return original;
        }
        CredentialClassLoader parent = new CredentialClassLoader(
                sharedLibraryLoader(ai, original.getParent()));
        try {
            java.lang.reflect.Field field =
                    ClassLoader.class.getDeclaredField("parent");
            field.setAccessible(true);
            field.set(original, parent);
            if (original.getParent() == parent) {
                Slog.d(TAG, "guest loader parent delegated pkg="
                        + ai.packageName + " loader="
                        + original.getClass().getName());
                return original;
            }
            Slog.w(TAG, "guest loader parent adjust did not stick pkg="
                    + ai.packageName);
        } catch (Throwable t) {
            Slog.w(TAG, "guest loader parent adjust failed pkg="
                    + ai.packageName + ": " + t);
        }
        return wrapGuest(ai, original);
    }

    /**
     * Fallback: build a fresh guest dex loader with the
     * delegating loader as parent.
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
        CredentialClassLoader parent = new CredentialClassLoader(
                sharedLibraryLoader(ai, boot));
        PathClassLoader guest = new PathClassLoader(
                dexPath.toString(), ai.nativeLibraryDir, parent);
        Slog.d(TAG, "guest loader wrapped pkg=" + ai.packageName
                + " dexEntries="
                + dexPath.toString().split(File.pathSeparator).length
                + " nativeLibDir=" + ai.nativeLibraryDir);
        return guest;
    }

    @Override
    public java.net.URL getResource(String name) {
        if (name != null && name.startsWith(
                "META-INF/services/androidx.credentials")) {
            java.net.URL url = mBodyLoader.getResource(name);
            if (url != null) {
                Slog.d(TAG, "credential service resource from body: "
                        + name);
                return url;
            }
        }
        return super.getResource(name);
    }

    @Override
    public java.util.Enumeration<java.net.URL> getResources(String name)
            throws java.io.IOException {
        if (name != null && name.startsWith(
                "META-INF/services/androidx.credentials")) {
            java.util.Enumeration<java.net.URL> urls =
                    mBodyLoader.getResources(name);
            if (urls.hasMoreElements()) {
                Slog.d(TAG, "credential service resources from body: "
                        + name);
                return urls;
            }
        }
        return super.getResources(name);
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
