package top.niunaijun.blackbox.core.system.credential;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Body-side entry management screen: masked list with delete.
 * Runs in the body service process.
 */
public class CredentialStoreActivity extends Activity {

    static final String TAG = "CredentialStoreUi";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        render();
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView head = new TextView(this);
        head.setText("Credential store");
        head.setTextSize(20);
        root.addView(head);

        try {
            CredentialStore store =
                    new CredentialStore(BlackBoxCore.getContext());
            JSONArray entries = new JSONArray(
                    store.listEntriesMasked(""));
            if (entries.length() == 0) {
                TextView empty = new TextView(this);
                empty.setText("No entries");
                root.addView(empty);
            }
            for (int i = 0; i < entries.length(); i++) {
                JSONObject e = entries.getJSONObject(i);
                TextView line = new TextView(this);
                line.setText(e.optString("rpName") + " ("
                        + e.optString("rpId") + ")\n"
                        + e.optString("userName")
                        + "  count=" + e.optInt("signCount"));
                root.addView(line);
                final String credId = e.optString("credId");
                Button delete = new Button(this);
                delete.setText("Delete");
                delete.setOnClickListener(v -> {
                    try {
                        boolean removed = store.deleteEntry(credId);
                        Slog.d(TAG, "delete tapped removed=" + removed);
                    } catch (Exception ex) {
                        Slog.w(TAG, "delete failed", ex);
                    }
                    render();
                });
                root.addView(delete);
            }
        } catch (Exception e) {
            TextView err = new TextView(this);
            err.setText("Load failed: " + e.getClass().getSimpleName());
            root.addView(err);
        }
        setContentView(scroll);
    }
}
