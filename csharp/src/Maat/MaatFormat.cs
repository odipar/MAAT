using System.Buffers.Binary;

namespace Maat;

/// <summary>
/// The header and the limits of the MAAT format, byte for byte as the Java
/// tree of this repository defines them: doc/SPEC.md defines the format,
/// and CSharpParityTest reads the two trees against each other.
/// </summary>
public static class MaatFormat
{
    /// <summary>'MA', the top half of every signature.</summary>
    public const uint Magic = 0x4D410000;

    /// <summary>The third byte of the signature of a file whose spans
    /// contain calls: a call that is the last token of a span goes on in the
    /// frame of the call around it, and D counts the frames.</summary>
    public const int Version = 3;

    /// <summary>A file whose spans contain calls, each call in a frame:
    /// read, not written.</summary>
    public const int NestVersion = 2;

    /// <summary>The version of a file whose spans do not contain a
    /// call.</summary>
    public const int FlatVersion = 1;

    /// <summary>Version 3 in the jump form of doc/SPEC.md 3.9, with a
    /// repeat and a literal match.</summary>
    public const int JumpVersion = 4;

    /// <summary>The bytes before the stream.</summary>
    public const int HeaderSize = 20;

    /// <summary>The rewind field of a stream without a rewind.</summary>
    public const int NoRewind = -1;

    /// <summary>The longest match or copy of one token, in units.</summary>
    public const int MatchMost = 127;

    /// <summary>The longest literal run at k = 1, and of a repeat.</summary>
    public const int RunMost = 64;

    /// <summary>The longest literal run at k = 2 or 4, in units.</summary>
    public const int WideRunMost = 255;

    /// <summary>The furthest offset of the one-byte form, in units.</summary>
    public const int NearMost = 255;

    /// <summary>The furthest offset a match reaches, in bytes.</summary>
    public const int FarMost = 32768;

    /// <summary>The furthest a copy or a span begins before its token ends.</summary>
    public const int BackMost = 32767;

    /// <summary>The most stream bytes one call replays.</summary>
    public const int SpanMost = 255;

    /// <summary>The largest D, the most frames open at once.</summary>
    public const int DepthMost = 255;

    /// <summary>The longest match, copy or repeat of the jump form of
    /// version 4, and the match of a literal match, in units.</summary>
    public const int JumpMost = 63;

    /// <summary>The longest literal run of one token of version 4 at k = 2
    /// or 4, in units.</summary>
    public const int JumpRunMost = 127;

    /// <summary>The repeats of one control byte of version 4 at k = 1: 2j -
    /// 1 for j units.</summary>
    public const int JumpRepeats = 48;

    /// <summary>The furthest offset of the one-byte form of version 4 at
    /// unit size unit: 254 bytes.</summary>
    public static int JumpNearMost(int unit) => 254 / unit;

    /// <summary>The codes of version 4 at unit size unit. A token of one
    /// byte at k = 2 or 4 leaves the next on an odd byte, so the odd control
    /// bytes are codes at k = 1 alone; and at k = 1 the add of an offset byte
    /// of 1 sets the carry where the low byte of the write position is $FF.
    /// At k = 1 the 64 odd control bytes are 48 repeats and 16 literal
    /// runs.</summary>
    public static JumpCodes JumpAt(int unit) => new(unit == 1 ? JumpRepeats : 0);

    private const int OffsetRewind = 8;

    /// <summary>The offset of D in the header.</summary>
    public const int OffsetDepth = 18;

    /// <summary>Magic, version and k in one long, for a file of D =
    /// depth.</summary>
    public static uint Signature(int unit, int depth = 1) => SignatureOf(unit, VersionOf(depth));

    /// <summary>Magic, version and k in one long.</summary>
    public static uint SignatureOf(int unit, int version) =>
            Magic | (uint)version << 8 | (uint)unit;

    /// <summary>The version a file of D = depth is written as.</summary>
    public static int VersionOf(int depth) => depth > 1 ? Version : FlatVersion;

    /// <summary>Whether unit is 1, 2 or 4.</summary>
    public static bool IsUnitSize(int unit) => unit is 1 or 2 or 4;

    /// <summary>The reason unit is an error, or null.</summary>
    public static string? CheckUnit(int unit) =>
            IsUnitSize(unit) ? null : $"unit size {unit} is not 1, 2 or 4";

    /// <summary>The longest literal run of one token at unit size unit.</summary>
    public static int RunMostAt(int unit) => unit == 1 ? RunMost : WideRunMost;

    /// <summary>The bytes of a literal run before its literals.</summary>
    public static int RunHead(int unit) => unit == 1 ? 1 : 2;

    /// <summary>The widest reach at unit size unit, in units.</summary>
    public static int ReachMost(int unit) => FarMost / unit;

    /// <summary>
    /// A file read back: the unit size, the output size in bytes, the
    /// rewind point in bytes or NoRewind, the reach in units, the period
    /// and the cap, D, the format version, and the stream.
    /// </summary>
    public sealed record File(int Unit, int Size, int Rewind, int Reach, int Period,
            int Cap, int Depth, int Version, byte[] Stream)
    {
        /// <summary>A file of D = 1.</summary>
        public File(int unit, int size, int rewind, int reach, int period, int cap,
                byte[] stream)
                : this(unit, size, rewind, reach, period, cap, 1, stream)
        {
        }

        /// <summary>A file of D = depth, of the version VersionOf(depth).</summary>
        public File(int unit, int size, int rewind, int reach, int period, int cap,
                int depth, byte[] stream)
                : this(unit, size, rewind, reach, period, cap, depth, VersionOf(depth), stream)
        {
        }
    }

