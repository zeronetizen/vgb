package top.niunaijun.blackbox.credtest;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.credentials.CreateCredentialResponse;
import androidx.credentials.CreatePublicKeyCredentialRequest;
import androidx.credentials.CreatePublicKeyCredentialResponse;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.GetPublicKeyCredentialOption;
import androidx.credentials.PublicKeyCredential;
import androidx.credentials.exceptions.CreateCredentialException;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Passkey create / get check page. Each button runs one credential flow
 * through Credential Manager and reports the outcome on screen, in logcat
 * (tag CredTest) and in filesDir/credtest-result.json. "Run all" chains
 * create, get, local signature check, a get with an unknown allow-list id,
 * and a second get to watch the signature counter move. Every flow may
 * show a confirmation prompt first, so steps advance from callbacks and
 * nothing blocks the main thread.
 */
public class MainActivity extends Activity {
    private static final String TAG = "CredTest";
    private static final String RESULT_FILE = "credtest-result.json";
    private static final String STATE_FILE = "credtest-state.json";

    private interface StepDone {
        void run(boolean ok);
    }

    /** Data kept from one get response for the local checks. */
    private static final class GetData {
        byte[] credentialId;
        byte[] authData;
        byte[] clientDataJson;
        byte[] signature;
        byte[] challenge;
        int flags;
        long signCount;
    }

    private final SecureRandom random = new SecureRandom();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Executor mainExecutor = runnable -> mainHandler.post(runnable);
    private final List<Button> buttons = new ArrayList<>();

    private CredentialManager credentialManager;
    private TextView output;
    private ScrollView scroll;
    private boolean busy;

    // Credential created by the create step (also saved to STATE_FILE so a
    // later get still works after the page is reopened).
    private byte[] createdId;
    private PublicKey publicKey;
    private int publicKeyAlg;

    private GetData firstGet;
    private GetData secondGet;
    private long signCountFirst = -1;
    private long signCountSecond = -1;

