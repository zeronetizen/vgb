package top.niunaijun.blackbox.core;

import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.RemoteLogReporter;


public class CrashHandler implements Thread.UncaughtExceptionHandler {
    private Thread.UncaughtExceptionHandler mDefaultHandler;

    public static void create() {
        new CrashHandler();
    }

    public CrashHandler() {
        mDefaultHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(this);
    }

    @Override
    public void uncaughtException(Thread t, Throwable e) {
        try {
            Map<String, String> fields = new HashMap<>();
            fields.put("type", e.getClass().getName());
            StackTraceElement[] frames = e.getStackTrace();
            if (frames.length > 0) fields.put("site", frames[0].getClassName());
            fields.put("thread", t.getName());
            RemoteLogReporter.report("crash", fields);
            Thread.sleep(300);
        } catch (Exception ignored) {
        }
        if (BlackBoxCore.get().getExceptionHandler() != null) {
            BlackBoxCore.get().getExceptionHandler().uncaughtException(t, e);
        }
        mDefaultHandler.uncaughtException(t, e);
    }
}
