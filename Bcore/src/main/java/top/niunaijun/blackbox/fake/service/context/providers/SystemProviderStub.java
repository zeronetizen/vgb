package top.niunaijun.blackbox.fake.service.context.providers;

import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IInterface;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ContextCompat;


/**
 * Wrapper for host system providers (settings, media, telephony).
 *
 * Device config (Settings.Config / DeviceConfig) is answered
 * from a space-local store instead of the host settings
 * provider: the host provider requires a permission the space
 * identity does not hold on the host, and the values are
 * space-scoped by definition. Reads of unset keys answer
 * absent (callers use their own defaults), writes stay in the
 * space store, nothing is invented and nothing leaks to the
 * host config table.
 */
public class SystemProviderStub extends ClassInvocationStub implements BContentProvider {
    private static final String TAG = "SystemProviderStub";
    private static final ConcurrentHashMap<String, String> sConfigStore =
            new ConcurrentHashMap<>();

    private IInterface mBase;

    @Override
    public IInterface wrapper(IInterface contentProviderProxy, String appPkg) {
        mBase = contentProviderProxy;
        injectHook();
        return (IInterface) getProxyInvocation();
    }

    @Override
    protected Object getWho() {
        return mBase;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {

    }

    @Override
    protected void onBindMethod() {

    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("asBinder".equals(method.getName())) {
            return method.invoke(mBase, args);
        }

        String methodName = method.getName();

        if ("call".equals(methodName)) {
            Bundle configAnswer = answerDeviceConfigCall(args);
            if (configAnswer != null) {
                return configAnswer;
            }
            if (args != null) {
                Class<?> attributionSourceClass = BRAttributionSource.getRealClass();
                for (int i = 0; i < args.length; i++) {
                    Object arg = args[i];

                    if (arg != null && attributionSourceClass != null &&
                            arg.getClass().getName().equals(attributionSourceClass.getName())) {
                        ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
                    }
                }
            }
            return method.invoke(mBase, args);
        }

        if ("query".equals(methodName) && args != null) {
            for (Object arg : args) {
                if (arg instanceof Uri) {
                    String uri = arg.toString();
                    if (uri.startsWith("content://settings/config")) {
                        Slog.d(TAG, "device config query answered locally uri=" + uri);
                        return new MatrixCursor(new String[]{"name", "value"});
                    }
                }
            }
        }

        if (args != null && args.length > 0) {
            Object arg = args[0];
            if (arg instanceof String) {
                String authority = (String) arg;

                if (!isSystemProviderAuthority(authority)) {
                    args[0] = BlackBoxCore.getHostPkg();
                }
            } else if (arg != null) {
                Class<?> attrSourceClass = BRAttributionSource.getRealClass();

                if (attrSourceClass != null && arg.getClass().getName().equals(attrSourceClass.getName())) {
                    ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
                }
            }
        }
        return method.invoke(mBase, args);
    }

    /**
     * Answer a settings provider call() for the config table.
     * Returns null when the call is not a device config call.
     * IContentProvider.call shape: (attribution, authority,
     * method, arg, extras) with older variants dropping the
     * attribution/authority slots, so locate the strings.
     */
    private Bundle answerDeviceConfigCall(Object[] args) {
        if (args == null) return null;
        String authority = null;
        String callMethod = null;
        String name = null;
        Bundle extras = null;
        int stringsSeen = 0;
        for (Object arg : args) {
            if (arg instanceof Bundle) {
                extras = (Bundle) arg;
            } else if (arg instanceof String) {
                stringsSeen++;
                if (stringsSeen == 1) {
                    authority = (String) arg;
                } else if (stringsSeen == 2) {
                    callMethod = (String) arg;
                } else if (stringsSeen == 3) {
                    name = (String) arg;
                }
            }
        }
        if (callMethod == null || !callMethod.endsWith("_config")) {
            return null;
        }
        if (authority != null && !"settings".equals(authority)
                && !"GET_config".equals(callMethod)
                && !"LIST_config".equals(callMethod)
                && !"PUT_config".equals(callMethod)
                && !"DELETE_config".equals(callMethod)
                && !"SET_ALL_config".equals(callMethod)) {
            return null;
        }
        Slog.d(TAG, "device config call method=" + callMethod
                + " name=" + name
                + " extrasKeys=" + (extras == null ? "null"
                        : new ArrayList<>(extras.keySet()))
                + " storeSize=" + sConfigStore.size());
        Bundle answer = new Bundle();
        switch (callMethod) {
            case "GET_config": {
                String value = name == null ? null : sConfigStore.get(name);
                answer.putString("value", value);
                break;
            }
            case "LIST_config": {
                String prefix = extras == null ? null
                        : extras.getString("_prefix");
                if (prefix == null && name != null) {
                    prefix = name;
                }
                HashMap<String, String> values = new HashMap<>();
                for (Map.Entry<String, String> entry : sConfigStore.entrySet()) {
                    if (prefix == null || entry.getKey().startsWith(prefix)) {
                        values.put(entry.getKey(), entry.getValue());
                    }
                }
                // Framework readers look the map up under a fixed
                // bundle key that varies by release; carry the same
                // map under the known candidate keys.
                answer.putSerializable("value", values);
                answer.putSerializable("_flags", values);
                answer.putSerializable("flags", values);
                answer.putSerializable("values", values);
                answer.putSerializable("config_list", values);
                answer.putSerializable("list", values);
                if (prefix != null) {
                    answer.putSerializable(prefix, values);
                }
                answer.putStringArrayList("names",
                        new ArrayList<>(values.keySet()));
                break;
            }
            case "PUT_config": {
                String value = extras == null ? null
                        : extras.getString("value");
                if (name != null) {
                    if (value == null) {
                        sConfigStore.remove(name);
                    } else {
                        sConfigStore.put(name, value);
                    }
                }
                answer.putString("value", value);
                break;
            }
            case "DELETE_config": {
                if (name != null) {
                    sConfigStore.remove(name);
                }
                break;
            }
            case "SET_ALL_config": {
                String prefix = extras == null ? null
                        : extras.getString("_prefix");
                Object flags = extras == null ? null
                        : extras.getSerializable("_flags");
                if (prefix != null) {
                    sConfigStore.keySet().removeIf(
                            key -> key.startsWith(prefix));
                }
                if (flags instanceof Map) {
                    for (Map.Entry<?, ?> entry : ((Map<?, ?>) flags).entrySet()) {
                        if (entry.getKey() != null && entry.getValue() != null) {
                            sConfigStore.put(String.valueOf(entry.getKey()),
                                    String.valueOf(entry.getValue()));
                        }
                    }
                }
                answer.putInt("result", 0);
                break;
            }
            default:
                break;
        }
        return answer;
    }

    private boolean isSystemProviderAuthority(String authority) {
        if (authority == null) return false;

        return authority.equals("settings") ||
               authority.equals("media") ||
               authority.equals("downloads") ||
               authority.equals("contacts") ||
               authority.equals("call_log") ||
               authority.equals("telephony") ||
               authority.equals("calendar") ||
               authority.equals("browser") ||
               authority.equals("user_dictionary") ||
               authority.equals("applications") ||
               authority.startsWith("com.android.") ||
               authority.startsWith("android.");
    }
}
