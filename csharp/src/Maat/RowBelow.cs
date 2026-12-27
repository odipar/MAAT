using System.Runtime.InteropServices;

namespace Maat;

// This file writes the columns of a table with a limit for the cycles of each
// refill. A refill is first written along the plan. Where it is above its
// limit it is written once more, along the cheapest tokens that are below it.
// go/maat/rowbelow.go is the same write.

internal sealed partial class RowCost
{
    /// <summary>The refill that reads a token at unit q. fresh is 1 where the
    /// refill begins at q, and 0 where the token is read behind another
    /// one.</summary>
    internal int TurnAt(int q, int fresh) => (q - 1 + fresh) / Refill;

    /// <summary>The cycles of a token up to the end of refill i: those in a
    /// table whose refills end there. A literal match without a budget is read
    /// again by the next refill, and its cycles before are the first
    /// 256.</summary>
    internal int CyclesTo(int i, int q, int fresh, in RowToken t)
    {
        int end = (i + 1) * Refill;
        if (t.Kind == RowKind.LiteralMatch && fresh == 0 && q == end)
        {
            return 256;
        }
        int last = Last;
        Last = Math.Min(last, end);
        int cycles = Step(q, fresh, t).Cycles;
        Last = last;
        return cycles;
    }

    /// <summary>Whether the refills end before a token is read at unit
    /// q.</summary>
    internal bool Over(int q, int fresh) => q > Last || (q == Last && fresh == 1);
}

internal sealed partial class RowParser
{
    private const int Grain = 8;     // the cycles in which two ways of a unit differ
    private const int Grains = 768;  // the grains that are apart, 6144 cycles
    private const int Reserve = 300; // the cycles left in a refill where a call ends

    /// <summary>A way from a unit to the end of its refill: its price up to the
    /// end of the column, the cycles it uses in the refill, its first token,
    /// where that token ends, and the calls open at once in it.</summary>
    private readonly record struct Way(long Price, int Cycles, RowToken Token, int Next, int Fresh,
            int Deep);

    /// <summary>The ways from the units of a refill of a section, along its
    /// plan.</summary>
    private sealed class Ways
    {
        internal readonly Column Column;
        internal readonly Plan Plan;
        internal readonly int Turn; // the refill

        private readonly int first; // its first unit

        // by unit of the refill, from the fewest cycles to the least price
        private readonly List<Way>[] at;

        // the cheapest ways from the unit in hand, by their cycles
        private readonly Way[] grain = new Way[Grains];

        internal Ways(Column column, Plan plan, int turn, int refill)
        {
            (Column, Plan, Turn, first) = (column, plan, turn, turn * refill);
            at = new List<Way>[refill + 1];
            Array.Fill(grain, new Way { Price = Never });
        }

        /// <summary>The ways from unit q.</summary>
        internal ReadOnlySpan<Way> From(int q) => CollectionsMarshal.AsSpan(at[q - first]);

        /// <summary>Keeps a way from the unit in hand, with its price and its
        /// cycles, where it is the cheapest of its grain.</summary>
        internal void Put(in Way v, long price, int cycles)
        {
            ref Way kept = ref grain[Math.Min(cycles / Grain, Grains - 1)];
            if (price < kept.Price || (price == kept.Price && cycles < kept.Cycles))
            {
                kept = v with { Price = price, Cycles = cycles };
            }
        }

        /// <summary>Lists one way from unit q, at the end of the
        /// section.</summary>
        internal void Ends(int q, Way v) => at[q - first] = [v];

        /// <summary>Lists the ways put from unit q. A way that is longer than a
        /// cheaper one is left out.</summary>
        internal void Begins(int q)
        {
            List<Way> ways = [];
            long low = Never;
            foreach (ref Way v in grain.AsSpan())
            {
                if (v.Price < low)
                {
                    low = v.Price;
                    ways.Add(v);
                }
                v = v with { Price = Never };
            }
            at[q - first] = ways;
        }

        /// <summary>The cheapest way from unit q that is at most room cycles,
        /// or the shortest one.</summary>
        internal Way Below(int q, long room)
        {
            ReadOnlySpan<Way> ways = From(q);
            int best = 0;
            for (int k = 1; k < ways.Length; k++)
            {
                best = ways[k].Cycles <= room ? k : best;
            }
            return ways[best];
        }
    }

    /// <summary>The cycles of each refill, from refill First on.</summary>
    private sealed class Refills
    {
        internal int First { get; private set; }

        internal List<int> Cycles { get; } = [];

