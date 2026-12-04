package org.maat;

/**
 * The input as k-byte units, one an {@code int}, big-endian as the 68000
 * loads them. Input that is not a multiple of k is padded with zeros, and
 * the padding is part of the output of a decoder.
 */
public final class Units {

    private Units() {}

    /** The units, big-endian. */
    public static int[] split(byte[] data, int unit) {
        int count = (data.length + unit - 1) / unit;
        int[] units = new int[count];
        for (int index = 0; index < count; index++) {
            int value = 0;
            for (int at = index * unit; at < index * unit + unit; at++) {
                value = (value << 8) | (at < data.length ? data[at] & 0xFF : 0);
            }
            units[index] = value;
        }
        return units;
    }

    /** The bytes of {@code units}, most significant first. */
    public static byte[] join(int[] units, int from, int to, int unit) {
        byte[] out = new byte[(to - from) * unit];
        for (int index = from; index < to; index++) {
            int value = units[index];
            for (int at = unit - 1; at >= 0; at--) {
                out[(index - from) * unit + at] = (byte) value;
                value >>>= 8;
            }
        }
        return out;
    }

    /** The padded length in bytes: the output of a decoder. */
    public static int paddedLength(int length, int unit) {
        return (length + unit - 1) / unit * unit;
    }
}
