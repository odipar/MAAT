package org.maat;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;

/**
 * The cycles of each row of a table, and the search for a shorter longest one.
 * A row is a call of MAAT_rows_next, which refills the column of its turn, and
 * the cycles of the caller, {@link RowPacker.Options#busy}. A turn is the
 * place of a column in the file, and a period is the rows from one refill of a
 * column to its next.
 *
 * <p>Behind the last pass the packer exchanges the turns of columns, so that a
 * long refill runs in a row with few other cycles. Then it writes the columns
 * again with a goal for every row. A refill has a limit for it: the goal less
 * the other cycles of its row. go/maat/rowlongest.go is the same search.
 *
 * <p>The plays of a loop begin at different rows of a period, unless the loop
 * is a whole number of periods. A row then has the refill of another column in
 * each play, up to the play that begins at the same row of a period as the
 * first one. The rows of all these plays are counted. The longest of them all
 * becomes shorter first, and then that of the first plays.
 */
final class RowLongest {

    /** The goals of a round. */
    private static final int GOALS = 8;

    /** The most rounds. */
    private static final int ROUNDS = 4;

    /** The first plays of a loop, or of its copies. */
    private static final int PLAYS = 4;

    /** The most rows that are counted, if the first plays have fewer. */
    private static final int COUNTED = 1 << 20;

    /** Added to a row behind the first plays that is too long. */
    private static final int ABOVE = 1 << 30;

    /**
     * The columns as one parser writes them: the limits of the refills of each
     * column, or null, its turn, the cycles of its refills, those of all
     * tokens, and those of the longest row.
     */
    static final class Try {
        final RowParser parser;
        final int @Nullable [][] limits;
        final int[] turns;
        final int[][] used;
        long cycles;
        int longest;

        private Try(RowParser parser, int @Nullable [][] limits, int[] turns) {
            this.parser = parser;
            this.limits = limits;
            this.turns = turns;
            used = new int[turns.length][];
        }

        /** The column of each turn. */
        int[] order() {
            int[] order = new int[turns.length];
            for (int j = 0; j < turns.length; j++) {
                order[turns[j]] = j;
            }
            return order;
        }
    }

    private final RowPacker.Options o;
    private final int ring;
    private final RowParser.Column[] columns;
    private final int period;
    private final int[] row;   // by turn, its row in a period
    private final int[] turns; // by row of a period, its turns
    private final int[] busy;  // by row, the cycles beside the turns, over the table and the plays of a loop
    private final int first;   // the rows of the table and of the first plays
    private final boolean shifts; // the plays begin at different rows of a period
    private int near; // the rows that a goal is for, from the first one
    private int most; // the most cycles of the rows behind them
    private int idle; // the longest row without a turn, of those that a goal is for

    /**
     * The rows of a table of columns of {@code size} bytes. With fewer columns
     * than rows in a period the first row has the last idle turn of the period
     * before. With more some rows have two turns or more.
     */
    RowLongest(RowPacker.Options o, int ring, RowParser.Column[] columns, int size) {
        this.o = o;
        this.ring = ring;
        this.columns = columns;
        period = o.refill() / o.width();
        row = new int[columns.length];
        turns = new int[period];
        for (int turn = 0; turn < row.length; turn++) {
            row[turn] = columns.length < period ? turn + 1 : turn * period / columns.length;
            turns[row[turn]]++;
        }
        int rows = Units.paddedLength(size, o.unit()) / o.width();
        int plays = rows;
        int counted = rows;
        int loop = rows - Math.max(0, o.loop()) / o.width();
        RowParser.Column l = columns[0].loop;
        int same = period; // the rows that a play and a period are both a multiple of
        if (l != null) {
            int play = (l.end - l.first) * o.unit() / o.width();
            same = Integer.lowestOneBit(play | period);
            plays = l.end * o.unit() / o.width() + (PLAYS - 1) * play;
            long every = plays + (long) (period / same + 1 - PLAYS) * play;
            counted = (int) Math.max(plays, Math.min(every, COUNTED));
        }
        first = plays;
        shifts = same < period;
        busy = o.busy() == null ? new int[counted] : Arrays.copyOf(o.busy(), counted);
        for (int n = rows; n < counted; n++) {
            busy[n] = busy[n - loop];
        }
        RowCost cost = new RowCost(o.unit(), o.refill() / o.unit(), ring / o.unit(),
                RowCost.Half.WHOLE, o.added());
        for (int n = 0; n < counted; n++) {
            busy[n] += cost.beside(n / period, n % period, turns[n % period]);
        }
        goalFor(counted, Integer.MAX_VALUE);
    }

