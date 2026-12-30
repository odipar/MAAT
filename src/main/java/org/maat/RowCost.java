package org.maat;

/**
 * The cycles of 68k/MAAT_rows.S, path by path: the parse of version 5 weighs
 * them with the bytes, and 68k/test/emu/test_maat_rows.py measures them. A
 * method has the name of the label it follows. go/maat/rowcost.go is the
 * same model.
 */
final class RowCost {

    /** The kinds of a token. At offset 0 the units behind a literal match's literal are a skip. */
    static final int LITERALS = 1;
    static final int MATCH = 2;
    static final int SKIP = 3;
    static final int REPEAT = 4;
    static final int LITERAL_MATCH = 5;
    static final int ADDED = 6;
    static final int CALL = 7;

    /** Between two sections, where a span ends. */
    static final int SECTION = 8;

    /** Where in its page a ring is: with one ring a page, or the first or the second one of two. */
    enum Half {
        WHOLE, FIRST, SECOND;

        /** The longest ring there, in bytes. */
        int most() {
            return this == WHOLE ? RowFile.RING_MOST : RowFile.PAIR_MOST;
        }
    }

    final int unit;
    final int refill;     // in units
    final int ring;       // in units
    final Half half;
    final boolean bytes;  // k = 1
    final boolean added;  // the reader has the added match
    private final boolean below; // a ring that ends before its page, or its half of one
    private final int near;      // the second test of a source in the ring: 0, or 8 with two rings a page

    /** By offset, the cycles of whole refills over two rounds of the ring. */
    private final int[][] rounds;

    /** The refills of the section in hand end here. */
    int last;

    /** What {@link #step} leaves: the unit where the next token is read, and 1 where a refill begins there. */
    int next;
    int fresh;

    /** The units in hand behind a refill, or -1 where the token ends in it. */
    int left;

    RowCost(int unit, int refill, int ring, Half half, boolean added) {
        this.unit = unit;
        this.refill = refill;
        this.ring = ring;
        this.half = half;
        bytes = unit == 1;
        this.added = added;
        below = ring * unit < half.most();
        near = half == Half.WHOLE ? 0 : 8;
        int turns = ring / refill;
        rounds = new int[ring][2 * turns + 1];
        for (int off = 1; off < ring; off++) {
            for (int i = 0; i < 2 * turns; i++) {
                rounds[off][i + 1] = rounds[off][i] + whole(off, i % turns * refill);
            }
        }
    }

    /**
     * The cycles of so many whole refills of a match, from the one at unit q
     * on.
     */
    private int turns(int off, int q, int whole) {
        int turns = ring / refill;
        int i = q / refill % turns;
        int[] sum = rounds[off];
        return whole / turns * sum[turns] + sum[i + whole % turns] - sum[i];
    }

    /**
     * A refill that a match in hand covers, whose first unit is at p in the
     * ring: maat_fill1, maat_fill2 and maat_match.
     */
    private int whole(int off, int p) {
        if (slow(off)) { // with a round of the ring or more in hand
            return 166 + from(p, off, ring + refill, refill);
        }
        int size = refill * unit;
        if (off * unit == 1) {
            return 228 + 3 * size + fills(p);
        }
        if (off * unit == 2) {
            return 198 + 3 * size + fills(p);
        }
        if (p >= off) {
            return 180 + 5 * size + near;
        }
        if (p - off + refill <= 0) {
            return 216 + 5 * size + far(p, refill) + near;
        }
        return 300 + 6 * size + far(p, refill) + near; // maat_match_split
    }

    /**
     * The tests of maat_fill1 and maat_fill2 for a source before the refill,
     * beside those in the ring with one ring a page.
     */
    private int fills(int p) {
        if (p > 0) {
            return near;
        }
        return switch (half) {
            case WHOLE -> 10;
            case FIRST -> 12;
            case SECOND -> 18;
        };
    }

    /**
     * The second test for a source behind the ring's first byte, of a token
     * at unit q with a budget of g. The first test finds it in the first half
     * of a page, and the second one in the second half. A token at the end of
     * a ring of a half has its address in the other half.
     */
    private int far(int q, int g) {
        boolean second = half == Half.SECOND;
        if (q % ring == 0 && g == 0 && half != Half.WHOLE && !below) {
            second = !second;
        }
        return second ? 8 : 0;
    }

