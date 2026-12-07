package org.maat;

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
                    throw Maat.error("Invalid parameter value " + args[i].substring(2));
                }
                if (passes < 1) {
                    throw Maat.error("Invalid parameter value " + args[i].substring(2));
                }
            } else {
                throw Maat.error("Invalid parameter " + args[i]);
            }
        }
        if (i != args.length) {
            Maat.usage("""
                    Usage: dmaat [-rN] [-silent] < input.maat > output
                      -rN     Play a looping stream's loop N times: the whole pass, then
                              N-1 repeats of its loop section (default 1, the pass)
                      -silent Leave the report off standard error
                    The output is padded to a whole number of units.""");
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
            throw Maat.error("Cannot read standard input");
        }
        MaatFormat.File file;
        byte[] output;
        try {
            file = MaatFormat.read(bytes);
            output = MaatDecoder.decode(file, passes);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw Maat.error(String.valueOf(e.getMessage()));
        }
        try {
            System.out.write(output);
            System.out.flush();
        } catch (IOException e) {
            throw Maat.error("Cannot write standard output");
        }
        if (!silent) {
            System.err.printf("Unpacked %d bytes into %s, k=%d%s%s%n", bytes.length,
                    Maat.count(output.length, "byte", "bytes"), file.unit(),
                    file.rewind() < 0 ? "" : ", looping by rewind from byte " + file.rewind(),
                    passes == 1 ? "" : ", played " + passes + " times");
        }
    }
}
