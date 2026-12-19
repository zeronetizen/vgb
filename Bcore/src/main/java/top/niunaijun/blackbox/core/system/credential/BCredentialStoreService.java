package top.niunaijun.blackbox.core.system.credential;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.ISystemService;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Body credential service. Guest requests arrive over binder,
 * the user confirms on a body screen, and only standard
 * response JSON goes back to the guest.
 */
public class BCredentialStoreService
        extends IBCredentialStoreService.Stub implements ISystemService {

    public static final String TAG = "BCredentialStoreService";
    private static final BCredentialStoreService sService =
            new BCredentialStoreService();

    private CredentialStore mStore;

    public static BCredentialStoreService get() {
        return sService;
    }

    @Override
    public void systemReady() {
        Slog.d(TAG, "credential store service ready");
    }

    private CredentialStore store() {
        if (mStore == null) {
            Context ctx = BlackBoxCore.getContext();
            mStore = new CredentialStore(ctx);
        }
        return mStore;
    }

    private static String error(String code, String message) {
        try {
            JSONObject o = new JSONObject();
            o.put("error", code);
            o.put("message", message);
            return o.toString();
        } catch (Exception e) {
            return "{\"error\":\"unknown\"}";
        }
    }

    @Override
    public String createCredential(String guestPackage, int userId,
                                   String requestJson, String origin) {
        Slog.d(TAG, "create request guest=" + guestPackage
                + " user=" + userId);
        try {
            JSONObject options = new JSONObject(requestJson);
            JSONObject rp = options.optJSONObject("rp");
            String rpId = rp == null ? options.optString("rpId", "")
                    : rp.optString("id", "");
            JSONObject user = options.optJSONObject("user");
            String userName = user == null ? ""
                    : user.optString("name", "");
            boolean approved = CredentialConfirmActivity.ask(
                    BlackBoxCore.getContext(),
                    "Create credential",
                    rpId + "\n" + userName + "\n" + guestPackage);
            if (!approved) {
                return error("cancelled", "user cancelled");
            }
            return store().createEntry(options, origin,
                    guestPackage, userId);
        } catch (IllegalStateException e) {
            return error("already_registered", e.getMessage());
        } catch (Exception e) {
            Slog.w(TAG, "create failed", e);
            return error("unknown",
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    @Override
    public String getCredential(String guestPackage, int userId,
                                String requestJson, String origin) {
        Slog.d(TAG, "get request guest=" + guestPackage
                + " user=" + userId);
        try {
            JSONObject options = new JSONObject(requestJson);
            JSONArray matching = store().matchingEntries(options, userId);
            if (matching.length() == 0) {
                Slog.d(TAG, "get no matching entry");
                return error("no_credential", "no matching entry");
            }
            JSONObject first = matching.getJSONObject(0);
            boolean approved = CredentialConfirmActivity.ask(
                    BlackBoxCore.getContext(),
                    "Use credential",
                    first.optString("rpId") + "\n"
                            + first.optString("userName") + "\n"
                            + guestPackage);
            if (!approved) {
                return error("cancelled", "user cancelled");
            }
            String result = store().assertEntry(options, origin, userId);
            if (result == null) {
                return error("no_credential", "no matching entry");
            }
            return result;
        } catch (Exception e) {
            Slog.w(TAG, "get failed", e);
            return error("unknown",
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    @Override
    public String listEntries(String rpId) {
        try {
            return store().listEntriesMasked(rpId);
        } catch (Exception e) {
            Slog.w(TAG, "list failed", e);
            return "[]";
        }
    }

    @Override
    public boolean deleteEntry(String credentialId) {
        try {
            return store().deleteEntry(credentialId);
        } catch (Exception e) {
            Slog.w(TAG, "delete failed", e);
            return false;
        }
    }
}
