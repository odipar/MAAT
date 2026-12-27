package org.maat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Version 5: the packer against the reference decoder at both unit sizes and
 * refills, and the decoder on files that break one rule of doc/SPEC.md 9.6
 * each.
 */
final class RowPackerTest {

    private static final RowPacker.Options DEFAULT = RowPacker.Options.DEFAULT;

    /** A column padded to a whole unit, and its loop again for the passes behind the first. */
    private static byte[] played(byte[] column, int unit, int loop, int passes) {
        int size = Units.paddedLength(column.length, unit);
        byte[] out = Arrays.copyOf(column, size + (passes - 1) * (loop < 0 ? 0 : size - loop));
        for (int i = size; i < out.length; i++) {
            out[i] = out[i - (size - loop)];
        }
        return out;
    }

    /**
     * Tables of so many columns and bytes, each without a loop and with loops
     * from the points behind: loops longer than the ring, and loops that fit
     * in it, which the packer writes many times.
     */
    @Test
    void everyTableReadsBack() {
        Random random = new Random(7);
        for (int[] shape : new int[][] {{1, 1, 0}, {1, 700, 0, 350, 698}, {3, 95, 0}, {17, 300, 0},
            {5, 1201, 400}}) {
            byte[][] table = RowFiles.columns(RowFiles.table(random, shape[0], shape[1]), shape[0]);
            for (int unit : new int[] {1, 2}) {
                for (int refill : new int[] {16, 32}) {
                    int ring = refill * (2 + random.nextInt(256 / refill - 1));
                    reads(table, DEFAULT.at(unit, ring, refill, -1)
                            .withPlain(random.nextInt(4) == 0));
                    for (int i = 2; i < shape.length; i++) {
                        reads(table, DEFAULT.at(unit, ring, refill, shape[i]));
                    }
                }
            }
        }
    }

    private static void reads(byte[][] table, RowPacker.Options o) {
        RowPacker.Result packed = RowPacker.pack(table, o);
        RowFile file = RowFile.read(packed.file());
        assertTrue(RowFile.isRows(packed.file()), "the signature of version 5");
        assertEquals(o.unit(), file.unit());
        assertEquals(Units.paddedLength(table[0].length, o.unit()), file.size());
        assertEquals(o.loop(), file.loop());
        assertEquals(o.ring(), file.ring());
        assertEquals(o.refill(), file.refill());
        assertEquals(table.length, file.columns());
        assertEquals(packed.depth(), file.depth());
        assertEquals(packed.file().length, 20 + 4 * table.length + packed.stream());
        assertEquals(o.plain() ? 0 : packed.calls(), packed.calls(), "calls at -plain");
        int passes = o.loop() < 0 ? 1 : 3;
        byte[][] out = RowDecoder.decode(file, passes);
        int deepest = 0;
        for (int j = 0; j < table.length; j++) {
            assertArrayEquals(played(table[j], o.unit(), o.loop(), passes), out[j],
                    "column " + j + " at " + o);
            RowDecoder decoder = new RowDecoder(file, j);
            decoder.next(out[j].length);
            deepest = Math.max(deepest, decoder.deepest());
        }
        assertTrue(deepest <= file.depth(), deepest + " frames open at a D of " + file.depth());
    }

    /** The price the parse minimises: the bytes of the streams at the weight, and the cycles. */
    private static long price(RowPacker.Result packed) {
        return (long) RowPacker.WEIGHT * packed.stream() + packed.cycles();
    }

    /**
     * The packer selects the ring length of the least price from 64 bytes on,
     * and calls lower the price.
     */
    @Test
    void theRingLengthIsTheOneOfTheLeastPrice() {
        Random random = new Random(9);
        for (int refill : new int[] {16, 32}) {
            byte[][] table = RowFiles.columns(RowFiles.table(random, 6, 800), 6);
            RowPacker.Options plain = DEFAULT.withPlain(true);
            RowPacker.Result selected = RowPacker.pack(table, plain.at(1, 0, refill, -1));
            for (int ring = 64; ring <= 256; ring += refill) {
                long price = price(RowPacker.pack(table, plain.at(1, ring, refill, -1)));
                assertTrue(ring < selected.ring() ? price > price(selected)
                        : price >= price(selected), "a ring of " + ring + " against "
                        + selected.ring());
            }
            RowPacker.Result calls = RowPacker.pack(table, DEFAULT.at(1, 0, refill, -1));
            assertEquals(selected.ring(), calls.ring());
            assertTrue(calls.calls() > 0 && price(calls) < price(selected), "calls lower the price");
        }
    }

