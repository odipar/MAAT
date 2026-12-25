using System.Buffers.Binary;

namespace Maat;

/// <summary>
/// A file of version 5 (doc/SPEC.md 9): a table of columns, each a stream,
/// for a reader that refills one column a row. Unit is k, 1 or 2, Size the
/// bytes of a column, Loop the byte of a column where the loop begins, or
/// -1, Ring and Refill are in bytes, Depth is D, and Starts is where the
/// stream of each column begins, from the first byte of the file, which is
/// Bytes.
/// </summary>
public sealed record RowFile(int Unit, int Size, int Loop, int Ring, int Refill, int Depth,
        int[] Starts, byte[] Bytes)
{
    /// <summary>The version of a file of columns.</summary>
    public const int Version = 5;

    /// <summary>The longest ring, in bytes, and a page.</summary>
    public const int RingMost = 256;

    /// <summary>The longest ring of two in a page, and half a page.</summary>
    public const int PairMost = 128;

    /// <summary>The most columns of a file.</summary>
    public const int ColumnsMost = 256;

    /// <summary>The largest D, the most frames open at once.</summary>
    public const int DepthMost = 255;

    /// <summary>The longest match, skip and match of a literal match, in
    /// units.</summary>
    public const int MatchMost = 63;

    /// <summary>The longest match and skip of the long form, in
    /// units.</summary>
    public const int LongMost = 16383;

    /// <summary>The bytes before the starts of the columns.</summary>
    internal const int Header = 20;

    /// <summary>The bytes of a go to and of the end token.</summary>
    internal const int GoTo = 6;

    /// <summary>Whether unit is a unit size of version 5, 1 or 2.</summary>
    public static bool IsUnitSize(int unit) => unit is 1 or 2;

    /// <summary>Whether refill is the bytes of a refill of version 5, 16 or
    /// 32.</summary>
    public static bool IsRefill(int refill) => refill is 16 or 32;

    /// <summary>The bytes of a state of 68k/MAAT_rows.S, enough at any even
    /// address (doc/decoders.md): for a number of columns, D, the rows of a
    /// refill and a ring in bytes, with one ring a page at a stride of
    /// RingMost and two at PairMost.</summary>
    public static int StateBytes(int columns, int depth, int period, int ring, int stride)
    {
        const int Fields = 16, Block = 30, Address = 4;
        int frames = 8 * depth;
        int turns = Address * (Math.Max(period - columns, 1) + 1);
        int longer = Math.Max(columns - period, 0); // the blocks with an address more
        int largest, beside;
        if (stride == RingMost)
        {
            largest = Block + frames + (longer > 0 ? Address : 0);
            beside = largest > RingMost - ring
                    ? columns * (Block + frames) + Address * longer : largest;
            return Fields + RingMost * (columns - 1) + ring
                    + Math.Max(RingMost - 2, turns + beside + largest - 2);
        }
        largest = beside = turns; // the parts that are not behind a ring
        foreach ((int parts, int size) in new[] { (columns - longer, Block), (longer, Block + Address) })
        {
            if (parts > 0 && ring + size > PairMost)
            {
                beside += parts * size;
                largest = Math.Max(largest, size);
            }
            if (parts > 0 && ring + size + frames > PairMost)
            {
                beside += parts * frames;
                largest = Math.Max(largest, frames);
            }
        }
        return Fields + PairMost * columns + Math.Max(RingMost - 2, beside + largest - 2);
    }

    /// <summary>The lengths in units that the odd control bytes of version 5
    /// select at a unit size: a literal run of 1 to Literals, a repeat of 1 to
    /// Repeats, or 0 without repeats, and an added match of AddLeast to
    /// AddMost.</summary>
    internal readonly record struct Codes(int Literals, int Repeats, int AddLeast, int AddMost)
    {
        internal static Codes At(int unit) => unit == 1 ? new Codes(16, 16, 2, 33)
                : new Codes(64, 0, 1, 64);
    }

    /// <summary>The number of columns.</summary>
    public int Columns => Starts.Length;

    /// <summary>A file of the header, the starts and the streams. The starts
    /// count from the first byte of the streams.</summary>
    internal static byte[] Write(int unit, int size, int loop, int ring, int refill, int depth,
            int[] starts, byte[] streams)
    {
        int head = Header + 4 * starts.Length;
        byte[] file = new byte[head + streams.Length];
        Span<byte> at = file;
        BinaryPrimitives.WriteUInt32BigEndian(at, MaatFormat.SignatureOf(unit, Version));
        BinaryPrimitives.WriteInt32BigEndian(at[4..], size);
        BinaryPrimitives.WriteInt32BigEndian(at[8..], loop);
        BinaryPrimitives.WriteUInt16BigEndian(at[12..], (ushort)ring);
        BinaryPrimitives.WriteUInt16BigEndian(at[14..], (ushort)refill);
        BinaryPrimitives.WriteUInt16BigEndian(at[16..], (ushort)starts.Length);
        BinaryPrimitives.WriteUInt16BigEndian(at[18..], (ushort)depth);
        for (int j = 0; j < starts.Length; j++)
        {
            BinaryPrimitives.WriteInt32BigEndian(at[(Header + 4 * j)..], head + starts[j]);
        }
        streams.CopyTo(at[head..]);
        return file;
    }

    /// <summary>Whether the bytes begin with the signature of version
    /// 5.</summary>
    public static bool IsRows(byte[] bytes) => bytes.Length >= 4
            && (BinaryPrimitives.ReadUInt32BigEndian(bytes) & 0xFFFFFF00)
                    == (MaatFormat.Magic | (uint)Version << 8);

    /// <summary>Reads a file of version 5 and checks its header. An
    /// InvalidDataException has the reason where the bytes are not a file of
    /// version 5.</summary>
    public static RowFile Read(byte[] bytes)
    {
        if (bytes.Length < Header)
        {
            throw new InvalidDataException("too short to be a MAAT file");
        }
        uint signature = BinaryPrimitives.ReadUInt32BigEndian(bytes);
        if ((signature & 0xFFFF0000) != MaatFormat.Magic)
        {
            throw new InvalidDataException("not a MAAT file");
        }
        uint version = signature >> 8 & 0xFF;
        if (version != Version)
        {
            throw new InvalidDataException($"MAAT format version {version}, not {Version}");
        }
        int unit = (int)(signature & 0xFF);
        if (!IsUnitSize(unit))
        {
            throw new InvalidDataException($"unit size {unit} is not 1 or 2");
        }
        int size = Long(bytes, 4);
        if (size <= 0 || size % unit != 0)
        {
            throw new InvalidDataException(
                    $"a column of {(uint)size} bytes is not a whole number of {unit}-byte units"
                    + " from 1 unit up to 2147483647 bytes");
        }
        int loop = Long(bytes, 8);
        if (loop != MaatFormat.NoRewind && (loop < 0 || loop >= size || loop % unit != 0))
        {
            throw new InvalidDataException($"loop point {loop} is not a unit of the output");
        }
        int ring = Word(bytes, 12), refill = Word(bytes, 14);
        if (CheckRing(ring, refill) is string problem)
        {
            throw new InvalidDataException(problem);
        }
        int columns = Word(bytes, 16), depth = Word(bytes, 18);
        if (columns is < 1 or > ColumnsMost)
        {
            throw new InvalidDataException($"{columns} columns are not 1..{ColumnsMost}");
        }
        if (depth > DepthMost)
        {
            throw new InvalidDataException($"a D of {depth} is not 0..{DepthMost}");
        }
        if (bytes.Length < Header + 4 * columns)
        {
            throw new InvalidDataException($"too short for the starts of {columns} columns");
        }
        int[] starts = new int[columns];
        for (int j = 0; j < columns; j++)
        {
            starts[j] = Long(bytes, Header + 4 * j);
            if (starts[j] < Header + 4 * columns || starts[j] >= bytes.Length
                    || starts[j] % unit != 0)
            {
                throw new InvalidDataException($"column {j} begins at byte {starts[j]}");
            }
        }
        return new RowFile(unit, size, loop, ring, refill, depth, starts, (byte[])bytes.Clone());
    }

    /// <summary>The reason a refill and a ring are an error, or
    /// null.</summary>
    internal static string? CheckRing(int ring, int refill)
    {
        if (!IsRefill(refill))
        {
            return $"a refill of {refill} bytes is not 16 or 32";
        }
        return ring < 2 * refill || ring > RingMost || ring % refill != 0
                ? $"a ring of {ring} bytes is not a multiple of {refill}, from {2 * refill} to {RingMost}"
                : null;
    }

    private static int Long(byte[] bytes, int at) =>
            BinaryPrimitives.ReadInt32BigEndian(bytes.AsSpan(at));

    private static int Word(byte[] bytes, int at) =>
            BinaryPrimitives.ReadUInt16BigEndian(bytes.AsSpan(at));
}
