package org.maat;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.IntSummaryStatistics;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;

/** The packer of version 5 (doc/SPEC.md 9): the columns of a table, for 68k/MAAT_rows.S. */
public final class RowPacker {

    /** The weight of the defaults, in cycles a byte. */
    public static final int WEIGHT = 160;

    /** The calls of the defaults: at most this many open at once. */
    public static final int DEPTH = 6;

    /** The tokens a call is tried at, of the defaults. */
    public static final int TRIES = 64;

    /** The passes of the defaults. */
    public static final int PASSES = 4;

    /**
     * The passes without the added match behind those with it. The first of
     * them is planned with the calls of the last pass before, so two of them
     * end at files as short as those of all the passes.
     */
    private static final int PASSES_AGAIN = 2;

    /** The most of {@link Options#extra}. */
    public static final int EXTRA_MOST = 1000;

    /** The most cycles of a row in {@link Options#busy}. */
    public static final int BUSY_MOST = 1_000_000;

    /** The shortest ring the search for a ring length tries, in bytes. */
    private static final int RING_LEAST = 64;

    /** The plans of columns in memory at once, one a processor. */
    private static final int PLANS = Math.max(1, ForkJoinPool.getCommonPoolParallelism());

    private RowPacker() {}

    /**
     * How the columns of a table are packed.
     *
     * <p>The parse finds the least price: {@code weight} cycles a byte, plus
     * the cycles of the reader.
     *
     * <p>{@code pairs} is for a table whose reader has a state for it alone: a
     * ring of up to {@link RowFile#PAIR_MOST} bytes is one of two in a page,
     * which is the reader's build of MAAT_STRIDE = 128, and for a ring of 0
     * the bytes of the state are in the price of each length. The build of 256
     * of the same refill reads the file too.
     *
     * <p>{@code extra} and {@code busy} are for a short longest row, for a
     * caller that keeps the time of the longest one free in every frame. With
     * {@code busy} the packer selects the order of the columns in the file,
     * which {@link Result#order} has. At 0 and null the streams are those of
     * the least price.
     *
     * @param unit   k, 1 or 2
     * @param ring   N in bytes, a multiple of the refill from two of them to
     *               256, or 0 for the ring length of the least price: each
     *               is tried without calls
     * @param refill the bytes of a refill, 16 or 32: a reader refills one
     *               column a row, so 16 fits a table of up to 16 columns of
     *               bytes and 32 one of up to 32
     * @param loop   the byte of a column where the loop begins, or -1
     * @param weight cycles a byte
     * @param depth  the most calls open at once
     * @param tries  the tokens a call is tried at
     * @param passes the passes of the parse, each planned with the calls the
     *               pass before found
     * @param plain  whether the calls are left out
     * @param pairs  whether a short ring is one of two in a page
     * @param added  whether a file can have the added match. Without it the
     *               file is for the reader's build of MAAT_ADDED = 0, which
     *               is shorter
     * @param shorter the bytes of that difference, for a caller that has the
     *               reader and one table: a file with the added match is then
     *               packed again without it, at the same ring, and the file is
     *               the one of the least bytes with its reader and its state.
     *               At 0 the file can have the added match
     * @param extra  the most bytes that a shorter longest row may add to the
     *               streams, in thousandths of them
     * @param busy   the cycles of the caller in each row, beside the call of
     *               MAAT_rows_next, or null
     * @param width  the bytes of a column in a row, 1, 2 or 4
     */
    public record Options(int unit, int ring, int refill, int loop, int weight, int depth,
                          int tries, int passes, boolean plain, boolean pairs, boolean added,
                          int shorter, int extra, int @Nullable [] busy, int width) {

        /**
         * k = 1, a refill of 16 bytes and the ring length of the least price,
         * without a loop.
         */
        public static final Options DEFAULT =
                new Options(1, 0, 16, -1, WEIGHT, DEPTH, TRIES, PASSES, false, false, true, 0,
                        0, null, 1);

        /** These options at a unit size, a ring, a refill and a loop point. */
        public Options at(int unit, int ring, int refill, int loop) {
            return new Options(unit, ring, refill, loop, weight, depth, tries, passes, plain,
                    pairs, added, shorter, extra, busy, width);
        }

        public Options withDepth(int value) {
            return new Options(unit, ring, refill, loop, weight, value, tries, passes, plain,
                    pairs, added, shorter, extra, busy, width);
        }

        /** These options without calls, where {@code value} is true. */
        public Options withPlain(boolean value) {
            return new Options(unit, ring, refill, loop, weight, depth, tries, passes, value,
                    pairs, added, shorter, extra, busy, width);
        }

        /** These options with two rings a page, where {@code value} is true. */
        public Options withPairs(boolean value) {
            return new Options(unit, ring, refill, loop, weight, depth, tries, passes, plain,
                    value, added, shorter, extra, busy, width);
        }

        /** These options with the added match, where {@code value} is true. */
        public Options withAdded(boolean value) {
            return new Options(unit, ring, refill, loop, weight, depth, tries, passes, plain,
                    pairs, value, shorter, extra, busy, width);
        }

        /** These options for a reader so many bytes shorter without the added match. */
        public Options withShorter(int value) {
            return new Options(unit, ring, refill, loop, weight, depth, tries, passes, plain,
                    pairs, added, value, extra, busy, width);
        }

        /** These options for the passes without the added match behind those with it. */
        private Options again() {
            return new Options(unit, ring, refill, loop, weight, depth, tries, PASSES_AGAIN, plain,
                    pairs, false, 0, extra, busy, width);
        }

        /**
         * These options for a short longest row: at most so many thousandths
         * more bytes, with the cycles of the caller in each row, or null.
         */
        public Options withExtra(int value, int @Nullable [] cycles) {
            return new Options(unit, ring, refill, loop, weight, depth, tries, passes, plain,
                    pairs, added, shorter, value, cycles, width);
        }

        /** These options with rows of so many bytes of each column. */
        public Options withWidth(int value) {
            return new Options(unit, ring, refill, loop, weight, depth, tries, passes, plain,
                    pairs, added, shorter, extra, busy, value);
        }

        /** Whether the packer looks for a shorter longest row. */
        boolean shortens() {
            return busy != null || extra > 0;
        }

        /** The bytes from one ring to the next in the reader of a file, at a ring of so many bytes. */
        int stride(int ring) {
            return pairs && ring <= RowFile.PAIR_MOST ? RowFile.PAIR_MOST : RowFile.RING_MOST;
        }

        /** The reason the options are an error for columns of {@code size} bytes, or an empty string. */
        private String check(int size) {
            if (!RowFile.isUnitSize(unit)) {
                return "unit size " + unit + " is not 1 or 2";
            }
            String problem = RowFile.checkRing(ring == 0 ? RowFile.RING_MOST : ring, refill);
            if (!problem.isEmpty()) {
                return problem;
            }
            if (loop < -1 || loop >= Units.paddedLength(size, unit)
                    || (loop >= 0 && loop % unit != 0)) {
                return "the loop point " + loop + " is not a unit of a column of " + size
                        + " bytes";
            }
            if (width != 1 && width != 2 && width != 4) {
                return "a row of " + width + " bytes a column is not 1, 2 or 4";
            }
            if (size % width != 0) {
                return "a column of " + size + " bytes is not rows of " + width + " bytes";
            }
            if (loop >= 0 && loop % width != 0) {
                return "the loop point " + loop + " is not a row of " + width + " bytes";
            }
            if (extra < 0 || extra > EXTRA_MOST) {
                return extra + " thousandths more bytes are not 0.." + EXTRA_MOST;
            }
            if (shorter < 0) {
                return "a reader that is " + shorter + " bytes shorter";
            }
            if (busy != null && busy.length != size / width) {
                return "the cycles of " + busy.length + " rows are not those of a column of "
                        + size + " bytes";
            }
            if (busy != null) {
                IntSummaryStatistics rows = Arrays.stream(busy).summaryStatistics();
                if (rows.getMin() < 0 || rows.getMax() > BUSY_MOST) {
                    return "a row of " + rows.getMin() + " to " + rows.getMax()
                            + " cycles is not in 0.." + BUSY_MOST;
                }
            }
            if (weight < 0 || depth < 1 || depth > RowFile.DEPTH_MOST || tries < 1 || passes < 1) {
                return "a weight of " + weight + ", a depth of " + depth + ", " + tries
                        + " tries and " + passes + " passes";
            }
            return "";
        }
    }

