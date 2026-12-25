namespace Maat;

/// <summary>
/// The longest match at every unit of a section of the input, as Matches
/// computes it in the Java tree: one pass an offset, from the last unit to
/// the first.
/// </summary>
internal sealed class Matches
{
    internal readonly int[] NearLength;
    internal readonly int[] NearOffset;
    internal readonly int[] FarLength;
    internal readonly int[] FarOffset;
    internal readonly int[] Run;

    internal Matches(uint[] input, int from, int to, int reach, int nearMost, int longest)
    {
        int size = to - from;
        NearLength = new int[size];
        NearOffset = new int[size];
        FarLength = new int[size];
        FarOffset = new int[size];
        Run = new int[size];
        int near = Math.Min(reach, nearMost);
        int most = Math.Min(reach, size - 1);
        for (int offset = 1; offset <= most; offset++)
        {
            int length = 0;
            for (int i = size - 1; i >= offset; i--)
            {
                length = input[from + i] == input[from + i - offset]
                        ? Math.Min(length + 1, longest) : 0;
                if (length == 0)
                {
                    continue;
                }
                if (offset == 1)
                {
                    Run[i] = length;
                }
                if (offset <= near && length > NearLength[i])
                {
                    NearLength[i] = length;
                    NearOffset[i] = offset;
                }
                if (length > FarLength[i])
                {
                    FarLength[i] = length;
                    FarOffset[i] = offset;
                }
            }
        }
    }
}

/// <summary>How a stream is parsed. A period of 0 leaves the parse without
/// a cap; Depth is D, and Tries the latest tokens a call is tried at. Near
/// is the furthest offset of the one-byte form, Longest the longest match or
/// copy, and LongestRun the longest literal run, all in units. Above a
/// Weight of 0 the cost of a token is Weight times its bytes and its
/// cycles, for refills of Refill units through a ring of Ring units (0 for
/// none), from the rewind point From on a loop of Loop units (-1 and 0
/// without a rewind). Jump writes version 4: the jump form, with the repeat
/// and the literal match.</summary>
internal readonly record struct ParseOptions(int Unit, int Reach, int Period, int Cap,
        bool Calls, bool Copies, int Depth, int Tries, int Near, int Longest, int LongestRun,
        int Weight, int Refill, int Ring, int From, int Loop, bool Jump)
{
    internal bool Capped => Cap > 0;
}

/// <summary>A call one pass of a parse finds at a unit, for the plan of the
/// next pass: the unit after the call, and its price.</summary>
internal readonly record struct Edge(int End, int Price);

/// <summary>The cycles of a token on 68k/MAAT_fast.S at a MAAT_ALIGNED of
/// 256, beside its unit moves, and of a cut inside it, as proto/constants.py
/// measures them at a unit size. WrapEnds and WrapOn are a match in the
/// one-byte form whose source is behind the ring's first byte: the source
/// ends before the ring's last byte, or goes on from its first byte. A
/// repeat of version 4 moves its units RepeatSave cycles faster than a
/// match.</summary>
internal readonly record struct TokenCycles(int Literals, int Near, int Far, int Copy,
        int Call, int CutLiterals, int CutNear, int CutFar, int CutCopy, int WrapEnds,
        int WrapOn, int Repeat, int CutRepeat, int RepeatSave, int LiteralMatch,
        int CutLiteralMatch)
{
    /// <summary>The cycles of the tokens at unit size unit.</summary>
    internal static TokenCycles At(int unit) => unit switch
    {
        1 => new(128, 88, 236, 252, 236, 0, 0, 2, 2, 24, 98, 146, 0, 4, 128, 42),
        4 => new(102, 80, 216, 232, 216, 0, 0, 2, 2, 28, 102, 166, 0, 8, 122, 42),
        _ => new(102, 80, 216, 232, 216, 0, 0, 2, 2, 20, 94, 162, 0, 4, 122, 42),
    };
}

