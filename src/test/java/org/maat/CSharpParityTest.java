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
                int unit = GoParityTest.unit(flags);
                boolean loops = flags.stream().anyMatch(flag -> flag.startsWith("-r"));
                int units = (input.length + unit - 1) / unit;
                if (!GoParityTest.loopFits(flags, units)) {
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

    @Test
    void theHelpAndTheReleaseAreTheSameInBothTrees() throws Exception {
        for (String tool : List.of("maat", "dmaat")) {
            for (String flag : Tools.PRINTING) {
                assertEquals(Tools.printed(Tools.java(tool), flag),
                        Tools.printed(List.of("dotnet", built.resolve(tool + ".dll").toString()),
                                flag), tool + " " + flag);
            }
        }
    }

    /** The exit status of {@code tool} on {@code input}. */
    private static int status(String tool, byte[] input) throws IOException, InterruptedException {
        Process ran = new ProcessBuilder(List.of("dotnet", built.resolve(tool + ".dll").toString(), "-silent")).start();
        ran.getOutputStream().write(input);
        ran.getOutputStream().close();
        ran.getInputStream().readAllBytes();
        ran.getErrorStream().readAllBytes();
        return ran.waitFor();
    }

    /**
     * Command lines, files with a wrong size, and streams that cannot be read
     * or written: both trees print the same line and exit with the same code.
     */
    @Test
    void everyErrorIsTheSameInBothTrees() throws Exception {
        for (Tools.Wrong wrong : Tools.wrong()) {
            List<String> command = new ArrayList<>(
                    List.of("dotnet", built.resolve(wrong.tool() + ".dll").toString(), "-silent"));
            command.addAll(wrong.flags());
            assertEquals(Tools.java(wrong), Tools.run(command, wrong.input()),
                    wrong.tool() + " " + wrong.flags());
        }
        for (String tool : List.of("maat", "dmaat")) {
            String command = "dotnet '" + built.resolve(tool + ".dll") + "' -silent";
            assertEquals(new Tools.Ran(2, "Error: Cannot read standard input\n"),
                    Tools.run(List.of("sh", "-c", command + " < ."), new byte[0]), tool);
            assertEquals(new Tools.Ran(2, "Error: Cannot write standard output\n"),
                    Tools.run(Tools.onAFullDisk(command), Tools.large(tool)), tool);
        }
    }

    /**
     * Files of version 4 from the Go packer: both trees unpack each to the
     * input and the repeats of its loop section, and reject each stream that
     * breaks a rule of doc/SPEC.md 3.9.
     */
    @Test
    void everyFileOfVersion4UnpacksTheSameInBothTrees() throws Exception {
        for (JumpFiles.Jump jump : JumpFiles.files()) {
            List<String> play = List.of("-r" + jump.passes());
            byte[] mine = java(() -> Dmaat.main(argv(play)), jump.file());
            assertArrayEquals(jump.output(), mine, jump.name() + ": this tree unpacks the input");
            assertArrayEquals(mine, cs("dmaat", jump.file(), play),
                    jump.name() + ": the two trees unpack the same");
        }
        for (byte[] file : JumpFiles.wellFormed()) {
            assertEquals(file[3] + 128, MaatDecoder.decode(MaatFormat.read(file), 1).length);
            assertEquals(0, status("dmaat", file), "the C# tree reads a well-formed stream");
        }
        for (byte[] file : JumpFiles.broken()) {
            String token = String.format("$%02X $%02X at k = %d", file[20 + (file[3] == 1 ? 136 : 130)],
                    file[21 + (file[3] == 1 ? 136 : 130)], file[3]);
            assertThrows(IllegalStateException.class,
                    () -> MaatDecoder.decode(MaatFormat.read(file), 1), token);
            assertNotEquals(0, status("dmaat", file), "the C# tree rejects " + token);
        }
        for (byte[] file : RoundTripTest.brokenEnds()) {
            assertNotEquals(0, status("dmaat", file), "the C# tree rejects a broken end");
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
            assertArrayEquals(mine, cs("maat", table.input(), flags),
                    flags + ": the two trees pack the same");
            boolean loops = flags.stream().anyMatch(flag -> flag.startsWith("-r"));
            List<String> play = loops ? List.of("-r3") : List.of();
            assertArrayEquals(java(() -> Dmaat.main(argv(play)), mine), cs("dmaat", mine, play),
                    flags + ": the two trees unpack the same");
        }
        for (RowFiles.Made made : RowFiles.wellFormed()) {
            assertArrayEquals(RowDecoder.decode(RowFile.read(made.file()), 1)[0],
                    cs("dmaat", made.file(), List.of()), made.name());
        }
        for (RowFiles.Made made : RowFiles.broken()) {
            assertNotEquals(0, status("dmaat", made.file()),
                    "the C# tree rejects " + made.name());
        }
    }
}
