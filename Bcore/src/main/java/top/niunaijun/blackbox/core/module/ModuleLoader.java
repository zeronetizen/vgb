package top.niunaijun.blackbox.core.module;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.InMemoryDexClassLoader;
import top.canyie.pine.Pine;
import top.canyie.pine.callback.MethodHook;
import top.niunaijun.blackbox.moduleapi.CallParams;
import top.niunaijun.blackbox.moduleapi.MethodCallback;
import top.niunaijun.blackbox.moduleapi.ModuleContext;
import top.niunaijun.blackbox.moduleapi.ModuleEntry;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest-side module loading. Called from the bind step once the guest
 * class loader is ready and before the guest application object is
 * created. Enabled modules whose scope contains the guest package
 * are loaded from the module store: dex bytes are read from the
 * stored package and defined in memory, with the body class loader
 * as parent so the moduleapi classes are the same copy on both
 * sides. Each module is isolated: a failure is logged and loading
 * continues with the next module and with the guest itself.
 */
public final class ModuleLoader {

    static final String TAG = "ModuleLoader";

    private ModuleLoader() {
    }

    public static void loadForGuest(String guestPackage, String processName,
                                    ClassLoader guestLoader) {
        List<ModuleStore.Record> records = ModuleStore.list();
        int matched = 0;
        int loaded = 0;
        for (ModuleStore.Record r : records) {
            if (!r.enabled || !r.inScope(guestPackage)
                    || !r.inSpace(top.niunaijun.blackbox.BlackBoxCore.getUserId())) {
                continue;
            }
            matched++;
            try {
                loadOne(r, guestPackage, processName, guestLoader);
                loaded++;
            } catch (Throwable t) {
                Slog.w(TAG, "dbg module load failed package="
                        + r.packageName + " guest=" + guestPackage, t);
            }
        }
        Slog.d(TAG, "dbg module pass guest=" + guestPackage
                + " process=" + processName
                + " registry=" + records.size()
                + " matched=" + matched + " loaded=" + loaded);
    }

    private static void loadOne(ModuleStore.Record r, String guestPackage,
                                String processName, ClassLoader guestLoader)
            throws Exception {
        File apk = new File(ModuleStore.dir(), r.file);
        List<ByteBuffer> dexes = readDexes(apk);
        if (dexes.isEmpty()) {
            throw new IllegalStateException("no dex in " + apk);
        }
        ClassLoader parent = ModuleLoader.class.getClassLoader();
        InMemoryDexClassLoader loader = new InMemoryDexClassLoader(
                dexes.toArray(new ByteBuffer[0]), parent);
        Class<?> entryClass = Class.forName(r.entry, true, loader);
        Object instance = entryClass.getDeclaredConstructor().newInstance();
        if (!(instance instanceof ModuleEntry)) {
            throw new IllegalStateException(
                    r.entry + " does not implement ModuleEntry");
        }
        Slog.d(TAG, "dbg module loading package=" + r.packageName
                + " entry=" + r.entry + " dexCount=" + dexes.size()
                + " guest=" + guestPackage);
        ((ModuleEntry) instance).onLoad(
                new GuestContext(guestPackage, processName, guestLoader));
        Slog.d(TAG, "dbg module loaded package=" + r.packageName
                + " guest=" + guestPackage);
    }

    private static List<ByteBuffer> readDexes(File apk) throws Exception {
        List<ByteBuffer> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (name.startsWith("classes") && name.endsWith(".dex")
                        && !name.contains("/")) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (java.io.InputStream in = zip.getInputStream(e)) {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                        }
                    }
                    out.add(ByteBuffer.wrap(bos.toByteArray()));
                }
            }
        }
        return out;
    }

    private static final class GuestContext implements ModuleContext {
        private final String guestPackage;
        private final String processName;
        private final ClassLoader guestLoader;

        GuestContext(String guestPackage, String processName,
                     ClassLoader guestLoader) {
            this.guestPackage = guestPackage;
            this.processName = processName;
            this.guestLoader = guestLoader;
        }

        @Override
        public String guestPackageName() {
            return guestPackage;
        }

        @Override
        public String processName() {
            return processName;
        }

        @Override
        public ClassLoader guestClassLoader() {
            return guestLoader;
        }

        @Override
        public Method findMethod(String className, String methodName,
                                 String... paramTypeNames) throws Exception {
            Class<?> clazz = Class.forName(className, false, guestLoader);
            Class<?>[] types = new Class<?>[paramTypeNames.length];
            for (int i = 0; i < paramTypeNames.length; i++) {
                types[i] = resolveType(paramTypeNames[i]);
            }
            Method m = clazz.getDeclaredMethod(methodName, types);
            m.setAccessible(true);
            Slog.d(TAG, "dbg findMethod ok " + className + "#" + methodName
                    + " params=" + paramTypeNames.length);
            return m;
        }

        private Class<?> resolveType(String name) throws Exception {
            switch (name) {
                case "boolean": return boolean.class;
                case "byte": return byte.class;
                case "char": return char.class;
                case "short": return short.class;
                case "int": return int.class;
                case "long": return long.class;
                case "float": return float.class;
                case "double": return double.class;
                case "void": return void.class;
                default:
                    if (name.endsWith("[]")) {
                        Class<?> base = resolveType(
                                name.substring(0, name.length() - 2));
                        return java.lang.reflect.Array
                                .newInstance(base, 0).getClass();
                    }
                    return Class.forName(name, false, guestLoader);
            }
        }

        @Override
        public void replace(Method method, MethodCallback callback)
                throws Exception {
            Pine.ensureInitialized();
            Pine.hook(method, new Bridge(method, callback));
            Slog.d(TAG, "dbg fook installed method="
                    + method.getDeclaringClass().getName()
                    + "#" + method.getName()
                    + " guest=" + guestPackage);
        }
    }

    /** Bridges the module callback shape onto the engine callback. */
    private static final class Bridge extends MethodHook {
        private final Method method;
        private final MethodCallback callback;
        private final ThreadLocal<Deque<CallParams>> stack =
                ThreadLocal.withInitial(ArrayDeque::new);

        Bridge(Method method, MethodCallback callback) {
            this.method = method;
            this.callback = callback;
        }

        @Override
        public void beforeCall(Pine.CallFrame frame) {
            CallParams params = new CallParams(
                    method, frame.thisObject, frame.args);
            stack.get().push(params);
            try {
                callback.before(params);
            } catch (Throwable t) {
                Slog.w(TAG, "dbg module before failed method="
                        + method.getName(), t);
                return;
            }
            frame.thisObject = params.thisObject;
            frame.args = params.args;
            if (params.isResultSet()) {
                frame.setResult(params.getResult());
            }
        }

        @Override
        public void afterCall(Pine.CallFrame frame) {
            Deque<CallParams> deque = stack.get();
            CallParams params = deque.isEmpty()
                    ? new CallParams(method, frame.thisObject, frame.args)
                    : deque.pop();
            params.seedResult(frame.getResult());
            try {
                callback.after(params);
            } catch (Throwable t) {
                Slog.w(TAG, "dbg module after failed method="
                        + method.getName(), t);
                return;
            }
            if (params.isResultSet()) {
                frame.setResult(params.getResult());
            }
        }
    }
}
