package top.niunaijun.blackbox.core.system.credential.cable;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cross-device QR content codec (hybrid transport shape).
 * Contents are "FIDO:/" followed by digit-encoded CBOR:
 * seven-byte little-endian chunks as 17-digit numbers, the
 * trailing partial chunk with the minimum digit count for its
 * length. The CBOR map carries key 0 = 33-byte compressed
 * P-256 public key, key 1 = 16-byte QR secret, key 2 = number
 * of assigned tunnel server domains known, key 3 = optional
 * epoch seconds, key 4 = optional state-assisted flag.
 * Pure Java so the codec self-tests on any runtime.
 */
public final class CableQr {
    public byte[] publicKey;
    public byte[] secret;
    public int tunnelDomainCount;
    public long epochSeconds = -1;
    public Boolean stateAssisted;

    private static final int[] PARTIAL_DIGITS =
            {0, 3, 5, 8, 10, 13, 15};

    public String encode() {
        Map<Integer, Object> map = new LinkedHashMap<>();
        map.put(0, publicKey);
        map.put(1, secret);
        map.put(2, (long) tunnelDomainCount);
        if (epochSeconds >= 0) map.put(3, epochSeconds);
        if (stateAssisted != null) map.put(4, stateAssisted);
        return "FIDO:/" + digitEncode(encodeCborMap(map));
    }

    public static CableQr parse(String content) {
        if (content == null || !content.startsWith("FIDO:/")) {
            throw new IllegalArgumentException("not a FIDO QR content");
        }
        byte[] cbor = digitDecode(content.substring(6));
        Map<Integer, Object> map = decodeCborMap(cbor);
        CableQr qr = new CableQr();
        qr.publicKey = (byte[]) map.get(0);
        qr.secret = (byte[]) map.get(1);
        Object count = map.get(2);
        qr.tunnelDomainCount = count == null ? 0
                : ((Number) count).intValue();
        Object time = map.get(3);
        if (time != null) qr.epochSeconds = ((Number) time).longValue();
        Object state = map.get(4);
        if (state instanceof Boolean) qr.stateAssisted = (Boolean) state;
        if (qr.publicKey == null || qr.publicKey.length != 33) {
            throw new IllegalArgumentException("public key field shape");
        }
        if (qr.secret == null || qr.secret.length != 16) {
            throw new IllegalArgumentException("secret field shape");
        }
        return qr;
    }

    static String digitEncode(byte[] data) {
        StringBuilder out = new StringBuilder();
        int offset = 0;
        while (data.length - offset >= 7) {
            out.append(pad(chunkValue(data, offset, 7), 17));
            offset += 7;
        }
        int remaining = data.length - offset;
        if (remaining > 0) {
            out.append(pad(chunkValue(data, offset, remaining),
                    PARTIAL_DIGITS[remaining]));
        }
        return out.toString();
    }

