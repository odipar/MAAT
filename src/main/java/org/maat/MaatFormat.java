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
 *  18   2  D, the most frames open at once; zero at version 1
 *  20  ..  the stream
 * </pre>
 */
public final class MaatFormat {

    /** {@code 'MA'}, the top half of every signature. */
    public static final int MAGIC = 0x4D410000;

    /**
     * The format version, the third byte of the signature, of a file whose
     * spans contain calls: a call that is the last token of a span goes on
     * in the frame of the call around it, and D counts the frames.
     */
    public static final int VERSION = 3;

    /** A file whose spans contain calls, each call in a frame: read, not written. */
    public static final int NEST_VERSION = 2;

    /** The version of a file whose spans do not contain a call. */
    public static final int FLAT_VERSION = 1;

    /**
     * Version 3 in the jump form of doc/SPEC.md 3.9, with a repeat and a
     * literal match.
     */
    public static final int JUMP_VERSION = 4;

    public static final int OFFSET_SIGNATURE = 0;
    public static final int OFFSET_SIZE = 4;
    public static final int OFFSET_REWIND = 8;
    public static final int OFFSET_REACH = 12;
    public static final int OFFSET_PERIOD = 14;
    public static final int OFFSET_CAP = 16;
    public static final int OFFSET_DEPTH = 18;
    public static final int HEADER_SIZE = 20;

    /** The rewind field of a stream that ends or loops by itself. */
    public static final int NO_REWIND = -1;

    /** The longest match or copy of one token, in units. */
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

    /** The largest D, the most frames open at once. */
    public static final int DEPTH_MOST = 255;

    /**
     * The longest match, copy or repeat of the jump form of version 4, and
     * the match of a literal match, in units.
     */
    public static final int JUMP_MOST = 63;

    /** The longest literal run of one token of version 4 at k = 2 or 4, in units. */
    public static final int JUMP_RUN_MOST = 127;

    /** The repeats of one control byte of version 4 at k = 1: 2j - 1 for j units. */
    public static final int JUMP_REPEATS = 48;

    /** The furthest offset of the one-byte form of version 4 at unit size {@code unit}: 254 bytes. */
    public static int jumpNearMost(int unit) {
        return 254 / unit;
    }

    /**
     * The codes of version 4 at a unit size beside those of every unit size.
     * Where {@code repeats} is above 0, an odd control byte 2j - 1, j from 1
     * to 64, is a repeat of j units for j up to {@code repeats} and a literal
     * run of j - {@code repeats} units above it, and a longer literal run is
     * several. Where it is 0, a control byte of 1 heads a literal run, and an
     * offset byte of 1 is a repeat.
     */
    public record JumpCodes(int repeats) {

        /**
         * The control byte of a literal run of {@code n} units, or of a
         * repeat, as a token of one byte, and 0 where the token does not fit
         * in one byte.
         */
        public int odd(int n, boolean repeat) {
            if (repeats == 0 || n < 1) {
                return 0;
            }
            if (repeat) {
                return n <= repeats ? 2 * n - 1 : 0;
            }
            return n <= 64 - repeats ? 2 * (repeats + n) - 1 : 0;
        }

        /** The longest literal run of one token. */
        public int runMost() {
            return repeats > 0 ? 64 - repeats : JUMP_RUN_MOST;
        }
    }

    /**
     * The codes of version 4 at unit size {@code unit}. A token of one byte
     * at k = 2 or 4 leaves the next on an odd byte, so the odd control bytes
     * are codes at k = 1 alone; and at k = 1 the add of an offset byte of 1
     * sets the carry where the low byte of the write position is $FF. At k =
     * 1 the 64 odd control bytes are 48 repeats and 16 literal runs.
     */
    public static JumpCodes jumpAt(int unit) {
        return new JumpCodes(unit == 1 ? JUMP_REPEATS : 0);
    }

    private MaatFormat() {}

    /** Magic, version and k in one long: one {@code cmp.l} checks all three. */
    public static int signature(int unit, int depth) {
        return signatureOf(unit, version(depth));
    }

