namespace Maat;

/// <summary>
/// The reference decoder of a column of version 5. It writes through a ring
/// of N bytes as 68k/MAAT_rows.S does, and checks every rule of doc/SPEC.md
/// 9.6 that a stream can break: a broken rule is an InvalidDataException.
/// </summary>
public sealed class RowDecoder
{
    /// <summary>An open call: where its span ends, and where the stream goes
    /// on behind it.</summary>
    private readonly record struct Frame(int End, int Back);

    private readonly RowFile file;
    private readonly byte[] bytes;
    private readonly int unit;
    private readonly byte[] ring;
    private readonly Stack<Frame> frames = new();
    private int write;      // where the next unit is written, in the ring
    private long written;   // the bytes written so far
    private int at;         // the next byte of the file
    private bool moved;     // whether a go to was read behind the last unit
    private long turned;    // the bytes written before the last go to, 0 without one
    private int turn;       // the byte of the file to which it leads

    // the token in hand
    private int left;       // its units left
    private bool literal;
    private int offset;     // of a match in bytes, 0 for a skip
    private int add;        // the constant of an added match
    private int then;       // the units of the match behind the unit of a literal match
    private int thenFrom;   // its offset

    /// <summary>A decoder of column j of a file, from its first
    /// byte.</summary>
    public RowDecoder(RowFile file, int j)
    {
        this.file = file;
        bytes = file.Bytes;
        unit = file.Unit;
        ring = new byte[file.Ring];
        at = file.Starts[j];
    }

    /// <summary>The most frames open at once so far.</summary>
    public int Deepest { get; private set; }

    private bool added; // whether an added match was read

    /// <summary>The columns of a file for so many passes: the output of each
    /// column, and then its loop from the loop point on passes - 1 times. More
    /// than 1 pass of a file that does not loop is an
    /// InvalidDataException.</summary>
    public static byte[][] Decode(RowFile file, int passes)
    {
        if (passes < 1 || (passes > 1 && file.Loop < 0))
        {
            throw new InvalidDataException(
                    $"{passes} passes of a file, and only a loop has more than 1");
        }
        MaatDecoder.Fits(passes, (long)file.Columns * file.Size,
                (long)file.Columns * (file.Size - file.Loop));
        byte[][] columns = new byte[file.Columns][];
        for (int j = 0; j < columns.Length; j++)
        {
            try
            {
                columns[j] = new RowDecoder(file, j).Played(passes);
            }
            catch (InvalidDataException e)
            {
                throw new InvalidDataException($"column {j}: {e.Message}", e);
            }
        }
        return columns;
    }

    /// <summary>Whether a column of the file has an added match. A file without
    /// one plays on the reader's build of MAAT_ADDED = 0.</summary>
    public static bool Added(RowFile file)
    {
        for (int j = 0; j < file.Columns; j++)
        {
            RowDecoder decoder = new(file, j);
            try
            {
                decoder.Played(1);
            }
            catch (InvalidDataException e)
            {
                throw new InvalidDataException($"column {j}: {e.Message}", e);
            }
            if (decoder.added)
            {
                return true;
            }
        }
        return false;
    }

    /// <summary>The bytes of a column that Played decodes at a time.</summary>
    private const int Part = 65536;

    /// <summary>The output of the column and passes - 1 repeats of its loop.
    /// Every pass behind them has to be the same. The check ends at a go to
    /// at byte O + N or later that leads to the same byte of the file, at the
    /// same byte of the loop, as one before it: from O + N on the ring has
    /// bytes of the loop alone. The bytes of a loop that repeats a part count
    /// from the start of that part, so a stream whose loop has another length
    /// ends too.</summary>
    private byte[] Played(int passes)
    {
        List<byte> output = [];
        // in parts, so that a damaged size does not reserve the whole output
        for (int rest = file.Size; rest > 0; rest -= Part)
        {
            output.AddRange(Next(Math.Min(rest, Part)));
        }
        if (file.Loop < 0)
        {
            return [.. output];
        }
        byte[] section = [.. output[file.Loop..]];
        int part = 1;
        while (section.Length % part != 0
                || !section.AsSpan(part).SequenceEqual(section.AsSpan(0, section.Length - part)))
        {
            part++;
        }
        HashSet<(int Turn, int At)> seen = [];
        while (true)
        {
            long before = written;
            int here = (int)((before - file.Size) % section.Length);
            byte[] next = Next(unit);
            if (turned == before && before >= (long)file.Size + ring.Length
                    && !seen.Add((turn, here % part)))
            {
                break;
            }
            if (!next.AsSpan().SequenceEqual(section.AsSpan(here, unit)))
            {
                throw Bad($"byte {before} of the output is not the byte {section.Length}"
                        + " before it");
            }
        }
        for (int pass = 1; pass < passes; pass++)
        {
            output.AddRange(section);
        }
        return [.. output];
    }

    /// <summary>The next count bytes of the column, a whole number of
    /// units.</summary>
    public byte[] Next(int count)
    {
        byte[] output = new byte[count];
        for (int to = 0; to < count; to += unit)
        {
            if (left == 0)
            {
                Token();
            }
            left--;
            ring.AsSpan(WriteUnit(), unit).CopyTo(output.AsSpan(to));
        }
        return output;
    }

