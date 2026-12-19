package top.niunaijun.blackbox.core.system.credential;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.credentials.CreateCredentialException;
import android.credentials.CreateCredentialResponse;
import android.credentials.Credential;
import android.credentials.CredentialManager;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialResponse;
import android.os.Build;
import android.os.Bundle;
import android.service.credentials.PendingIntentHandler;
import android.util.Base64;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.RequiresApi;

import org.json.JSONObject;

import java.security.MessageDigest;

import top.niunaijun.blackbox.utils.Slog;

/**
 * Confirmation screen for the standard system provider shape.
 * The framework launches this through the entry pending intent;
 * confirming writes or signs with the body store and returns
 * the standard response JSON to the calling app.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
public class CredentialProviderActivity extends Activity {

    static final String TAG = "CredentialProviderActivity";
    static final String EXTRA_MODE = "mode";
    static final String EXTRA_REQUEST_JSON = "requestJson";
    static final String EXTRA_CALLING_PACKAGE = "callingPackage";

    private String mMode;
    private String mRequestJson;
    private String mCallingPackage;

    private String origin() {
        try {
            PackageManager pm = getPackageManager();
            PackageInfo info = pm.getPackageInfo(mCallingPackage,
                    PackageManager.GET_SIGNING_CERTIFICATES);
            Signature[] sigs = info.signingInfo == null ? null
                    : info.signingInfo.getApkContentsSigners();
            if (sigs != null && sigs.length > 0) {
                byte[] hash = MessageDigest.getInstance("SHA-256")
                        .digest(sigs[0].toByteArray());
                return "android:apk-key-hash:" + Base64.encodeToString(
                        hash, Base64.URL_SAFE | Base64.NO_PADDING
                                | Base64.NO_WRAP);
            }
        } catch (Exception e) {
            Slog.w(TAG, "origin compute failed", e);
        }
        return "android:apk-key-hash:unknown";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mMode = getIntent().getStringExtra(EXTRA_MODE);
        mRequestJson = getIntent().getStringExtra(EXTRA_REQUEST_JSON);
        mCallingPackage = getIntent().getStringExtra(
                EXTRA_CALLING_PACKAGE);
        Slog.d(TAG, "provider screen mode=" + mMode
                + " caller=" + mCallingPackage);

        String detail = mCallingPackage;
        try {
            JSONObject options = new JSONObject(mRequestJson);
            JSONObject rp = options.optJSONObject("rp");
            String rpId = rp == null ? options.optString("rpId", "")
                    : rp.optString("id", "");
            JSONObject user = options.optJSONObject("user");
            String userName = user == null ? ""
                    : user.optString("name", "");
            detail = rpId + "\n" + userName + "\n" + mCallingPackage;
        } catch (Exception e) {
            Slog.w(TAG, "request parse failed", e);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("create".equals(mMode)
                ? "Create credential" : "Use credential");
        title.setTextSize(20);
        root.addView(title);

        TextView detailView = new TextView(this);
        detailView.setText(detail);
        detailView.setTextSize(16);
        root.addView(detailView);

        Button confirm = new Button(this);
        confirm.setText("Confirm");
        confirm.setOnClickListener(v -> finishWith(true));
        root.addView(confirm);

        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setOnClickListener(v -> finishWith(false));
        root.addView(cancel);

        setContentView(root);
    }

    private void finishWith(boolean approved) {
        Intent result = new Intent();
        try {
            if (!approved) {
                if ("create".equals(mMode)) {
                    PendingIntentHandler.setCreateCredentialException(
                            result, new CreateCredentialException(
                                    CreateCredentialException
                                            .TYPE_USER_CANCELED,
                                    "user cancelled"));
                } else {
                    PendingIntentHandler.setGetCredentialException(
                            result, new GetCredentialException(
                                    GetCredentialException
                                            .TYPE_USER_CANCELED,
                                    "user cancelled"));
                }
            } else if ("create".equals(mMode)) {
                CredentialStore store = new CredentialStore(this);
                String responseJson = store.createEntry(
                        new JSONObject(mRequestJson), origin(),
                        mCallingPackage, 0);
                Bundle data = new Bundle();
                data.putString(
                        CredentialManager.EXTRA_REGISTRATION_RESPONSE_JSON,
                        responseJson);
                PendingIntentHandler.setCreateCredentialResponse(result,
                        new CreateCredentialResponse(data));
                Slog.d(TAG, "create response returned");
            } else {
                CredentialStore store = new CredentialStore(this);
                String responseJson = store.assertEntry(
                        new JSONObject(mRequestJson), origin());
                if (responseJson == null) {
                    PendingIntentHandler.setGetCredentialException(result,
                            new GetCredentialException(
                                    GetCredentialException
                                            .TYPE_NO_CREDENTIAL,
                                    "no matching entry"));
                } else {
                    Bundle data = new Bundle();
                    data.putString(CredentialManager
                                    .EXTRA_AUTHENTICATION_RESPONSE_JSON,
                            responseJson);
                    PendingIntentHandler.setGetCredentialResponse(result,
                            new GetCredentialResponse(new Credential(
                                    CredentialManager
                                            .TYPE_PUBLIC_KEY_CREDENTIAL,
                                    data)));
                    Slog.d(TAG, "get response returned");
                }
            }
        } catch (IllegalStateException e) {
            Slog.w(TAG, "already registered", e);
            PendingIntentHandler.setCreateCredentialException(result,
                    new CreateCredentialException(
                            CreateCredentialException
                                    .TYPE_INVALID_STATE,
                            String.valueOf(e.getMessage())));
        } catch (Exception e) {
            Slog.w(TAG, "provider flow failed", e);
            if ("create".equals(mMode)) {
                PendingIntentHandler.setCreateCredentialException(result,
                        new CreateCredentialException(
                                CreateCredentialException.TYPE_UNKNOWN,
                                e.getClass().getSimpleName()));
            } else {
                PendingIntentHandler.setGetCredentialException(result,
                        new GetCredentialException(
                                GetCredentialException.TYPE_UNKNOWN,
                                e.getClass().getSimpleName()));
            }
        }
        setResult(RESULT_OK, result);
        finish();
    }
}
