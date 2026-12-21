package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.content.pm.BRUserInfo;
import black.android.os.BRIUserManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;


public class IUserManagerProxy extends BinderInvocationStub {
    public IUserManagerProxy() {
        super(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIUserManagerStub.get().asInterface(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.USER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getApplicationRestrictions")
    public static class GetApplicationRestrictions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            args[0] = BlackBoxCore.getHostPkg();
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getApplicationRestrictionsForUser")
    public static class GetApplicationRestrictionsForUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Space packages carry no host restrictions; the host
            // service only answers system/root callers here.
            return new Bundle();
        }
    }

    @ProxyMethod("getProfileParent")
    public static class GetProfileParent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("getUsers")
    public static class getUsers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return new ArrayList<>();
        }
    }

    @ProxyMethod("isUserUnlocked")
    public static class IsUserUnlocked extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return true;
        }
    }

    @ProxyMethod("isUserUnlockingOrUnlocked")
    public static class IsUserUnlockingOrUnlocked extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return true;
        }
    }

    @ProxyMethod("isUserRunning")
    public static class IsUserRunning extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return true;
        }
    }

    @ProxyMethod("getUserInfo")
    public static class GetUserInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            int userId = args != null && args.length > 0
                    && args[0] instanceof Integer ? (Integer) args[0]
                    : BActivityThread.getUserId();
            return BRUserInfo.get()._new(userId, "User " + userId,
                    userId == 0 ? BRUserInfo.get().FLAG_PRIMARY() : 0);
        }
    }

    @ProxyMethod("getProfileType")
    public static class GetProfileType extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return "android.os.usertype.full.PRIMARY";
        }
    }

    @ProxyMethod("hasBadge")
    public static class HasBadge extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // Each space answers as its own primary user, so no
            // badge; forwarding the space user id to the host
            // service is rejected as cross-user.
            Slog.d("IUserManagerProxy", "hasBadge answer false");
            return false;
        }
    }

    @ProxyMethod("getMainUserId")
    public static class GetMainUserId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // The space user is its own main user. Forwarding to the
            // host service is rejected: it requires a user-management
            // permission the guest process does not hold, and callers
            // such as the account sign-in screen crash on it.
            int userId = BActivityThread.getUserId();
            Slog.d("IUserManagerProxy", "getMainUserId answer " + userId);
            return userId;
        }
    }

    @ProxyMethod("isProfile")
    public static class IsProfile extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }
}