    /**
     * Two rings a page: a ring of up to 128 bytes has the cycles of that
     * reader, which are more, a longer one packs to the same file, and the
     * bytes of the state lead to a short ring for many columns of a few rows.
     * A long table whose rows never repeat keeps a long ring, where the file
     * is smaller by more than the state is larger.
     */
    @Test
    void aShortRingIsOneOfTwoInAPage() {
        Random random = new Random(29);
        byte[][] table = RowFiles.columns(RowFiles.table(random, 5, 700), 5);
        for (int unit = 1; unit <= 2; unit++) {
            for (int ring : new int[] {64, 96, 128, 160, 256}) {
                RowPacker.Options o = DEFAULT.at(unit, ring, 32, -1);
                reads(table, o.withPairs(true));
                RowPacker.Result one = RowPacker.pack(table, o);
                RowPacker.Result two = RowPacker.pack(table, o.withPairs(true));
                assertEquals(256, one.stride());
                assertEquals(ring <= 128 ? 128 : 256, two.stride());
                if (ring <= 128) {
                    assertTrue(two.cycles() > one.cycles(), "the cycles at a ring of " + ring);
                } else {
                    assertArrayEquals(one.file(), two.file(), "the files at a ring of " + ring);
                }
            }
        }
        byte[][] wide = RowFiles.columns(RowFiles.table(random, 40, 64), 40);
        assertTrue(RowPacker.pack(wide, DEFAULT.at(1, 0, 32, -1).withPairs(true)).ring() <= 128,
                "40 columns of 64 rows");
        byte[][] single = new byte[5][8192];
        for (byte[] column : single) {
            for (int i = 0; i < column.length; i++) {
                column[i] = (byte) random.nextInt(8);
            }
        }
        RowPacker.Result result = RowPacker.pack(single, DEFAULT.at(1, 0, 32, -1).withPairs(true));
        assertEquals(0, result.calls());
        assertTrue(result.ring() > 128, "5 columns without a repeat, a ring of " + result.ring());
    }

    /**
     * The options for a short longest row: the streams are at most so many
     * thousandths longer than without them, the longest row is at most as
     * long, and the file has the columns in the order of the result. Without
     * the cycles of a caller that is the order of the table.
     */
    @Test
    void theLongestRowIsShorter() {
        Random random = new Random(31);
        int shorter = 0;
        for (int i = 0; i < 24; i++) {
            int columns = 1 + random.nextInt(20);
            int width = 1 << random.nextInt(3);
            int rows = 1 + random.nextInt(300);
            byte[][] table = RowFiles.columns(RowFiles.table(random, columns, rows * width),
                    columns);
            int unit = 1 + i % 2;
            int row = Math.max(unit, width); // a loop begins at a row and at a unit
            int loop = i % 3 == 0 ? random.nextInt(rows) * width / row * row : -1;
            RowPacker.Options o = DEFAULT.at(unit, 0, 16 << (i >> 1 & 1), loop)
                    .withPairs(i % 5 == 1).withWidth(width);
            int[] busy = i % 4 == 0 ? null : new int[rows]; // of no cycles, to compare the rows
            int extra = new int[] {0, 5, 10, 100}[random.nextInt(4)];
            RowPacker.Result free = RowPacker.pack(table, o);
            RowPacker.Result packed = RowPacker.pack(table, o.withExtra(extra, busy));
            assertTrue(packed.stream() * 1000L <= free.stream() * (1000L + extra),
                    packed.stream() + " bytes for " + free.stream() + " at " + extra);
            assertTrue(packed.longest() <= free.longest(), "the longest row");
            shorter += packed.longest() < free.longest() ? 1 : 0;
            byte[][] out = RowDecoder.decode(RowFile.read(packed.file()), 1);
            for (int turn = 0; turn < columns; turn++) {
                int j = busy == null ? turn : packed.order()[turn];
                assertArrayEquals(played(table[j], unit, -1, 1), out[turn], "place " + turn);
            }
        }
        assertTrue(shorter >= 8, shorter + " of 24 tables have a shorter longest row");
    }

    /** Sizes of the state against those of 68k/test/emu/test_maat_rows.py. */
    @Test
    void theStateHasTheSizeOfTheRig() {
        int[][] sizes = {
            {1, 0, 16, 32, 256, 302}, {25, 3, 32, 192, 256, 6606}, {33, 4, 32, 256, 256, 10586},
            {40, 255, 8, 64, 256, 95072}, {1, 0, 16, 32, 128, 398}, {25, 3, 32, 64, 128, 3470},
            {25, 3, 32, 96, 128, 3878}, {25, 3, 32, 128, 128, 4628}, {33, 4, 32, 96, 128, 5370},
            {40, 2, 8, 96, 128, 6904}, {40, 255, 8, 128, 128, 90110}};
        for (int[] c : sizes) {
            assertEquals(c[5], RowFile.stateBytes(c[0], c[1], c[2], c[3], c[4]),
                    Arrays.toString(c));
        }
    }

