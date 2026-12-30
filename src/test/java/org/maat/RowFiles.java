package org.maat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;

/**
 * Tables and files of version 5 for the tests: tables with the shapes of a
 * register dump, files that break one rule of doc/SPEC.md 9.6 each, and
 * files with the same tokens that break none.
 */
final class RowFiles {

    /** A table, its columns one after another, and the switches it is packed with. */
    record Table(List<String> flags, byte[] input) {}

    /** A file, and the reason it is an error, or an empty string. */
    record Made(String name, byte[] file, String reason) {}

    /** The bytes of a file of one column before its stream. */
    private static final int HEAD = 24;

    private RowFiles() {}

    /**
     * A table of so many columns and rows: steps, a melody with variations, a
     * vibrato on two notes, noise, runs, and a column that repeats another one
     * some rows later.
     */
    static byte[] table(Random random, int columns, int rows) {
        byte[] out = new byte[columns * rows];
        byte[] phrase = new byte[24 << random.nextInt(3)];
        random.nextBytes(phrase);
        int[] wave = {0, 1, 2, 3, 2, 1, 0, -1, -2, -3, -2, -1};
        for (int j = 0; j < columns; j++) {
            int kind = random.nextInt(6);
            int step = 3 + random.nextInt(37);
            int shift = 1 + random.nextInt(400);
            int from = j > 0 ? random.nextInt(j) * rows : 0;
            int value = 0;
            for (int r = 0; r < rows; r++) {
                value = switch (kind) {
                    case 0 -> (r / step * 7 + j) % 16;
                    case 1 -> phrase[r % phrase.length] ^ (r % 97 == 5 ? random.nextInt(8) : 0);
                    case 2 -> 100 + r / 64 % 3 * 20 + wave[r % 12];
                    case 3 -> random.nextInt(256);
                    case 4 -> random.nextInt(60) == 0 ? random.nextInt(256) : value;
                    default -> out[from + Math.max(0, r - shift)];
                };
                out[j * rows + r] = (byte) value;
            }
        }
        return out;
    }

    /** The columns of a table. */
    static byte[][] columns(byte[] table, int columns) {
        int rows = table.length / columns;
        byte[][] out = new byte[columns][];
        for (int j = 0; j < columns; j++) {
            out[j] = Arrays.copyOfRange(table, j * rows, (j + 1) * rows);
        }
        return out;
    }

    /**
     * Tables for the parity tests, whose switches reach every branch of the
     * parse: both units and refills, a ring of the switches and one the packer
     * selects, one ring a page and two, a loop longer than the ring and one
     * that fits in it, calls to a depth of 1 and 6 and none, one column and the
     * most, columns whose last added match ends at its last row, and a short
     * longest row, with the cycles of a caller and without them, and files
     * without the added match.
     */
    static List<Table> tables() {
        Random random = new Random(5);
        List<Table> out = new ArrayList<>();
        out.add(new Table(List.of("-c1"), table(random, 1, 1)));
        out.add(new Table(List.of("-c5"), table(random, 5, 1501)));
        out.add(new Table(List.of("-c12", "-m128", "-r300"), table(random, 12, 900)));
        out.add(new Table(List.of("-c4", "-m64", "-r590", "-d1"), table(random, 4, 601)));
        out.add(new Table(List.of("-c20", "-f32", "-m256", "-plain"), table(random, 20, 400)));
        out.add(new Table(List.of("-c6", "-k2"), table(random, 6, 1203)));
        out.add(new Table(List.of("-c9", "-k2", "-m128", "-r100"), table(random, 9, 1000)));
        out.add(new Table(List.of("-c18", "-k2", "-f16", "-m48", "-r296"), table(random, 18, 600)));
        out.add(new Table(List.of("-c256", "-f32", "-m64"), table(random, 256, 40)));
        out.add(new Table(List.of("-c2", "-m64"), ends(random)));
        out.add(new Table(List.of("-c25", "-f32", "-pairs"), table(random, 25, 700)));
        out.add(new Table(List.of("-c7", "-m128", "-pairs"), table(random, 7, 1100)));
        out.add(new Table(List.of("-c5", "-k2", "-pairs", "-r100"), table(random, 5, 800)));
        out.add(new Table(List.of("-c11", "-k2", "-f16", "-m48", "-pairs", "-plain"),
                table(random, 11, 500)));
        out.add(new Table(List.of("-c9", "-pairs", "-plain"), table(random, 9, 900)));
        out.add(new Table(List.of("-c14", "-extra10"), table(random, 14, 901)));
        out.add(new Table(List.of("-c17", "-f32", "-r130", "-extra5", busy(random, 50)),
                table(random, 17, 700)));
        out.add(new Table(List.of("-c24", "-r780", busy(random, 31)), table(random, 24, 800)));
        out.add(new Table(List.of("-c6", "-k2", "-w2", "-extra30", busy(random, 9)),
                table(random, 6, 1200)));
        out.add(new Table(List.of("-c7", "-m64", "-pairs", "-extra20", busy(random, 1000)),
                table(random, 7, 1000)));
        out.add(new Table(List.of("-c5", "-w4", "-r200", "-extra1000"), table(random, 5, 600)));
        out.add(new Table(List.of("-c6", "-noadded"), table(random, 6, 900)));
        out.add(new Table(List.of("-c8", "-k2", "-r120", "-pairs", "-noadded"),
                table(random, 8, 700)));
        out.add(new Table(List.of("-c20", "-f32", "-extra20", "-noadded"),
                table(random, 20, 500)));
        out.add(new Table(List.of("-c4", "-pairs", "-noadded200"), table(random, 4, 900)));
        out.add(new Table(List.of("-c6", "-k2", "-r120", "-noadded9000", busy(random, 350)),
                table(random, 6, 700)));
        out.add(new Table(List.of("-c5", "-plain", "-noadded300"), table(random, 5, 600)));
        return out;
    }

