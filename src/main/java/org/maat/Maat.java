package org.maat;

import java.io.IOException;
import java.util.Locale;

/** Command-line MAAT packer: standard input in, standard output out, the report on standard error. */
public final class Maat {

    /** The unit size without -k. */
    static final int UNIT = 2;

    /** The ring without -m, in bytes: a reach of RING/K units. */
    static final int RING = 256;

    private Maat() {}

    public static void main(String[] args) {
        int unit = UNIT;
        int reach = -1;
        int period = 0;
        int cap = 0;
        int loop = -1;
        int depth = MaatPacker.DEPTH;
        int refill = 0;
        boolean plain = false;
        boolean silent = false;
        int i = 0;
        for (; i < args.length && args[i].startsWith("-"); i++) {
            String arg = args[i];
            if (arg.equals("-silent")) {
                silent = true;
            } else if (arg.equals("-plain")) {
                plain = true;
            } else if (arg.startsWith("-k")) {
                unit = number(arg.substring(2), 1);
            } else if (arg.startsWith("-m")) {
                reach = number(arg.substring(2), 1);
            } else if (arg.startsWith("-p")) {
                period = number(arg.substring(2), 1);
            } else if (arg.startsWith("-t")) {
                cap = number(arg.substring(2), 1);
            } else if (arg.startsWith("-r")) {
                loop = number(arg.substring(2), 0);
            } else if (arg.startsWith("-d")) {
                depth = number(arg.substring(2), 1);
            } else if (arg.startsWith("-f")) {
                refill = number(arg.substring(2), 1);
            } else {
                throw error("Invalid parameter " + arg);
            }
        }
        if (i != args.length) {
            usage("""
                    Usage: maat [-kK] [-mN] [-pP -tC | -fF] [-rR] [-dD] [-plain] [-silent] \
< input > output.maat
                      -kK     Unit size: 1, 2 or 4 bytes (default 2). Lengths and
                              offsets count units, so the output is padded to a
                              whole number of them
                      -mN     Reach: a match goes back at most N units, and a ring
                              of N*K bytes decodes the stream (default 256/K, a
                              ring of 256 bytes)
                      -pP     Period: a caller refills P units at a time
                      -tC     Cap: at most C tokens begin in one period (with -p)
                      -fF     Fast: version 4 for 68k/MAAT_fast.S, refilled F
                              units a call, 1 to 32 at K = 1 and to 16 at K = 2
                              or 4; the ring of -m is at most 256 bytes
                      -rR     Loop: after the last unit, the output continues
                              from unit R, forever
                      -dD     Depth: at most D calls open at once; a span may
                              contain calls where D is above 1 (default 6)
                      -plain  Leave out copies and calls
                      -silent Leave the report off standard error""");
            return;
        }
        if ((period == 0) != (cap == 0)) {
            throw error("-p and -t go together");
        }
        if (refill > 0 && period > 0) {
            throw error("-f goes without -p and -t");
        }
        String problem = MaatFormat.checkUnit(unit);
        if (!problem.isEmpty()) {
            throw error(problem);
        }
        if (reach < 0) {
            reach = RING / unit;
        }
        if (!silent) {
            System.err.println("MAAT: a byte-coded LZ packer, format version "
                    + (refill > 0 ? MaatFormat.JUMP_VERSION : MaatFormat.VERSION)
                    + ", by Robbert van Dalen");
        }
        byte[] input;
        try {
            input = System.in.readAllBytes();
        } catch (IOException e) {
            throw error("Cannot read standard input");
        }
        MaatPacker.Result result;
        try {
            MaatPacker.Options options = refill > 0
                    ? MaatPacker.Options.jump(unit, reach * unit, refill).withLoop(loop)
                            .withDepth(depth)
                    : new MaatPacker.Options(unit, reach, period, cap, loop, true, true, depth);
            result = MaatPacker.pack(input, plain ? options.plain() : options);
        } catch (IllegalArgumentException e) {
            throw error(String.valueOf(e.getMessage()));
        }
        try {
            System.out.write(result.file());
            System.out.flush();
        } catch (IOException e) {
            throw error("Cannot write standard output");
        }
        if (silent) {
            return;
        }
        System.err.printf(Locale.ROOT,
                "Packed %s%s into %d (%.1f%%): %s, %d copies, %d calls %d deep%s%s%n",
                count(input.length, "byte", "bytes"),
                result.size() == input.length ? "" : " padded to " + result.size(),
                result.file().length, 100.0 * result.file().length / input.length,
                count(result.tokens(), "token", "tokens"), result.copies(), result.calls(),
                result.depth(),
                cap == 0 ? "" : ", at most " + result.mostReads() + " tokens a period of "
                        + period,
                result.loopUnits() > 0 ? ", loops from unit " + loop
                        : result.rewind() >= 0 ? ", loops from unit " + loop + " by rewind" : "");
        if (result.rewind() >= 0) {
            System.err.printf("The loop is longer than the reach of %d units, so the decoder"
                    + " does not loop it alone: save its registers at unit %d and restore them"
                    + " at unit %d, every pass%n", reach, loop, result.size() / unit);
        }
    }

    static String count(long count, String one, String many) {
        return count + " " + (count == 1 ? one : many);
    }

    private static int number(String text, int least) {
        try {
            int value = Integer.parseInt(text);
            if (value < least) {
                throw error("Invalid parameter value " + text);
            }
            return value;
        } catch (NumberFormatException e) {
            throw error("Invalid parameter value " + text);
        }
    }

    static RuntimeException error(String message) {
        System.err.println("Error: " + message);
        System.exit(1);
        throw new AssertionError("unreachable");
    }

    static void usage(String text) {
        System.err.println(text);
        System.exit(1);
    }
}
