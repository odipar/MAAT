package org.maat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Files of version 4 for the parity tests: the inputs of GoParityTest
 * packed by pack4, the Go program beside test_maat_fast.py that calls the
 * Go packer, the only packer of version 4; and streams that break each
 * rule doc/SPEC.md 3.9 adds. This tree and the others read them.
 */
final class JumpFiles {

    /**
     * A file, the input and the switches of pack4 it was packed from, the
     * passes a reader plays, and the output of those passes.
     */
    record Jump(String name, byte[] input, List<String> flags, byte[] file, int passes,
                byte[] output) {}

    /**
     * The switches of pack4: each unit through a ring of 256 bytes, by
     * bytes alone and at a weight of 128; a ring of 120 bytes; and a loop at
     * unit 10, by the loop token or by rewind, at a D of 6 and of 1.
     */
    static final List<List<String>> FLAGS = List.of(
            List.of("-k1", "-m256"), List.of("-k2", "-m128"), List.of("-k4", "-m64"),
            List.of("-k1", "-m256", "-f30", "-w128"), List.of("-k2", "-m128", "-f15", "-w128"),
            List.of("-k4", "-m64", "-f15", "-w128"), List.of("-k2", "-m60", "-f15", "-w128"),
            List.of("-k4", "-m30", "-f8", "-w128"), List.of("-k1", "-m256", "-r10"),
            List.of("-k2", "-m128", "-f15", "-w128", "-r10"),
            List.of("-k4", "-m64", "-d1", "-r10"));

    private static @Nullable Path built;
    private static @Nullable List<Jump> files;

    private JumpFiles() {}

    /** pack4, built once. */
    private static synchronized Path pack4() throws IOException, InterruptedException {
        if (built == null) {
            Path into = Files.createTempDirectory("maat-pack4").resolve("pack4");
            Process build = new ProcessBuilder("go", "build", "-o", into.toString(), ".")
                    .directory(Path.of("68k/test/emu/pack4").toFile())
                    .redirectErrorStream(true).start();
            byte[] said = build.getInputStream().readAllBytes();
            assertEquals(0, build.waitFor(), "go build pack4: " + new String(said));
            built = into;
        }
        return built;
    }

    private static byte[] pack(byte[] input, List<String> flags)
            throws IOException, InterruptedException {
        List<String> argv = new ArrayList<>();
        argv.add(pack4().toString());
        argv.addAll(flags);
        Process ran = new ProcessBuilder(argv).start();
        ran.getOutputStream().write(input);
        ran.getOutputStream().close();
        byte[] out = ran.getInputStream().readAllBytes();
        String said = new String(ran.getErrorStream().readAllBytes());
        assertEquals(0, ran.waitFor(), "pack4 " + flags + ": " + said);
        return out;
    }

    /**
     * The options pack4 packs with under {@code flags}: version 4 at the
     * limits of the jump form, D = 6 and one pass, and where -w is above 0,
     * weighed for refills of -f units through a ring of the reach.
     */
    static MaatPacker.Options options(List<String> flags) {
        int unit = GoParityTest.unit(flags);
        MaatPacker.Options o = MaatPacker.Options.of(unit)
                .withVersion(MaatFormat.JUMP_VERSION)
                .withLimits(MaatFormat.jumpNearMost(unit), MaatFormat.JUMP_MOST,
                        MaatFormat.JUMP_RUN_MOST);
        int refill = 0;
        int weight = 0;
        for (String flag : flags) {
            int value = Integer.parseInt(flag.substring(2));
            switch (flag.substring(0, 2)) {
                case "-m" -> o = o.withReach(value);
                case "-r" -> o = o.withLoop(value);
                case "-d" -> o = o.withDepth(value);
                case "-f" -> refill = value;
                case "-w" -> weight = value;
                default -> { }
            }
        }
        return weight > 0 ? o.withWeight(weight, refill, o.reach()) : o;
    }

