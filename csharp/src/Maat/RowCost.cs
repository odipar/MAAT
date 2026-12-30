using System.Runtime.CompilerServices;

namespace Maat;

/// <summary>The kinds of a token of version 5. At offset 0 the units behind
/// the literal of a literal match are a skip, and Section is between two
/// sections, where a span ends.</summary>
internal enum RowKind : byte
{
    None,
    Literals,
    Match,
    Skip,
    Repeat,
    LiteralMatch,
    Added,
    Call,
    Section,
}

/// <summary>A token of a parse. Lengths and offsets count units, and a
/// literal match has its literal in N. A call has the bytes and the first
/// token of its span in N and Off.</summary>
internal readonly record struct RowToken(RowKind Kind, int N, int Off, int Add);

/// <summary>Where in its page a ring is: with one ring a page, or the first or
/// the second one of two.</summary>
internal enum RowHalf : byte
{
    Whole,
    First,
    Second,
}

/// <summary>
/// The cycles of 68k/MAAT_rows.S, path by path: the parse of version 5 weighs
/// them with the bytes, and 68k/test/emu/test_maat_rows.py measures them. A
/// method has the name of the label it follows. go/maat/rowcost.go is the
/// same model.
/// </summary>
internal sealed partial class RowCost
{
    internal readonly int Unit;
    internal readonly int Refill;   // in units
    internal readonly int Ring;     // in units
    internal readonly bool Bytes;   // k = 1
    internal readonly bool Added;   // the reader has the added match
    private readonly RowHalf half;
    private readonly bool below;    // a ring that ends before its page, or its half of one
    private readonly int near;      // the second test of a source in the ring: 0, or 8 with two rings a page

    /// <summary>By offset, the cycles of whole refills over two rounds of the
    /// ring.</summary>
    private readonly int[][] rounds;

    /// <summary>The refills of the section in hand end here.</summary>
    internal int Last { get; set; }

    internal RowCost(int unit, int refill, int ring, RowHalf half, bool added)
    {
        Unit = unit;
        Refill = refill;
        Ring = ring;
        Bytes = unit == 1;
        Added = added;
        this.half = half;
        below = ring * unit < Most(half);
        near = half == RowHalf.Whole ? 0 : 8;
        int turns = ring / refill;
        rounds = new int[ring][];
        for (int off = 0; off < ring; off++)
        {
            rounds[off] = new int[2 * turns + 1];
            for (int i = 0; off > 0 && i < 2 * turns; i++)
            {
                rounds[off][i + 1] = rounds[off][i] + Whole(off, i % turns * refill);
            }
        }
    }

    /// <summary>The longest ring at a place in its page, in bytes.</summary>
    internal static int Most(RowHalf half) =>
            half == RowHalf.Whole ? RowFile.RingMost : RowFile.PairMost;

    private int IfBytes(int cycles) => Bytes ? cycles : 0;

    /// <summary>The cycles of so many whole refills of a match, from the one
    /// at unit q on.</summary>
    private int Turns(int off, int q, int whole)
    {
        int turns = Ring / Refill, i = q / Refill % turns;
        int[] sum = rounds[off];
        return whole / turns * sum[turns] + sum[i + whole % turns] - sum[i];
    }

    /// <summary>A refill that a match in hand covers, whose first unit is at p
    /// in the ring: maat_fill1, maat_fill2 and maat_match.</summary>
    private int Whole(int off, int p)
    {
        int size = Refill * Unit;
        // a match read byte by byte has a round of the ring or more in hand
        return Slow(off) ? 166 + From(p, off, Ring + Refill, Refill).Cycles
                : off * Unit == 1 ? 228 + 3 * size + Fills(p)
                : off * Unit == 2 ? 198 + 3 * size + Fills(p)
                : p >= off ? 180 + 5 * size + near
                : p - off + Refill <= 0 ? 216 + 5 * size + Far(p, Refill) + near
                : 300 + 6 * size + Far(p, Refill) + near; // maat_match_split
    }

    /// <summary>The tests of maat_fill1 and maat_fill2 for a source before the
    /// refill, beside those in the ring with one ring a page.</summary>
    private int Fills(int p) => p > 0 ? near
            : half == RowHalf.Whole ? 10 : half == RowHalf.First ? 12 : 18;