        internal void Begin(int first)
        {
            First = first;
            Cycles.Clear();
        }

        internal void Add(int i, int cycles)
        {
            while (Cycles.Count <= i - First)
            {
                Cycles.Add(0);
            }
            Cycles[i - First] += cycles;
        }
    }

    /// <summary>Counts cycles in the refill a reader is in.</summary>
    private void CountIn(Reader r, int cycles) =>
            r.Refills?.Add(cost.TurnAt(r.Q, r.Fresh), cycles);

    /// <summary>Counts the cycles of a token in each of its refills, up to the
    /// one that reads the next token.</summary>
    private void Spread(Reader r, Refills refills, in RowToken t, int cycles, int next, int then)
    {
        int before = 0, end = cost.TurnAt(next, then);
        for (int i = cost.TurnAt(r.Q, r.Fresh); i < end; i++)
        {
            int v = cost.CyclesTo(i, r.Q, r.Fresh, t);
            refills.Add(i, v - before);
            before = v;
        }
        refills.Add(end, cycles - before);
    }

    /// <summary>The most cycles of refill i.</summary>
    private long Limit(int i) => limits != null && i < limits.Length ? limits[i] : Never;

    /// <summary>The cycles of a call in the refill that reads it, where the
    /// call ends behind token t, read at unit q. Room is the cycles below the
    /// limit in the refill where it ends, for the tokens behind the call. It is
    /// below 0 where a refill before that one is above its limit.</summary>
    private (int Cycles, long Room) Inside(Refills refills, in Written t, int q, int fresh)
    {
        List<int> cycles = refills.Cycles;
        int inside = cycles[0], last = cycles.Count - 1, back = RowCost.Unread;
        if (t.Token.Kind == RowKind.Call)
        {
            // the last call of a span is without a frame, and without a return
            back = 0;
            if (cost.TurnAt(q, fresh) == refills.First)
            {
                inside += cost.Shared - cost.Open + RowCost.Unread;
            }
        }
        if (last == 0)
        {
            return (inside + back, Never);
        }
        for (int i = 1; i < last; i++)
        {
            if (cycles[i] > Limit(refills.First + i))
            {
                return (0, -1);
            }
        }
        return (inside, Math.Max(0, Limit(refills.First + last) - cycles[last] - back));
    }

    /// <summary>Puts a token in front of the ways from the unit where it
    /// ends.</summary>
    private void Place(Ways w, in Way v)
    {
        if (w.Column.Over(v.Next, v.Fresh))
        {
            w.Put(v, v.Price, v.Cycles);
        }
        else if (cost.TurnAt(v.Next, v.Fresh) != w.Turn)
        {
            w.Put(v, v.Price + w.Plan.Value[v.Fresh][v.Next], v.Cycles);
        }
        else
        {
            foreach (ref readonly Way behind in w.From(v.Next))
            {
                w.Put(v, v.Price + behind.Price, v.Cycles + behind.Cycles);
            }
        }
    }

    /// <summary>Attempt for the ways from a unit.</summary>
    private void AttemptBelow(Ways w, int q, int fresh, RowToken t, int from, int to)
    {
        int more = RowCost.More(t);
        int bytes = t.Kind == RowKind.Literals ? weight * cost.Unit : 0;
        for (int n = from; n <= to; n++)
        {
            t = t with { N = n };
            (int cycles, int next, int then) = cost.Step(q, fresh, t);
            long price = (long)weight * cost.Size(t) + cycles;
            bool inside = cost.TurnAt(next, then) == w.Turn;
            if (!inside)
            {
                cycles = cost.CyclesTo(w.Turn, q, fresh, t);
            }
            Place(w, new Way(price, cycles, t, next, then, 0));
            for (int path = Math.Min(cost.Path(q + n, t.Off), to - n); path > 0; path--)
            {
                n++;
                next++;
                price += more + bytes;
                cycles += inside ? more : 0;
                Place(w, new Way(price, cycles, t with { N = n }, next, then, 0));
            }
        }
    }

