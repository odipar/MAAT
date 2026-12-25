package org.maat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The parse: a dynamic program over literal runs, repeats and matches,
 * then one pass forward that adds copies and calls where they cost less
 * than the program's path.
 *
 * <p>The program is exact for the tokens it covers. Its value at a unit and
 * a count of tokens begun in the period of that unit is the fewest bytes
 * that encode the rest of the input; a literal run is a token of any length
 * up to the longest one token encodes, so a run the program writes is the
 * run the stream has. Under a cap, a token begins where fewer than the cap
 * have begun in its period, and the count starts again at the first unit of
 * a period.
 *
 * <p>The pass forward walks the program's path. At every token boundary it
 * compares the path's value with a copy of stream bytes already written and
 * with a call of tokens already written, each four bytes plus the program's
 * value where it ends, and writes the least. A copy or a call is written only
 * where it costs less than the path, so the stream is at most the program's
 * value.
 *
 * <p>Where D is above 1, a span may contain a call whose calls go less than
 * D deep: the replay reads such a call whole, the tokens of its span in the
 * order a decoder reads them, and a call is as deep as the deepest call of
 * its span and one more.
 *
 * <p>Above a weight of 0 the cost of a token is the weight times its bytes,
 * and its cycles on 68k/MAAT_fast.S; a pass may plan with the calls the
 * pass before found, as edges of the program.
 */
final class MaatParser {

    /** A price above that of every parse. */
    static final long INF = Long.MAX_VALUE / 4;

    private static final int LITERALS = 1;
    private static final int REPEAT = 2;
    private static final int NEAR = 3;
    private static final int FAR = 4;
    private static final int LITERAL_MATCH = 5;
    private static final int CALL = 6;

    /**
     * How a stream is parsed. A period of 0 leaves the parse without a cap;
     * {@code depth} is D, and {@code tries} the latest tokens a call is
     * tried at.
     *
     * <p>{@code near} is the furthest offset of the one-byte form,
     * {@code longest} the longest match or copy, and {@code longestRun} the
     * longest literal run, all in units. Above a {@code weight} of 0 the
     * cost of a token is the weight times its bytes and its cycles, for
     * refills of {@code refill} units through a ring of {@code ring} units
     * (0 for none), from the rewind point {@code from} on a loop of
     * {@code loop} units (-1 and 0 without a rewind). {@code jump} writes
     * version 4: the jump form, with the repeat and the literal match.
     */
    record Options(int unit, int reach, int period, int cap, boolean calls, boolean copies,
                   int depth, int tries, int near, int longest, int longestRun, int weight,
                   int refill, int ring, int from, int loop, boolean jump) {

        /** The options of version 1 or 3, parsed for bytes alone. */
        Options(int unit, int reach, int period, int cap, boolean calls, boolean copies,
                int depth, int tries) {
            this(unit, reach, period, cap, calls, copies, depth, tries, MaatFormat.NEAR_MOST,
                    MaatFormat.MATCH_MOST, MaatFormat.runMost(unit), 0, 0, 0, -1, 0, false);
        }

        boolean capped() {
            return cap > 0;
        }
    }

    /** A call one pass finds at a unit, for the plan of the next: the unit after it, and its price. */
    record Edge(int end, int price) {}

    /**
     * The cycles of a token on 68k/MAAT_fast.S at a MAAT_ALIGNED of 256,
     * beside its unit moves, and of a cut inside it, as proto/constants.py
     * measures them at a unit size. {@code wrapEnds} and {@code wrapOn} are
     * a match in the one-byte form whose source is behind the ring's first
     * byte: the source ends before the ring's last byte, or goes on from its
     * first byte. A repeat of version 4 moves its units {@code repeatSave}
     * cycles faster than a match.
     */
    record Cycles(int literals, int near, int far, int copy, int call, int cutLiterals,
                  int cutNear, int cutFar, int cutCopy, int wrapEnds, int wrapOn, int repeat,
                  int cutRepeat, int repeatSave, int literalMatch, int cutLiteralMatch) {

        /** The cycles of the tokens at unit size {@code unit}. */
        static Cycles at(int unit) {
            return switch (unit) {
                case 1 -> new Cycles(128, 88, 236, 252, 236, 0, 0, 2, 2, 24, 98, 146, 0, 4, 128, 42);
                case 4 -> new Cycles(102, 80, 216, 232, 216, 0, 0, 2, 2, 28, 102, 166, 0, 8, 122, 42);
                default -> new Cycles(102, 80, 216, 232, 216, 0, 0, 2, 2, 20, 94, 162, 0, 4, 122, 42);
            };
        }
    }

