package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.Collections;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;

/**
 * Subscription service answers for the space. The space holds no
 * SIM subscriptions of its own, and the host service requires a
 * privileged phone-state permission the space identity does not
 * hold, so subscription queries answer empty instead of failing
 * with a permission error in guest background work.
 */
public class ISubProxy extends BinderInvocationStub {
    public static final String TAG = "ISubProxy";
    private static final String SERVICE_NAME = "isub";

    public ISubProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
        if (binder == null) {
            return null;
        }
        try {
            Class<?> stub = Class.forName("com.android.internal.telephony.ISub$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, binder);
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
    }

    @Override
    public boolean isBadEnv() {
        return getWho() == null;
    }

    @ProxyMethod("getActiveSubIdList")
    public static class GetActiveSubIdList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return new int[0];
        }
    }

    @ProxyMethod("getActiveSubscriptionInfoList")
    public static class GetActiveSubscriptionInfoList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return Collections.emptyList();
        }
    }

    @ProxyMethod("getAllSubInfoList")
    public static class GetAllSubInfoList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return Collections.emptyList();
        }
    }

    @ProxyMethod("getActiveSubInfoCount")
    public static class GetActiveSubInfoCount extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return 0;
        }
    }

    @ProxyMethod("getActiveSubInfoCountMax")
    public static class GetActiveSubInfoCountMax extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return 0;
        }
    }

    @ProxyMethod("getDefaultSubId")
    public static class GetDefaultSubId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return -1;
        }
    }

    @ProxyMethod("getDefaultDataSubId")
    public static class GetDefaultDataSubId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return -1;
        }
    }

    @ProxyMethod("getDefaultVoiceSubId")
    public static class GetDefaultVoiceSubId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return -1;
        }
    }

    @ProxyMethod("getDefaultSmsSubId")
    public static class GetDefaultSmsSubId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return -1;
        }
    }
}
