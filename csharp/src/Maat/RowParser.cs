namespace Maat;

/// <summary>
/// The parse of version 5: the tokens of the least price for each column of
/// a table, over their bytes at a weight and the cycles of 68k/MAAT_rows.S,
/// with calls to the tokens written before. go/maat/rowparser.go is the same
/// parse, and breaks a tie the same way.
/// </summary>
internal sealed class RowParser
{
    internal const long Never = 1L << 60;

    /// <summary>The units, at the least, of the copies of a loop that fits in
    /// the ring.</summary>
    private const int ShortLoop = 1024;

    /// <summary>The refills of a section with a loop behind it go
    /// on.</summary>
    private const int Endless = int.MaxValue;

    /// <summary>The most units a token can write, from how many units back,
    /// and what an added match adds.</summary>
    internal readonly record struct Source(short N, byte Off, short Add = 0);

    /// <summary>
    /// A section of a column: all of it, or the part before or behind the
    /// unit where the loop begins.
    ///
    /// Without a loop the refills go on for one past the last unit, and the
    /// last token runs a unit past that: a reader refills a ring a period
    /// ahead, and the units behind the column are free. With one the column
    /// is two sections, and the refills go on in the loop. A loop that fits
    /// in the ring is played once in the first section, and the second is
    /// copies of it, so that a pass is mostly one token.
    /// </summary>
    internal sealed class Column
    {
        internal readonly uint[] Units;
        internal readonly int Rows;     // the units of the column, with the copies of a short loop
        internal readonly int First;    // the first unit of the section
        internal readonly int Last;     // the refills end here
        internal readonly int End;      // the last token runs to here
        internal readonly Column? Loop; // the section behind the loop point

        // by unit, the units a skip, a repeat and a match two bytes back can
        // write; by unit and class, the longest match and the longest added
        // match
        internal readonly short[] Skips;
        internal readonly short[] Runs;
        internal readonly short[] Fills;
        private readonly Source[] matches;
        private readonly Source[] adds;

        private Column(uint[] units, int first, int last, int end, Column? loop)
        {
            Units = units;
            Rows = units.Length;
            First = first;
            Last = last;
            End = end;
            Loop = loop;
            Skips = new short[end + 1];
            Runs = new short[end + 1];
            Fills = new short[end + 1];
            matches = new Source[5 * (end + 1)];
            adds = new Source[4 * (end + 1)];
        }

        /// <summary>A column of units whose loop begins at unit loop, or
        /// -1.</summary>
        internal static Column Of(uint[] units, int loop, int refill, int ring)
        {
            int rows = units.Length;
            if (loop < 0)
            {
                int last = (rows + refill - 1) / refill * refill + refill;
                return new Column(units, 0, last, last + 1, null);
            }
            int size = rows - loop;
            if (size <= ring)
            {
                int copies = (ShortLoop + size - 1) / size;
                Array.Resize(ref units, rows + copies * size);
                for (int i = rows; i < units.Length; i++)
                {
                    units[i] = units[i - size];
                }
                loop = rows;
            }
            return new Column(units, 0, Endless, loop,
                    new Column(units, loop, Endless, units.Length, null));
        }

        /// <summary>The unit the last token of the column runs to.</summary>
        internal int Whole => Loop?.End ?? End;

        /// <summary>The five classes of matches at a unit.</summary>
        internal Span<Source> Matches(int q) => matches.AsSpan(5 * q, 5);

        /// <summary>The four classes of added matches at a unit.</summary>
        internal Span<Source> Adds(int q) => adds.AsSpan(4 * q, 4);

        /// <summary>Whether the refills end before a token is read at unit
        /// q.</summary>
        internal bool Over(int q, int fresh) => q > Last || (q == Last && fresh == 1);

        /// <summary>The unit a reader has at unit at of the output, before the
        /// section, in the passes behind the first: the end of the
        /// loop.</summary>
        private uint Again(int at) => Units[at + Rows - First];

