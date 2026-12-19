package top.niunaijun.blackbox.modtest;

import android.util.Log;

import java.lang.reflect.Method;

import top.niunaijun.blackbox.moduleapi.CallParams;
import top.niunaijun.blackbox.moduleapi.MethodCallback;
import top.niunaijun.blackbox.moduleapi.ModuleContext;
import top.niunaijun.blackbox.moduleapi.ModuleEntry;

/**
 * Sample module entry: in the probe guest, the marker method answer
 * changes from its built-in value to "on:modtest", which the probe
 * reports in its identity section.
 */
public class ModTestEntry implements ModuleEntry {

    private static final String TAG = "ModTestEntry";

    @Override
    public void onLoad(ModuleContext context) throws Exception {
        Log.d(TAG, "dbg onLoad guest=" + context.guestPackageName()
                + " process=" + context.processName());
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
        Log.d(TAG, "dbg onLoad done guest=" + context.guestPackageName());
    }
}
