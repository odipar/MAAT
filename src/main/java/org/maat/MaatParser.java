package org.maat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 */
final class MaatParser {

    static final int INF = Integer.MAX_VALUE / 4;

    private static final int LITERALS = 1;
    private static final int REPEAT = 2;
    private static final int NEAR = 3;
    private static final int FAR = 4;

    /**
     * How a stream is parsed. A period of 0 leaves the parse without a cap;
     * {@code depth} is D, and {@code tries} the latest tokens a call is
     * tried at.
     */
    record Options(int unit, int reach, int period, int cap, boolean calls, boolean copies,
                   int depth, int tries) {
        boolean capped() {
            return cap > 0;
        }
    }

    /** The program over one section of the input. */
    static final class Plan {
        final int from;
        final int size;
        final int[][] cost;
        final int[][] choice;
        final Matches matches;

        Plan(int from, int size, int levels, Matches matches) {
            this.from = from;
            this.size = size;
            this.cost = new int[levels][size + 1];
            this.choice = new int[levels][size];
            this.matches = matches;
        }

        /** The fewest bytes of the section where {@code begun} tokens have begun in its first period. */
        int value(int begun) {
            return cost[begun][0];
        }
    }

    private final int[] input;
    private final Options options;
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

    MaatParser(int[] input, Options options) {
        this.input = input;
        this.options = options;
        this.stream = new MaatStream(input, options.unit());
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
    Plan plan(int from, int to, int[] terminal) {
        int unit = options.unit();
        int levels = options.capped() ? options.cap() + 1 : 1;
        Matches matches = new Matches(input, from, to, options.reach());
        Plan plan = new Plan(from, to - from, levels, matches);
        int size = to - from;
        int[][] cost = plan.cost;
        int[][] choice = plan.choice;
        for (int t = 0; t < levels; t++) {
            cost[t][size] = terminal[t];
        }
        int head = MaatFormat.runHead(unit);
        int runMost = MaatFormat.runMost(unit);
        for (int p = size - 1; p >= 0; p--) {
            int at = from + p;
            int edge = options.capped()
                    ? (at / options.period() + 1) * options.period() - from : Integer.MAX_VALUE;
            int repeat = unit == 1 ? Math.min(matches.run[p], MaatFormat.RUN_MOST) : 0;
            int near = matches.nearLength[p];
            int far = matches.farLength[p];
            int farCost = Token.cost(Token.Kind.MATCH, 1, matches.farOffset[p], unit);
            int literals = Math.min(runMost, size - p);
            for (int t = 0; t < levels; t++) {
                if (options.capped() && t == options.cap()) {
                    cost[t][p] = INF;
                    continue;
                }
                int next = options.capped() ? t + 1 : 0;
                int best = INF;
                int pick = 0;
                for (int len = 1; len <= literals; len++) {
                    int q = p + len;
                    int value = head + len * unit + cost[q < edge ? next : 0][q];
                    if (value < best) {
                        best = value;
                        pick = len << 3 | LITERALS;
                    }
                }
                for (int len = 1; len <= repeat; len++) {
                    int q = p + len;
                    int value = 1 + cost[q < edge ? next : 0][q];
                    if (value < best) {
                        best = value;
                        pick = len << 3 | REPEAT;
                    }
                }
                for (int len = 1; len <= near; len++) {
                    int q = p + len;
                    int value = 2 + cost[q < edge ? next : 0][q];
                    if (value < best) {
                        best = value;
                        pick = len << 3 | NEAR;
                    }
                }
                if (far > near) {
                    for (int len = near + 1; len <= far; len++) {
                        int q = p + len;
                        int value = farCost + cost[q < edge ? next : 0][q];
                        if (value < best) {
                            best = value;
                            pick = len << 3 | FAR;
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
            int best = plan.cost[t][p];
            int pick = plan.choice[t][p];
            Token token = switch (pick & 7) {
                case LITERALS -> Token.literals(pick >>> 3, at);
                case REPEAT -> Token.repeat(pick >>> 3);
                case NEAR -> Token.match(pick >>> 3, plan.matches.nearOffset[p]);
                default -> Token.match(pick >>> 3, plan.matches.farOffset[p]);
            };
            int tokenEnd = -1;
            int first = -1;
            int deep = 0;
            if (options.copies()) {
                for (Integer source : candidates(copyIndex, key(at))) {
                    int length = copyLength(source, at, plan);
                    for (int len = length; len >= 1; len--) {
                        int value = 4 + plan.cost[after(at, len, t)][p + len];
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
                    for (int k = 0; k < reach.length; k += 4) {
                        if (closed && reach[k] == plan.from + plan.size) {
                            continue;
                        }
                        int value = 4 + plan.cost[reach[k + 2]][reach[k] - plan.from];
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
            emit(token, at, first, deep);
            if (token.kind() == Token.Kind.CALL) {
                t = tokenEnd;
            } else {
                t = after(at, token.length(), t);
            }
            p += token.length();
            if (plan.cost[t][p] >= INF) {
                throw new IllegalStateException("the pass left the program's paths at unit " + at);
            }
        }
        return t;
    }

    /** The tail of the stream: a loop or the end code. */
    void tail(Token token) {
        stream.write(token);
        tokens.add(token);
        firsts.add(-1);
        depths.add(0);
    }

    /**
     * The places a call to the tokens from {@code first} on may end, as
     * quadruples: the unit, the span in bytes, the count of tokens begun and
     * how deep the calls of the span go. A replay stops at a call D deep, at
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
            int c = count;
            boolean fits = true;
            for (int k : sequence) {
                Token leaf = tokens.get(k);
                if (options.capped() && c >= options.cap()) {
                    fits = false;
                    break;
                }
                if (leaf.kind() == Token.Kind.CALL) {
                    c++;
                    continue;
                }
                if (!writes(leaf, h, plan)) {
                    fits = false;
                    break;
                }
                c = after(h, leaf.length(), c);
                h += leaf.length();
            }
            if (!fits) {
                break;
            }
            here = h;
            count = c;
            span += sizes.get(which);
            deep = Math.max(deep, depths.get(which));
            out.add(here);
            out.add(span);
            out.add(count);
            out.add(deep);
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
        int most = Math.min(MaatFormat.MATCH_MOST, plan.from + plan.size - at);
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
            int head = MaatFormat.runHead(unit);
            for (int s = start + head; s + 4 <= stream.size(); s += unit == 1 ? 1 : 2) {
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