    /// <summary>The header and the stream, as a file.</summary>
    public static byte[] Write(File f)
    {
        byte[] out_ = new byte[HeaderSize + f.Stream.Length];
        BinaryPrimitives.WriteUInt32BigEndian(out_.AsSpan(0), SignatureOf(f.Unit, f.Version));
        BinaryPrimitives.WriteInt32BigEndian(out_.AsSpan(4), f.Size);
        BinaryPrimitives.WriteInt32BigEndian(out_.AsSpan(OffsetRewind), f.Rewind);
        BinaryPrimitives.WriteUInt16BigEndian(out_.AsSpan(12), (ushort)f.Reach);
        BinaryPrimitives.WriteUInt16BigEndian(out_.AsSpan(14), (ushort)f.Period);
        BinaryPrimitives.WriteUInt16BigEndian(out_.AsSpan(16), (ushort)f.Cap);
        BinaryPrimitives.WriteUInt16BigEndian(out_.AsSpan(OffsetDepth),
                (ushort)(f.Version != FlatVersion ? f.Depth : 0));
        f.Stream.CopyTo(out_, HeaderSize);
        return out_;
    }

    /// <summary>A file, its header checked.</summary>
    /// <exception cref="InvalidDataException">with the reason where the
    /// bytes are not a MAAT file of version 1, 2, 3 or 4</exception>
    public static File Read(byte[] b)
    {
        if (b.Length < HeaderSize)
        {
            throw new InvalidDataException("too short to be a MAAT file");
        }
        uint signature = BinaryPrimitives.ReadUInt32BigEndian(b);
        if ((signature & 0xFFFF0000) != Magic)
        {
            throw new InvalidDataException("not a MAAT file");
        }
        int version = (int)(signature >> 8 & 0xFF);
        if (version != FlatVersion && version != NestVersion && version != Version
                && version != JumpVersion)
        {
            throw new InvalidDataException($"MAAT format version {version},"
                    + $" not {FlatVersion}, {NestVersion}, {Version} or {JumpVersion}");
        }
        int unit = (int)(signature & 0xFF);
        if (CheckUnit(unit) is string problem)
        {
            throw new InvalidDataException(problem);
        }
        int size = BinaryPrimitives.ReadInt32BigEndian(b.AsSpan(4));
        if (size <= 0 || size % unit != 0)
        {
            throw new InvalidDataException($"an output of {(uint)size} bytes is not a whole number"
                    + $" of {unit}-byte units from 1 unit up to 2147483647 bytes");
        }
        int rewind = BinaryPrimitives.ReadInt32BigEndian(b.AsSpan(OffsetRewind));
        if (rewind != NoRewind && (rewind < 0 || rewind >= size || rewind % unit != 0))
        {
            throw new InvalidDataException($"rewind point {rewind} is not a unit of the output");
        }
        int reach = BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(12));
        if (reach < 1 || reach > ReachMost(unit))
        {
            throw new InvalidDataException($"reach {reach} is not 1..{ReachMost(unit)} units");
        }
        int period = BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(14));
        int capped = BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(16));
        if ((period == 0) != (capped == 0))
        {
            throw new InvalidDataException($"a period of {period} with a cap of {capped}");
        }
        int depth = BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(OffsetDepth));
        if (version == FlatVersion && depth != 0)
        {
            throw new InvalidDataException("bytes 18 and 19 of a header of version 1 are not"
                    + " zero");
        }
        if (version != FlatVersion && (depth < 1 || depth > DepthMost))
        {
            throw new InvalidDataException($"a D of {depth} is not 1..{DepthMost}");
        }
        return new File(unit, size, rewind, reach, period, capped, Math.Max(depth, 1), version,
                b[HeaderSize..]);
    }

    /// <summary>The input as k-byte units, big-endian, padded with zeros to
    /// a whole number of units.</summary>
    public static uint[] Split(byte[] data, int unit)
    {
        int count = (data.Length + unit - 1) / unit;
        uint[] units = new uint[count];
        for (int i = 0; i < count; i++)
        {
            uint value = 0;
            for (int at = i * unit; at < i * unit + unit; at++)
            {
                value <<= 8;
                if (at < data.Length)
                {
                    value |= data[at];
                }
            }
            units[i] = value;
        }
        return units;
    }

    /// <summary>The padded length in bytes: the output of a decoder.</summary>
    public static int PaddedLength(int length, int unit) => (length + unit - 1) / unit * unit;
}

/// <summary>The codes of version 4 at a unit size beside those of every unit
/// size. Where Repeats is above 0, an odd control byte 2j - 1, j from 1 to
/// 64, is a repeat of j units for j up to Repeats and a literal run of j -
/// Repeats units above it, and a longer literal run is several. Where it is
/// 0, a control byte of 1 heads a literal run, and an offset byte of 1 is a
/// repeat.</summary>
public readonly record struct JumpCodes(int Repeats)
{
    /// <summary>The control byte of a literal run of n units, or of a
    /// repeat, as a token of one byte, and 0 where the token does not fit in
    /// one byte.</summary>
    public int Odd(int n, bool repeat)
    {
        if (Repeats == 0 || n < 1)
        {
            return 0;
        }
        if (repeat)
        {
            return n <= Repeats ? 2 * n - 1 : 0;
        }
        return n <= 64 - Repeats ? 2 * (Repeats + n) - 1 : 0;
    }

    /// <summary>The longest literal run of one token.</summary>
    public int RunMost => Repeats > 0 ? 64 - Repeats : MaatFormat.JumpRunMost;
}
