package org.maat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The packer: the input as units, parsed in one or two sections, written as
 * a MAAT file and read back before it is returned.
 *
 * <p>A stream that does not loop is one section and the end code. A loop
 * whose units fit the reach is one section and a loop token, which matches
 * the loop forever. A longer loop is two sections, the units before the
 * loop point and the loop, and the end code: the loop is parsed apart from
 * the units before it, so every match in it begins at or after the loop
 * point, and a caller replays it by saving the registers of the decoder at
 * the rewind point and restoring them at O. The program over the loop is
 * planned first, and its values at the loop point are the values at the end
 * of the section before it, so the two are one program.
 */
public final class MaatPacker {

    private MaatPacker() {}

    /** The calls of the defaults: at most this many open at once. */
    public static final int DEPTH = 6;

    /** The latest tokens a call is tried at, where D is above 1. */
    public static final int TRIES = 64;

    /** The latest tokens a call is tried at, where D is 1. */
    public static final int FLAT_TRIES = 16;

    /**
     * The most entries of the table for a parse under a cap, which has one
     * for each unit and number of tokens. Its figures are 12 bytes an entry.
     */
    static final int TABLE_MOST = 1 << 27;

    /**
     * The weight of {@link Options#jump}: the sum of the changes of bytes and
     * cycles a tune is the least from a weight of 128 to 256.
     */
    public static final int JUMP_WEIGHT = 128;

    /** The passes of {@link Options#jump}: four passes write the bytes of nine. */
    public static final int JUMP_PASSES = 4;

    /**
     * The most units a call of 68k/MAAT_fast.S writes at unit size
     * {@code unit}: the moves of its ladders, MAAT_RUNG.
     */
    public static int jumpBudgetMost(int unit) {
        return unit == 1 ? 32 : 16;
    }

