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
            "^\\| \\[(MAAT\\w*\\.S)\\]\\([^)]*\\) \\| (\\d+) B \\| (\\d+) B \\| (\\d+) B \\|");

    static int assembled(String name, int unit) throws IOException, InterruptedException {
        Path work = Files.createTempDirectory("maat");
        Path source = work.resolve("t.s");
        Path binary = work.resolve("t.bin");
        Files.writeString(source, "MAAT_UNIT equ " + unit + "\n        include \"" + name + "\"\n");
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
                rows.add(row.group(1));
                for (int i = 0; i < 3; i++) {
                    int unit = new int[] {1, 2, 4}[i];
                    assertEquals(Integer.parseInt(row.group(2 + i)), assembled(row.group(1), unit),
                            row.group(1) + " at k = " + unit);
                }
            }
        }
        assertEquals(List.of("MAAT.S", "MAAT_wrap.S", "MAAT_ring.S"), rows);
    }

    @Test
    void theSignatureOfEveryDecoderIsTheFormatsSignature() throws IOException {
        for (String name : List.of("MAAT_wrap.S", "MAAT_ring.S")) {
            String text = Files.readString(Path.of("68k", name));
            String line = String.format("MAAT_SIGNATURE  equ     $%08X+MAAT_UNIT",
                    MaatFormat.signature(0, 1));
            assertTrue(text.contains(line), name + " lacks " + line);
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