    /**
     * A packed file and its figures.
     *
     * @param file   the file
     * @param unit   k
     * @param ring   N in bytes
     * @param refill the bytes of a refill
     * @param size   the bytes of a column
     * @param stream the bytes of the streams
     * @param tokens the tokens
     * @param calls  the calls among them
     * @param depth  D
     * @param cycles the cycles of the turns of the columns, from the first
     *               refill to the last one a table without a loop has
     * @param stride the MAAT_STRIDE of the reader these are the cycles of
     * @param longest the cycles of the longest row: a call of MAAT_rows_next,
     *               and {@link Options#busy}. A loop is played for it until
     *               its refills begin at the same units again, and at least
     *               three times more
     * @param order  the column of the table at each place in the file
     */
    public record Result(byte[] file, int unit, int ring, int refill, int size, int stream,
                         int tokens, int calls, int depth, long cycles, int stride, int longest,
                         int[] order) {}

    /**
     * Packs the columns of a table, all of one length, reads the file back,
     * and returns it. A column is padded with zeros to a whole number of
     * units.
     *
     * @throws IllegalArgumentException with a printable reason where the
     *     columns or the options are an error
     */
    public static Result pack(byte[][] columns, Options o) {
        if (columns.length < 1 || columns.length > RowFile.COLUMNS_MOST) {
            throw new IllegalArgumentException(columns.length + " columns are not 1.."
                    + RowFile.COLUMNS_MOST);
        }
        int size = columns[0].length;
        for (int j = 0; j < columns.length; j++) {
            if (columns[j].length != size) {
                throw new IllegalArgumentException("column " + j + " has " + columns[j].length
                        + " bytes, and column 0 has " + size);
            }
        }
        if (size == 0) {
            throw new IllegalArgumentException("an empty input");
        }
        String problem = o.check(size);
        if (!problem.isEmpty()) {
            throw new IllegalArgumentException(problem);
        }
        int[][] units = new int[columns.length][];
        for (int j = 0; j < units.length; j++) {
            units[j] = Units.split(columns[j], o.unit());
        }
        int loop = o.loop() < 0 ? -1 : o.loop() / o.unit();
        int ring = o.ring() == 0 ? bestRing(units, o, loop) : o.ring();
        RowLongest.Try packed = pack(units, o, ring, loop, size);
        RowParser p = packed.parser;
        int[] order = packed.order();
        int padded = Units.paddedLength(size, o.unit());
        byte[] file = RowFile.write(o.unit(), padded, o.loop(), ring, o.refill(), p.frames(),
                Arrays.stream(order).map(p::start).toArray(), p.stream.toByteArray());
        check(file, Arrays.stream(order).mapToObj(j -> columns[j]).toArray(byte[][]::new));
        return new Result(file, o.unit(), ring, o.refill(), padded, p.stream.size(), p.count(),
                p.callCount(), p.frames(), packed.cycles, o.stride(ring), packed.longest, order);
    }