    /**
     * Of the calls at a unit to one place the cheapest is kept, and a call at
     * the next unit is separate.
     */
    @Test
    void theCallsAtAUnitAreTheCheapestToEachPlace() {
        RowParser.Calls calls = new RowParser.Calls(2);
        calls.begin(0); // unit 0
        calls.add(4, 30); // to unit 2
        calls.add(2, 25); // to unit 1
        calls.add(4, 20);
        calls.begin(2); // unit 1
        calls.add(4, 10);
        calls.begin(5);
        assertEquals(3, calls.count);
        long[][] value = {{0, 100, 50}, {0, 0, 0}};
        long[] least = {70, 1000, 60, 1000, 1000};
        for (int at = 0; at < least.length; at++) {
            assertEquals(least[at], calls.least(at, 1000, value), "unit " + at / 2.0);
        }
    }

    @Test
    void anOptionOutsideItsRangeIsAnError() {
        byte[][] table = {new byte[10], new byte[10]};
        for (RowPacker.Options o : new RowPacker.Options[] {DEFAULT.at(4, 0, 16, -1),
            DEFAULT.at(1, 0, 8, -1), DEFAULT.at(1, 16, 16, -1), DEFAULT.at(1, 40, 16, -1),
            DEFAULT.at(1, 272, 16, -1), DEFAULT.at(1, 48, 32, -1), DEFAULT.at(1, 0, 16, 10),
            DEFAULT.at(1, 0, 16, -2), DEFAULT.at(2, 0, 16, 3), DEFAULT.withDepth(0),
            DEFAULT.withDepth(256), DEFAULT.withWidth(0), DEFAULT.withWidth(3),
            DEFAULT.withExtra(-1, null), DEFAULT.withExtra(1001, null),
            DEFAULT.withExtra(0, new int[0]), DEFAULT.withExtra(0, new int[9]),
            DEFAULT.withWidth(4), DEFAULT.at(1, 0, 16, 3).withWidth(2),
            DEFAULT.withWidth(2).withExtra(0, new int[] {0, 0, -1, 0, 0}),
            DEFAULT.withWidth(2).withExtra(0, new int[] {0, 0, 1_000_001, 0, 0})}) {
            assertThrows(IllegalArgumentException.class, () -> RowPacker.pack(table, o),
                    o.toString());
        }
        for (byte[][] wrong : new byte[][][] {{}, {{}}, {{1}, {1, 2}}, new byte[257][1]}) {
            assertThrows(IllegalArgumentException.class, () -> RowPacker.pack(wrong, DEFAULT),
                    wrong.length + " columns");
        }
    }

    @Test
    void aFileThatBreaksARuleIsAnError() {
        for (RowFiles.Made made : RowFiles.wellFormed()) {
            RowFile file = RowFile.read(made.file());
            assertEquals(file.size(), RowDecoder.decode(file, 1)[0].length, made.name());
        }
        for (RowFiles.Made made : RowFiles.broken()) {
            String said = String.valueOf(assertThrows(RuntimeException.class,
                    () -> RowDecoder.decode(RowFile.read(made.file()), 1), made.name())
                    .getMessage());
            assertTrue(said.contains(made.reason()), made.name() + ": " + said);
        }
        byte[] ends = RowFiles.wellFormed().get(0).file();
        assertThrows(IllegalArgumentException.class, () -> RowDecoder.decode(RowFile.read(ends), 2),
                "a second pass of a table that ends");
    }

    /**
     * The output of each token of doc/SPEC.md 9.3 behind 32 bytes, 100 to 131.
     * The loops of the last file meet after 1.6 thousand million bytes, and a
     * reader finds in a few passes that they write the same.
     */
    @Test
    @Timeout(20)
    void everyTokenWritesItsUnits() {
        int[][] behind = {{131, 131, 131}, {101}, {100, 101, 102}, {131, 131, 131}, {100, 101, 102},
            {7, 7, 7}, {7, 101, 102}, {116, 117, 118}, {116, 117, 118}, {100, 101, 102},
            {130, 131, 130, 131}, {102, 103}, {100, 101, 102}, {130, 131, 130, 131}, {100, 101, 102},
            {7, 8, 7, 8, 7, 8}, {7, 8, 102, 103}, {100, 101, 102}, {100, 101, 102}, {100, 101, 102},
            {131, 131, 131}, {193, 255}, {66, 1}, {258 & 0xFF, 131, 130, 131}, {65, 65, 65}};
        int which = 0;
        for (RowFiles.Made made : RowFiles.wellFormed()) {
            byte[] out = RowDecoder.decode(RowFile.read(made.file()), 1)[0];
            for (int i = 0; i < behind[which].length; i++) {
                assertEquals(behind[which][i], out[32 + i] & 0xFF, made.name() + ", byte " + i);
            }
            which++;
        }
        assertEquals(behind.length, which);
    }
}
