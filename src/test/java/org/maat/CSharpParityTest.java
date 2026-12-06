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
 * The C# tree against this one, byte for byte, on the inputs and the flags
 * of GoParityTest and the flags of D = 1 and 2 below: one input and one
 * set of flags pack to one file in either tree, and the two unpackers
 * write the same output. bin/suite requires dotnet, so this does not skip
 * there.
 */
final class CSharpParityTest {

    /** The flags of GoParityTest, and a D of 1 and of 2. */
    static final List<List<String>> FLAGS = flags();

    private static List<List<String>> flags() {
        List<List<String>> out = new ArrayList<>(GoParityTest.FLAGS);
        out.add(List.of("-k1", "-d1"));
        out.add(List.of("-k1", "-d2"));
        out.add(List.of("-k2", "-m128", "-p16", "-t3", "-d2"));
        out.add(List.of("-k4", "-m64", "-p8", "-t2", "-d1"));
        out.add(List.of("-k1", "-m64", "-r10", "-d2"));
        out.add(List.of("-k4", "-m32", "-p16", "-t3", "-r3", "-d1"));
        return out;
    }

    private static Path built = Path.of(".");

    @BeforeAll
    static void buildTheCSharpTools() throws IOException, InterruptedException {
        Path into = Files.createTempDirectory("maat-cs");
        Process build = new ProcessBuilder("dotnet", "build", "Maat.slnx", "-c", "Release",
                "-o", into.toString())
                .directory(Path.of("csharp").toFile()).redirectErrorStream(true).start();
        byte[] said = build.getInputStream().readAllBytes();
        assertEquals(0, build.waitFor(), "dotnet build: " + new String(said));
        built = into;
    }

    private static byte[] cs(String tool, byte[] input, List<String> flags)
            throws IOException, InterruptedException {
        List<String> argv = new ArrayList<>();
        argv.add("dotnet");
        argv.add(built.resolve(tool + ".dll").toString());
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

    private static String[] argv(List<String> flags) {
        List<String> all = new ArrayList<>();
        all.add("-silent");
        all.addAll(flags);
        return all.toArray(new String[0]);
    }

    @Test
    void everyInputPacksAndUnpacksTheSameInBothTrees() throws Exception {
        for (byte[] input : GoParityTest.inputs()) {
            for (List<String> flags : FLAGS) {
                int unit = Integer.parseInt(flags.get(0).substring(2));
                boolean loops = flags.stream().anyMatch(flag -> flag.startsWith("-r"));
                int units = (input.length + unit - 1) / unit;
                if (loops && units <= 10) {
                    continue;
                }
                byte[] mine = java(() -> Maat.main(argv(flags)), input);
                assertTrue(mine.length > 0, flags + " packs to a file");
                assertArrayEquals(mine, cs("maat", input, flags),
                        input.length + " bytes " + flags + ": the two trees pack the same");
                List<String> play = loops ? List.of("-r3") : List.of();
                assertArrayEquals(java(() -> Dmaat.main(argv(play)), mine),
                        cs("dmaat", mine, play),
                        input.length + " bytes " + flags + ": the two trees unpack the same");
            }
        }
    }
}
