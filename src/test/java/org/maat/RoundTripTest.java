package org.maat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The packer against the reference decoder, at every unit, reach, cap and
 * loop the inputs here cover. The packer reads every file back before it
 * returns it, so a pack that returns is a round trip; these tests check the
 * figures around it and the file against MaatFormat.read.
 */
final class RoundTripTest {

    static List<byte[]> inputs() {
        Random random = new Random(11);
        List<byte[]> out = new ArrayList<>();
        out.add(new byte[] {42});
        out.add(new byte[] {1, 2, 3, 4, 5, 6, 7});
        byte[] flat = new byte[700];
        Arrays.fill(flat, (byte) 0x33);
        out.add(flat);
        byte[] noise = new byte[900];
        random.nextBytes(noise);
        out.add(noise);
        byte[] column = new byte[2500];
        for (int i = 0; i < column.length; i++) {
            column[i] = (byte) (new int[] {0, 7, 7, 12, 3}[(i / 11) % 5] + (i / 300) % 4);
        }
        out.add(column);
        byte[] far = new byte[6000];
        random.nextBytes(far);
        for (int i = 2100; i < far.length; i++) {
            if (random.nextInt(10) < 8) {
                far[i] = far[i - (i / 37 % 2 == 0 ? 300 : 2000)];
            }
        }
        out.add(far);
        out.add(phrases(random));
        return out;
    }

