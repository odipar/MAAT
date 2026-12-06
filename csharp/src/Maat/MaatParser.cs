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

    internal Matches(uint[] input, int from, int to, int reach)
    {
        int size = to - from;
        NearLength = new int[size];
        NearOffset = new int[size];
        FarLength = new int[size];
        FarOffset = new int[size];
        Run = new int[size];
        int near = Math.Min(reach, MaatFormat.NearMost);
        int most = Math.Min(reach, size - 1);
        for (int offset = 1; offset <= most; offset++)
        {
            int length = 0;
            for (int i = size - 1; i >= offset; i--)
            {
                length = input[from + i] == input[from + i - offset]
                        ? Math.Min(length + 1, MaatFormat.MatchMost) : 0;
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
/// a cap; Depth is D, and Tries the latest tokens a call is tried
/// at.</summary>
internal readonly record struct ParseOptions(int Unit, int Reach, int Period, int Cap,
        bool Calls, bool Copies, int Depth, int Tries)
{
    internal bool Capped => Cap > 0;
}

/// <summary>The program over one section of the input.</summary>
internal sealed class Plan(int from, int size, int[][] cost, int[][] choice, Matches m)
{
    internal readonly int From = from;
    internal readonly int Size = size;
    internal readonly int[][] Cost = cost;
    internal readonly int[][] Choice = choice;
    internal readonly Matches M = m;

    internal int Value(int begun) => Cost[begun][0];
}

/// <summary>The program and the pass forward of MaatParser in the Java
/// tree. Where D is above 1, a span may contain a call whose calls go less
/// than D deep: the replay reads such a call whole, the tokens of its span
/// in the order a decoder reads them, and a call is as deep as the deepest
/// call of its span and one more.</summary>
internal sealed class MaatParser
{
    /// <summary>A value no parse reaches.</summary>
    internal const int Inf = int.MaxValue / 4;

    // The kinds of choice the program records, in the low three bits.
    private const int ChooseLiterals = 1;
    private const int ChooseRepeat = 2;
    private const int ChooseNear = 3;

    private readonly uint[] input;
    private readonly ParseOptions o;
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

    internal MaatParser(uint[] input, ParseOptions o)
    {
        this.input = input;
        this.o = o;
        Stream = new MaatStream(input, o.Unit);
    }

    private int After(int at, int length, int begun)
    {
        if (!o.Capped)
        {
            return 0;
        }
        int edge = (at / o.Period + 1) * o.Period;
        return at + length < edge ? begun + 1 : 0;
    }

    internal Plan Program(int from, int to, int[] terminal)
    {
        int unit = o.Unit;
        int levels = o.Capped ? o.Cap + 1 : 1;
        Matches m = new(input, from, to, o.Reach);
        int size = to - from;
        int[][] cost = new int[levels][];
        int[][] choice = new int[levels][];
        for (int t = 0; t < levels; t++)
        {
            cost[t] = new int[size + 1];
            choice[t] = new int[size];
            cost[t][size] = terminal[t];
        }
        int head = MaatFormat.RunHead(unit);
        int runMost = MaatFormat.RunMostAt(unit);
        for (int q0 = size - 1; q0 >= 0; q0--)
        {
            int at = from + q0;
            int edge = o.Capped ? (at / o.Period + 1) * o.Period - from : int.MaxValue;
            int repeat = unit == 1 ? Math.Min(m.Run[q0], MaatFormat.RunMost) : 0;
            int near = m.NearLength[q0];
            int far = m.FarLength[q0];
            int farCost = MaatStream.Cost(TokenKind.Match, 1, m.FarOffset[q0], unit);
            int literals = Math.Min(runMost, size - q0);
            for (int t = 0; t < levels; t++)
            {
                if (o.Capped && t == o.Cap)
                {
                    cost[t][q0] = Inf;
                    continue;
                }
                int next = o.Capped ? t + 1 : 0;
                int best = Inf, pick = 0;
                for (int n = 1; n <= literals; n++)
                {
                    int q = q0 + n;
                    int v = head + n * unit + cost[q < edge ? next : 0][q];
                    if (v < best)
                    {
                        best = v;
                        pick = n << 3 | ChooseLiterals;
                    }
                }
                for (int n = 1; n <= repeat; n++)
                {
                    int q = q0 + n;
                    int v = 1 + cost[q < edge ? next : 0][q];
                    if (v < best)
                    {
                        best = v;
                        pick = n << 3 | ChooseRepeat;
                    }
                }
                for (int n = 1; n <= near; n++)
                {
                    int q = q0 + n;
                    int v = 2 + cost[q < edge ? next : 0][q];
                    if (v < best)
                    {
                        best = v;
                        pick = n << 3 | ChooseNear;
                    }
                }
                if (far > near)
                {
                    for (int n = near + 1; n <= far; n++)
                    {
                        int q = q0 + n;
                        int v = farCost + cost[q < edge ? next : 0][q];
                        if (v < best)
                        {
                            best = v;
                            pick = n << 3 | 4;
                        }
                    }
                }
                cost[t][q0] = best;
                choice[t][q0] = pick;
            }
        }
        return new Plan(from, size, cost, choice, m);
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
            int best = p.Cost[t][q0];
            int pick = p.Choice[t][q0];
            Token token = (pick & 7) switch
            {
                ChooseLiterals => new Token(TokenKind.Literals, pick >> 3, at),
                ChooseRepeat => new Token(TokenKind.Repeat, pick >> 3, 1),
                ChooseNear => new Token(TokenKind.Match, pick >> 3, p.M.NearOffset[q0]),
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
                        int v = 4 + p.Cost[After(at, n, t)][q0 + n];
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
                    for (int k = 0; k < reach.Count; k += 4)
                    {
                        if (closed && reach[k] == p.From + p.Size)
                        {
                            continue;
                        }
                        int v = 4 + p.Cost[reach[k + 2]][reach[k] - p.From];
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
            Emit(token, at, first, deep);
            t = token.Kind == TokenKind.Call ? tokenEnd : After(at, token.Length, t);
            q0 += token.Length;
            if (p.Cost[t][q0] >= Inf)
            {
                throw new ArgumentException($"the pass left the program's paths at unit {at}");
            }
        }
        return t;
    }

    internal void Tail(Token t)
    {
        Stream.Write(t);
        Tokens.Add(t);
        firsts.Add(-1);
        depths.Add(0);
    }

    /// <summary>The places a call to the tokens from first on may end, as
    /// quadruples: the unit, the span in bytes, the count of tokens begun
    /// and how deep the calls of the span go. A replay stops at a call D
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
        int here = at, span = 0, deep = 0, count = begun + 1;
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
            int h = here, c = count;
            bool fits = true;
            foreach (int k in sequence)
            {
                Token leaf = Tokens[k];
                if (o.Capped && c >= o.Cap)
                {
                    fits = false;
                    break;
                }
                if (leaf.Kind == TokenKind.Call)
                {
                    c++;
                    continue;
                }
                if (!Writes(leaf, h, p))
                {
                    fits = false;
                    break;
                }
                c = After(h, leaf.Length, c);
                h += leaf.Length;
            }
            if (!fits)
            {
                break;
            }
            here = h;
            count = c;
            span += sizes[which];
            deep = Math.Max(deep, depths[which]);
            out_.Add(here);
            out_.Add(span);
            out_.Add(count);
            out_.Add(deep);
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
        int most = Math.Min(MaatFormat.MatchMost, Math.Min(p.From + p.Size - at,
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
            for (int s = start + MaatFormat.RunHead(unit); s + 4 <= Stream.Size; s += step)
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