    /** Whether a match in hand reads its bytes one by one, at maat_match_odd. */
    boolean slow(int off) {
        return bytes && off % 2 == 1 && off >= 3;
    }

    /** maat_cend: the path of the match in hand, by its offset. */
    private int cut(int off) {
        if (!bytes) {
            return off == 1 ? 32 : 26;
        }
        if (off <= 2) {
            return 60;
        }
        return off % 2 == 1 ? 54 : 44;
    }

    /** maat_in: n units under a budget of g. */
    private int in(int off, int n, int g) {
        if (n <= g) {
            left = -1;
            return 36 + 12 * n;
        }
        left = n - g;
        return 148 + 12 * g + cut(off);
    }

    /**
     * The place in the ring where a token writes unit q. A token read with no
     * budget left at the end of a ring that ends before its page, or before
     * its half of one, writes at that end: the address wraps in the next
     * refill.
     */
    private int at(int q, int g) {
        int p = q % ring;
        return p == 0 && g == 0 && below ? ring : p;
    }

    /** maat_low, a source behind the ring's first byte. */
    private int low(int q, int off, int n, int g) {
        int cycles = bytes ? 44 : 40;
        int end = off - q % ring; // the units up to the ring's end
        if (n <= end) {
            return cycles + 10 + in(off, n, g);
        }
        if (g <= end) {
            return cycles + 26 + in(off, n, g);
        }
        // and maat_from, for the units at the ring's first byte
        return cycles + 66 + 12 * end + near + in(off, n - end, g - end);
    }

    /** maat_from. */
    int from(int q, int off, int n, int g) {
        return at(q, g) >= off ? 20 + near + in(off, n, g)
                : 32 + far(q, g) + low(q, off, n, g);
    }

    /** maat_add. */
    private int add(int q, int off, int n, int g, int by) {
        int p = at(q, g);
        int cycles = 16 + near;
        if (p < off) {
            int end = off - p;
            cycles = (bytes ? 58 : 54) + far(q, g);
            if (n <= end) {
                cycles += 10;
            } else if (g <= end) {
                cycles += 26;
            } else {
                return cycles + 44 + 34 * end + add(q + end, off, n - end, g - end, by);
            }
        }
        if (n <= g) {
            left = -1;
            return cycles + 62 + 20 * n;
        }
        left = n - g;
        cycles += 212 + 20 * g;
        return bytes ? cycles + 54 + 6 * (off % 2) + (by < 0 ? 6 : 0) : cycles;
    }

    /**
     * The refills of a token in hand, {@code units} of it, from the refill at
     * q on, up to the token's end.
     */
    int inHand(int kind, int off, int q, int units) {
        int r = refill;
        int cycles = 0;
        if (kind == MATCH && slow(off)) {
            int whole = Math.min((units - ring) / r, (last - q) / r);
            if (whole > 0) {
                cycles = turns(off, q, whole);
                q += whole * r;
                units -= whole * r;
            }
            while (units >= r && q < last) {
                cycles += 166 + from(q, off, units, r);
                q += r;
                if (left < 0) {
                    return to(cycles, q, 0);
                }
                units -= r;
            }
        } else if (units >= r && q < last) {
            int whole = Math.min(units / r, (last - q) / r);
            if (kind == SKIP) {
                cycles = 124 * whole;
            } else if (kind == LITERALS) {
                cycles = (188 + 12 * r) * whole;
            } else {
                cycles = turns(off, q, whole);
            }
            q += whole * r;
            units -= whole * r;
        }
        if (q >= last) {
            return to(cycles, q + units, units == 0 ? 1 : 0);
        }
        if (kind == SKIP) {
            cycles += readsFirst();
        } else if (kind == LITERALS) {
            cycles += 158 + 12 * units;
        } else if (q % ring >= off) {
            cycles += 176 + 12 * units + near;
        } else if (units == 0) {
            cycles += 174 + far(q, r);
        } else {
            cycles += 194 + far(q, r) + low(q, off, units, r);
        }
        return to(cycles, q + units, units == 0 ? 1 : 0);
    }

