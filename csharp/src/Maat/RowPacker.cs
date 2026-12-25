namespace Maat;

/// <summary>The packer of version 5 (doc/SPEC.md 9): the columns of a table,
/// for 68k/MAAT_rows.S.</summary>
public static class RowPacker
{
    /// <summary>The shortest ring the search for a ring length tries, in
    /// bytes.</summary>
    private const int RingLeast = 64;

    /// <summary>The ring lengths, and the columns, that are planned at
    /// once.</summary>
    private const int Plans = 4;

    /// <summary>
    /// How the columns of a table are packed: Unit is k, 1 or 2, and Refill
    /// the bytes of a refill, 16 or 32: a reader refills one column a row, so
    /// 16 fits a table of up to 16 columns of bytes and 32 one of up to 32.
    /// Ring is N in bytes, a multiple of the refill from two of them to 256,
    /// or 0 for the ring length of the least price: each is tried without
    /// calls. Loop is the byte of a column where the loop begins, or -1.
    ///
    /// The parse finds the least price: Weight cycles a byte, plus the cycles
    /// of the reader. Depth is the most calls open at once, Tries the tokens a
    /// call is tried at, and Passes the passes of the parse, each planned with
    /// the calls the pass before found. Plain leaves the calls out.
    ///
    /// Pairs is for a table whose reader has a state for it alone: a ring of
    /// up to RowFile.PairMost bytes is one of two in a page, which is the
    /// reader's build of MAAT_STRIDE = 128, and for a Ring of 0 the bytes of
    /// the state are in the price of each length. The build of 256 of the same
    /// refill reads the file too.
    /// </summary>
    public sealed record Options(int Unit = 1, int Ring = 0, int Refill = 16, int Loop = -1,
            int Weight = 160, int Depth = 6, int Tries = 64, int Passes = 4, bool Plain = false,
            bool Pairs = false)
    {
        /// <summary>The bytes from one ring to the next in the reader of a
        /// file, at a ring of so many bytes.</summary>
        internal int Stride(int ring) =>
                Pairs && ring <= RowFile.PairMost ? RowFile.PairMost : RowFile.RingMost;

        /// <summary>The reason the options are an error for columns of size
        /// bytes, or null.</summary>
        internal string? Check(int size)
        {
            if (!RowFile.IsUnitSize(Unit))
            {
                return $"unit size {Unit} is not 1 or 2";
            }
            if (RowFile.CheckRing(Ring == 0 ? RowFile.RingMost : Ring, Refill) is string problem)
            {
                return problem;
            }
            if (Loop < -1 || Loop >= MaatFormat.PaddedLength(size, Unit)
                    || (Loop >= 0 && Loop % Unit != 0))
            {
                return $"the loop point {Loop} is not a unit of a column of {size} bytes";
            }
            return Weight < 0 || Depth is < 1 or > RowFile.DepthMost || Tries < 1 || Passes < 1
                    ? $"a weight of {Weight}, a depth of {Depth}, {Tries} tries and {Passes} passes"
                    : null;
        }
    }

    /// <summary>
    /// A packed file and its figures: k, the ring and the refill in bytes, the
    /// bytes of a column and of the streams, the tokens, the calls among them,
    /// D, and the cycles of the turns of the columns, from the first refill to
    /// the last one a table without a loop has. Stride is the MAAT_STRIDE of
    /// the reader these are the cycles of.
    /// </summary>
    public sealed record Result(byte[] File, int Unit, int Ring, int Refill, int Size, int Stream,
            int Tokens, int Calls, int Depth, long Cycles, int Stride);

    /// <summary>Packs the columns of a table, all of one length, reads the
    /// file back, and returns it. A column is padded with zeros to a whole
    /// number of units. An ArgumentException has the reason where the columns
    /// or the options are an error.</summary>
    public static Result Pack(byte[][] columns, Options o)
    {
        if (columns.Length is < 1 or > RowFile.ColumnsMost)
        {
            throw new ArgumentException($"{columns.Length} columns are not 1..{RowFile.ColumnsMost}");
        }
        int size = columns[0].Length;
        for (int j = 0; j < columns.Length; j++)
        {
            if (columns[j].Length != size)
            {
                throw new ArgumentException(
                        $"column {j} has {columns[j].Length} bytes, and column 0 has {size}");
            }
        }
        if (size == 0)
        {
            throw new ArgumentException("an empty input");
        }
        if (o.Check(size) is string problem)
        {
            throw new ArgumentException(problem);
        }
        uint[][] units = [.. columns.Select(column => MaatFormat.Split(column, o.Unit))];
        int loop = o.Loop < 0 ? -1 : o.Loop / o.Unit;
        int ring = o.Ring == 0 ? BestRing(units, o, loop) : o.Ring;
        Packed p = Pack(units, o, ring, loop);
        int padded = MaatFormat.PaddedLength(size, o.Unit);
        byte[] file = RowFile.Write(o.Unit, padded, o.Loop, ring, o.Refill, p.Depth, p.Starts,
                p.Stream);
        Check(file, columns);
        return new Result(file, o.Unit, ring, o.Refill, padded, p.Stream.Length, p.Tokens, p.Calls,
                p.Depth, p.Cycles, o.Stride(ring));
    }

