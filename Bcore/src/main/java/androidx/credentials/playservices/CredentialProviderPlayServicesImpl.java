package androidx.credentials.playservices;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.util.Base64;

import androidx.credentials.ClearCredentialStateRequest;
import androidx.credentials.CreateCredentialRequest;
import androidx.credentials.CreateCredentialResponse;
import androidx.credentials.CreatePublicKeyCredentialRequest;
import androidx.credentials.CreatePublicKeyCredentialResponse;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CredentialOption;
import androidx.credentials.CredentialProvider;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.GetPublicKeyCredentialOption;
import androidx.credentials.PrepareGetCredentialResponse;
import androidx.credentials.PublicKeyCredential;
import androidx.credentials.exceptions.ClearCredentialException;
import androidx.credentials.exceptions.CreateCredentialCancellationException;
import androidx.credentials.exceptions.CreateCredentialException;
import androidx.credentials.exceptions.CreateCredentialUnknownException;
import androidx.credentials.exceptions.CreateCredentialUnsupportedException;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.exceptions.GetCredentialUnknownException;
import androidx.credentials.exceptions.GetCredentialUnsupportedException;
import androidx.credentials.exceptions.NoCredentialException;
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException;
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException;
import androidx.credentials.exceptions.domerrors.InvalidStateError;
import androidx.credentials.exceptions.domerrors.NotAllowedError;

import org.json.JSONObject;

import java.security.MessageDigest;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.ServiceManager;
import top.niunaijun.blackbox.core.system.credential.IBCredentialStoreService;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Guest-process wiring for public-key credential requests.
 * The androidx factory loads this class name from manifest
 * meta-data; inside the space the body classpath provides it,
 * so requests route to the body credential store instead of
 * an outside service. Only standard request/response JSON
 * crosses the binder; entries stay in the body.
 */
