package top.niunaijun.blackbox.fake.service;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest class loader wrapper. The androidx credential package
 * resolves through the body classpath so guest requests land
 * on the body credential store wiring; every other class
 * resolves through the guest loader as usual.
 */
public class CredentialClassLoader extends ClassLoader {

    private static final String TAG = "CredentialClassLoader";
    private final ClassLoader mGuestLoader;
    private final ClassLoader mBodyLoader;

    public CredentialClassLoader(ClassLoader guestLoader) {
        super(guestLoader);
        mGuestLoader = guestLoader;
        mBodyLoader = BlackBoxCore.class.getClassLoader();
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {
        if (name.startsWith("androidx.credentials.")) {
            try {
                Class<?> clazz = mBodyLoader.loadClass(name);
                if (resolve) resolveClass(clazz);
                return clazz;
            } catch (ClassNotFoundException e) {
                Slog.w(TAG, "body classpath missing " + name
                        + ", guest copy used");
            }
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected String findLibrary(String libname) {
        if (mGuestLoader instanceof dalvik.system.BaseDexClassLoader) {
            return ((dalvik.system.BaseDexClassLoader) mGuestLoader)
                    .findLibrary(libname);
        }
        return super.findLibrary(libname);
    }
}
