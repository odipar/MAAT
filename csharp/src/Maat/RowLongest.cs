namespace Maat;

/// <summary>
/// The rows of a table: this counts the cycles of each row, and makes the
/// longest one shorter. A row is a call of MAAT_rows_next, which refills the
/// column of its turn, and the cycles of the caller, Options.Busy. Behind the
/// last pass the packer exchanges the turns of columns, so that a long refill
/// runs in a row with few other cycles. Then it writes the columns again with a
/// goal for every row. A refill has a limit for it: the goal less the other
/// cycles of its row. go/maat/rowlongest.go is the same search.
///
/// A turn is the place of a column in the file, and a period is the rows from
/// one refill of a column to its next.
///
/// The plays of a loop begin at different rows of a period, unless the loop is
/// a whole number of periods. A row then has the refill of another column in
/// each play, up to the play that begins at the same row of a period as the
/// first one. The rows of all these plays are counted. The longest of them all
/// becomes shorter first, and then that of the first plays.
/// </summary>
internal sealed class RowTurns
{
    private const int Goals = 8;         // the goals of a round
    private const int Rounds = 4;        // the most rounds
    private const int Plays = 4;         // the first plays of a loop, or of its copies
    private const int Counted = 1 << 20; // the most rows that are counted, if the first plays have fewer
    private const int Above = 1 << 30;   // added to a row behind the first plays that is too long

    private readonly RowPacker.Options o;
    private readonly int ring;
    private readonly RowParser.Column[] columns;
    private readonly int period;
    private readonly int[] rows;  // by turn, its row in a period
    private readonly int[] turns; // by row of a period, its turns
    private readonly int[] busy;  // by row, the cycles beside the turns, with the plays of a loop
    private readonly int first;   // the rows of the table and of the first plays
    private readonly bool shifts; // the plays begin at different rows of a period
    private int near;             // the rows that a goal is for, from the first one
    private int most;             // the most cycles of the rows behind them
    private int idle;             // the longest row without a turn, of those that a goal is for

    /// <summary>
    /// The columns as one parser writes them: the limits of the refills of each
    /// column, or null, its turn, the cycles of its refills, those of all
    /// tokens, and those of the longest row.
    /// </summary>
    internal sealed class Try(RowParser parser, long[][]? limits, int[] turns)
    {
        internal RowParser Parser { get; } = parser;

        internal long[][]? Limits { get; } = limits;

        internal int[] Turns { get; } = turns;

        internal int[][] Refills { get; } = new int[turns.Length][];

        internal long Cycles { get; set; }

        internal int Longest { get; set; }

        /// <summary>The column of each turn.</summary>
        internal int[] Owner()
        {
            int[] owner = new int[Turns.Length];
            for (int j = 0; j < owner.Length; j++)
            {
                owner[Turns[j]] = j;
            }
            return owner;
        }
    }

    /// <summary>The rows of a table with columns of size bytes. With fewer
    /// columns than rows in a period the first row has the last idle turn of
    /// the period before. With more some rows have two turns or
    /// more.</summary>
    internal RowTurns(RowPacker.Options o, int ring, RowParser.Column[] columns, int size)
    {
        (this.o, this.ring, this.columns) = (o, ring, columns);
        period = o.Refill / o.Width;
        rows = new int[columns.Length];
        turns = new int[period];
        for (int turn = 0; turn < rows.Length; turn++)
        {
            rows[turn] = rows.Length < period ? turn + 1 : turn * period / rows.Length;
            turns[rows[turn]]++;
        }
        int once = size / o.Width, all = once;
        first = once;
        if (columns[0].Loop is RowParser.Column l)
        {
            int play = (l.End - l.First) * o.Unit / o.Width;
            int same = (play | period) & -(play | period); // the rows that both are a multiple of
            shifts = same < period;
            first = Math.Max(once, (int)((l.End + (Plays - 1L) * (l.End - l.First)) * o.Unit / o.Width));
            long every = first + (period / same + 1L - Plays) * play;
            all = (int)Math.Max(first, Math.Min(every, Counted));
        }
        busy = new int[all];
        o.Busy?.CopyTo(busy, 0);
        int loop = once - o.Loop / o.Width;
        for (int n = once; n < all; n++)
        {
            busy[n] = busy[n - loop];
        }
        RowCost cost = new(o.Unit, o.Refill / o.Unit, ring / o.Unit, RowHalf.Whole,
                !o.NoAdded);
        for (int n = 0; n < all; n++)
        {
            busy[n] += cost.Beside(n / period, n % period, turns[n % period]);
        }
        GoalFor(all, int.MaxValue);
    }