    /**
     * How a stream is packed: the unit size, the reach in units, the
     * period and the cap (both 0 for none), the loop point in units or -1,
     * whether copies and calls are written, and {@code depth}, the most
     * calls open at once. D of the file is the most frames open at once,
     * {@code depth} at most.
     *
     * <p>{@code near} is the furthest offset of the one-byte form in units,
     * {@link MaatFormat#NEAR_MOST} where it is 0. {@code longest} is the
     * longest match or copy in units, {@link MaatFormat#MATCH_MOST} where it
     * is 0, and {@code longestRun} the longest literal run in units, that of
     * the unit size where it is 0. A {@code weight} above 0 parses for the
     * cycles of 68k/MAAT_fast.S as well as the bytes, at {@code weight}
     * cycles a byte, for refills of {@code refill} units through a ring of
     * {@code ring} units: a match whose source is behind the ring's first
     * byte, and where the ring is not a multiple of the refill, a cut at the
     * ring's end. A {@code ring} of 0 leaves both out. A weight of 0 parses
     * for bytes alone.
     *
     * <p>A {@code version} of 4 writes a file of version 4: the jump form of
     * doc/SPEC.md 3.9, with the repeat and the literal match. It caps
     * {@code near} at 254 bytes, {@code longest} at 63 units and
     * {@code longestRun} at 127, or 16 at k = 1, and a {@code longestRun}
     * of 0 is that cap. A version of 0 writes version 1 or 3, as D sets.
     *
     * <p>{@code passes} above 1 parses up to that many times. Each pass after
     * the first plans with the calls the pass before found at each unit, and
     * the packer keeps the pass whose tokens cost the least. A parse under
     * the cap, or without calls, is one pass, and so is a {@code passes} of
     * 0 or 1.
     */
    public record Options(int unit, int reach, int period, int cap, int loop,
                          boolean calls, boolean copies, int depth, int near, int longest,
                          int longestRun, int weight, int refill, int ring, int version,
                          int passes) {

        /** The options of version 1 or 3, parsed for bytes alone in one pass. */
        public Options(int unit, int reach, int period, int cap, int loop,
                       boolean calls, boolean copies, int depth) {
            this(unit, reach, period, cap, loop, calls, copies, depth, 0, 0, 0, 0, 0, 0, 0, 0);
        }

        /** Options of D = 1. */
        public Options(int unit, int reach, int period, int cap, int loop,
                       boolean calls, boolean copies) {
            this(unit, reach, period, cap, loop, calls, copies, 1);
        }

        /** The defaults at unit size {@code unit}: the widest reach, no cap, no loop, D = 6. */
        public static Options of(int unit) {
            return new Options(unit, MaatFormat.reachMost(unit), 0, 0, -1, true, true, DEPTH);
        }

        /**
         * The options of version 4 for 68k/MAAT_fast.S at unit size
         * {@code unit}, through a ring of {@code ring} bytes, refilled
         * {@code refill} units at a time: a reach of the ring, the parse
         * weighed at {@link #JUMP_WEIGHT} cycles a byte in
         * {@link #JUMP_PASSES} passes, D = 6, without a cap or a loop.
         *
         * @throws IllegalArgumentException where the ring is not a multiple
         *     of the unit size up to 256 bytes, or the refill is not 1 to
         *     {@link #jumpBudgetMost}
         */
        public static Options jump(int unit, int ring, int refill) {
            String problem = MaatFormat.checkUnit(unit);
            if (!problem.isEmpty()) {
                throw new IllegalArgumentException(problem);
            }
            if (ring < unit || ring > 256 || ring % unit != 0) {
                throw new IllegalArgumentException("a ring of " + ring
                        + " bytes is not a multiple of " + unit + " up to 256");
            }
            int budget = jumpBudgetMost(unit);
            if (refill < 1 || refill > budget) {
                throw new IllegalArgumentException("a refill of " + refill + " units is not 1.."
                        + budget);
            }
            return of(unit).withReach(ring / unit).withVersion(MaatFormat.JUMP_VERSION)
                    .withPasses(JUMP_PASSES).withWeight(JUMP_WEIGHT, refill, ring / unit);
        }

        public Options withReach(int value) {
            return new Options(unit, value, period, cap, loop, calls, copies, depth, near,
                    longest, longestRun, weight, refill, ring, version, passes);
        }

        public Options withCap(int periodUnits, int most) {
            return new Options(unit, reach, periodUnits, most, loop, calls, copies, depth, near,
                    longest, longestRun, weight, refill, ring, version, passes);
        }

        public Options withLoop(int value) {
            return new Options(unit, reach, period, cap, value, calls, copies, depth, near,
                    longest, longestRun, weight, refill, ring, version, passes);
        }

        public Options withDepth(int value) {
            return new Options(unit, reach, period, cap, loop, calls, copies, value, near,
                    longest, longestRun, weight, refill, ring, version, passes);
        }

        public Options plain() {
            return new Options(unit, reach, period, cap, loop, false, false, depth, near,
                    longest, longestRun, weight, refill, ring, version, passes);
        }

        /** The furthest offset of the one-byte form, the longest match or copy, and the longest run. */
        public Options withLimits(int nearUnits, int longestUnits, int longestRunUnits) {
            return new Options(unit, reach, period, cap, loop, calls, copies, depth, nearUnits,
                    longestUnits, longestRunUnits, weight, refill, ring, version, passes);
        }

        /** The weight of a byte in cycles, for refills of {@code refillUnits} through {@code ringUnits}. */
        public Options withWeight(int value, int refillUnits, int ringUnits) {
            return new Options(unit, reach, period, cap, loop, calls, copies, depth, near,
                    longest, longestRun, value, refillUnits, ringUnits, version, passes);
        }

        /** The version written: 4, or 0 for 1 or 3. */
        public Options withVersion(int value) {
            return new Options(unit, reach, period, cap, loop, calls, copies, depth, near,
                    longest, longestRun, weight, refill, ring, value, passes);
        }

        public Options withPasses(int value) {
            return new Options(unit, reach, period, cap, loop, calls, copies, depth, near,
                    longest, longestRun, weight, refill, ring, version, value);
        }
    }

    /**
     * A packed file and its figures: the tokens written (the tail among
     * them), the copies and calls among them, D of the file, the units of a
     * loop token or 0, the rewind point in units or -1, and the most tokens
     * one refill of a period reads on the first pass, or 0 without a cap.
     */
    public record Result(byte[] file, int unit, int size, int stream, int tokens,
                         int copies, int calls, int depth, int loopUnits, int rewind,
                         int mostReads) {}