    /** The switch for the cycles of a caller in so many rows. */
    private static String busy(Random random, int rows) {
        return "-busy" + random.ints(rows, 0, 2000).mapToObj(String::valueOf)
                .collect(Collectors.joining(","));
    }

    /**
     * Two columns of 96 bytes. The second ends in tokens of the first: 14
     * literals, and an added match whose source is before them, with sums
     * below 0 behind the last row.
     */
    private static byte[] ends(Random random) {
        byte[] out = new byte[2 * 96];
        random.nextBytes(out);
        int[] source = {90, 70, 80, 3, 5, 1};
        System.arraycopy(out, 40, out, 96 + 79, 14);
        for (int i = 0; i < 6; i++) {
            out[10 + i] = (byte) (40 + 13 * i);
            out[34 + i] = out[10 + i];
            out[54 + i] = (byte) (out[34 + i] - 9);
            out[96 + 73 + i] = (byte) source[i];
            if (i < 3) {
                out[96 + 93 + i] = (byte) (source[i] - 9);
            }
        }
        return out;
    }

    /**
     * The file of a stream of one column: a ring of 32 bytes, a refill of 16,
     * an output of {@code size} bytes, and the parts one after another.
     */
    private static byte[] file(int unit, int size, int depth, int[]... parts) {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (int[] part : parts) {
            for (int b : part) {
                stream.write(b);
            }
        }
        return RowFile.write(unit, size, -1, 32, 16, depth, new int[] {0}, stream.toByteArray());
    }

    /** The tokens of a literal run of 32 bytes, 100 and up: 34 bytes at either unit size. */
    private static int[] run(int unit) {
        int[] out = new int[34];
        for (int i = 0, at = 0; i < 32; i++) {
            if (unit == 1 && i % 16 == 0) {
                out[at++] = 2 * 16 + 95;
            } else if (i == 0) {
                out[at++] = 2 * 16 - 1;
                out[at++] = 0;
            }
            out[at++] = 100 + i;
        }
        return out;
    }

    /** 32 bytes for a literal run to end in, and the end token. */
    private static int[] tail(int unit) {
        return Arrays.copyOf(run(unit), 34 + 6);
    }

    private static int[] bytes(int... bytes) {
        return bytes;
    }

    /** A copy of a file with other bytes from {@code at} on. */
    private static byte[] with(byte[] file, int at, int... bytes) {
        byte[] out = file.clone();
        for (int i = 0; i < bytes.length; i++) {
            out[at + i] = (byte) bytes[i];
        }
        return out;
    }

    /**
     * Files that break no rule: each token of doc/SPEC.md 9.3 behind 32 bytes
     * of literals, with an output that ends where the token does, and a column
     * of one value whose loop in the stream is 16,381 bytes and in the header
     * 100,003.
     */
    static List<Made> wellFormed() {
        List<Made> out = new ArrayList<>();
        for (int k : new int[] {1, 2}) {
            int one = 256 - k;                  // the offset byte of one unit
            int last = k == 1 ? 17 : 34;        // the bytes of the last literal run
            int again = k == 1 ? 16 : 32;       // and what it writes
            int[] call = {0, last, 0, last + 4};
            int[] literal = k == 1 ? new int[] {7} : new int[] {7, 8};
            add(out, k, "a match", 3 * k, bytes(0xFA, one));
            add(out, k, "a match from the ring's first unit but one", k, bytes(0xFE, 224 + k));
            add(out, k, "a skip", 32, bytes(256 - 64 / k, 0));
            add(out, k, "a long match", 100 * k, bytes(0x80, one, 0xFF, 0x38));
            add(out, k, "a long skip", 100 * k, bytes(0x80, 0, 0xFF, 0x38));
            add(out, k, "a literal match", 3 * k, bytes(4, one), literal);
            add(out, k, "a literal and a skip", 3 * k, bytes(4, 0), literal);
            add(out, k, "a call", again, call);
            add(out, k, "a call that ends the span of a call", 2 * again, call, bytes(0, 4, 0, 8));
            add(out, k, "a go to", 32, bytes(0, 0, 0, 0, 0, 40));
        }
        add(out, 1, "a repeat", 16, bytes(0x1F));
        add(out, 1, "an added match up to 255", 2, bytes(0x21, 0xFF, 62));
        add(out, 1, "an added match down to 1", 2, bytes(0x21, 0xFF, 256 - 65));
        add(out, 2, "an added match", 4, bytes(3, 0xFE, 0x80, 0));
        byte[] stream = HexFormat.of().parseHex("6141" + "80ff8006" + "00000000000a");
        out.add(new Made("a loop of another length",
                RowFile.write(1, 100_013, 10, 32, 16, 0, new int[] {0}, stream), ""));
        return out;
    }

