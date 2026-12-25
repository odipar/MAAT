package org.maat;

/**
 * A file of version 5 (doc/SPEC.md 9): a table of columns, each a stream,
 * for a reader that refills one column a row.
 *
 * <pre>
 *   0   4  signature: 'M', 'A', 5, k
 *   4   4  O, the output of a column in bytes, a multiple of k
 *   8   4  R, the loop point in bytes, or $FFFFFFFF where the table ends
 *  12   2  N, the ring in bytes
 *  14   2  F, the refill in bytes
 *  16   2  C, the columns
 *  18   2  D, the most frames open at once
 *  20  4C  where the stream of each column begins
 *  ..  ..  the streams
 * </pre>
 *
 * @param unit   k, 1 or 2
 * @param size   the bytes of a column
 * @param loop   the byte of a column where the loop begins, or -1
 * @param ring   N in bytes
 * @param refill F in bytes
 * @param depth  D
 * @param starts where the stream of each column begins, from the first byte
 *               of the file
 * @param bytes  the file
 */
public record RowFile(int unit, int size, int loop, int ring, int refill, int depth,
                      int[] starts, byte[] bytes) {

    /** The version of a file of columns. */
    public static final int VERSION = 5;

    /** The longest ring, in bytes, and a page. */
    public static final int RING_MOST = 256;

    /** The longest ring of two in a page, and half a page. */
    public static final int PAIR_MOST = 128;

    /** The most columns of a file. */
    public static final int COLUMNS_MOST = 256;

    /** The largest D, the most frames open at once. */
    public static final int DEPTH_MOST = 255;

    /** The longest match, skip and match of a literal match, in units. */
    public static final int MATCH_MOST = 63;

    /** The longest match and skip of the long form, in units. */
    public static final int LONG_MOST = 16383;

    /** The bytes before the starts of the columns. */
    static final int HEADER = 20;

    /** The bytes of a go to and of the end token. */
    static final int GOTO = 6;

    /** Whether {@code unit} is a unit size of version 5, 1 or 2. */
    public static boolean isUnitSize(int unit) {
        return unit == 1 || unit == 2;
    }

    /** Whether {@code refill} is the bytes of a refill of version 5, 16 or 32. */
    public static boolean isRefill(int refill) {
        return refill == 16 || refill == 32;
    }

    /**
     * The bytes of a state of 68k/MAAT_rows.S, enough at any even address
     * (doc/decoders.md), with one ring a page at a stride of {@link #RING_MOST}
     * and two at {@link #PAIR_MOST}.
     *
     * @param columns the number of columns
     * @param depth   D
     * @param period  the rows of a refill
     * @param ring    N in bytes
     * @param stride  the bytes from one ring to the next
     */
    public static int stateBytes(int columns, int depth, int period, int ring, int stride) {
        int fields = 16;
        int block = 30;
        int frames = 8 * depth;
        int address = 4;
        int turns = address * (Math.max(period - columns, 1) + 1);
        int longer = Math.max(columns - period, 0); // the blocks with an address more
        if (stride == RING_MOST) {
            int largest = block + frames + (longer > 0 ? address : 0);
            int beside = largest > RING_MOST - ring
                    ? columns * (block + frames) + address * longer : largest;
            return fields + RING_MOST * (columns - 1) + ring
                    + Math.max(RING_MOST - 2, turns + beside + largest - 2);
        }
        int beside = turns; // the parts that are not behind a ring
        int largest = turns;
        for (int part = 0; part < 2; part++) {
            int parts = part == 0 ? columns - longer : longer;
            int size = part == 0 ? block : block + address;
            if (parts > 0 && ring + size > PAIR_MOST) {
                beside += parts * size;
                largest = Math.max(largest, size);
            }
            if (parts > 0 && ring + size + frames > PAIR_MOST) {
                beside += parts * frames;
                largest = Math.max(largest, frames);
            }
        }
        return fields + PAIR_MOST * columns + Math.max(RING_MOST - 2, beside + largest - 2);
    }

    /**
     * The lengths in units that the odd control bytes of version 5 select at
     * a unit size: a literal run of 1 to {@code literals}, a repeat of 1 to
     * {@code repeats}, or 0 without repeats, and an added match of
     * {@code addLeast} to {@code addMost}.
     */
    record Codes(int literals, int repeats, int addLeast, int addMost) {

        static Codes at(int unit) {
            return unit == 1 ? new Codes(16, 16, 2, 33) : new Codes(64, 0, 1, 64);
        }
    }

    /** The number of columns. */
    public int columns() {
        return starts.length;
    }

    /**
     * A file of the header, the starts and the streams. {@code starts} counts
     * from the first byte of {@code streams}.
     */
    static byte[] write(int unit, int size, int loop, int ring, int refill, int depth,
                        int[] starts, byte[] streams) {
        int head = HEADER + 4 * starts.length;
        byte[] out = new byte[head + streams.length];
        MaatFormat.putLong(out, 0, MaatFormat.signatureOf(unit, VERSION));
        MaatFormat.putLong(out, 4, size);
        MaatFormat.putLong(out, 8, loop);
        MaatFormat.putWord(out, 12, ring);
        MaatFormat.putWord(out, 14, refill);
        MaatFormat.putWord(out, 16, starts.length);
        MaatFormat.putWord(out, 18, depth);
        for (int j = 0; j < starts.length; j++) {
            MaatFormat.putLong(out, HEADER + 4 * j, head + starts[j]);
        }
        System.arraycopy(streams, 0, out, head, streams.length);
        return out;
    }

    /** Whether the bytes begin with the signature of version 5. */
    public static boolean isRows(byte[] bytes) {
        return bytes.length >= 4 && (MaatFormat.longAt(bytes, 0) & 0xFFFFFF00)
                == (MaatFormat.MAGIC | VERSION << 8);
    }

    /**
     * Reads a file of version 5, checking the header.
     *
     * @throws IllegalArgumentException with a printable reason where the
     *     bytes are not a file of version 5
     */
    public static RowFile read(byte[] bytes) {
        if (bytes.length < HEADER) {
            throw new IllegalArgumentException("too short to be a MAAT file");
        }
        int signature = MaatFormat.longAt(bytes, 0);
        if ((signature & 0xFFFF0000) != MaatFormat.MAGIC) {
            throw new IllegalArgumentException("not a MAAT file");
        }
        int version = signature >> 8 & 0xFF;
        if (version != VERSION) {
            throw new IllegalArgumentException("MAAT format version " + version + ", not "
                    + VERSION);
        }
        int unit = signature & 0xFF;
        if (!isUnitSize(unit)) {
            throw new IllegalArgumentException("unit size " + unit + " is not 1 or 2");
        }
        int size = MaatFormat.longAt(bytes, 4);
        if (size <= 0 || size % unit != 0) {
            throw new IllegalArgumentException("a column of " + Integer.toUnsignedString(size)
                    + " bytes is not a whole number of " + unit
                    + "-byte units from 1 unit up to 2147483647 bytes");
        }
        int loop = MaatFormat.longAt(bytes, 8);
        if (loop != MaatFormat.NO_REWIND && (loop < 0 || loop >= size || loop % unit != 0)) {
            throw new IllegalArgumentException("loop point " + loop
                    + " is not a unit of the output");
        }
        int ring = MaatFormat.wordAt(bytes, 12);
        int refill = MaatFormat.wordAt(bytes, 14);
        String problem = checkRing(ring, refill);
        if (!problem.isEmpty()) {
            throw new IllegalArgumentException(problem);
        }
        int columns = MaatFormat.wordAt(bytes, 16);
        if (columns < 1 || columns > COLUMNS_MOST) {
            throw new IllegalArgumentException(columns + " columns are not 1.." + COLUMNS_MOST);
        }
        int depth = MaatFormat.wordAt(bytes, 18);
        if (depth > DEPTH_MOST) {
            throw new IllegalArgumentException("a D of " + depth + " is not 0.." + DEPTH_MOST);
        }
        if (bytes.length < HEADER + 4 * columns) {
            throw new IllegalArgumentException("too short for the starts of " + columns
                    + " columns");
        }
        int[] starts = new int[columns];
        for (int j = 0; j < columns; j++) {
            starts[j] = MaatFormat.longAt(bytes, HEADER + 4 * j);
            if (starts[j] < HEADER + 4 * columns || starts[j] >= bytes.length
                    || starts[j] % unit != 0) {
                throw new IllegalArgumentException("column " + j + " begins at byte "
                        + starts[j]);
            }
        }
        return new RowFile(unit, size, loop, ring, refill, depth, starts, bytes.clone());
    }

    /** The reason a refill and a ring are an error, or an empty string. */
    static String checkRing(int ring, int refill) {
        if (!isRefill(refill)) {
            return "a refill of " + refill + " bytes is not 16 or 32";
        }
        if (ring < 2 * refill || ring > RING_MOST || ring % refill != 0) {
            return "a ring of " + ring + " bytes is not a multiple of " + refill + ", from "
                    + 2 * refill + " to " + RING_MOST;
        }
        return "";
    }
}
