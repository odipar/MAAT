package org.maat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The cycles of version 5 that the parse counts once for many lengths and
 * refills, against a count of each.
 */
final class RowCostTest {

    /**
     * Each unit that a token adds on its path costs the same cycles, and the
     * next token is read behind it in the same refill: every kind of token,
     * at units in every place of a ring.
     */
    @Test
    void eachUnitOfAPathAddsTheSame() {
        Random random = new Random(7);
        int added = 0;
        for (int unit = 1; unit <= 2; unit++) {
            for (int refill = 16 / unit; refill <= 32 / unit; refill *= 2) {
                for (RowCost.Half half : RowCost.Half.values()) {
                    for (int ring = 2 * refill; ring <= half.most() / unit; ring += refill) {
                        added += adds(random, new RowCost(unit, refill, ring, half, true));
                    }
                }
            }
        }
        assertTrue(added > 500_000, added + " units added");
    }

    /** 3000 tokens, each with every length on its path: the units added. */
    private static int adds(Random random, RowCost cost) {
        int[] kinds = {RowCost.LITERALS, RowCost.MATCH, RowCost.SKIP, RowCost.REPEAT,
            RowCost.LITERAL_MATCH, RowCost.ADDED};
        int refill = cost.refill;
        int ring = cost.ring;
        int added = 0;
        for (int i = 0; i < 3000; i++) {
            int kind = kinds[random.nextInt(kinds.length)];
            int off = switch (kind) {
                case RowCost.MATCH, RowCost.ADDED -> 1 + random.nextInt(ring - 1);
                case RowCost.LITERAL_MATCH -> random.nextInt(ring);
                case RowCost.REPEAT -> 1;
                default -> 0;
            };
            boolean isLong = (kind == RowCost.MATCH || kind == RowCost.SKIP)
                    && random.nextBoolean();
            int n = isLong ? RowFile.MATCH_MOST + 1 + random.nextInt(600)
                    : 2 + random.nextInt(RowFile.MATCH_MOST - 1);
            int q = random.nextInt(3 * ring);
            int fresh = q % refill == 0 ? random.nextInt(2) : 0;
            int by = 1 - 2 * random.nextInt(2);
            cost.last = random.nextInt(4) > 0 ? Integer.MAX_VALUE
                    : ((q + n) / refill + random.nextInt(3)) * refill;
            int cycles = cost.step(q, fresh, kind, n, off, by);
            int most = Math.min(cost.path(q + n, off),
                    isLong ? refill : RowFile.MATCH_MOST - n);
            if (cost.last < Integer.MAX_VALUE) {
                most = Math.min(most, cost.last + 1 - q - n);
            }
            for (int k = 1; k <= most; k++) {
                String token = "kind " + kind + ", " + n + " units and " + k + " from unit " + q
                        + " at offset " + off + ", ring " + ring + ", " + cost.half;
                assertEquals(cycles + k * cost.more(kind, off),
                        cost.step(q, fresh, kind, n + k, off, by), token);
                assertEquals(q + n + k, cost.next, token);
                assertEquals(0, cost.fresh, token);
                added++;
            }
        }
        return added;
    }

    /**
     * A match in hand that reads its bytes one by one costs its first refill
     * and the refills behind that: those with a round of the ring behind them
     * come from a table.
     */
    @Test
    void aMatchInHandIsEachOfItsRefills() {
        for (int refill = 16; refill <= 32; refill *= 2) {
            for (RowCost.Half half : RowCost.Half.values()) {
                for (int ring = 2 * refill; ring <= half.most(); ring += refill) {
                    inHand(new RowCost(1, refill, ring, half, true));
                }
            }
        }
    }

    private static void inHand(RowCost cost) {
        int refill = cost.refill;
        int ring = cost.ring;
        cost.last = Integer.MAX_VALUE;
        for (int off = 3; off < ring; off += 2) {
            for (int q = 0; q < ring; q += refill) {
                for (int units = refill; units < 2 * ring + 3 * refill; units++) {
                    int cycles = 166 + cost.from(q, off, units, refill);
                    if (cost.left >= 0) {
                        cycles += cost.inHand(RowCost.MATCH, off, q + refill, cost.left);
                    }
                    if (cycles != cost.inHand(RowCost.MATCH, off, q, units)) {
                        assertEquals(cycles, cost.inHand(RowCost.MATCH, off, q, units),
                                units + " units from unit " + q + " at offset " + off + ", ring "
                                + ring + ", refill " + refill + ", " + cost.half);
                    }
                }
            }
        }
    }
}