    /**
     * Makes the first {@code near} rows those that a goal is for, with the
     * most cycles of the rows behind them.
     */
    private void goalFor(int near, int most) {
        this.near = near;
        this.most = most;
        idle = 0;
        for (int n = 0; n < near; n++) {
            if (turns[n % period] == 0) {
                idle = Math.max(idle, busy[n]);
            }
        }
    }

    /**
     * The writes with the shortest longest row, of all rows and then of the
     * first plays of a loop, of the columns that a parser wrote along the
     * plans of so many planners, or {@code kept} where it is as short.
     */
    Try shorten(Try kept, RowParser last, RowParser[] plans) {
        int size = kept.parser.stream.size();
        size += (int) ((long) size * o.extra() / 1000);
        Try from = rows(last);
        exchange(from);
        @Nullable Try best = shortest(from, plans, kept.longest, size);
        if (best != null) {
            from = best;
        }
        if (first < busy.length && from.longest <= kept.longest) {
            goalFor(first, from.longest);
            count(from);
            @Nullable Try found = shortest(from, plans, from.longest, size);
            if (found != null) {
                best = found;
            }
            goalFor(busy.length, Integer.MAX_VALUE);
        }
        return best == null ? kept : count(best);
    }

    /**
     * The try with the shortest longest row, from one try on, or null where
     * all rows are as long as {@code longest} or the streams longer than
     * {@code size}. Each round writes the columns for goals below the longest
     * row so far, and the best of them is the start of the next round.
     */
    private @Nullable Try shortest(Try from, RowParser[] plans, int longest, int size) {
        @Nullable Try best = null;
        int least = longest;
        if (from.longest < least && from.parser.stream.size() <= size) {
            best = from;
            least = from.longest;
        }
        for (int i = 0; i < ROUNDS && from.longest > idle; i++) {
            Try start = from;
            Try[] tries = IntStream.range(0, GOALS).parallel().mapToObj(k -> {
                int goal = start.longest - Math.max(1, start.longest * (k + 1) * (k + 1) / 400);
                Try found = write(start, plans, goal);
                exchange(found);
                return found;
            }).toArray(Try[]::new);
            for (Try found : tries) {
                if (found.longest < least && found.parser.stream.size() <= size) {
                    best = found;
                    from = found;
                    least = found.longest;
                }
            }
            if (from == start) {
                break;
            }
        }
        return best;
    }

    /** Writes the columns for a goal, with the turns of a try before. */
    private Try write(Try from, RowParser[] plans, int goal) {
        RowParser parser = new RowParser(o, ring);
        int[][] limits = new int[columns.length][];
        for (int j = 0; j < columns.length; j++) {
            limits[j] = limits(from, j, goal);
            parser.at(from.turns[j]).writtenBelow(columns[j], plans[j], limits[j]);
        }
        if (o.loop() < 0) {
            parser.goTo(0);
        }
        return count(new Try(parser, limits, from.turns.clone()));
    }

    /**
     * The most cycles of each refill of column {@code j} for a goal. The
     * refills of a row share the cycles that it is above the goal or below it.
     * Where the plays of a loop begin at different rows of a period, a limit
     * of the try before is not raised again, unless that try is above it.
     */
    private int[] limits(Try t, int j, int goal) {
        int[] used = t.used[j];
        int refill = o.refill() / o.unit();
        RowParser.Column loop = columns[j].loop;
        int first = loop == null ? 0 : loop.first;
        int end = loop == null ? columns[j].end : loop.end;
        int[] limits = new int[end / refill + 1];
        for (int i = 0; i < limits.length; i++) {
            limits[i] = shifts && t.limits != null ? Math.max(t.limits[j][i], used[i])
                    : Integer.MAX_VALUE;
        }
        int here = row[t.turns[j]];
        for (int i = 1; i < used.length; i++) {
            int n = (i - 1) * period + here;
            if (n >= busy.length) {
                break;
            }
            int all = 0;
            for (int k = 0; k < t.turns.length; k++) {
                if (row[t.turns[k]] == here) {
                    all += t.used[k][i];
                }
            }
            int over = busy[n] + all - (n < near ? goal : most);
            // a refill of a later play is one of the first, or parts of two
            int unit = i * refill;
            if (loop != null && unit + refill > end) {
                unit = first + (unit - first) % (end - first);
            }
            int a = unit / refill;
            int b = loop != null && unit + refill > end ? first / refill
                    : (unit + refill - 1) / refill;
            if (a == b) {
                long share = ((long) over * used[i] + (over > 0 ? all - 1 : 0)) / all;
                limits[a] = Math.min(limits[a], (int) (used[a] - share));
            } else if (over > 0) {
                limits[a] = Math.min(limits[a], used[a] - (over + 1) / 2);
                limits[b] = Math.min(limits[b], used[b] - (over + 1) / 2);
            }
        }
        return limits;
    }

