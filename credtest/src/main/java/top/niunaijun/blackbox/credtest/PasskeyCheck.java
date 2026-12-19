package top.niunaijun.blackbox.credtest;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Map;

/**
 * Local checks over credential response data: read the attestation object
 * and authenticator data, pull the public key out of the COSE key entry,
 * and check assertion signatures against it. Plain WebAuthn response
 * shapes, nothing provider-specific.
 */
final class PasskeyCheck {
    static final String RP_ID = "example.com";
    static final int ALG_ES256 = -7;
    static final int ALG_RS256 = -257;

    private PasskeyCheck() {}

    /** Fields read out of a create response attestation object. */
    static final class CreatedInfo {
        String fmt;
        byte[] authData;
        byte[] credentialId; // from attested credential data, may be null
        PublicKey publicKey;
        int alg;
        int flags;
        long signCount;
        boolean rpIdHashOk;
    }

    /** Fields read out of a get response authenticator data block. */
    static final class AuthDataInfo {
        int flags;
        long signCount;
        boolean rpIdHashOk;
    }

    static byte[] sha256(byte[] input) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(input);
    }

    static boolean rpIdHashMatches(byte[] authData) throws Exception {
        if (authData == null || authData.length < 32) {
            return false;
        }
        byte[] expected = sha256(RP_ID.getBytes(StandardCharsets.UTF_8));
        return MessageDigest.isEqual(expected, Arrays.copyOfRange(authData, 0, 32));
    }

    static AuthDataInfo parseAuthData(byte[] authData) throws Exception {
        if (authData == null || authData.length < 37) {
            throw new IllegalArgumentException("auth_data_short_"
                    + (authData == null ? -1 : authData.length));
        }
        AuthDataInfo info = new AuthDataInfo();
        info.flags = authData[32] & 0xff;
        info.signCount = ((long) (authData[33] & 0xff) << 24)
                | ((long) (authData[34] & 0xff) << 16)
                | ((long) (authData[35] & 0xff) << 8)
                | (authData[36] & 0xffL);
        info.rpIdHashOk = rpIdHashMatches(authData);
        return info;
    }

    /**
     * Parse an attestation object (CBOR map with fmt / attStmt / authData)
     * and extract the credential public key from the attested credential
     * data inside authData.
     */
    static CreatedInfo parseAttestation(byte[] attestationObject) throws Exception {
        Object parsed = Cbor.parse(attestationObject);
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("attestation_not_map");
        }
        Map<?, ?> map = (Map<?, ?>) parsed;
        CreatedInfo info = new CreatedInfo();
        Object fmt = map.get("fmt");
        info.fmt = fmt instanceof String ? (String) fmt : String.valueOf(fmt);
        Object authDataValue = map.get("authData");
        if (!(authDataValue instanceof byte[])) {
            throw new IllegalArgumentException("attestation_no_auth_data");
        }
        info.authData = (byte[]) authDataValue;
        AuthDataInfo auth = parseAuthData(info.authData);
        info.flags = auth.flags;
        info.signCount = auth.signCount;
        info.rpIdHashOk = auth.rpIdHashOk;

        boolean hasAttestedData = (info.flags & 0x40) != 0;
        if (!hasAttestedData) {
            throw new IllegalArgumentException("auth_data_no_attested_credential");
        }
        // attested credential data: aaguid(16) + id length(2) + id + COSE key
        int offset = 37 + 16;
        if (info.authData.length < offset + 2) {
            throw new IllegalArgumentException("auth_data_short_attested");
        }
        int idLength = ((info.authData[offset] & 0xff) << 8)
                | (info.authData[offset + 1] & 0xff);
        offset += 2;
        if (idLength <= 0 || info.authData.length < offset + idLength) {
            throw new IllegalArgumentException("auth_data_bad_id_length_" + idLength);
        }
        info.credentialId = Arrays.copyOfRange(info.authData, offset, offset + idLength);
        offset += idLength;

        Cbor.Reader reader = new Cbor.Reader(info.authData, offset);
        Object coseValue = reader.read();
        if (!(coseValue instanceof Map)) {
            throw new IllegalArgumentException("cose_key_not_map");
        }
        Map<?, ?> cose = (Map<?, ?>) coseValue;
        info.alg = (int) longValue(cose, 3L, 0L);
        info.publicKey = publicKeyFromCose(cose, info.alg);
        if (info.alg == 0) {
            info.alg = info.publicKey instanceof RSAPublicKey ? ALG_RS256 : ALG_ES256;
        }
        return info;
    }

    private static long longValue(Map<?, ?> map, long key, long fallback) {
        Object value = map.get(key);
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }

    private static byte[] bytesValue(Map<?, ?> map, long key) {
        Object value = map.get(key);
        if (!(value instanceof byte[])) {
            throw new IllegalArgumentException("cose_missing_bytes_" + key);
        }
        return (byte[]) value;
    }

    private static PublicKey publicKeyFromCose(Map<?, ?> cose, int alg) throws Exception {
        long kty = longValue(cose, 1L, 0L);
        if (kty == 2 || alg == ALG_ES256) {
            // EC2 key: -1 curve, -2 x, -3 y. Only P-256 is requested.
            long curve = longValue(cose, -1L, 1L);
            if (curve != 1) {
                throw new IllegalArgumentException("cose_curve_unsupported_" + curve);
            }
            BigInteger x = new BigInteger(1, bytesValue(cose, -2L));
            BigInteger y = new BigInteger(1, bytesValue(cose, -3L));
            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
            return KeyFactory.getInstance("EC")
                    .generatePublic(new ECPublicKeySpec(new ECPoint(x, y), ecSpec));
        }
        if (kty == 3 || alg == ALG_RS256) {
            // RSA key: -1 modulus, -2 exponent.
            BigInteger modulus = new BigInteger(1, bytesValue(cose, -1L));
            BigInteger exponent = new BigInteger(1, bytesValue(cose, -2L));
            return KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(modulus, exponent));
        }
        throw new IllegalArgumentException("cose_kty_unsupported_" + kty + "_alg_" + alg);
    }

    /** Rebuild a public key saved earlier as X.509 SubjectPublicKeyInfo. */
    static PublicKey publicKeyFromSpki(byte[] spki, int alg) throws Exception {
        String algorithm = alg == ALG_RS256 ? "RSA" : "EC";
        try {
            return KeyFactory.getInstance(algorithm)
                    .generatePublic(new X509EncodedKeySpec(spki));
        } catch (Exception first) {
            String other = "RSA".equals(algorithm) ? "EC" : "RSA";
            return KeyFactory.getInstance(other)
                    .generatePublic(new X509EncodedKeySpec(spki));
        }
    }

    static int algOf(PublicKey key) {
        if (key instanceof RSAPublicKey) {
            return ALG_RS256;
        }
        if (key instanceof ECPublicKey) {
            return ALG_ES256;
        }
        return "RSA".equals(key.getAlgorithm()) ? ALG_RS256 : ALG_ES256;
    }

    /**
     * Check an assertion signature: signed bytes are
     * authenticatorData || sha256(clientDataJSON).
     */
    static boolean verifySignature(PublicKey publicKey, int alg, byte[] authData,
                                   byte[] clientDataJson, byte[] signature) throws Exception {
        String algorithm;
        if (alg == ALG_RS256 || publicKey instanceof RSAPublicKey) {
            algorithm = "SHA256withRSA";
        } else {
            algorithm = "SHA256withECDSA";
        }
        Signature verifier = Signature.getInstance(algorithm);
        verifier.initVerify(publicKey);
        verifier.update(authData);
        verifier.update(sha256(clientDataJson));
        return verifier.verify(signature);
    }
}
