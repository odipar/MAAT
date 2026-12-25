package org.maat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Command-line MAAT unpacker, and the reference the 68000 decoders are
 * checked against. The output is the padded data, a whole number of units.
 * For a stream that loops, {@code -rN} writes the pass and then N-1 repeats
 * of its loop section.
 */
public final class Dmaat {

    private Dmaat() {}

    public static void main(String[] args) {
        boolean silent = false;
        int passes = 1;
        int i = 0;
        for (; i < args.length && args[i].startsWith("-"); i++) {
            if (args[i].equals("-silent")) {
                silent = true;
            } else if (args[i].startsWith("-r")) {
                try {
                    passes = Integer.parseInt(args[i].substring(2));
                } catch (NumberFormatException e) {
                    throw error("Invalid parameter value " + args[i].substring(2));
                }
                if (passes < 1) {
                    throw error("Invalid parameter value " + args[i].substring(2));
                }
            } else {
                throw error("Invalid parameter " + args[i]);
            }
        }
        if (i != args.length) {
            usage("""
                    Usage: dmaat [-rN] [-silent] < input.maat > output
                      -rN     Play a looping stream's loop N times: the whole pass, then
                              N-1 repeats of its loop section (default 1, the pass)
                      -silent Leave the report off standard error
                    The output is padded to a whole number of units, and that of a file of
                    version 5 is its columns, one after another.""");
            return;
        }
        if (!silent) {
            System.err.println("DMAAT: a byte-coded LZ unpacker, format version " + MaatFormat.VERSION
                    + ", by Robbert van Dalen");
        }
        byte[] bytes;
        try {
            bytes = System.in.readAllBytes();
        } catch (IOException e) {
            throw error("Cannot read standard input");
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
        }
        try {
            output.writeTo(System.out);
            System.out.flush();
        } catch (IOException e) {
            throw error("Cannot write standard output");
        }
        if (!silent) {
            System.err.printf("Unpacked %d bytes into %s, k=%d%s%s%n", bytes.length,
                    count(output.size(), "byte", "bytes"), unit, looping,
                    passes == 1 ? "" : ", played " + passes + " times");
        }
    }

    static String count(long count, String one, String many) {
        return count + " " + (count == 1 ? one : many);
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
