package org.maat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;

/**
 * The tools as processes. An error ends the process of a tool, so the tests
 * of an error start the Java tools as processes too.
 */
final class Tools {

    /** What a process returned, and its text on standard error. */
    record Ran(int status, String said) {}

    /** A command line that ends in an error. */
    record Wrong(String tool, List<String> flags, byte[] input) {}

    private Tools() {}

    /** Runs {@code command} with {@code input} on standard input. */
    static Ran run(List<String> command, byte[] input) throws IOException, InterruptedException {
        Process ran = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try (var stdin = ran.getOutputStream()) {
            stdin.write(input);
        } catch (IOException e) {
            // the process ended before it read the whole input
        }
        String said = new String(ran.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Ran(ran.waitFor(), said.replace("\r\n", "\n"));
    }

    /** The flags that print the help or the release. */
    static final List<String> PRINTING =
            List.of("-help", "-h", "--help", "-version", "--version");

    /** What {@code command} prints on standard output with {@code flag}, and exits with 0. */
    static String printed(List<String> command, String flag)
            throws IOException, InterruptedException {
        List<String> argv = new ArrayList<>(command);
        argv.add(flag);
        Process ran = new ProcessBuilder(argv).start();
        ran.getOutputStream().close();
        String said = new String(ran.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (ran.waitFor() != 0) {
            throw new IllegalStateException(argv + " exits with " + ran.exitValue());
        }
        return said;
    }

    /** The command that starts a Java tool. */
    static List<String> java(String tool) {
        return List.of("java", "-cp", "target/classes",
                tool.equals("maat") ? "org.maat.Maat" : "org.maat.Dmaat", "-silent");
    }

    /** Runs the Java tool of {@code wrong}. */
    static Ran java(Wrong wrong) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(java(wrong.tool()));
        command.addAll(wrong.flags());
        return run(command, wrong.input());
    }

    /**
     * The shell command that runs {@code command} as on a full disk: with
     * /dev/full as its output, a device of Linux, or else with a limit of 100
     * blocks on the size of a file. On Linux .NET does not start with that
     * limit, because it makes a larger file in memory.
     */
    static List<String> onAFullDisk(String command) throws IOException {
        if (Files.exists(Path.of("/dev/full"))) {
            return List.of("sh", "-c", "exec " + command + " > /dev/full");
        }
        Path out = Files.createTempFile("maat", ".out");
        out.toFile().deleteOnExit();
        return List.of("sh", "-c",
                "trap '' XFSZ; ulimit -f 100; exec " + command + " > '" + out + "'");
    }

    /** An input whose output is longer than that limit. */
    static byte[] large(String tool) {
        byte[] random = new byte[300_000];
        new Random(1).nextBytes(random);
        return tool.equals("maat") ? random
                : MaatPacker.pack(random, new MaatPacker.Options(1, 256, 0, 0, -1, false, false))
                        .file();
    }

    /** Numbers that are too large, a table that is, and files with a wrong size. */
    static List<Wrong> wrong() {
        byte[] input = new byte[400];
        new Random(1).nextBytes(input);
        byte[] loop = RowPacker.pack(new byte[][] {input},
                RowPacker.Options.DEFAULT.at(1, 64, 16, 3)).file();
        byte[] letters = new byte[200_000];
        Random random = new Random(2);
        for (int i = 0; i < letters.length; i++) {
            letters[i] = (byte) ('A' + random.nextInt(4));
        }
        return List.of(
                // wrong flags, and a file name
                new Wrong("maat", List.of("-zz"), input),
                new Wrong("maat", List.of("-p16"), input),
                new Wrong("maat", List.of("-k3"), input),
                new Wrong("maat", List.of("-c300"), input),
                new Wrong("maat", List.of("file"), input),
                new Wrong("dmaat", List.of("-r0"), input),
                new Wrong("dmaat", List.of("file"), input),
                // a product of 32 bits
                new Wrong("maat", List.of("-k4", "-f16", "-m1073741856"), input),
                new Wrong("maat", List.of("-c2", "-k2", "-r2147483647"), input),
                // a number of more than 32 bits
                new Wrong("maat", List.of("-m2147483648"), input),
                // switches for a short longest row: outside their range, without
                // a number, for rows that are not whole, and without -c
                new Wrong("maat", List.of("-c2", "-extra1001"), input),
                new Wrong("maat", List.of("-c2", "-busy1,1000001"), input),
                new Wrong("maat", List.of("-c2", "-busy1,,2"), input),
                new Wrong("maat", List.of("-c2", "-w3"), input),
                new Wrong("maat", List.of("-c16", "-w4"), input),
                new Wrong("maat", List.of("-c2", "-w4", "-r6"), input),
                new Wrong("maat", List.of("-extra0"), input),
                new Wrong("maat", List.of("-busy5"), input),
                new Wrong("maat", List.of("-w2"), input),
                // more columns than an array has entries
                new Wrong("maat", List.of("-c2147483647"), new byte[0]),
                // a table of 1,800,209,001 entries
                new Wrong("maat", List.of("-k1", "-p60000", "-t9000"), letters),
                // an output of more than 2,147,483,647 bytes
                new Wrong("dmaat", List.of("-r7000000"), loop),
                // an O of 0, of $80000000 in versions 1 to 5, and of 3 at k = 2
                new Wrong("dmaat", List.of(), HexFormat.of().parseHex(
                        "4d41030100000000ffffffff000100000000000100000000")),
                new Wrong("dmaat", List.of(), HexFormat.of().parseHex(
                        "4d41030180000000ffffffff000100000000000100000000")),
                new Wrong("dmaat", List.of(), HexFormat.of().parseHex(
                        "4d41030200000003ffffffff000100000000000100000000")),
                new Wrong("dmaat", List.of(), HexFormat.of().parseHex(
                        "4d41050180000000ffffffff01000010000100000000001861411f00000000")),
                // O is 2,147,483,647, and the stream has 7 bytes
                new Wrong("dmaat", List.of(), HexFormat.of().parseHex(
                        "4d4105017fffffffffffffff01000010000100000000001861411f00000000")));
    }
}
