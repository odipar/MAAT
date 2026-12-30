package org.maat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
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
            "^\\| \\[MAAT_rows\\.S\\]\\([^)]*\\) \\| (\\d+) \\| (\\d+) \\| (\\d+) B \\| (\\d+) B \\|"
            + " (\\d+) B \\| (\\d+) B \\|");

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
                    assertEquals(Integer.parseInt(row.group(4 + unit)),
                            assembled("MAAT_rows.S", unit, "MAAT_REFILL equ " + refill
                                    + "\nMAAT_STRIDE equ " + stride + "\nMAAT_ADDED equ 0\n"),
                            "k = " + unit + ", a refill of " + refill + ", a stride of "
                                    + stride + ", without the added match");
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

    /** The code sizes README.md lists for a unit of 1 byte, a row a version. */
    @Test
    void everyDecoderIsTheSizeReadmeMdRecords() throws IOException, InterruptedException {
        Matcher row = Pattern.compile("(?m)^\\| \\**(\\d)\\** \\|.*\\| \\[(MAAT_\\w+\\.S)\\]"
                + "\\(68k/\\2\\) \\| ([\\d,]+) \\|").matcher(Files.readString(Path.of("README.md")));
        List<Integer> versions = new ArrayList<>();
        while (row.find()) {
            int version = Integer.parseInt(row.group(1));
            versions.add(version);
            assertEquals(count(row.group(3)),
                    assembled(row.group(2), 1, version == 3 || version == 4 ? 6 : 1),
                    row.group(2) + " of version " + version);
        }
        assertEquals(List.of(5, 4, 3, 1), versions);
    }

    /**
     * The graph of README.md: in each of its two panels the bars are to one
     * scale, and the savings of the text are those of its last row against its
     * first one.
     */
    @Test
    void theGraphOfReadmeMdIsToScale() throws IOException {
        Matcher bar = Pattern.compile("<path class=\"\\w+\" d=\"M(\\d+) \\d+h([\\d.]+)a4 4 .*\"/>\n"
                + "<text[^>]*>([\\d,]+)</text>").matcher(Files.readString(Path.of("doc/ten-tunes.svg")));
        Map<String, List<Integer>> panels = new TreeMap<>();
        Map<String, Double> scales = new TreeMap<>();
        while (bar.find()) {
            int value = count(bar.group(3));
            double wide = Double.parseDouble(bar.group(2)) + 4;
            double scale = scales.computeIfAbsent(bar.group(1), at -> wide / value);
            assertEquals(value * scale, wide, 0.11, "the bar of " + bar.group(3));
            panels.computeIfAbsent(bar.group(1), at -> new ArrayList<>()).add(value);
        }
        String readme = Files.readString(Path.of("README.md")).replaceAll("\\s+", " ");
        List<String> units = List.of(" less memory than with [ST4]", " fewer cycles. With one unit for both");
        assertEquals(units.size(), panels.size(), "the panels of the graph");
        int panel = 0;
        for (List<Integer> values : panels.values()) {
            assertEquals(5, values.size(), "the rows of the graph");
            long saved = Math.round(100 - 100.0 * values.getLast() / values.getFirst());
            assertTrue(readme.contains(saved + "%" + units.get(panel++)), "README.md lacks " + saved + "%");
            for (int value : List.of(values.getFirst(), values.getLast())) {
                assertTrue(readme.contains(String.format(Locale.ROOT, "%,d ", value)),
                        "the text of the graph lacks " + value);
            }
        }
    }

    private static int count(String figure) {
        return Integer.parseInt(figure.replace(",", ""));
    }

    /**
     * doc/decoders.md records where a state for two rings a page needs more
     * bytes than one for one ring a page: at the depths of some tables, and
     * for one column at each depth with a short ring, or at the lowest depths.
     */
    @Test
    void theDepthsWhereTwoRingsNeedMoreAreThoseDecodersMdRecords() throws IOException {
        Matcher said = Pattern.compile("From two columns on, a table with a D of at most (\\d+) needs"
                + " at most the bytes of one ring a page at the same N\\. Some tables with a D of"
                + " (\\d+) to (\\d+) need more\\. So does one column with a ring of at most (\\d+)"
                + " bytes: (\\d+) bytes in place of (\\d+) at D = 0 and a ring of (\\d+) bytes\\."
                + " With a longer ring one column needs more only at a D of at most (\\d+)\\.").matcher(
                Files.readString(Path.of("doc/decoders.md")).replaceAll("\\s+", " "));
        assertTrue(said.find(), "doc/decoders.md has another sentence");
        int[] of = IntStream.rangeClosed(1, 8).map(i -> Integer.parseInt(said.group(i))).toArray();
        int least = 256;
        int most = -1;
        int alone = -1;
        for (int refill : new int[] {16, 32}) {
            for (int width : new int[] {1, 2, 4}) {
                int period = refill / width;
                assertEquals(of[4], RowFile.stateBytes(1, 0, period, of[6], RowFile.PAIR_MOST));
                assertEquals(of[5], RowFile.stateBytes(1, 0, period, of[6], RowFile.RING_MOST));
                for (int ring = 2 * refill; ring <= RowFile.PAIR_MOST; ring += refill) {
                    for (int depth = 0; depth <= 255; depth++) {
                        boolean more = RowFile.stateBytes(1, depth, period, ring, RowFile.PAIR_MOST)
                                > RowFile.stateBytes(1, depth, period, ring, RowFile.RING_MOST);
                        assertTrue(more || ring > of[3], "one column, a ring of " + ring
                                + " and a D of " + depth);
                        if (more && ring > of[3]) {
                            alone = Math.max(alone, depth);
                        }
                    }
                    for (int columns = 2; columns <= 256; columns++) {
                        for (int depth = 0; depth <= 255; depth++) {
                            if (RowFile.stateBytes(columns, depth, period, ring, RowFile.PAIR_MOST)
                                    > RowFile.stateBytes(columns, depth, period, ring,
                                            RowFile.RING_MOST)) {
                                least = Math.min(least, depth);
                                most = Math.max(most, depth);
                            }
                        }
                    }
                }
            }
        }
        assertEquals(of[0] + 1, of[1], "the depths of the sentence");
        assertEquals(of[1], least, "the least depth that needs more");
        assertEquals(of[2], most, "the deepest that needs more");
        assertEquals(of[7], alone, "the deepest at which one column with a longer ring needs more");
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
        assertEquals(version, Help.version(),
                "go/internal/help/version.txt is the release of -version");
    }

    /** The packers and the decoders have different terms, so each source is in one list. */
    @Test
    void everySourceIsInOneListOfLicense() throws IOException {
        String text = Files.readString(Path.of("LICENSE"));
        int second = text.indexOf("2. THE DECOMPRESSORS");
        List<String> lists = List.of(text.substring(0, second),
                text.substring(second, text.indexOf("Attribution")));
        for (String folder : List.of("68k", "src/main/java/org/maat", "go/maat",
                "csharp/src/Maat")) {
            List<Path> sources;
            try (Stream<Path> files = Files.list(Path.of(folder))) {
                sources = files.filter(file -> file.toString().matches(".*\\.(S|java|go|cs)")
                        && !file.toString().endsWith("_test.go")).toList();
            }
            assertFalse(sources.isEmpty(), folder);
            for (Path source : sources) {
                // LICENSE has a Java source by its class.
                String name = "/" + source.getFileName().toString().replace(".java", "");
                assertEquals(1, lists.stream().filter(list -> Arrays.stream(list.split("[\\s(),]+"))
                        .anyMatch(word -> ("/" + word).endsWith(name))).count(),
                        "lists of LICENSE with " + source);
            }
        }
    }
}