    /// <summary>Makes the first near rows those that a goal is for, with the
    /// most cycles of the rows behind them.</summary>
    private void GoalFor(int near, int most)
    {
        (this.near, this.most, idle) = (near, most, 0);
        for (int n = 0; n < near; n++)
        {
            if (turns[n % period] == 0)
            {
                idle = Math.Max(idle, busy[n]);
            }
        }
    }

    /// <summary>The streams with the shortest longest row, of all rows and then
    /// of the first plays of a loop. kept is those of the least price, and the
    /// others are at most Extra thousandths longer. before is the last pass, and
    /// plans are its plans.</summary>
    internal Try Shorten(Try kept, RowParser before, RowParser.Plan[][] plans)
    {
        int size = kept.Parser.Stream.Count;
        long longer = size + (long)size * o.Extra / 1000;
        Try from = Rows(before);
        Exchange(from);
        Try? best = Shortest(from, plans, kept.Longest, longer);
        from = best ?? from;
        if (first < busy.Length && from.Longest <= kept.Longest)
        {
            GoalFor(first, from.Longest);
            Count(from);
            best = Shortest(from, plans, from.Longest, longer) ?? best;
            GoalFor(busy.Length, int.MaxValue);
        }
        if (best == null)
        {
            return kept;
        }
        Count(best);
        return best;
    }

    /// <summary>The try with the shortest longest row, from one try on, or null
    /// where all rows are as long as longest or the streams longer than size.
    /// Each round writes the columns for goals below the longest row so far, and
    /// the best of them is the start of the next round.</summary>
    private Try? Shortest(Try from, RowParser.Plan[][] plans, int longest, long size)
    {
        Try? best = null;
        void Keep(Try t)
        {
            if (t.Longest < longest && t.Parser.Stream.Count <= size)
            {
                (best, longest) = (t, t.Longest);
            }
        }
        Keep(from);
        for (int round = 0; round < Rounds && from.Longest > idle; round++)
        {
            Try[] tries = new Try[Goals];
            Try? start = best;
            Parallel.For(0, Goals, RowPacker.AtOnce, i =>
            {
                long less = (long)from.Longest * (i + 1) * (i + 1) / 400;
                tries[i] = Write(from, plans, from.Longest - Math.Max(1, less));
                Exchange(tries[i]);
            });
            foreach (Try t in tries)
            {
                Keep(t);
            }
            if (best == null || best == start)
            {
                break;
            }
            from = best;
        }
        return best;
    }

    /// <summary>Writes the columns for a goal, with the turns of a try
    /// before.</summary>
    private Try Write(Try from, RowParser.Plan[][] plans, long goal)
    {
        RowParser parser = new(o, ring);
        long[][] limits = new long[columns.Length][];
        for (int j = 0; j < columns.Length; j++)
        {
            limits[j] = Limits(from, j, goal);
            parser.ColumnAt(from.Turns[j]).WriteBelow(columns[j], plans[j], limits[j]);
        }
        if (o.Loop < 0)
        {
            parser.GoTo(0);
        }
        Try t = new(parser, limits, [.. from.Turns]);
        Count(t);
        return t;
    }

