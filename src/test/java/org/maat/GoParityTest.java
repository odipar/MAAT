package org.maat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The Go tree against this one, byte for byte: one input and one set of
 * flags pack to one file in either tree, and the two unpackers write the
 * same output. The program, the ties it breaks and the order the
 * pass forward reads its candidates in are the same in both. bin/suite
 * requires go, so this does not skip there.
 */
final class GoParityTest {

    private static Path built = Path.of(".");

    /** Inputs with runs, short matches and long ones, and the stream of a tune column. */
    static List<byte[]> inputs() throws IOException {
        List<byte[]> out = new ArrayList<>();
        for (String named : List.of("README.md", "doc/SPEC.md", "68k/MAAT_wrap.S",
                "src/main/java/org/maat/MaatParser.java")) {
            out.add(Files.readAllBytes(Path.of(named)));
        }
        out.addAll(RoundTripTest.inputs());
        // under the last of FLAGS a call was open at the rewind point
        out.add("AAAAAAAABBBBBBBBCCCCCCCC123456AAAAAAAABBBBBBBBCCCCCCCCuvwxyz"
                .getBytes(StandardCharsets.US_ASCII));
        return out;
    }

    /** Whether the loop point of {@code flags} is in an input of {@code units}. */
    static boolean loopFits(List<String> flags, int units) {
        return flags.stream().filter(flag -> flag.startsWith("-r"))
                .allMatch(flag -> units > Math.max(10, Integer.parseInt(flag.substring(2))));
    }

    /**
     * Flags that reach every branch of the parse: the units, reaches, caps,
     * loops, the plain parse, D of 1 and 2 beside the default of 6, the
     * defaults, k = 2 and a ring of 256 bytes, and version 4 at each unit,
     * through rings of 256 and 120 bytes, by loop token and by rewind.
     */
    static final List<List<String>> FLAGS = List.of(List.of(),
            List.of("-k1", "-m32768"), List.of("-k2", "-m16384"), List.of("-k4", "-m8192"),
            List.of("-k1", "-m256", "-p16", "-t3"), List.of("-k2", "-m128", "-p16", "-t3"),
            List.of("-k4", "-m64", "-p8", "-t2"), List.of("-k1", "-plain", "-m512"),
            List.of("-k1", "-m64", "-r10"), List.of("-k2", "-m4096", "-r0"),
            List.of("-k4", "-m32", "-p16", "-t3", "-r3"),
            List.of("-k1", "-d1", "-m64", "-r10"), List.of("-k2", "-d2", "-p16", "-t3"),
            List.of("-f16"), List.of("-k1", "-f32", "-r10"), List.of("-k4", "-m30", "-f8"),
            List.of("-k2", "-m60", "-f15", "-d1", "-r0"), List.of("-k2", "-f16", "-plain"),
            List.of("-k1", "-m5", "-d1", "-f16", "-r54"));

    @BeforeAll
    static void buildTheGoTools() throws IOException, InterruptedException {
        Path into = Files.createTempDirectory("maat-go");
        for (String tool : List.of("maat", "dmaat")) {
            Process build = new ProcessBuilder("go", "build", "-o",
                    into.resolve(tool).toString(), "./cmd/" + tool)
                    .directory(Path.of("go").toFile()).redirectErrorStream(true).start();
            byte[] said = build.getInputStream().readAllBytes();
            assertEquals(0, build.waitFor(), "go build " + tool + ": " + new String(said));
        }
        built = into;
    }

    private static byte[] go(String tool, byte[] input, List<String> flags)
            throws IOException, InterruptedException {
        List<String> argv = new ArrayList<>();
        argv.add(built.resolve(tool).toString());
        argv.add("-silent");
        argv.addAll(flags);
        Process ran = new ProcessBuilder(argv).start();
        ran.getOutputStream().write(input);
        ran.getOutputStream().close();
        byte[] out = ran.getInputStream().readAllBytes();
        assertEquals(0, ran.waitFor(), tool + " " + flags + " exits 0");
        return out;
    }

    private static byte[] java(Runnable tool, byte[] input) {
        InputStream stdin = System.in;
        PrintStream stdout = System.out;
        ByteArrayOutputStream caught = new ByteArrayOutputStream();
        try {
            System.setIn(new ByteArrayInputStream(input));
            System.setOut(new PrintStream(caught, true));
            tool.run();
        } finally {
            System.setIn(stdin);
            System.setOut(stdout);
        }
        return caught.toByteArray();
    }

    /** The unit size of a set of flags: its -k, or the default. */
    static int unit(List<String> flags) {
        return flags.stream().filter(flag -> flag.startsWith("-k"))
                .mapToInt(flag -> Integer.parseInt(flag.substring(2))).findFirst()
                .orElse(Maat.UNIT);
    }

    private static String[] argv(List<String> flags) {
        List<String> all = new ArrayList<>();
        all.add("-silent");
        all.addAll(flags);
        return all.toArray(new String[0]);
    }

    @Test
    void everyInputPacksAndUnpacksTheSameInBothTrees() throws Exception {
        for (byte[] input : inputs()) {
            for (List<String> flags : FLAGS) {
                int unit = unit(flags);
                boolean loops = flags.stream().anyMatch(flag -> flag.startsWith("-r"));
                int units = (input.length + unit - 1) / unit;
                if (!loopFits(flags, units)) {
                    continue;
                }
                byte[] mine = java(() -> Maat.main(argv(flags)), input);
                assertTrue(mine.length > 0, flags + " packs to a file");
                assertArrayEquals(mine, go("maat", input, flags),
                        input.length + " bytes " + flags + ": the two trees pack the same");
                List<String> play = loops ? List.of("-r3") : List.of();
                assertArrayEquals(java(() -> Dmaat.main(argv(play)), mine),
                        go("dmaat", mine, play),
                        input.length + " bytes " + flags + ": the two trees unpack the same");
            }
        }
    }

