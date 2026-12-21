package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Lock-state answers inside the guest process. The space user is
 * always unlocked (same answer IUserManagerProxy gives), so device
 * lock queries answer unlocked here as well; forwarding the host
 * lock state made guest code report the space user as locked.
 */
public class IKeyguardServiceProxy extends BinderInvocationStub {
    public IKeyguardServiceProxy() {
        super(BRServiceManager.get().getService(Context.KEYGUARD_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            Class<?> stub = Class.forName(
                    "com.android.internal.policy.IKeyguardService$Stub");
            Method asInterface = stub.getMethod("asInterface",
                    android.os.IBinder.class);
            return asInterface.invoke(null, BRServiceManager.get()
                    .getService(Context.KEYGUARD_SERVICE));
        } catch (Throwable t) {
            Slog.w("IKeyguardServiceProxy", "dbg keyguard who unavailable: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.KEYGUARD_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("isDeviceLocked")
    public static class IsDeviceLocked extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }

    @ProxyMethod("isKeyguardLocked")
    public static class IsKeyguardLocked extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }

    @ProxyMethod("isKeyguardSecure")
    public static class IsKeyguardSecure extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }

    @ProxyMethod("isDeviceSecure")
    public static class IsDeviceSecure extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }
}