    /// <summary>Writes a unit of the token in hand, and returns where it is
    /// in the ring.</summary>
    private int WriteUnit()
    {
        int to = write;
        if (literal)
        {
            for (int i = 0; i < unit; i++)
            {
                ring[to + i] = (byte)Read();
            }
        }
        else if (offset > 0)
        {
            if (offset > written)
            {
                throw Bad($"a match {offset} bytes back at byte {written} of the output");
            }
            int from = (to - offset + ring.Length) % ring.Length;
            if (unit == 1)
            {
                int value = ring[from] + add;
                if (value is < 0 or > 255)
                {
                    throw Bad($"a sum of {value} in an added match");
                }
                ring[to] = (byte)value;
            }
            else
            {
                int value = (ring[from] << 8 | ring[from + 1]) + add;
                ring[to] = (byte)(value >> 8);
                ring[to + 1] = (byte)value;
            }
        }
        else if (written < ring.Length)
        {
            throw Bad($"a skip at byte {written} of the output");
        }
        write = (to + unit) % ring.Length;
        written += unit;
        moved = false;
        if (left == 0 && then > 0)
        {
            (left, then) = (then, 0);
            (literal, offset, add) = (false, thenFrom, 0);
        }
        return to;
    }

    /// <summary>The next byte of the stream.</summary>
    private int Read() => at < bytes.Length ? bytes[at++]
            : throw Bad("the stream goes on past the end of the file");

    private int ReadWord()
    {
        int high = Read();
        return high << 8 | Read();
    }

    /// <summary>Puts a match of n units in hand, whose offset byte is b: 0 is
    /// a skip.</summary>
    private void Match(int n, int b, int sum) =>
            (left, literal, offset, add) = (n, false, Back(b), sum);

    private void Literals(int n) => (left, literal) = (n, true);

    /// <summary>The offset in bytes of an offset byte, 0 for a
    /// skip.</summary>
    private int Back(int b)
    {
        if (b == 0)
        {
            return 0;
        }
        int back = 256 - b;
        return back < ring.Length && back % unit == 0 ? back
                : throw Bad($"an offset of {back} bytes in a ring of {ring.Length}");
    }

    /// <summary>A place in the stream so many bytes before the read
    /// position, up to the 4,294,967,295 of an unsigned long.</summary>
    private int Target(long back)
    {
        long to = at - back;
        return to >= RowFile.Header + 4 * file.Columns && to % unit == 0 ? (int)to
                : throw Bad($"a token that goes {back} bytes back, to byte {to} of the file");
    }

    /// <summary>Reads tokens up to one that writes units, and puts it in
    /// hand.</summary>
    private void Token()
    {
        RowFile.Codes codes = RowFile.Codes.At(unit);
        while (left == 0)
        {
            while (frames.TryPeek(out Frame closes) && at == closes.End)
            {
                at = closes.Back;
                frames.Pop();
            }
            int c = Read();
            if (c == 0)
            {
                Move();
                continue;
            }
            int n = (c + 1) / 2;
            if (c > 128 && c % 2 == 1)
            {
                throw Bad($"a control byte of ${c:X2}");
            }
            if (c == 128)
            {
                int b = Read();
                int w = 65536 - ReadWord();
                if (w % 2 != 0 || w / 2 > RowFile.LongMost)
                {
                    throw Bad($"a long form of ${65536 - w:X4}");
                }
                Match(w / 2, b, 0);
            }
            else if (c > 128)
            {
                Match((256 - c) / 2, Read(), 0);
            }
            else if (c % 2 == 0)
            {
                Literals(1);
                then = c / 2;
                thenFrom = Back(Read());
            }
            else if (unit == 2)
            {
                int b = Read();
                if (b == 0)
                {
                    Literals(n);
                }
                else
                {
                    Match(n, b, ReadWord());
                    added = true;
                }
            }
            else if (c > 96)
            {
                Literals(n - 48);
            }
            else if (n <= codes.Repeats)
            {
                Match(n, 255, 0);
            }
            else
            {
                int b = Read();
                if (b == 0)
                {
                    throw Bad("an added match with an offset byte of 0");
                }
                Match(n - codes.Repeats + 1, b, (sbyte)Read());
                added = true;
            }
            // the units of a literal run and of a literal match are in the span
            if (frames.TryPeek(out Frame open) && at + (literal ? left * unit : 0) > open.End)
            {
                throw Bad("a token that runs past the end of a span");
            }
        }
    }

    /// <summary>Reads the rest of a token whose control byte is 0: a call, a
    /// go to or the end token.</summary>
    private void Move()
    {
        int m = Read();
        bool inside = frames.TryPeek(out Frame open);
        if (m == 0)
        {
            long back = ((long)ReadWord() << 16) + ReadWord();
            if (back == 0)
            {
                throw Bad($"the end token at byte {written} of the output");
            }
            if (inside)
            {
                throw Bad("a go to in the span of a call");
            }
            if (moved)
            {
                throw Bad("a go to that leads to a go to");
            }
            moved = true;
            at = Target(back);
            turned = written;
            turn = at;
            return;
        }
        int w = ReadWord();
        if (inside && at > open.End)
        {
            throw Bad("a token that runs past the end of a span");
        }
        int from = Target(w);
        if (from + m > at - 4)
        {
            throw Bad($"a call of {m} bytes from {w} bytes back");
        }
        if (inside && at == open.End)
        {
            // the last token of a span: its frame goes on
            frames.Pop();
            frames.Push(new Frame(from + m, open.Back));
        }
        else
        {
            if (frames.Count == file.Depth)
            {
                throw Bad($"a call with {frames.Count} frames open, and D is {file.Depth}");
            }
            frames.Push(new Frame(from + m, at));
            Deepest = Math.Max(Deepest, frames.Count);
        }
        at = from;
    }

    private static InvalidDataException Bad(string message) => new(message);
}