    /** The ring length of the least price, the shortest of equal ones. */
    private static int bestRing(int[][] units, Options o, int loop) {
        long[] prices = IntStream.rangeClosed(0, (RowFile.RING_MOST - RING_LEAST) / o.refill())
                .parallel().mapToLong(i -> {
                    int ring = RING_LEAST + i * o.refill();
                    RowParser parser = new RowParser(o, ring);
                    long price = 0;
                    for (int j = 0; j < units.length; j++) {
                        price += parser.at(j).planned(parser.column(units[j], loop), null);
                    }
                    return o.pairs() ? withState(price, units.length, o, ring) : price;
                }).toArray();
        int best = 0;
        for (int i = 0; i < prices.length; i++) {
            if (prices[i] < prices[best]) {
                best = i;
            }
        }
        return RING_LEAST + best * o.refill();
    }

    /**
     * The price of a table with its state, from the one without calls. Calls
     * lower the price of the file and not that of the state, so a byte of the
     * state counts twice, and once where the packer does not write calls. The
     * state is that of four calls open at once: the passes behind define D, 2
     * to 4 for most tables.
     */
    private static long withState(long price, int columns, Options o, int ring) {
        int depth = o.plain() ? 0 : Math.min(o.depth(), 4);
        long weight = o.plain() ? o.weight() : 2L * o.weight();
        return price + weight
                * RowFile.stateBytes(columns, depth, o.refill(), ring, o.stride(ring));
    }

