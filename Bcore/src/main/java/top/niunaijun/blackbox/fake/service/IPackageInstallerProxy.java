package top.niunaijun.blackbox.fake.service;

import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;

/**
 * Package installer answers for guest processes.
 *
 * Session work is answered from the space point of view: a session a
 * guest creates collects the files the guest writes into a staging
 * directory owned by the host application, and committing the session
 * registers the package in the space registry through the body package
 * manager, so the installed guest shows up in the space list and does
 * not land on the host. Uninstall requests remove the space record.
 * Session queries list the sessions this process created. Everything
 * else that is not session work is passed through unchanged.
 */
public class IPackageInstallerProxy extends BinderInvocationStub {
    public static final String TAG = "PackageInstallerStub";

    private static final int FIRST_SESSION_ID = 910000;
    private static final AtomicInteger sNextSessionId = new AtomicInteger(FIRST_SESSION_ID);
    private static final Map<Integer, SpaceSession> sSessions = new ConcurrentHashMap<>();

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

    // ------------------------------------------------------------------
    // Space session bookkeeping
    // ------------------------------------------------------------------

    static class SpaceSession {
        final int id;
        final String installerPackage;
        final int userId;
        final File dir;
        final Binder binder = new Binder();
        volatile boolean committed;
        volatile boolean abandoned;
        volatile float progress;

        SpaceSession(int id, String installerPackage, int userId, File dir) {
            this.id = id;
            this.installerPackage = installerPackage;
            this.userId = userId;
            this.dir = dir;
        }
    }