    /// <summary>The second test for a source behind the ring's first byte, of
    /// a token at unit q with a budget of g. The first test finds it in the
    /// first half of a page, and the second one in the second half. A token at
    /// the end of a ring of a half has its address in the other
    /// half.</summary>
    private int Far(int q, int g)
    {
        bool second = half == RowHalf.Second;
        if (q % Ring == 0 && g == 0 && half != RowHalf.Whole && !below)
        {
            second = !second;
        }
        return second ? 8 : 0;
    }

    /// <summary>Whether a match in hand reads its bytes one by one, at
    /// maat_match_odd.</summary>
    internal bool Slow(int off) => Bytes && off % 2 == 1 && off >= 3;

    /// <summary>maat_cend: the path of the match in hand, by its
    /// offset.</summary>
    private int Cut(int off) => !Bytes ? off == 1 ? 32 : 26
            : off <= 2 ? 60
            : off % 2 == 1 ? 54 : 44;

    /// <summary>maat_in: n units under a budget of g, and the units in hand
    /// behind the refill, or -1 where the token ends in it.</summary>
    private (int Cycles, int Left) In(int off, int n, int g) =>
            n <= g ? (36 + 12 * n, -1) : (148 + 12 * g + Cut(off), n - g);

    /// <summary>The place in the ring where a token writes unit q. A token
    /// read with no budget left at the end of a ring that ends before its
    /// page, or before its half of one, writes at that end: the address wraps
    /// in the next refill.</summary>
    private int At(int q, int g)
    {
        int p = q % Ring;
        return p == 0 && g == 0 && below ? Ring : p;
    }

    /// <summary>maat_low, a source behind the ring's first byte.</summary>
    private (int Cycles, int Left) Low(int q, int off, int n, int g)
    {
        int cycles = 40 + IfBytes(4);
        int end = off - q % Ring; // the units up to the ring's end
        if (n <= end)
        {
            cycles += 10;
        }
        else if (g <= end)
        {
            cycles += 26;
        }
        else // and maat_from, for the units at the ring's first byte
        {
            cycles += 66 + 12 * end + near;
            n -= end;
            g -= end;
        }
        (int rest, int left) = In(off, n, g);
        return (cycles + rest, left);
    }

    /// <summary>maat_from.</summary>
    private (int Cycles, int Left) From(int q, int off, int n, int g)
    {
        bool inside = At(q, g) >= off;
        (int cycles, int left) = inside ? In(off, n, g) : Low(q, off, n, g);
        return (cycles + (inside ? 20 + near : 32 + Far(q, g)), left);
    }

    /// <summary>maat_add.</summary>
    private (int Cycles, int Left) Add(int q, int off, int n, int g, int by)
    {
        int p = At(q, g), cycles = 16 + near;
        if (p < off)
        {
            int end = off - p;
            cycles = 54 + IfBytes(4) + Far(q, g);
            if (n <= end)
            {
                cycles += 10;
            }
            else if (g <= end)
            {
                cycles += 26;
            }
            else
            {
                (int rest, int left) = Add(q + end, off, n - end, g - end, by);
                return (cycles + 44 + 34 * end + rest, left);
            }
        }
        return n <= g ? (cycles + 62 + 20 * n, -1)
                : (cycles + 212 + 20 * g + IfBytes(54 + 6 * (off % 2) + (by < 0 ? 6 : 0)), n - g);
    }

    /// <summary>The refills of a token in hand, left units of it, from the
    /// refill at q on, up to the token's end: the cycles, the unit where the
    /// next token is read, and 1 where a refill begins there, 0 where the
    /// refill has a budget left.</summary>
    private (int Cycles, int Next, int Fresh) InHand(RowKind kind, int off, int q, int left)
    {
        int r = Refill, cycles = 0;
        if (kind == RowKind.Match && Slow(off))
        {
            int whole = Math.Min((left - Ring) / r, (Last - q) / r);
            if (whole > 0)
            {
                cycles = Turns(off, q, whole);
                q += whole * r;
                left -= whole * r;
            }
            while (left >= r && q < Last)
            {
                (int v, int rest) = From(q, off, left, r);
                cycles += 166 + v;
                q += r;
                if (rest < 0)
                {
                    return (cycles, q, 0);
                }
                left -= r;
            }
        }
        else if (left >= r && q < Last)
        {
            int whole = Math.Min(left / r, (Last - q) / r);
            cycles = kind == RowKind.Skip ? 124 * whole
                    : kind == RowKind.Literals ? (188 + 12 * r) * whole
                    : Turns(off, q, whole);
            q += whole * r;
            left -= whole * r;
        }
        int fresh = left == 0 ? 1 : 0;
        if (q >= Last)
        {
            return (cycles, q + left, fresh);
        }
        cycles += kind == RowKind.Skip ? ReadsFirst
                : kind == RowKind.Literals ? 158 + 12 * left
                : q % Ring >= off ? 176 + 12 * left + near
                : left == 0 ? 174 + Far(q, r)
                : 194 + Far(q, r) + Low(q, off, left, r).Cycles;
        return (cycles, q + left, fresh);
    }

