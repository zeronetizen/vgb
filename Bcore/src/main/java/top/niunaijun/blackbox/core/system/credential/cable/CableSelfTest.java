package top.niunaijun.blackbox.core.system.credential.cable;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Pure local self-test for the cross-device QR codec and the
 * handshake skeleton. No network, no bluetooth, no real
 * service: both sides run in this process over a loopback
 * frame exchange.
 */
public final class CableSelfTest {
    private CableSelfTest() {
    }

    public static String run() {
        try {
            SecureRandom random = new SecureRandom();
            CableHandshake.ClientSide client =
                    new CableHandshake.ClientSide();
            String content = client.start(random);
            CableQr parsed = CableQr.parse(content);
            boolean roundTrip = Arrays.equals(parsed.publicKey,
                    client.qr.publicKey)
                    && Arrays.equals(parsed.secret, client.qr.secret)
                    && parsed.tunnelDomainCount
                    == client.qr.tunnelDomainCount
                    && content.equals(parsed.encode());

            CableHandshake.AuthenticatorSide authenticator =
                    new CableHandshake.AuthenticatorSide();
            byte[] hello = authenticator.hello(content);
            byte[] clientFrame = client.acceptHello(hello);
            String seenByAuthenticator = authenticator.open(clientFrame);
            byte[] reply = authenticator.seal("hello from authenticator");
            String seenByClient = client.open(reply);

            boolean ok = roundTrip
                    && "hello from client".equals(seenByAuthenticator)
                    && "hello from authenticator".equals(seenByClient);
            return "ok=" + ok
                    + " qrDigits=" + (content.length() - 6)
                    + " roundTrip=" + roundTrip
                    + " clientFrameLen=" + clientFrame.length
                    + " replyLen=" + reply.length
                    + " keyFingerprint="
                    + CableHandshake.fingerprint(parsed.publicKey);
        } catch (Throwable t) {
            return "ok=false error=" + t.getClass().getSimpleName()
                    + ":" + t.getMessage();
        }
    }

    public static void main(String[] args) {
        System.out.println(run());
    }
}
