package org.maat;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The parse of version 5: the tokens of the least price for each column of a
 * table, over their bytes at a weight and the cycles of 68k/MAAT_rows.S,
 * with calls to the tokens written before. go/maat/rowparser.go is the same
 * parse, and breaks a tie the same way.
 */
final class RowParser {

    static final long NEVER = 1L << 60;

    /** The units, at the least, of the copies of a loop that fits in the ring. */
    private static final int SHORT_LOOP = 1024;

    /** The refills of a section with a loop behind it go on. */
    private static final int ENDLESS = Integer.MAX_VALUE;

    /** The cycles left in a refill where a call ends, in a write with limits. */
    private static final int RESERVE = 300;

    /**
     * A section of a column: all of it, or the part before or behind the
     * unit where the loop begins.
     *
     * <p>Without a loop the refills go on for one past the last unit, and the
     * last token runs a unit past that: a reader refills a ring a period
     * ahead, and the units behind the column are free. With one the column is
     * two sections, and the refills go on in the loop. A loop that fits in
     * the ring is played once in the first section, and the second is copies
     * of it, so that a pass is mostly one token.
     */
    static final class Column {
        final int[] units;
        final int rows;     // the units of the column, with the copies of a short loop
        final int first;    // the first unit of the section
        final int last;     // the refills end here
        final int end;      // the last token runs to here
        final @Nullable Column loop; // the section behind the loop point

        // by unit, the units a skip, a repeat and a match two bytes back can
        // write; by unit and class, the longest match and the longest added
        // match, as packed by source, and what the added match adds
        int[] skips = {};
        int[] runs = {};
        int[] fills = {};
        int[] matches = {};
        int[] adds = {};
        short[] sums = {};

        private Column(int[] units, int first, int last, int end, @Nullable Column loop) {
            this.units = units;
            this.rows = units.length;
            this.first = first;
            this.last = last;
            this.end = end;
            this.loop = loop;
        }

        /** A column of units whose loop begins at unit {@code loop}, or -1. */
        static Column of(int[] units, int loop, int refill, int ring) {
            int rows = units.length;
            if (loop < 0) {
                int last = (rows + refill - 1) / refill * refill + refill;
                return new Column(units, 0, last, last + 1, null);
            }
            int size = rows - loop;
            if (size <= ring) {
                int copies = (SHORT_LOOP + size - 1) / size;
                units = Arrays.copyOf(units, rows + copies * size);
                for (int i = rows; i < units.length; i++) {
                    units[i] = units[i - size];
                }
                loop = rows;
            }
            return new Column(units, 0, ENDLESS, loop,
                    new Column(units, loop, ENDLESS, units.length, null));
        }

        /** The unit the last token of the column runs to. */
        int whole() {
            return loop != null ? loop.end : end;
        }

        /** Whether the refills end before a token is read at unit q. */
        boolean over(int q, int fresh) {
            return q > last || (q == last && fresh == 1);
        }

        /**
         * The unit a reader has at unit {@code at} of the output, before the
         * section, in the passes behind the first: the end of the loop.
         */
        private int again(int at) {
            return units[at + rows - first];
        }

        /**
         * Whether the unit {@code off} units before unit i is the unit there,
         * in every pass. A unit behind the column is free.
         */
        boolean same(int i, int off) {
            int at = i - off;
            if (at < 0) {
                return false;
            }
            if (i >= rows) {
                return true;
            }
            return units[i] == units[at] && (at >= first || units[i] == again(at));
        }

        /**
         * The constant between unit i and the unit {@code off} units before
         * it, the same in every pass, or 0 where an added match does not have
         * one. i is below {@link #rows}.
         */
        int changed(int i, int off, boolean bytes) {
            int at = i - off;
            if (at < 0) {
                return 0;
            }
            int by = units[i] - units[at];
            if ((bytes && by != (byte) by) || (at < first && units[at] != again(at))) {
                return 0;
            }
            return (short) by;
        }

        /**
         * The units behind the column that an added match of its last unit can
         * write: at k = 1 a sum there is a byte too.
         */
        int ahead(int off, int add, boolean bytes) {
            for (int i = 0; bytes && i < end - rows; i++) {
                int sum = units[rows - off + i % off] + (i / off + 1) * add;
                if (sum < 0 || sum > 255) {
                    return i;
                }
            }
            return end - rows;
        }
    }

    /** The most units a token can write, and from how many units back. */
    private static int source(int n, int off) {
        return n << 8 | off;
    }

    /**
     * A token of a parse. Lengths and offsets count units, and a literal
     * match has its literal in n. A call has the bytes and the first token of
     * its span in n and off.
     */
    record Choice(int kind, int n, int off, int add) {

        static final Choice NONE = new Choice(0, 0, 0, 0);
    }

    /**
     * A token in the stream: the units of its literals, its first byte, its
     * bytes, and of a call how many are open at once in it, itself among
     * them. It writes the units from {@code from} on, up to the one before
     * {@code to}.
     */
    private record Written(Choice token, int[] literals, int at, int size, int deep, int from,
                           int to) {}

    /**
     * A place where a call may end: the unit, the bytes of its span, the
     * cycles of the tokens in it, and the most calls open at once in it. In a
     * write with limits, {@code within} is the cycles of the call in the refill
     * that reads it.
     */
    private record End(int next, int fresh, int span, int cycles, int deep, int within) {}