    /** The program over one section of the input. */
    static final class Plan {
        final int from;
        final int size;
        final long[][] cost;
        final int[][] choice;
        final Matches matches;
        // the cost and choice at the level of 0 without the edges of the pass before
        final long[] tokenCost;
        final int[] tokenChoice;

        Plan(int from, int size, int levels, Matches matches) {
            this.from = from;
            this.size = size;
            this.cost = new long[levels][size + 1];
            this.choice = new int[levels][size];
            this.matches = matches;
            this.tokenCost = new long[size];
            this.tokenChoice = new int[size];
        }

        /** The fewest bytes of the section where {@code begun} tokens have begun in its first period. */
        long value(int begun) {
            return cost[begun][0];
        }
    }

    private final int[] input;
    private final Options options;
    private final Cycles c;
    private final MaatFormat.JumpCodes codes;
    private final MaatStream stream;
    private final List<Token> tokens = new ArrayList<>();
    private final List<Integer> placed = new ArrayList<>();
    private final List<Integer> sizes = new ArrayList<>();
    private final List<Integer> starts = new ArrayList<>();
    private final List<Integer> firsts = new ArrayList<>();     // a call's first token
    private final List<Integer> depths = new ArrayList<>();     // how deep a call goes
    private final Map<Long, ArrayDeque<Integer>> callIndex = new HashMap<>();
    private final Map<Long, ArrayDeque<Integer>> copyIndex = new HashMap<>();
    private int copies;
    private int calls;
    private int deepest = 1;
    // the calls of the pass before at each unit, the calls this pass finds
    // where it records them, and the price of its tokens
    private Map<Integer, List<Edge>> edges = Map.of();
    private @Nullable Map<Integer, List<Edge>> found;
    private long total;

    MaatParser(int[] input, Options options) {
        this.input = input;
        this.options = options;
        this.c = Cycles.at(options.unit());
        this.codes = options.jump() ? MaatFormat.jumpAt(options.unit())
                : new MaatFormat.JumpCodes(0);
        this.stream = new MaatStream(input, options.unit(), options.near(), options.jump());
    }

    /**
     * Plans with {@code before}, the calls the pass before found at each
     * unit, and where {@code record} is set, keeps the calls this pass finds.
     */
    void plans(Map<Integer, List<Edge>> before, boolean record) {
        this.edges = before;
        this.found = record ? new HashMap<>() : null;
    }

    /** The calls this pass found at each unit, or an empty map where it did not record them. */
    Map<Integer, List<Edge>> found() {
        return found == null ? Map.of() : found;
    }

    /** The price of the tokens written. */
    long total() {
        return total;
    }

    MaatStream stream() {
        return stream;
    }

    List<Token> tokens() {
        return tokens;
    }

    int copies() {
        return copies;
    }

    int calls() {
        return calls;
    }

    /** D of the stream: the deepest call written, 1 at the least. */
    int deepest() {
        return deepest;
    }

    /**
     * The expected count of refill ends inside a token of {@code n} units at
     * unit {@code at}, times 1024: the ends at the multiples of the refill,
     * and of the ring where the caller splits a refill there.
     */
    private int crossings(int at, int n) {
        if (options.refill() == 0 || n < 2) {
            return 0;
        }
        int count = ends(at, n, options.refill());
        if (options.ring() > 0 && options.ring() % options.refill() != 0) {
            count += ends(at, n, options.ring());
        }
        return count;
    }