    /// <summary>The most cycles of each refill of column j for a goal. The
    /// refills of a row share the cycles that it is above the goal or below it.
    /// Where the plays of a loop begin at different rows of a period, a limit of
    /// the try before is not raised again, unless that try is above
    /// it.</summary>
    private long[] Limits(Try t, int j, long goal)
    {
        RowParser.Column l = columns[j];
        int[] refills = t.Refills[j];
        int refill = o.Refill / o.Unit, first = l.Loop?.First ?? 0, end = l.Loop?.End ?? l.End;
        long[] limits = new long[end / refill + 1];
        for (int i = 0; i < limits.Length; i++)
        {
            limits[i] = shifts && t.Limits != null ? Math.Max(t.Limits[j][i], refills[i])
                    : RowParser.Never;
        }
        int row = rows[t.Turns[j]];
        for (int i = 1, n = row; i < refills.Length && n < busy.Length; i++, n += period)
        {
            long all = 0;
            for (int k = 0; k < columns.Length; k++)
            {
                all += rows[t.Turns[k]] == row ? t.Refills[k][i] : 0;
            }
            long over = busy[n] + all - (n < near ? goal : most);
            // a refill of a later play is one of the first, or parts of two
            int unit = i * refill;
            if (l.Loop != null && unit + refill > end)
            {
                unit = first + (unit - first) % (end - first);
            }
            int a = unit / refill, b = (unit + refill - 1) / refill;
            if (l.Loop != null && unit + refill > end)
            {
                b = first / refill;
            }
            if (a == b)
            {
                long less = (over * refills[i] + (over > 0 ? all - 1 : 0)) / all;
                limits[a] = Math.Min(limits[a], refills[a] - less);
            }
            else if (over > 0)
            {
                limits[a] = Math.Min(limits[a], refills[a] - (over + 1) / 2);
                limits[b] = Math.Min(limits[b], refills[b] - (over + 1) / 2);
            }
        }
        return limits;
    }

    /// <summary>The rows of the columns that a parser wrote, in
    /// order.</summary>
    internal Try Rows(RowParser parser)
    {
        Try t = new(parser, null, [.. Enumerable.Range(0, columns.Length)]);
        Count(t);
        return t;
    }

    /// <summary>Counts the cycles of every refill, and of the longest
    /// row.</summary>
    private void Count(Try t)
    {
        (t.Cycles, t.Longest) = (0, idle);
        for (int j = 0; j < columns.Length; j++)
        {
            (t.Refills[j], long cycles) = t.Parser.ColumnAt(t.Turns[j]).RefillsOf(columns[j], j,
                    (busy.Length - 1) / period + 2);
            t.Cycles += cycles;
        }
        int[] owner = t.Owner();
        for (int turn = 0; turn < owner.Length; turn++)
        {
            t.Longest = Math.Max(t.Longest, Longest(t, owner, turn, owner[turn]));
        }
    }

    /// <summary>Exchanges the turns of columns as long as the longest row
    /// becomes shorter, where the options have Busy. The halves of a page
    /// differ in cycles, so with two rings a page it counts the rows
    /// again.</summary>
    private void Exchange(Try t)
    {
        if (o.Busy == null)
        {
            return;
        }
        int[] owner = t.Owner();
        int[][] cycles = new int[owner.Length][]; // by turn and column: of the longest row
        void Fill(int turn) =>
                cycles[turn] = [.. Enumerable.Range(0, owner.Length).Select(j =>
                        Longest(t, owner, turn, j))];
        for (int turn = 0; turn < owner.Length; turn++)
        {
            Fill(turn);
        }
        for (bool moved = true; moved;)
        {
            int start = 0;
            for (int turn = 0; turn < owner.Length; turn++)
            {
                if (cycles[turn][owner[turn]] > cycles[start][owner[start]])
                {
                    start = turn;
                }
            }
            t.Longest = Math.Max(idle, cycles[start][owner[start]]);
            int row = rows[start];
            moved = false;
            for (; !moved && t.Longest > idle && start < rows.Length && rows[start] == row; start++)
            {
                moved = Move(cycles, owner, start);
            }
            for (int turn = 0; turn < owner.Length; turn++)
            {
                if ((turn > 0 && rows[turn - 1] == rows[turn])
                        || (turn + 1 < owner.Length && rows[turn + 1] == rows[turn]))
                {
                    Fill(turn); // the row has another turn, whose column is another one
                }
            }
        }
        for (int turn = 0; turn < owner.Length; turn++)
        {
            t.Turns[owner[turn]] = turn;
        }
        if (t.Parser.IsPairs)
        {
            Count(t);
        }
    }

