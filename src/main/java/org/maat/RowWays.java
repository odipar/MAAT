package org.maat;

import java.util.ArrayList;
import java.util.List;

/**
 * The ways from the units of a refill of a section, along its plan, for a
 * refill that is written with a limit for its cycles. go/maat/rowbelow.go has
 * the same ones.
 */
final class RowWays {

    /** The cycles in which two ways of a unit differ. */
    private static final int GRAIN = 8;

    /** The grains that are apart, 6144 cycles. */
    private static final int GRAINS = 768;

    /**
     * A way from a unit to the end of its refill: the cycles it uses in the
     * refill, its price up to the end of the column, its first token, where
     * that token ends, and the calls open at once in it.
     */
    record Way(int within, long price, RowParser.Choice token, int next, int fresh, int deep) {}

    /** A way that is tried, or the cheapest one of a grain so far. */
    private static final class Found {
        int within;
        long price = RowParser.NEVER;
        int kind;
        int n;
        int off;
        int add;
        int next;
        int fresh;
        int deep;

        Way way() {
            return new Way(within, price, new RowParser.Choice(kind, n, off, add), next, fresh, deep);
        }
    }

    private final RowCost cost;
    private final int weight;
    private final RowParser.Column l;
    private final RowParser.Plan p;
    private final int turn;  // the refill
    private final int first; // its first unit

    /** By unit of the refill, from the fewest cycles to the least price. */
    private final List<List<Way>> at = new ArrayList<>();

    /** The cheapest ways from the unit in hand, by their cycles. */
    private final Found[] grain = new Found[GRAINS];

    private final Found v = new Found(); // that is tried

    RowWays(RowCost cost, int weight, RowParser.Column l, RowParser.Plan p, int turn) {
        this.cost = cost;
        this.weight = weight;
        this.l = l;
        this.p = p;
        this.turn = turn;
        first = turn * cost.refill;
        for (int q = 0; q <= cost.refill; q++) {
            at.add(new ArrayList<>());
        }
        for (int k = 0; k < GRAINS; k++) {
            grain[k] = new Found();
        }
    }

    /** Keeps the way tried where it is the cheapest of its grain. */
    private void put(int within, long price) {
        Found best = grain[Math.min(within / GRAIN, GRAINS - 1)];
        if (price < best.price || (price == best.price && within < best.within)) {
            best.within = within;
            best.price = price;
            best.kind = v.kind;
            best.n = v.n;
            best.off = v.off;
            best.add = v.add;
            best.next = v.next;
            best.fresh = v.fresh;
            best.deep = v.deep;
        }
    }

    /** Puts the token tried in front of the ways from the unit where it ends. */
    private void place() {
        if (l.over(v.next, v.fresh)) {
            put(v.within, v.price);
        } else if (cost.turnAt(v.next, v.fresh) != turn) {
            put(v.within, v.price + p.value[v.fresh][v.next]);
        } else {
            for (Way behind : at.get(v.next - first)) {
                put(v.within + behind.within(), v.price + behind.price());
            }
        }
    }

    /** Tries a token at a unit, at every length from {@code from} to {@code to}. */
    void span(int q, int fresh, int kind, int off, int add, int from, int to) {
        int more = cost.more(kind, off);
        int bytes = kind == RowCost.LITERALS ? weight * cost.unit : 0;
        v.kind = kind;
        v.off = off;
        v.add = add;
        v.deep = 0;
        for (v.n = from; v.n <= to; v.n++) {
            v.within = cost.step(q, fresh, kind, v.n, off, add);
            v.price = (long) weight * cost.size(kind, v.n) + v.within;
            v.next = cost.next;
            v.fresh = cost.fresh;
            boolean inside = cost.turnAt(v.next, v.fresh) == turn;
            if (!inside) {
                v.within = cost.cyclesTo(turn, q, fresh, kind, v.n, off, add);
            }
            place();
            for (int path = Math.min(cost.path(q + v.n, off), to - v.n); path > 0; path--) {
                v.n++;
                v.next++;
                v.within += inside ? more : 0;
                v.price += more + bytes;
                place();
            }
        }
    }

    /** Tries a call to the {@code span} bytes from token {@code called} on. */
    void call(int within, long price, int span, int called, int next, int fresh, int deep) {
        v.within = within;
        v.price = price;
        v.kind = RowCost.CALL;
        v.n = span;
        v.off = called;
        v.add = 0;
        v.next = next;
        v.fresh = fresh;
        v.deep = deep;
        place();
    }

    /**
     * The one way from unit q where the section ends or the refills end.
     * {@code ending} is the cycles behind the last unit of the section.
     */
    void ends(int q, int fresh, int ending) {
        boolean over = l.over(q, fresh);
        at.get(q - first).add(new Way(over ? 0 : ending, over ? 0 : p.value[fresh][q],
                RowParser.Choice.NONE, q, fresh, 0));
    }

    /**
     * Keeps the ways tried as those from unit q, but for the ones that are
     * longer than a cheaper one.
     */
    void keep(int q) {
        long low = RowParser.NEVER;
        for (Found way : grain) {
            if (way.price < low) {
                low = way.price;
                at.get(q - first).add(way.way());
            }
            way.price = RowParser.NEVER;
        }
    }

    /**
     * The cheapest way from unit q that is at most {@code room} cycles, or the
     * shortest one.
     */
    Way below(int q, int room) {
        List<Way> all = at.get(q - first);
        Way best = all.getFirst();
        for (Way way : all) {
            if (way.within() <= room) {
                best = way;
            }
        }
        return best;
    }
}