/// <summary>The program over one section of the input.</summary>
internal sealed class Plan(int from, int size, long[][] cost, int[][] choice, Matches m)
{
    internal readonly int From = from;
    internal readonly int Size = size;
    internal readonly long[][] Cost = cost;
    internal readonly int[][] Choice = choice;
    internal readonly Matches M = m;
    // the cost and choice at the level of 0 without the edges of the pass before
    internal readonly long[] TokenCost = new long[size];
    internal readonly int[] TokenChoice = new int[size];

    internal long Value(int begun) => Cost[begun][0];
}

/// <summary>The program and the pass forward of MaatParser in the Java
/// tree. Where D is above 1, a span may contain a call whose calls go less
/// than D deep: the replay reads such a call whole, the tokens of its span
/// in the order a decoder reads them, and a call is as deep as the deepest
/// call of its span and one more.</summary>
internal sealed class MaatParser
{
    /// <summary>A price above that of every parse.</summary>
    internal const long Inf = long.MaxValue / 4;

    // The kinds of choice the program records, in the low three bits.
    private const int ChooseLiterals = 1;
    private const int ChooseRepeat = 2;
    private const int ChooseNear = 3;
    private const int ChooseLiteralMatch = 5;
    private const int ChooseCall = 6;

    private readonly uint[] input;
    private readonly ParseOptions o;
    private readonly TokenCycles c;
    private readonly JumpCodes codes;
    internal readonly MaatStream Stream;
    internal readonly List<Token> Tokens = [];
    private readonly List<int> placed = [];
    private readonly List<int> sizes = [];
    private readonly List<int> firsts = [];     // a call's first token
    private readonly List<int> depths = [];     // how deep a call goes
    private readonly Dictionary<ulong, List<int>> callIndex = [];
    private readonly Dictionary<ulong, List<int>> copyIndex = [];
    internal int Copies;
    internal int Calls;

    /// <summary>D of the stream: the deepest call written, 1 at the
    /// least.</summary>
    internal int Deepest = 1;

    // the calls of the pass before at each unit, the calls this pass finds
    // where it records them, and the price of its tokens
    private Dictionary<int, List<Edge>> edges = [];
    private Dictionary<int, List<Edge>>? found;

    /// <summary>The price of the tokens written.</summary>
    internal long Total;

    internal MaatParser(uint[] input, ParseOptions o)
    {
        this.input = input;
        this.o = o;
        c = TokenCycles.At(o.Unit);
        codes = o.Jump ? MaatFormat.JumpAt(o.Unit) : new JumpCodes(0);
        Stream = new MaatStream(input, o.Unit, o.Near, o.Jump);
    }

    /// <summary>Plans with before, the calls the pass before found at each
    /// unit, and where record is set, keeps the calls this pass
    /// finds.</summary>
    internal void Plans(Dictionary<int, List<Edge>> before, bool record)
    {
        edges = before;
        found = record ? [] : null;
    }

    /// <summary>The calls this pass found at each unit, or an empty table
    /// where it did not record them.</summary>
    internal Dictionary<int, List<Edge>> Found => found ?? [];

    /// <summary>The expected count of refill ends inside a token of n units
    /// at unit at, times 1024: the ends at the multiples of the refill, and
    /// of the ring where the caller splits a refill there.</summary>
    private int Crossings(int at, int n)
    {
        if (o.Refill == 0 || n < 2)
        {
            return 0;
        }
        int count = Ends(at, n, o.Refill);
        if (o.Ring > 0 && o.Ring % o.Refill != 0)
        {
            count += Ends(at, n, o.Ring);
        }
        return count;
    }

    /// <summary>The expected count of the multiples of period inside a
    /// token, times 1024.</summary>
    private int Ends(int at, int n, int period) => Between(at, at + n - 1, at, period);

