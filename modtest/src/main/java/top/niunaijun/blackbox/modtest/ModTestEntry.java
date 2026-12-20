package top.niunaijun.blackbox.modtest;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import top.niunaijun.blackbox.moduleapi.CallParams;
import top.niunaijun.blackbox.moduleapi.MethodCallback;
import top.niunaijun.blackbox.moduleapi.ModuleContext;
import top.niunaijun.blackbox.moduleapi.ModuleEntry;

/**
 * Sample module entry: in the probe guest, the marker method answer
 * changes from its built-in value to "on:modtest", which the probe
 * reports in its identity section. In other guests it only logs
 * image-loading call shapes for diagnosis.
 */
public class ModTestEntry implements ModuleEntry {

    private static final String TAG = "ModTestEntry";
    private static final AtomicInteger LOCAL_COUNT = new AtomicInteger();
    private static final AtomicInteger DOWNLOAD_COUNT = new AtomicInteger();
    private static final AtomicInteger CHANNEL_COUNT = new AtomicInteger();

    @Override
    public void onLoad(ModuleContext context) throws Exception {
        Log.d(TAG, "dbg onLoad guest=" + context.guestPackageName()
                + " process=" + context.processName());
        if ("top.niunaijun.blackbox.probe".equals(context.guestPackageName())) {
            Method marker = context.findMethod(
                    "top.niunaijun.blackbox.probe.MainActivity",
                    "moduleMarker");
            context.replace(marker, new MethodCallback() {
                @Override
                public void after(CallParams params) {
                    Log.d(TAG, "dbg marker after original="
                            + params.getResult());
                    params.setResult("on:modtest");
                }
            });
        } else if ("com.google.android.gms".equals(context.guestPackageName())) {
            installAuthDiag(context);
        } else {
            installImageDiag(context);
        }
        Log.d(TAG, "dbg onLoad done guest=" + context.guestPackageName());
    }

    private void installAuthDiag(ModuleContext context) {
        String[][] targets = {
                {"juh", "a", "boolean"},
                {"juh", "b", "boolean"},
                {"juh", "c", "com.google.android.gms.auth.frp.FrpSnapshot"},
                {"juh", "d"},
                {"juh", "e"},
                {"com.google.android.gms.auth.uiflows.addaccount.PreAddAccountChimeraActivity",
                        "g", "boolean"},
                {"com.google.android.gms.auth.uiflows.addaccount.PreAddAccountChimeraActivity",
                        "onLoadFinished", "com.google.android.chimera.Loader",
                        "android.os.Bundle"},
        };
        for (String[] t : targets) {
            try {
                String[] params = java.util.Arrays.copyOfRange(t, 2, t.length);
                Method m = context.findMethod(t[0], t[1], params);
                final String label = t[0] + "." + t[1];
                context.replace(m, new MethodCallback() {
                    @Override
                    public void before(CallParams p) {
                        Object state = "juh".equals(t[0]) ? p.thisObject : null;
                        Log.d(TAG, "dbg authState before " + label
                                + " args=" + java.util.Arrays.toString(p.args)
                                + (state == null ? "" : " fields a=" + field(state, "a")
                                + " b=" + field(state, "b") + " c=" + describe(field(state, "c"))
                                + " e=" + field(state, "e") + " f=" + describe(field(state, "f"))
                                + " g=" + field(state, "g") + " h=" + field(state, "h")));
                    }
                    @Override
                    public void after(CallParams p) {
                        Log.d(TAG, "dbg authState after " + label);
                    }
                });
                Log.d(TAG, "dbg authDiag installed " + label);
            } catch (Throwable e) {
                Log.d(TAG, "dbg authDiag failed " + t[0] + "." + t[1] + " " + e);
            }
        }
    }