        /// <summary>Whether the unit off units before unit i is the unit
        /// there, in every pass. A unit behind the column is free.</summary>
        internal bool Same(int i, int off)
        {
            int at = i - off;
            return at >= 0 && (i >= Rows
                    || (Units[i] == Units[at] && (at >= First || Units[i] == Again(at))));
        }

        /// <summary>The constant between unit i and the unit off units before
        /// it, the same in every pass, or 0 where an added match does not have
        /// one. i is below Rows.</summary>
        internal short Changed(int i, int off, bool bytes)
        {
            int at = i - off;
            if (at < 0)
            {
                return 0;
            }
            int by = (int)Units[i] - (int)Units[at];
            return (bytes && by is < -128 or > 127) || (at < First && Units[at] != Again(at))
                    ? (short)0 : (short)by;
        }

        /// <summary>The units behind the column that an added match of its
        /// last unit can write: at k = 1 a sum there is a byte too.</summary>
        internal int Ahead(int off, int add, bool bytes)
        {
            for (int i = 0; bytes && i < End - Rows; i++)
            {
                if ((int)Units[Rows - off + i % off] + (i / off + 1) * add is < 0 or > 255)
                {
                    return i;
                }
            }
            return End - Rows;
        }
    }

    /// <summary>A token in the stream: the units of its literals, its first
    /// byte, its bytes, and of a call how many are open at once in it, itself
    /// among them.</summary>
    private readonly record struct Written(RowToken Token, uint[] Literals, int At, int Size,
            int Deep);

    /// <summary>A call found at a unit in the pass before: where it ends, and
    /// its price.</summary>
    internal readonly record struct Edge(int Next, int Fresh, int Price);

    /// <summary>A place where a call may end: the unit, the bytes of its span,
    /// the cycles of the tokens in it, and the most calls open at once in
    /// it.</summary>
    private readonly record struct Ending(int Next, int Fresh, int Span, int Cycles, int Deep);

    /// <summary>The prices of a section. By whether a refill begins there, and
    /// by unit: the least price from the unit to the end, the price of the
    /// best token at the unit that is not a call, and that token.</summary>
    private sealed class Plan
    {
        internal long[][] Value = [[], []];
        internal long[][] Alone = [[], []];
        internal RowToken[][] Choice = [[], []];

        internal void Fits(int units)
        {
            if (Value[0].Length < units)
            {
                Value = [new long[units], new long[units]];
                Alone = [new long[units], new long[units]];
                Choice = [new RowToken[units], new RowToken[units]];
            }
        }
    }

    private readonly RowCost cost;
    private readonly RowFile.Codes codes;
    private readonly int weight; // cycles a byte
    private readonly int depth;
    private readonly int tries;
    private readonly bool calls;

    private readonly Plan front = new(); // of a column, or of the section before the loop point
    private readonly Plan behind = new();
    private readonly List<Written> tokens = [];
    private readonly Dictionary<uint, int[]> index = []; // the tokens by the first 4 bytes they write

    /// <summary>The bytes written so far.</summary>
    internal List<byte> Stream { get; } = [];

    /// <summary>The cycles of the turns of the columns so far.</summary>
    internal long Cycles { get; private set; }

    /// <summary>The bytes at the weight and the cycles so far.</summary>
    internal long Price { get; private set; }

    // the unit in hand of Prices: the least price so far, and its token
    private long low;
    private RowToken pick;

    // a reader in the replay of a call: where it is, and its cycles so far
    private int replayAt;
    private int replayFresh;
    private int replayCycles;

    /// <summary>A parser for the options, at a ring of ring bytes.</summary>
    internal RowParser(RowPacker.Options o, int ring)
    {
        cost = new RowCost(o.Unit, o.Refill / o.Unit, ring / o.Unit);
        codes = RowFile.Codes.At(o.Unit);
        weight = o.Weight;
        depth = o.Depth;
        tries = o.Tries;
        calls = !o.Plain;
    }

