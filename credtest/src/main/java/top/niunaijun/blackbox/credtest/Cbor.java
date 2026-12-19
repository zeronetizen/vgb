package top.niunaijun.blackbox.credtest;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small CBOR reader for the shapes that show up in credential responses:
 * maps, arrays, text, byte strings, integers, booleans, null and floats.
 * Values come back as Map / List / String / byte[] / Long / Boolean /
 * Double / null. Definite and indefinite lengths are both handled.
 */
final class Cbor {
    private Cbor() {}

    static Object parse(byte[] data) {
        Reader reader = new Reader(data, 0);
        Object value = reader.read();
        return value;
    }

    static final class Reader {
        private final byte[] data;
        private int pos;

        Reader(byte[] data, int offset) {
            this.data = data;
            this.pos = offset;
        }

        int position() {
            return pos;
        }

        Object read() {
            int first = readByte();
            int major = first >>> 5;
            int minor = first & 0x1f;
            switch (major) {
                case 0:
                    return readArgument(minor);
                case 1:
                    return -1L - readArgument(minor);
                case 2:
                    return readBytes(minor);
                case 3:
                    return new String(readBytes(minor), StandardCharsets.UTF_8);
                case 4:
                    return readArray(minor);
                case 5:
                    return readMap(minor);
                case 6:
                    readArgument(minor); // tag number, value follows
                    return read();
                case 7:
                    return readSimple(minor);
                default:
                    throw new IllegalArgumentException("cbor_bad_major_" + major);
            }
        }

        private int readByte() {
            if (pos >= data.length) {
                throw new IllegalArgumentException("cbor_eof");
            }
            return data[pos++] & 0xff;
        }

        private long readArgument(int minor) {
            if (minor < 24) {
                return minor;
            }
            int count;
            switch (minor) {
                case 24: count = 1; break;
                case 25: count = 2; break;
                case 26: count = 4; break;
                case 27: count = 8; break;
                default:
                    throw new IllegalArgumentException("cbor_bad_minor_" + minor);
            }
            long value = 0;
            for (int i = 0; i < count; i++) {
                value = (value << 8) | readByte();
            }
            return value;
        }

        private int readLength(int minor) {
            long length = readArgument(minor);
            if (length < 0 || length > data.length - pos + 1024) {
                throw new IllegalArgumentException("cbor_bad_length_" + length);
            }
            return (int) length;
        }

        private byte[] readBytes(int minor) {
            if (minor == 31) {
                // Indefinite length: chunks of definite byte/text strings.
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                while (true) {
                    if (pos >= data.length) {
                        throw new IllegalArgumentException("cbor_eof_indefinite");
                    }
                    if ((data[pos] & 0xff) == 0xff) {
                        pos++;
                        break;
                    }
                    Object chunk = read();
                    if (chunk instanceof byte[]) {
                        byte[] bytes = (byte[]) chunk;
                        out.write(bytes, 0, bytes.length);
                    } else if (chunk instanceof String) {
                        byte[] bytes = ((String) chunk).getBytes(StandardCharsets.UTF_8);
                        out.write(bytes, 0, bytes.length);
                    } else {
                        throw new IllegalArgumentException("cbor_bad_chunk");
                    }
                }
                return out.toByteArray();
            }
            int length = readLength(minor);
            if (length > data.length - pos) {
                throw new IllegalArgumentException("cbor_eof_bytes");
            }
            byte[] out = new byte[length];
            System.arraycopy(data, pos, out, 0, length);
            pos += length;
            return out;
        }

        private List<Object> readArray(int minor) {
            List<Object> list = new ArrayList<>();
            if (minor == 31) {
                while (true) {
                    if (pos >= data.length) {
                        throw new IllegalArgumentException("cbor_eof_indefinite");
                    }
                    if ((data[pos] & 0xff) == 0xff) {
                        pos++;
                        break;
                    }
                    list.add(read());
                }
                return list;
            }
            int length = readLength(minor);
            for (int i = 0; i < length; i++) {
                list.add(read());
            }
            return list;
        }

        private Map<Object, Object> readMap(int minor) {
            Map<Object, Object> map = new LinkedHashMap<>();
            if (minor == 31) {
                while (true) {
                    if (pos >= data.length) {
                        throw new IllegalArgumentException("cbor_eof_indefinite");
                    }
                    if ((data[pos] & 0xff) == 0xff) {
                        pos++;
                        break;
                    }
                    Object key = read();
                    map.put(key, read());
                }
                return map;
            }
            int length = readLength(minor);
            for (int i = 0; i < length; i++) {
                Object key = read();
                map.put(key, read());
            }
            return map;
        }

        private Object readSimple(int minor) {
            switch (minor) {
                case 20:
                    return Boolean.FALSE;
                case 21:
                    return Boolean.TRUE;
                case 22:
                case 23:
                    return null;
                case 24:
                    return (long) readByte();
                case 25:
                    return (double) decodeHalfFloat((int) readArgument(25));
                case 26:
                    return (double) Float.intBitsToFloat((int) readArgument(26));
                case 27:
                    return Double.longBitsToDouble(readArgument(27));
                default:
                    if (minor < 20) {
                        return (long) minor;
                    }
                    throw new IllegalArgumentException("cbor_bad_simple_" + minor);
            }
        }

        private static float decodeHalfFloat(int half) {
            int sign = (half >>> 15) & 0x1;
            int exponent = (half >>> 10) & 0x1f;
            int fraction = half & 0x3ff;
            double value;
            if (exponent == 0) {
                value = fraction / 1024.0 * Math.pow(2, -14);
            } else if (exponent == 31) {
                value = fraction == 0 ? Double.POSITIVE_INFINITY : Double.NaN;
            } else {
                value = (1.0 + fraction / 1024.0) * Math.pow(2, exponent - 15);
            }
            return (float) (sign == 1 ? -value : value);
        }
    }
}