    /// <summary>Moves the column of turn start to another turn, the column of
    /// that one to a third, and so on up to the first turn, in as few steps as
    /// there are. Each of these rows is shorter than the row of turn start was.
    /// It reports whether there is such a way.</summary>
    private bool Move(int[][] cycles, int[] owner, int start)
    {
        int[] from = new int[owner.Length]; // the turn whose column moves to a turn, or -1
        Array.Fill(from, -1);
        bool[] seen = new bool[period]; // by row, of which one column moves
        seen[rows[start]] = true;
        Queue<int> queue = new([start]);
        while (from[start] < 0)
        {
            if (!queue.TryDequeue(out int mover))
            {
                return false;
            }
            int j = owner[mover];
            for (int to = 0; to < owner.Length; to++)
            {
                if ((to == start || !seen[rows[to]])
                        && cycles[to][j] < cycles[start][owner[start]])
                {
                    from[to] = mover;
                    seen[rows[to]] = true;
                    queue.Enqueue(to);
                }
            }
        }
        int turn = start, first = owner[start];
        for (; from[turn] != start; turn = from[turn])
        {
            owner[turn] = owner[from[turn]];
        }
        owner[turn] = first;
        return true;
    }

    /// <summary>The cycles of the longest of the rows of a turn that a goal is
    /// for, with column j in it, or Above more than a row behind them that is
    /// too long. A row has the columns of its other turns too.</summary>
    private int Longest(Try t, int[] owner, int turn, int j)
    {
        List<int[]> all = [t.Refills[j]];
        for (int other = 0; other < owner.Length; other++)
        {
            if (other != turn && rows[other] == rows[turn])
            {
                all.Add(t.Refills[owner[other]]);
            }
        }
        int longest = 0, behind = 0;
        for (int i = 1, n = rows[turn]; n < busy.Length; i++, n += period)
        {
            int cycles = busy[n];
            foreach (int[] refills in all)
            {
                cycles += refills[i];
            }
            if (n < near)
            {
                longest = Math.Max(longest, cycles);
            }
            else
            {
                behind = Math.Max(behind, cycles);
            }
        }
        return behind > most ? Above + behind : longest;
    }
}

internal sealed partial class RowParser
{
    /// <summary>Whether the halves of a page differ, with two rings a
    /// page.</summary>
    internal bool IsPairs => halves[0] != halves[1];

    /// <summary>The cycles of the first n refills of column j, and those of its
    /// tokens. A loop is played up to the last of these refills.</summary>
    internal (int[] Refills, long Cycles) RefillsOf(Column l, int j, int n)
    {
        cost.Last = l.Last;
        Refills refills = new();
        Reader r = new() { Fresh = 1, Refills = refills };
        CountIn(r, cost.ReadsFirst);
        (int which, int end) = TokensOf(j);
        for (; which < end && tokens[which].Token.Kind != RowKind.Section; which++)
        {
            Run(r, which, false);
        }
        long cycles = 0;
        while (l.Loop != null && cost.TurnAt(r.Q, r.Fresh) < n)
        {
            for (int k = which + 1; tokens[k].Token.Kind != RowKind.Section; k++)
            {
                Run(r, k, false);
            }
            CountIn(r, cost.Back); // the go to
            if (cycles == 0)
            {
                cycles = cost.ReadsFirst + r.Cycles + cost.Back;
            }
        }
        int[] first = [.. refills.Cycles[..n]];
        return (first, l.Loop == null ? first.Sum(refill => (long)refill) : cycles);
    }
}
