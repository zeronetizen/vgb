package top.niunaijun.blackbox.core.system.credential;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import top.niunaijun.blackbox.utils.Slog;

/**
 * Body-side confirmation screen shown before an entry is created
 * or used. Runs in the body service process so the waiting
 * service thread and this screen share the pending request.
 */
public class CredentialConfirmActivity extends Activity {

    static final String TAG = "CredentialConfirm";

    static volatile String sTitle;
    static volatile String sDetail;
    static volatile CountDownLatch sLatch;
    static volatile boolean sApproved;

    /** Blocks the calling service thread until the user decides. */
    static boolean ask(android.content.Context context,
                       String title, String detail) {
        sTitle = title;
        sDetail = detail;
        sApproved = false;
        CountDownLatch latch = new CountDownLatch(1);
        sLatch = latch;
        android.content.Intent intent = new android.content.Intent(
                context, CredentialConfirmActivity.class);
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Slog.d(TAG, "confirm launch title=" + title
                + " context=" + context.getClass().getSimpleName());
        try {
            context.startActivity(intent);
        } catch (Throwable t) {
            Slog.w(TAG, "confirm launch failed", t);
            return false;
        }
        try {
            boolean done = latch.await(120, TimeUnit.SECONDS);
            Slog.d(TAG, "confirm done=" + done
                    + " approved=" + sApproved);
            return done && sApproved;
        } catch (InterruptedException e) {
            return false;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(sTitle == null ? "Credential" : sTitle);
        title.setTextSize(20);
        root.addView(title);

        TextView detail = new TextView(this);
        detail.setText(sDetail == null ? "" : sDetail);
        detail.setTextSize(16);
        root.addView(detail);

        Button confirm = new Button(this);
        confirm.setText("Confirm");
        confirm.setOnClickListener(v -> finishWith(true));
        root.addView(confirm);

        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setOnClickListener(v -> finishWith(false));
        root.addView(cancel);

        setContentView(root);
        Slog.d(TAG, "confirm screen shown");
    }

    private void finishWith(boolean approved) {
        sApproved = approved;
        CountDownLatch latch = sLatch;
        if (latch != null) latch.countDown();
        finish();
    }

    @Override
    public void onBackPressed() {
        finishWith(false);
    }
}
