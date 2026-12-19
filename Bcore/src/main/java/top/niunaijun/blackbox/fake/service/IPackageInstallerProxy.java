package top.niunaijun.blackbox.fake.service;

import android.os.IInterface;

import java.lang.reflect.Method;
import java.util.ArrayList;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;

/**
 * Package installer answers for guest processes.
 *
 * The system installer service checks that the calling package name
 * belongs to the calling uid. A guest process runs under the host uid,
 * so queries carrying the guest package name fail that check. This
 * stub answers session queries from the space point of view (the space
 * keeps no system installer sessions) and rewrites the caller package
 * name to the host package name for calls that create work, so the
 * system check sees a name that matches the uid. Everything else is
 * passed through unchanged.
 */
public class IPackageInstallerProxy extends BinderInvocationStub {
    public static final String TAG = "PackageInstallerStub";

    private final Object mInstaller;

    public IPackageInstallerProxy(Object installer) {
        super(((IInterface) installer).asBinder());
        mInstaller = installer;
        onlyProxy(true);
    }

    @Override
    protected Object getWho() {
        return mInstaller;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    public Object proxy() {
        injectHook();
        Slog.d(TAG, "installer answers bound for guest process");
        return getProxyInvocation();
    }

    private static Object emptySessions(Method method) {
        if (ParceledListSliceCompat.isReturnParceledListSlice(method)) {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
        return new ArrayList<>();
    }

    private static void rewriteCallerPackage(Object[] args) {
        if (args == null) {
            return;
        }
        String hostPkg = BlackBoxCore.getHostPkg();
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof String) {
                String value = (String) args[i];
                if (!hostPkg.equals(value) && BlackBoxCore.getBPackageManager() != null
                        && BlackBoxCore.getBPackageManager().getApplicationInfo(
                                value, 0, BlackBoxCore.getUserId()) != null) {
                    Slog.d(TAG, "caller package " + value + " -> " + hostPkg);
                    args[i] = hostPkg;
                }
            }
        }
    }

    @ProxyMethod("getMySessions")
    public static class GetMySessions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "getMySessions caller=" + (args != null && args.length > 0 ? args[0] : null)
                    + " user=" + (args != null && args.length > 1 ? args[1] : null));
            return emptySessions(method);
        }
    }

    @ProxyMethod("getAllSessions")
    public static class GetAllSessions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "getAllSessions user=" + (args != null && args.length > 0 ? args[0] : null));
            return emptySessions(method);
        }
    }

    @ProxyMethod("getStagedSessions")
    public static class GetStagedSessions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "getStagedSessions");
            return emptySessions(method);
        }
    }

    @ProxyMethod("getSessionInfo")
    public static class GetSessionInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "getSessionInfo id=" + (args != null && args.length > 0 ? args[0] : null));
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                Slog.w(TAG, "getSessionInfo fallback to null: " + e.getCause());
                return null;
            }
        }
    }

    @ProxyMethod("createSession")
    public static class CreateSession extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "createSession args=" + (args == null ? 0 : args.length));
            rewriteCallerPackage(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("uninstall")
    public static class Uninstall extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "uninstall args=" + (args == null ? 0 : args.length));
            rewriteCallerPackage(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("registerCallback")
    public static class RegisterCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "registerCallback");
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                Slog.w(TAG, "registerCallback ignored: " + e.getCause());
                return null;
            }
        }
    }

    @ProxyMethod("unregisterCallback")
    public static class UnregisterCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "unregisterCallback");
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                Slog.w(TAG, "unregisterCallback ignored: " + e.getCause());
                return null;
            }
        }
    }
}