    /** The rows of the columns that a parser wrote, in order. */
    Try rows(RowParser parser) {
        return count(new Try(parser, null, IntStream.range(0, columns.length).toArray()));
    }

    /** Counts the cycles of every refill, and of the longest row. */
    private Try count(Try t) {
        t.cycles = 0;
        t.longest = idle;
        for (int j = 0; j < columns.length; j++) {
            RowParser.Refills refills = t.parser.at(t.turns[j])
                    .refills(columns[j], j, (busy.length - 1) / period + 2);
            t.used[j] = refills.used();
            t.cycles += refills.cycles();
        }
        int[] owner = t.order();
        for (int turn = 0; turn < owner.length; turn++) {
            t.longest = Math.max(t.longest, longest(t, owner, turn, owner[turn]));
        }
        return t;
    }

    /**
     * Exchanges the turns of columns as long as the longest row becomes
     * shorter, where the options have the cycles of the caller. The halves of
     * a page differ in cycles, so with two rings a page it counts the rows
     * again.
     */
    private void exchange(Try t) {
        if (o.busy() == null) {
            return;
        }
        int[] owner = t.order();
        int[][] cycles = new int[owner.length][]; // by turn and column: of the longest row
        for (int turn = 0; turn < owner.length; turn++) {
            cycles[turn] = longest(t, owner, turn);
        }
        for (boolean moved = true; moved;) {
            int start = 0;
            for (int turn = 0; turn < owner.length; turn++) {
                if (cycles[turn][owner[turn]] > cycles[start][owner[start]]) {
                    start = turn;
                }
            }
            t.longest = Math.max(idle, cycles[start][owner[start]]);
            moved = false;
            int here = row[start];
            for (; !moved && t.longest > idle && start < owner.length && row[start] == here;
                    start++) {
                moved = move(cycles, owner, start);
            }
            for (int turn = 0; turn < owner.length; turn++) {
                if ((turn > 0 && row[turn - 1] == row[turn])
                        || (turn + 1 < owner.length && row[turn + 1] == row[turn])) {
                    // the row has another turn, whose column is another one
                    cycles[turn] = longest(t, owner, turn);
                }
            }
        }
        for (int turn = 0; turn < owner.length; turn++) {
            t.turns[owner[turn]] = turn;
        }
        if (o.stride(ring) == RowFile.PAIR_MOST) {
            count(t);
        }
    }

    /**
     * Moves the column of turn {@code start} to another turn, the column of
     * that one to a third, and so on up to the first turn, in as few steps as
     * there are. Each of these rows is shorter than the row of turn
     * {@code start} was. It returns whether there is such a way.
     */
    private boolean move(int[][] cycles, int[] owner, int start) {
        int[] from = new int[owner.length]; // the turn whose column moves to a turn, or -1
        Arrays.fill(from, -1);
        boolean[] seen = new boolean[period]; // by row, of which one column moves
        seen[row[start]] = true;
        Queue<Integer> queue = new ArrayDeque<>();
        queue.add(start);
        while (from[start] < 0) {
            Integer next = queue.poll();
            if (next == null) {
                return false;
            }
            int j = owner[next];
            for (int turn = 0; turn < owner.length; turn++) {
                if ((turn == start || !seen[row[turn]])
                        && cycles[turn][j] < cycles[start][owner[start]]) {
                    from[turn] = next;
                    seen[row[turn]] = true;
                    queue.add(turn);
                }
            }
        }
        int turn = start;
        int first = owner[start];
        for (; from[turn] != start; turn = from[turn]) {
            owner[turn] = owner[from[turn]];
        }
        owner[turn] = first;
        return true;
    }

    /** By column, the cycles of the longest of the rows of a turn with that column in it. */
    private int[] longest(Try t, int[] owner, int turn) {
        return IntStream.range(0, owner.length).map(j -> longest(t, owner, turn, j)).toArray();
    }

    /**
     * The cycles of the longest of the rows of a turn that a goal is for, with
     * column {@code j} in it, or {@link #ABOVE} more than a row behind them
     * that is too long. A row has the columns of its other turns too.
     */
    private int longest(Try t, int[] owner, int turn, int j) {
        int[][] used = IntStream.range(0, owner.length)
                .filter(other -> row[other] == row[turn])
                .mapToObj(other -> t.used[other == turn ? j : owner[other]])
                .toArray(int[][]::new);
        int longest = 0;
        int behind = 0;
        for (int i = 1, n = row[turn]; n < busy.length; i++, n += period) {
            int cycles = busy[n];
            for (int[] column : used) {
                cycles += column[i];
            }
            if (n < near) {
                longest = Math.max(longest, cycles);
            } else {
                behind = Math.max(behind, cycles);
            }
        }
        return behind > most ? ABOVE + behind : longest;
    }
}
