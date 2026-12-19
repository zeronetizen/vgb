package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Base64;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.system.ServiceManager;
import top.niunaijun.blackbox.core.system.credential.IBCredentialStoreService;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ProxyMethods;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Space answer surface for the platform credential service
 * (sdk 34+). A guest request that reaches the host service is
 * attributed to the body package, so its origin answer would
 * carry the body certificate instead of the guest one, unlike
 * the in-process wiring used below sdk 34. Requests are
 * therefore answered here with the guest package, space user
 * and guest certificate, through the same body store. The
 * native system provider shape stays for callers outside a
 * space, where the body identity is the real caller.
 */
public class ICredentialManagerProxy extends BinderInvocationStub {
    public static final String TAG = "CredentialManagerStub";
    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor();
    private static ICredentialManagerProxy instance;

    public ICredentialManagerProxy() {
        super(BRServiceManager.get().getService(Context.CREDENTIAL_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            Class<?> stub = Class.forName(
                    "android.credentials.ICredentialManager$Stub");
            Method asInterface = stub.getMethod("asInterface",
                    IBinder.class);
            return asInterface.invoke(null, BRServiceManager.get()
                    .getService(Context.CREDENTIAL_SERVICE));
        } catch (Throwable t) {
            Slog.w(TAG, "platform credential service unavailable: " + t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        instance = this;
        replaceSystemService(Context.CREDENTIAL_SERVICE);
        Slog.d(TAG, "credential service answer surface live guest="
                + BlackBoxCore.getAppPackageName());
    }

    /**
     * The platform manager object is cached per context and may
     * already wrap the host service, so place a manager backed
     * by this answer surface into the guest context cache.
     */
    public static void installInto(Context context) {
        if (Build.VERSION.SDK_INT < 34 || instance == null
                || context == null) {
            return;
        }
        try {
            Context base = context;
            int deep = 0;
            while (base instanceof ContextWrapper && deep++ < 10) {
                Context next = ((ContextWrapper) base).getBaseContext();
                if (next == null || next == base) break;
                base = next;
            }
            Field cacheField = null;
            Class<?> type = base.getClass();
            while (type != null && cacheField == null) {
                try {
                    cacheField = type.getDeclaredField("mServiceCache");
                } catch (NoSuchFieldException e) {
                    type = type.getSuperclass();
                }
            }
            if (cacheField == null) {
                Slog.w(TAG, "context service cache not found");
                return;
            }
            cacheField.setAccessible(true);
            Object cache = cacheField.get(base);
            if (cache == null) return;
            Class<?> managerClass = Class.forName(
                    "android.credentials.CredentialManager");
            Class<?> serviceClass = Class.forName(
                    "android.credentials.ICredentialManager");
            Constructor<?> ctor = managerClass.getDeclaredConstructor(
                    Context.class, serviceClass);
            ctor.setAccessible(true);
            Object manager = ctor.newInstance(context,
                    instance.getProxyInvocation());
            Object previous;
            if (cache instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) cache;
                previous = map.put(Context.CREDENTIAL_SERVICE, manager);
            } else if (cache instanceof Object[]) {
                Object[] array = (Object[]) cache;
                Object fetched = context.getSystemService(
                        Context.CREDENTIAL_SERVICE);
                int index = -1;
                for (int i = 0; i < array.length; i++) {
                    if (array[i] == fetched && fetched != null) {
                        index = i;
                        break;
                    }
                }
                Slog.d(TAG, "credential manager cache slot=" + index
                        + " fetched=" + (fetched != null)
                        + " context=" + context.getClass().getSimpleName()
                        + " baseId=" + System.identityHashCode(base)
                        + " arrayId=" + System.identityHashCode(array));
                if (index < 0) {
                    Slog.w(TAG, "credential manager slot not found");
                    return;
                }
                previous = array[index];
                array[index] = manager;
            } else {
                Slog.w(TAG, "context service cache shape "
                        + cache.getClass().getName());
                return;
            }
            Slog.d(TAG, "credential manager answer installed guest="
                    + BlackBoxCore.getAppPackageName()
                    + " previous=" + (previous != null));
        } catch (Throwable t) {
            Slog.w(TAG, "credential manager answer install failed", t);
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    private static IBCredentialStoreService store() {
        IBinder binder = BlackBoxCore.get()
                .getService(ServiceManager.CREDENTIAL_STORE);
        return IBCredentialStoreService.Stub.asInterface(binder);
    }

    /** Origin answer from the guest package certificate. */
    static String guestOrigin() {
        try {
            String pkg = BlackBoxCore.getAppPackageName();
            Context ctx = BActivityThread.getApplication();
            if (ctx == null) ctx = BlackBoxCore.getContext();
            PackageInfo info = ctx.getPackageManager().getPackageInfo(
                    pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            Signature[] sigs = info.signingInfo == null ? null
                    : info.signingInfo.getApkContentsSigners();
            if (sigs != null && sigs.length > 0) {
                byte[] hash = MessageDigest.getInstance("SHA-256")
                        .digest(sigs[0].toByteArray());
                return "android:apk-key-hash:" + Base64.encodeToString(
                        hash, Base64.URL_SAFE | Base64.NO_PADDING
                                | Base64.NO_WRAP);
            }
        } catch (Exception e) {
            Slog.w(TAG, "origin compute failed", e);
        }
        return "android:apk-key-hash:unknown";
    }

    /** Find the request JSON inside a request bundle tree. */
    static String findRequestJson(Object node, int depth) {
        if (node == null || depth > 4) return null;
        if (node instanceof String) {
            String s = (String) node;
            if (s.startsWith("{") && s.contains("challenge")) {
                try {
                    new JSONObject(s);
                    return s;
                } catch (Exception ignored) {
                }
            }
            return null;
        }
        if (node instanceof Bundle) {
            Bundle bundle = (Bundle) node;
            Set<String> keys = bundle.keySet();
            for (String key : keys) {
                String found = findRequestJson(bundle.get(key), depth + 1);
                if (found != null) return found;
            }
            return null;
        }
        if (node instanceof List) {
            for (Object item : (List<?>) node) {
                String found = findRequestJson(item, depth + 1);
                if (found != null) return found;
            }
            return null;
        }
        // Request and option objects expose their bundle through a
        // getter; try the known shapes without naming hidden types.
        for (String getter : new String[]{"getCredentialData",
                "getCredentialOptions", "getData",
                "getCredentialRetrievalData", "getRequestData",
                "getCandidateQueryData"}) {
            try {
                Method m = node.getClass().getMethod(getter);
                String found = findRequestJson(m.invoke(node), depth + 1);
                if (found != null) return found;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object newPlatformObject(String className,
                                            Object... args)
            throws Exception {
        Class<?> clazz = Class.forName(className);
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            Class<?>[] types = ctor.getParameterTypes();
            if (types.length != args.length) continue;
            boolean match = true;
            for (int i = 0; i < types.length; i++) {
                if (args[i] != null
                        && !types[i].isInstance(args[i])
                        && !(types[i] == boolean.class
                        && args[i] instanceof Boolean)) {
                    match = false;
                    break;
                }
            }
            if (!match) continue;
            ctor.setAccessible(true);
            return ctor.newInstance(args);
        }
        throw new NoSuchMethodException(className + " ctor");
    }

    private static Bundle responseBundle(String responseJson) {
        Bundle bundle = new Bundle();
        bundle.putString("androidx.credentials.BUNDLE_KEY_RESPONSE_JSON",
                responseJson);
        bundle.putString(
                "androidx.credentials.BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON",
                responseJson);
        bundle.putString(
                "androidx.credentials.BUNDLE_KEY_REGISTRATION_RESPONSE_JSON",
                responseJson);
        return bundle;
    }

    private static void callbackResponse(Object callback, Object response) {
        try {
            for (Method m : callback.getClass().getMethods()) {
                if (m.getName().equals("onResponse")
                        && m.getParameterTypes().length == 1) {
                    m.invoke(callback, response);
                    return;
                }
            }
            Slog.w(TAG, "callback has no onResponse");
        } catch (Throwable t) {
            Slog.w(TAG, "callback response failed", t);
        }
    }

    private static void callbackError(Object callback, String type,
                                      String message) {
        try {
            for (Method m : callback.getClass().getMethods()) {
                if (m.getName().equals("onError")
                        && m.getParameterTypes().length == 2) {
                    m.invoke(callback, type, message);
                    return;
                }
            }
            Slog.w(TAG, "callback has no onError");
        } catch (Throwable t) {
            Slog.w(TAG, "callback error failed", t);
        }
    }

    private static Object lastCallback(Object[] args) {
        if (args == null) return null;
        for (int i = args.length - 1; i >= 0; i--) {
            Object arg = args[i];
            if (arg == null || arg instanceof String
                    || arg instanceof Number
                    || arg instanceof Bundle) {
                continue;
            }
            for (Method m : arg.getClass().getMethods()) {
                if (m.getName().equals("onResponse")
                        || m.getName().equals("onSuccess")) {
                    return arg;
                }
            }
        }
        return null;
    }

    private static String errorCode(String result) {
        try {
            return new JSONObject(result).optString("error", "");
        } catch (Exception e) {
            return "";
        }
    }

    @ProxyMethods({"createCredential", "executeCreateCredential"})
    public static class CreateCredential extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args)
                throws Throwable {
            String requestJson = findRequestJson(args[0], 0);
            Object callback = lastCallback(args);
            Slog.d(TAG, "create request guest="
                    + BlackBoxCore.getAppPackageName() + " user="
                    + BActivityThread.getUserId() + " jsonFound="
                    + (requestJson != null));
            if (requestJson == null || callback == null) {
                return forwardAsHost(who, method, args);
            }
            WORKER.execute(() -> {
                try {
                    String result = store().createCredential(
                            BlackBoxCore.getAppPackageName(),
                            BActivityThread.getUserId(),
                            requestJson, guestOrigin());
                    String code = errorCode(result);
                    if (code.isEmpty()) {
                        Object response = newPlatformObject(
                                "android.credentials.CreateCredentialResponse",
                                responseBundle(result));
                        callbackResponse(callback, response);
                    } else {
                        callbackError(callback, platformErrorType(code, true),
                                code);
                    }
                } catch (Throwable t) {
                    Slog.w(TAG, "create answer failed", t);
                    callbackError(callback,
                            "android.credentials.CreateCredentialException"
                                    + ".TYPE_UNKNOWN",
                            String.valueOf(t.getMessage()));
                }
            });
            return null;
        }
    }

    @ProxyMethods({"getCredential", "executeGetCredential"})
    public static class GetCredential extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args)
                throws Throwable {
            String requestJson = findRequestJson(args[0], 0);
            Object callback = lastCallback(args);
            Slog.d(TAG, "get request guest="
                    + BlackBoxCore.getAppPackageName() + " user="
                    + BActivityThread.getUserId() + " jsonFound="
                    + (requestJson != null));
            if (requestJson == null || callback == null) {
                return forwardAsHost(who, method, args);
            }
            WORKER.execute(() -> {
                try {
                    String result = store().getCredential(
                            BlackBoxCore.getAppPackageName(),
                            BActivityThread.getUserId(),
                            requestJson, guestOrigin());
                    String code = errorCode(result);
                    if (code.isEmpty()) {
                        Object credential = newPlatformObject(
                                "android.credentials.Credential",
                                "androidx.credentials"
                                        + ".TYPE_PUBLIC_KEY_CREDENTIAL",
                                responseBundle(result));
                        Object response = newPlatformObject(
                                "android.credentials.GetCredentialResponse",
                                credential);
                        callbackResponse(callback, response);
                    } else {
                        callbackError(callback,
                                platformErrorType(code, false), code);
                    }
                } catch (Throwable t) {
                    Slog.w(TAG, "get answer failed", t);
                    callbackError(callback,
                            "android.credentials.GetCredentialException"
                                    + ".TYPE_UNKNOWN",
                            String.valueOf(t.getMessage()));
                }
            });
            return null;
        }
    }

    @ProxyMethods({"prepareGetCredential", "executePrepareGetCredential"})
    public static class PrepareGetCredential extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            Object callback = lastCallback(args);
            Slog.d(TAG, "prepare get request guest="
                    + BlackBoxCore.getAppPackageName());
            if (callback == null) return null;
            WORKER.execute(() -> {
                try {
                    List<String> types = new ArrayList<>();
                    types.add("androidx.credentials"
                            + ".TYPE_PUBLIC_KEY_CREDENTIAL");
                    Object response = newPlatformObject(
                            "android.credentials"
                                    + ".PrepareGetCredentialResponse",
                            null, false, true, types);
                    callbackResponse(callback, response);
                } catch (Throwable t) {
                    Slog.w(TAG, "prepare answer failed", t);
                    callbackError(callback,
                            "android.credentials.GetCredentialException"
                                    + ".TYPE_UNKNOWN",
                            String.valueOf(t.getMessage()));
                }
            });
            return null;
        }
    }

    @ProxyMethods({"clearCredentialState", "executeClearCredentialState"})
    public static class ClearCredentialState extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            Object callback = lastCallback(args);
            Slog.d(TAG, "clear state request guest="
                    + BlackBoxCore.getAppPackageName());
            if (callback != null) {
                try {
                    Method onSuccess = callback.getClass()
                            .getMethod("onSuccess");
                    onSuccess.invoke(callback);
                } catch (Throwable t) {
                    Slog.w(TAG, "clear callback failed", t);
                }
            }
            return null;
        }
    }

    private static String platformErrorType(String code, boolean create) {
        String base = create
                ? "android.credentials.CreateCredentialException"
                : "android.credentials.GetCredentialException";
        switch (code) {
            case "cancelled":
                return base + ".TYPE_USER_CANCELED";
            case "no_credential":
                return base + ".TYPE_NO_CREDENTIAL";
            case "already_registered":
                return base + ".TYPE_INVALID_STATE";
            default:
                return base + ".TYPE_UNKNOWN";
        }
    }

    /** Fallback keeps the old host-attributed route. */
    private static Object forwardAsHost(Object who, Method method,
                                        Object[] args) throws Throwable {
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof String
                    && args[i].equals(BlackBoxCore.getAppPackageName())) {
                args[i] = BlackBoxCore.getHostPkg();
            }
        }
        Slog.d(TAG, "request forwarded as host package");
        try {
            return method.invoke(who, args);
        } catch (Throwable t) {
            throw t.getCause() == null ? t : t.getCause();
        }
    }
}