public class CredentialProviderPlayServicesImpl
        implements CredentialProvider {

    private static final String TAG = "CredentialWiring";
    private final Context mContext;
    private final Executor mWorker = Executors.newSingleThreadExecutor();

    public CredentialProviderPlayServicesImpl(Context context) {
        mContext = context;
        Slog.d(TAG, "credential wiring bound guest="
                + BlackBoxCore.getAppPackageName());
    }

    private IBCredentialStoreService service() {
        IBinder binder = BlackBoxCore.get()
                .getService(ServiceManager.CREDENTIAL_STORE);
        return IBCredentialStoreService.Stub.asInterface(binder);
    }

    private String origin() {
        try {
            String pkg = BlackBoxCore.getAppPackageName();
            PackageManager pm = mContext.getPackageManager();
            PackageInfo info;
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                info = pm.getPackageInfo(pkg,
                        PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = info.signingInfo == null ? null
                        : info.signingInfo.getApkContentsSigners();
            } else {
                info = pm.getPackageInfo(pkg,
                        PackageManager.GET_SIGNATURES);
                sigs = info.signatures;
            }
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

    private static String errorCode(String result) {
        try {
            JSONObject o = new JSONObject(result);
            return o.optString("error", "");
        } catch (Exception e) {
            return "";
        }
    }

    private static String errorMessage(String result) {
        try {
            return new JSONObject(result).optString("message", result);
        } catch (Exception e) {
            return result;
        }
    }

    @Override
    public void onCreateCredential(
            Context activityContext,
            CreateCredentialRequest request,
            CancellationSignal cancellationSignal,
            Executor executor,
            CredentialManagerCallback<CreateCredentialResponse,
                    CreateCredentialException> callback) {
        Slog.d(TAG, "create request type="
                + request.getClass().getSimpleName());
        if (!(request instanceof CreatePublicKeyCredentialRequest)) {
            executor.execute(() -> callback.onError(
                    new CreateCredentialUnsupportedException(
                            "only public-key credentials in this store")));
            return;
        }
        String requestJson =
                ((CreatePublicKeyCredentialRequest) request)
                        .getRequestJson();
        mWorker.execute(() -> {
            try {
                String result = service().createCredential(
                        BlackBoxCore.getAppPackageName(),
                        BlackBoxCore.getUserId(),
                        requestJson, origin());
                String code = errorCode(result);
                if (code.isEmpty()) {
                    CreateCredentialResponse response =
                            new CreatePublicKeyCredentialResponse(result);
                    executor.execute(() -> callback.onResult(response));
                } else if ("cancelled".equals(code)) {
                    executor.execute(() -> callback.onError(
                            new CreateCredentialCancellationException(
                                    errorMessage(result))));
                } else if ("already_registered".equals(code)) {
                    executor.execute(() -> callback.onError(
                            new CreatePublicKeyCredentialDomException(
                                    new InvalidStateError(
                                            errorMessage(result)))));
                } else {
                    executor.execute(() -> callback.onError(
                            new CreateCredentialUnknownException(
                                    errorMessage(result))));
                }
            } catch (Exception e) {
                Slog.w(TAG, "create wiring failed", e);
                executor.execute(() -> callback.onError(
                        new CreateCredentialUnknownException(
                                String.valueOf(e.getMessage()))));
            }
        });
    }

    @Override
    public void onGetCredential(
            Context activityContext,
            GetCredentialRequest request,
            CancellationSignal cancellationSignal,
            Executor executor,
            CredentialManagerCallback<GetCredentialResponse,
                    GetCredentialException> callback) {
        String requestJson = null;
        for (CredentialOption option : request.getCredentialOptions()) {
            if (option instanceof GetPublicKeyCredentialOption) {
                requestJson = ((GetPublicKeyCredentialOption) option)
                        .getRequestJson();
                break;
            }
        }
        Slog.d(TAG, "get request hasPublicKeyOption="
                + (requestJson != null));
        if (requestJson == null) {
            executor.execute(() -> callback.onError(
                    new GetCredentialUnsupportedException(
                            "only public-key credentials in this store")));
            return;
        }
        final String json = requestJson;
        mWorker.execute(() -> {
            try {
                String result = service().getCredential(
                        BlackBoxCore.getAppPackageName(),
                        BlackBoxCore.getUserId(),
                        json, origin());
                String code = errorCode(result);
                if (code.isEmpty()) {
                    GetCredentialResponse response =
                            new GetCredentialResponse(
                                    new PublicKeyCredential(result));
                    executor.execute(() -> callback.onResult(response));
                } else if ("cancelled".equals(code)) {
                    executor.execute(() -> callback.onError(
                            new GetCredentialCancellationException(
                                    errorMessage(result))));
                } else if ("no_credential".equals(code)) {
                    executor.execute(() -> callback.onError(
                            new NoCredentialException(
                                    errorMessage(result))));
                } else {
                    executor.execute(() -> callback.onError(
                            new GetCredentialUnknownException(
                                    errorMessage(result))));
                }
            } catch (Exception e) {
                Slog.w(TAG, "get wiring failed", e);
                executor.execute(() -> callback.onError(
                        new GetCredentialUnknownException(
                                String.valueOf(e.getMessage()))));
            }
        });
    }

    @Override
    public void onClearCredential(
            ClearCredentialStateRequest request,
            CancellationSignal cancellationSignal,
            Executor executor,
            CredentialManagerCallback<Void, ClearCredentialException>
                    callback) {
        Slog.d(TAG, "clear credential state");
        executor.execute(() -> callback.onResult(null));
    }

    @Override
    public void onPrepareCredential(
            GetCredentialRequest request,
            CancellationSignal cancellationSignal,
            Executor executor,
            CredentialManagerCallback<PrepareGetCredentialResponse,
                    GetCredentialException> callback) {
        executor.execute(() -> callback.onError(
                new GetCredentialUnsupportedException(
                        "prepare flow not in this store yet")));
    }

    @Override
    public void onPrepareCredential(
            Context activityContext,
            PrepareGetCredentialResponse.PendingGetCredentialHandle handle,
            CancellationSignal cancellationSignal,
            Executor executor,
            CredentialManagerCallback<GetCredentialResponse,
                    GetCredentialException> callback) {
        executor.execute(() -> callback.onError(
                new GetCredentialUnsupportedException(
                        "prepare flow not in this store yet")));
    }
}