    /** Magic, {@code version} and k in one long. */
    public static int signatureOf(int unit, int version) {
        return MAGIC | (version << 8) | unit;
    }

    /**
     * The version of a file of D = {@code depth} made without a version:
     * version 3 above a D of 1, and version 1 at 1.
     */
    public static int version(int depth) {
        return depth > 1 ? VERSION : FLAT_VERSION;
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
     * and the cap, D, the format version, and the stream.
     */
    public record File(int unit, int size, int rewind, int reach, int period, int cap,
                       int depth, int version, byte[] stream) {

        /** A file of D = 1. */
        public File(int unit, int size, int rewind, int reach, int period, int cap,
                    byte[] stream) {
            this(unit, size, rewind, reach, period, cap, 1, stream);
        }

        /** A file of D = {@code depth}, of the version {@link MaatFormat#version(int)}. */
        public File(int unit, int size, int rewind, int reach, int period, int cap,
                    int depth, byte[] stream) {
            this(unit, size, rewind, reach, period, cap, depth, MaatFormat.version(depth), stream);
        }
    }

    /** The header and the stream, as a file. */
    public static byte[] write(File file) {
        byte[] out = new byte[HEADER_SIZE + file.stream().length];
        putLong(out, OFFSET_SIGNATURE, signatureOf(file.unit(), file.version()));
        putLong(out, OFFSET_SIZE, file.size());
        putLong(out, OFFSET_REWIND, file.rewind());
        putWord(out, OFFSET_REACH, file.reach());
        putWord(out, OFFSET_PERIOD, file.period());
        putWord(out, OFFSET_CAP, file.cap());
        putWord(out, OFFSET_DEPTH, file.version() != FLAT_VERSION ? file.depth() : 0);
        System.arraycopy(file.stream(), 0, out, HEADER_SIZE, file.stream().length);
        return out;
    }

    /**
     * Reads a file, checking the header.
     *
     * @throws IllegalArgumentException with a printable reason where the
     *     bytes are not a MAAT file of version 1, 2, 3 or 4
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
        if (version != FLAT_VERSION && version != NEST_VERSION && version != VERSION
                && version != JUMP_VERSION) {
            throw new IllegalArgumentException("MAAT format version " + version + ", not "
                    + FLAT_VERSION + ", " + NEST_VERSION + ", " + VERSION + " or " + JUMP_VERSION);
        }
        int unit = signature & 0xFF;
        String problem = checkUnit(unit);
        if (!problem.isEmpty()) {
            throw new IllegalArgumentException(problem);
        }
        int size = longAt(bytes, OFFSET_SIZE);
        if (size <= 0 || size % unit != 0) {
            throw new IllegalArgumentException("an output of " + Integer.toUnsignedString(size)
                    + " bytes is not a whole number of " + unit
                    + "-byte units from 1 unit up to 2147483647 bytes");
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
        int depth = wordAt(bytes, OFFSET_DEPTH);
        if (version == FLAT_VERSION && depth != 0) {
            throw new IllegalArgumentException(
                    "bytes 18 and 19 of a header of version 1 are not zero");
        }
        if (version != FLAT_VERSION && (depth < 1 || depth > DEPTH_MOST)) {
            throw new IllegalArgumentException("a D of " + depth + " is not 1.." + DEPTH_MOST);
        }
        return new File(unit, size, rewind, reach, period, cap, Math.max(depth, 1), version,
                Arrays.copyOfRange(bytes, HEADER_SIZE, bytes.length));
    }

    static int longAt(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) << 24 | (bytes[at + 1] & 0xFF) << 16
                | (bytes[at + 2] & 0xFF) << 8 | (bytes[at + 3] & 0xFF);
    }

    static int wordAt(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) << 8 | (bytes[at + 1] & 0xFF);
    }

    static void putWord(byte[] out, int at, int value) {
        out[at] = (byte) (value >>> 8);
        out[at + 1] = (byte) value;
    }

    static void putLong(byte[] out, int at, int value) {
        putWord(out, at, value >>> 16);
        putWord(out, at + 2, value);
    }
}