    private int to(int cycles, int q, int begins) {
        next = q;
        fresh = begins;
        return cycles;
    }

    /** The refills of an added match in hand: maat_sum and maat_sum_odd. */
    private int addInHand(int off, int q, int units, int by) {
        int r = refill;
        boolean words = !bytes || off % 2 == 0;
        int cycles = 0;
        while (q < last) {
            if (units == 0) {
                return to(cycles + 144, q, 1);
            }
            int p = q % ring;
            if (words && units >= r) {
                if (p >= off || p + r <= off) {
                    cycles += 192 + 10 * r * unit + (p < off ? 36 + far(q, r) : 0) + near;
                    q += r;
                    units -= r;
                    continue;
                }
                cycles += 152 + far(q, r) + near;
            } else {
                cycles += 58;
            }
            cycles += 130 + add(q, off, units, r, by);
            if (left < 0) {
                return to(cycles, q + units, 0);
            }
            q += r;
            units = left;
        }
        return to(cycles, q + units, units == 0 ? 1 : 0);
    }

    /** A refill that reads a token at its first unit: maat_skip_ends. */
    int readsFirst() {
        return bytes ? 156 : 148;
    }

    /** The cycles up to the next token, behind those of the refill a token is read in. */
    private int after(int cycles, int kind, int off, int q, int n, int g) {
        return left < 0 ? to(cycles, q + n, 0) : cycles + inHand(kind, off, q + g, left);
    }

    /** maat_lowtest at an offset byte of 0. */
    private int skipped(int cycles, int q, int n, int g) {
        return n <= g ? to(cycles + (bytes ? 42 : 30), q + n, 0)
                : cycles + 148 + inHand(SKIP, 0, q + g, n - g);
    }

    /**
     * A token read at unit q: its cycles up to the read of the next token,
     * whose place it leaves in {@link #next} and {@link #fresh}.
     * {@code first} is 1 where the refill begins at q, and 0 where the token
     * is read behind another one of the same refill.
     */
    int step(int q, int first, int kind, int n, int off, int by) {
        int g = (refill - q % refill) % refill;
        if (g == 0 && first == 1) {
            g = refill;
        }
        boolean inside = at(q, g) >= off;
        int test = inside ? near : far(q, g);
        switch (kind) {
            case ADDED -> {
                int cycles = (bytes ? 134 : 94) + add(q, off, n, g, by);
                return left < 0 ? to(cycles, q + n, 0) : cycles + addInHand(off, q + g, left, by);
            }
            case SKIP -> {
                return skipped(n <= RowFile.MATCH_MOST ? 92 : bytes ? 150 : 130, q, n, g);
            }
            case MATCH -> {
                if (n > RowFile.MATCH_MOST) {
                    int cycles = (bytes ? 120 : 100) + (inside ? 36 : 0) + test;
                    return after(cycles + from(q, off, n, g), MATCH, off, q, n, g);
                }
                if (!inside) {
                    return after(94 + test + low(q, off, n, g), MATCH, off, q, n, g);
                }
                return n <= g ? to(80 + test + 12 * n, q + n, 0)
                        : 232 + test + 12 * g + cut(off) + inHand(MATCH, off, q + g, n - g);
            }
            case REPEAT -> {
                return after((added ? 118 : 100) + from(q, 1, n, g), MATCH, 1, q, n, g);
            }
            case LITERALS -> {
                int head = bytes ? 100 : !added ? 80 : refill * unit == 32 ? 92 : 88;
                return n <= g ? to(head + 32 + 12 * n, q + n, 0)
                        : head + 162 + 12 * g + inHand(LITERALS, 0, q + g, n - g);
            }
            case LITERAL_MATCH -> {
                return literal(q, n, off, g);
            }
            default -> throw new IllegalArgumentException(
                    "a call has a span, and its cycles are those of the tokens in it");
        }
    }

