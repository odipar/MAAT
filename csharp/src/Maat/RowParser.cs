using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;

namespace Maat;

/// <summary>
/// The parse of version 5: the tokens of the least price for each column of
/// a table, over their bytes at a weight and the cycles of 68k/MAAT_rows.S,
/// with calls to the tokens written before. go/maat/rowparser.go is the same
/// parse, and breaks a tie the same way.
/// </summary>
internal sealed partial class RowParser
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
    /// among them. It writes the units from From on, up to the one before
    /// To.</summary>
    private readonly record struct Written(RowToken Token, uint[] Literals, int At, int Size,
            int Deep, int From, int To);

    /// <summary>The calls at the units of a column: where each ends, and its
    /// price. Of the calls at a unit that end at one place it has the
    /// cheapest.</summary>
    internal sealed class Calls(int units)
    {
        // by 2q + fresh the first call there, and by the place where a call
        // ends the last call to it
        private readonly int[] starts = new int[2 * units + 2];
        private readonly int[] last = new int[2 * units + 2];
        private readonly List<(int To, int Price)> all = [];
        private int begun;

        /// <summary>Begins the calls at a unit, 2q + fresh. The units come in
        /// order.</summary>
        internal void Begin(int at)
        {
            while (begun <= at)
            {
                starts[begun++] = all.Count;
            }
        }

        /// <summary>Adds a call to those of the last unit begun.</summary>
        internal void Add(int to, int price)
        {
            int e = last[to];
            if (e >= starts[begun - 1] && e < all.Count && all[e].To == to)
            {
                all[e] = (to, Math.Min(all[e].Price, price));
                return;
            }
            last[to] = all.Count;
            all.Add((to, price));
        }

        /// <summary>The least of low and the prices of the calls at a
        /// unit.</summary>
        internal long Least(int at, long low, long[][] value)
        {
            for (int e = starts[at]; e < starts[at + 1]; e++)
            {
                (int to, int price) = all[e];
                low = Math.Min(low, price + value[to & 1][to >> 1]);
            }
            return low;
        }
    }

    /// <summary>A place where a call may end: the unit, the bytes of its span,
    /// the cycles of the tokens in it, and the most calls open at once in it.
    /// With limits, Inside is the cycles of the call in the refill that reads
    /// it.</summary>
    private readonly record struct Ending(int Next, int Fresh, int Span, int Cycles, int Deep,
            int Inside);

    /// <summary>A reader at a unit of a section, with the cycles so far. Where
    /// Column is null the units of the tokens are not compared. Refills is
    /// null, or the cycles of each refill.</summary>
    private sealed class Reader
    {
        internal Column? Column;
        internal int Q;
        internal int Fresh;
        internal long Cycles;
        internal Refills? Refills;
    }

    /// <summary>The prices of a section. By whether a refill begins there, and
    /// by unit: the least price from the unit to the end, the price of the
    /// best token at the unit that is not a call, and that token.</summary>
    internal sealed class Plan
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

    private readonly RowCost[] halves; // of the even columns and of the odd ones
    private RowCost cost;              // of the column in hand
    private readonly RowFile.Codes codes;
    private readonly int weight; // cycles a byte
    private readonly int depth;
    private readonly int tries;
    private readonly bool calls;

    private readonly Plan[] plans; // of the section before the loop point, and behind it
    private readonly List<Written> tokens;
    private readonly List<int> firsts; // the first token of each column

    /// <summary>The tokens by the first 4 bytes they write, in
    /// order.</summary>
    private readonly Dictionary<uint, List<int>> index;

    /// <summary>The bytes written so far.</summary>
    internal List<byte> Stream { get; } = [];

    /// <summary>The bytes at the weight and the cycles so far.</summary>
    internal long Price { get; private set; }

    // the unit in hand of Prices: the least price so far, and its token
    private long low;
    private RowToken pick;

    // the replay of a call: its reader, and the places where it may end
    private readonly Reader replay = new();
    private readonly List<Ending> endings = [];

    // a write with a limit for each refill (RowBelow.cs): the most cycles of
    // each, or null, and the ways of the refill that is written once more
    private long[]? limits;
    private Ways? ways;

    /// <summary>A parser for the options, at a ring of ring bytes, before
    /// column 0. With the parser of a pass it has the tokens of that pass. The
    /// arrays of the plans in used, if any, are used again.</summary>
    internal RowParser(RowPacker.Options o, int ring, RowParser? before = null, Plan[]? used = null)
    {
        plans = used ?? [new(), new()];
        tokens = before?.tokens ?? [];
        firsts = before?.firsts ?? [];
        index = before?.index ?? [];
        RowCost At(RowHalf half) => new(o.Unit, o.Refill / o.Unit, ring / o.Unit, half,
                !o.NoAdded);
        if (o.Stride(ring) == RowFile.PairMost)
        {
            halves = [At(RowHalf.First), At(RowHalf.Second)];
        }
        else
        {
            RowCost whole = At(RowHalf.Whole);
            halves = [whole, whole];
        }
        cost = halves[0];
        codes = RowFile.Codes.At(o.Unit);
        weight = o.Weight;
        depth = o.Depth;
        tries = o.Tries;
        calls = !o.Plain;
    }

    /// <summary>The plans of column j, with the calls to the tokens of the pass
    /// before where there is one. A parser reads that pass, so several columns
    /// are planned at once.</summary>
    internal static Plan[] PlansOf(RowPacker.Options o, int ring, RowParser? before,
            Column column, int j, Plan[]? used)
    {
        RowParser parser = new RowParser(o, ring, before, used).ColumnAt(j);
        parser.Planned(column, before == null ? null : parser.FindCalls(column, j));
        return parser.plans;
    }

    /// <summary>Sets the cycles to those of column j, and returns the
    /// parser.</summary>
    internal RowParser ColumnAt(int j)
    {
        cost = halves[j & 1];
        return this;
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
    /// slow. Each length is 0 where the options leave the added match
    /// out.</summary>
    private void FindAdds(Column l)
    {
        if (!cost.Added)
        {
            return;
        }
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
    private void Prices(Column l, Plan p, Calls? found, long end, long endFresh)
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
                p.Value[fresh][q] = found?.Least(2 * q + fresh, low, p.Value) ?? low;
            }
        }
    }

    /// <summary>Prices a token at a unit, at every length from from to to, and
    /// keeps the cheapest, the first of equal ones. Of equal prices it keeps
    /// the shortest, or with even at 1 the longest. The cost counts the first
    /// length on a path, and each length behind it on the path adds the same.
    ///
    /// Most of the time of a pack is here and in RowCost.Step, so both have
    /// optimized code from their first call on.</summary>
    [MethodImpl(MethodImplOptions.AggressiveOptimization)]
    private void Attempt(Plan p, int q, int fresh, RowToken t, int from, int to, int even = 0)
    {
        if (ways != null)
        {
            AttemptBelow(ways, q, fresh, t, from, to);
            return;
        }
        int more = RowCost.More(t) + (t.Kind == RowKind.Literals ? weight * cost.Unit : 0);
        long least = Never;
        int best = 0;
        for (int n = from; n <= to; n++)
        {
            t = t with { N = n };
            (int cycles, int next, int then) = cost.Step(q, fresh, t);
            long price = (long)weight * cost.Size(t) + cycles;
            long v = price + p.Value[then][next];
            if (v < least + even)
            {
                (least, best) = (v, n);
            }
            for (int path = Math.Min(cost.Path(q + n, t.Off), to - n); path > 0; path--)
            {
                n++;
                price += more;
                v = price + p.Value[0][q + n];
                if (v < least + even)
                {
                    (least, best) = (v, n);
                }
            }
        }
        if (least < low)
        {
            low = least;
            pick = t with { N = best };
        }
    }

    /// <summary>Tries the tokens at a unit, but for the calls.</summary>
    private void TokensAt(Column l, Plan p, int q, int fresh)
    {
        Attempt(p, q, fresh, new RowToken(RowKind.Literals, 0, 0, 0), 1,
                Math.Min(codes.Literals, l.End - q));
        Lengths(p, q, fresh, RowKind.Skip, new Source(l.Skips[q], 0), 1);
        Attempt(p, q, fresh, new RowToken(RowKind.Repeat, 0, 1, 0), 1,
                Math.Min(codes.Repeats, l.Runs[q]));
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
        foreach (Source s in cost.Added ? l.Adds(q) : [])
        {
            Attempt(p, q, fresh, new RowToken(RowKind.Added, 0, s.Off, s.Add), 2,
                    Math.Min(codes.AddMost, s.N));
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
        RowToken t = new(kind, 0, m.Off, 0);
        Attempt(p, q, fresh, t, from, Math.Min(RowFile.MatchMost, (int)m.N));
        Attempt(p, q, fresh, t, Math.Max(RowFile.MatchMost, m.N - cost.Refill) + 1, m.N, 1);
    }

    /// <summary>Tries a literal match, at every length from from
    /// on.</summary>
    private void Literal(Plan p, int q, int fresh, Source m, int from) =>
            Attempt(p, q, fresh, new RowToken(RowKind.LiteralMatch, 0, m.Off, 0), from + 1,
                    Math.Min(RowFile.MatchMost, (int)m.N) + 1);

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

    /// <summary>The tokens a call at a unit is tried at from token which: the
    /// last ones before it that write the 4 bytes of the column there first,
    /// in order.</summary>
    private ReadOnlySpan<int> Candidates(Column l, int q, int which)
    {
        if (!Key(l, q, out uint key) || !index.TryGetValue(key, out List<int>? list))
        {
            return [];
        }
        int n = list.BinarySearch(which);
        n = n < 0 ? ~n : n;
        return CollectionsMarshal.AsSpan(list)[Math.Max(0, n - tries)..n];
    }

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
            case RowKind.LiteralMatch:
                return (q >= l.Rows || l.Units[q] == t.Literals[0]) && Same(l, q + 1, n - 1, off);
            default:
                return Same(l, q, n, off);
        }
    }

    /// <summary>Whether the n units at unit q are the ones off units before
    /// them, or a ring before them at an offset of 0. The longest match of the
    /// class is enough in most cases.</summary>
    private bool Same(Column l, int q, int n, int off)
    {
        if (off == 0)
        {
            return l.Skips[q] >= n;
        }
        bool past = q % cost.Ring < off;
        Source m = l.Matches(q)[cost.Slow(off) ? past ? 4 : 3 : past ? 2 : 0];
        if (m.N < n)
        {
            return false;
        }
        for (int i = q; m.Off != off && i < q + n; i++)
        {
            if (!l.Same(i, off))
            {
                return false;
            }
        }
        return true;
    }

    /// <summary>Finds the places where a call from byte at of the stream to the
    /// tokens from first on may end, all before token end.</summary>
    private void Replay(Column l, int first, int end, int at, int q, int fresh)
    {
        endings.Clear();
        if (at + 4 - tokens[first].At > MaatFormat.BackMost)
        {
            return;
        }
        int span = 0, deep = 0;
        Reader r = replay;
        (r.Column, r.Q, r.Fresh, r.Cycles) = (l, q, fresh, 0);
        if (limits != null)
        {
            r.Refills ??= new Refills();
            r.Refills.Begin(cost.TurnAt(q, fresh));
            CountIn(r, cost.Open - RowCost.Unread);
        }
        for (int which = first; which < end; which++)
        {
            Written t = tokens[which];
            (q, fresh) = (r.Q, r.Fresh);
            if (span + t.Size > MaatFormat.SpanMost || t.Deep >= depth || l.Over(q, fresh)
                    || !Run(r, which, false))
            {
                return;
            }
            span += t.Size;
            deep = Math.Max(deep, t.Deep);
            int inside = 0;
            if (r.Refills != null)
            {
                (inside, long room) = Inside(r.Refills, t, q, fresh);
                if (room < 0)
                {
                    return;
                }
                if (room < Reserve)
                {
                    continue;
                }
            }
            int cycles = (int)r.Cycles;
            if (t.Token.Kind == RowKind.Call)
            {
                cycles += cost.Shared - cost.Open; // it is the last token of the span
            }
            if (l.Over(r.Q, r.Fresh))
            {
                cycles -= RowCost.Unread; // the refills end before the return
            }
            endings.Add(new Ending(r.Q, r.Fresh, span, cycles, deep, inside));
        }
    }

    /// <summary>Steps a reader over a token written before, and over the span
    /// of a call. ends is whether the token is the last of a span. It returns
    /// false where the token writes other units than those of the
    /// column.</summary>
    private bool Run(Reader r, int which, bool ends)
    {
        Written t = tokens[which];
        if (t.Token.Kind != RowKind.Call)
        {
            if (r.Column != null && !Writes(r.Column, t, r.Q))
            {
                return false;
            }
            (int cycles, int next, int then) = cost.Step(r.Q, r.Fresh, t.Token);
            if (r.Refills != null)
            {
                Spread(r, r.Refills, t.Token, cycles, next, then);
            }
            (r.Cycles, r.Q, r.Fresh) = (r.Cycles + cycles, next, then);
            return true;
        }
        r.Cycles += ends ? cost.Shared : cost.Open;
        CountIn(r, ends ? cost.Shared : cost.Open - RowCost.Unread);
        int sum = 0;
        for (int k = t.Token.Off; sum < t.Token.N; k++)
        {
            sum += tokens[k].Size;
            if (!Run(r, k, sum == t.Token.N))
            {
                return false;
            }
        }
        if (!ends && !cost.Over(r.Q, r.Fresh))
        {
            CountIn(r, RowCost.Unread);
        }
        return true;
    }

    /// <summary>Writes a section along the prices of its plan, from unit q on,
    /// and returns where it ends. A call is written where it costs less than
    /// the token beside it.</summary>
    private (int Q, int Fresh) Write(Column l, Plan p, int q, int fresh)
    {
        cost.Last = l.Last;
        while (q < l.End && !l.Over(q, fresh))
        {
            Way v = Cheapest(l, p, q, fresh);
            Emit(l, v.Token, q, v.Next, v.Deep);
            Price += v.Cycles + (long)weight * cost.Size(v.Token);
            (q, fresh) = (v.Next, v.Fresh);
        }
        return (q, fresh);
    }

    /// <summary>The token or the call of the least price at a unit, with all of
    /// its cycles.</summary>
    private Way Cheapest(Column l, Plan p, int q, int fresh)
    {
        RowToken t = p.Choice[fresh][q];
        (int cycles, int next, int then) = cost.Step(q, fresh, t);
        Way w = new(p.Alone[fresh][q], cycles, t, next, then, 0);
        ReadOnlySpan<int> before = Candidates(l, q, tokens.Count);
        for (int c = before.Length - 1; c >= 0; c--)
        {
            Replay(l, before[c], tokens.Count, Stream.Count, q, fresh);
            foreach (Ending e in endings)
            {
                cycles = cost.Open + e.Cycles;
                long v = 4L * weight + cycles + p.Value[e.Fresh][e.Next];
                if (v < w.Price)
                {
                    w = new Way(v, cycles, new RowToken(RowKind.Call, e.Span, before[c], 0),
                            e.Next, e.Fresh, e.Deep + 1);
                }
            }
        }
        return w;
    }

    /// <summary>The calls at every unit of column j to the tokens written
    /// before the one that writes the unit, for the plan of the next
    /// pass.</summary>
    private Calls FindCalls(Column column, int j)
    {
        Calls found = new(column.Whole);
        (int first, int end) = TokensOf(j);
        Column? l = column;
        for (int which = first; which < end && l != null; which++)
        {
            if (tokens[which].Token.Kind == RowKind.Section)
            {
                l = l.Loop;
            }
            else
            {
                FindCalls(l, which, found);
            }
        }
        found.Begin(2 * column.Whole + 1);
        return found;
    }

    /// <summary>Adds the calls at the units that token which
    /// writes.</summary>
    private void FindCalls(Column l, int which, Calls found)
    {
        cost.Last = l.Last;
        for (int q = tokens[which].From; q < tokens[which].To; q++)
        {
            ReadOnlySpan<int> before = Candidates(l, q, which);
            for (int fresh = 0; fresh < (q % cost.Refill == 0 ? 2 : 1); fresh++)
            {
                found.Begin(2 * q + fresh);
                foreach (int first in before)
                {
                    Replay(l, first, which, tokens[which].At, q, fresh);
                    foreach (Ending e in endings)
                    {
                        found.Add(2 * e.Next + e.Fresh, 4 * weight + cost.Open + e.Cycles);
                    }
                }
            }
        }
    }

    /// <summary>The first token of column j, and the one behind its
    /// last.</summary>
    private (int First, int End) TokensOf(int j) =>
            (firsts[j], j + 1 < firsts.Count ? firsts[j + 1] : tokens.Count);

    /// <summary>Appends a token to the stream, and its place to the
    /// index.</summary>
    private void Emit(Column l, RowToken t, int q, int next, int deep)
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
            if (!index.TryGetValue(key, out List<int>? list))
            {
                index[key] = list = [];
            }
            list.Add(tokens.Count);
        }
        tokens.Add(new Written(t, literals, at, Stream.Count - at, deep, q, next));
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
    internal long Planned(Column l, Calls? found)
    {
        (Plan front, Plan behind) = (plans[0], plans[1]);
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

    /// <summary>Writes a column along its plans. Where it has a loop, the go to
    /// behind the loop moves the stream back to the first token of
    /// it.</summary>
    internal void WritePlanned(Column l, Plan[] plans)
    {
        firsts.Add(tokens.Count);
        // the state before the first refill is a skip at its end
        Price += cost.ReadsFirst;
        (int q, int fresh) = Write(l, plans[0], 0, 1);
        if (l.Loop != null)
        {
            Looped(() => Write(l.Loop, plans[1], q, fresh));
        }
    }

    /// <summary>Writes the section behind a loop point, and the go to behind
    /// it.</summary>
    private void Looped(Action write)
    {
        Section();
        int first = Stream.Count;
        write();
        GoTo(Stream.Count + RowFile.GoTo - first);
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
            tokens.Add(new Written(new RowToken(RowKind.Section, 0, 0, 0), [], Stream.Count, 0, 0,
                    0, 0));

    /// <summary>Where the stream of each column begins, from the first byte of
    /// them.</summary>
    internal int[] Starts => [.. firsts.Select(first => tokens[first].At)];

    /// <summary>The tokens of the stream, but for the go tos and the end
    /// token.</summary>
    internal int Count => tokens.Count(t => t.Token.Kind != RowKind.Section);

    /// <summary>The calls among them.</summary>
    internal int CallCount => tokens.Count(t => t.Token.Kind == RowKind.Call);

    /// <summary>The added matches among them.</summary>
    internal int AddedCount => tokens.Count(t => t.Token.Kind == RowKind.Added);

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