    static byte[] digitDecode(String digits) {
        for (int i = 0; i < digits.length(); i++) {
            if (!Character.isDigit(digits.charAt(i))) {
                throw new IllegalArgumentException("non-digit in QR data");
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int offset = 0;
        while (digits.length() - offset > 17) {
            writeChunk(out, digits.substring(offset, offset + 17), 7);
            offset += 17;
        }
        int remainingDigits = digits.length() - offset;
        if (remainingDigits == 17) {
            writeChunk(out, digits.substring(offset), 7);
        } else if (remainingDigits > 0) {
            int bytes = -1;
            for (int i = 1; i < PARTIAL_DIGITS.length; i++) {
                if (PARTIAL_DIGITS[i] == remainingDigits) bytes = i;
            }
            if (bytes < 0) {
                throw new IllegalArgumentException(
                        "trailing digit count " + remainingDigits);
            }
            writeChunk(out, digits.substring(offset), bytes);
        }
        return out.toByteArray();
    }

    private static BigInteger chunkValue(byte[] data, int offset,
                                         int length) {
        byte[] littleEndian = new byte[length];
        System.arraycopy(data, offset, littleEndian, 0, length);
        // BigInteger wants big-endian; reverse the chunk.
        byte[] bigEndian = new byte[length + 1];
        for (int i = 0; i < length; i++) {
            bigEndian[i + 1] = littleEndian[length - 1 - i];
        }
        return new BigInteger(bigEndian);
    }

    private static String pad(BigInteger value, int digits) {
        String s = value.toString();
        StringBuilder out = new StringBuilder();
        for (int i = s.length(); i < digits; i++) out.append('0');
        return out.append(s).toString();
    }

    private static void writeChunk(ByteArrayOutputStream out,
                                   String digits, int bytes) {
        BigInteger value = new BigInteger(digits);
        byte[] bigEndian = value.toByteArray();
        // Emit little-endian, zero padded to the chunk length.
        for (int i = 0; i < bytes; i++) {
            int index = bigEndian.length - 1 - i;
            out.write(index >= 0 ? bigEndian[index] : 0);
        }
        if (value.bitLength() > bytes * 8) {
            throw new IllegalArgumentException("chunk value overflow");
        }
    }

    // Minimal CBOR for the QR map shape: int keys, byte strings,
    // unsigned ints and booleans only.

    static byte[] encodeCborMap(Map<Integer, Object> map) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeHead(out, 5, map.size());
        for (Map.Entry<Integer, Object> e : map.entrySet()) {
            writeHead(out, 0, e.getKey());
            Object value = e.getValue();
            if (value instanceof byte[]) {
                byte[] bytes = (byte[]) value;
                writeHead(out, 2, bytes.length);
                out.write(bytes, 0, bytes.length);
            } else if (value instanceof Boolean) {
                out.write((Boolean) value ? 0xf5 : 0xf4);
            } else if (value instanceof Number) {
                writeHead(out, 0, ((Number) value).longValue());
            } else {
                throw new IllegalArgumentException("unsupported value");
            }
        }
        return out.toByteArray();
    }

    private static void writeHead(ByteArrayOutputStream out, int major,
                                  long value) {
        int mt = major << 5;
        if (value < 24) {
            out.write(mt | (int) value);
        } else if (value < 256) {
            out.write(mt | 24);
            out.write((int) value);
        } else if (value < 65536) {
            out.write(mt | 25);
            out.write((int) (value >> 8));
            out.write((int) value);
        } else {
            out.write(mt | 26);
            for (int shift = 24; shift >= 0; shift -= 8) {
                out.write((int) (value >> shift));
            }
        }
    }

    static Map<Integer, Object> decodeCborMap(byte[] data) {
        int[] pos = {0};
        long head = readHead(data, pos);
        if ((head >> 56) != 5) {
            throw new IllegalArgumentException("top level is not a map");
        }
        long entries = head & 0x00ffffffffffffffL;
        Map<Integer, Object> map = new LinkedHashMap<>();
        for (long i = 0; i < entries; i++) {
            int key = ((Number) readValue(data, pos, true)).intValue();
            map.put(key, readValue(data, pos, false));
        }
        return map;
    }

    private static Object readValue(byte[] data, int[] pos,
                                    boolean keyOnly) {
        long head = readHead(data, pos);
        int major = (int) (head >> 56);
        long value = head & 0x00ffffffffffffffL;
        switch (major) {
            case 0:
                return value;
            case 2: {
                byte[] bytes = new byte[(int) value];
                System.arraycopy(data, pos[0], bytes, 0, bytes.length);
                pos[0] += bytes.length;
                return bytes;
            }
            case 7:
                if (value == 20) return Boolean.FALSE;
                if (value == 21) return Boolean.TRUE;
                throw new IllegalArgumentException("simple value " + value);
            default:
                throw new IllegalArgumentException("major type " + major);
        }
    }

    /** Returns major type in the top byte, argument below it. */
    private static long readHead(byte[] data, int[] pos) {
        int first = data[pos[0]++] & 0xff;
        int major = first >> 5;
        int info = first & 0x1f;
        long value;
        if (info < 24) {
            value = info;
        } else if (info == 24) {
            value = data[pos[0]++] & 0xff;
        } else if (info == 25) {
            value = ((data[pos[0]++] & 0xff) << 8)
                    | (data[pos[0]++] & 0xff);
        } else if (info == 26) {
            value = 0;
            for (int i = 0; i < 4; i++) {
                value = (value << 8) | (data[pos[0]++] & 0xff);
            }
        } else if (info == 27) {
            value = 0;
            for (int i = 0; i < 8; i++) {
                value = (value << 8) | (data[pos[0]++] & 0xff);
            }
        } else {
            throw new IllegalArgumentException("additional info " + info);
        }
        return ((long) major << 56) | value;
    }
}