    /** A literal match, n units with the literal. */
    private int literal(int q, int n, int off, int g) {
        if (g == 0) { // maat_lmagain: the next refill reads it again
            return 256 + readsFirst() + step(q, 1, LITERAL_MATCH, n, off, 0);
        }
        if (n <= g) {
            if (off > 0 && (q + 1) % ring >= off) {
                return to(128 + near + 12 * n, q + n, 0);
            }
            return off == 0 ? skipped(150, q + 1, n - 1, g - 1)
                    : after(152 + far(q + 1, g - 1) + low(q + 1, off, n - 1, g - 1), MATCH, off,
                            q + 1, n - 1, g - 1);
        }
        return off == 0 ? skipped(160, q + 1, n - 1, g - 1) // maat_lmcut
                : after(130 + from(q + 1, off, n - 1, g - 1), MATCH, off, q + 1, n - 1, g - 1);
    }

    /**
     * The refill that reads a token at unit q. {@code first} is 1 where the
     * refill begins at q, and 0 where the token is read behind another one.
     */
    int turnAt(int q, int first) {
        return (q - 1 + first) / refill;
    }

    /** Whether the refills end before a token is read at unit q. */
    boolean over(int q, int first) {
        return q > last || (q == last && first == 1);
    }

    /**
     * The cycles of a token up to the end of refill i: those in a table whose
     * refills end there. A literal match without a budget is read again by
     * the next refill, and its cycles before are the first 256. {@link #next}
     * and {@link #fresh} keep their values.
     */
    int cyclesTo(int i, int q, int first, int kind, int n, int off, int by) {
        if (kind == LITERAL_MATCH && first == 0 && q == (i + 1) * refill) {
            return 256;
        }
        int end = last;
        int at = next;
        int begins = fresh;
        last = Math.min(end, (i + 1) * refill);
        int cycles = step(q, first, kind, n, off, by);
        last = end;
        next = at;
        fresh = begins;
        return cycles;
    }

    /** A call that opens a frame, with the end of its span. */
    int open() {
        return bytes ? 294 : 274;
    }

    /** A call that is the last token of a span. */
    int shared() {
        return bytes ? 142 : 122;
    }

    /**
     * The part of {@link #open} behind the span, which does not run where the
     * refills end in the span.
     */
    int unread() {
        return 98;
    }

    /** A go to, whose first token is read without a test of a span. */
    int back() {
        return bytes ? 144 : 92;
    }

    /**
     * The cycles of a call of MAAT_rows_next beside its turns of columns, in
     * a row of a period. The first row has maat_last, the last idle turn of
     * the period before, or where every row has a turn of a column
     * maat_period, from the last column to the first. Each turn has the 32 of
     * the jump to it.
     */
    int beside(int period, int row, int turns) {
        int phase = period * refill % ring;
        boolean page = ring * unit == RowFile.RING_MOST;
        int more = 78 * Math.max(0, turns - 1); // maat_more
        if (row > 0) {
            return more + (turns == 0 ? 92 : 0); // maat_idle
        }
        if (page) {
            return turns == 0 ? 120 : more + 52;
        }
        int wraps = phase + refill == ring ? 2 : 0;
        return turns == 0 ? 150 + wraps : more + 106 + wraps + (phase == 0 ? 14 : 0);
    }

    /** The cycles that a token one unit longer adds on the same path. */
    int more(int kind, int off) {
        if (kind == SKIP || (kind == LITERAL_MATCH && off == 0)) {
            return 0;
        }
        return kind == ADDED ? 20 : 12;
    }

    /**
     * The units a token that ends at unit q can add on the same path: up to
     * the end of the refill, and up to the unit whose source is the ring's
     * first. A token that ends with a refill is on a path of one length.
     */
    int path(int q, int off) {
        if (q % refill == 0) {
            return 0;
        }
        int units = refill - 1 - q % refill;
        return off == 0 ? units : Math.min(units, (off + ring - q % ring) % ring);
    }

    /** The bytes of a token. */
    int size(int kind, int n) {
        return switch (kind) {
            case LITERALS -> (bytes ? 1 : 2) + n * unit;
            case REPEAT -> 1;
            case LITERAL_MATCH, ADDED -> 2 + unit;
            case CALL -> 4;
            default -> n > RowFile.MATCH_MOST ? 4 : 2; // a match or a skip
        };
    }
}