    /// <summary>The refills of an added match in hand: maat_sum and
    /// maat_sum_odd.</summary>
    private (int Cycles, int Next, int Fresh) AddInHand(int off, int q, int left, int by)
    {
        int r = Refill, cycles = 0;
        bool words = !Bytes || off % 2 == 0;
        while (q < Last)
        {
            if (left == 0)
            {
                return (cycles + 144, q, 1);
            }
            int p = q % Ring;
            if (words && left >= r)
            {
                if (p >= off || p + r <= off)
                {
                    cycles += 192 + 10 * r * Unit + (p < off ? 36 + Far(q, r) : 0) + near;
                    q += r;
                    left -= r;
                    continue;
                }
                cycles += 152 + Far(q, r) + near;
            }
            else
            {
                cycles += 58;
            }
            (int v, int rest) = Add(q, off, left, r, by);
            cycles += 130 + v;
            if (rest < 0)
            {
                return (cycles, q + left, 0);
            }
            q += r;
            left = rest;
        }
        return (cycles, q + left, left == 0 ? 1 : 0);
    }

    /// <summary>A refill that reads a token at its first unit:
    /// maat_skip_ends.</summary>
    internal int ReadsFirst => 148 + IfBytes(8);

    /// <summary>The cycles up to the next token, behind those of the refill a
    /// token is read in, with what that refill left in hand.</summary>
    private (int Cycles, int Next, int Fresh) After(int cycles, (int Cycles, int Left) refill,
            RowKind kind, int off, int q, int n, int g)
    {
        cycles += refill.Cycles;
        return refill.Left < 0 ? (cycles, q + n, 0) : Cut(cycles, kind, off, q + g, refill.Left);
    }

    /// <summary>The cycles up to the next token, behind those of the refill
    /// that ends at q with left units in hand.</summary>
    private (int Cycles, int Next, int Fresh) Cut(int cycles, RowKind kind, int off, int q,
            int left)
    {
        (int v, int next, int fresh) = InHand(kind, off, q, left);
        return (cycles + v, next, fresh);
    }

    /// <summary>maat_lowtest at an offset byte of 0.</summary>
    private (int Cycles, int Next, int Fresh) Skipped(int cycles, int q, int n, int g) =>
            n <= g ? (cycles + 30 + IfBytes(12), q + n, 0)
                    : Cut(cycles + 148, RowKind.Skip, 0, q + g, n - g);

    /// <summary>A token read at unit q: its cycles up to the read of the next
    /// token, and the place of that. first is 1 where the refill begins at q,
    /// and 0 where the token is read behind another one of the same
    /// refill.</summary>
    [MethodImpl(MethodImplOptions.AggressiveOptimization)]
    internal (int Cycles, int Next, int Fresh) Step(int q, int first, in RowToken t)
    {
        int g = (Refill - q % Refill) % Refill;
        if (g == 0 && first == 1)
        {
            g = Refill;
        }
        int n = t.N, off = t.Off;
        bool inside = At(q, g) >= off;
        int test = inside ? near : Far(q, g);
        switch (t.Kind)
        {
            case RowKind.Added:
            {
                (int cycles, int left) = Add(q, off, n, g, t.Add);
                cycles += 94 + IfBytes(40);
                if (left < 0)
                {
                    return (cycles, q + n, 0);
                }
                (int v, int next, int fresh) = AddInHand(off, q + g, left, t.Add);
                return (cycles + v, next, fresh);
            }
            case RowKind.Skip:
                return Skipped(n > RowFile.MatchMost ? 130 + IfBytes(20) : 92, q, n, g);
            case RowKind.Match when n > RowFile.MatchMost:
                return After(100 + (inside ? 36 : 0) + IfBytes(20) + test, From(q, off, n, g),
                        t.Kind, off, q, n, g);
            case RowKind.Match when !inside:
                return After(94 + test, Low(q, off, n, g), t.Kind, off, q, n, g);
            case RowKind.Match:
                return n <= g ? (80 + test + 12 * n, q + n, 0)
                        : Cut(232 + test + 12 * g + Cut(off), t.Kind, off, q + g, n - g);
            case RowKind.Repeat:
                return After(Added ? 118 : 100, From(q, 1, n, g), RowKind.Match, 1, q, n, g);
            case RowKind.Literals:
            {
                int head = Bytes ? 100 : !Added ? 80 : Refill * Unit == 32 ? 92 : 88;
                return n <= g ? (head + 32 + 12 * n, q + n, 0)
                        : Cut(head + 162 + 12 * g, t.Kind, 0, q + g, n - g);
            }
            case RowKind.LiteralMatch:
                return Literal(q, n, off, g, t);
            default:
                throw new ArgumentException(
                        "a call has a span, and its cycles are those of the tokens in it");
        }
    }

