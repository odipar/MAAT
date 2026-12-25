package org.maat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The program against every parse of a short input. A search over every
 * sequence of literal runs, repeats and matches at every offset finds the
 * fewest bytes, and the plain parse, which leaves copies and calls out, writes
 * that many and four for the end code.
 */
final class ParserTest {

    /** The fewest bytes of units [at, n) of {@code input}, with {@code begun} tokens begun in the period of at. */
    private static long least(int[] input, int at, int begun, int unit, int reach,
                              int period, int cap) {
        int n = input.length;
        if (at == n) {
            return 0;
        }
        if (cap > 0 && begun == cap) {
            return MaatParser.INF;
        }
        long best = MaatParser.INF;
        int edge = cap > 0 ? (at / period + 1) * period : Integer.MAX_VALUE;
        for (int len = 1; len <= Math.min(MaatFormat.runMost(unit), n - at); len++) {
            best = Math.min(best, MaatFormat.runHead(unit) + len * unit
                    + least(input, at + len, at + len < edge ? begun + 1 : 0, unit, reach,
                            period, cap));
        }
        for (int offset = 1; offset <= Math.min(reach, at); offset++) {
            int len = 0;
            while (at + len < n && len < MaatFormat.MATCH_MOST
                    && input[at + len] == input[at + len - offset]) {
                len++;
                int cost = unit == 1 && offset == 1 && len <= MaatFormat.RUN_MOST ? 1
                        : offset <= MaatFormat.NEAR_MOST ? 2 : 4;
                best = Math.min(best, cost + least(input, at + len,
                        at + len < edge ? begun + 1 : 0, unit, reach, period, cap));
            }
        }
        return best;
    }

    @Test
    void theProgramFindsTheFewestBytes() {
        Random random = new Random(3);
        for (int round = 0; round < 60; round++) {
            int unit = new int[] {1, 2, 4}[round % 3];
            int n = 4 + random.nextInt(7);
            int[] units = new int[n];
            for (int i = 0; i < n; i++) {
                units[i] = random.nextInt(3);
            }
            byte[] data = Units.join(units, 0, n, unit);
            int cap = round % 2 == 0 ? 0 : 2;
            int period = 4;
            int reach = 1 + random.nextInt(5);
            MaatPacker.Options options = new MaatPacker.Options(unit, reach,
                    cap == 0 ? 0 : period, cap, -1, false, false);
            long least = least(units, 0, 0, unit, reach, period, cap);
            assertEquals(least + 4, MaatPacker.pack(data, options).stream(),
                    "round " + round);
        }
    }
}
