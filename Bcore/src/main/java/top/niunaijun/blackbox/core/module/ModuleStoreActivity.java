package top.niunaijun.blackbox.core.module;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Body-side module store screen: stored modules with enable, disable
 * and delete, plus import candidates from host applications that
 * declare a module entry. Runs in the body service process.
 *
 * Automation extras: "action" one of import/enable/disable/delete
 * and "package" the module package name. The outcome is written to
 * logcat under ModuleStoreUi so it can be driven and checked over
 * adb, for example:
 *   am start -n <body>/top.niunaijun.blackbox.core.module.ModuleStoreActivity
 *       --es action import --es package com.example.module
 */
public class ModuleStoreActivity extends Activity {

    static final String TAG = "ModuleStoreUi";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleAction(getIntent());
        render();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAction(intent);
        render();
    }

    private void handleAction(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getStringExtra("action");
        String pkg = intent.getStringExtra("package");
        if (action == null || pkg == null) {
            return;
        }
        String result;
        try {
            switch (action) {
                case "import":
                    ModuleStore.importFromHost(BlackBoxCore.getContext(), pkg);
                    result = "ok";
                    break;
                case "enable":
                    result = ModuleStore.setEnabled(pkg, true) ? "ok" : "missing";
                    break;
                case "disable":
                    result = ModuleStore.setEnabled(pkg, false) ? "ok" : "missing";
                    break;
                case "delete":
                    result = ModuleStore.delete(pkg) ? "ok" : "missing";
                    break;
                default:
                    result = "unknown-action";
                    break;
            }
        } catch (Exception e) {
            result = "failed:" + e.getClass().getSimpleName()
                    + ":" + e.getMessage();
            Slog.w(TAG, "dbg action failed", e);
        }
        Slog.d(TAG, "dbg action=" + action + " package=" + pkg
                + " result=" + result);
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView head = new TextView(this);
        head.setText("Module store");
        head.setTextSize(20);
        root.addView(head);

        List<ModuleStore.Record> records = ModuleStore.list();
        if (records.isEmpty()) {
            root.addView(label("No modules stored"));
        }
        for (ModuleStore.Record r : records) {
            root.addView(label(r.name + " (" + r.packageName + ") v"
                    + r.version + "\nentry=" + r.entry
                    + "\nscope=" + r.scope
                    + "\n" + (r.enabled ? "enabled" : "disabled")));
            final String pkg = r.packageName;
            Button toggle = new Button(this);
            toggle.setText(r.enabled ? "Disable" : "Enable");
            toggle.setOnClickListener(v -> {
                runQuiet(() -> ModuleStore.setEnabled(pkg, !r.enabled));
                render();
            });
            root.addView(toggle);
            Button delete = new Button(this);
            delete.setText("Delete");
            delete.setOnClickListener(v -> {
                runQuiet(() -> ModuleStore.delete(pkg));
                render();
            });
            root.addView(delete);
        }

        TextView candHead = new TextView(this);
        candHead.setText("Import from installed apps");
        candHead.setTextSize(16);
        root.addView(candHead);

        List<ApplicationInfo> candidates =
                ModuleStore.candidates(BlackBoxCore.getContext());
        if (candidates.isEmpty()) {
            root.addView(label("No module packages installed on host"));
        }
        for (ApplicationInfo ai : candidates) {
            final String pkg = ai.packageName;
            Button importBtn = new Button(this);
            importBtn.setText("Import " + pkg);
            importBtn.setOnClickListener(v -> {
                runQuiet(() -> ModuleStore.importFromHost(
                        BlackBoxCore.getContext(), pkg));
                render();
            });
            root.addView(importBtn);
        }
        setContentView(scroll);
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        return tv;
    }

    private interface Op {
        void run() throws Exception;
    }

    private void runQuiet(Op op) {
        try {
            op.run();
        } catch (Exception e) {
            Slog.w(TAG, "dbg ui action failed", e);
        }
    }
}
