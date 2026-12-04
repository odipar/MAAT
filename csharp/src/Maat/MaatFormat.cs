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

    /// <summary>The third byte of the signature.</summary>
    public const int Version = 1;

    /// <summary>The bytes before the stream.</summary>
    public const int HeaderSize = 20;

    /// <summary>The rewind field of a stream without a rewind.</summary>
    public const int NoRewind = -1;

    /// <summary>The longest match, copy or call of one token, in units.</summary>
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

    private const int OffsetRewind = 8;

    /// <summary>Magic, version and k in one long.</summary>
    public static uint Signature(int unit) => Magic | (uint)Version << 8 | (uint)unit;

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
    /// and the cap, and the stream.
    /// </summary>
    public sealed record File(int Unit, int Size, int Rewind, int Reach, int Period,
            int Cap, byte[] Stream);

    /// <summary>The header and the stream, as a file.</summary>
    public static byte[] Write(File f)
    {
        byte[] out_ = new byte[HeaderSize + f.Stream.Length];
        BinaryPrimitives.WriteUInt32BigEndian(out_.AsSpan(0), Signature(f.Unit));
        BinaryPrimitives.WriteInt32BigEndian(out_.AsSpan(4), f.Size);
        BinaryPrimitives.WriteInt32BigEndian(out_.AsSpan(OffsetRewind), f.Rewind);
        BinaryPrimitives.WriteUInt16BigEndian(out_.AsSpan(12), (ushort)f.Reach);
        BinaryPrimitives.WriteUInt16BigEndian(out_.AsSpan(14), (ushort)f.Period);
        BinaryPrimitives.WriteUInt16BigEndian(out_.AsSpan(16), (ushort)f.Cap);
        f.Stream.CopyTo(out_, HeaderSize);
        return out_;
    }

    /// <summary>A file, its header checked.</summary>
    /// <exception cref="InvalidDataException">with the reason where the
    /// bytes are not a MAAT file of this version</exception>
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
        if (version != Version)
        {
            throw new InvalidDataException($"MAAT format version {version}, not {Version}");
        }
        int unit = (int)(signature & 0xFF);
        if (CheckUnit(unit) is string problem)
        {
            throw new InvalidDataException(problem);
        }
        int size = BinaryPrimitives.ReadInt32BigEndian(b.AsSpan(4));
        if (size <= 0 || size % unit != 0)
        {
            throw new InvalidDataException($"output size {size} is not a whole number"
                    + $" of {unit}-byte units");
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
        if (BinaryPrimitives.ReadUInt16BigEndian(b.AsSpan(18)) != 0)
        {
            throw new InvalidDataException("bytes 18 and 19 of the header are not zero");
        }
        return new File(unit, size, rewind, reach, period, capped, b[HeaderSize..]);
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
