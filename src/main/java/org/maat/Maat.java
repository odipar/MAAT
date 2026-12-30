package org.maat;

import static org.maat.Dmaat.count;
import static org.maat.Dmaat.error;
import static org.maat.Dmaat.usage;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/** Command-line MAAT packer: standard input in, standard output out, the report on standard error. */
public final class Maat {

    /** The unit size without -k. */
    static final int UNIT = 2;

    /** The ring without -m, in bytes: a reach of RING/K units. */
    static final int RING = 256;

    private Maat() {}

    public static void main(String[] args) {
        int unit = 0;
        int reach = -1;
        int period = 0;
        int cap = 0;
        int loop = -1;
        int depth = MaatPacker.DEPTH;
        int refill = 0;
        int columns = 0;
        boolean plain = false;
        boolean pairs = false;
        boolean added = true;
        int shorter = 0;
        boolean silent = false;
        int extra = 0;
        int width = 1;
        int[] busy = null;
        String ofRows = ""; // a flag that goes with -c
        int i = 0;
        for (; i < args.length && args[i].startsWith("-"); i++) {
            String arg = args[i];
            if (arg.equals("-silent")) {
                silent = true;
            } else if (arg.equals("-plain")) {
                plain = true;
            } else if (arg.equals("-pairs")) {
                pairs = true;
                ofRows = "-pairs";
            } else if (arg.equals("-noadded")) {
                added = false;
                ofRows = "-noadded";
            } else if (arg.startsWith("-noadded")) {
                shorter = number(arg.substring(8), 1);
                ofRows = "-noadded";
            } else if (arg.startsWith("-extra")) {
                extra = number(arg.substring(6), 0);
                ofRows = "-extra";
            } else if (arg.startsWith("-busy")) {
                busy = Arrays.stream(arg.substring(5).split(",", -1))
                        .mapToInt(cycles -> number(cycles, 0)).toArray();
                ofRows = "-busy";
            } else if (arg.startsWith("-w")) {
                width = number(arg.substring(2), 1);
                ofRows = "-w";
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
            } else if (arg.startsWith("-c")) {
                columns = number(arg.substring(2), 1);
            } else {
                throw error("Invalid parameter " + arg);
            }
        }
        if (i != args.length) {
            usage("""
                    Usage: maat [-kK] [-mN] [-pP -tC | -fF | -cC [-fF] [-pairs] [-extraN]
                                [-busyN,N,...] [-wW] [-noadded[N]]] [-rR] [-dD] [-plain]
                                [-silent]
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
                      -cC     Columns: version 5 for 68k/MAAT_rows.S. The input is
                              C columns of one length, one after another. K is 1 or
                              2 (default 1), a refill of F units is 16 or 32 bytes
                              (default 16 bytes), and without -m the ring is the
                              best one from 64 to 256 bytes
                      -rR     Loop: after the last unit, the output continues
                              from unit R, forever
                      -dD     Depth: at most D calls open at once; a span may
                              contain calls where D is above 1 (default 6)
                      -plain  Leave out copies and calls
                      -pairs  Two rings a page (with -c): a ring of up to 128 bytes
                              is for the reader of MAAT_STRIDE = 128, and without
                              -m the best ring is that of the file with its state
                      -extraN A shorter longest row (with -c): the streams are at
                              most N thousandths longer, 0 to 1000
                      -busyN,N,...
                              The cycles of the caller in each row (with -c), over
                              again from the first where the table has more rows:
                              the packer selects the order of the columns for the
                              shortest longest row
                      -wW     Width (with -c): a row is W bytes of each column, 1, 2
                              or 4 (default 1)
                      -noadded[N]
                              Leave out the added match (with -c), for the reader of
                              MAAT_ADDED = 0, which is shorter: by N bytes, where N
                              is there, and the file with the fewest bytes together
                              with its reader and its state is written
                      -silent Leave the report off standard error""");
            return;
        }
        if ((period == 0) != (cap == 0)) {
            throw error("-p and -t go together");
        }
        if ((refill > 0 || columns > 0) && period > 0) {
            throw error("-f and -c go without -p and -t");
        }
        if (!ofRows.isEmpty() && columns == 0) {
            throw error(ofRows + " goes with -c");
        }
        if (columns > 0) {
            rows(RowPacker.Options.DEFAULT.withDepth(depth).withPlain(plain).withPairs(pairs)
                    .withAdded(added).withShorter(shorter).withExtra(extra, busy).withWidth(width),
                    columns, unit, reach, refill, loop, silent);
            return;
        }
        if (unit == 0) {
            unit = UNIT;
        }
        String problem = MaatFormat.checkUnit(unit);
        if (!problem.isEmpty()) {
            throw error(problem);
        }
        if (reach < 0) {
            reach = RING / unit;
        }
        if (!silent) {
            System.err.println("MAAT: a byte-coded LZ packer, format "
                    + (refill > 0 ? "version " + MaatFormat.JUMP_VERSION
                    : "versions " + MaatFormat.FLAT_VERSION + " and " + MaatFormat.VERSION)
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
                    ? MaatPacker.Options.jump(unit, times(reach, unit), refill).withLoop(loop)
                            .withDepth(depth)
                    : new MaatPacker.Options(unit, reach, period, cap, loop, true, true, depth);
            result = MaatPacker.pack(input, plain ? options.plain() : options);
        } catch (IllegalArgumentException e) {
            throw error(String.valueOf(e.getMessage()));
        }
        write(result.file());
        if (silent) {
            return;
        }
        System.err.printf(Locale.ROOT,
                "Packed %s%s into %d (%s): %s, %d copies, %d calls %d deep%s%s%n",
                count(input.length, "byte", "bytes"),
                result.size() == input.length ? "" : " padded to " + result.size(),
                result.file().length, percent(result.file().length, input.length),
                count(result.tokens(), "token", "tokens"), result.copies(), result.calls(),
                result.depth(),
                cap == 0 ? "" : ", at most " + result.mostReads() + " tokens a period of "
                        + period,
                result.loopUnits() > 0 ? ", loops from unit " + loop
                        : result.rewind() >= 0 ? ", loops from unit " + loop + " by rewind" : "");
        if (result.rewind() >= 0) {
            System.err.printf(Locale.ROOT,
                    "The loop is longer than the reach of %d units, so the decoder"
                    + " does not loop it alone: save its registers at unit %d and restore them"
                    + " at unit %d, every pass%n", reach, loop, result.size() / unit);
        }
    }

    /**
     * Packs the columns of a table to a file of version 5. A unit, a reach
     * and a refill that are not set are 0, -1 and 0. The cycles of the caller
     * in the options are those of the flag, as short or as long as it is
     * there.
     */
    private static void rows(RowPacker.Options o, int columns, int unit, int reach, int refill,
                             int loop, boolean silent) {
        int k = unit > 0 ? unit : o.unit();
        if (!RowFile.isUnitSize(k)) {
            throw error("unit size " + k + " is not 1 or 2");
        }
        o = o.at(k, reach > 0 ? times(reach, k) : 0, refill > 0 ? times(refill, k) : o.refill(),
                loop >= 0 ? times(loop, k) : -1);
        if (!silent) {
            System.err.println("MAAT: a byte-coded LZ packer, format version " + RowFile.VERSION
                    + ", by Robbert van Dalen");
        }
        byte[] input;
        try {
            input = System.in.readAllBytes();
        } catch (IOException e) {
            throw error("Cannot read standard input");
        }
        if (columns > RowFile.COLUMNS_MOST) {
            throw error(columns + " columns are not 1.." + RowFile.COLUMNS_MOST);
        }
        if (input.length % columns != 0) {
            throw error(input.length + " bytes are not " + columns + " columns of one length");
        }
        int size = input.length / columns;
        byte[][] table = new byte[columns][];
        for (int j = 0; j < columns; j++) {
            table[j] = Arrays.copyOfRange(input, j * size, (j + 1) * size);
        }
        int[] busy = o.busy();
        if (busy != null) {
            int[] rows = new int[size / o.width()];
            Arrays.setAll(rows, n -> busy[n % busy.length]);
            o = o.withExtra(o.extra(), rows);
        }
        RowPacker.Result result;
        try {
            result = RowPacker.pack(table, o);
        } catch (IllegalArgumentException e) {
            throw error(String.valueOf(e.getMessage()));
        }
        write(result.file());
        if (!silent) {
            System.err.printf(Locale.ROOT, "Packed %s of %s%s into %d (%s): a ring of %d"
                    + " bytes%s, %s, %d calls %d deep%s%n", count(columns, "column", "columns"),
                    count(size, "byte", "bytes"),
                    result.size() == size ? "" : " padded to " + result.size(),
                    result.file().length, percent(result.file().length, input.length),
                    result.ring(), result.stride() == RowFile.PAIR_MOST ? ", two a page" : "",
                    count(result.tokens(), "token", "tokens"), result.calls(),
                    result.depth(), loop >= 0 ? ", loops from unit " + loop : "");
            System.err.println("The longest row is " + result.longest() + " cycles");
            if (busy != null) {
                System.err.println("The columns in the file: " + Arrays.stream(result.order())
                        .mapToObj(String::valueOf).collect(Collectors.joining(", ")));
            }
        }
    }

    /** Writes the file to standard output, which keeps an error and does not throw it. */
    private static void write(byte[] file) {
        try {
            System.out.write(file);
            System.out.flush();
            if (System.out.checkError()) {
                throw new IOException();
            }
        } catch (IOException e) {
            throw error("Cannot write standard output");
        }
    }

    /**
     * {@code packed} bytes as a percentage of {@code size} bytes, to a tenth,
     * with a tie rounded up.
     */
    private static String percent(int packed, int size) {
        long tenths = (2000L * packed + size) / (2L * size);
        return tenths / 10 + "." + tenths % 10 + "%";
    }

    /** The value of a flag, a number of 32 bits in the digits 0 to 9. */
    static int number(String text, int least) {
        try {
            int value = Integer.parseInt(text);
            if (value >= least && text.matches("[+-]?[0-9]+")) {
                return value;
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw error("Invalid parameter value " + text);
    }

    /** The value of a flag in units as a count of bytes, which has to fit in 32 bits. */
    private static int times(int value, int unit) {
        if (value > Integer.MAX_VALUE / unit) {
            throw error("Invalid parameter value " + value);
        }
        return value * unit;
    }
}