    /// <summary>Finds the ways of refill i from unit from on. ending is the
    /// cycles behind the last unit of the section, in the same
    /// refill.</summary>
    private Ways WaysOf(Column l, Plan p, int i, int from, int fresh, int ending)
    {
        Ways w = new(l, p, i, cost.Refill);
        ways = w;
        for (int q = Math.Min((i + 1) * cost.Refill, l.End); q >= from; q--)
        {
            int begins = q == from ? fresh : 0;
            if (l.Over(q, begins))
            {
                w.Ends(q, new Way(0, 0, default, q, begins, 0));
                continue;
            }
            if (q == l.End)
            {
                w.Ends(q, new Way(p.Value[begins][q], ending, default, q, begins, 0));
                continue;
            }
            TokensAt(l, p, q, begins);
            ReadOnlySpan<int> before = Candidates(l, q, tokens.Count);
            for (int c = before.Length - 1; c >= 0; c--)
            {
                // the stream is longer where the call is written
                int at = Stream.Count + 4 * cost.Refill;
                Replay(l, before[c], tokens.Count, at, q, begins);
                foreach (Ending e in endings)
                {
                    Place(w, new Way(4L * weight + cost.Open + e.Cycles, e.Inside,
                            new RowToken(RowKind.Call, e.Span, before[c], 0), e.Next, e.Fresh,
                            e.Deep + 1));
                }
            }
            w.Begins(q);
        }
        ways = null;
        return w;
    }

    /// <summary>A reader at a unit, and the stream before it.</summary>
    private readonly record struct Mark(int Q, int Fresh, int Tokens, int Stream, long Price,
            int Inside);

    private Mark MarkAt(Reader r, Refills refills)
    {
        CountIn(r, 0);
        return new Mark(r.Q, r.Fresh, tokens.Count, Stream.Count, Price,
                refills.Cycles[cost.TurnAt(r.Q, r.Fresh)]);
    }

    /// <summary>Removes the tokens behind a mark, all of one section.</summary>
    private void Undo(Column l, Reader r, Refills refills, Mark m)
    {
        for (int which = tokens.Count - 1; which >= m.Tokens; which--)
        {
            if (Key(l, tokens[which].From, out uint key))
            {
                index[key].RemoveAt(index[key].Count - 1);
            }
        }
        tokens.RemoveRange(m.Tokens, tokens.Count - m.Tokens);
        Stream.RemoveRange(m.Stream, Stream.Count - m.Stream);
        Price = m.Price;
        int i = cost.TurnAt(m.Q, m.Fresh);
        (r.Q, r.Fresh) = (m.Q, m.Fresh);
        refills.Cycles.RemoveRange(i + 1, refills.Cycles.Count - i - 1);
        refills.Cycles[i] = m.Inside;
    }

    /// <summary>Write from the unit of a reader on, with the limits. ending is
    /// the cycles behind the last unit of the section.</summary>
    private void WriteBelow(Column l, Plan p, Reader r, Refills refills, int ending)
    {
        cost.Last = l.Last;
        Mark at = MarkAt(r, refills);
        Ways? again = null; // the ways of a refill that is written once more
        while (r.Q < l.End && !l.Over(r.Q, r.Fresh))
        {
            int i = cost.TurnAt(r.Q, r.Fresh);
            Way v = again != null ? again.Below(r.Q, Limit(i) - refills.Cycles[i])
                    : Cheapest(l, p, r.Q, r.Fresh);
            Emit(l, v.Token, r.Q, v.Next, v.Deep);
            long before = r.Cycles;
            Run(r, tokens.Count - 1, false);
            bool over = l.Over(r.Q, r.Fresh);
            int unread = over && v.Token.Kind == RowKind.Call ? RowCost.Unread : 0;
            Price += r.Cycles - before - unread + (long)weight * cost.Size(v.Token);
            bool same = cost.TurnAt(r.Q, r.Fresh) == i;
            if (same && r.Q < l.End && !over)
            {
                continue;
            }
            // the refill is written, or the section
            if (again == null && refills.Cycles[i] + (same && !over ? ending : 0) > Limit(i))
            {
                Undo(l, r, refills, at);
                again = WaysOf(l, p, i, r.Q, r.Fresh, ending);
                continue;
            }
            (at, again) = (MarkAt(r, refills), null);
        }
    }

    /// <summary>WritePlanned with a limit for each refill, the most cycles of
    /// it.</summary>
    internal void WriteBelow(Column l, Plan[] plans, long[] limits)
    {
        this.limits = limits;
        firsts.Add(tokens.Count);
        Refills refills = new();
        Reader r = new() { Fresh = 1, Refills = refills };
        CountIn(r, cost.ReadsFirst);
        Price += cost.ReadsFirst;
        WriteBelow(l, plans[0], r, refills, 0);
        if (l.Loop != null)
        {
            Looped(() => WriteBelow(l.Loop, plans[1], r, refills, cost.Back));
        }
    }
}