    /// <summary>The expected count of the multiples of period in (lo, hi],
    /// times 1024, for a token at unit at. Where the stream reads the token
    /// once it is the count. A rewind replays a token at or behind the rewind
    /// point L units further on every pass, so over the passes a unit that
    /// is a multiple of g = gcd(L, period) is an end in g/period of them, and
    /// any other unit in none.</summary>
    private int Between(int lo, int hi, int at, int period)
    {
        int g = period, scale = 1024;
        if (o.From >= 0 && at >= o.From)
        {
            g = Gcd(o.Loop, period);
            scale = 1024 * g / period;
        }
        return scale * (hi / g - lo / g);
    }

    /// <summary>The expected cycles of a match in the one-byte form of n
    /// units at unit at, offset units back, whose source is behind the
    /// ring's first byte. A ring's end between the source and unit at puts
    /// the source behind the ring's first byte, and one inside the source
    /// makes it go on from that byte.</summary>
    private int Wraps(int at, int n, int offset)
    {
        if (o.Weight == 0 || o.Ring == 0)
        {
            return 0;
        }
        int source = at - offset;
        int split = Math.Min(at, source + n - 1);
        return (c.WrapOn * Between(source, split, at, o.Ring)
                + c.WrapEnds * Between(split, at, at, o.Ring)) / 1024;
    }

    private static int Gcd(int a, int b)
    {
        while (b != 0)
        {
            (a, b) = (b, a % b);
        }
        return a;
    }

    /// <summary>The cycles of a repeat of n units beside its unit moves, and
    /// of a cut inside it: at k = 1 and version 3 those of a literal run, and
    /// at version 4 each unit moves in RepeatSave cycles fewer than a unit of
    /// a match.</summary>
    private (int Cycles, int Cut) RepeatCycles(int n) =>
            o.Jump ? (c.Repeat - c.RepeatSave * n, c.CutRepeat) : (c.Literals, c.CutLiterals);

    /// <summary>The bytes of a literal run of n units before its
    /// literals.</summary>
    private int Head(int n)
    {
        if (!o.Jump)
        {
            return MaatFormat.RunHead(o.Unit);
        }
        return codes.Odd(n, false) > 0 ? 1 : 2;
    }

    /// <summary>The cost of a token of n units at unit at: its bytes, or
    /// above a weight of 0, the weight times its bytes, its cycles, and the
    /// cycles of a cut for each refill end inside it.</summary>
    private int Price(int bytes, int cycles, int cut, int at, int n) =>
            o.Weight == 0 ? bytes : o.Weight * bytes + cycles + cut * Crossings(at, n) / 1024;

    /// <summary>The cycles of a token a call replays at unit at.</summary>
    private int Replayed(Token t, int at)
    {
        int cycles = c.Far, cut = c.CutFar;
        switch (t.Kind)
        {
            case TokenKind.Literals:
                (cycles, cut) = (c.Literals, c.CutLiterals);
                break;
            case TokenKind.Repeat:
                (cycles, cut) = RepeatCycles(t.Length);
                break;
            case TokenKind.LiteralMatch:
                (cycles, cut) = (c.LiteralMatch + Wraps(at + 1, t.Length - 1, t.Value),
                        c.CutLiteralMatch);
                break;
            case TokenKind.Copy:
                (cycles, cut) = (c.Copy, c.CutCopy);
                break;
            case TokenKind.Match:
                if (t.Value <= o.Near)
                {
                    (cycles, cut) = (c.Near + Wraps(at, t.Length, t.Value), c.CutNear);
                }
                break;
        }
        return cycles + cut * Crossings(at, t.Length) / 1024;
    }

    /// <summary>The price of a call that replays tokens of cycles
    /// cycles.</summary>
    private int CallPrice(int cycles) => o.Weight > 0 ? 4 * o.Weight + c.Call + cycles : 4;

    private int After(int at, int length, int begun)
    {
        if (!o.Capped)
        {
            return 0;
        }
        int edge = (at / o.Period + 1) * o.Period;
        return at + length < edge ? begun + 1 : 0;
    }

