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
            Slog.d(TAG, "dbg attribution answers live hooked=" + hooked);
        } catch (Throwable t) {
            Slog.w(TAG, "dbg attribution answers unavailable: " + t);
        }
    }
}
