package org.maat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The figures of the documents against a build: every size doc/decoders.md
 * records is the size rmac assembles. bin/suite requires rmac, so this does
 * not skip there.
 */
final class ConsistencyTest {

    private static final Pattern ROW = Pattern.compile(
            "^\\| \\[(MAAT\\w*\\.S)\\]\\([^)]*\\) \\| (\\d+) \\| (\\d+) B \\| (\\d+) B \\| (\\d+) B \\|");

    private static final Pattern READER = Pattern.compile(
            "^\\| \\[MAAT_rows\\.S\\]\\([^)]*\\) \\| (\\d+) \\| (\\d+) \\| (\\d+) B \\| (\\d+) B \\|");

    /**
     * The bytes of 68k/{@code name} at {@code unit}, built at MAAT_DEPTH
     * {@code depth}; at 1 MAAT_DEPTH is left unset, as its default is 1.
     */
    static int assembled(String name, int unit, int depth)
            throws IOException, InterruptedException {
        return assembled(name, unit, depth == 1 ? "" : "MAAT_DEPTH equ " + depth + "\n");
    }

    /** The bytes of 68k/{@code name} at {@code unit}, behind the lines of {@code set}. */
    private static int assembled(String name, int unit, String set)
            throws IOException, InterruptedException {
        Path work = Files.createTempDirectory("maat");
        Path source = work.resolve("t.s");
        Path binary = work.resolve("t.bin");
        Files.writeString(source, "MAAT_UNIT equ " + unit + "\n" + set
                + "        include \"" + name + "\"\n");
        Process process = new ProcessBuilder("rmac", "-m68000", "-fr", "+o3",
                "-i" + Path.of("68k").toAbsolutePath(), "-o", binary.toString(),
                source.toString()).redirectErrorStream(true).start();
        String said = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), said);
        return (int) Files.size(binary);
    }

    @Test
    void everyDecoderIsTheSizeDecodersMdRecords() throws IOException, InterruptedException {
        List<String> rows = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("doc/decoders.md"))) {
            Matcher row = ROW.matcher(line);
            if (row.find()) {
                int depth = Integer.parseInt(row.group(2));
                rows.add(row.group(1) + " " + depth);
                for (int i = 0; i < 3; i++) {
                    int unit = new int[] {1, 2, 4}[i];
                    assertEquals(Integer.parseInt(row.group(3 + i)),
                            assembled(row.group(1), unit, depth),
                            row.group(1) + " at k = " + unit + ", MAAT_DEPTH " + depth);
                }
            }
        }
        assertEquals(List.of("MAAT.S 1", "MAAT.S 6", "MAAT_wrap.S 1", "MAAT_wrap.S 6",
                "MAAT_ring.S 1", "MAAT_ring.S 6", "MAAT_fast.S 6"), rows);
    }

    /** The sizes of the reader of version 5, at each refill, stride and width of a value. */
    @Test
    void theReaderIsTheSizeDecodersMdRecords() throws IOException, InterruptedException {
        List<List<Integer>> builds = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("doc/decoders.md"))) {
            Matcher row = READER.matcher(line);
            if (row.find()) {
                int refill = Integer.parseInt(row.group(1));
                int stride = Integer.parseInt(row.group(2));
                builds.add(List.of(refill, stride));
                for (int unit : new int[] {1, 2}) {
                    for (int width : new int[] {1, 2, 4}) {
                        assertEquals(Integer.parseInt(row.group(2 + unit)),
                                assembled("MAAT_rows.S", unit, "MAAT_REFILL equ " + refill
                                        + "\nMAAT_WIDTH equ " + width + "\nMAAT_STRIDE equ "
                                        + stride + "\n"),
                                "k = " + unit + ", a refill of " + refill + ", a stride of "
                                        + stride + ", a width of " + width);
                    }
                }
            }
        }
        assertEquals(List.of(List.of(16, 256), List.of(32, 256), List.of(16, 128),
                List.of(32, 128)), builds);
        String line = String.format("MAAT_ROWS_SIGNATURE equ $%08X+MAAT_UNIT",
                MaatFormat.signatureOf(0, RowFile.VERSION));
        assertTrue(Files.readString(Path.of("68k/MAAT_rows.S")).contains(line),
                "MAAT_rows.S lacks " + line);
    }

    /**
     * Each decoder defines the signature of version 1 for a build of
     * MAAT_DEPTH 1, and of version 3 for a build of a MAAT_DEPTH above 1.
     */
    @Test
    void theSignatureOfEveryDecoderIsTheFormatsSignature() throws IOException {
        for (String name : List.of("MAAT.S", "MAAT_wrap.S", "MAAT_ring.S")) {
            String text = Files.readString(Path.of("68k", name));
            for (int depth : new int[] {1, 2}) {
                String line = String.format("MAAT_SIGNATURE  equ     $%08X+MAAT_UNIT",
                        MaatFormat.signature(0, depth));
                assertTrue(text.contains(line), name + " lacks " + line);
            }
        }
    }

    /**
     * The newest release RELEASES.md lists against the version
     * release/publish.sh reads: the pom names the release being cut, so a
     * release published and left out of RELEASES.md fails here.
     */
    @Test
    void theNewestReleaseListedIsThePomVersion() throws IOException {
        Matcher pom = Pattern.compile("<artifactId>maat</artifactId>\\s*"
                + "<version>([^<]+)</version>").matcher(Files.readString(Path.of("pom.xml")));
        assertTrue(pom.find(), "pom.xml does not name a version for maat");
        String version = pom.group(1).replace("-SNAPSHOT", "");
        Matcher newest = Pattern.compile("^### go/v(\\S+), ", Pattern.MULTILINE)
                .matcher(Files.readString(Path.of("doc/RELEASES.md")));
        assertTrue(newest.find(), "RELEASES.md does not list a release");
        assertEquals(version, newest.group(1), "the pom's version and the newest release listed");
    }
}