    internal Plan Program(int from, int to, long[] terminal)
    {
        int unit = o.Unit;
        int levels = o.Capped ? o.Cap + 1 : 1;
        Matches m = new(input, from, to, o.Reach, o.Near, o.Longest);
        int size = to - from;
        long[][] cost = new long[levels][];
        int[][] choice = new int[levels][];
        for (int t = 0; t < levels; t++)
        {
            cost[t] = new long[size + 1];
            choice[t] = new int[size];
            cost[t][size] = terminal[t];
        }
        Plan p = new(from, size, cost, choice, m);
        int runMost = o.LongestRun;
        for (int q0 = size - 1; q0 >= 0; q0--)
        {
            int at = from + q0;
            int edge = o.Capped ? (at / o.Period + 1) * o.Period - from : int.MaxValue;
            int repeat = 0, repeatBytes = 1;
            if (codes.Repeats > 0)
            {
                repeat = Math.Min(Math.Min(m.Run[q0], o.Longest), codes.Repeats);
            }
            else if (o.Jump)
            {
                repeat = Math.Min(m.Run[q0], o.Longest);
                repeatBytes = 2;
            }
            else if (unit == 1)
            {
                repeat = Math.Min(m.Run[q0], MaatFormat.RunMost);
            }
            int literalMatch = 0, literalOffset = 0;
            if (o.Jump && q0 + 1 < size && m.NearOffset[q0 + 1] <= o.Near)
            {
                literalMatch = Math.Min(m.NearLength[q0 + 1], o.Longest);
                literalOffset = m.NearOffset[q0 + 1];
            }
            int near = m.NearLength[q0], nearOffset = m.NearOffset[q0];
            int far = m.FarLength[q0];
            int farCost = MaatStream.Cost(TokenKind.Match, 1, m.FarOffset[q0], unit, o.Near);
            int literals = Math.Min(runMost, size - q0);
            for (int t = 0; t < levels; t++)
            {
                if (o.Capped && t == o.Cap)
                {
                    cost[t][q0] = Inf;
                    continue;
                }
                int next = o.Capped ? t + 1 : 0;
                long best = Inf;
                int pick = 0;
                for (int n = 1; n <= literals; n++)
                {
                    int q = q0 + n;
                    long v = Price(Head(n) + n * unit, c.Literals, c.CutLiterals, at, n)
                            + cost[q < edge ? next : 0][q];
                    if (v < best)
                    {
                        best = v;
                        pick = n << 3 | ChooseLiterals;
                    }
                }
                for (int n = 1; n <= repeat; n++)
                {
                    int q = q0 + n;
                    var (cycles, cut) = RepeatCycles(n);
                    long v = Price(repeatBytes, cycles, cut, at, n) + cost[q < edge ? next : 0][q];
                    if (v < best)
                    {
                        best = v;
                        pick = n << 3 | ChooseRepeat;
                    }
                }
                for (int n = 1; n <= near; n++)
                {
                    int q = q0 + n;
                    long v = Price(2, c.Near, c.CutNear, at, n) + Wraps(at, n, nearOffset)
                            + cost[q < edge ? next : 0][q];
                    if (v < best)
                    {
                        best = v;
                        pick = n << 3 | ChooseNear;
                    }
                }
                for (int n = 1; n <= literalMatch; n++)
                {
                    int q = q0 + 1 + n;
                    long v = Price(2 + unit, c.LiteralMatch, c.CutLiteralMatch, at, n + 1)
                            + Wraps(at + 1, n, literalOffset) + cost[q < edge ? next : 0][q];
                    if (v < best)
                    {
                        best = v;
                        pick = n << 3 | ChooseLiteralMatch;
                    }
                }
                if (far > near)
                {
                    for (int n = near + 1; n <= far; n++)
                    {
                        int q = q0 + n;
                        long v = Price(farCost, c.Far, c.CutFar, at, n)
                                + cost[q < edge ? next : 0][q];
                        if (v < best)
                        {
                            best = v;
                            pick = n << 3 | 4;
                        }
                    }
                }
                if (t == 0)
                {
                    p.TokenCost[q0] = best;
                    p.TokenChoice[q0] = pick;
                    if (edges.TryGetValue(at, out List<Edge>? calls))
                    {
                        foreach (Edge e in calls)
                        {
                            if (e.End <= to)
                            {
                                long v = e.Price + cost[0][e.End - from];
                                if (v < best)
                                {
                                    best = v;
                                    pick = ChooseCall;
                                }
                            }
                        }
                    }
                }
                cost[t][q0] = best;
                choice[t][q0] = pick;
            }
        }
        return p;
    }

