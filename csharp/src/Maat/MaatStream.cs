namespace Maat;

/// <summary>The kind of a token.</summary>
public enum TokenKind
{
    /// <summary>A literal run.</summary>
    Literals,
    /// <summary>A repeat of the unit before, at k = 1.</summary>
    Repeat,
    /// <summary>A match in the ring.</summary>
    Match,
    /// <summary>A copy of the stream, read as data.</summary>
    Copy,
    /// <summary>A call: a replay of a span of earlier tokens.</summary>
    Call,
    /// <summary>The loop token.</summary>
    Loop,
    /// <summary>The end code.</summary>
    End,
}

/// <summary>
/// One token of a parse, before it is bytes. Lengths and offsets count
/// units; a place in the stream counts bytes. Value is the first unit of a
/// literal run, the offset of a match or a loop, the first byte of a copy
/// or of a span.
/// </summary>
public readonly record struct Token(TokenKind Kind, int Length = 0, int Value = 0, int Span = 0);

/// <summary>A stream of tokens as bytes, written a token at a time.</summary>
public sealed class MaatStream
{
    private readonly uint[] input;
    private readonly int unit;
    private readonly List<byte> bytes = [];

    /// <summary>A stream of the units input at unit size unit.</summary>
    public MaatStream(uint[] input, int unit)
    {
        this.input = input;
        this.unit = unit;
    }

    /// <summary>The bytes of a token of this kind and offset before its
    /// literals.</summary>
    public static int Cost(TokenKind kind, int length, int offset, int unit) => kind switch
    {
        TokenKind.Literals => MaatFormat.RunHead(unit) + length * unit,
        TokenKind.Repeat => 1,
        TokenKind.Match => offset <= MaatFormat.NearMost ? 2 : 4,
        _ => 4,
    };

    /// <summary>The bytes written so far.</summary>
    public int Size => bytes.Count;

    /// <summary>The byte at at.</summary>
    public int At(int at) => bytes[at];

    /// <summary>The bytes written so far.</summary>
    public byte[] Bytes() => [.. bytes];

    private void Put(int v) => bytes.Add((byte)v);

    private void PutWord(int v)
    {
        Put(v >> 8);
        Put(v);
    }

    /// <summary>Writes one token more and returns where it begins.</summary>
    public int Write(Token t)
    {
        int start = bytes.Count;
        int length = t.Length;
        switch (t.Kind)
        {
            case TokenKind.Literals:
                if (length < 1 || length > MaatFormat.RunMostAt(unit))
                {
                    throw new InvalidOperationException($"a literal run of {length}");
                }
                if (unit == 1)
                {
                    Put(0x80 | (length - 1));
                }
                else
                {
                    Put(0x80);
                    Put(length);
                }
                for (int i = t.Value; i < t.Value + length; i++)
                {
                    uint v = input[i];
                    for (int shift = (unit - 1) * 8; shift >= 0; shift -= 8)
                    {
                        Put((int)(v >> shift));
                    }
                }
                break;
            case TokenKind.Repeat:
                if (unit != 1 || length < 1 || length > MaatFormat.RunMost)
                {
                    throw new InvalidOperationException($"a repeat of {length}");
                }
                Put(0xC0 | (length - 1));
                break;
            case TokenKind.Match:
            {
                CheckLength(length);
                int offset = t.Value;
                if (offset < 1 || offset * unit > MaatFormat.FarMost)
                {
                    throw new InvalidOperationException($"a match {offset} units back");
                }
                Put(length);
                if (offset <= MaatFormat.NearMost)
                {
                    Put(256 - offset);
                }
                else
                {
                    Put(0);
                    PutWord(65536 - offset * unit);
                }
                break;
            }
            case TokenKind.Copy:
            {
                CheckLength(length);
                int back = start + 4 - t.Value;
                if (back > MaatFormat.BackMost || t.Value < 0 || t.Value + length * unit > start)
                {
                    throw new InvalidOperationException($"a copy {back} bytes back");
                }
                Put(length);
                Put(0);
                PutWord(back);
                break;
            }
            case TokenKind.Call:
            {
                int back = start + 4 - t.Value;
                if (back < 1 || back > MaatFormat.BackMost || t.Span < 1
                        || t.Span > MaatFormat.SpanMost)
                {
                    throw new InvalidOperationException($"a call {back} bytes back");
                }
                Put(0);
                Put(t.Span);
                PutWord(back);
                break;
            }
            case TokenKind.Loop:
            {
                int offset = t.Value * unit;
                if (offset < 1 || offset > MaatFormat.FarMost)
                {
                    throw new InvalidOperationException($"a loop {offset} bytes back");
                }
                Put(0);
                Put(0);
                PutWord(65536 - offset);
                break;
            }
            case TokenKind.End:
                Put(0);
                Put(0);
                Put(0);
                Put(0);
                break;
        }
        return start;
    }

    private static void CheckLength(int length)
    {
        if (length < 1 || length > MaatFormat.MatchMost)
        {
            throw new InvalidOperationException($"a match or a copy of {length}");
        }
    }
}
