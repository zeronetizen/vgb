package top.niunaijun.blackbox.core.system.credential.cable;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Local handshake skeleton for the cross-device channel.
 * Shape follows the hybrid transport outline: the QR carries
 * the client identity public key and a QR secret; the other
 * side answers with an ephemeral public key; both derive a
 * session key from ECDH plus the QR secret and exchange
 * encrypted frames. This skeleton runs over an in-process
 * loopback only and is not wire compatible with the tunnel
 * service protocol yet; the tunnel connection, proximity
 * advertisement and CTAP message layer are separate steps.
 */
public final class CableHandshake {
    private CableHandshake() {
    }

    public static final class ClientSide {
        public final CableQr qr = new CableQr();
        private PrivateKey identityPrivate;
        private byte[] sessionKey;
        private long sendCounter;

        public String start(SecureRandom random) throws Exception {
            KeyPair pair = generateKeyPair();
            identityPrivate = pair.getPrivate();
            qr.publicKey = compress((ECPublicKey) pair.getPublic());
            qr.secret = new byte[16];
            random.nextBytes(qr.secret);
            qr.tunnelDomainCount = 2;
            qr.epochSeconds = System.currentTimeMillis() / 1000;
            return qr.encode();
        }

        public byte[] acceptHello(byte[] ephemeralPublicKey)
                throws Exception {
            sessionKey = deriveSessionKey(identityPrivate,
                    decompress(ephemeralPublicKey), qr.secret);
            return seal("hello from client".getBytes(
                    StandardCharsets.UTF_8));
        }

        public String open(byte[] frame) throws Exception {
            return new String(openFrame(sessionKey, frame),
                    StandardCharsets.UTF_8);
        }

        private byte[] seal(byte[] plain) throws Exception {
            return sealFrame(sessionKey, sendCounter++, plain);
        }
    }

    public static final class AuthenticatorSide {
        private byte[] sessionKey;
        private long sendCounter;

        public byte[] hello(String qrContent) throws Exception {
            CableQr qr = CableQr.parse(qrContent);
            KeyPair ephemeral = generateKeyPair();
            sessionKey = deriveSessionKey(ephemeral.getPrivate(),
                    decompress(qr.publicKey), qr.secret);
            return compress((ECPublicKey) ephemeral.getPublic());
        }

        public String open(byte[] frame) throws Exception {
            return new String(openFrame(sessionKey, frame),
                    StandardCharsets.UTF_8);
        }

        public byte[] seal(String text) throws Exception {
            return sealFrame(sessionKey, sendCounter++,
                    text.getBytes(StandardCharsets.UTF_8));
        }
    }

    static byte[] deriveSessionKey(PrivateKey own, PublicKey peer,
                                   byte[] qrSecret) throws Exception {
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(own);
        agreement.doPhase(peer, true);
        byte[] shared = agreement.generateSecret();
        byte[] ikm = new byte[shared.length + qrSecret.length];
        System.arraycopy(shared, 0, ikm, 0, shared.length);
        System.arraycopy(qrSecret, 0, ikm, shared.length,
                qrSecret.length);
        return hkdf(ikm, "cable session skeleton"
                .getBytes(StandardCharsets.UTF_8), 32);
    }

    static byte[] hkdf(byte[] ikm, byte[] info, int length)
            throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        ByteArrayOutput out = new ByteArrayOutput();
        byte[] previous = new byte[0];
        int counter = 1;
        while (out.size() < length) {
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(previous);
            mac.update(info);
            mac.update((byte) counter++);
            previous = mac.doFinal();
            out.write(previous);
        }
        return Arrays.copyOf(out.toByteArray(), length);
    }

    private static final class ByteArrayOutput
            extends java.io.ByteArrayOutputStream {
        public void write(byte[] bytes) {
            write(bytes, 0, bytes.length);
        }
    }

    static byte[] sealFrame(byte[] key, long counter, byte[] plain)
            throws Exception {
        byte[] nonce = nonce(counter);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, nonce));
        byte[] sealed = cipher.doFinal(plain);
        byte[] frame = new byte[nonce.length + sealed.length];
        System.arraycopy(nonce, 0, frame, 0, nonce.length);
        System.arraycopy(sealed, 0, frame, nonce.length, sealed.length);
        return frame;
    }

    static byte[] openFrame(byte[] key, byte[] frame) throws Exception {
        byte[] nonce = Arrays.copyOf(frame, 12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, nonce));
        return cipher.doFinal(frame, 12, frame.length - 12);
    }

    private static byte[] nonce(long counter) {
        byte[] nonce = new byte[12];
        for (int i = 0; i < 8; i++) {
            nonce[11 - i] = (byte) (counter >> (8 * i));
        }
        return nonce;
    }

    static KeyPair generateKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    static byte[] compress(ECPublicKey key) {
        ECPoint point = key.getW();
        byte[] x = toFixed(point.getAffineX(), 32);
        byte[] out = new byte[33];
        out[0] = (byte) (point.getAffineY().testBit(0) ? 0x03 : 0x02);
        System.arraycopy(x, 0, out, 1, 32);
        return out;
    }

    static PublicKey decompress(byte[] compressed) throws Exception {
        if (compressed.length != 33
                || (compressed[0] != 0x02 && compressed[0] != 0x03)) {
            throw new IllegalArgumentException("compressed key shape");
        }
        ECParameterSpec params = ecParams();
        BigInteger p = ((java.security.spec.ECFieldFp)
                params.getCurve().getField()).getP();
        BigInteger x = new BigInteger(1,
                Arrays.copyOfRange(compressed, 1, 33));
        BigInteger alpha = x.modPow(BigInteger.valueOf(3), p)
                .add(params.getCurve().getA().multiply(x))
                .add(params.getCurve().getB()).mod(p);
        BigInteger y = alpha.modPow(
                p.add(BigInteger.ONE).divide(BigInteger.valueOf(4)), p);
        boolean yOdd = y.testBit(0);
        if (yOdd != (compressed[0] == 0x03)) {
            y = p.subtract(y);
        }
        ECPublicKeySpec spec = new ECPublicKeySpec(
                new ECPoint(x, y), params);
        return KeyFactory.getInstance("EC").generatePublic(spec);
    }

    private static ECParameterSpec ecParams() throws Exception {
        java.security.AlgorithmParameters parameters =
                java.security.AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        return parameters.getParameterSpec(ECParameterSpec.class);
    }

    private static byte[] toFixed(BigInteger value, int length) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[length];
        int copy = Math.min(raw.length, length);
        System.arraycopy(raw, raw.length - copy, out,
                length - copy, copy);
        return out;
    }

    static String fingerprint(byte[] bytes) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            out.append(String.format("%02x", hash[i]));
        }
        return out.toString();
    }
}