    private void installImageDiag(ModuleContext context) {
        try {
            Method localFetch = context.findMethod(
                    "org.fdroid.download.LocalIconFetcher", "fetch",
                    "kotlin.coroutines.Continuation");
            context.replace(localFetch, new MethodCallback() {
                @Override
                public void before(CallParams params) {
                    int n = LOCAL_COUNT.incrementAndGet();
                    if (n > 6) return;
                    Object data = field(params.thisObject, "data");
                    Object iconReq = data == null ? null
                            : field(data, "iconDownloadRequest");
                    Log.d(TAG, "dbg localFetch#" + n
                            + " pkg=" + (data == null ? "null"
                                    : field(data, "packageName"))
                            + " iconReq=" + describe(iconReq)
                            + " downloadFetcher=" + describe(
                                    field(params.thisObject,
                                            "downloadRequestFetcher")));
                }

                @Override
                public void after(CallParams params) {
                    if (LOCAL_COUNT.get() > 6) return;
                    Log.d(TAG, "dbg localFetch after result="
                            + describe(params.getResult()));
                }
            });
            Log.d(TAG, "dbg localFetch hook installed");
        } catch (Throwable t) {
            Log.d(TAG, "dbg localFetch hook failed " + t);
        }
        try {
            Method downloadFetch = context.findMethod(
                    "org.fdroid.download.coil.DownloadRequestFetcher",
                    "fetch", "kotlin.coroutines.Continuation");
            context.replace(downloadFetch, new MethodCallback() {
                @Override
                public void before(CallParams params) {
                    int n = DOWNLOAD_COUNT.incrementAndGet();
                    if (n > 6) return;
                    Object req = field(params.thisObject, "downloadRequest");
                    Object indexFile = req == null ? null
                            : call(req, "getIndexFile");
                    Object options = field(params.thisObject, "options");
                    Object diskLazy = field(params.thisObject, "diskCache");
                    Object disk = diskLazy == null ? null
                            : call(diskLazy, "getValue");
                    Object mirrors = req == null ? null
                            : call(req, "getMirrors");
                    Log.d(TAG, "dbg downloadFetch#" + n
                            + " indexFile=" + (indexFile == null ? "null"
                                    : call(indexFile, "getName"))
                            + " sha256=" + (indexFile == null ? "null"
                                    : call(indexFile, "getSha256"))
                            + " mirrors=" + (mirrors instanceof java.util.List
                                    ? ((java.util.List<?>) mirrors).size()
                                    : describe(mirrors))
                            + " proxy=" + (req == null ? "null"
                                    : call(req, "getProxy"))
                            + " diskCachePolicy=" + (options == null ? "null"
                                    : call(options, "getDiskCachePolicy"))
                            + " networkCachePolicy=" + (options == null
                                    ? "null"
                                    : call(options, "getNetworkCachePolicy"))
                            + " diskCache=" + describe(disk));
                    if (n <= 2) {
                        try {
                            Method read = params.thisObject.getClass()
                                    .getDeclaredMethod("readFromDiskCache");
                            read.setAccessible(true);
                            Object snapshot = read.invoke(params.thisObject);
                            Log.d(TAG, "dbg manualReadFromDiskCache#"
                                    + n + " result=" + describe(snapshot));
                            if (snapshot != null) {
                                call(snapshot, "close");
                            }
                        } catch (Throwable t) {
                            Throwable cause = t.getCause() == null ? t
                                    : t.getCause();
                            Log.d(TAG, "dbg manualReadFromDiskCache#"
                                    + n + " error="
                                    + cause.getClass().getName() + ":"
                                    + cause.getMessage());
                        }
                    }
                }

                @Override
                public void after(CallParams params) {
                    if (DOWNLOAD_COUNT.get() > 6) return;
                    Log.d(TAG, "dbg downloadFetch after result="
                            + describe(params.getResult()));
                }
            });
            Log.d(TAG, "dbg downloadFetch hook installed");
        } catch (Throwable t) {
            Log.d(TAG, "dbg downloadFetch hook failed " + t);
        }
        try {
            Method newLoader = context.findMethod(
                    "org.fdroid.App", "newImageLoader",
                    "android.content.Context");
            context.replace(newLoader, new MethodCallback() {
                @Override
                public void before(CallParams params) {
                    Object ctx = params.args.length > 0 ? params.args[0] : null;
                    Log.d(TAG, "dbg newImageLoader before ctx="
                            + describe(ctx)
                            + " pkg=" + call(ctx, "getPackageName")
                            + " cacheDir=" + call(ctx, "getCacheDir")
                            + " filesDir=" + call(ctx, "getFilesDir")
                            + " dataDir=" + call(ctx, "getDataDir"));
                }

                @Override
                public void after(CallParams params) {
                    Object loader = params.getResult();
                    Log.d(TAG, "dbg newImageLoader result="
                            + describe(loader)
                            + " diskCache=" + describe(loader == null ? null
                                    : call(loader, "getDiskCache"))
                            + " memoryCache=" + describe(loader == null
                                    ? null : call(loader, "getMemoryCache")));
                    Object disk = loader == null ? null
                            : call(loader, "getDiskCache");
                    Log.d(TAG, "dbg diskCacheFields directory="
                            + field(disk, "directory")
                            + " fileSystem=" + describe(
                                    field(disk, "fileSystem"))
                            + " maxSize=" + field(disk, "maxSize"));
                }
            });
            Log.d(TAG, "dbg newImageLoader hook installed");
        } catch (Throwable t) {
            Log.d(TAG, "dbg newImageLoader hook failed " + t);
        }
        try {
            Method getChannel = context.findMethod(
                    "org.fdroid.download.HttpManager",
                    "getChannel$org_fdroid_fdroid_libs_download",
                    "org.fdroid.download.DownloadRequest",
                    "java.lang.Long",
                    "kotlin.coroutines.Continuation");
            context.replace(getChannel, new MethodCallback() {
                @Override
                public void before(CallParams params) {
                    int n = CHANNEL_COUNT.incrementAndGet();
                    if (n > 6) return;
                    Object req = params.args.length > 0 ? params.args[0] : null;
                    Object indexFile = req == null ? null
                            : call(req, "getIndexFile");
                    Log.d(TAG, "dbg getChannel#" + n
                            + " indexFile=" + (indexFile == null ? "null"
                                    : call(indexFile, "getName"))
                            + " proxy=" + (req == null ? "null"
                                    : call(req, "getProxy")));
                }
            });
            Log.d(TAG, "dbg getChannel hook installed");
        } catch (Throwable t) {
            Log.d(TAG, "dbg getChannel hook failed " + t);
        }
    }

    private static Object field(Object target, String name) {
        if (target == null) return null;
        Class<?> cls = target.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                cls = cls.getSuperclass();
            } catch (Throwable t) {
                return "fieldError:" + t.getClass().getSimpleName();
            }
        }
        return "noField:" + name;
    }

    private static Object call(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable t) {
            return "callError:" + t.getClass().getSimpleName()
                    + ":" + t.getMessage();
        }
    }

    private static String describe(Object value) {
        if (value == null) return "null";
        return value.getClass().getName() + "@"
                + System.identityHashCode(value);
    }
}