    /// <summary>A literal match, n units with the literal.</summary>
    private (int Cycles, int Next, int Fresh) Literal(int q, int n, int off, int g, in RowToken t)
    {
        if (g == 0) // maat_lmagain: the next refill reads it again
        {
            (int cycles, int next, int fresh) = Step(q, 1, t);
            return (cycles + 256 + ReadsFirst, next, fresh);
        }
        if (n <= g)
        {
            return off > 0 && (q + 1) % Ring >= off ? (128 + near + 12 * n, q + n, 0)
                    : off == 0 ? Skipped(150, q + 1, n - 1, g - 1)
                    : After(152 + Far(q + 1, g - 1), Low(q + 1, off, n - 1, g - 1),
                            RowKind.Match, off, q + 1, n - 1, g - 1);
        }
        return off == 0 ? Skipped(160, q + 1, n - 1, g - 1) // maat_lmcut
                : After(130, From(q + 1, off, n - 1, g - 1), RowKind.Match, off, q + 1, n - 1,
                        g - 1);
    }

    /// <summary>A call that opens a frame, with the end of its
    /// span.</summary>
    internal int Open => 274 + IfBytes(20);

    /// <summary>A call that is the last token of a span.</summary>
    internal int Shared => 122 + IfBytes(20);

    /// <summary>The part of Open behind the span, which does not run where
    /// the refills end in the span.</summary>
    internal const int Unread = 98;

    /// <summary>A go to, whose first token is read without a test of a
    /// span.</summary>
    internal int Back => 92 + IfBytes(52);

    /// <summary>The cycles of a call of MAAT_rows_next beside its turns of
    /// columns, in a row of a period. The first row has maat_last, the last
    /// idle turn of the period before, or where every row has a turn of a
    /// column maat_period, from the last column to the first. Each turn has the
    /// 32 of the jump to it.</summary>
    internal int Beside(int period, int row, int turns)
    {
        int more = 78 * Math.Max(0, turns - 1); // maat_more
        if (row > 0)
        {
            return more + (turns == 0 ? 92 : 0); // maat_idle
        }
        if (Ring * Unit == RowFile.RingMost)
        {
            return turns == 0 ? 120 : more + 52;
        }
        int phase = period % (Ring / Refill) * Refill;
        int wraps = phase + Refill == Ring ? 2 : 0;
        return turns == 0 ? 150 + wraps : more + 106 + wraps + (phase == 0 ? 14 : 0);
    }

    /// <summary>The cycles that a token one unit longer adds on the same
    /// path.</summary>
    internal static int More(in RowToken t) =>
            t.Kind == RowKind.Skip || (t.Kind == RowKind.LiteralMatch && t.Off == 0) ? 0
                    : t.Kind == RowKind.Added ? 20 : 12;

    /// <summary>The units a token that ends at unit q can add on the same
    /// path: up to the end of the refill, and up to the unit whose source is
    /// the ring's first. A token that ends with a refill is on a path of one
    /// length.</summary>
    internal int Path(int q, int off)
    {
        if (q % Refill == 0)
        {
            return 0;
        }
        int units = Refill - 1 - q % Refill;
        return off == 0 ? units : Math.Min(units, (off + Ring - q % Ring) % Ring);
    }

    /// <summary>The bytes of a token.</summary>
    internal int Size(in RowToken t) => t.Kind switch
    {
        RowKind.Literals => 2 - IfBytes(1) + t.N * Unit,
        RowKind.Repeat => 1,
        RowKind.LiteralMatch or RowKind.Added => 2 + Unit,
        RowKind.Call => 4,
        _ => t.N > RowFile.MatchMost ? 4 : 2, // a match or a skip
    };
}