    /**
     * Plans a column while others are planned and written. A join runs a plan
     * that has not begun.
     */
    private static ForkJoinTask<RowParser> plan(Options o, int ring, @Nullable RowParser before,
                                                RowParser.Column column, int j) {
        return ForkJoinTask.adapt(() -> RowParser.planner(o, ring, before, column, j)).fork();
    }

    /**
     * Writes the columns behind one another, so that a call reaches the
     * tokens of the columns before it, in passes: each pass after the first
     * is planned with the calls of the pass before, and the cheapest is kept.
     * The end token follows the streams of a table without a loop. Behind the
     * passes comes the search for a shorter longest row, and behind that the
     * passes without the added match, where the options are for the shorter
     * reader.
     */
    private static RowLongest.Try pack(int[][] units, Options o, int ring, int loop, int size) {
        RowParser matcher = new RowParser(o, ring);
        RowParser.Column[] columns = Arrays.stream(units).parallel()
                .map(column -> matcher.column(column, loop)).toArray(RowParser.Column[]::new);
        Passes first = passes(columns, o, ring, loop, size, null);
        if (o.shorter() == 0 || !o.added() || first.packed.parser.addedCount() == 0) {
            return first.packed;
        }
        RowLongest.Try other = passes(columns, o.again(), ring, loop, size,
                o.plain() ? null : first.last).packed;
        return bytes(first.packed, o, ring) + o.shorter() < bytes(other, o, ring)
                ? first.packed : other;
    }

    /** The bytes of the streams and of the state of a reader. */
    private static int bytes(RowLongest.Try packed, Options o, int ring) {
        RowParser p = packed.parser;
        return p.stream.size() + RowFile.stateBytes(packed.turns.length, p.frames(), o.refill(),
                ring, o.stride(ring));
    }

    /** The table of some passes, and the last of them. */
    private record Passes(RowLongest.Try packed, RowParser last) {}

    /** The passes of the options. The first is planned with the calls of {@code before}. */
    private static Passes passes(RowParser.Column[] columns, Options o, int ring, int loop,
                                 int size, @Nullable RowParser before) {
        int passes = o.plain() ? 1 : o.passes();
        RowParser[] last = new RowParser[columns.length]; // the plans of the last pass
        RowParser kept = null;
        for (int pass = 0; pass < passes; pass++) {
            RowParser parser = new RowParser(o, ring);
            Deque<ForkJoinTask<RowParser>> plans = new ArrayDeque<>();
            for (int j = 0; j < columns.length; j++) {
                int most = Math.min(columns.length, j + PLANS);
                for (int next = j + plans.size(); next < most; next++) {
                    plans.add(plan(o, ring, before, columns[next], next));
                }
                RowParser planner = plans.remove().join();
                parser.at(j).written(columns[j], planner);
                if (o.shortens() && pass == passes - 1) {
                    last[j] = planner;
                }
            }
            if (loop < 0) {
                parser.goTo(0);
            }
            before = parser;
            if (kept == null || parser.price < kept.price) {
                kept = parser;
            }
        }
        if (kept == null || before == null) {
            throw new IllegalStateException("a pack without a pass");
        }
        RowLongest rows = new RowLongest(o, ring, columns, size);
        RowLongest.Try packed = rows.rows(kept);
        return new Passes(o.shortens() ? rows.shorten(packed, before, last) : packed, before);
    }

    /**
     * Reads a file back: three passes of a loop against the columns, and of a
     * table without one the bytes a reader writes a refill ahead of the last
     * row.
     */
    private static void check(byte[] bytes, byte[][] columns) {
        RowFile file = RowFile.read(bytes);
        int size = file.size();
        for (int j = 0; j < columns.length; j++) {
            byte[] want = Arrays.copyOf(columns[j], size);
            int read = (size + file.refill() - 1) / file.refill() * file.refill() + file.refill();
            if (file.loop() >= 0) {
                int body = size - file.loop();
                want = Arrays.copyOf(want, size + 2 * body);
                System.arraycopy(want, file.loop(), want, size, body);
                System.arraycopy(want, file.loop(), want, size + body, body);
                read = want.length;
            }
            byte[] got = new RowDecoder(file, j).next(read);
            if (!Arrays.equals(got, 0, want.length, want, 0, want.length)) {
                throw new IllegalStateException("column " + j
                        + " does not read back as the input");
            }
        }
    }
}