    /**
     * Packs {@code data}.
     *
     * @throws IllegalArgumentException where an option is out of range, or
     *     no parse keeps the cap
     */
    public static Result pack(byte[] data, Options options) {
        int unit = options.unit();
        String problem = MaatFormat.checkUnit(unit);
        if (!problem.isEmpty()) {
            throw new IllegalArgumentException(problem);
        }
        if (data.length == 0) {
            throw new IllegalArgumentException("an empty input");
        }
        if (options.reach() < 1 || options.reach() > MaatFormat.reachMost(unit)) {
            throw new IllegalArgumentException("a reach of " + options.reach() + " is not 1.."
                    + MaatFormat.reachMost(unit) + " units");
        }
        if ((options.period() == 0) != (options.cap() == 0)
                || options.period() < 0 || options.period() > 65535
                || options.cap() < 0 || options.cap() > 65535) {
            throw new IllegalArgumentException("a period of " + options.period()
                    + " units with a cap of " + options.cap());
        }
        if (options.depth() < 1 || options.depth() > MaatFormat.DEPTH_MOST) {
            throw new IllegalArgumentException("a D of " + options.depth() + " is not 1.."
                    + MaatFormat.DEPTH_MOST);
        }
        if (options.near() < 0 || options.near() > MaatFormat.NEAR_MOST) {
            throw new IllegalArgumentException("a one-byte reach of " + options.near()
                    + " is not 0.." + MaatFormat.NEAR_MOST);
        }
        int runMost = MaatFormat.runMost(unit);
        if (options.version() == MaatFormat.JUMP_VERSION) {
            runMost = Math.max(runMost, MaatFormat.JUMP_RUN_MOST);
        }
        if (options.longest() < 0 || options.longest() > MaatFormat.MATCH_MOST
                || options.longestRun() < 0 || options.longestRun() > runMost) {
            throw new IllegalArgumentException("a longest match of " + options.longest()
                    + " and run of " + options.longestRun() + " units");
        }
        if (options.weight() < 0 || options.refill() < 0 || options.ring() < 0
                || (options.weight() > 0 && options.refill() == 0)) {
            throw new IllegalArgumentException("a weight of " + options.weight()
                    + " for refills of " + options.refill() + " units through " + options.ring());
        }
        if (options.version() != 0 && options.version() != MaatFormat.JUMP_VERSION) {
            throw new IllegalArgumentException("a version of " + options.version());
        }
        if (options.passes() < 0) {
            throw new IllegalArgumentException(options.passes() + " passes");
        }
        int[] units = Units.split(data, unit);
        int n = units.length;
        if (options.loop() >= n) {
            throw new IllegalArgumentException("the loop point " + options.loop()
                    + " is not a unit of the input, which is " + n + " units");
        }
        if (options.cap() > 0) {
            // The program without the cap is the fewest bytes of any parse,
            // so where its stream keeps the cap it is the fewest under it
            // (R2.5), and the program under the cap, whose work grows with
            // the cap, is left out.
            Result free = parse(data, units, options, false);
            if (free.mostReads() <= options.cap()) {
                return free;
            }
            long entries = (options.cap() + 1L) * (n + 1L);
            if (entries > TABLE_MOST) {
                throw new IllegalArgumentException("a cap of " + options.cap() + " tokens over "
                        + n + " units is a table of " + entries + " entries, more than "
                        + TABLE_MOST);
            }
        }
        return parse(data, units, options, true);
    }

    /**
     * Parses and writes {@code units}, by the program under the cap where
     * {@code capped} is set and by the program without it otherwise; the
     * file records the period and the cap of {@code options} either way.
     */
    private static Result parse(byte[] data, int[] units, Options options, boolean capped) {
        int passes = Math.max(options.passes(), 1);
        if ((capped && options.cap() > 0) || !options.calls()) {
            passes = 1;
        }
        @Nullable Result kept = null;
        Map<Integer, List<MaatParser.Edge>> edges = Map.of();
        long least = 0;
        for (int pass = 0; pass < passes; pass++) {
            Once once = parseOnce(data, units, options, capped, edges, pass + 1 < passes);
            if (once.result() == null) {
                if (pass == 0) {
                    // Where the stream would go on more than BACK_MOST bytes
                    // past the span of a call that is the last token of a
                    // span, it is packed again without calls inside calls.
                    return parse(data, units, options.withDepth(1), capped);
                }
                edges = once.found();
                continue;
            }
            if (kept == null || once.total() < least) {
                kept = once.result();
                least = once.total();
            }
            edges = once.found();
        }
        // the first pass returns above or keeps its result
        return Objects.requireNonNull(kept);
    }

    /**
     * One pass of {@link #parse}: its result, or null where the stream goes
     * on more than {@link MaatFormat#BACK_MOST} bytes past the span of a
     * call that is the last token of a span; the price of its tokens; and
     * the calls it found at each unit.
     */
    private record Once(@Nullable Result result, long total,
                        Map<Integer, List<MaatParser.Edge>> found) {}