    /** Every input of GoParityTest at every set of FLAGS, made once. */
    static synchronized List<Jump> files() throws IOException, InterruptedException {
        if (files == null) {
            List<Jump> out = new ArrayList<>();
            for (byte[] input : GoParityTest.inputs()) {
                for (List<String> flags : FLAGS) {
                    int unit = GoParityTest.unit(flags);
                    byte[] padded = Arrays.copyOf(input, (input.length + unit - 1) / unit * unit);
                    int loop = flags.stream().filter(flag -> flag.startsWith("-r"))
                            .mapToInt(flag -> Integer.parseInt(flag.substring(2)))
                            .findFirst().orElse(-1);
                    if (loop >= padded.length / unit) {
                        continue;
                    }
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    output.writeBytes(padded);
                    int passes = loop < 0 ? 1 : 3;
                    for (int pass = 1; pass < passes; pass++) {
                        output.write(padded, loop * unit, padded.length - loop * unit);
                    }
                    out.add(new Jump(input.length + " bytes " + flags, input, flags,
                            pack(input, flags), passes, output.toByteArray()));
                }
            }
            files = out;
        }
        return files;
    }

    /**
     * A stream of version 4 at unit size {@code unit}: a literal run of 128
     * bytes, then {@code token}, then 16 bytes of zeros where {@code pad},
     * then the end code; a header of an output of 128 bytes and one unit, a
     * ring of 256 bytes and a D of 1.
     */
    private static byte[] file(int unit, int[] token, boolean pad) {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        if (unit == 1) {
            for (int i = 0; i < 8; i++) {
                stream.write(2 * 16 + 95);  // a literal run of 16 bytes
                stream.writeBytes(new byte[16]);
            }
        } else {
            stream.write(0x01);
            stream.write(256 - 2 * (128 / unit));
            stream.writeBytes(new byte[128]);
        }
        for (int b : token) {
            stream.write(b);
        }
        if (pad) {
            stream.writeBytes(new byte[16]);
        }
        stream.writeBytes(new byte[] {0, 0, 0, 0});
        return MaatFormat.write(new MaatFormat.File(unit, 128 + unit, -1, 256 / unit, 0, 0, 1,
                MaatFormat.JUMP_VERSION, stream.toByteArray()));
    }

    /**
     * The stream of {@link #broken} at each unit size with a match of one
     * unit two units back in place of the token that breaks a rule: 129,
     * 130 or 132 bytes of zeros.
     */
    static List<byte[]> wellFormed() {
        List<byte[]> out = new ArrayList<>();
        for (int unit : new int[] {1, 2, 4}) {
            out.add(file(unit, new int[] {0xFE, 256 - 2 * unit}, false));
        }
        return out;
    }

    /**
     * Streams of version 4 that break a rule of doc/SPEC.md 3.9, each after
     * a literal run of 128 bytes: a control byte of $80; an odd control byte
     * from $81; the offset byte of a literal match below 2; at k = 1 an
     * offset byte of $01; and at k = 2 or 4 an odd control byte from 3 to
     * $7F, a byte of 0 or an odd byte behind $01, and an offset byte that is
     * not 256 - ko.
     */
    static List<byte[]> broken() {
        List<byte[]> out = new ArrayList<>();
        for (int unit : new int[] {1, 2, 4}) {
            List<int[]> tokens = new ArrayList<>(List.of(new int[] {0x80, 0xFE},
                    new int[] {0x81, 0xFE}, new int[] {0x04, 0x01}));
            if (unit == 1) {
                tokens.add(new int[] {0xFE, 0x01});
            } else {
                tokens.add(new int[] {0x03, 0xFE});
                tokens.add(new int[] {0x01, 0x00});
                tokens.add(new int[] {0x01, 0xFD});
                tokens.add(new int[] {0xFE, 0xFF});
                tokens.add(new int[] {0x04, 0xFF});
            }
            for (int[] token : tokens) {
                out.add(file(unit, token, true));
            }
        }
        return out;
    }
}
