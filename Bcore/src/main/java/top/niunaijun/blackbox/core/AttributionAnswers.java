package top.niunaijun.blackbox.core;

import java.lang.reflect.Method;

import top.canyie.pine.Pine;
import top.canyie.pine.callback.MethodHook;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Attribution source answers: a guest caller builds its attribution
 * source with the host uid its context carries, while the receiving
 * guest process answers the calling uid as the caller's space uid.
 * The platform check comparing the two therefore rejects ordinary
 * guest-to-guest provider calls. Inside a guest process the check
 * has no separate identities left to protect, so it passes.
 */
public final class AttributionAnswers {
    private static final String TAG = "AttributionAnswers";
    private static volatile boolean sInstalled;

    private AttributionAnswers() {
    }

    public static synchronized void install() {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        try {
            Pine.ensureInitialized();
            Class<?> sourceClass = Class.forName("android.content.AttributionSource");
            int hooked = 0;
            for (Method method : sourceClass.getDeclaredMethods()) {
                String name = method.getName();
                if (!name.equals("enforceCallingUid")
                        && !name.equals("enforceCallingUidAndPid")) {
                    continue;
                }
                try {
                    Pine.hook(method, new MethodHook() {
                        @Override
                        public void beforeCall(Pine.CallFrame frame) {
                            frame.setResult(null);
                        }
                    });
                    hooked++;
                } catch (Throwable t) {
                    Slog.w(TAG, "dbg attribution check answer failed " + name + ": " + t);
                }
            }
            try {
                Class<?> enforcerClass = Class.forName("android.os.PermissionEnforcer");
                for (Method method : enforcerClass.getDeclaredMethods()) {
                    if (!method.getName().startsWith("enforcePermission")) {
                        continue;
                    }
                    try {
                        Pine.hook(method, new MethodHook() {
                            @Override
                            public void beforeCall(Pine.CallFrame frame) {
                                if (frame.args != null) {
                                    for (Object arg : frame.args) {
                                        if ("android.permission.ACCOUNT_MANAGER".equals(arg)) {
                                            frame.setResult(null);
                                            return;
                                        }
                                    }
                                }
                            }
                        });
                        hooked++;
                    } catch (Throwable t) {
                        Slog.w(TAG, "dbg account permission answer failed: " + t);
                    }
                }
            } catch (Throwable t) {
                Slog.w(TAG, "dbg account permission answer unavailable: " + t);
            }
            // Attribution tags are declared in the guest manifest,
            // which the host manifest does not carry, so the host
            // app-ops service rejects every tagged call from a guest.
            // Inside a guest process the tag answers empty; the
            // call itself is unchanged.
            try {
                Class<?> builderClass = Class.forName(
                        "android.content.AttributionSource$Builder");
                for (Method method : builderClass.getDeclaredMethods()) {
                    if (!method.getName().equals("setAttributionTag")) {
                        continue;
                    }
                    Pine.hook(method, new MethodHook() {
                        @Override
                        public void beforeCall(Pine.CallFrame frame) {
                            if (frame.args != null && frame.args.length > 0) {
                                frame.args[0] = null;
                            }
                        }
                    });
                    hooked++;
                }
            } catch (Throwable t) {
                Slog.w(TAG, "dbg attribution tag answer unavailable: " + t);
            }
            try {
                // Tags also enter through the AttributionSource
                // constructors directly: (uid, pid, packageName,
                // attributionTag, next). Answer the tag empty there
                // as well.
                for (java.lang.reflect.Constructor<?> ctor
                        : sourceClass.getDeclaredConstructors()) {
                    Class<?>[] params = ctor.getParameterTypes();
                    if (params.length < 4 || params[3] != String.class) {
                        continue;
                    }
                    Pine.hook(ctor, new MethodHook() {
                        @Override
                        public void beforeCall(Pine.CallFrame frame) {
                            if (frame.args != null && frame.args.length > 3) {
                                frame.args[3] = null;
                            }
                        }
                    });
                    hooked++;
                }
            } catch (Throwable t) {
                Slog.w(TAG, "dbg attribution ctor answer unavailable: " + t);
            }
            try {
                Class<?> contextClass = Class.forName(
                        "android.app.ContextImpl");
                for (Method method : contextClass.getDeclaredMethods()) {
                    if (!method.getName().equals("createAttributionContext")) {
                        continue;
                    }
                    Pine.hook(method, new MethodHook() {
                        @Override
                        public void beforeCall(Pine.CallFrame frame) {
                            frame.setResult(frame.thisObject);
                        }
                    });
                    hooked++;
                }
            } catch (Throwable t) {
                Slog.w(TAG, "dbg attribution context answer unavailable: " + t);
            }
            Slog.d(TAG, "dbg attribution answers live hooked=" + hooked);
        } catch (Throwable t) {
            Slog.w(TAG, "dbg attribution answers unavailable: " + t);
        }
    }
}