    private static File sessionRoot() {
        File root = new File(BlackBoxCore.getContext().getCacheDir(), "installer-sessions");
        if (!root.exists()) {
            root.mkdirs();
        }
        return root;
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteTree(child);
                }
            }
        }
        file.delete();
    }

    private static Object emptySessions(Method method) {
        if (ParceledListSliceCompat.isReturnParceledListSlice(method)) {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
        return new ArrayList<>();
    }

    private static Object sessionList(Method method) {
        List<Object> infos = new ArrayList<>();
        for (SpaceSession session : sSessions.values()) {
            Object info = buildSessionInfo(session);
            if (info != null) {
                infos.add(info);
            }
        }
        if (ParceledListSliceCompat.isReturnParceledListSlice(method)) {
            return ParceledListSliceCompat.create(infos);
        }
        return infos;
    }

    private static Object buildSessionInfo(SpaceSession session) {
        try {
            Class<?> infoClass = Class.forName("android.content.pm.PackageInstaller$SessionInfo");
            Object info = infoClass.getDeclaredConstructor().newInstance();
            setField(info, "sessionId", session.id);
            setField(info, "installerPackageName", session.installerPackage);
            setField(info, "installerUid", android.os.Process.myUid());
            setField(info, "userId", session.userId);
            setField(info, "progress", session.progress);
            setField(info, "committed", session.committed);
            return info;
        } catch (Throwable t) {
            Slog.w(TAG, "session info build failed id=" + session.id + ": " + t);
            return null;
        }
    }

    private static void setField(Object target, String name, Object value) {
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static void sendResult(IntentSender sender, int status, String packageName,
                                   String message, int sessionId) {
        if (sender == null) {
            Slog.d(TAG, "result with no receiver status=" + status + " pkg=" + packageName);
            return;
        }
        Intent intent = new Intent();
        intent.putExtra(PackageInstaller.EXTRA_STATUS, status);
        intent.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, packageName);
        intent.putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message);
        intent.putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
        // The result receiver lives in the guest process. Sending through
        // the system intent sender would deliver to the host copy of the
        // guest package, so when the target intent can be read back from
        // the sender, deliver it through the guest broadcast path instead.
        Intent target = lookupRecordedIntent(sender);
        if (target == null) {
            target = extractTargetIntent(sender);
        }
        if (target != null) {
            try {
                Intent deliver = new Intent(target);
                deliver.putExtras(intent);
                android.app.Application app =
                        top.niunaijun.blackbox.app.BActivityThread.getApplication();
                if (app != null) {
                    app.sendBroadcast(deliver);
                    Slog.d(TAG, "result delivered in space status=" + status
                            + " pkg=" + packageName + " session=" + sessionId
                            + " action=" + deliver.getAction());
                    return;
                }
            } catch (Throwable t) {
                Slog.w(TAG, "space result delivery failed: " + t);
            }
        }
        try {
            sender.sendIntent(BlackBoxCore.getContext(), 0, intent, null, null);
            Slog.d(TAG, "result sent status=" + status + " pkg=" + packageName
                    + " session=" + sessionId);
        } catch (Throwable t) {
            Slog.w(TAG, "result send failed status=" + status + " pkg=" + packageName + ": " + t);
        }
    }

    private static final Map<IBinder, Intent> sResultIntents = new ConcurrentHashMap<>();

    /**
     * Broadcast pending intents created by the guest are recorded here
     * (keyed by their sender binder) so installer results can be
     * delivered to the guest receiver instead of the host copy.
     */
    public static void recordResultIntent(IBinder binder, Intent intent) {
        if (binder != null && intent != null) {
            sResultIntents.put(binder, new Intent(intent));
            Slog.d(TAG, "result intent recorded action=" + intent.getAction());
        }
    }

    private static Intent lookupRecordedIntent(IntentSender sender) {
        try {
            java.lang.reflect.Field target =
                    IntentSender.class.getDeclaredField("mTarget");
            target.setAccessible(true);
            Object value = target.get(sender);
            if (value instanceof IInterface) {
                Intent recorded = sResultIntents.get(((IInterface) value).asBinder());
                Slog.d(TAG, "result intent lookup found=" + (recorded != null));
                return recorded;
            }
        } catch (Throwable t) {
            Slog.w(TAG, "result intent lookup failed: " + t);
        }
        return null;
    }

    private static Intent extractTargetIntent(Object holder) {
        if (holder == null) {
            return null;
        }
        if (holder instanceof Intent) {
            return (Intent) holder;
        }
        Class<?> type = holder.getClass();
        StringBuilder shape = new StringBuilder();
        while (type != null && type != Object.class) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                shape.append(' ').append(field.getName())
                        .append(':').append(field.getType().getSimpleName());
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value instanceof Intent) {
                        Slog.d(TAG, "result target intent via " + field.getName()
                                + " shape:" + shape);
                        return (Intent) value;
                    }
                    if (value != null && field.getName().toLowerCase().contains("info")) {
                        Intent nested = extractTargetIntent(value);
                        if (nested != null) {
                            return nested;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            type = type.getSuperclass();
        }
        Slog.d(TAG, "result target intent not found shape:" + shape);
        // PendingIntent keeps its intent behind a hidden accessor on some
        // versions; try the common shapes before giving up.
        for (String methodName : new String[]{"getIntent", "getBaseIntent"}) {
            try {
                Method m = holder.getClass().getDeclaredMethod(methodName);
                m.setAccessible(true);
                Object value = m.invoke(holder);
                if (value instanceof Intent) {
                    return (Intent) value;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean isSpacePackage(String packageName) {
        return packageName != null && BlackBoxCore.getBPackageManager() != null
                && BlackBoxCore.getBPackageManager().getApplicationInfo(
                        packageName, 0, BlackBoxCore.getUserId()) != null;
    }

    // ------------------------------------------------------------------
    // Session object handed back to the guest framework
    // ------------------------------------------------------------------

    private static Object buildSessionObject(final SpaceSession session) throws Exception {
        Class<?> sessionInterface = Class.forName("android.content.pm.IPackageInstallerSession");
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                switch (name) {
                    case "asBinder":
                        return session.binder;
                    case "isBinderAlive":
                    case "pingBinder":
                        return true;
                    case "linkToDeath":
                    case "unlinkToDeath":
                        return true;
                    case "getInterfaceDescriptor":
                        return "android.content.pm.IPackageInstallerSession";
                    case "openWrite": {
                        String fileName = (String) args[0];
                        long offset = args.length > 1 && args[1] instanceof Number
                                ? ((Number) args[1]).longValue() : 0;
                        File target = new File(session.dir, new File(fileName).getName());
                        if (!session.dir.exists()) {
                            session.dir.mkdirs();
                        }
                        if (offset == 0 && target.exists()) {
                            target.delete();
                        }
                        Slog.d(TAG, "session " + session.id + " openWrite name=" + fileName
                                + " offset=" + offset);
                        return openWriteTarget(target, offset);
                    }
                    case "openRead": {
                        String fileName = (String) args[0];
                        File target = new File(session.dir, new File(fileName).getName());
                        Slog.d(TAG, "session " + session.id + " openRead name=" + fileName);
                        return ParcelFileDescriptor.open(target,
                                ParcelFileDescriptor.MODE_READ_ONLY);
                    }
                    case "getNames": {
                        List<String> names = new ArrayList<>();
                        File[] files = session.dir.listFiles();
                        if (files != null) {
                            for (File file : files) {
                                names.add(file.getName());
                            }
                        }
                        return names.toArray(new String[0]);
                    }
                    case "removeSplit": {
                        String splitName = (String) args[0];
                        File[] files = session.dir.listFiles();
                        if (files != null) {
                            for (File file : files) {
                                PackageInfo info = BlackBoxCore.getPackageManager()
                                        .getPackageArchiveInfo(file.getAbsolutePath(), 0);
                                if (info != null && info.splitNames != null) {
                                    for (String split : info.splitNames) {
                                        if (split.equals(splitName)) {
                                            file.delete();
                                        }
                                    }
                                }
                            }
                        }
                        Slog.d(TAG, "session " + session.id + " removeSplit " + splitName);
                        return null;
                    }
                    case "setStagingProgress":
                    case "setProgress":
                        if (args != null && args.length > 0 && args[0] instanceof Number) {
                            session.progress = ((Number) args[0]).floatValue();
                        }
                        return null;
                    case "addProgressListener":
                    case "removeProgressListener":
                    case "transfer":
                    case "setClientProgress":
                        return null;
                    case "fsync":
                        Slog.d(TAG, "session " + session.id + " fsync");
                        return null;
                    case "close":
                        Slog.d(TAG, "session " + session.id + " close");
                        return null;
                    case "abandon":
                        session.abandoned = true;
                        sSessions.remove(session.id);
                        deleteTree(session.dir);
                        Slog.d(TAG, "session " + session.id + " abandoned");
                        return null;
                    case "commit": {
                        IntentSender sender = null;
                        if (args != null) {
                            for (Object arg : args) {
                                if (arg instanceof IntentSender) {
                                    sender = (IntentSender) arg;
                                }
                            }
                        }
                        commitSession(session, sender);
                        return null;
                    }
                    case "getSessionId":
                        return session.id;
                    default:
                        Slog.d(TAG, "session " + session.id + " unhandled " + name);
                        Class<?> type = method.getReturnType();
                        if (type == boolean.class) return false;
                        if (type == int.class) return 0;
                        if (type == long.class) return 0L;
                        return null;
                }
            }
        };
        return Proxy.newProxyInstance(sessionInterface.getClassLoader(),
                new Class<?>[]{sessionInterface}, handler);
    }

    /**
     * The guest framework wraps the returned descriptor in a bridge
     * stream that speaks a small command protocol for fsync and close,
     * so the descriptor must come from the platform bridge that serves
     * that protocol into the target file. Fall back to the raw file
     * descriptor when the bridge is unavailable.
     */
    private static ParcelFileDescriptor openWriteTarget(File target, long offset)
            throws Exception {
        try {
            Class<?> bridgeClass = Class.forName("android.os.FileBridge");
            StringBuilder shape = new StringBuilder();
            for (java.lang.reflect.Constructor<?> c : bridgeClass.getDeclaredConstructors()) {
                shape.append(" ctor").append(java.util.Arrays.toString(c.getParameterTypes()));
            }
            for (Method m : bridgeClass.getDeclaredMethods()) {
                shape.append(' ').append(m.getName())
                        .append(java.util.Arrays.toString(m.getParameterTypes()));
            }
            Slog.d(TAG, "openWrite bridge shape:" + shape);
            Object bridge = null;
            try {
                bridge = bridgeClass.getDeclaredConstructor(File.class).newInstance(target);
            } catch (Throwable ignored) {
            }
            if (bridge == null) {
                bridge = bridgeClass.getDeclaredConstructor().newInstance();
                boolean targetSet = false;
                for (Method m : bridgeClass.getDeclaredMethods()) {
                    if (!m.getName().toLowerCase().contains("target")
                            || m.getParameterCount() != 1) {
                        continue;
                    }
                    Class<?> type = m.getParameterTypes()[0];
                    try {
                        m.setAccessible(true);
                        if (type == File.class) {
                            m.invoke(bridge, target);
                            targetSet = true;
                        } else if (type == String.class) {
                            m.invoke(bridge, target.getAbsolutePath());
                            targetSet = true;
                        } else if (type == java.io.FileDescriptor.class
                                || type == ParcelFileDescriptor.class) {
                            ParcelFileDescriptor raw = ParcelFileDescriptor.open(target,
                                    ParcelFileDescriptor.MODE_CREATE
                                            | ParcelFileDescriptor.MODE_READ_WRITE);
                            if (offset > 0) {
                                Os.lseek(raw.getFileDescriptor(), offset,
                                        OsConstants.SEEK_SET);
                            }
                            m.invoke(bridge, type == ParcelFileDescriptor.class
                                    ? raw : raw.getFileDescriptor());
                            targetSet = true;
                        }
                    } catch (Throwable ignored) {
                    }
                    if (targetSet) {
                        break;
                    }
                }
                if (!targetSet) {
                    throw new NoSuchMethodException("no target setter on FileBridge");
                }
            }
            try {
                Method start = bridgeClass.getMethod("start");
                start.setAccessible(true);
                start.invoke(bridge);
                Slog.d(TAG, "openWrite bridge thread started");
            } catch (Throwable t) {
                Slog.w(TAG, "openWrite bridge start failed: " + t);
            }
            Object socket = null;
            for (Method m : bridgeClass.getDeclaredMethods()) {
                if (m.getParameterCount() == 0
                        && ParcelFileDescriptor.class.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    socket = m.invoke(bridge);
                    Slog.d(TAG, "openWrite bridge client via " + m.getName());
                    break;
                }
            }
            if (socket == null) {
                throw new NoSuchMethodException("no client socket getter on FileBridge");
            }
            Slog.d(TAG, "openWrite bridge ready file=" + target.getName());
            return (ParcelFileDescriptor) socket;
        } catch (Throwable t) {
            Slog.w(TAG, "openWrite bridge unavailable, raw file: " + t);
            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(target,
                    ParcelFileDescriptor.MODE_CREATE
                            | ParcelFileDescriptor.MODE_READ_WRITE);
            if (offset > 0) {
                Os.lseek(pfd.getFileDescriptor(), offset, OsConstants.SEEK_SET);
            }
            return pfd;
        }
    }

    private static void commitSession(final SpaceSession session, final IntentSender sender) {
        session.committed = true;
        new Thread(() -> {
            String packageName = null;
            try {
                File[] files = session.dir.listFiles((dir, name) -> name.endsWith(".apk"));
                if (files == null || files.length == 0) {
                    sendResult(sender, PackageInstaller.STATUS_FAILURE, null,
                            "no package files in session", session.id);
                    return;
                }
                File base = null;
                for (File file : files) {
                    PackageInfo info = BlackBoxCore.getPackageManager()
                            .getPackageArchiveInfo(file.getAbsolutePath(), 0);
                    Slog.d(TAG, "session " + session.id + " file=" + file.getName()
                            + " bytes=" + file.length() + " parsed=" + (info != null)
                            + (info != null ? " pkg=" + info.packageName
                                    + " splits=" + java.util.Arrays.toString(info.splitNames)
                                    : ""));
                    if (info == null) {
                        continue;
                    }
                    packageName = info.packageName;
                    if (info.splitNames == null || info.splitNames.length == 0) {
                        base = file;
                    }
                }
                if (base == null) {
                    for (File file : files) {
                        if (!file.getName().startsWith("split")) {
                            base = file;
                            break;
                        }
                    }
                }
                if (base == null) {
                    base = files[0];
                }
                Slog.d(TAG, "session " + session.id + " commit pkg=" + packageName
                        + " files=" + files.length + " base=" + base.getName()
                        + " user=" + session.userId);
                InstallResult result = BlackBoxCore.getBPackageManager().installPackageAsUser(
                        base.getAbsolutePath(), InstallOption.installByStorage(), session.userId);
                if (result != null && result.success) {
                    Slog.d(TAG, "session " + session.id + " installed pkg=" + result.packageName);
                    sendResult(sender, PackageInstaller.STATUS_SUCCESS,
                            result.packageName, null, session.id);
                } else {
                    String msg = result != null ? result.msg : "install returned no result";
                    Slog.w(TAG, "session " + session.id + " install failed pkg=" + packageName
                            + " msg=" + msg);
                    sendResult(sender, PackageInstaller.STATUS_FAILURE,
                            packageName, msg, session.id);
                }
            } catch (Throwable t) {
                Slog.w(TAG, "session " + session.id + " commit failed: " + t);
                sendResult(sender, PackageInstaller.STATUS_FAILURE, packageName,
                        String.valueOf(t), session.id);
            } finally {
                sSessions.remove(session.id);
                deleteTree(session.dir);
            }
        }, "installer-session-" + session.id).start();
    }

    // ------------------------------------------------------------------
    // Installer interface answers
    // ------------------------------------------------------------------

    @ProxyMethod("getMySessions")
    public static class GetMySessions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "getMySessions caller=" + (args != null && args.length > 0 ? args[0] : null)
                    + " user=" + (args != null && args.length > 1 ? args[1] : null)
                    + " open=" + sSessions.size());
            return sessionList(method);
        }
    }

    @ProxyMethod("getAllSessions")
    public static class GetAllSessions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "getAllSessions open=" + sSessions.size());
            return sessionList(method);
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
            int id = args != null && args.length > 0 && args[0] instanceof Number
                    ? ((Number) args[0]).intValue() : -1;
            SpaceSession session = sSessions.get(id);
            Slog.d(TAG, "getSessionInfo id=" + id + " found=" + (session != null));
            return session != null ? buildSessionInfo(session) : null;
        }
    }

    @ProxyMethod("createSession")
    public static class CreateSession extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String installerPackage = null;
            int userId = BlackBoxCore.getUserId();
            if (args != null) {
                for (Object arg : args) {
                    if (arg instanceof String && installerPackage == null) {
                        installerPackage = (String) arg;
                    }
                    if (arg instanceof Integer) {
                        userId = (Integer) arg;
                    }
                }
            }
            if (userId < 0) {
                userId = BlackBoxCore.getUserId();
            }
            int id = sNextSessionId.getAndIncrement();
            File dir = new File(sessionRoot(), String.valueOf(id));
            dir.mkdirs();
            SpaceSession session = new SpaceSession(id, installerPackage, userId, dir);
            sSessions.put(id, session);
            Slog.d(TAG, "createSession id=" + id + " installer=" + installerPackage
                    + " user=" + userId);
            return id;
        }
    }

    @ProxyMethod("openSession")
    public static class OpenSession extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int id = args != null && args.length > 0 && args[0] instanceof Number
                    ? ((Number) args[0]).intValue() : -1;
            SpaceSession session = sSessions.get(id);
            if (session == null) {
                Slog.w(TAG, "openSession unknown id=" + id);
                throw new IllegalArgumentException("session " + id + " not found");
            }
            Slog.d(TAG, "openSession id=" + id);
            return buildSessionObject(session);
        }
    }

    @ProxyMethod("abandonSession")
    public static class AbandonSession extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int id = args != null && args.length > 0 && args[0] instanceof Number
                    ? ((Number) args[0]).intValue() : -1;
            SpaceSession session = sSessions.remove(id);
            if (session != null) {
                session.abandoned = true;
                deleteTree(session.dir);
            }
            Slog.d(TAG, "abandonSession id=" + id + " found=" + (session != null));
            return null;
        }
    }

    @ProxyMethod("uninstall")
    public static class Uninstall extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = null;
            IntentSender sender = null;
            int userId = BlackBoxCore.getUserId();
            java.util.List<String> strings = new java.util.ArrayList<>();
            if (args != null) {
                for (Object arg : args) {
                    if (arg instanceof String) {
                        strings.add((String) arg);
                    } else if (arg != null && arg.getClass().getSimpleName()
                            .equals("VersionedPackage")) {
                        try {
                            Object name = arg.getClass()
                                    .getMethod("getPackageName").invoke(arg);
                            if (name instanceof String) {
                                strings.add(0, (String) name);
                            }
                        } catch (Throwable ignored) {
                        }
                    } else if (arg instanceof IntentSender) {
                        sender = (IntentSender) arg;
                    } else if (arg instanceof Integer && (Integer) arg >= 0
                            && (Integer) arg < 100) {
                        userId = (Integer) arg;
                    }
                }
            }
            for (String candidate : strings) {
                if (!candidate.equals(top.niunaijun.blackbox.app.BActivityThread
                        .getAppPackageName())) {
                    packageName = candidate;
                    break;
                }
            }
            if (packageName == null && !strings.isEmpty()) {
                packageName = strings.get(0);
            }
            Slog.d(TAG, "uninstall method=" + method + " args=" + strings + " pkg=" + packageName + " user=" + userId
                    + " inSpace=" + isSpacePackage(packageName));
            if (packageName != null && isSpacePackage(packageName)) {
                final String target = packageName;
                final IntentSender resultSender = sender;
                final int targetUser = userId;
                new Thread(() -> {
                    try {
                        BlackBoxCore.getBPackageManager()
                                .uninstallPackageAsUser(target, targetUser);
                        boolean gone = !isSpacePackage(target);
                        Slog.d(TAG, "uninstall done pkg=" + target + " gone=" + gone);
                        sendResult(resultSender,
                                gone ? PackageInstaller.STATUS_SUCCESS
                                        : PackageInstaller.STATUS_FAILURE,
                                target, gone ? null : "space record still present", -1);
                    } catch (Throwable t) {
                        Slog.w(TAG, "uninstall failed pkg=" + target + ": " + t);
                        sendResult(resultSender, PackageInstaller.STATUS_FAILURE,
                                target, String.valueOf(t), -1);
                    }
                }, "installer-uninstall").start();
                return null;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("registerCallback")
    public static class RegisterCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "registerCallback (space sessions report through result receiver)");
            return null;
        }
    }

    @ProxyMethod("unregisterCallback")
    public static class UnregisterCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "unregisterCallback");
            return null;
        }
    }
}