    /** The cycles of each refill, from refill {@code first} on. */
    private static final class Used {
        final int first;
        int[] cycles = new int[4];
        int count;

        Used(int first) {
            this.first = first;
        }

        void add(int i, int more) {
            count = Math.max(count, i - first + 1);
            if (count > cycles.length) {
                cycles = Arrays.copyOf(cycles, 2 * count);
            }
            cycles[i - first] += more;
        }

        /** Removes the refills from i on. */
        void cut(int i) {
            Arrays.fill(cycles, i - first, count, 0);
            count = i - first;
        }

        int at(int i) {
            return i - first < count ? cycles[i - first] : 0;
        }
    }

    /**
     * The cycles of the first refills of a column, by refill, and those of
     * all its tokens.
     */
    record Refills(int[] used, long cycles) {}

    /** A place in the stream, with the reader there, to write from it once more. */
    private record Mark(int q, int fresh, int tokens, int stream, long cycles, long price,
                        int used) {}

    /** The bytes of a stream, of which the last ones are written once more. */
    static final class Stream extends ByteArrayOutputStream {
        void cut(int size) {
            count = size;
        }
    }

    /**
     * The calls at the units of a column: where each ends, and its price. Of
     * the calls at a unit that end at one place it has the cheapest.
     */
    static final class Calls {
        private final int[] starts; // by 2q + fresh, the first call there
        private final int[] last;   // by the place where a call ends, the last call to it
        private int[] to = new int[64];
        private int[] price = new int[64];
        private int begun;
        int count;

        /** The calls of a column of so many units, none yet. */
        Calls(int units) {
            starts = new int[2 * units + 2];
            last = new int[2 * units + 2];
        }

        /** Begins the calls at a unit, 2q + fresh. The units come in order. */
        void begin(int at) {
            while (begun <= at) {
                starts[begun++] = count;
            }
        }

        /** Adds a call to those of the last unit begun. */
        void add(int end, int cost) {
            int e = last[end];
            if (e >= starts[begun - 1] && e < count && to[e] == end) {
                price[e] = Math.min(price[e], cost);
                return;
            }
            if (count == to.length) {
                to = Arrays.copyOf(to, 2 * count);
                price = Arrays.copyOf(price, 2 * count);
            }
            last[end] = count;
            to[count] = end;
            price[count++] = cost;
        }

        /** The least of {@code low} and the prices of the calls at a unit. */
        long least(int at, long low, long[][] value) {
            for (int e = starts[at]; e < starts[at + 1]; e++) {
                low = Math.min(low, price[e] + value[to[e] & 1][to[e] >> 1]);
            }
            return low;
        }
    }

    /**
     * The prices of a section. By whether a refill begins there, and by unit:
     * the least price from the unit to the end, the price of the best token
     * at the unit that is not a call, and that token.
     */
    static final class Plan {
        long[][] value = {{}, {}};
        long[][] alone = {{}, {}};
        Choice[][] choice = {{}, {}};

        void fits(int units) {
            if (value[0].length < units) {
                value = new long[2][units];
                alone = new long[2][units];
                choice = new Choice[2][units];
                Arrays.fill(choice[0], Choice.NONE);
                Arrays.fill(choice[1], Choice.NONE);
            }
        }
    }

    private final RowCost[] halves; // of the even columns and of the odd ones
    private RowCost cost;           // of the column in hand
    private final RowFile.Codes codes;
    private final int weight; // cycles a byte
    private final int depth;
    private final int tries;
    private final boolean calls;

    private final Plan front = new Plan(); // of a column, or of the section before the loop point
    private final Plan behind = new Plan();

    private final List<Written> tokens;
    private final List<Integer> firsts; // the first token of each column
    /** The tokens by the first 4 bytes they write, in order. */
    private final Map<Integer, List<Integer>> index;
    final Stream stream = new Stream();
    long cycles;
    long price;

    // the unit in hand of plan: the least price so far, and its token
    private long low;
    private int pickKind;
    private int pickN;
    private int pickOff;
    private int pickAdd;

    // a reader in the replay of a call: where it is, its cycles so far, and
    // those of each refill, or null
    private int replayAt;
    private int replayFresh;
    private int replayCycles;
    private @Nullable Used replaySpent;

    // a write with a limit for each refill: the most cycles of each, or null,
    // and the ways of the refill that is written once more
    private int @Nullable [] limits;
    private @Nullable RowWays ways;

    /** A parser for the options, at a ring of {@code ring} bytes, before column 0. */
    RowParser(RowPacker.Options o, int ring) {
        this(o, ring, new ArrayList<>(), new ArrayList<>(), new HashMap<>());
    }

    private RowParser(RowPacker.Options o, int ring, List<Written> tokens, List<Integer> firsts,
                      Map<Integer, List<Integer>> index) {
        this.tokens = tokens;
        this.firsts = firsts;
        this.index = index;
        int units = ring / o.unit();
        int turn = o.refill() / o.unit();
        if (o.stride(ring) == RowFile.PAIR_MOST) {
            halves = new RowCost[] {new RowCost(o.unit(), turn, units, RowCost.Half.FIRST,
                    o.added()),
                    new RowCost(o.unit(), turn, units, RowCost.Half.SECOND,
                            o.added())};
        } else {
            RowCost whole = new RowCost(o.unit(), turn, units, RowCost.Half.WHOLE, o.added());
            halves = new RowCost[] {whole, whole};
        }
        cost = halves[0];
        codes = RowFile.Codes.at(o.unit());
        weight = o.weight();
        depth = o.depth();
        tries = o.tries();
        calls = !o.plain();
    }