    /// <summary>The ring length of the least price, the shortest of equal
    /// ones.</summary>
    private static int BestRing(uint[][] units, Options o, int loop)
    {
        long[] prices = new long[(RowFile.RingMost - RingLeast) / o.Refill + 1];
        Parallel.For(0, prices.Length, new ParallelOptions { MaxDegreeOfParallelism = Plans }, i =>
        {
            int ring = RingLeast + i * o.Refill;
            RowParser parser = new(o, ring);
            for (int j = 0; j < units.Length; j++)
            {
                prices[i] += parser.ColumnAt(j).Planned(parser.Matched(units[j], loop), null);
            }
            if (o.Pairs)
            {
                prices[i] = WithState(prices[i], units.Length, o, ring);
            }
        });
        int best = 0;
        for (int i = 0; i < prices.Length; i++)
        {
            if (prices[i] < prices[best])
            {
                best = i;
            }
        }
        return RingLeast + best * o.Refill;
    }

    /// <summary>The price of a table with its state, from the one without
    /// calls. Calls lower the price of the file and not that of the state, so
    /// a byte of the state counts twice, and once where the packer does not
    /// write calls. The state is that of four calls open at once: the passes
    /// behind define D, 2 to 4 for most tables.</summary>
    private static long WithState(long price, int columns, Options o, int ring)
    {
        int depth = o.Plain ? 0 : Math.Min(o.Depth, 4);
        long weight = o.Plain ? o.Weight : 2L * o.Weight;
        return price + weight
                * RowFile.StateBytes(columns, depth, o.Refill, ring, o.Stride(ring));
    }

    /// <summary>Plans a column while others are planned and
    /// written.</summary>
    private static Task<RowParser> Plan(Options o, int ring, RowParser? before,
            RowParser.Column column, int j) =>
            Task.Run(() => RowParser.Planner(o, ring, before, column, j));

    /// <summary>The streams of a table, with the start of each column in
    /// them.</summary>
    private sealed record Packed(byte[] Stream, int[] Starts, int Tokens, int Calls, int Depth,
            long Cycles, long Price);

    /// <summary>Writes the columns behind one another, so that a call reaches
    /// the tokens of the columns before it, in passes: each pass after the
    /// first is planned with the calls of the pass before, and the cheapest is
    /// kept. The end token follows the streams of a table without a
    /// loop.</summary>
    private static Packed Pack(uint[][] units, Options o, int ring, int loop)
    {
        RowParser matcher = new(o, ring);
        RowParser.Column[] columns = [.. units.Select(column => matcher.Matched(column, loop))];
        int passes = o.Plain ? 1 : o.Passes;
        Packed? kept = null;
        RowParser? before = null;
        for (int pass = 0; pass < passes; pass++)
        {
            RowParser parser = new(o, ring);
            int[] starts = new int[columns.Length];
            Queue<Task<RowParser>> plans = [];
            for (int j = 0; j < columns.Length; j++)
            {
                for (int next = j + plans.Count; next < Math.Min(columns.Length, j + Plans); next++)
                {
                    plans.Enqueue(Plan(o, ring, before, columns[next], next));
                }
                starts[j] = parser.Stream.Count;
                parser.ColumnAt(j).WritePlanned(columns[j],
                        plans.Dequeue().GetAwaiter().GetResult());
            }
            before = parser;
            if (kept != null && parser.Price >= kept.Price)
            {
                continue;
            }
            if (loop < 0)
            {
                parser.GoTo(0);
            }
            kept = new Packed([.. parser.Stream], starts, parser.Count, parser.CallCount,
                    parser.Frames(), parser.Cycles, parser.Price);
        }
        return kept ?? throw new InvalidOperationException("a pack without a pass");
    }

    /// <summary>Reads a file back: three passes of a loop against the columns,
    /// and of a table without one the bytes a reader writes a refill ahead of
    /// the last row.</summary>
    private static void Check(byte[] bytes, byte[][] columns)
    {
        RowFile file = RowFile.Read(bytes);
        int size = file.Size;
        for (int j = 0; j < columns.Length; j++)
        {
            byte[] want = new byte[size];
            columns[j].CopyTo(want, 0);
            int read = (size + file.Refill - 1) / file.Refill * file.Refill + file.Refill;
            if (file.Loop >= 0)
            {
                byte[] body = want[file.Loop..];
                want = [.. want, .. body, .. body];
                read = want.Length;
            }
            byte[] got = new RowDecoder(file, j).Next(read);
            if (!got.AsSpan(0, want.Length).SequenceEqual(want))
            {
                throw new InvalidOperationException($"column {j} does not read back as the input");
            }
        }
    }
}