    /// <summary>Writes the tokens of a planned section, from begun tokens
    /// begun in its first period, and returns the count where it
    /// ends.</summary>
    /// <exception cref="ArgumentException">where no parse keeps the
    /// cap</exception>
    internal int Write(Plan p, int begun) => Write(p, begun, false);

    /// <summary>Writes the tokens of a planned section as Write(p, begun)
    /// does; where closed is set, a call ends before the section ends, so
    /// no call is open at its end (SPEC.md 7).</summary>
    internal int Write(Plan p, int begun, bool closed)
    {
        int q0 = 0, t = begun;
        if (p.Cost[t][0] >= Inf)
        {
            throw new ArgumentException($"no parse of units {p.From} to {p.From + p.Size}"
                    + $" keeps a cap of {o.Cap} tokens in {o.Period} units");
        }
        while (q0 < p.Size)
        {
            int at = p.From + q0;
            long best = p.Cost[t][q0];
            int pick = p.Choice[t][q0];
            if ((pick & 7) == ChooseCall)
            {
                // a call of the pass before; the calls below find it where the
                // stream of this pass has it
                best = p.TokenCost[q0];
                pick = p.TokenChoice[q0];
            }
            Token token = (pick & 7) switch
            {
                ChooseLiterals => new Token(TokenKind.Literals, pick >> 3, at),
                ChooseRepeat => new Token(TokenKind.Repeat, pick >> 3, 1),
                ChooseNear => new Token(TokenKind.Match, pick >> 3, p.M.NearOffset[q0]),
                ChooseLiteralMatch => new Token(TokenKind.LiteralMatch, (pick >> 3) + 1,
                        p.M.NearOffset[q0 + 1], at),
                _ => new Token(TokenKind.Match, pick >> 3, p.M.FarOffset[q0]),
            };
            int tokenEnd = -1, first = -1, deep = 0;
            if (o.Copies && Key(at) is ulong copyKey
                    && copyIndex.TryGetValue(copyKey, out List<int>? sources))
            {
                foreach (int source in sources)
                {
                    int length = CopyLength(source, at, p);
                    for (int n = length; n >= 1; n--)
                    {
                        long v = Price(4, c.Copy, c.CutCopy, at, n) + p.Cost[After(at, n, t)][q0 + n];
                        if (v < best)
                        {
                            best = v;
                            token = new Token(TokenKind.Copy, n, source);
                        }
                    }
                }
            }
            if (o.Calls && (!o.Capped || t + 1 < o.Cap) && Key(at) is ulong callKey
                    && callIndex.TryGetValue(callKey, out List<int>? froms))
            {
                foreach (int from in froms)
                {
                    List<int> reach = Replay(from, at, t, p);
                    for (int k = 0; k < reach.Count; k += 5)
                    {
                        if (closed && reach[k] == p.From + p.Size)
                        {
                            continue;
                        }
                        long v = CallPrice(reach[k + 4]) + p.Cost[reach[k + 2]][reach[k] - p.From];
                        if (v < best)
                        {
                            best = v;
                            token = new Token(TokenKind.Call, reach[k] - at, placed[from],
                                    reach[k + 1]);
                            tokenEnd = reach[k + 2];
                            first = from;
                            deep = reach[k + 3] + 1;
                        }
                    }
                }
            }
            if (found != null)
            {
                FindCalls(found, p, at, token.Length, closed);
            }
            Emit(token, at, first, deep);
            t = token.Kind == TokenKind.Call ? tokenEnd : After(at, token.Length, t);
            Total += best - p.Cost[t][q0 + token.Length];
            q0 += token.Length;
            if (p.Cost[t][q0] >= Inf)
            {
                throw new ArgumentException($"the pass left the program's paths at unit {at}");
            }
        }
        return t;
    }