    /**
     * Four patterns of eight values, each repeated over three bytes, in
     * three bars of four patterns, in an order of sixteen bars: a call of a
     * bar contains the calls of its patterns.
     */
    static byte[] phrases(Random random) {
        byte[][] patterns = new byte[4][24];
        for (byte[] pattern : patterns) {
            for (int i = 0; i < pattern.length; i++) {
                pattern[i] = (byte) (i == 0 ? random.nextInt(256)
                        : pattern[i - 1] + (i % 3 == 0 ? random.nextInt(5) : 0));
            }
        }
        int[][] bars = {{0, 1, 0, 2}, {0, 1, 3, 2}, {3, 3, 1, 2}};
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int bar : new int[] {0, 0, 1, 0, 2, 0, 1, 0, 0, 1, 2, 2, 0, 1, 0, 0}) {
            for (int pattern : bars[bar]) {
                out.writeBytes(patterns[pattern]);
            }
        }
        return out.toByteArray();
    }

    @Test
    void everyInputReadsBackAtEveryUnitReachAndCap() {
        for (byte[] input : inputs()) {
            for (int unit : new int[] {1, 2, 4}) {
                for (int reach : new int[] {16, 64, 1024, MaatFormat.reachMost(unit)}) {
                    for (int cap : new int[] {0, 2, 3, 5}) {
                        MaatPacker.Options options = MaatPacker.Options.of(unit)
                                .withReach(reach).withCap(cap == 0 ? 0 : 16, cap);
                        MaatPacker.Result result = MaatPacker.pack(input, options);
                        MaatFormat.File file = MaatFormat.read(result.file());
                        assertEquals(Units.paddedLength(input.length, unit), file.size());
                        assertArrayEquals(Arrays.copyOf(input, file.size()),
                                MaatDecoder.decode(file, 1));
                        assertTrue(result.mostReads() <= cap);
                    }
                }
            }
        }
    }

    @Test
    void copiesAndCallsCostLessThanThePlainParse() {
        for (byte[] input : inputs()) {
            for (int unit : new int[] {1, 2, 4}) {
                MaatPacker.Options options = MaatPacker.Options.of(unit).withReach(64)
                        .withCap(16, 3);
                int full = MaatPacker.pack(input, options).stream();
                int plain = MaatPacker.pack(input, options.plain()).stream();
                assertTrue(full <= plain, full + " bytes against " + plain);
            }
        }
    }

    @Test
    void aLoopReadsBackForThreePasses() {
        for (byte[] input : inputs()) {
            for (int unit : new int[] {1, 2, 4}) {
                int units = (input.length + unit - 1) / unit;
                for (int loop : new int[] {0, units / 2, units - 1}) {
                    MaatPacker.Options options = MaatPacker.Options.of(unit).withReach(32)
                            .withCap(8, 2).withLoop(loop);
                    MaatPacker.Result result = MaatPacker.pack(input, options);
                    MaatFormat.File file = MaatFormat.read(result.file());
                    byte[] padded = Arrays.copyOf(input, file.size());
                    byte[] body = Arrays.copyOfRange(padded, loop * unit, padded.length);
                    byte[] want = Arrays.copyOf(padded, padded.length + 2 * body.length);
                    System.arraycopy(body, 0, want, padded.length, body.length);
                    System.arraycopy(body, 0, want, padded.length + body.length, body.length);
                    assertArrayEquals(want, MaatDecoder.decode(file, 3));
                    assertEquals(units - loop <= 32, result.loopUnits() > 0);
                    assertEquals(units - loop > 32, file.rewind() >= 0);
                }
            }
        }
    }

    @Test
    void aStreamThatKeepsTheCapIsTheStreamWithoutIt() {
        for (byte[] input : inputs()) {
            for (int unit : new int[] {1, 2, 4}) {
                MaatPacker.Options free = MaatPacker.Options.of(unit).withReach(64);
                MaatPacker.Result plain = MaatPacker.pack(input, free);
                MaatPacker.Result capped = MaatPacker.pack(input, free.withCap(16, 16));
                MaatFormat.File file = MaatFormat.read(capped.file());
                assertArrayEquals(MaatFormat.read(plain.file()).stream(), file.stream());
                assertEquals(16, file.cap());
                assertEquals(16, file.period());
            }
        }
    }

    @Test
    void aCapThatNoParseKeepsIsAnError() {
        byte[] noise = new byte[300];
        new Random(5).nextBytes(noise);
        // 64 literals a token at most, and one token a period of 100
        assertThrows(IllegalArgumentException.class, () -> MaatPacker.pack(noise,
                MaatPacker.Options.of(1).withCap(100, 1)));
    }

    @Test
    void theHeaderReadsBackAndAWrongOneIsAnError() {
        MaatFormat.File file = new MaatFormat.File(2, 8, 4, 100, 16, 3, new byte[] {0, 0, 0, 0});
        byte[] bytes = MaatFormat.write(file);
        assertEquals(0x4D410102, MaatFormat.longAt(bytes, 0));
        MaatFormat.File back = MaatFormat.read(bytes);
        assertEquals(file.unit(), back.unit());
        assertEquals(file.rewind(), back.rewind());
        assertEquals(file.reach(), back.reach());
        assertEquals(file.cap(), back.cap());
        byte[] wrong = bytes.clone();
        wrong[2] = 4;
        assertThrows(IllegalArgumentException.class, () -> MaatFormat.read(wrong));
        byte[] odd = bytes.clone();
        odd[7] = 9;
        assertThrows(IllegalArgumentException.class, () -> MaatFormat.read(odd));
        assertThrows(IllegalArgumentException.class, () -> MaatFormat.read(new byte[10]));
        byte[] flatWithD = bytes.clone();
        flatWithD[19] = 2;
        assertThrows(IllegalArgumentException.class, () -> MaatFormat.read(flatWithD));
    }

    @Test
    void aFileOfDAbove1IsVersion3AndAFileOfD1IsVersion1() {
        byte[] stream = {0, 0, 0, 0};
        byte[] deep = MaatFormat.write(new MaatFormat.File(1, 4, -1, 100, 0, 0, 3, stream));
        assertEquals(0x4D410301, MaatFormat.longAt(deep, 0));
        assertEquals(3, MaatFormat.wordAt(deep, 18));
        assertEquals(3, MaatFormat.read(deep).depth());
        assertEquals(MaatFormat.VERSION, MaatFormat.read(deep).version());
        byte[] folded = MaatFormat.write(new MaatFormat.File(1, 4, -1, 100, 0, 0, 1,
                MaatFormat.VERSION, stream));
        assertEquals(1, MaatFormat.wordAt(folded, 18));
        assertEquals(MaatFormat.VERSION, MaatFormat.read(folded).version());
        byte[] nest = deep.clone();
        nest[2] = MaatFormat.NEST_VERSION;
        assertEquals(MaatFormat.NEST_VERSION, MaatFormat.read(nest).version());
        assertEquals(3, MaatFormat.read(nest).depth());
        byte[] flat = MaatFormat.write(new MaatFormat.File(1, 4, -1, 100, 0, 0, 1, stream));
        assertEquals(0x4D410101, MaatFormat.longAt(flat, 0));
        assertEquals(0, MaatFormat.wordAt(flat, 18));
        assertEquals(1, MaatFormat.read(flat).depth());
        byte[] none = deep.clone();
        none[19] = 0;
        assertThrows(IllegalArgumentException.class, () -> MaatFormat.read(none));
    }

    /**
     * The stream of the example of doc/SPEC.md 3.5, two calls open at once
     * at version 2, and one at version 3.
     */
    static final byte[] NESTED = {(byte) 0x81, 'A', 'B', 2, (byte) 0xFE,
        0, 5, 0, 9, 0, 6, 0, 10, 0, 0, 0, 0};

    @Test
    void theExampleOfTheSpecificationReadsAtVersion2AndAtVersion3() {
        byte[] want = "ABABABABABABAB".getBytes();
        int[][] cases = {{MaatFormat.NEST_VERSION, 2, 2}, {MaatFormat.VERSION, 1, 1},
            {MaatFormat.VERSION, 2, 1}};
        for (int[] c : cases) {
            MaatFormat.File file = new MaatFormat.File(1, 14, -1, 256, 0, 0, c[1], c[0], NESTED);
            assertArrayEquals(want, MaatDecoder.decode(file, 1));
            MaatDecoder decoder = new MaatDecoder(NESTED, 1, 256, c[1], c[0]);
            decoder.refill(14);
            assertEquals(c[2], decoder.deepest());
        }
        assertEquals(1, MaatDecoder.frames(NESTED, 1));
        MaatFormat.File one = new MaatFormat.File(1, 14, -1, 256, 0, 0, 1,
                MaatFormat.NEST_VERSION, NESTED);
        assertThrows(IllegalStateException.class, () -> MaatDecoder.decode(one, 1));
    }

    @Test
    void everyInputReadsBackAtEveryD() {
        int deepest = 1;
        for (byte[] input : inputs()) {
            for (int unit : new int[] {1, 2, 4}) {
                for (int depth : new int[] {1, 2, 6}) {
                    MaatPacker.Options options = MaatPacker.Options.of(unit).withReach(16)
                            .withCap(16, 3).withDepth(depth);
                    MaatPacker.Result result = MaatPacker.pack(input, options);
                    MaatFormat.File file = MaatFormat.read(result.file());
                    assertEquals(result.depth(), file.depth());
                    assertTrue(file.depth() <= depth);
                    assertEquals(file.version(), result.file()[2]);
                    assertTrue(file.version() == MaatFormat.VERSION || file.depth() == 1);
                    assertArrayEquals(Arrays.copyOf(input, file.size()),
                            MaatDecoder.decode(file, 1));
                    assertTrue(result.mostReads() <= 3);
                    deepest = Math.max(deepest, file.depth());
                }
            }
        }
        assertTrue(deepest > 2, "no input packs with calls more than 2 deep");
    }

    @Test
    void theReferenceDecoderRejectsABrokenStream() {
        // each stream breaks one rule of doc/SPEC.md 5
        byte[][] broken = {
            {(byte) 0x80, 1, 0, 0},                 // a literal, then the end code cut short
            {1, (byte) 0xFF, 0, 0, 0, 0},           // a match before the first byte
            {(byte) 0x80, 1, 1, 0, 0, 0, 0, 0, 0, 0}, // a match with the reserved word 0
            {0, 0, 0, 1, 0, 0, 0, 0},               // a span of zero with a reserved word
            {(byte) 0x80, 1, 0, 1, 0, 3, 0, 0, 0, 0}, // a call whose span runs past it
        };
        for (byte[] stream : broken) {
            MaatDecoder decoder = new MaatDecoder(stream, 1, 256);
            assertThrows(IllegalStateException.class, () -> {
                decoder.refill(1);
                decoder.refill(1);
                decoder.refill(1);
            });
        }
        MaatDecoder wide = new MaatDecoder(new byte[] {(byte) 0x81, 1, 0, 0}, 2, 256);
        assertThrows(IllegalStateException.class, () -> wide.refill(1));
        for (byte[] file : brokenEnds()) {
            assertThrows(IllegalStateException.class,
                    () -> MaatDecoder.decode(MaatFormat.read(file), 1));
        }
    }

    /** Files that break a rule of doc/SPEC.md 5 where the output ends. */
    static List<byte[]> brokenEnds() {
        return Stream.of(
                // rule 6: a loop token after 2 of 8 bytes
                "4d41030100000008ffffffff01000000000000018141420000fffe",
                // rule 1: a w of 5 with m = 0
                "4d41030100000002ffffffff010000000000000181414200000005",
                // rule 4: an offset of 2 bytes, and M is 1
                "4d41030100000002ffffffff00010000000000018141420000fffe",
                // rule 4: an offset of 3 bytes after 2 bytes
                "4d41030100000002ffffffff01000000000000018141420000fffd",
                // rule 5: the end code in a span
                "4d41030100000006ffffffff010000000000000184c0000000000005000900000000",
                // rule 6: a match that writes 2 bytes behind O
                "4d41030100000004ffffffff010000000000000181414204fe00000000")
                .map(HexFormat.of()::parseHex).toList();
    }

    /**
     * The first pass ends inside a period, and the loop token is a token of
     * that period (doc/SPEC.md 6): a decoder that refills a period at a time
     * reads at most the cap.
     */
    @Test
    void theLoopTokenCountsUnderTheCap() {
        byte[] input = "acbbbcadddaad".getBytes(StandardCharsets.US_ASCII);
        MaatFormat.File file = MaatFormat.read(MaatPacker.pack(input,
                new MaatPacker.Options(1, 32, 8, 3, 0, true, true, MaatPacker.DEPTH)).file());
        MaatDecoder decoder = new MaatDecoder(file.stream(), 1, 32, file.depth(), file.version());
        for (int at = 0; at < input.length; at += 8) {
            decoder.refill(8);
            assertTrue(decoder.reads() <= 3, decoder.reads() + " tokens from byte " + at);
        }
    }
}