    /// <summary>A column with the matches of its units.</summary>
    internal Column Matched(uint[] units, int loop)
    {
        Column column = Column.Of(units, loop, cost.Refill, cost.Ring);
        for (Column? l = column; l != null; l = l.Loop)
        {
            FindMatches(l);
            FindAdds(l);
        }
        return column;
    }

    /// <summary>The matches of every unit in five classes, by what they cost:
    /// a fast source in the ring, the part of a fast source before the ring's
    /// end, all of it past that end, and the two of an odd offset at k =
    /// 1.</summary>
    private void FindMatches(Column l)
    {
        for (int off = 1; off <= cost.Ring && off < l.End; off++)
        {
            int n = 0;
            int first = cost.Slow(off) ? 3 : 0; // the class of a source in the ring
            for (int i = l.End - 1; i >= Math.Max(off, l.First); i--)
            {
                if (!l.Same(i, off))
                {
                    n = 0;
                    continue;
                }
                n = Math.Min(n + 1, RowFile.LongMost);
                if (off == cost.Ring)
                {
                    l.Skips[i] = (short)n;
                    continue;
                }
                if (off == 1 && codes.Repeats > 0)
                {
                    l.Runs[i] = (short)n;
                }
                Span<Source> m = l.Matches(i);
                int p = i % cost.Ring;
                if (p >= off)
                {
                    if (off * cost.Unit == 2)
                    {
                        l.Fills[i] = (short)n;
                    }
                    Longer(ref m[first], n, off);
                }
                else if (first == 3)
                {
                    Longer(ref m[4], n, off);
                }
                else
                {
                    Longer(ref m[1], Math.Min(n, off - p), off);
                    Longer(ref m[2], n, off);
                }
            }
        }
    }

    /// <summary>Sets a source to n units at off where it has fewer.</summary>
    private static void Longer(ref Source source, int n, int off, short add = 0)
    {
        if (n > source.N)
        {
            source = new Source((short)n, (byte)off, add);
        }
    }

    /// <summary>The longest added match of every unit in four classes: whether
    /// the source passes the ring's end, and whether its offset is
    /// slow.</summary>
    private void FindAdds(Column l)
    {
        for (int off = 1; off < cost.Ring && off < l.End; off++)
        {
            int n = 0, by = 0, slow = cost.Slow(off) ? 2 : 0;
            for (int i = Math.Min(l.End, l.Rows) - 1; i >= Math.Max(off, l.First); i--)
            {
                short sum = l.Changed(i, off, cost.Bytes);
                if (sum == 0)
                {
                    n = 0;
                    continue;
                }
                n = i == l.Rows - 1 ? 1 + l.Ahead(off, sum, cost.Bytes)
                        : sum == by ? Math.Min(n + 1, RowFile.LongMost) : 1;
                by = sum;
                Longer(ref l.Adds(i)[slow + (i % cost.Ring < off ? 1 : 0)], n, off, sum);
            }
        }
    }

    /// <summary>Prices every unit of a section from its end: the least sum of
    /// bytes at the weight and of cycles, over the tokens at the unit and the
    /// calls of the pass before. end and endFresh are the prices behind the
    /// last unit.</summary>
    private void Prices(Column l, Plan p, List<Edge>?[]? found, long end, long endFresh)
    {
        cost.Last = l.Last;
        p.Fits(l.End + 1);
        p.Value[0][l.End] = end;
        p.Value[1][l.End] = l.Last != Endless || l.End % cost.Refill == 0 ? endFresh : Never;
        for (int q = l.End - 1; q >= l.First; q--)
        {
            p.Value[1][q] = Never;
            for (int fresh = 0; fresh < (q % cost.Refill == 0 ? 2 : 1); fresh++)
            {
                if (l.Over(q, fresh))
                {
                    p.Value[fresh][q] = 0; // the last refill has run
                    continue;
                }
                low = Never;
                TokensAt(l, p, q, fresh);
                p.Alone[fresh][q] = low;
                p.Choice[fresh][q] = pick;
                if (found?[2 * q + fresh] is List<Edge> edges)
                {
                    foreach (Edge e in edges)
                    {
                        low = Math.Min(low, e.Price + p.Value[e.Fresh][e.Next]);
                    }
                }
                p.Value[fresh][q] = low;
            }
        }
    }

