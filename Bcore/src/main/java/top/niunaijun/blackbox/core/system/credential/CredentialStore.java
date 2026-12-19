package top.niunaijun.blackbox.core.system.credential;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import top.niunaijun.blackbox.utils.Slog;

/**
 * Body-held credential store. Entries (including key material)
 * live in one encrypted file in the body app's private storage;
 * the wrapping key stays in the host key store. Guest processes
 * only ever receive standard response JSON.
 */
final class CredentialStore {

    static final String TAG = "CredentialStore";
    private static final String KEY_ALIAS = "credential-store-key";
    private static final int IV_LEN = 12;

    private final Context mContext;

    CredentialStore(Context context) {
        mContext = context.getApplicationContext();
    }

    // ---------- storage ----------

    private File storeFile() {
        File dir = new File(mContext.getFilesDir(), "credential-store");
        if (!dir.isDirectory()) dir.mkdirs();
        return new File(dir, "entries.bin");
    }

    private SecretKey wrappingKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            return (SecretKey) ks.getKey(KEY_ALIAS, null);
        }
        KeyGenerator gen = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT
                        | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        Slog.d(TAG, "store key created");
        return gen.generateKey();
    }

    synchronized JSONArray loadEntries() {
        File f = storeFile();
        if (!f.exists() || f.length() <= IV_LEN) return new JSONArray();
        try {
            byte[] all = readAll(f);
            byte[] iv = new byte[IV_LEN];
            System.arraycopy(all, 0, iv, 0, IV_LEN);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey(),
                    new GCMParameterSpec(128, iv));
            byte[] plain = cipher.doFinal(all, IV_LEN,
                    all.length - IV_LEN);
            return new JSONArray(
                    new String(plain, StandardCharsets.UTF_8));
        } catch (Exception e) {
            Slog.w(TAG, "store load failed: " + e.getClass().getSimpleName());
            return new JSONArray();
        }
    }

    synchronized void saveEntries(JSONArray entries) throws Exception {
        byte[] plain = entries.toString()
                .getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey());
        byte[] iv = cipher.getIV();
        byte[] body = cipher.doFinal(plain);
        File f = storeFile();
        File tmp = new File(f.getParentFile(), "entries.bin.tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        out.write(iv);
        out.write(body);
        out.getFD().sync();
        out.close();
        if (!tmp.renameTo(f)) {
            FileOutputStream direct = new FileOutputStream(f);
            direct.write(iv);
            direct.write(body);
            direct.close();
            tmp.delete();
        }
        Slog.d(TAG, "store saved entries=" + entries.length());
    }

    private static byte[] readAll(File f) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        FileInputStream in = new FileInputStream(f);
        byte[] chunk = new byte[8192];
        int n;
        while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
        in.close();
        return buf.toByteArray();
    }

    // ---------- queries ----------

    JSONArray matchingEntries(JSONObject options, int userId) throws Exception {
        String rpId = options.optString("rpId", "");
        JSONArray allow = options.optJSONArray("allowCredentials");
        JSONArray entries = loadEntries();
        JSONArray out = new JSONArray();
        for (int i = entries.length() - 1; i >= 0; i--) {
            JSONObject e = entries.getJSONObject(i);
            if (e.optInt("userId", 0) == userId && matches(e, rpId, allow)) out.put(e);
        }
        return out;
    }

    private static boolean matches(JSONObject e, String rpId,
                                   JSONArray allow) {
        boolean hasAllow = allow != null && allow.length() > 0;
        if (hasAllow) {
            boolean listed = false;
            for (int j = 0; j < allow.length(); j++) {
                JSONObject item = allow.optJSONObject(j);
                if (item != null && e.optString("credId")
                        .equals(item.optString("id"))) {
                    listed = true;
                    break;
                }
            }
            if (!listed) return false;
        }
        if (!rpId.isEmpty() && !rpId.equals(e.optString("rpId"))) {
            return false;
        }
        if (!hasAllow && e.has("discoverable")
                && !e.optBoolean("discoverable", true)) {
            return false;
        }
        return true;
    }

    synchronized boolean deleteEntry(String credId) throws Exception {
        JSONArray entries = loadEntries();
        JSONArray kept = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.getJSONObject(i);
            if (credId.equals(e.optString("credId"))) {
                removed = true;
            } else {
                kept.put(e);
            }
        }
        if (removed) saveEntries(kept);
        Slog.d(TAG, "delete entry removed=" + removed);
        return removed;
    }

    String listEntriesMasked(String rpId) throws Exception {
        JSONArray entries = loadEntries();
        JSONArray out = new JSONArray();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.getJSONObject(i);
            if (rpId != null && !rpId.isEmpty()
                    && !rpId.equals(e.optString("rpId"))) {
                continue;
            }
            JSONObject m = new JSONObject();
            m.put("credId", e.optString("credId"));
            m.put("rpId", e.optString("rpId"));
            m.put("rpName", e.optString("rpName"));
            m.put("userName", e.optString("userName"));
            m.put("displayName", e.optString("displayName"));
            m.put("alg", e.optInt("alg", -7));
            m.put("signCount", e.optInt("signCount", 0));
            m.put("userId", e.optInt("userId", 0));
            m.put("createdAt", e.optLong("createdAt", 0));
            m.put("lastUsedAt", e.optLong("lastUsedAt", 0));
            out.put(m);
        }
        return out.toString();
    }

    // ---------- registration ----------

    synchronized String createEntry(JSONObject options, String origin,
                                    String guestPackage, int userId)
            throws Exception {
        String challenge = options.optString("challenge", "");
        if (challenge.isEmpty()) {
            throw new IllegalArgumentException("challenge missing");
        }
        JSONObject rp = options.optJSONObject("rp");
        String rpId = rp == null ? options.optString("rpId", "")
                : rp.optString("id", "");
        if (rpId.isEmpty()) {
            throw new IllegalArgumentException("rp id missing");
        }
        JSONObject user = options.optJSONObject("user");
        String userHandle = user == null ? "" : user.optString("id", "");
        String userName = user == null ? "" : user.optString("name", "");
        String displayName = user == null ? ""
                : user.optString("displayName", userName);
        if (!userHandle.isEmpty()) unb64(userHandle);

        int alg = chooseAlg(options);
        JSONObject selection =
                options.optJSONObject("authenticatorSelection");
        String resident = selection == null ? ""
                : selection.optString("residentKey", "");
        boolean requireResident = selection != null
                && selection.optBoolean("requireResidentKey", false);
        boolean discoverable = requireResident
                || "required".equals(resident)
                || "preferred".equals(resident)
                || resident.isEmpty();

        JSONArray entries = loadEntries();
        JSONArray exclude = options.optJSONArray("excludeCredentials");
        if (exclude != null) {
            for (int i = 0; i < exclude.length(); i++) {
                JSONObject item = exclude.optJSONObject(i);
                String id = item == null ? "" : item.optString("id");
                for (int j = 0; j < entries.length(); j++) {
                    JSONObject e = entries.getJSONObject(j);
                    if (e.optInt("userId", 0) == userId
                            && rpId.equals(e.optString("rpId"))
                            && id.equals(e.optString("credId"))) {
                        throw new IllegalStateException(
                                "credential already registered");
                    }
                }
            }
        }

        KeyPair pair;
        byte[] coseKey;
        if (alg == -257) {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(new RSAKeyGenParameterSpec(2048,
                    RSAKeyGenParameterSpec.F4), new SecureRandom());
            pair = gen.generateKeyPair();
            coseKey = coseRsaKey((RSAPublicKey) pair.getPublic());
        } else {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
            gen.initialize(new ECGenParameterSpec("secp256r1"),
                    new SecureRandom());
            pair = gen.generateKeyPair();
            coseKey = coseEcKey((ECPublicKey) pair.getPublic());
        }

        byte[] credId = new byte[32];
        new SecureRandom().nextBytes(credId);

        JSONObject clientData = new JSONObject();
        clientData.put("type", "webauthn.create");
        clientData.put("challenge", challenge);
        clientData.put("origin", origin);
        clientData.put("crossOrigin", false);
        byte[] clientDataBytes = clientData.toString()
                .getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream authData = new ByteArrayOutputStream();
        authData.write(sha256(rpId.getBytes(StandardCharsets.UTF_8)));
        // UP + UV + BE + BS + AT flags.
        authData.write(0x5d);
        authData.write(new byte[]{0, 0, 0, 0});
        authData.write(new byte[16]);
        authData.write((credId.length >> 8) & 0xff);
        authData.write(credId.length & 0xff);
        authData.write(credId);
        authData.write(coseKey);

        ByteArrayOutputStream attObj = new ByteArrayOutputStream();
        attObj.write(0xa3);
        writeText(attObj, "fmt");
        writeText(attObj, "none");
        writeText(attObj, "attStmt");
        attObj.write(0xa0);
        writeText(attObj, "authData");
        writeBytes(attObj, authData.toByteArray());

        JSONObject entry = new JSONObject();
        entry.put("credId", b64(credId));
        entry.put("rpId", rpId);
        entry.put("rpName", rp == null ? rpId
                : rp.optString("name", rpId));
        entry.put("userHandle", userHandle);
        entry.put("userName", userName);
        entry.put("displayName", displayName);
        entry.put("privateKey", b64(pair.getPrivate().getEncoded()));
        entry.put("alg", alg);
        entry.put("discoverable", discoverable);
        entry.put("signCount", 0);
        byte[] prfSecret = new byte[32];
        new SecureRandom().nextBytes(prfSecret);
        entry.put("prfSecret", b64(prfSecret));
        entry.put("guestPackage", guestPackage);
        entry.put("userId", userId);
        entry.put("createdAt", System.currentTimeMillis());
        entries.put(entry);
        saveEntries(entries);
        Slog.d(TAG, "entry created rp=" + rpId + " alg=" + alg
                + " discoverable=" + discoverable);

        JSONObject response = new JSONObject();
        response.put("clientDataJSON", b64(clientDataBytes));
        response.put("attestationObject", b64(attObj.toByteArray()));
        response.put("transports", new JSONArray().put("internal"));
        JSONObject out = new JSONObject();
        out.put("id", b64(credId));
        out.put("rawId", b64(credId));
        out.put("type", "public-key");
        out.put("response", response);
        out.put("authenticatorAttachment", "platform");
        JSONObject ext = extensionResults(options, discoverable);
        if (ext.length() > 0) out.put("clientExtensionResults", ext);
        return out.toString();
    }

    // ---------- assertion ----------

    synchronized String assertEntry(JSONObject options, String origin, int userId)
            throws Exception {
        String challenge = options.optString("challenge", "");
        if (challenge.isEmpty()) {
            throw new IllegalArgumentException("challenge missing");
        }
        String rpId = options.optString("rpId", "");
        JSONArray allow = options.optJSONArray("allowCredentials");
        JSONArray entries = loadEntries();
        JSONObject chosen = null;
        for (int i = entries.length() - 1; i >= 0; i--) {
            JSONObject e = entries.getJSONObject(i);
            if (e.optInt("userId", 0) == userId && matches(e, rpId, allow)) {
                chosen = e;
                break;
            }
        }
        if (chosen == null) return null;
        if (rpId.isEmpty()) rpId = chosen.optString("rpId");

        JSONObject clientData = new JSONObject();
        clientData.put("type", "webauthn.get");
        clientData.put("challenge", challenge);
        clientData.put("origin", origin);
        clientData.put("crossOrigin", false);
        byte[] clientDataBytes = clientData.toString()
                .getBytes(StandardCharsets.UTF_8);

        int count = chosen.optInt("signCount", 0) + 1;
        chosen.put("signCount", count);
        chosen.put("lastUsedAt", System.currentTimeMillis());
        saveEntries(entries);

        ByteArrayOutputStream authData = new ByteArrayOutputStream();
        authData.write(sha256(rpId.getBytes(StandardCharsets.UTF_8)));
        authData.write(0x1d);
        authData.write((count >> 24) & 0xff);
        authData.write((count >> 16) & 0xff);
        authData.write((count >> 8) & 0xff);
        authData.write(count & 0xff);
        byte[] authDataBytes = authData.toByteArray();

        int alg = chosen.optInt("alg", -7);
        PrivateKey priv = KeyFactory
                .getInstance(alg == -257 ? "RSA" : "EC")
                .generatePrivate(new PKCS8EncodedKeySpec(
                        unb64(chosen.getString("privateKey"))));
        Signature sig = Signature.getInstance(
                alg == -257 ? "SHA256withRSA" : "SHA256withECDSA");
        sig.initSign(priv);
        sig.update(authDataBytes);
        sig.update(sha256(clientDataBytes));
        byte[] signature = sig.sign();
        Slog.d(TAG, "assertion signed rp=" + rpId + " count=" + count);

        JSONObject response = new JSONObject();
        response.put("clientDataJSON", b64(clientDataBytes));
        response.put("authenticatorData", b64(authDataBytes));
        response.put("signature", b64(signature));
        String handle = chosen.optString("userHandle", "");
        if (!handle.isEmpty()) response.put("userHandle", handle);
        JSONObject out = new JSONObject();
        out.put("id", chosen.optString("credId"));
        out.put("rawId", chosen.optString("credId"));
        out.put("type", "public-key");
        out.put("response", response);
        out.put("authenticatorAttachment", "platform");
        JSONObject extOut = assertionExtensions(entries, chosen, options);
        if (extOut.length() > 0) {
            out.put("clientExtensionResults", extOut);
        }
        return out.toString();
    }

    // ---------- helpers ----------

    static String b64(byte[] data) {
        return Base64.encodeToString(data,
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    static byte[] unb64(String text) {
        return Base64.decode(text, Base64.URL_SAFE);
    }

    private static byte[] sha256(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }

    private static int chooseAlg(JSONObject options) {
        JSONArray params = options.optJSONArray("pubKeyCredParams");
        if (params == null || params.length() == 0) return -7;
        boolean rsa = false;
        for (int i = 0; i < params.length(); i++) {
            JSONObject p = params.optJSONObject(i);
            if (p == null) continue;
            int alg = p.optInt("alg", 0);
            if (alg == -7) return -7;
            if (alg == -257) rsa = true;
        }
        if (rsa) return -257;
        throw new IllegalArgumentException(
                "no supported pubKeyCredParams");
    }

    private static JSONObject extensionResults(JSONObject options,
                                               boolean discoverable)
            throws Exception {
        JSONObject out = new JSONObject();
        JSONObject ext = options.optJSONObject("extensions");
        if (ext == null) return out;
        if (ext.has("credProps")) {
            out.put("credProps",
                    new JSONObject().put("rk", discoverable));
        }
        if (ext.has("largeBlob")) {
            out.put("largeBlob",
                    new JSONObject().put("supported", true));
        }
        if (ext.has("prf")) {
            out.put("prf", new JSONObject().put("enabled", true));
        }
        return out;
    }

    private JSONObject assertionExtensions(JSONArray entries,
            JSONObject chosen, JSONObject options) throws Exception {
        JSONObject out = new JSONObject();
        JSONObject ext = options.optJSONObject("extensions");
        if (ext == null) return out;
        JSONObject prf = ext.optJSONObject("prf");
        if (prf != null) {
            JSONObject eval = prf.optJSONObject("eval");
            String secret = chosen.optString("prfSecret", "");
            if (eval != null && !secret.isEmpty()) {
                JSONObject results = new JSONObject();
                if (eval.has("first")) {
                    results.put("first", b64(prfOutput(secret,
                            unb64(eval.optString("first")))));
                }
                if (eval.has("second")) {
                    results.put("second", b64(prfOutput(secret,
                            unb64(eval.optString("second")))));
                }
                if (results.length() > 0) {
                    out.put("prf", new JSONObject()
                            .put("results", results));
                }
            }
        }
        JSONObject largeBlob = ext.optJSONObject("largeBlob");
        if (largeBlob != null) {
            JSONObject lb = new JSONObject();
            if (largeBlob.has("write")) {
                chosen.put("largeBlob", largeBlob.optString("write"));
                saveEntries(entries);
                lb.put("written", true);
            }
            if (largeBlob.optBoolean("read", false)) {
                String blob = chosen.optString("largeBlob", "");
                if (!blob.isEmpty()) lb.put("blob", blob);
            }
            if (lb.length() > 0) out.put("largeBlob", lb);
        }
        return out;
    }

    private static byte[] prfOutput(String secretB64, byte[] salt)
            throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write("WebAuthn PRF".getBytes(StandardCharsets.UTF_8));
        data.write(0);
        data.write(salt);
        javax.crypto.Mac mac =
                javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(
                unb64(secretB64), "HmacSHA256"));
        return mac.doFinal(sha256(data.toByteArray()));
    }

    private static byte[] coseEcKey(ECPublicKey pub) throws Exception {
        byte[] x = fixed32(pub.getW().getAffineX().toByteArray());
        byte[] y = fixed32(pub.getW().getAffineY().toByteArray());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xa5);
        writeInt(out, 1);
        writeInt(out, 2);
        writeInt(out, 3);
        writeInt(out, -7);
        writeInt(out, -1);
        writeInt(out, 1);
        writeInt(out, -2);
        writeBytes(out, x);
        writeInt(out, -3);
        writeBytes(out, y);
        return out.toByteArray();
    }

    private static byte[] coseRsaKey(RSAPublicKey pub) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xa4);
        writeInt(out, 1);
        writeInt(out, 3);
        writeInt(out, 3);
        writeInt(out, -257);
        writeInt(out, -1);
        writeBytes(out, unsigned(pub.getModulus()));
        writeInt(out, -2);
        writeBytes(out, unsigned(pub.getPublicExponent()));
        return out.toByteArray();
    }

    private static byte[] unsigned(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            byte[] trimmed = new byte[raw.length - 1];
            System.arraycopy(raw, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return raw;
    }

    private static byte[] fixed32(byte[] in) {
        byte[] out = new byte[32];
        int srcPos = Math.max(0, in.length - 32);
        int len = Math.min(32, in.length);
        System.arraycopy(in, srcPos, out, 32 - len, len);
        return out;
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        if (value >= 0) {
            writeHead(out, 0, value);
        } else {
            writeHead(out, 1, -1 - value);
        }
    }

    private static void writeText(ByteArrayOutputStream out, String text)
            throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        writeHead(out, 3, bytes.length);
        out.write(bytes);
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes)
            throws Exception {
        writeHead(out, 2, bytes.length);
        out.write(bytes);
    }

    private static void writeHead(ByteArrayOutputStream out, int major,
                                  int value) {
        int mt = major << 5;
        if (value < 24) {
            out.write(mt | value);
        } else if (value < 256) {
            out.write(mt | 24);
            out.write(value);
        } else if (value < 65536) {
            out.write(mt | 25);
            out.write((value >> 8) & 0xff);
            out.write(value & 0xff);
        } else {
            out.write(mt | 26);
            out.write((value >> 24) & 0xff);
            out.write((value >> 16) & 0xff);
            out.write((value >> 8) & 0xff);
            out.write(value & 0xff);
        }
    }
}