    private JSONObject resultRoot = new JSONObject();
    private JSONArray resultSteps = new JSONArray();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        credentialManager = CredentialManager.create(this);
        buildUi();
        initResult();
        loadState();
        Log.d(TAG, "dbg start pkg=" + getPackageName()
                + " sdk=" + android.os.Build.VERSION.SDK_INT
                + " loadedIdLen=" + (createdId == null ? -1 : createdId.length)
                + " alg=" + publicKeyAlg);
        appendLine("CredTest ready");
        appendLine("result file: " + new File(getFilesDir(), RESULT_FILE).getAbsolutePath());
        appendLine(createdId == null
                ? "no saved credential yet, press Create or Run all"
                : "saved credential loaded, idLen=" + createdId.length + " alg=" + publicKeyAlg);
        appendLine("confirm each prompt when it appears");
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        Button runAll = makeButton("Run all", v -> startRunAll());
        root.addView(runAll);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(makeButton("Create", v -> {
            if (busy) return;
            setBusy(true);
            doCreate(ok -> setBusy(false));
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(makeButton("Get", v -> {
            if (busy) return;
            setBusy(true);
            doGet("get", ok -> setBusy(false));
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(makeButton("Get wrong allow-list", v -> {
            if (busy) return;
            setBusy(true);
            doGetWrong(ok -> setBusy(false));
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        output = new TextView(this);
        output.setTextSize(13);
        output.setTypeface(android.graphics.Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        scroll = new ScrollView(this);
        scroll.addView(output);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private Button makeButton(String text, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(listener);
        buttons.add(button);
        return button;
    }

    private void setBusy(boolean value) {
        busy = value;
        for (Button button : buttons) {
            button.setEnabled(!value);
        }
        Log.d(TAG, "dbg busy=" + value);
    }

    private void appendLine(String line) {
        output.append(line + "\n");
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    // ------------------------------------------------------------------
    // Run all: create -> get -> verify -> wrong allow-list -> get again
    // ------------------------------------------------------------------

    private void startRunAll() {
        if (busy) {
            return;
        }
        resetRun();
        setBusy(true);
        appendLine("run all start");
        Log.d(TAG, "dbg run_all start");
        doCreate(createOk -> {
            if (!createOk) {
                appendLine("run all stopped after create");
                Log.d(TAG, "dbg run_all stopped stage=create");
                setBusy(false);
                return;
            }
            doGet("get", getOk -> {
                doVerify();
                doGetWrong(wrongOk -> doGet("get_again", againOk -> {
                    doCounter();
                    appendLine("run all done");
                    Log.d(TAG, "dbg run_all done");
                    setBusy(false);
                }));
            });
        });
    }

    private void resetRun() {
        resultRoot = new JSONObject();
        resultSteps = new JSONArray();
        firstGet = null;
        secondGet = null;
        signCountFirst = -1;
        signCountSecond = -1;
        initResult();
        writeResult();
    }

    // ------------------------------------------------------------------
    // Create step
    // ------------------------------------------------------------------

    private void doCreate(StepDone done) {
        byte[] challenge = randomBytes(32);
        appendLine("running create, confirm if asked");
        Log.d(TAG, "dbg create start challengePrefix=" + prefix(challenge));
        final boolean[] finished = {false};
        try {
            String requestJson = buildCreateRequestJson(challenge);
            Log.d(TAG, "dbg create requestBytes=" + requestJson.length());
            credentialManager.createCredentialAsync(this,
                    new CreatePublicKeyCredentialRequest(requestJson),
                    null, mainExecutor,
                    new CredentialManagerCallback<CreateCredentialResponse,
                            CreateCredentialException>() {
                        @Override
                        public void onResult(CreateCredentialResponse response) {
                            finished[0] = true;
                            Log.d(TAG, "dbg create callback result type="
                                    + response.getClass().getSimpleName());
                            handleCreateResult(response, challenge, done);
                        }

                        @Override
                        public void onError(CreateCredentialException e) {
                            finished[0] = true;
                            Log.d(TAG, "dbg create callback error="
                                    + e.getClass().getSimpleName());
                            recordStep("create", false, errorDetail("error", e));
                            done.run(false);
                        }
                    });
        } catch (Exception e) {
            Log.e(TAG, "dbg create call failed", e);
            if (!finished[0]) {
                recordStep("create", false, errorDetail("call_error", e));
                done.run(false);
            }
        }
    }

    private void handleCreateResult(CreateCredentialResponse response, byte[] challenge,
                                    StepDone done) {
        boolean ok = false;
        String detail;
        try {
            if (!(response instanceof CreatePublicKeyCredentialResponse)) {
                detail = "unexpected_response_type:" + response.getClass().getSimpleName();
                recordStep("create", false, detail);
                done.run(false);
                return;
            }
            String json = ((CreatePublicKeyCredentialResponse) response)
                    .getRegistrationResponseJson();
            JSONObject root = new JSONObject(json);
            byte[] id = decodeId(root);
            JSONObject resp = root.optJSONObject("response");
            if (resp == null) {
                throw new IllegalArgumentException("missing_response_object");
            }
            byte[] clientData = unb64(resp.optString("clientDataJSON", ""));
            byte[] attestation = unb64(resp.optString("attestationObject", ""));
            Log.d(TAG, "dbg create response jsonLen=" + json.length()
                    + " idLen=" + (id == null ? -1 : id.length)
                    + " clientDataLen=" + clientData.length
                    + " attestationLen=" + attestation.length);

            JSONObject client = new JSONObject(new String(clientData, StandardCharsets.UTF_8));
            boolean typeOk = "webauthn.create".equals(client.optString("type", ""));
            boolean challengeOk = Arrays.equals(
                    unb64(client.optString("challenge", "")), challenge);

            PasskeyCheck.CreatedInfo info = null;
            String coseError = null;
            try {
                info = PasskeyCheck.parseAttestation(attestation);
            } catch (Exception e) {
                coseError = e.getClass().getSimpleName() + ":" + sanitize(e.getMessage());
                Log.d(TAG, "dbg create attestation parse failed " + coseError);
            }

            PublicKey key = null;
            int alg = 0;
            String keySource = "none";
            if (info != null && info.publicKey != null) {
                key = info.publicKey;
                alg = info.alg;
                keySource = "cose";
            } else {
                // Fallback: some responses also carry the key as SPKI.
                String spki = resp.optString("publicKey", "");
                if (!spki.isEmpty()) {
                    alg = resp.optInt("publicKeyAlgorithm", 0);
                    key = PasskeyCheck.publicKeyFromSpki(unb64(spki), alg);
                    if (alg == 0) {
                        alg = PasskeyCheck.algOf(key);
                    }
                    keySource = "spki";
                }
            }

            String credIdMatch = "unknown";
            if (info != null && info.credentialId != null && id != null) {
                credIdMatch = String.valueOf(Arrays.equals(info.credentialId, id));
            }
            boolean rpIdHashOk = info == null || info.rpIdHashOk;

            if (id != null) {
                createdId = id;
            }
            if (key != null) {
                publicKey = key;
                publicKeyAlg = alg;
            }
            if (createdId != null && publicKey != null) {
                saveState();
            }

            String rk = "unknown";
            JSONObject extensions = root.optJSONObject("clientExtensionResults");
            if (extensions != null) {
                JSONObject credProps = extensions.optJSONObject("credProps");
                if (credProps != null && credProps.has("rk")) {
                    rk = String.valueOf(credProps.optBoolean("rk"));
                }
            }

            ok = id != null && key != null && typeOk && challengeOk
                    && !"false".equals(credIdMatch) && rpIdHashOk;
            detail = "fmt=" + (info == null ? "unknown" : info.fmt)
                    + ",alg=" + alg
                    + ",idLen=" + (id == null ? -1 : id.length)
                    + ",flags=" + (info == null ? "unknown" : hexFlags(info.flags))
                    + ",rk=" + rk
                    + ",keySource=" + keySource
                    + ",challengeOk=" + challengeOk
                    + ",typeOk=" + typeOk
                    + ",credIdMatch=" + credIdMatch
                    + ",rpIdHashOk=" + rpIdHashOk
                    + ",origin=" + client.optString("origin", "")
                    + (coseError == null ? "" : ",coseError=" + coseError);
            Log.d(TAG, "dbg create parsed ok=" + ok + " " + detail);
        } catch (Exception e) {
            Log.e(TAG, "dbg create handle failed", e);
            detail = errorDetail("parse_error", e);
            ok = false;
        }
        recordStep("create", ok, detail);
        done.run(ok);
    }

    // ------------------------------------------------------------------
    // Get steps
    // ------------------------------------------------------------------

    private void doGet(String stepName, StepDone done) {
        if (createdId == null) {
            recordStep(stepName, false, "no_created_id_press_create_first");
            done.run(false);
            return;
        }
        byte[] challenge = randomBytes(32);
        appendLine("running " + stepName + ", confirm if asked");
        Log.d(TAG, "dbg " + stepName + " start challengePrefix=" + prefix(challenge)
                + " allowIdPrefix=" + prefix(createdId));
        final boolean[] finished = {false};
        try {
            String requestJson = buildGetRequestJson(challenge, createdId);
            Log.d(TAG, "dbg " + stepName + " requestBytes=" + requestJson.length());
            credentialManager.getCredentialAsync(this,
                    new GetCredentialRequest.Builder()
                            .addCredentialOption(new GetPublicKeyCredentialOption(requestJson))
                            .build(),
                    null, mainExecutor,
                    new CredentialManagerCallback<GetCredentialResponse,
                            GetCredentialException>() {
                        @Override
                        public void onResult(GetCredentialResponse response) {
                            finished[0] = true;
                            Log.d(TAG, "dbg " + stepName + " callback result");
                            handleGetResult(stepName, response, challenge, done);
                        }

                        @Override
                        public void onError(GetCredentialException e) {
                            finished[0] = true;
                            Log.d(TAG, "dbg " + stepName + " callback error="
                                    + e.getClass().getSimpleName());
                            recordStep(stepName, false, errorDetail("error", e));
                            done.run(false);
                        }
                    });
        } catch (Exception e) {
            Log.e(TAG, "dbg " + stepName + " call failed", e);
            if (!finished[0]) {
                recordStep(stepName, false, errorDetail("call_error", e));
                done.run(false);
            }
        }
    }

    private void handleGetResult(String stepName, GetCredentialResponse response,
                                 byte[] challenge, StepDone done) {
        boolean ok = false;
        String detail;
        try {
            Credential credential = response.getCredential();
            if (!(credential instanceof PublicKeyCredential)) {
                detail = "unexpected_credential_type:"
                        + (credential == null ? "null" : credential.getClass().getSimpleName());
                recordStep(stepName, false, detail);
                done.run(false);
                return;
            }
            String json = ((PublicKeyCredential) credential).getAuthenticationResponseJson();
            JSONObject root = new JSONObject(json);
            byte[] id = decodeId(root);
            JSONObject resp = root.optJSONObject("response");
            if (resp == null) {
                throw new IllegalArgumentException("missing_response_object");
            }
            byte[] clientData = unb64(resp.optString("clientDataJSON", ""));
            byte[] authData = unb64(resp.optString("authenticatorData", ""));
            byte[] signature = unb64(resp.optString("signature", ""));
            int userHandleLen = -1;
            Object userHandle = resp.opt("userHandle");
            if (userHandle instanceof String && !((String) userHandle).isEmpty()) {
                userHandleLen = unb64((String) userHandle).length;
            }
            if (clientData.length == 0 || authData.length == 0 || signature.length == 0) {
                throw new IllegalArgumentException("missing_fields_clientData="
                        + clientData.length + "_authData=" + authData.length
                        + "_signature=" + signature.length);
            }
            PasskeyCheck.AuthDataInfo auth = PasskeyCheck.parseAuthData(authData);
            boolean idMatch = id != null && createdId != null
                    && Arrays.equals(id, createdId);
            Log.d(TAG, "dbg " + stepName + " response jsonLen=" + json.length()
                    + " idLen=" + (id == null ? -1 : id.length)
                    + " authDataLen=" + authData.length
                    + " signatureLen=" + signature.length
                    + " signCount=" + auth.signCount
                    + " idMatch=" + idMatch);

            GetData data = new GetData();
            data.credentialId = id;
            data.authData = authData;
            data.clientDataJson = clientData;
            data.signature = signature;
            data.challenge = challenge;
            data.flags = auth.flags;
            data.signCount = auth.signCount;
            if ("get_again".equals(stepName)) {
                secondGet = data;
                signCountSecond = auth.signCount;
            } else {
                firstGet = data;
                signCountFirst = auth.signCount;
            }

            ok = idMatch;
            detail = "idLen=" + (id == null ? -1 : id.length)
                    + ",idMatch=" + idMatch
                    + ",flags=" + hexFlags(auth.flags)
                    + ",signCount=" + auth.signCount
                    + ",userHandleLen=" + userHandleLen;
        } catch (Exception e) {
            Log.e(TAG, "dbg " + stepName + " handle failed", e);
            detail = errorDetail("parse_error", e);
            ok = false;
        }
        recordStep(stepName, ok, detail);
        done.run(ok);
    }

    private void doGetWrong(StepDone done) {
        String stepName = "get_wrong_allow_list";
        byte[] wrongId = randomBytes(32);
        while (createdId != null && Arrays.equals(wrongId, createdId)) {
            wrongId = randomBytes(32);
        }
        byte[] challenge = randomBytes(32);
        appendLine("running get with unknown allow-list id, failure expected");
        Log.d(TAG, "dbg " + stepName + " start challengePrefix=" + prefix(challenge)
                + " allowIdPrefix=" + prefix(wrongId));
        final boolean[] finished = {false};
        try {
            String requestJson = buildGetRequestJson(challenge, wrongId);
            credentialManager.getCredentialAsync(this,
                    new GetCredentialRequest.Builder()
                            .addCredentialOption(new GetPublicKeyCredentialOption(requestJson))
                            .build(),
                    null, mainExecutor,
                    new CredentialManagerCallback<GetCredentialResponse,
                            GetCredentialException>() {
                        @Override
                        public void onResult(GetCredentialResponse response) {
                            finished[0] = true;
                            int idLen = -1;
                            try {
                                Credential credential = response.getCredential();
                                if (credential instanceof PublicKeyCredential) {
                                    JSONObject root = new JSONObject(
                                            ((PublicKeyCredential) credential)
                                                    .getAuthenticationResponseJson());
                                    byte[] id = decodeId(root);
                                    idLen = id == null ? -1 : id.length;
                                }
                            } catch (Exception e) {
                                Log.d(TAG, "dbg " + stepName
                                        + " unexpected result parse failed "
                                        + e.getClass().getSimpleName());
                            }
                            Log.d(TAG, "dbg " + stepName + " unexpected success idLen=" + idLen);
                            recordStep(stepName, false, "unexpected_success:idLen=" + idLen);
                            done.run(false);
                        }

                        @Override
                        public void onError(GetCredentialException e) {
                            finished[0] = true;
                            boolean cancelled = e instanceof GetCredentialCancellationException;
                            Log.d(TAG, "dbg " + stepName + " callback error="
                                    + e.getClass().getSimpleName()
                                    + " cancelled=" + cancelled);
                            // Any failure except a user cancel counts as the
                            // expected outcome; the error class stays in the
                            // detail so the result can be judged from the log.
                            recordStep(stepName, !cancelled,
                                    errorDetail(cancelled
                                            ? "cancelled_not_conclusive"
                                            : "expected_failure", e));
                            done.run(!cancelled);
                        }
                    });
        } catch (Exception e) {
            Log.e(TAG, "dbg " + stepName + " call failed", e);
            if (!finished[0]) {
                recordStep(stepName, false, errorDetail("call_error", e));
                done.run(false);
            }
        }
    }

    // ------------------------------------------------------------------
    // Local checks
    // ------------------------------------------------------------------

    private boolean doVerify() {
        String stepName = "verify";
        if (firstGet == null || publicKey == null) {
            recordStep(stepName, false, "missing_get_response_or_key");
            return false;
        }
        boolean ok = false;
        String detail;
        try {
            JSONObject client = new JSONObject(
                    new String(firstGet.clientDataJson, StandardCharsets.UTF_8));
            boolean typeOk = "webauthn.get".equals(client.optString("type", ""));
            boolean challengeOk = Arrays.equals(
                    unb64(client.optString("challenge", "")), firstGet.challenge);
            boolean rpIdHashOk = PasskeyCheck.rpIdHashMatches(firstGet.authData);
            boolean idMatch = firstGet.credentialId != null && createdId != null
                    && Arrays.equals(firstGet.credentialId, createdId);
            boolean sigOk;
            String sigError = "";
            try {
                sigOk = PasskeyCheck.verifySignature(publicKey, publicKeyAlg,
                        firstGet.authData, firstGet.clientDataJson, firstGet.signature);
            } catch (Exception e) {
                sigOk = false;
                sigError = ",sigError=" + e.getClass().getSimpleName();
                Log.d(TAG, "dbg verify signature check raised "
                        + e.getClass().getSimpleName());
            }
            ok = sigOk && challengeOk && rpIdHashOk && typeOk && idMatch;
            detail = "sigOk=" + sigOk
                    + ",challengeOk=" + challengeOk
                    + ",rpIdHashOk=" + rpIdHashOk
                    + ",typeOk=" + typeOk
                    + ",idMatch=" + idMatch
                    + ",alg=" + publicKeyAlg
                    + ",flags=" + hexFlags(firstGet.flags)
                    + ",signCount=" + firstGet.signCount
                    + ",origin=" + client.optString("origin", "")
                    + sigError;
            Log.d(TAG, "dbg verify ok=" + ok + " " + detail);
        } catch (Exception e) {
            Log.e(TAG, "dbg verify failed", e);
            detail = errorDetail("verify_error", e);
            ok = false;
        }
        recordStep(stepName, ok, detail);
        return ok;
    }

    private boolean doCounter() {
        String stepName = "counter";
        boolean ok;
        String detail;
        if (signCountFirst < 0 || signCountSecond < 0) {
            ok = false;
            detail = "missing_counts:first=" + signCountFirst
                    + ",second=" + signCountSecond;
        } else {
            ok = signCountSecond > signCountFirst;
            detail = "first=" + signCountFirst + ",second=" + signCountSecond;
        }
        Log.d(TAG, "dbg counter ok=" + ok + " " + detail);
        recordStep(stepName, ok, detail);
        return ok;
    }

    // ------------------------------------------------------------------
    // Request JSON
    // ------------------------------------------------------------------

    private String buildCreateRequestJson(byte[] challenge) throws Exception {
        JSONObject request = new JSONObject();
        request.put("challenge", b64url(challenge));
        JSONObject rp = new JSONObject();
        rp.put("id", PasskeyCheck.RP_ID);
        rp.put("name", "Example");
        request.put("rp", rp);
        JSONObject user = new JSONObject();
        user.put("id", b64url("user-1".getBytes(StandardCharsets.UTF_8)));
        user.put("name", "alice@example.com");
        user.put("displayName", "Alice");
        request.put("user", user);
        JSONArray params = new JSONArray();
        JSONObject es256 = new JSONObject();
        es256.put("type", "public-key");
        es256.put("alg", PasskeyCheck.ALG_ES256);
        params.put(es256);
        JSONObject rs256 = new JSONObject();
        rs256.put("type", "public-key");
        rs256.put("alg", PasskeyCheck.ALG_RS256);
        params.put(rs256);
        request.put("pubKeyCredParams", params);
        JSONObject selection = new JSONObject();
        selection.put("residentKey", "preferred");
        selection.put("userVerification", "preferred");
        request.put("authenticatorSelection", selection);
        request.put("attestation", "none");
        JSONObject extensions = new JSONObject();
        extensions.put("credProps", true);
        request.put("extensions", extensions);
        return request.toString();
    }

    private String buildGetRequestJson(byte[] challenge, byte[] allowId) throws Exception {
        JSONObject request = new JSONObject();
        request.put("challenge", b64url(challenge));
        request.put("rpId", PasskeyCheck.RP_ID);
        JSONArray allow = new JSONArray();
        JSONObject entry = new JSONObject();
        entry.put("type", "public-key");
        entry.put("id", b64url(allowId));
        allow.put(entry);
        request.put("allowCredentials", allow);
        request.put("userVerification", "preferred");
        return request.toString();
    }

    // ------------------------------------------------------------------
    // Result recording and saved state
    // ------------------------------------------------------------------

    private void initResult() {
        try {
            resultRoot.put("package", getPackageName());
            resultRoot.put("startedAtMillis", System.currentTimeMillis());
            resultRoot.put("steps", resultSteps);
        } catch (Exception e) {
            Log.e(TAG, "dbg init result failed", e);
        }
    }

    private void recordStep(String step, boolean ok, String detail) {
        String clean = sanitize(detail);
        String line = "step=" + step + " ok=" + ok + " detail=" + clean;
        Log.i(TAG, line);
        appendLine(line);
        try {
            JSONObject entry = new JSONObject();
            entry.put("step", step);
            entry.put("ok", ok);
            entry.put("detail", clean);
            entry.put("timeMillis", System.currentTimeMillis());
            resultSteps.put(entry);
            resultRoot.put(step, entry);
        } catch (Exception e) {
            Log.e(TAG, "dbg record step failed step=" + step, e);
        }
        writeResult();
    }

    private void writeResult() {
        try {
            resultRoot.put("steps", resultSteps);
            resultRoot.put("createdId",
                    createdId == null ? JSONObject.NULL : b64url(createdId));
            resultRoot.put("alg", publicKeyAlg);
            resultRoot.put("signCountFirst",
                    signCountFirst < 0 ? JSONObject.NULL : signCountFirst);
            resultRoot.put("signCountSecond",
                    signCountSecond < 0 ? JSONObject.NULL : signCountSecond);
            resultRoot.put("updatedAtMillis", System.currentTimeMillis());
            byte[] bytes = resultRoot.toString(2).getBytes(StandardCharsets.UTF_8);
            File out = new File(getFilesDir(), RESULT_FILE);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(bytes);
            }
            Log.d(TAG, "dbg wrote result bytes=" + bytes.length
                    + " steps=" + resultSteps.length());
        } catch (Exception e) {
            Log.e(TAG, "dbg write result failed", e);
        }
    }

    private void saveState() {
        try {
            JSONObject state = new JSONObject();
            state.put("id", b64url(createdId));
            state.put("alg", publicKeyAlg);
            state.put("publicKeySpki", b64url(publicKey.getEncoded()));
            File out = new File(getFilesDir(), STATE_FILE);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(state.toString().getBytes(StandardCharsets.UTF_8));
            }
            Log.d(TAG, "dbg saved state idLen=" + createdId.length
                    + " alg=" + publicKeyAlg);
        } catch (Exception e) {
            Log.e(TAG, "dbg save state failed", e);
        }
    }

    private void loadState() {
        File in = new File(getFilesDir(), STATE_FILE);
        if (!in.exists()) {
            Log.d(TAG, "dbg no saved state");
            return;
        }
        try {
            JSONObject state = new JSONObject(new String(
                    Files.readAllBytes(in.toPath()), StandardCharsets.UTF_8));
            byte[] id = unb64(state.optString("id", ""));
            int alg = state.optInt("alg", 0);
            byte[] spki = unb64(state.optString("publicKeySpki", ""));
            if (id.length == 0 || spki.length == 0) {
                Log.d(TAG, "dbg saved state incomplete");
                return;
            }
            createdId = id;
            publicKeyAlg = alg;
            publicKey = PasskeyCheck.publicKeyFromSpki(spki, alg);
            if (publicKeyAlg == 0) {
                publicKeyAlg = PasskeyCheck.algOf(publicKey);
            }
            Log.d(TAG, "dbg loaded state idLen=" + id.length + " alg=" + publicKeyAlg);
        } catch (Exception e) {
            Log.e(TAG, "dbg load state failed", e);
            createdId = null;
            publicKey = null;
            publicKeyAlg = 0;
        }
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String b64url(byte[] bytes) {
        return Base64.encodeToString(bytes,
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private static byte[] unb64(String value) {
        if (value == null || value.isEmpty()) {
            return new byte[0];
        }
        return Base64.decode(value.trim(), Base64.URL_SAFE);
    }

    private static byte[] decodeId(JSONObject root) {
        String rawId = root.optString("rawId", "");
        String id = rawId.isEmpty() ? root.optString("id", "") : rawId;
        if (id.isEmpty()) {
            return null;
        }
        byte[] decoded = unb64(id);
        return decoded.length == 0 ? null : decoded;
    }

    private static String prefix(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "none";
        }
        String encoded = b64url(bytes);
        return encoded.substring(0, Math.min(8, encoded.length()));
    }

    private static String hexFlags(int flags) {
        return String.format("0x%02x", flags);
    }

    private static String sanitize(String value) {
        if (value == null) {
            return "";
        }
        String clean = value.replaceAll("\\s+", "_");
        if (clean.length() > 220) {
            clean = clean.substring(0, 220);
        }
        return clean;
    }

    private static String errorDetail(String prefix, Exception e) {
        String message = e.getMessage();
        return prefix + ":" + e.getClass().getSimpleName()
                + (message == null || message.isEmpty() ? "" : ":" + sanitize(message));
    }
}
