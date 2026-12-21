package top.niunaijun.blackbox.fake.service;

import android.os.LocaleList;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Per-app locale answers inside the guest process. The host locale
 * service requires CHANGE_CONFIGURATION / READ_APP_SPECIFIC_LOCALES
 * for the guest package name, which the host uid does not hold, so
 * forwarding crashes the caller. Inside the space the answer is the
 * standard empty locale list (follow system), and setting locales
 * is accepted as a no-op for the guest.
 */
public class ILocaleManagerProxy extends BinderInvocationStub {
    public ILocaleManagerProxy() {
        super(BRServiceManager.get().getService("locale"));
    }

    @Override
    protected Object getWho() {
        try {
            Class<?> stub = Class.forName("android.app.ILocaleManager$Stub");
            Method asInterface = stub.getMethod("asInterface",
                    android.os.IBinder.class);
            return asInterface.invoke(null,
                    BRServiceManager.get().getService("locale"));
        } catch (Throwable t) {
            Slog.w("ILocaleManagerProxy", "dbg locale who unavailable: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("locale");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getApplicationLocales")
    public static class GetApplicationLocales extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return LocaleList.getEmptyLocaleList();
        }
    }

    @ProxyMethod("setApplicationLocales")
    public static class SetApplicationLocales extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return null;
        }
    }
}