    /** The expected count of the multiples of {@code period} inside a token, times 1024. */
    private int ends(int at, int n, int period) {
        return between(at, at + n - 1, at, period);
    }

    /**
     * The expected count of the multiples of {@code period} in (lo, hi],
     * times 1024, for a token at unit {@code at}. Where the stream reads the
     * token once it is the count. A rewind replays a token at or behind the
     * rewind point L units further on every pass, so over the passes a unit
     * that is a multiple of g = gcd(L, period) is an end in g/period of
     * them, and any other unit in none.
     */
    private int between(int lo, int hi, int at, int period) {
        int g = period;
        int scale = 1024;
        if (options.from() >= 0 && at >= options.from()) {
            g = gcd(options.loop(), period);
            scale = 1024 * g / period;
        }
        return scale * (hi / g - lo / g);
    }

    /**
     * The expected cycles of a match in the one-byte form of {@code n} units
     * at unit {@code at}, {@code offset} units back, whose source is behind
     * the ring's first byte. A ring's end between the source and unit
     * {@code at} puts the source behind the ring's first byte, and one
     * inside the source makes it go on from that byte.
     */
    private int wraps(int at, int n, int offset) {
        if (options.weight() == 0 || options.ring() == 0) {
            return 0;
        }
        int source = at - offset;
        int split = Math.min(at, source + n - 1);
        return (c.wrapOn() * between(source, split, at, options.ring())
                + c.wrapEnds() * between(split, at, at, options.ring())) / 1024;
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int r = a % b;
            a = b;
            b = r;
        }
        return a;
    }

    /**
     * The cycles of a repeat of {@code n} units beside its unit moves: at k
     * = 1 and version 3 those of a literal run, and at version 4 each unit
     * moves in {@code repeatSave} cycles fewer than a unit of a match.
     */
    private int repeatCycles(int n) {
        return options.jump() ? c.repeat() - c.repeatSave() * n : c.literals();
    }

    /** The cycles of a cut inside a repeat. */
    private int repeatCut() {
        return options.jump() ? c.cutRepeat() : c.cutLiterals();
    }

    /** The bytes of a literal run of {@code n} units before its literals. */
    private int head(int n) {
        if (!options.jump()) {
            return MaatFormat.runHead(options.unit());
        }
        return codes.odd(n, false) > 0 ? 1 : 2;
    }

    /**
     * The cost of a token of {@code n} units at unit {@code at}: its bytes,
     * or above a weight of 0, the weight times its bytes, its cycles, and the
     * cycles of a cut for each refill end inside it.
     */
    private int price(int bytes, int cycles, int cut, int at, int n) {
        if (options.weight() == 0) {
            return bytes;
        }
        return options.weight() * bytes + cycles + cut * crossings(at, n) / 1024;
    }

    /** The cycles of a token a call replays at unit {@code at}. */
    private int replayed(Token token, int at) {
        int cycles = c.far();
        int cut = c.cutFar();
        switch (token.kind()) {
            case LITERALS -> {
                cycles = c.literals();
                cut = c.cutLiterals();
            }
            case REPEAT -> {
                cycles = repeatCycles(token.length());
                cut = repeatCut();
            }
            case LITERAL_MATCH -> {
                cycles = c.literalMatch() + wraps(at + 1, token.length() - 1, token.value());
                cut = c.cutLiteralMatch();
            }
            case COPY -> {
                cycles = c.copy();
                cut = c.cutCopy();
            }
            case MATCH -> {
                if (token.value() <= options.near()) {
                    cycles = c.near() + wraps(at, token.length(), token.value());
                    cut = c.cutNear();
                }
            }
            default -> { }
        }
        return cycles + cut * crossings(at, token.length()) / 1024;
    }

    /** The price of a call that replays tokens of {@code cycles} cycles. */
    private int callPrice(int cycles) {
        return options.weight() > 0 ? 4 * options.weight() + c.call() + cycles : 4;
    }

    /** The token count after a token of {@code length} units begins at {@code at} with {@code begun} before it. */
    private int after(int at, int length, int begun) {
        if (!options.capped()) {
            return 0;
        }
        int edge = (at / options.period() + 1) * options.period();
        return at + length < edge ? begun + 1 : 0;
    }

    /**
     * The program over units [from, to) of the input, whose sources lie in
     * the section, and whose value at the end is {@code terminal}, one entry
     * a count of tokens begun.
     */
    Plan plan(int from, int to, long[] terminal) {
        int unit = options.unit();
        int levels = options.capped() ? options.cap() + 1 : 1;
        Matches matches = new Matches(input, from, to, options.reach(), options.near(),
                options.longest());
        Plan plan = new Plan(from, to - from, levels, matches);
        int size = to - from;
        long[][] cost = plan.cost;
        int[][] choice = plan.choice;
        for (int t = 0; t < levels; t++) {
            cost[t][size] = terminal[t];
        }
        int runMost = options.longestRun();
        for (int p = size - 1; p >= 0; p--) {
            int at = from + p;
            int edge = options.capped()
                    ? (at / options.period() + 1) * options.period() - from : Integer.MAX_VALUE;
            int repeat = 0;
            int repeatBytes = 1;
            if (codes.repeats() > 0) {
                repeat = Math.min(Math.min(matches.run[p], options.longest()), codes.repeats());
            } else if (options.jump()) {
                repeat = Math.min(matches.run[p], options.longest());
                repeatBytes = 2;
            } else if (unit == 1) {
                repeat = Math.min(matches.run[p], MaatFormat.RUN_MOST);
            }
            int literalMatch = 0;
            int literalOffset = 0;
            if (options.jump() && p + 1 < size && matches.nearOffset[p + 1] <= options.near()) {
                literalMatch = Math.min(matches.nearLength[p + 1], options.longest());
                literalOffset = matches.nearOffset[p + 1];
            }
            int near = matches.nearLength[p];
            int nearOffset = matches.nearOffset[p];
            int far = matches.farLength[p];
            int farCost = Token.cost(Token.Kind.MATCH, 1, matches.farOffset[p], unit,
                    options.near());
            int literals = Math.min(runMost, size - p);
            for (int t = 0; t < levels; t++) {
                if (options.capped() && t == options.cap()) {
                    cost[t][p] = INF;
                    continue;
                }
                int next = options.capped() ? t + 1 : 0;
                long best = INF;
                int pick = 0;
                for (int len = 1; len <= literals; len++) {
                    int q = p + len;
                    long value = price(head(len) + len * unit, c.literals(), c.cutLiterals(), at,
                            len) + cost[q < edge ? next : 0][q];
                    if (value < best) {
                        best = value;
                        pick = len << 3 | LITERALS;
                    }
                }
                for (int len = 1; len <= repeat; len++) {
                    int q = p + len;
                    long value = price(repeatBytes, repeatCycles(len), repeatCut(), at, len)
                            + cost[q < edge ? next : 0][q];
                    if (value < best) {
                        best = value;
                        pick = len << 3 | REPEAT;
                    }
                }
                for (int len = 1; len <= near; len++) {
                    int q = p + len;
                    long value = price(2, c.near(), c.cutNear(), at, len)
                            + wraps(at, len, nearOffset) + cost[q < edge ? next : 0][q];
                    if (value < best) {
                        best = value;
                        pick = len << 3 | NEAR;
                    }
                }
                for (int len = 1; len <= literalMatch; len++) {
                    int q = p + 1 + len;
                    long value = price(2 + unit, c.literalMatch(), c.cutLiteralMatch(), at, len + 1)
                            + wraps(at + 1, len, literalOffset) + cost[q < edge ? next : 0][q];
                    if (value < best) {
                        best = value;
                        pick = len << 3 | LITERAL_MATCH;
                    }
                }
                if (far > near) {
                    for (int len = near + 1; len <= far; len++) {
                        int q = p + len;
                        long value = price(farCost, c.far(), c.cutFar(), at, len)
                                + cost[q < edge ? next : 0][q];
                        if (value < best) {
                            best = value;
                            pick = len << 3 | FAR;
                        }
                    }
                }
                if (t == 0) {
                    plan.tokenCost[p] = best;
                    plan.tokenChoice[p] = pick;
                    for (Edge e : edges.getOrDefault(at, List.of())) {
                        if (e.end() <= to) {
                            long value = e.price() + cost[0][e.end() - from];
                            if (value < best) {
                                best = value;
                                pick = CALL;
                            }
                        }
                    }
                }
                cost[t][p] = best;
                choice[t][p] = pick;
            }
        }
        return plan;
    }

    /**
     * Writes the tokens of a planned section, from {@code begun} tokens
     * begun in its first period; returns the count where it ends.
     */
    int write(Plan plan, int begun) {
        return write(plan, begun, false);
    }

    /**
     * Writes the tokens of a planned section as {@link #write(Plan, int)}
     * does; where {@code closed} is set, a call ends before the section
     * ends, so no call is open at its end (SPEC.md 7).
     */
    int write(Plan plan, int begun, boolean closed) {
        int unit = options.unit();
        int p = 0;
        int t = begun;
        if (plan.cost[t][0] >= INF) {
            throw new IllegalArgumentException("no parse of units " + plan.from + " to "
                    + (plan.from + plan.size) + " keeps a cap of " + options.cap()
                    + " tokens in " + options.period() + " units");
        }
        while (p < plan.size) {
            int at = plan.from + p;
            long best = plan.cost[t][p];
            int pick = plan.choice[t][p];
            if ((pick & 7) == CALL) {
                // a call of the pass before; the calls below find it where
                // the stream of this pass has it
                best = plan.tokenCost[p];
                pick = plan.tokenChoice[p];
            }
            Token token = switch (pick & 7) {
                case LITERALS -> Token.literals(pick >>> 3, at);
                case REPEAT -> Token.repeat(pick >>> 3);
                case NEAR -> Token.match(pick >>> 3, plan.matches.nearOffset[p]);
                case LITERAL_MATCH -> Token.literalMatch((pick >>> 3) + 1,
                        plan.matches.nearOffset[p + 1], at);
                default -> Token.match(pick >>> 3, plan.matches.farOffset[p]);
            };
            int tokenEnd = -1;
            int first = -1;
            int deep = 0;
            if (options.copies()) {
                for (Integer source : candidates(copyIndex, key(at))) {
                    int length = copyLength(source, at, plan);
                    for (int len = length; len >= 1; len--) {
                        long value = price(4, c.copy(), c.cutCopy(), at, len)
                                + plan.cost[after(at, len, t)][p + len];
                        if (value < best) {
                            best = value;
                            token = Token.copy(len, source);
                        }
                    }
                }
            }
            if (options.calls() && (!options.capped() || t + 1 < options.cap())) {
                for (Integer from : candidates(callIndex, key(at))) {
                    int[] reach = replay(from, at, t, plan);
                    for (int k = 0; k < reach.length; k += 5) {
                        if (closed && reach[k] == plan.from + plan.size) {
                            continue;
                        }
                        long value = callPrice(reach[k + 4])
                                + plan.cost[reach[k + 2]][reach[k] - plan.from];
                        if (value < best) {
                            best = value;
                            token = Token.call(reach[k] - at, placed.get(from), reach[k + 1]);
                            tokenEnd = reach[k + 2];
                            first = from;
                            deep = reach[k + 3] + 1;
                        }
                    }
                }
            }
            if (found != null) {
                findCalls(plan, at, token.length(), closed);
            }
            emit(token, at, first, deep);
            if (token.kind() == Token.Kind.CALL) {
                t = tokenEnd;
            } else {
                t = after(at, token.length(), t);
            }
            total += best - plan.cost[t][p + token.length()];
            p += token.length();
            if (plan.cost[t][p] >= INF) {
                throw new IllegalStateException("the pass left the program's paths at unit " + at);
            }
        }
        return t;
    }

    /** Keeps each call at the {@code n} units from unit {@code at} on as an edge for the next pass. */
    private void findCalls(Plan plan, int at, int n, boolean closed) {
        Map<Integer, List<Edge>> into = found();
        for (int a = at; a < at + n; a++) {
            for (Integer from : candidates(callIndex, key(a))) {
                int[] reach = replay(from, a, 0, plan);
                for (int k = 0; k < reach.length; k += 5) {
                    if (closed && reach[k] == plan.from + plan.size) {
                        continue;
                    }
                    into.computeIfAbsent(a, x -> new ArrayList<>())
                            .add(new Edge(reach[k], callPrice(reach[k + 4])));
                }
            }
        }
    }

    /** The tail of the stream: a loop or the end code. */
    void tail(Token token) {
        stream.write(token);
        tokens.add(token);
        firsts.add(-1);
        depths.add(0);
    }

    /**
     * The places a call to the tokens from {@code first} on may end, as five
     * figures: the unit, the span in bytes, the count of tokens begun, how
     * deep the calls of the span go, and the cycles of the tokens it
     * replays. A replay stops at a call D deep, at
     * the end of the section, at a token that does not write the input
     * there, or at the cap; a call of the span is replayed whole or not at
     * all.
     */
    private int[] replay(int first, int at, int begun, Plan plan) {
        List<Integer> out = new ArrayList<>();
        if (stream.size() + 4 - placed.get(first) > MaatFormat.BACK_MOST) {
            return new int[0];
        }
        int here = at;
        int span = 0;
        int deep = 0;
        int count = begun + 1;                  // the call
        int cycles = 0;
        List<Integer> sequence = new ArrayList<>();
        for (int which = first; which < tokens.size(); which++) {
            Token token = tokens.get(which);
            if (span + sizes.get(which) > MaatFormat.SPAN_MOST) {
                break;
            }
            sequence.clear();
            sequence.add(which);
            if (token.kind() == Token.Kind.CALL) {
                if (depths.get(which) >= options.depth()) {
                    break;
                }
                leaves(firsts.get(which), token.span(), sequence);
            }
            int h = here;
            int n = count;
            int y = cycles;
            boolean fits = true;
            for (int k : sequence) {
                Token leaf = tokens.get(k);
                if (options.capped() && n >= options.cap()) {
                    fits = false;
                    break;
                }
                if (leaf.kind() == Token.Kind.CALL) {
                    n++;
                    y += c.call();
                    continue;
                }
                if (!writes(leaf, h, plan)) {
                    fits = false;
                    break;
                }
                y += replayed(leaf, h);
                n = after(h, leaf.length(), n);
                h += leaf.length();
            }
            if (!fits) {
                break;
            }
            here = h;
            count = n;
            cycles = y;
            span += sizes.get(which);
            deep = Math.max(deep, depths.get(which));
            out.add(here);
            out.add(span);
            out.add(count);
            out.add(deep);
            out.add(cycles);
        }
        int[] result = new int[out.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = out.get(i);
        }
        return result;
    }

    /**
     * Adds to {@code out} the tokens a span of {@code span} bytes from token
     * {@code first} on replays, in the order a decoder reads them: a call,
     * then the tokens of its span.
     */
    private void leaves(int first, int span, List<Integer> out) {
        int got = 0;
        for (int k = first; got < span; k++) {
            out.add(k);
            if (tokens.get(k).kind() == Token.Kind.CALL) {
                leaves(firsts.get(k), tokens.get(k).span(), out);
            }
            got += sizes.get(k);
        }
    }

    /** Whether a token other than a call, replayed at unit {@code here}, writes the input there. */
    private boolean writes(Token token, int here, Plan plan) {
        int length = token.length();
        if (here + length > plan.from + plan.size) {
            return false;
        }
        return switch (token.kind()) {
            case LITERALS -> sameUnits(here, token.value(), length);
            case COPY -> sameBytes(here, token.value(), length);
            case REPEAT -> here - 1 >= plan.from && sameUnits(here, here - 1, length);
            case LITERAL_MATCH -> input[here] == input[token.span()]
                    && here + 1 - token.value() >= plan.from
                    && sameUnits(here + 1, here + 1 - token.value(), length - 1);
            case MATCH -> here - token.value() >= plan.from
                    && sameUnits(here, here - token.value(), length);
            default -> false;
        };
    }

    private boolean sameUnits(int here, int there, int length) {
        for (int i = 0; i < length; i++) {
            if (input[here + i] != input[there + i]) {
                return false;
            }
        }
        return true;
    }

    private boolean sameBytes(int here, int source, int length) {
        int unit = options.unit();
        for (int i = 0; i < length; i++) {
            int value = 0;
            for (int b = 0; b < unit; b++) {
                value = value << 8 | stream.at(source + i * unit + b);
            }
            if (value != input[here + i]) {
                return false;
            }
        }
        return true;
    }

    /** How many units from {@code at} on the stream bytes from {@code source} on repeat. */
    private int copyLength(int source, int at, Plan plan) {
        int unit = options.unit();
        if (stream.size() + 4 - source > MaatFormat.BACK_MOST) {
            return 0;
        }
        int most = Math.min(options.longest(), plan.from + plan.size - at);
        most = Math.min(most, (stream.size() - source) / unit);
        int length = 0;
        while (length < most && sameBytes(at + length, source + length * unit, 1)) {
            length++;
        }
        return length;
    }

    private void emit(Token token, int at, int first, int deep) {
        int unit = options.unit();
        int start = stream.write(token);
        int size = stream.size() - start;
        if (token.kind() == Token.Kind.COPY) {
            copies++;
        }
        if (token.kind() == Token.Kind.CALL) {
            calls++;
            deepest = Math.max(deepest, deep);
        }
        if (token.kind() == Token.Kind.LITERALS && options.copies()) {
            for (int s = start + head(token.length()); s + 4 <= stream.size();
                    s += unit == 1 ? 1 : 2) {
                long key = 0;
                for (int b = 0; b < 4; b++) {
                    key = key << 8 | stream.at(s + b);
                }
                remember(copyIndex, key, s, 32);
            }
        }
        if (token.kind() != Token.Kind.CALL || options.depth() > 1) {
            remember(callIndex, key(at), tokens.size(), options.tries());
        }
        tokens.add(token);
        firsts.add(token.kind() == Token.Kind.CALL ? first : -1);
        depths.add(token.kind() == Token.Kind.CALL ? deep : 0);
        placed.add(start);
        sizes.add(size);
        starts.add(at);
    }

    /** The first four bytes of the input from unit {@code at} on, or -1 near the end. */
    private long key(int at) {
        int unit = options.unit();
        int count = 4 / unit;
        if (at + count > input.length) {
            return -1;
        }
        long key = 0;
        for (int i = 0; i < count; i++) {
            key = key << (8 * unit) | (input[at + i] & (unit == 4 ? 0xFFFFFFFFL : (1L << (8 * unit)) - 1));
        }
        return key;
    }

    private static void remember(Map<Long, ArrayDeque<Integer>> index, long key, int value, int most) {
        if (key < 0) {
            return;
        }
        ArrayDeque<Integer> list = index.computeIfAbsent(key, k -> new ArrayDeque<>());
        list.addFirst(value);
        if (list.size() > most) {
            list.removeLast();
        }
    }

    private static Iterable<Integer> candidates(Map<Long, ArrayDeque<Integer>> index, long key) {
        ArrayDeque<Integer> list = key < 0 ? null : index.get(key);
        return list == null ? List.of() : List.copyOf(list);
    }
}
