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

    /// <summary>The most entries of the table for a parse under a cap, which
    /// has one for each unit and number of tokens. Its figures are 12 bytes
    /// an entry.</summary>
    private const int TableMost = 1 << 27;

    /// <summary>The weight of Options.Jump: the sum of the changes of bytes
    /// and cycles a tune is the least from a weight of 128 to 256.</summary>
    public const int JumpWeight = 128;

    /// <summary>The passes of Options.Jump: four passes write the bytes of
    /// nine.</summary>
    public const int JumpPasses = 4;

    /// <summary>The most units a call of 68k/MAAT_fast.S writes at unit size
    /// unit: the moves of its ladders, MAAT_RUNG.</summary>
    public static int JumpBudgetMost(int unit) => unit == 1 ? 32 : 16;

    /// <summary>
    /// How a stream is packed: the unit size, the reach in units, the
    /// period and the cap (both 0 for none), the loop point in units or -1,
    /// whether copies and calls are written, and Depth, the most calls open
    /// at once. D of the file is the most frames open at once, Depth at
    /// most.
    ///
    /// Near is the furthest offset of the one-byte form in units, NearMost
    /// where it is 0. Longest is the longest match or copy in units,
    /// MatchMost where it is 0, and LongestRun the longest literal run in
    /// units, that of the unit size where it is 0. A Weight above 0 parses
    /// for the cycles of 68k/MAAT_fast.S as well as the bytes, at Weight
    /// cycles a byte, for refills of Refill units through a ring of Ring
    /// units: a match whose source is behind the ring's first byte, and
    /// where the ring is not a multiple of the refill, a cut at the ring's
    /// end. A Ring of 0 leaves both out. A Weight of 0 parses for bytes
    /// alone.
    ///
    /// A Version of 4 writes a file of version 4: the jump form of
    /// doc/SPEC.md 3.9, with the repeat and the literal match. It caps Near
    /// at 254 bytes, Longest at 63 units and LongestRun at 127, or 16 at k =
    /// 1, and a LongestRun of 0 is that cap. A Version of 0 writes version 1
    /// or 3, as D sets.
    ///
    /// Passes above 1 parses up to Passes times. Each pass after the first
    /// plans with the calls the pass before found at each unit, and Pack
    /// keeps the pass whose tokens cost the least. A parse under the cap, or
    /// without calls, is one pass, and so is a Passes of 0 or 1.
    /// </summary>
    public sealed record Options(int Unit, int Reach, int Period, int Cap, int Loop,
            bool Calls, bool Copies, int Depth)
    {
        /// <summary>The furthest offset of the one-byte form, in units, or
        /// 0.</summary>
        public int Near { get; init; }

        /// <summary>The longest match or copy, in units, or 0.</summary>
        public int Longest { get; init; }

        /// <summary>The longest literal run, in units, or 0.</summary>
        public int LongestRun { get; init; }

        /// <summary>The cycles a byte weighs, or 0.</summary>
        public int Weight { get; init; }

        /// <summary>The units of a refill, where Weight is above 0.</summary>
        public int Refill { get; init; }

        /// <summary>The units of the ring, or 0.</summary>
        public int Ring { get; init; }

        /// <summary>The version written: 4, or 0 for 1 or 3.</summary>
        public int Version { get; init; }

        /// <summary>The most passes of the parse.</summary>
        public int Passes { get; init; }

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

        /// <summary>The options of version 4 for 68k/MAAT_fast.S at unit size
        /// unit, through a ring of ring bytes, refilled refill units at a
        /// time: a reach of the ring, the parse weighed at JumpWeight cycles
        /// a byte in JumpPasses passes, D = 6, without a cap or a
        /// loop.</summary>
        /// <exception cref="ArgumentException">where the ring is not a
        /// multiple of the unit size up to 256 bytes, or the refill is not 1
        /// to JumpBudgetMost</exception>
        public static Options Jump(int unit, int ring, int refill)
        {
            if (MaatFormat.CheckUnit(unit) is string problem)
            {
                throw new ArgumentException(problem);
            }
            if (ring < unit || ring > 256 || ring % unit != 0)
            {
                throw new ArgumentException(
                        $"a ring of {ring} bytes is not a multiple of {unit} up to 256");
            }
            int budget = JumpBudgetMost(unit);
            if (refill < 1 || refill > budget)
            {
                throw new ArgumentException($"a refill of {refill} units is not 1..{budget}");
            }
            return Of(unit) with
            {
                Reach = ring / unit,
                Version = MaatFormat.JumpVersion,
                Passes = JumpPasses,
                Weight = JumpWeight,
                Refill = refill,
                Ring = ring / unit,
            };
        }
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
        if (o.Near < 0 || o.Near > MaatFormat.NearMost)
        {
            throw new ArgumentException($"a one-byte reach of {o.Near} is not"
                    + $" 0..{MaatFormat.NearMost}");
        }
        int runMost = MaatFormat.RunMostAt(unit);
        if (o.Version == MaatFormat.JumpVersion)
        {
            runMost = Math.Max(runMost, MaatFormat.JumpRunMost);
        }
        if (o.Longest < 0 || o.Longest > MaatFormat.MatchMost || o.LongestRun < 0
                || o.LongestRun > runMost)
        {
            throw new ArgumentException($"a longest match of {o.Longest} and run of"
                    + $" {o.LongestRun} units");
        }
        if (o.Weight < 0 || o.Refill < 0 || o.Ring < 0 || (o.Weight > 0 && o.Refill == 0))
        {
            throw new ArgumentException($"a weight of {o.Weight} for refills of {o.Refill}"
                    + $" units through {o.Ring}");
        }
        if (o.Version != 0 && o.Version != MaatFormat.JumpVersion)
        {
            throw new ArgumentException($"a version of {o.Version}");
        }
        if (o.Passes < 0)
        {
            throw new ArgumentException($"{o.Passes} passes");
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
            long entries = (o.Cap + 1L) * (n + 1L);
            if (entries > TableMost)
            {
                throw new ArgumentException($"a cap of {o.Cap} tokens over {n} units is a table"
                        + $" of {entries} entries, more than {TableMost}");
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
        int passes = Math.Max(o.Passes, 1);
        if ((capped && o.Cap > 0) || !o.Calls)
        {
            passes = 1;
        }
        Result? kept = null;
        Dictionary<int, List<Edge>> edges = [];
        long least = 0;
        for (int pass = 0; pass < passes; pass++)
        {
            var (result, total, found) = ParseOnce(data, units, o, capped, edges,
                    pass + 1 < passes);
            if (result is null)
            {
                if (pass == 0)
                {
                    // Where the stream would go on more than BackMost bytes past
                    // the span of a call that is the last token of a span, it is
                    // packed again without calls inside calls.
                    return Parse(data, units, o.WithDepth(1), capped);
                }
                edges = found;
                continue;
            }
            if (kept is null || total < least)
            {
                kept = result;
                least = total;
            }
            edges = found;
        }
        // the first pass returns above or keeps its result
        return kept!;
    }

    /// <summary>One pass of Parse, planned with edges, the calls the pass
    /// before found at each unit: its result, or null where the stream goes
    /// on more than BackMost bytes past the span of a call that is the last
    /// token of a span; the price of its tokens; and where record is set,
    /// the calls it found at each unit.</summary>
    private static (Result? Result, long Total, Dictionary<int, List<Edge>> Found) ParseOnce(
            byte[] data, uint[] units, Options o, bool capped, Dictionary<int, List<Edge>> edges,
            bool record)
    {
        int unit = o.Unit;
        int n = units.Length;
        int period = capped ? o.Period : 0;
        int cap = capped ? o.Cap : 0;
        bool jump = o.Version == MaatFormat.JumpVersion;
        int near = o.Near == 0 ? MaatFormat.NearMost : o.Near;
        int longest = o.Longest == 0 ? MaatFormat.MatchMost : o.Longest;
        int longestRun = o.LongestRun;
        if (longestRun == 0)
        {
            longestRun = jump ? MaatFormat.JumpRunMost : MaatFormat.RunMostAt(unit);
        }
        if (jump)
        {
            near = Math.Min(near, MaatFormat.JumpNearMost(unit));
            longest = Math.Min(longest, MaatFormat.JumpMost);
            longestRun = Math.Min(longestRun, MaatFormat.JumpAt(unit).RunMost);
        }
        int from = -1, loopLength = 0;
        if (o.Loop >= 0 && n - o.Loop > o.Reach)
        {
            from = o.Loop;
            loopLength = n - o.Loop;
        }
        MaatParser r = new(units, new ParseOptions(unit, o.Reach, period, cap, o.Calls,
                o.Copies, o.Depth, o.Depth > 1 ? Tries : FlatTries, near, longest, longestRun,
                o.Weight, o.Refill, o.Ring, from, loopLength, jump));
        r.Plans(edges, record);
        int levels = cap > 0 ? cap + 1 : 1;
        int loopUnits = 0, rewind = -1;
        if (o.Loop < 0)
        {
            r.Write(r.Program(0, n, new long[levels]), 0);
            r.Tail(new Token(TokenKind.End));
        }
        else if (n - o.Loop <= o.Reach)
        {
            long[] terminal = new long[levels];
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
            Plan tail = r.Program(o.Loop, n, new long[levels]);
            int begun = 0;
            if (o.Loop > 0)
            {
                long[] terminal = new long[levels];
                for (int t = 0; t < levels; t++)
                {
                    terminal[t] = tail.Value(t);
                }
                // from version 2 on no call is open at the rewind point
                begun = r.Write(r.Program(0, o.Loop, terminal), 0,
                        o.Depth > 1 || o.Version == MaatFormat.JumpVersion);
            }
            r.Write(tail, begun);
            r.Tail(new Token(TokenKind.End));
        }
        byte[] stream = r.Stream.Bytes();
        int rewindBytes = rewind >= 0 ? rewind * unit : MaatFormat.NoRewind;
        // A stream whose spans contain calls is of version 3, and D is the most
        // frames open at once.
        int version = MaatFormat.FlatVersion, depth = 1;
        if (r.Deepest > 1)
        {
            var (frames, furthest) = MaatDecoder.Folds(stream, unit, jump);
            if (furthest > MaatFormat.BackMost)
            {
                return (null, 0, r.Found);
            }
            version = MaatFormat.Version;
            depth = Math.Max(1, frames);
        }
        if (jump)
        {
            version = MaatFormat.JumpVersion;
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
        return (new Result(MaatFormat.Write(f), unit, n * unit, stream.Length, r.Tokens.Count,
                r.Copies, r.Calls, depth, loopUnits, rewind, most), r.Total, r.Found);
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
            // the refill in which a pass ends reads the loop token too
            d.Refill(loopUnits > 0 ? f.Period : Math.Min(f.Period, f.Size / unit - at));
            most = Math.Max(most, d.Reads);
        }
        return most;
    }
}