    /**
     * Command lines, and files with a wrong size, that end in an error: both
     * trees print the same line and exit with the same code.
     */
    @Test
    void everyErrorIsTheSameInBothTrees() throws Exception {
        for (Tools.Wrong wrong : Tools.wrong()) {
            List<String> command = new ArrayList<>(
                    List.of(built.resolve(wrong.tool()).toString(), "-silent"));
            command.addAll(wrong.flags());
            assertEquals(Tools.java(wrong), Tools.run(command, wrong.input()),
                    wrong.tool() + " " + wrong.flags());
        }
    }

    @Test
    void theHelpAndTheReleaseAreTheSameInBothTrees() throws Exception {
        for (String tool : List.of("maat", "dmaat")) {
            for (String flag : Tools.PRINTING) {
                String said = Tools.printed(Tools.java(tool), flag);
                assertEquals(said, Tools.printed(List.of(built.resolve(tool).toString()), flag),
                        tool + " " + flag);
                assertTrue(said.startsWith(flag.contains("version")
                        ? tool + " " + Help.version() + "\n" : "Usage: " + tool + " "), said);
            }
        }
    }

    /** The exit status of {@code tool} on {@code input}. */
    private static int status(String tool, byte[] input) throws IOException, InterruptedException {
        Process ran = new ProcessBuilder(List.of(built.resolve(tool).toString(), "-silent")).start();
        ran.getOutputStream().write(input);
        ran.getOutputStream().close();
        ran.getInputStream().readAllBytes();
        ran.getErrorStream().readAllBytes();
        return ran.waitFor();
    }

    /** Each file of version 4 of the Go packer, packed again in this tree to the same bytes. */
    @Test
    void everyFileOfVersion4PacksTheSameInBothTrees() throws Exception {
        for (JumpFiles.Jump jump : JumpFiles.files()) {
            assertArrayEquals(jump.file(),
                    MaatPacker.pack(jump.input(), JumpFiles.options(jump.flags())).file(),
                    jump.name() + ": the two trees pack the same");
        }
    }

    /**
     * Files of version 4 from the Go packer: both
     * trees unpack each to the input and the repeats of its loop section,
     * and reject each stream that breaks a rule of doc/SPEC.md 3.9.
     */
    @Test
    void everyFileOfVersion4UnpacksTheSameInBothTrees() throws Exception {
        for (JumpFiles.Jump jump : JumpFiles.files()) {
            List<String> play = List.of("-r" + jump.passes());
            byte[] mine = java(() -> Dmaat.main(argv(play)), jump.file());
            assertArrayEquals(jump.output(), mine, jump.name() + ": this tree unpacks the input");
            assertArrayEquals(mine, go("dmaat", jump.file(), play),
                    jump.name() + ": the two trees unpack the same");
        }
        for (byte[] file : JumpFiles.wellFormed()) {
            assertEquals(file[3] + 128, MaatDecoder.decode(MaatFormat.read(file), 1).length);
            assertEquals(0, status("dmaat", file), "the Go tree reads a well-formed stream");
        }
        for (byte[] file : JumpFiles.broken()) {
            String token = String.format("$%02X $%02X at k = %d", file[20 + (file[3] == 1 ? 136 : 130)],
                    file[21 + (file[3] == 1 ? 136 : 130)], file[3]);
            assertThrows(IllegalStateException.class,
                    () -> MaatDecoder.decode(MaatFormat.read(file), 1), token);
            assertNotEquals(0, status("dmaat", file), "the Go tree rejects " + token);
        }
        for (byte[] file : RoundTripTest.brokenEnds()) {
            assertNotEquals(0, status("dmaat", file), "the Go tree rejects a broken end");
        }
    }

    /**
     * Tables of version 5: both trees pack each to one file, which both unpack
     * to one output, and both reject each file that breaks a rule of
     * doc/SPEC.md 9.6.
     */
    @Test
    void everyFileOfVersion5IsTheSameInBothTrees() throws Exception {
        for (RowFiles.Table table : RowFiles.tables()) {
            List<String> flags = table.flags();
            byte[] mine = java(() -> Maat.main(argv(flags)), table.input());
            assertTrue(RowFile.isRows(mine), flags + " packs to a file of version 5");
            assertArrayEquals(mine, go("maat", table.input(), flags),
                    flags + ": the two trees pack the same");
            boolean loops = flags.stream().anyMatch(flag -> flag.startsWith("-r"));
            List<String> play = loops ? List.of("-r3") : List.of();
            assertArrayEquals(java(() -> Dmaat.main(argv(play)), mine), go("dmaat", mine, play),
                    flags + ": the two trees unpack the same");
        }
        for (RowFiles.Made made : RowFiles.wellFormed()) {
            assertArrayEquals(RowDecoder.decode(RowFile.read(made.file()), 1)[0],
                    go("dmaat", made.file(), List.of()), made.name());
        }
        for (RowFiles.Made made : RowFiles.broken()) {
            assertNotEquals(0, status("dmaat", made.file()),
                    "the Go tree rejects " + made.name());
        }
    }
}