    private static void add(List<Made> out, int k, String name, int size, int[]... tokens) {
        out.add(new Made(name + " at k = " + k, file(k, 32 + size, 1, parts(k, tokens)), ""));
    }

    private static int[][] parts(int k, int[]... tokens) {
        int[][] parts = new int[tokens.length + 2][];
        parts[0] = run(k);
        System.arraycopy(tokens, 0, parts, 1, tokens.length);
        parts[parts.length - 1] = tail(k);
        return parts;
    }

    /** Files that break one rule each, of a stream or of the header. */
    static List<Made> broken() {
        List<Made> out = new ArrayList<>();
        for (int k : new int[] {1, 2}) {
            streams(out, k);
            headers(out, k);
        }
        loops(out);
        return out;
    }

    /** Tables with a loop point whose output does not go on as the loop. */
    private static void loops(List<Made> out) {
        byte[] input = ("ABCDEFGHIJKLMNOP".repeat(20) + "xyz".repeat(7))
                .getBytes(StandardCharsets.US_ASCII);
        for (int loop : new int[] {3, 340}) {
            byte[] file = RowPacker.pack(new byte[][] {input},
                    RowPacker.Options.DEFAULT.at(1, 64, 16, loop)).file();
            out.add(new Made("a loop from byte " + loop + " without its go to",
                    Arrays.copyOf(file, file.length - 6), "past the end of the file"));
        }
        out.add(new Made("a go to that leads to other bytes", HexFormat.of().parseHex(
                "4d4105010000000400000000004000100001000000000018"
                        + "6741424344614e000000000008"),
                "byte 4 of the output is not the byte 4 before it"));
    }

    private static void broken(List<Made> out, int k, String reason, int[]... tokens) {
        out.add(new Made(reason + " at k = " + k, file(k, 256, 1, parts(k, tokens)), reason));
    }