    /**
     * A parser with the plan of column {@code j}, with the calls to the tokens
     * of the pass before where there is one. It reads that pass, so several
     * columns are planned at once.
     */
    static RowParser planner(RowPacker.Options o, int ring, @Nullable RowParser before,
                             Column column, int j) {
        if (before == null) {
            RowParser parser = new RowParser(o, ring).at(j);
            parser.planned(column, null);
            return parser;
        }
        RowParser parser = new RowParser(o, ring, before.tokens, before.firsts, before.index).at(j);
        parser.planned(column, parser.findCalls(column, j));
        return parser;
    }

    /** Sets the cycles to those of column {@code j}, and returns the parser. */
    RowParser at(int j) {
        cost = halves[j & 1];
        return this;
    }

    /** A column with the matches of its units. */
    Column column(int[] units, int loop) {
        Column column = Column.of(units, loop, cost.refill, cost.ring);
        for (Column l = column; l != null; l = l.loop) {
            findMatches(l);
            findAdds(l);
        }
        return column;
    }

    /**
     * The matches of every unit in five classes, by what they cost: a fast
     * source in the ring, the part of a fast source before the ring's end,
     * all of it past that end, and the two of an odd offset at k = 1.
     */
    private void findMatches(Column l) {
        l.matches = new int[5 * (l.end + 1)];
        l.skips = new int[l.end + 1];
        l.runs = new int[l.end + 1];
        l.fills = new int[l.end + 1];
        for (int off = 1; off <= cost.ring && off < l.end; off++) {
            int n = 0;
            int first = cost.slow(off) ? 3 : 0; // the class of a source in the ring
            for (int i = l.end - 1; i >= Math.max(off, l.first); i--) {
                if (!l.same(i, off)) {
                    n = 0;
                    continue;
                }
                n = Math.min(n + 1, RowFile.LONG_MOST);
                if (off == cost.ring) {
                    l.skips[i] = n;
                    continue;
                }
                if (off == 1 && codes.repeats() > 0) {
                    l.runs[i] = n;
                }
                int p = i % cost.ring;
                if (p >= off) {
                    if (off * cost.unit == 2) {
                        l.fills[i] = n;
                    }
                    longer(l.matches, 5 * i + first, n, off);
                } else if (first == 3) {
                    longer(l.matches, 5 * i + 4, n, off);
                } else {
                    longer(l.matches, 5 * i + 1, Math.min(n, off - p), off);
                    longer(l.matches, 5 * i + 2, n, off);
                }
            }
        }
    }

    /** Sets a source to n units at off where it has fewer. */
    private static boolean longer(int[] sources, int at, int n, int off) {
        if (n <= sources[at] >> 8) {
            return false;
        }
        sources[at] = source(n, off);
        return true;
    }

    /**
     * The longest added match of every unit in four classes: whether the
     * source passes the ring's end, and whether its offset is slow. Each
     * length is 0 where the options leave the added match out.
     */
    private void findAdds(Column l) {
        l.adds = new int[4 * (l.end + 1)];
        l.sums = new short[4 * (l.end + 1)];
        if (!cost.added) {
            return;
        }
        for (int off = 1; off < cost.ring && off < l.end; off++) {
            int n = 0;
            int by = 0;
            int slow = cost.slow(off) ? 2 : 0;
            for (int i = Math.min(l.end, l.rows) - 1; i >= Math.max(off, l.first); i--) {
                int sum = l.changed(i, off, cost.bytes);
                if (sum == 0) {
                    n = 0;
                    continue;
                }
                if (i == l.rows - 1) {
                    n = 1 + l.ahead(off, sum, cost.bytes);
                } else {
                    n = sum == by ? Math.min(n + 1, RowFile.LONG_MOST) : 1;
                }
                by = sum;
                int at = 4 * i + slow + (i % cost.ring < off ? 1 : 0);
                if (longer(l.adds, at, n, off)) {
                    l.sums[at] = (short) sum;
                }
            }
        }
    }

    /**
     * Prices every unit of a section from its end: the least sum of bytes at
     * the weight and of cycles, over the tokens at the unit and the calls of
     * the pass before. {@code end} and {@code endFresh} are the prices behind
     * the last unit.
     */
    private void plan(Column l, Plan p, @Nullable Calls found, long end, long endFresh) {
        cost.last = l.last;
        p.fits(l.end + 1);
        p.value[0][l.end] = end;
        p.value[1][l.end] = l.last != ENDLESS || l.end % cost.refill == 0 ? endFresh : NEVER;
        for (int q = l.end - 1; q >= l.first; q--) {
            p.value[1][q] = NEVER;
            for (int fresh = 0; fresh < (q % cost.refill == 0 ? 2 : 1); fresh++) {
                if (l.over(q, fresh)) {
                    p.value[fresh][q] = 0; // the last refill has run
                    continue;
                }
                low = NEVER;
                tokensAt(l, p, q, fresh);
                p.alone[fresh][q] = low;
                p.choice[fresh][q] = new Choice(pickKind, pickN, pickOff, pickAdd);
                p.value[fresh][q] = found == null ? low
                        : found.least(2 * q + fresh, low, p.value);
            }
        }
    }

