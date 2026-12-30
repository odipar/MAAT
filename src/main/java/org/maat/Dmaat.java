package org.maat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;

/**
 * Command-line MAAT unpacker, and the reference the 68000 decoders are
 * checked against. The output is the padded data, a whole number of units.
 * For a stream that loops, {@code -rN} writes the pass and then N-1 repeats
 * of its loop section.
 */
public final class Dmaat {

    private Dmaat() {}

    /** The text of {@code -help}. */
    private static final String HELP = """
        Usage: dmaat [-rN] [-silent] < input.maat > output
          -rN     Play a looping stream's loop N times: the whole pass, then
                  N-1 repeats of its loop section (default 1, the pass)
          -silent Leave the report off standard error
          -help   This text, as do -h and --help
          -version
                  The release
        The output is padded to a whole number of units, and that of a file of
        version 5 is its columns, one after another.""";

    public static void main(String[] args) {
        if (Help.printed("dmaat", HELP, args)) {
            return;
        }
        boolean silent = false;
        int passes = 1;
        int i = 0;
        for (; i < args.length && args[i].startsWith("-"); i++) {
            if (args[i].equals("-silent")) {
                silent = true;
            } else if (args[i].startsWith("-r")) {
                passes = Maat.number(args[i].substring(2), 1);
            } else {
                throw wrong("Invalid parameter " + args[i]);
            }
        }
        if (i != args.length) {
            usage(HELP);
            return;
        }
        if (!silent) {
            System.err.println("DMAAT: a byte-coded LZ unpacker, format versions "
                    + MaatFormat.FLAT_VERSION + " to " + RowFile.VERSION
                    + ", by Robbert van Dalen");
        }
        byte[] bytes;
        try {
            bytes = System.in.readAllBytes();
        } catch (IOException e) {
            throw wrong("Cannot read standard input");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int unit;
        String looping = "";
        try {
            if (RowFile.isRows(bytes)) {
                RowFile file = RowFile.read(bytes);
                for (byte[] column : RowDecoder.decode(file, passes)) {
                    output.writeBytes(column);
                }
                unit = file.unit();
                looping = ", " + file.columns() + " columns"
                        + (file.loop() < 0 ? "" : ", looping from byte " + file.loop());
            } else {
                MaatFormat.File file = MaatFormat.read(bytes);
                output.writeBytes(MaatDecoder.decode(file, passes));
                unit = file.unit();
                looping = file.rewind() < 0 ? ""
                        : ", looping by rewind from byte " + file.rewind();
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(String.valueOf(e.getMessage()));
        } catch (OutOfMemoryError e) {
            throw error("the output does not fit in the memory");
        }
        try {
            output.writeTo(System.out);
            System.out.flush();
            if (System.out.checkError()) {
                throw new IOException();
            }
        } catch (IOException e) {
            throw wrong("Cannot write standard output");
        }
        if (!silent) {
            System.err.printf(Locale.ROOT, "Unpacked %d bytes into %s, k=%d%s%s%n", bytes.length,
                    count(output.size(), "byte", "bytes"), unit, looping,
                    passes == 1 ? "" : ", played " + passes + " times");
        }
    }

    static String count(long count, String one, String many) {
        return count + " " + (count == 1 ? one : many);
    }

    /** Reports an error in the input, and exits with 1. */
    static RuntimeException error(String message) {
        return exit(1, message);
    }

    /** Reports a wrong flag, or a read or a write that failed, and exits with 2. */
    static RuntimeException wrong(String message) {
        return exit(2, message);
    }

    private static RuntimeException exit(int code, String message) {
        System.err.println("Error: " + message);
        System.exit(code);
        throw new AssertionError("unreachable");
    }

    static void usage(String text) {
        System.err.println(text);
        System.exit(2);
    }
}