    /// <summary>Prices a token at a unit, and keeps the cheapest, the first of
    /// equal ones.</summary>
    private void Attempt(Plan p, int q, int fresh, RowToken t)
    {
        (int cycles, int next, int then) = cost.Step(q, fresh, t);
        long v = (long)weight * cost.Size(t) + cycles + p.Value[then][next];
        if (v < low)
        {
            low = v;
            pick = t;
        }
    }

    /// <summary>Tries the tokens at a unit, but for the calls.</summary>
    private void TokensAt(Column l, Plan p, int q, int fresh)
    {
        for (int n = 1; n <= Math.Min(codes.Literals, l.End - q); n++)
        {
            Attempt(p, q, fresh, new RowToken(RowKind.Literals, n, 0, 0));
        }
        Lengths(p, q, fresh, RowKind.Skip, new Source(l.Skips[q], 0), 1);
        for (int n = 1; n <= Math.Min(codes.Repeats, l.Runs[q]); n++)
        {
            Attempt(p, q, fresh, new RowToken(RowKind.Repeat, n, 1, 0));
        }
        // a class is tried at the lengths the cheaper ones leave
        ReadOnlySpan<Source> m = l.Matches(q);
        for (int k = 0; k < 5; k++)
        {
            Lengths(p, q, fresh, RowKind.Match, m[k], Cheaper(m, k) + 1);
        }
        int two = 2 / cost.Unit;
        if (m[0].Off != two)
        {
            // two bytes back is the fastest source of a refill
            Lengths(p, q, fresh, RowKind.Match, new Source(l.Fills[q], (byte)two), 1);
        }
        if (q + 1 < l.End)
        {
            m = l.Matches(q + 1);
            for (int k = 0; k < 5; k++)
            {
                Literal(p, q, fresh, m[k], Cheaper(m, k) + 1);
            }
            Literal(p, q, fresh, new Source(l.Skips[q + 1], 0), 1);
        }
        foreach (Source s in l.Adds(q))
        {
            for (int n = 2; n <= Math.Min(codes.AddMost, (int)s.N); n++)
            {
                Attempt(p, q, fresh, new RowToken(RowKind.Added, n, s.Off, s.Add));
            }
        }
    }

    /// <summary>The longest match of the classes at a unit that cost less than
    /// class k.</summary>
    private static int Cheaper(ReadOnlySpan<Source> m, int k)
    {
        int near = Math.Max(m[0].N, m[1].N);
        return k switch
        {
            0 => 0,
            1 or 3 => m[0].N,
            2 => near,
            _ => Math.Max(near, Math.Max(m[2].N, m[3].N)),
        };
    }

    /// <summary>Tries a match or a skip: every length a control byte has from
    /// from on, and the longest of a long form by where they end in a
    /// refill.</summary>
    private void Lengths(Plan p, int q, int fresh, RowKind kind, Source m, int from)
    {
        for (int n = from; n <= Math.Min(RowFile.MatchMost, (int)m.N); n++)
        {
            Attempt(p, q, fresh, new RowToken(kind, n, m.Off, 0));
        }
        for (int n = m.N; n > Math.Max(RowFile.MatchMost, m.N - cost.Refill); n--)
        {
            Attempt(p, q, fresh, new RowToken(kind, n, m.Off, 0));
        }
    }

    /// <summary>Tries a literal match, at every length from from
    /// on.</summary>
    private void Literal(Plan p, int q, int fresh, Source m, int from)
    {
        for (int n = from; n <= Math.Min(RowFile.MatchMost, (int)m.N); n++)
        {
            Attempt(p, q, fresh, new RowToken(RowKind.LiteralMatch, n + 1, m.Off, 0));
        }
    }