    /**
     * Prices a token at a unit, at every length from {@code from} to
     * {@code to}, and keeps the cheapest, the first of equal ones. Of equal
     * prices it keeps the shortest, or with {@code even} at 1 the longest.
     * The cost counts the first length on a path, and each length behind it
     * on the path adds the same.
     */
    private void attempt(Plan p, int q, int fresh, int kind, int off, int add, int from, int to,
                         int even) {
        if (ways != null) {
            ways.span(q, fresh, kind, off, add, from, to);
            return;
        }
        int more = cost.more(kind, off) + (kind == RowCost.LITERALS ? weight * cost.unit : 0);
        long least = NEVER;
        int best = 0;
        for (int n = from; n <= to; n++) {
            long price = (long) weight * cost.size(kind, n)
                    + cost.step(q, fresh, kind, n, off, add);
            long v = price + p.value[cost.fresh][cost.next];
            if (v < least + even) {
                least = v;
                best = n;
            }
            for (int path = Math.min(cost.path(q + n, off), to - n); path > 0; path--) {
                n++;
                price += more;
                v = price + p.value[0][q + n];
                if (v < least + even) {
                    least = v;
                    best = n;
                }
            }
        }
        if (least < low) {
            low = least;
            pickKind = kind;
            pickN = best;
            pickOff = off;
            pickAdd = add;
        }
    }

    /** Tries the tokens at a unit, but for the calls. */
    private void tokensAt(Column l, Plan p, int q, int fresh) {
        attempt(p, q, fresh, RowCost.LITERALS, 0, 0, 1, Math.min(codes.literals(), l.end - q), 0);
        lengths(p, q, fresh, RowCost.SKIP, source(l.skips[q], 0), 1);
        attempt(p, q, fresh, RowCost.REPEAT, 1, 0, 1, Math.min(codes.repeats(), l.runs[q]), 0);
        // a class is tried at the lengths the cheaper ones leave
        for (int k = 0; k < 5; k++) {
            lengths(p, q, fresh, RowCost.MATCH, l.matches[5 * q + k], cheaper(l, q, k) + 1);
        }
        int two = 2 / cost.unit;
        if ((l.matches[5 * q] & 0xFF) != two) {
            // two bytes back is the fastest source of a refill
            lengths(p, q, fresh, RowCost.MATCH, source(l.fills[q], two), 1);
        }
        if (q + 1 < l.end) {
            for (int k = 0; k < 5; k++) {
                literal(p, q, fresh, l.matches[5 * (q + 1) + k], cheaper(l, q + 1, k) + 1);
            }
            literal(p, q, fresh, source(l.skips[q + 1], 0), 1);
        }
        for (int k = 4 * q; cost.added && k < 4 * q + 4; k++) {
            attempt(p, q, fresh, RowCost.ADDED, l.adds[k] & 0xFF, l.sums[k], 2,
                    Math.min(codes.addMost(), l.adds[k] >> 8), 0);
        }
    }

    /** The longest match of the classes at a unit that cost less than class k. */
    private static int cheaper(Column l, int q, int k) {
        int fast = l.matches[5 * q] >> 8;
        return switch (k) {
            case 0 -> 0;
            case 1, 3 -> fast;
            case 2 -> Math.max(fast, l.matches[5 * q + 1] >> 8);
            default -> Math.max(cheaper(l, q, 2),
                    Math.max(l.matches[5 * q + 2] >> 8, l.matches[5 * q + 3] >> 8));
        };
    }

    /**
     * Tries a match or a skip: every length a control byte has from
     * {@code from} on, and the longest of a long form by where they end in a
     * refill.
     */
    private void lengths(Plan p, int q, int fresh, int kind, int m, int from) {
        int most = m >> 8;
        attempt(p, q, fresh, kind, m & 0xFF, 0, from, Math.min(RowFile.MATCH_MOST, most), 0);
        attempt(p, q, fresh, kind, m & 0xFF, 0,
                Math.max(RowFile.MATCH_MOST, most - cost.refill) + 1, most, 1);
    }

    /** Tries a literal match, at every length from {@code from} on. */
    private void literal(Plan p, int q, int fresh, int m, int from) {
        attempt(p, q, fresh, RowCost.LITERAL_MATCH, m & 0xFF, 0, from + 1,
                Math.min(RowFile.MATCH_MOST, m >> 8) + 1, 0);
    }

    /**
     * The tokens a call at a unit is tried at from token {@code which}: the
     * last ones before it that write the 4 bytes of the column there first,
     * in order.
     */
    private List<Integer> candidates(Column l, int q, int which) {
        if (!keyed(l, q)) {
            return List.of();
        }
        List<Integer> list = index.getOrDefault(key(l, q), List.of());
        int n = Collections.binarySearch(list, which);
        n = n < 0 ? -1 - n : n;
        return list.subList(Math.max(0, n - tries), n);
    }

