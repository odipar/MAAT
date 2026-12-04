package org.maat;

import java.util.Arrays;

/**
 * The MAAT file: a header of twenty bytes and one stream of tokens, each a
 * whole number of bytes. doc/SPEC.md defines both; this class writes and
 * reads the header and checks the fields a decoder reads.
 *
 * <pre>
 *   0   4  signature: 'M', 'A', format version, k
 *   4   4  O, the output in bytes, a multiple of k
 *   8   4  the rewind point in bytes, or $FFFFFFFF where there is none
 *  12   2  M, the reach in units
 *  14   2  P, the period in units the cap is kept on, 0 where there is none
 *  16   2  the cap: the most tokens that begin in one period, 0 for none
 *  18   2  zero
 *  20  ..  the stream
 * </pre>
 */
public final class MaatFormat {

    /** {@code 'MA'}, the top half of every signature. */
    public static final int MAGIC = 0x4D410000;

    /** The format version, the third byte of the signature. */
    public static final int VERSION = 1;

    public static final int OFFSET_SIGNATURE = 0;
    public static final int OFFSET_SIZE = 4;
    public static final int OFFSET_REWIND = 8;
    public static final int OFFSET_REACH = 12;
    public static final int OFFSET_PERIOD = 14;
    public static final int OFFSET_CAP = 16;
    public static final int HEADER_SIZE = 20;

    /** The rewind field of a stream that ends or loops by itself. */
    public static final int NO_REWIND = -1;

    /** The longest match, copy or call of one token, in units. */
    public static final int MATCH_MOST = 127;

    /** The longest literal run of one token at k = 1, and of a repeat. */
    public static final int RUN_MOST = 64;

    /** The longest literal run of one token at k = 2 or 4, in units. */
    public static final int WIDE_RUN_MOST = 255;

    /** The furthest offset of the one-byte form, in units. */
    public static final int NEAR_MOST = 255;

    /** The furthest offset a match reaches, in bytes. */
    public static final int FAR_MOST = 32768;

    /** The furthest a copy or a span begins before its token ends, in bytes. */
    public static final int BACK_MOST = 32767;

    /** The most stream bytes one call replays. */
    public static final int SPAN_MOST = 255;

    private MaatFormat() {}

    /** Magic, version and k in one long: one {@code cmp.l} checks all three. */
    public static int signature(int unit) {
        return MAGIC | (VERSION << 8) | unit;
    }

    public static boolean isUnitSize(int unit) {
        return unit == 1 || unit == 2 || unit == 4;
    }

    /** The reason {@code unit} is an error, or an empty string. */
    public static String checkUnit(int unit) {
        return isUnitSize(unit) ? "" : "unit size " + unit + " is not 1, 2 or 4";
    }

    /** The longest literal run of one token at unit size {@code unit}. */
    public static int runMost(int unit) {
        return unit == 1 ? RUN_MOST : WIDE_RUN_MOST;
    }

    /** The bytes of a literal run before its literals. */
    public static int runHead(int unit) {
        return unit == 1 ? 1 : 2;
    }

    /** The widest reach at unit size {@code unit}, in units. */
    public static int reachMost(int unit) {
        return FAR_MOST / unit;
    }

    /**
     * A file read back: the unit size, the output size in bytes, the rewind
     * point in bytes or {@link #NO_REWIND}, the reach in units, the period
     * and the cap, and the stream.
     */
    public record File(int unit, int size, int rewind, int reach, int period, int cap,
                       byte[] stream) {}

    /** The header and the stream, as a file. */
    public static byte[] write(File file) {
        byte[] out = new byte[HEADER_SIZE + file.stream().length];
        putLong(out, OFFSET_SIGNATURE, signature(file.unit()));
        putLong(out, OFFSET_SIZE, file.size());
        putLong(out, OFFSET_REWIND, file.rewind());
        putWord(out, OFFSET_REACH, file.reach());
        putWord(out, OFFSET_PERIOD, file.period());
        putWord(out, OFFSET_CAP, file.cap());
        System.arraycopy(file.stream(), 0, out, HEADER_SIZE, file.stream().length);
        return out;
    }

    /**
     * Reads a file, checking the header.
     *
     * @throws IllegalArgumentException with a printable reason where the
     *     bytes are not a MAAT file of this version
     */
    public static File read(byte[] bytes) {
        if (bytes.length < HEADER_SIZE) {
            throw new IllegalArgumentException("too short to be a MAAT file");
        }
        int signature = longAt(bytes, OFFSET_SIGNATURE);
        if ((signature & 0xFFFF0000) != MAGIC) {
            throw new IllegalArgumentException("not a MAAT file");
        }
        int version = (signature >> 8) & 0xFF;
        if (version != VERSION) {
            throw new IllegalArgumentException(
                    "MAAT format version " + version + ", not " + VERSION);
        }
        int unit = signature & 0xFF;
        String problem = checkUnit(unit);
        if (!problem.isEmpty()) {
            throw new IllegalArgumentException(problem);
        }
        int size = longAt(bytes, OFFSET_SIZE);
        if (size <= 0 || size % unit != 0) {
            throw new IllegalArgumentException("output size " + size
                    + " is not a whole number of " + unit + "-byte units");
        }
        int rewind = longAt(bytes, OFFSET_REWIND);
        if (rewind != NO_REWIND && (rewind < 0 || rewind >= size || rewind % unit != 0)) {
            throw new IllegalArgumentException(
                    "rewind point " + rewind + " is not a unit of the output");
        }
        int reach = wordAt(bytes, OFFSET_REACH);
        if (reach < 1 || reach > reachMost(unit)) {
            throw new IllegalArgumentException(
                    "reach " + reach + " is not 1.." + reachMost(unit) + " units");
        }
        int period = wordAt(bytes, OFFSET_PERIOD);
        int cap = wordAt(bytes, OFFSET_CAP);
        if ((period == 0) != (cap == 0)) {
            throw new IllegalArgumentException(
                    "a period of " + period + " with a cap of " + cap);
        }
        if (wordAt(bytes, 18) != 0) {
            throw new IllegalArgumentException("bytes 18 and 19 of the header are not zero");
        }
        return new File(unit, size, rewind, reach, period, cap,
                Arrays.copyOfRange(bytes, HEADER_SIZE, bytes.length));
    }

    static int longAt(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) << 24 | (bytes[at + 1] & 0xFF) << 16
                | (bytes[at + 2] & 0xFF) << 8 | (bytes[at + 3] & 0xFF);
    }

    static int wordAt(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) << 8 | (bytes[at + 1] & 0xFF);
    }

    private static void putWord(byte[] out, int at, int value) {
        out[at] = (byte) (value >>> 8);
        out[at + 1] = (byte) value;
    }

    private static void putLong(byte[] out, int at, int value) {
        putWord(out, at, value >>> 16);
        putWord(out, at + 2, value);
    }
}
