package top.niunaijun.blackbox.moduleapi;

import java.lang.reflect.Method;

/**
 * What a module entry receives when it loads into a guest process.
 */
public interface ModuleContext {

    /** Package name of the guest application in this process. */
    String guestPackageName();

    /** Process name of the guest process. */
    String processName();

    /** Class loader that resolves guest application classes. */
    ClassLoader guestClassLoader();

    /**
     * Finds a declared method on a guest class by signature.
     * The class is resolved through the guest class loader.
     * Parameter types are given by name: primitive names
     * ({@code int}, {@code long}, {@code boolean}, ...) or fully
     * qualified class names; array types use the {@code []} suffix,
     * for example {@code java.lang.String[]}.
     *
     * @throws NoSuchMethodException if the class or method is absent
     */
    Method findMethod(String className, String methodName,
                      String... paramTypeNames) throws Exception;

    /**
     * Registers a callback around a method. The callback runs before
     * and after the original method; see {@link MethodCallback} and
     * {@link CallParams}.
     */
    void replace(Method method, MethodCallback callback) throws Exception;
}