    /** Whether the column has 4 bytes at a unit, for the index of the tokens. */
    private boolean keyed(Column l, int q) {
        return calls && q + 4 / cost.unit <= l.rows;
    }

    private int key(Column l, int q) {
        int key = 0;
        for (int i = q; i < q + 4 / cost.unit; i++) {
            key = key << 8 * cost.unit | l.units[i];
        }
        return key;
    }

    /** Whether a token written before writes the units of the column at q. */
    private boolean writes(Column l, Written t, int q) {
        int n = t.token().n();
        int off = t.token().off();
        if (q + n > l.end) {
            return false;
        }
        switch (t.token().kind()) {
            case RowCost.SECTION -> {
                return false;
            }
            case RowCost.LITERALS -> {
                for (int i = 0; i < n; i++) {
                    if (q + i < l.rows && l.units[q + i] != t.literals()[i]) {
                        return false;
                    }
                }
                return true;
            }
            case RowCost.ADDED -> {
                int add = t.token().add();
                if (q < off || (cost.bytes && q >= l.rows)) {
                    return false;
                }
                for (int i = q; i < Math.min(q + n, l.rows); i++) {
                    if (l.changed(i, off, cost.bytes) != add) {
                        return false;
                    }
                }
                return q + n <= l.rows || q + n - l.rows <= l.ahead(off, add, cost.bytes);
            }
            case RowCost.LITERAL_MATCH -> {
                return (q >= l.rows || l.units[q] == t.literals()[0])
                        && same(l, q + 1, n - 1, off);
            }
            default -> {
                return same(l, q, n, off);
            }
        }
    }