    /// <summary>The 4 bytes of the column at a unit, for the index of the
    /// tokens, or false behind the last of them.</summary>
    private bool Key(Column l, int q, out uint key)
    {
        key = 0;
        if (!calls || q + 4 / cost.Unit > l.Rows)
        {
            return false;
        }
        for (int i = q; i < q + 4 / cost.Unit; i++)
        {
            key = key << 8 * cost.Unit | l.Units[i];
        }
        return true;
    }

    /// <summary>The tokens of the index that begin with the 4 bytes of the
    /// column at a unit, the latest first.</summary>
    private int[] Candidates(Column l, int q) =>
            Key(l, q, out uint key) && index.TryGetValue(key, out int[]? list) ? list : [];

    /// <summary>Whether a token written before writes the units of the column
    /// at q.</summary>
    private bool Writes(Column l, in Written t, int q)
    {
        (RowKind kind, int n, int off, int add) = t.Token;
        if (q + n > l.End)
        {
            return false;
        }
        switch (kind)
        {
            case RowKind.Section:
                return false;
            case RowKind.Literals:
                for (int i = 0; i < n; i++)
                {
                    if (q + i < l.Rows && l.Units[q + i] != t.Literals[i])
                    {
                        return false;
                    }
                }
                return true;
            case RowKind.Added:
                if (q < off || (cost.Bytes && q >= l.Rows))
                {
                    return false;
                }
                for (int i = q; i < Math.Min(q + n, l.Rows); i++)
                {
                    if (l.Changed(i, off, cost.Bytes) != add)
                    {
                        return false;
                    }
                }
                return q + n <= l.Rows || q + n - l.Rows <= l.Ahead(off, add, cost.Bytes);
            case RowKind.Skip:
                return l.Skips[q] >= n || Same(l, q, q + n, cost.Ring);
            case RowKind.LiteralMatch:
                return (q >= l.Rows || l.Units[q] == t.Literals[0])
                        && Same(l, q + 1, q + n, off == 0 ? cost.Ring : off);
            default:
                return Same(l, q, q + n, off);
        }
    }

    private static bool Same(Column l, int from, int to, int off)
    {
        for (int i = from; i < to; i++)
        {
            if (!l.Same(i, off))
            {
                return false;
            }
        }
        return true;
    }

    /// <summary>The places where a call to the tokens from first on may
    /// end.</summary>
    private void Replay(Column l, int first, int q, int fresh, List<Ending> endings)
    {
        endings.Clear();
        if (Stream.Count + 4 - tokens[first].At > MaatFormat.BackMost)
        {
            return;
        }
        int span = 0, deep = 0;
        (replayAt, replayFresh, replayCycles) = (q, fresh, 0);
        for (int which = first; which < tokens.Count; which++)
        {
            Written t = tokens[which];
            if (span + t.Size > MaatFormat.SpanMost || t.Deep >= depth
                    || l.Over(replayAt, replayFresh) || !Run(l, which, false))
            {
                return;
            }
            span += t.Size;
            deep = Math.Max(deep, t.Deep);
            int spent = replayCycles;
            if (t.Token.Kind == RowKind.Call)
            {
                spent += cost.Shared - cost.Open; // it is the last token of the span
            }
            if (l.Over(replayAt, replayFresh))
            {
                spent -= RowCost.Unread; // the refills end before the return
            }
            endings.Add(new Ending(replayAt, replayFresh, span, spent, deep));
        }
    }

    /// <summary>Steps a reader over a token written before, and over the span
    /// of a call. ends is whether the token is the last of a span. It returns
    /// false where the token writes other units than those of the
    /// column.</summary>
    private bool Run(Column l, int which, bool ends)
    {
        Written t = tokens[which];
        if (t.Token.Kind != RowKind.Call)
        {
            if (!Writes(l, t, replayAt))
            {
                return false;
            }
            (int cycles, replayAt, replayFresh) = cost.Step(replayAt, replayFresh, t.Token);
            replayCycles += cycles;
            return true;
        }
        replayCycles += ends ? cost.Shared : cost.Open;
        int sum = 0;
        for (int k = t.Token.Off; sum < t.Token.N; k++)
        {
            sum += tokens[k].Size;
            if (!Run(l, k, sum == t.Token.N))
            {
                return false;
            }
        }
        return true;
    }

