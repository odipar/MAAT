namespace Maat;

/// <summary>
/// The packer: an optimal parse of the input under the options, written as
/// a MAAT file and read back before it is returned.
/// </summary>
public static class MaatPacker
{
    /// <summary>The calls of the defaults: at most this many open at
    /// once.</summary>
    public const int Depth = 6;

    /// <summary>The latest tokens a call is tried at, where D is above
    /// 1.</summary>
    public const int Tries = 64;

    /// <summary>The latest tokens a call is tried at, where D is 1.</summary>
    public const int FlatTries = 16;

    /// <summary>
    /// How a stream is packed: the unit size, the reach in units, the
    /// period and the cap (both 0 for none), the loop point in units or -1,
    /// whether copies and calls are written, and Depth, the most calls open
    /// at once. D of the file is the most frames open at once, Depth at
    /// most.
    /// </summary>
    public sealed record Options(int Unit, int Reach, int Period, int Cap, int Loop,
            bool Calls, bool Copies, int Depth)
    {
        /// <summary>Options of D = 1.</summary>
        public Options(int unit, int reach, int period, int cap, int loop, bool calls,
                bool copies)
                : this(unit, reach, period, cap, loop, calls, copies, 1)
        {
        }

        /// <summary>The widest reach, without a cap or a loop, D =
        /// 6.</summary>
        public static Options Of(int unit) =>
                new(unit, MaatFormat.ReachMost(unit), 0, 0, -1, true, true, MaatPacker.Depth);

        /// <summary>These options at a reach of reach units.</summary>
        public Options WithReach(int reach) => this with { Reach = reach };

        /// <summary>These options with the loop at unit loop, or -1.</summary>
        public Options WithLoop(int loop) => this with { Loop = loop };

        /// <summary>These options with a cap of cap tokens a period of
        /// period units.</summary>
        public Options WithCap(int period, int cap) => this with { Period = period, Cap = cap };

        /// <summary>These options with at most depth calls open at
        /// once.</summary>
        public Options WithDepth(int depth) => this with { Depth = depth };

        /// <summary>These options without copies and calls.</summary>
        public Options Plain() => this with { Calls = false, Copies = false };
    }

    /// <summary>
    /// A packed file and its figures: the unit, the output size in bytes,
    /// the stream's bytes, the tokens, the copies and calls among them, D
    /// of the file, the loop in units or 0, the rewind point in units or -1,
    /// and the most tokens a refill of a period read.
    /// </summary>
    public sealed record Result(byte[] File, int Unit, int Size, int Stream, int Tokens,
            int Copies, int Calls, int Depth, int LoopUnits, int Rewind, int MostReads);

    /// <summary>data packed, read back and returned.</summary>
    /// <exception cref="ArgumentException">where the options do not fit the
    /// input or no parse keeps the cap</exception>
    public static Result Pack(byte[] data, Options o)
    {
        int unit = o.Unit;
        if (MaatFormat.CheckUnit(unit) is string problem)
        {
            throw new ArgumentException(problem);
        }
        if (data.Length == 0)
        {
            throw new ArgumentException("an empty input");
        }
        if (o.Reach < 1 || o.Reach > MaatFormat.ReachMost(unit))
        {
            throw new ArgumentException($"a reach of {o.Reach} is not"
                    + $" 1..{MaatFormat.ReachMost(unit)} units");
        }
        if ((o.Period == 0) != (o.Cap == 0) || o.Period < 0 || o.Period > 65535
                || o.Cap < 0 || o.Cap > 65535)
        {
            throw new ArgumentException($"a period of {o.Period} units with a cap of {o.Cap}");
        }
        if (o.Depth < 1 || o.Depth > MaatFormat.DepthMost)
        {
            throw new ArgumentException($"a D of {o.Depth} is not 1..{MaatFormat.DepthMost}");
        }
        uint[] units = MaatFormat.Split(data, unit);
        int n = units.Length;
        if (o.Loop >= n)
        {
            throw new ArgumentException($"the loop point {o.Loop} is not a unit of the input,"
                    + $" which is {n} units");
        }
        if (o.Cap > 0)
        {
            // The program without the cap is the fewest bytes of any parse,
            // so where its stream keeps the cap it is the fewest under it
            // (R2.5), and the program under the cap, whose work grows with
            // the cap, is left out.
            Result free = Parse(data, units, o, false);
            if (free.MostReads <= o.Cap)
            {
                return free;
            }
        }
        return Parse(data, units, o, true);
    }