    private static void streams(List<Made> out, int k) {
        int one = 256 - k;
        int last = k == 1 ? 17 : 34;
        int[] call = {0, last, 0, last + 4};
        // 1: a byte that 9.3 and 9.4 do not define
        broken(out, k, "a control byte of $81", bytes(0x81, one));
        broken(out, k, "a control byte of $FF", bytes(0xFF, one));
        broken(out, k, "a long form of $0000", bytes(0x80, one, 0, 0));
        broken(out, k, "a long form of $8000", bytes(0x80, one, 0x80, 0));
        broken(out, k, "a long form of $FF39", bytes(0x80, one, 0xFF, 0x39));
        if (k == 1) {
            broken(out, k, "an added match with an offset byte of 0", bytes(0x21, 0, 1));
        } else {
            broken(out, k, "an offset of 1 bytes", bytes(0xFE, 0xFF));
            broken(out, k, "an offset of 1 bytes", bytes(0x80, 0xFF, 0xFF, 0xFE));
            broken(out, k, "an offset of 1 bytes", bytes(2, 0xFF, 7, 8));
            broken(out, k, "an offset of 3 bytes", bytes(1, 0xFD, 0, 1));
        }
        // 2: a place that is not in the streams
        broken(out, k, "a token that goes 60 bytes back, to byte 2", bytes(0, last, 0, 60));
        broken(out, k, "a token that goes 60 bytes back, to byte 4", bytes(0, 0, 0, 0, 0, 60));
        broken(out, k, "a token that goes 2147483708 bytes back, to byte -2147483644",
                bytes(0, 0, 0x80, 0, 0, 60));
        out.add(new Made("a stream that is cut off at k = " + k,
                Arrays.copyOf(file(k, 256, 1, run(k)), HEAD + 30), "past the end of the file"));
        if (k == 2) {
            broken(out, k, "a token that goes 37 bytes back", bytes(0, 34, 0, 37));
            broken(out, k, "a token that goes 39 bytes back", bytes(0, 0, 0, 0, 0, 39));
        }
        // 3: a source that is not in the ring, or not written yet
        broken(out, k, "an offset of 32 bytes", bytes(0xFE, 224));
        out.add(new Made("a match first at k = " + k, file(k, 256, 1, bytes(0xFE, one), tail(k)),
                "a match " + k + " bytes back at byte 0"));
        out.add(new Made("a skip first at k = " + k, file(k, 256, 1, bytes(0xFE, 0), tail(k)),
                "a skip at byte 0"));
        out.add(new Made("a literal and a skip first at k = " + k,
                file(k, 256, 1, bytes(2, 0, 7), k == 1 ? bytes() : bytes(8), tail(k)),
                "a skip at byte " + k));
        // 4: a sum that is not a byte
        if (k == 1) {
            broken(out, k, "a sum of 257", bytes(0x21, 0xFF, 63));
            broken(out, k, "a sum of -125", bytes(0x21, 0xFF, 128));
        }
        // 5: a call
        out.add(new Made("a call at a D of 0 at k = " + k, file(k, 256, 0, parts(k, call)),
                "a call with 0 frames open, and D is 0"));
        broken(out, k, "a call with 1 frames open, and D is 1", call, bytes(0xFE, one),
                bytes(0, 6, 0, 10));
        broken(out, k, "a call of " + (last + 1) + " bytes from " + (last + 4) + " bytes back",
                bytes(0, last + 1, 0, last + 4));
        // 6: a token that is not whole in its span: a literal run, a match, a call
        String past = "a token that runs past the end of a span";
        broken(out, k, past, bytes(0, last - 1, 0, last + 4));
        broken(out, k, past, bytes(0xFE, one), bytes(0, 1, 0, 6));
        broken(out, k, past, call, bytes(0, 2, 0, 8));
        // 7: a go to in a span, which the second column calls, and one to itself
        ByteArrayOutputStream two = new ByteArrayOutputStream();
        for (int[] part : new int[][] {run(k), bytes(0, 0, 0, 0, 0, 40), run(k),
            bytes(0, last + 6, 0, 34 + last + 6 + 4), tail(k)}) {
            for (int b : part) {
                two.write(b);
            }
        }
        out.add(new Made("a go to in a span at k = " + k,
                RowFile.write(k, 256, -1, 32, 16, 1, new int[] {0, 40}, two.toByteArray()),
                "column 1: a go to in the span of a call"));
        broken(out, k, "a go to that leads to a go to", bytes(0, 0, 0, 0, 0, 6));
        // 8: the end token
        broken(out, k, "the end token at byte 32", bytes(0, 0, 0, 0, 0, 0));
    }

    /** Files with a field outside its range of doc/SPEC.md 9.1. */
    private static void headers(List<Made> out, int k) {
        byte[] file = file(k, 32, 1, run(k), tail(k));
        header(out, "too short to be a MAAT file", Arrays.copyOf(file, 19));
        header(out, "too short for the starts of 1 columns", Arrays.copyOf(file, 22));
        header(out, "unit size 4 is not 1 or 2", with(file, 3, 4));
        header(out, "a column of 0 bytes", with(file, 4, 0, 0, 0, 0));
        header(out, "a column of 4294967294 bytes", with(file, 4, 0xFF, 0xFF, 0xFF, 0xFE));
        header(out, "loop point 32 is not", with(file, 8, 0, 0, 0, 32));
        header(out, "loop point -2 is not", with(file, 8, 0xFF, 0xFF, 0xFF, 0xFE));
        header(out, "a ring of 16 bytes", with(file, 12, 0, 16));
        header(out, "a ring of 40 bytes", with(file, 12, 0, 40));
        header(out, "a ring of 272 bytes", with(file, 12, 1, 16));
        header(out, "a refill of 8 bytes", with(file, 14, 0, 8));
        header(out, "a refill of 64 bytes", with(file, 14, 0, 64));
        header(out, "0 columns are not", with(file, 16, 0, 0));
        header(out, "257 columns are not", with(file, 16, 1, 1));
        header(out, "a D of 256 is not", with(file, 18, 1, 0));
        header(out, "column 0 begins at byte 22", with(file, 20, 0, 0, 0, 22));
        header(out, "column 0 begins at byte " + file.length,
                with(file, 20, 0, 0, 0, file.length));
        if (k == 2) {
            header(out, "a column of 31 bytes", with(file, 7, 31));
            header(out, "loop point 1 is not", with(file, 8, 0, 0, 0, 1));
            header(out, "column 0 begins at byte 25", with(file, 20, 0, 0, 0, 25));
        }
    }

    private static void header(List<Made> out, String reason, byte[] file) {
        out.add(new Made(reason, file, reason));
    }
}