    /// <summary>Keeps each call at the n units from unit at on as an edge
    /// for the next pass.</summary>
    private void FindCalls(Dictionary<int, List<Edge>> into, Plan p, int at, int n, bool closed)
    {
        for (int a = at; a < at + n; a++)
        {
            if (Key(a) is not ulong key || !callIndex.TryGetValue(key, out List<int>? froms))
            {
                continue;
            }
            foreach (int from in froms)
            {
                List<int> reach = Replay(from, a, 0, p);
                for (int k = 0; k < reach.Count; k += 5)
                {
                    if (closed && reach[k] == p.From + p.Size)
                    {
                        continue;
                    }
                    if (!into.TryGetValue(a, out List<Edge>? list))
                    {
                        list = [];
                        into[a] = list;
                    }
                    list.Add(new Edge(reach[k], CallPrice(reach[k + 4])));
                }
            }
        }
    }

    internal void Tail(Token t)
    {
        Stream.Write(t);
        Tokens.Add(t);
        firsts.Add(-1);
        depths.Add(0);
    }

    /// <summary>The places a call to the tokens from first on may end, as
    /// five figures: the unit, the span in bytes, the count of tokens begun,
    /// how deep the calls of the span go, and the cycles of the tokens it
    /// replays. A replay stops at a call D
    /// deep, at the end of the section, at a token that does not write the
    /// input there, or at the cap; a call of the span is replayed whole or
    /// not at all.</summary>
    private List<int> Replay(int first, int at, int begun, Plan p)
    {
        List<int> out_ = [];
        if (Stream.Size + 4 - placed[first] > MaatFormat.BackMost)
        {
            return out_;
        }
        int here = at, span = 0, deep = 0, count = begun + 1, cycles = 0;
        List<int> sequence = [];
        for (int which = first; which < Tokens.Count; which++)
        {
            Token token = Tokens[which];
            if (span + sizes[which] > MaatFormat.SpanMost)
            {
                break;
            }
            sequence.Clear();
            sequence.Add(which);
            if (token.Kind == TokenKind.Call)
            {
                if (depths[which] >= o.Depth)
                {
                    break;
                }
                Leaves(firsts[which], token.Span, sequence);
            }
            int h = here, n = count, y = cycles;
            bool fits = true;
            foreach (int k in sequence)
            {
                Token leaf = Tokens[k];
                if (o.Capped && n >= o.Cap)
                {
                    fits = false;
                    break;
                }
                if (leaf.Kind == TokenKind.Call)
                {
                    n++;
                    y += c.Call;
                    continue;
                }
                if (!Writes(leaf, h, p))
                {
                    fits = false;
                    break;
                }
                y += Replayed(leaf, h);
                n = After(h, leaf.Length, n);
                h += leaf.Length;
            }
            if (!fits)
            {
                break;
            }
            here = h;
            count = n;
            cycles = y;
            span += sizes[which];
            deep = Math.Max(deep, depths[which]);
            out_.Add(here);
            out_.Add(span);
            out_.Add(count);
            out_.Add(deep);
            out_.Add(cycles);
        }
        return out_;
    }

    /// <summary>Adds to out_ the tokens a span of span bytes from token
    /// first on replays, in the order a decoder reads them: a call, then the
    /// tokens of its span.</summary>
    private void Leaves(int first, int span, List<int> out_)
    {
        int got = 0;
        for (int k = first; got < span; k++)
        {
            out_.Add(k);
            if (Tokens[k].Kind == TokenKind.Call)
            {
                Leaves(firsts[k], Tokens[k].Span, out_);
            }
            got += sizes[k];
        }
    }