    /// <summary>Writes a section along the prices of its plan, from unit q on,
    /// and returns where it ends. A call is written where it costs less than
    /// the token beside it. The calls it finds are added to found, for the
    /// plan of the next pass.</summary>
    private (int Q, int Fresh) Write(Column l, Plan p, List<Edge>?[]? found, int q, int fresh)
    {
        cost.Last = l.Last;
        List<Ending> endings = [];
        while (q < l.End && !l.Over(q, fresh))
        {
            long least = p.Alone[fresh][q];
            RowToken t = p.Choice[fresh][q];
            int deep = 0;
            (int cycles, int next, int then) = cost.Step(q, fresh, t);
            foreach (int first in Candidates(l, q))
            {
                Replay(l, first, q, fresh, endings);
                foreach (Ending e in endings)
                {
                    long v = 4L * weight + cost.Open + e.Cycles + p.Value[e.Fresh][e.Next];
                    if (v < least)
                    {
                        least = v;
                        deep = e.Deep + 1;
                        t = new RowToken(RowKind.Call, e.Span, first, 0);
                        (cycles, next, then) = (cost.Open + e.Cycles, e.Next, e.Fresh);
                    }
                }
            }
            if (found != null)
            {
                FindCalls(l, found, q, next, endings);
            }
            Emit(l, t, q, deep);
            Cycles += cycles;
            Price += cycles + (long)weight * cost.Size(t);
            (q, fresh) = (next, then);
        }
        return (q, fresh);
    }

    /// <summary>Adds the calls at the units from q to next.</summary>
    private void FindCalls(Column l, List<Edge>?[] found, int q, int next, List<Ending> endings)
    {
        for (int at = q; at < next; at++)
        {
            int[] firsts = Candidates(l, at);
            for (int fresh = 0; fresh < (at % cost.Refill == 0 ? 2 : 1); fresh++)
            {
                foreach (int first in firsts)
                {
                    Replay(l, first, at, fresh, endings);
                    foreach (Ending e in endings)
                    {
                        (found[2 * at + fresh] ??= []).Add(new Edge(e.Next, e.Fresh,
                                4 * weight + cost.Open + e.Cycles));
                    }
                }
            }
        }
    }

    /// <summary>Appends a token to the stream, and its place to the
    /// index.</summary>
    private void Emit(Column l, RowToken t, int q, int deep)
    {
        int at = Stream.Count, n = t.N;
        int back = t.Off == 0 ? 0 : 256 - cost.Unit * t.Off; // the offset byte, 0 for a skip
        uint[] literals = [];
        switch (t.Kind)
        {
            case RowKind.Literals:
                if (cost.Bytes)
                {
                    Put(2 * n + 95);
                }
                else
                {
                    Put(2 * n - 1, 0);
                }
                literals = Literals(l, q, n);
                break;
            case RowKind.Repeat:
                Put(2 * n - 1);
                break;
            case RowKind.Added when cost.Bytes:
                Put(2 * (codes.Repeats + n - 1) - 1, back, t.Add);
                break;
            case RowKind.Added:
                Put(2 * n - 1, back, t.Add >> 8, t.Add);
                break;
            case RowKind.LiteralMatch:
                Put(2 * (n - 1), back);
                literals = Literals(l, q, 1);
                break;
            case RowKind.Call:
                int w = at + 4 - tokens[t.Off].At;
                Put(0, n, w >> 8, w);
                break;
            default:
                if (n <= RowFile.MatchMost)
                {
                    Put(256 - 2 * n, back);
                }
                else
                {
                    Put(0x80, back, (65536 - 2 * n) >> 8, 65536 - 2 * n);
                }
                break;
        }
        if (Key(l, q, out uint key))
        {
            int[] before = Candidates(l, q);
            int[] latest = new int[Math.Min(before.Length + 1, tries)];
            latest[0] = tokens.Count;
            before.AsSpan(0, latest.Length - 1).CopyTo(latest.AsSpan(1));
            index[key] = latest;
        }
        tokens.Add(new Written(t, literals, at, Stream.Count - at, deep));
    }