    /**
     * One pass of {@link #parse}, planned with {@code edges}, the calls the
     * pass before found at each unit, which keeps the calls it finds where
     * {@code record} is set.
     */
    private static Once parseOnce(byte[] data, int[] units, Options options, boolean capped,
                                  Map<Integer, List<MaatParser.Edge>> edges, boolean record) {
        int unit = options.unit();
        int n = units.length;
        int period = capped ? options.period() : 0;
        int cap = capped ? options.cap() : 0;
        boolean jump = options.version() == MaatFormat.JUMP_VERSION;
        int near = options.near() == 0 ? MaatFormat.NEAR_MOST : options.near();
        int longest = options.longest() == 0 ? MaatFormat.MATCH_MOST : options.longest();
        int longestRun = options.longestRun();
        if (longestRun == 0) {
            longestRun = jump ? MaatFormat.JUMP_RUN_MOST : MaatFormat.runMost(unit);
        }
        if (jump) {
            near = Math.min(near, MaatFormat.jumpNearMost(unit));
            longest = Math.min(longest, MaatFormat.JUMP_MOST);
            longestRun = Math.min(longestRun, MaatFormat.jumpAt(unit).runMost());
        }
        int from = -1;
        int loopLength = 0;
        if (options.loop() >= 0 && n - options.loop() > options.reach()) {
            from = options.loop();
            loopLength = n - options.loop();
        }
        MaatParser.Options how = new MaatParser.Options(unit, options.reach(),
                period, cap, options.calls(), options.copies(), options.depth(),
                options.depth() > 1 ? TRIES : FLAT_TRIES, near, longest, longestRun,
                options.weight(), options.refill(), options.ring(), from, loopLength, jump);
        MaatParser parser = new MaatParser(units, how);
        parser.plans(edges, record);
        int levels = cap > 0 ? cap + 1 : 1;
        int loop = options.loop();
        int loopUnits = 0;
        int rewind = -1;
        if (loop < 0) {
            parser.write(parser.plan(0, n, new long[levels]), 0);
            parser.tail(Token.end());
        } else if (n - loop <= options.reach()) {
            // the last token, which loops, begins where the pass ends, and
            // is a token of that period
            long[] terminal = new long[levels];
            if (cap > 0) {
                terminal[cap] = MaatParser.INF;
            }
            loopUnits = n - loop;
            parser.write(parser.plan(0, n, terminal), 0);
            parser.tail(Token.loop(loopUnits));
        } else {
            rewind = loop;
            MaatParser.Plan tail = parser.plan(loop, n, new long[levels]);
            int begun = 0;
            if (loop > 0) {
                long[] terminal = new long[levels];
                for (int t = 0; t < levels; t++) {
                    terminal[t] = tail.value(t);
                }
                // from version 2 on no call is open at the rewind point
                begun = parser.write(parser.plan(0, loop, terminal), 0,
                        options.depth() > 1 || jump);
            }
            parser.write(tail, begun);
            parser.tail(Token.end());
        }
        byte[] stream = parser.stream().toArray();
        // A stream whose spans contain calls is of version 3, and D is the most
        // frames open at once.
        boolean nests = parser.deepest() > 1;
        int depth = 1;
        if (nests) {
            int[] folds = MaatDecoder.folds(stream, unit, jump);
            if (folds[1] > MaatFormat.BACK_MOST) {
                return new Once(null, 0, parser.found());
            }
            depth = Math.max(1, folds[0]);
        }
        int version = jump ? MaatFormat.JUMP_VERSION
                : nests ? MaatFormat.VERSION : MaatFormat.FLAT_VERSION;
        MaatFormat.File file = new MaatFormat.File(unit, n * unit,
                rewind < 0 ? MaatFormat.NO_REWIND : rewind * unit, options.reach(),
                options.period(), options.cap(), depth, version, stream);
        byte[] bytes = MaatFormat.write(file);
        int mostReads = check(file, Arrays.copyOf(data, n * unit), loopUnits, rewind);
        if (capped && mostReads > options.cap()) {
            throw new IllegalStateException("a refill read " + mostReads
                    + " tokens under a cap of " + options.cap());
        }
        return new Once(new Result(bytes, unit, n * unit, stream.length, parser.tokens().size(),
                parser.copies(), parser.calls(), depth, loopUnits, rewind, mostReads),
                parser.total(), parser.found());
    }

    /**
     * Reads a file back: three passes against the input, and the first pass
     * a period at a time. Returns the most tokens a refill read, or 0
     * without a cap.
     */
    private static int check(MaatFormat.File file, byte[] padded, int loopUnits, int rewind) {
        int unit = file.unit();
        boolean loops = loopUnits > 0 || rewind >= 0;
        byte[] played = MaatDecoder.decode(file, loops ? 3 : 1);
        int loopBytes = loopUnits > 0 ? loopUnits * unit
                : rewind >= 0 ? padded.length - rewind * unit : 0;
        byte[] expected = Arrays.copyOf(padded, padded.length + 2 * loopBytes);
        for (int at = padded.length; at < expected.length; at += loopBytes) {
            System.arraycopy(padded, padded.length - loopBytes, expected, at, loopBytes);
        }
        if (!Arrays.equals(played, expected)) {
            throw new IllegalStateException("the stream does not read back as the input");
        }
        if (file.cap() == 0) {
            return 0;
        }
        MaatDecoder decoder = new MaatDecoder(file.stream(), unit, file.reach() * unit,
                file.depth(), file.version());
        int most = 0;
        for (int at = 0; at < file.size() / unit; at += file.period()) {
            // the refill in which a pass ends reads the loop token too
            decoder.refill(loopUnits > 0 ? file.period()
                    : Math.min(file.period(), file.size() / unit - at));
            most = Math.max(most, decoder.reads());
        }
        return most;
    }
}