    /// <summary>Whether a token other than a call, replayed at unit here,
    /// writes the input there.</summary>
    private bool Writes(Token token, int here, Plan p)
    {
        int length = token.Length;
        if (here + length > p.From + p.Size)
        {
            return false;
        }
        return token.Kind switch
        {
            TokenKind.Literals => SameUnits(here, token.Value, length),
            TokenKind.Copy => SameBytes(here, token.Value, length),
            TokenKind.Repeat => here - 1 >= p.From && SameUnits(here, here - 1, length),
            TokenKind.LiteralMatch => input[here] == input[token.Span]
                    && here + 1 - token.Value >= p.From
                    && SameUnits(here + 1, here + 1 - token.Value, length - 1),
            TokenKind.Match => here - token.Value >= p.From
                    && SameUnits(here, here - token.Value, length),
            _ => false,
        };
    }

    private bool SameUnits(int here, int there, int length)
    {
        for (int i = 0; i < length; i++)
        {
            if (input[here + i] != input[there + i])
            {
                return false;
            }
        }
        return true;
    }

    private bool SameBytes(int here, int source, int length)
    {
        int unit = o.Unit;
        for (int i = 0; i < length; i++)
        {
            uint v = 0;
            for (int b = 0; b < unit; b++)
            {
                v = v << 8 | (uint)Stream.At(source + i * unit + b);
            }
            if (v != input[here + i])
            {
                return false;
            }
        }
        return true;
    }

    private int CopyLength(int source, int at, Plan p)
    {
        int unit = o.Unit;
        if (Stream.Size + 4 - source > MaatFormat.BackMost)
        {
            return 0;
        }
        int most = Math.Min(o.Longest, Math.Min(p.From + p.Size - at,
                (Stream.Size - source) / unit));
        int length = 0;
        while (length < most && SameBytes(at + length, source + length * unit, 1))
        {
            length++;
        }
        return length;
    }

    private void Emit(Token token, int at, int first, int deep)
    {
        int unit = o.Unit;
        int start = Stream.Write(token);
        int size = Stream.Size - start;
        if (token.Kind == TokenKind.Copy)
        {
            Copies++;
        }
        else if (token.Kind == TokenKind.Call)
        {
            Calls++;
            Deepest = Math.Max(Deepest, deep);
        }
        if (token.Kind == TokenKind.Literals && o.Copies)
        {
            int step = unit == 1 ? 1 : 2;
            for (int s = start + Head(token.Length); s + 4 <= Stream.Size; s += step)
            {
                ulong key = 0;
                for (int b = 0; b < 4; b++)
                {
                    key = key << 8 | (uint)Stream.At(s + b);
                }
                Remember(copyIndex, key, s, 32);
            }
        }
        if ((token.Kind != TokenKind.Call || o.Depth > 1) && Key(at) is ulong callKey)
        {
            Remember(callIndex, callKey, Tokens.Count, o.Tries);
        }
        Tokens.Add(token);
        firsts.Add(token.Kind == TokenKind.Call ? first : -1);
        depths.Add(token.Kind == TokenKind.Call ? deep : 0);
        placed.Add(start);
        sizes.Add(size);
    }

    /// <summary>The first four bytes of the input from unit at on, or null
    /// where the input ends before them.</summary>
    private ulong? Key(int at)
    {
        int unit = o.Unit;
        int count = 4 / unit;
        if (at + count > input.Length)
        {
            return null;
        }
        ulong key = 0;
        for (int i = 0; i < count; i++)
        {
            key = key << (8 * unit) | input[at + i];
        }
        return key;
    }

    /// <summary>Puts value first in the list of key, keeping the most
    /// recent most.</summary>
    private static void Remember(Dictionary<ulong, List<int>> index, ulong key, int value,
            int most)
    {
        if (!index.TryGetValue(key, out List<int>? list))
        {
            list = [];
            index[key] = list;
        }
        list.Insert(0, value);
        if (list.Count > most)
        {
            list.RemoveAt(most);
        }
    }
}
