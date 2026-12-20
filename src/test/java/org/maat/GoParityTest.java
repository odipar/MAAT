package org.maat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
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
        return out;
    }

    /**
     * Flags that reach every branch of the parse: the units, reaches, caps,
     * loops, the plain parse, D of 1 and 2 beside the default of 6, and the
     * defaults, k = 2 and a ring of 256 bytes.
     */
    static final List<List<String>> FLAGS = List.of(List.of(),
            List.of("-k1", "-m32768"), List.of("-k2", "-m16384"), List.of("-k4", "-m8192"),
            List.of("-k1", "-m256", "-p16", "-t3"), List.of("-k2", "-m128", "-p16", "-t3"),
            List.of("-k4", "-m64", "-p8", "-t2"), List.of("-k1", "-plain", "-m512"),
            List.of("-k1", "-m64", "-r10"), List.of("-k2", "-m4096", "-r0"),
            List.of("-k4", "-m32", "-p16", "-t3", "-r3"),
            List.of("-k1", "-d1", "-m64", "-r10"), List.of("-k2", "-d2", "-p16", "-t3"));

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
                if (loops && units <= 10) {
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
}
