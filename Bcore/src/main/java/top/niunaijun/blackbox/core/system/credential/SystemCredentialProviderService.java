package top.niunaijun.blackbox.core.system.credential;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;

import androidx.annotation.RequiresApi;
import androidx.credentials.exceptions.CreateCredentialException;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.provider.BeginCreateCredentialOption;
import androidx.credentials.provider.BeginCreateCredentialRequest;
import androidx.credentials.provider.BeginCreateCredentialResponse;
import androidx.credentials.provider.BeginCreatePublicKeyCredentialOption;
import androidx.credentials.provider.BeginGetCredentialOption;
import androidx.credentials.provider.BeginGetCredentialRequest;
import androidx.credentials.provider.BeginGetCredentialResponse;
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption;
import androidx.credentials.provider.ClearCredentialStateException;
import androidx.credentials.provider.ClearCredentialStateRequest;
import androidx.credentials.provider.CreateEntry;
import androidx.credentials.provider.CredentialEntry;
import androidx.credentials.provider.CredentialProviderService;
import androidx.credentials.provider.PublicKeyCredentialEntry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import top.niunaijun.blackbox.utils.Slog;

/**
 * Standard system credential provider shape (Android 14+).
 * Native apps dispatch through the framework and land in the
 * same body store that space guests use.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
public class SystemCredentialProviderService
        extends CredentialProviderService {

    static final String TAG = "SystemCredentialProvider";

    private PendingIntent pendingIntent(String mode, String requestJson,
                                        String callingPackage,
                                        int requestCode) {
        Intent intent = new Intent(this,
                CredentialProviderActivity.class);
        intent.putExtra(CredentialProviderActivity.EXTRA_MODE, mode);
        intent.putExtra(CredentialProviderActivity.EXTRA_REQUEST_JSON,
                requestJson);
        intent.putExtra(CredentialProviderActivity.EXTRA_CALLING_PACKAGE,
                callingPackage);
        return PendingIntent.getActivity(this, requestCode, intent,
                PendingIntent.FLAG_MUTABLE
                        | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override
    public void onBeginCreateCredentialRequest(
            BeginCreateCredentialRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<BeginCreateCredentialResponse,
                    CreateCredentialException> callback) {
        String callingPackage = request.getCallingAppInfo() == null
                ? "" : request.getCallingAppInfo().getPackageName();
        Slog.d(TAG, "begin create caller=" + callingPackage);
        List<CreateEntry> entries = new ArrayList<>();
        int code = 1000;
        for (BeginCreateCredentialOption option
                : request.getBeginCreateCredentialOptions()) {
            if (option instanceof BeginCreatePublicKeyCredentialOption) {
                BeginCreatePublicKeyCredentialOption pk =
                        (BeginCreatePublicKeyCredentialOption) option;
                String accountName = "credential";
                try {
                    JSONObject user = new JSONObject(pk.getRequestJson())
                            .optJSONObject("user");
                    if (user != null
                            && user.optString("name").length() > 0) {
                        accountName = user.optString("name");
                    }
                } catch (Exception e) {
                    Slog.w(TAG, "create request parse failed", e);
                }
                entries.add(new CreateEntry(accountName,
                        pendingIntent("create", pk.getRequestJson(),
                                callingPackage, code++)));
            }
        }
        Slog.d(TAG, "begin create entries=" + entries.size());
        callback.onResult(new BeginCreateCredentialResponse(entries));
    }

    @Override
    public void onBeginGetCredentialRequest(
            BeginGetCredentialRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<BeginGetCredentialResponse,
                    GetCredentialException> callback) {
        String callingPackage = request.getCallingAppInfo() == null
                ? "" : request.getCallingAppInfo().getPackageName();
        Slog.d(TAG, "begin get caller=" + callingPackage);
        List<CredentialEntry> entries = new ArrayList<>();
        int code = 2000;
        CredentialStore store = new CredentialStore(this);
        for (BeginGetCredentialOption option
                : request.getBeginGetCredentialOptions()) {
            if (option instanceof BeginGetPublicKeyCredentialOption) {
                BeginGetPublicKeyCredentialOption pk =
                        (BeginGetPublicKeyCredentialOption) option;
                try {
                    JSONArray matching = store.matchingEntries(
                            new JSONObject(pk.getRequestJson()));
                    for (int i = 0; i < matching.length(); i++) {
                        JSONObject entry = matching.getJSONObject(i);
                        String userName = entry.optString("userName",
                                "credential");
                        entries.add(new PublicKeyCredentialEntry(
                                this, userName,
                                pendingIntent("get", pk.getRequestJson(),
                                        callingPackage, code++),
                                pk, userName, null, null, false));
                    }
                } catch (Exception e) {
                    Slog.w(TAG, "get matching failed", e);
                }
            }
        }
        Slog.d(TAG, "begin get entries=" + entries.size());
        callback.onResult(new BeginGetCredentialResponse(entries));
    }

    @Override
    public void onClearCredentialStateRequest(
            ClearCredentialStateRequest request,
            CancellationSignal cancellationSignal,
            OutcomeReceiver<Void, ClearCredentialStateException> callback) {
        Slog.d(TAG, "clear credential state");
        callback.onResult(null);
    }
}