    private void Put(params ReadOnlySpan<int> values)
    {
        foreach (int v in values)
        {
            Stream.Add((byte)v);
        }
    }

    /// <summary>Writes the n units at q, with zeros behind the column, and
    /// returns them.</summary>
    private uint[] Literals(Column l, int q, int n)
    {
        uint[] units = new uint[n];
        for (int i = 0; i < n; i++)
        {
            units[i] = q + i < l.Rows ? l.Units[q + i] : 0;
            if (!cost.Bytes)
            {
                Put((int)units[i] >> 8);
            }
            Put((int)units[i]);
        }
        return units;
    }

    /// <summary>Plans a column: a section without a loop, or the section
    /// behind the loop point and then the one before it. It returns the least
    /// price.</summary>
    internal long Planned(Column l, List<Edge>?[]? found)
    {
        if (l.Loop == null)
        {
            Prices(l, front, found, 0, 0);
            return front.Value[1][0];
        }
        // the value of a section's last unit is that of the section behind
        long again = RowFile.GoTo * (long)weight + cost.Back;
        Prices(l.Loop, behind, found, again, again);
        Prices(l, front, found, behind.Value[0][l.End], behind.Value[1][l.End]);
        return front.Value[1][0];
    }

    /// <summary>Writes a planned column. Where it has a loop, the go to behind
    /// the loop moves the stream back to the first token of it.</summary>
    internal void WritePlanned(Column l, List<Edge>?[]? found)
    {
        // the state before the first refill is a skip at its end
        Cycles += cost.ReadsFirst;
        Price += cost.ReadsFirst;
        (int q, int fresh) = Write(l, front, found, 0, 1);
        if (l.Loop == null)
        {
            return;
        }
        Section();
        int first = Stream.Count;
        Write(l.Loop, behind, found, q, fresh);
        GoTo(Stream.Count + RowFile.GoTo - first);
        Cycles += cost.Back;
        Price += RowFile.GoTo * (long)weight + cost.Back;
    }

    /// <summary>Writes a go to of so many bytes back, or the end token at
    /// 0.</summary>
    internal void GoTo(int back)
    {
        Put(0, 0, back >> 24, back >> 16, back >> 8, back);
        Section();
    }

    private void Section() =>
            tokens.Add(new Written(new RowToken(RowKind.Section, 0, 0, 0), [], Stream.Count, 0, 0));

    /// <summary>The tokens of the stream, but for the go tos and the end
    /// token.</summary>
    internal int Count => tokens.Count(t => t.Token.Kind != RowKind.Section);

    /// <summary>The calls among them.</summary>
    internal int CallCount => tokens.Count(t => t.Token.Kind == RowKind.Call);

    /// <summary>The most frames open at once.</summary>
    internal int Frames()
    {
        int most = 0;
        foreach (Written t in tokens)
        {
            if (t.Token.Kind == RowKind.Call)
            {
                most = Math.Max(most, Frames(t.Token, 1));
            }
        }
        return most;
    }

    /// <summary>The most frames open at once in the span of a call read with
    /// open of them, its frame among them.</summary>
    private int Frames(RowToken call, int open)
    {
        int most = open, sum = 0;
        for (int k = call.Off; sum < call.N; k++)
        {
            Written inner = tokens[k];
            sum += inner.Size;
            if (inner.Token.Kind == RowKind.Call)
            {
                // the last token of a span goes on in its frame
                most = Math.Max(most, Frames(inner.Token, open + (sum < call.N ? 1 : 0)));
            }
        }
        return most;
    }
}
