package org.maat;

import java.util.Arrays;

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
     * How a stream is packed: the unit size, the reach in units, the
     * period and the cap (both 0 for none), the loop point in units or -1,
     * whether copies and calls are written, and {@code depth}, the most
     * calls open at once. D of the file is the most frames open at once,
     * {@code depth} at most.
     */
    public record Options(int unit, int reach, int period, int cap, int loop,
                          boolean calls, boolean copies, int depth) {

        /** Options of D = 1. */
        public Options(int unit, int reach, int period, int cap, int loop,
                       boolean calls, boolean copies) {
            this(unit, reach, period, cap, loop, calls, copies, 1);
        }

        /** The defaults at unit size {@code unit}: the widest reach, no cap, no loop, D = 6. */
        public static Options of(int unit) {
            return new Options(unit, MaatFormat.reachMost(unit), 0, 0, -1, true, true, DEPTH);
        }

        public Options withReach(int value) {
            return new Options(unit, value, period, cap, loop, calls, copies, depth);
        }

        public Options withCap(int periodUnits, int most) {
            return new Options(unit, reach, periodUnits, most, loop, calls, copies, depth);
        }

        public Options withLoop(int value) {
            return new Options(unit, reach, period, cap, value, calls, copies, depth);
        }

        public Options withDepth(int value) {
            return new Options(unit, reach, period, cap, loop, calls, copies, value);
        }

        public Options plain() {
            return new Options(unit, reach, period, cap, loop, false, false, depth);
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
        }
        return parse(data, units, options, true);
    }

    /**
     * Parses and writes {@code units}, by the program under the cap where
     * {@code capped} is set and by the program without it otherwise; the
     * file records the period and the cap of {@code options} either way.
     */
    private static Result parse(byte[] data, int[] units, Options options, boolean capped) {
        int unit = options.unit();
        int n = units.length;
        int period = capped ? options.period() : 0;
        int cap = capped ? options.cap() : 0;
        MaatParser.Options how = new MaatParser.Options(unit, options.reach(),
                period, cap, options.calls(), options.copies(), options.depth(),
                options.depth() > 1 ? TRIES : FLAT_TRIES);
        MaatParser parser = new MaatParser(units, how);
        int levels = cap > 0 ? cap + 1 : 1;
        int loop = options.loop();
        int loopUnits = 0;
        int rewind = -1;
        if (loop < 0) {
            parser.write(parser.plan(0, n, new int[levels]), 0);
            parser.tail(Token.end());
        } else if (n - loop <= options.reach()) {
            // the last token, which loops, begins where the pass ends, and
            // is a token of that period
            int[] terminal = new int[levels];
            if (cap > 0) {
                terminal[cap] = MaatParser.INF;
            }
            loopUnits = n - loop;
            parser.write(parser.plan(0, n, terminal), 0);
            parser.tail(Token.loop(loopUnits));
        } else {
            rewind = loop;
            MaatParser.Plan tail = parser.plan(loop, n, new int[levels]);
            int begun = 0;
            if (loop > 0) {
                int[] terminal = new int[levels];
                for (int t = 0; t < levels; t++) {
                    terminal[t] = tail.value(t);
                }
                // at version 3 no call is open at the rewind point
                begun = parser.write(parser.plan(0, loop, terminal), 0,
                        options.depth() > 1);
            }
            parser.write(tail, begun);
            parser.tail(Token.end());
        }
        byte[] stream = parser.stream().toArray();
        // A stream whose spans contain calls is of version 3, and D is the most
        // frames open at once.
        // Where the stream would go on more than BACK_MOST bytes past the span
        // of such a call, it is packed again without calls inside calls.
        boolean nests = parser.deepest() > 1;
        int depth = 1;
        if (nests) {
            int[] folds = MaatDecoder.folds(stream, unit);
            if (folds[1] > MaatFormat.BACK_MOST) {
                return parse(data, units, options.withDepth(1), capped);
            }
            depth = Math.max(1, folds[0]);
        }
        MaatFormat.File file = new MaatFormat.File(unit, n * unit,
                rewind < 0 ? MaatFormat.NO_REWIND : rewind * unit, options.reach(),
                options.period(), options.cap(), depth,
                nests ? MaatFormat.VERSION : MaatFormat.FLAT_VERSION, stream);
        byte[] bytes = MaatFormat.write(file);
        int mostReads = check(file, Arrays.copyOf(data, n * unit), loopUnits, rewind);
        if (capped && mostReads > options.cap()) {
            throw new IllegalStateException("a refill read " + mostReads
                    + " tokens under a cap of " + options.cap());
        }
        return new Result(bytes, unit, n * unit, stream.length, parser.tokens().size(),
                parser.copies(), parser.calls(), depth, loopUnits, rewind, mostReads);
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
            decoder.refill(Math.min(file.period(), file.size() / unit - at));
            most = Math.max(most, decoder.reads());
        }
        return most;
    }
}