    /**
     * Whether the n units at unit q are the ones {@code off} units before
     * them, or a ring before them at an offset of 0. The longest match of the
     * class is enough in most cases.
     */
    private boolean same(Column l, int q, int n, int off) {
        if (off == 0) {
            return l.skips[q] >= n;
        }
        boolean past = q % cost.ring < off;
        int m = l.matches[5 * q + (cost.slow(off) ? past ? 4 : 3 : past ? 2 : 0)];
        if (m >> 8 < n) {
            return false;
        }
        for (int i = q; (m & 0xFF) != off && i < q + n; i++) {
            if (!l.same(i, off)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The places where a call from token {@code which}, at byte {@code at} of
     * the stream, to the tokens from {@code first} to the one before it may
     * end.
     */
    private void replay(Column l, int first, int which, int at, int q, int fresh, List<End> out) {
        out.clear();
        if (at + 4 - tokens.get(first).at() > MaatFormat.BACK_MOST) {
            return;
        }
        int span = 0;
        int deep = 0;
        replayAt = q;
        replayFresh = fresh;
        replayCycles = 0;
        Used used = limits == null ? null : new Used(cost.turnAt(q, fresh));
        replaySpent = used;
        charge(cost.open() - cost.unread());
        for (int k = first; k < which; k++) {
            Written t = tokens.get(k);
            int before = cost.turnAt(replayAt, replayFresh);
            if (span + t.size() > MaatFormat.SPAN_MOST || t.deep() >= depth
                    || l.over(replayAt, replayFresh) || !run(l, k, false)) {
                return;
            }
            span += t.size();
            deep = Math.max(deep, t.deep());
            int within = 0;
            if (used != null) {
                int room = room(used, t);
                if (room < 0) {
                    return;
                }
                if (room < RESERVE) {
                    continue;
                }
                within = within(used, t, before);
            }
            int sum = replayCycles;
            if (t.token().kind() == RowCost.CALL) {
                sum += cost.shared() - cost.open(); // it is the last token of the span
            }
            if (l.over(replayAt, replayFresh)) {
                sum -= cost.unread(); // the refills end before the return
            }
            out.add(new End(replayAt, replayFresh, span, sum, deep, within));
        }
    }

    /**
     * Steps a reader over a token written before, and over the span of a
     * call. {@code ends} is whether the token is the last of a span. It
     * returns false where the token writes other units than those of the
     * column, and does not compare them where {@code l} is null.
     */
    private boolean run(@Nullable Column l, int which, boolean ends) {
        Written t = tokens.get(which);
        Choice c = t.token();
        if (c.kind() != RowCost.CALL) {
            if (l != null && !writes(l, t, replayAt)) {
                return false;
            }
            int all = cost.step(replayAt, replayFresh, c.kind(), c.n(), c.off(), c.add());
            if (replaySpent != null) {
                spread(replaySpent, c, all);
            }
            replayCycles += all;
            replayAt = cost.next;
            replayFresh = cost.fresh;
            return true;
        }
        replayCycles += ends ? cost.shared() : cost.open();
        charge(ends ? cost.shared() : cost.open() - cost.unread());
        int sum = 0;
        for (int k = c.off(); sum < c.n(); k++) {
            sum += tokens.get(k).size();
            if (!run(l, k, sum == c.n())) {
                return false;
            }
        }
        if (!ends && !cost.over(replayAt, replayFresh)) {
            charge(cost.unread());
        }
        return true;
    }

    /** Counts cycles in the refill the reader is in. */
    private void charge(int more) {
        if (replaySpent != null) {
            replaySpent.add(cost.turnAt(replayAt, replayFresh), more);
        }
    }

    /**
     * Counts the cycles of a token in each of its refills, up to the one that
     * reads the next token.
     */
    private void spread(Used used, Choice c, int all) {
        int before = 0;
        int end = cost.turnAt(cost.next, cost.fresh);
        for (int i = cost.turnAt(replayAt, replayFresh); i < end; i++) {
            int v = cost.cyclesTo(i, replayAt, replayFresh, c.kind(), c.n(), c.off(), c.add());
            used.add(i, v - before);
            before = v;
        }
        used.add(end, all - before);
    }

    /** The most cycles of refill i. */
    private int limit(int i) {
        return limits != null && i < limits.length ? limits[i] : Integer.MAX_VALUE;
    }

    /**
     * The cycles of the return behind token t of a span: the last call of a
     * span is without a frame, and without a return.
     */
    private int returns(Written t) {
        return t.token().kind() == RowCost.CALL ? 0 : cost.unread();
    }

    /**
     * The cycles below the limit in the refill where a call ends behind token
     * t, for the tokens behind the call. It is below 0 where a refill between
     * the first and that one is above its limit.
     */
    private int room(Used used, Written t) {
        int last = used.first + used.count - 1;
        for (int i = used.first + 1; i < last; i++) {
            if (used.at(i) > limit(i)) {
                return -1;
            }
        }
        return last == used.first ? Integer.MAX_VALUE
                : Math.max(0, limit(last) - used.at(last) - returns(t));
    }

    /**
     * The cycles of a call in the refill that reads it, where the call ends
     * behind token t, read in refill {@code turn}.
     */
    private int within(Used used, Written t, int turn) {
        int within = used.at(used.first);
        if (t.token().kind() == RowCost.CALL && turn == used.first) {
            within += cost.shared() - cost.open() + cost.unread();
        }
        return used.count == 1 ? within + returns(t) : within;
    }

    /**
     * Writes a section along the prices of its plan, from unit q on, or from
     * where the section before it ended. A call is written where it costs
     * less than the token beside it.
     */
    private void write(Column l, Plan p) {
        cost.last = l.last;
        int q = l.first;
        int fresh = cost.fresh;
        List<End> ends = new ArrayList<>();
        while (q < l.end && !l.over(q, fresh)) {
            RowWays.Way v = cheapest(l, p, q, fresh, ends);
            emit(l, v.token(), q, v.next(), v.deep());
            cycles += v.within();
            price += v.within() + (long) weight * cost.size(v.token().kind(), v.token().n());
            q = v.next();
            fresh = v.fresh();
        }
        cost.next = q;
        cost.fresh = fresh;
    }

    /**
     * The token or the call of the least price at a unit, with all of its
     * cycles.
     */
    private RowWays.Way cheapest(Column l, Plan p, int q, int fresh, List<End> ends) {
        long least = p.alone[fresh][q];
        Choice t = p.choice[fresh][q];
        int all = cost.step(q, fresh, t.kind(), t.n(), t.off(), t.add());
        int next = cost.next;
        int then = cost.fresh;
        int deep = 0;
        for (int first : candidates(l, q, tokens.size()).reversed()) {
            replay(l, first, tokens.size(), stream.size(), q, fresh, ends);
            for (End e : ends) {
                long v = 4L * weight + cost.open() + e.cycles() + p.value[e.fresh()][e.next()];
                if (v < least) {
                    least = v;
                    t = new Choice(RowCost.CALL, e.span(), first, 0);
                    deep = e.deep() + 1;
                    all = cost.open() + e.cycles();
                    next = e.next();
                    then = e.fresh();
                }
            }
        }
        return new RowWays.Way(all, least, t, next, then, deep);
    }

    /**
     * Writes a section as {@link #write}, with the limits. A refill is first
     * written along the plan. Where it is above its limit it is written once
     * more, along the cheapest tokens that are below it. The replay is that of
     * a reader of the stream, before and behind. {@code ending} is the cycles
     * behind the last unit of the section, in the same refill.
     */
    private void writeBelow(Column l, Plan p, Used used, int ending) {
        cost.last = l.last;
        int q = replayAt;
        int fresh = replayFresh;
        List<End> ends = new ArrayList<>();
        Mark at = mark(used, q, fresh);
        RowWays again = null; // of a refill that is written once more
        while (q < l.end && !l.over(q, fresh)) {
            int i = cost.turnAt(q, fresh);
            RowWays.Way v = again == null ? cheapest(l, p, q, fresh, ends)
                    : again.below(q, limit(i) - used.at(i));
            emit(l, v.token(), q, v.next(), v.deep());
            int all = read(used, q, fresh);
            q = replayAt;
            fresh = replayFresh;
            boolean over = l.over(q, fresh);
            if (over && v.token().kind() == RowCost.CALL) {
                all -= cost.unread(); // the refills end before the return
            }
            cycles += all;
            price += all + (long) weight * cost.size(v.token().kind(), v.token().n());
            boolean same = cost.turnAt(q, fresh) == i;
            if (same && q < l.end && !over) {
                continue;
            }
            // the refill is written, or the section
            if (used.at(i) + (same && !over ? ending : 0) > limit(i) && again == null) {
                undo(l, used, at);
                q = at.q();
                fresh = at.fresh();
                again = waysOf(l, p, i, q, fresh, ending, ends);
                continue;
            }
            at = mark(used, q, fresh);
            again = null;
        }
        replayAt = q;
        replayFresh = fresh;
    }

    /** Steps a reader at unit q over the last token of the stream, and returns its cycles. */
    private int read(Used used, int q, int fresh) {
        replayAt = q;
        replayFresh = fresh;
        replayCycles = 0;
        replaySpent = used;
        run(null, tokens.size() - 1, false);
        return replayCycles;
    }

    private Mark mark(Used used, int q, int fresh) {
        return new Mark(q, fresh, tokens.size(), stream.size(), cycles, price,
                used.at(cost.turnAt(q, fresh)));
    }

    /** Removes the tokens behind a mark, all of one section. */
    private void undo(Column l, Used used, Mark at) {
        List<Written> last = tokens.subList(at.tokens(), tokens.size());
        for (Written t : last.reversed()) {
            if (keyed(l, t.from())) {
                index.getOrDefault(key(l, t.from()), List.of()).removeLast();
            }
        }
        last.clear();
        stream.cut(at.stream());
        cycles = at.cycles();
        price = at.price();
        int turn = cost.turnAt(at.q(), at.fresh());
        used.cut(turn);
        used.add(turn, at.used());
    }

    /** The ways of refill i from unit {@code from} on. */
    private RowWays waysOf(Column l, Plan p, int i, int from, int fresh, int ending,
                           List<End> ends) {
        RowWays w = new RowWays(cost, weight, l, p, i);
        ways = w;
        for (int q = Math.min((i + 1) * cost.refill, l.end); q >= from; q--) {
            int begins = q == from ? fresh : 0;
            if (q == l.end || l.over(q, begins)) {
                w.ends(q, begins, ending);
                continue;
            }
            tokensAt(l, p, q, begins);
            // the stream is longer where the call is written
            int at = stream.size() + 4 * cost.refill;
            for (int first : candidates(l, q, tokens.size()).reversed()) {
                replay(l, first, tokens.size(), at, q, begins, ends);
                for (End e : ends) {
                    w.call(e.within(), 4L * weight + cost.open() + e.cycles(), e.span(), first,
                            e.next(), e.fresh(), e.deep() + 1);
                }
            }
            w.keep(q);
        }
        ways = null;
        return w;
    }

    /**
     * The calls at every unit of column {@code j} to the tokens written before
     * the one that writes the unit, for the plan of the next pass.
     */
    private Calls findCalls(Column column, int j) {
        Calls found = new Calls(column.whole());
        int end = j + 1 < firsts.size() ? firsts.get(j + 1) : tokens.size();
        Column l = column;
        for (int which = firsts.get(j); which < end && l != null; which++) {
            if (tokens.get(which).token().kind() == RowCost.SECTION) {
                l = l.loop;
            } else {
                findCalls(l, which, found);
            }
        }
        found.begin(2 * column.whole() + 1);
        return found;
    }

    /** Adds the calls at the units that token {@code which} writes. */
    private void findCalls(Column l, int which, Calls found) {
        cost.last = l.last;
        List<End> ends = new ArrayList<>();
        Written t = tokens.get(which);
        for (int q = t.from(); q < t.to(); q++) {
            List<Integer> before = candidates(l, q, which);
            for (int fresh = 0; fresh < (q % cost.refill == 0 ? 2 : 1); fresh++) {
                found.begin(2 * q + fresh);
                for (int first : before) {
                    replay(l, first, which, t.at(), q, fresh, ends);
                    for (End e : ends) {
                        found.add(2 * e.next() + e.fresh(), 4 * weight + cost.open() + e.cycles());
                    }
                }
            }
        }
    }

    /** Appends a token to the stream, and its place to the index. */
    private void emit(Column l, Choice t, int q, int next, int deep) {
        int at = stream.size();
        int n = t.n();
        int back = t.off() == 0 ? 0 : 256 - cost.unit * t.off(); // the offset byte, 0 for a skip
        int[] literals = {};
        switch (t.kind()) {
            case RowCost.LITERALS -> {
                if (cost.bytes) {
                    put(2 * n + 95);
                } else {
                    put(2 * n - 1, 0);
                }
                literals = literals(l, q, n);
            }
            case RowCost.REPEAT -> put(2 * n - 1);
            case RowCost.ADDED -> {
                if (cost.bytes) {
                    put(2 * (codes.repeats() + n - 1) - 1, back, t.add());
                } else {
                    put(2 * n - 1, back, t.add() >> 8, t.add());
                }
            }
            case RowCost.LITERAL_MATCH -> {
                put(2 * (n - 1), back);
                literals = literals(l, q, 1);
            }
            case RowCost.CALL -> {
                int w = at + 4 - tokens.get(t.off()).at();
                put(0, n, w >> 8, w);
            }
            default -> {
                if (n <= RowFile.MATCH_MOST) {
                    put(256 - 2 * n, back);
                } else {
                    put(0x80, back, 65536 - 2 * n >> 8, 65536 - 2 * n);
                }
            }
        }
        if (keyed(l, q)) {
            index.computeIfAbsent(key(l, q), key -> new ArrayList<>()).add(tokens.size());
        }
        tokens.add(new Written(t, literals, at, stream.size() - at, deep, q, next));
    }

    private void put(int... values) {
        for (int v : values) {
            stream.write(v);
        }
    }

    /**
     * Writes the n units at q, with zeros behind the column, and returns
     * them.
     */
    private int[] literals(Column l, int q, int n) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            out[i] = q + i < l.rows ? l.units[q + i] : 0;
            if (!cost.bytes) {
                put(out[i] >> 8);
            }
            put(out[i]);
        }
        return out;
    }

    /**
     * Plans a column: a section without a loop, or the section behind the
     * loop point and then the one before it. It returns the least price.
     */
    long planned(Column l, @Nullable Calls found) {
        if (l.loop == null) {
            plan(l, front, found, 0, 0);
            return front.value[1][0];
        }
        // the value of a section's last unit is that of the section behind
        long again = RowFile.GOTO * (long) weight + cost.back();
        plan(l.loop, behind, found, again, again);
        plan(l, front, found, behind.value[0][l.end], behind.value[1][l.end]);
        return front.value[1][0];
    }

    /**
     * Writes a column along the plan of {@code planner}. Where it has a loop,
     * the go to behind the loop moves the stream back to the first token of
     * it.
     */
    void written(Column l, RowParser planner) {
        firsts.add(tokens.size());
        // the state before the first refill is a skip at its end
        cost.fresh = 1;
        cycles += cost.readsFirst();
        price += cost.readsFirst();
        write(l, planner.front);
        if (l.loop != null) {
            section();
            int first = stream.size();
            write(l.loop, planner.behind);
            goBack(first);
        }
    }

    /**
     * Writes a column as {@link #written}, with the most cycles of each
     * refill.
     */
    void writtenBelow(Column l, RowParser planner, int[] most) {
        limits = most;
        firsts.add(tokens.size());
        Used used = new Used(0);
        used.add(0, cost.readsFirst());
        cycles += cost.readsFirst();
        price += cost.readsFirst();
        replayAt = 0;
        replayFresh = 1;
        writeBelow(l, planner.front, used, 0);
        if (l.loop != null) {
            section();
            int first = stream.size();
            writeBelow(l.loop, planner.behind, used, cost.back());
            goBack(first);
        }
        limits = null;
    }

    /** Writes the go to of a loop, back to byte {@code first} of the stream. */
    private void goBack(int first) {
        goTo(stream.size() + RowFile.GOTO - first);
        cycles += cost.back();
        price += RowFile.GOTO * (long) weight + cost.back();
    }

    /**
     * The first n refills of column {@code j}. A loop is played up to the
     * last of them.
     */
    Refills refills(Column l, int j, int n) {
        cost.last = l.last;
        Used used = new Used(0);
        replayAt = 0;
        replayFresh = 1;
        replayCycles = 0;
        replaySpent = used;
        charge(cost.readsFirst());
        int which = firsts.get(j);
        int end = j + 1 < firsts.size() ? firsts.get(j + 1) : tokens.size();
        for (; which < end && tokens.get(which).token().kind() != RowCost.SECTION; which++) {
            run(null, which, false);
        }
        long all = 0;
        while (l.loop != null && cost.turnAt(replayAt, replayFresh) < n) {
            for (int k = which + 1; tokens.get(k).token().kind() != RowCost.SECTION; k++) {
                run(null, k, false);
            }
            charge(cost.back());
            if (all == 0) {
                all = cost.readsFirst() + replayCycles + cost.back();
            }
        }
        int[] first = Arrays.copyOf(used.cycles, n);
        return new Refills(first, l.loop == null ? Arrays.stream(first).asLongStream().sum() : all);
    }

    /** Writes a go to of so many bytes back, or the end token at 0. */
    void goTo(int back) {
        put(0, 0, back >> 24, back >> 16, back >> 8, back);
        section();
    }

    private void section() {
        tokens.add(new Written(new Choice(RowCost.SECTION, 0, 0, 0), new int[0], stream.size(),
                0, 0, 0, 0));
    }

    /** The first byte of column {@code j} in the stream. */
    int start(int j) {
        return tokens.get(firsts.get(j)).at();
    }

    /** The tokens of the stream, but for the go tos and the end token. */
    int count() {
        return (int) tokens.stream().filter(t -> t.token().kind() != RowCost.SECTION).count();
    }

    /** The calls among them. */
    int callCount() {
        return (int) tokens.stream().filter(t -> t.token().kind() == RowCost.CALL).count();
    }

    /** The added matches among them. */
    int addedCount() {
        return (int) tokens.stream().filter(t -> t.token().kind() == RowCost.ADDED).count();
    }

    /** The most frames open at once. */
    int frames() {
        int most = 0;
        for (Written t : tokens) {
            if (t.token().kind() == RowCost.CALL) {
                most = Math.max(most, frames(t.token(), 1));
            }
        }
        return most;
    }

    /**
     * The most frames open at once in the span of a call read with
     * {@code open} of them, its frame among them.
     */
    private int frames(Choice call, int open) {
        int most = open;
        int sum = 0;
        for (int k = call.off(); sum < call.n(); k++) {
            Written inner = tokens.get(k);
            sum += inner.size();
            if (inner.token().kind() == RowCost.CALL) {
                // the last token of a span goes on in its frame
                most = Math.max(most, frames(inner.token(), open + (sum < call.n() ? 1 : 0)));
            }
        }
        return most;
    }
}