    /// <summary>The units parsed and written, by the program under the cap
    /// where <paramref name="capped"/> is set and by the program without it
    /// otherwise; the file records the period and the cap of
    /// <paramref name="o"/> either way.</summary>
    private static Result Parse(byte[] data, uint[] units, Options o, bool capped)
    {
        int unit = o.Unit;
        int n = units.Length;
        int period = capped ? o.Period : 0;
        int cap = capped ? o.Cap : 0;
        MaatParser r = new(units, new ParseOptions(unit, o.Reach, period, cap, o.Calls,
                o.Copies, o.Depth, o.Depth > 1 ? Tries : FlatTries));
        int levels = cap > 0 ? cap + 1 : 1;
        int loopUnits = 0, rewind = -1;
        if (o.Loop < 0)
        {
            r.Write(r.Program(0, n, new int[levels]), 0);
            r.Tail(new Token(TokenKind.End));
        }
        else if (n - o.Loop <= o.Reach)
        {
            int[] terminal = new int[levels];
            if (cap > 0)
            {
                terminal[cap] = MaatParser.Inf;
            }
            loopUnits = n - o.Loop;
            r.Write(r.Program(0, n, terminal), 0);
            r.Tail(new Token(TokenKind.Loop, 0, loopUnits));
        }
        else
        {
            rewind = o.Loop;
            Plan tail = r.Program(o.Loop, n, new int[levels]);
            int begun = 0;
            if (o.Loop > 0)
            {
                int[] terminal = new int[levels];
                for (int t = 0; t < levels; t++)
                {
                    terminal[t] = tail.Value(t);
                }
                // at version 3 no call is open at the rewind point
                begun = r.Write(r.Program(0, o.Loop, terminal), 0, o.Depth > 1);
            }
            r.Write(tail, begun);
            r.Tail(new Token(TokenKind.End));
        }
        byte[] stream = r.Stream.Bytes();
        int rewindBytes = rewind >= 0 ? rewind * unit : MaatFormat.NoRewind;
        // A stream whose spans contain calls is of version 3, and D is the most
        // frames open at once.
        // Where the stream would go on more than BackMost bytes past the span
        // of such a call, it is packed again without calls inside calls.
        int version = MaatFormat.FlatVersion, depth = 1;
        if (r.Deepest > 1)
        {
            var (frames, furthest) = MaatDecoder.Folds(stream, unit);
            if (furthest > MaatFormat.BackMost)
            {
                return Parse(data, units, o.WithDepth(1), capped);
            }
            version = MaatFormat.Version;
            depth = Math.Max(1, frames);
        }
        MaatFormat.File f = new(unit, n * unit, rewindBytes, o.Reach, o.Period, o.Cap,
                depth, version, stream);
        byte[] padded = new byte[n * unit];
        data.CopyTo(padded, 0);
        int most = Check(f, padded, loopUnits, rewind);
        if (capped && most > o.Cap)
        {
            throw new InvalidOperationException($"a refill read {most} tokens under a cap"
                    + $" of {o.Cap}");
        }
        return new Result(MaatFormat.Write(f), unit, n * unit, stream.Length, r.Tokens.Count,
                r.Copies, r.Calls, depth, loopUnits, rewind, most);
    }

    /// <summary>A file read back: three passes against the input, and the
    /// first pass a period at a time. Returns the most tokens a refill read,
    /// or 0 without a cap.</summary>
    private static int Check(MaatFormat.File f, byte[] padded, int loopUnits, int rewind)
    {
        int unit = f.Unit;
        bool loops = loopUnits > 0 || rewind >= 0;
        byte[] played = MaatDecoder.Decode(f, loops ? 3 : 1);
        int loopBytes = loopUnits > 0 ? loopUnits * unit
                : rewind >= 0 ? padded.Length - rewind * unit : 0;
        List<byte> expected = [.. padded];
        for (int i = 0; i < 2 * Math.Min(loopBytes, 1); i++)
        {
            expected.AddRange(padded[(padded.Length - loopBytes)..]);
        }
        if (!played.AsSpan().SequenceEqual(expected.ToArray()))
        {
            throw new InvalidOperationException("the stream does not read back as the input");
        }
        if (f.Cap == 0)
        {
            return 0;
        }
        MaatDecoder d = new(f.Stream, unit, f.Reach * unit, f.Depth, f.Version);
        int most = 0;
        for (int at = 0; at < f.Size / unit; at += f.Period)
        {
            d.Refill(Math.Min(f.Period, f.Size / unit - at));
            most = Math.Max(most, d.Reads);
        }
        return most;
    }
}
