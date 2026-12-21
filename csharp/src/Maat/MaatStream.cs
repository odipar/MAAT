namespace Maat;

/// <summary>The kind of a token.</summary>
public enum TokenKind
{
    /// <summary>A literal run.</summary>
    Literals,
    /// <summary>A repeat of the unit before, at k = 1, and at version 4 at
    /// every k.</summary>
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
    /// <summary>At version 4, one literal unit, then a match.</summary>
    LiteralMatch,
}

/// <summary>
/// One token of a parse, before it is bytes. Lengths and offsets count
/// units; a place in the stream counts bytes. Value is the first unit of a
/// literal run, the offset of a match, a literal match or a loop, the first
/// byte of a copy or of a span. Span is the bytes of a span, and the literal
/// unit of a literal match, whose Length counts that unit.
/// </summary>
public readonly record struct Token(TokenKind Kind, int Length = 0, int Value = 0, int Span = 0);

/// <summary>A stream of tokens as bytes, written a token at a time.</summary>
public sealed class MaatStream
{
    private readonly uint[] input;
    private readonly int unit;
    private readonly int near;          // the furthest offset of the one-byte form
    private readonly bool jump;         // version 4: the jump form of doc/SPEC.md 3.9
    private readonly JumpCodes codes;
    private readonly List<byte> bytes = [];

    /// <summary>A stream of the units input at unit size unit.</summary>
    public MaatStream(uint[] input, int unit) : this(input, unit, MaatFormat.NearMost, false)
    {
    }

    /// <summary>A stream of the units input at unit size unit, whose
    /// one-byte form reaches near units, and where jump is set, in the jump
    /// form of version 4.</summary>
    internal MaatStream(uint[] input, int unit, int near, bool jump)
    {
        this.input = input;
        this.unit = unit;
        this.near = near;
        this.jump = jump;
        codes = jump ? MaatFormat.JumpAt(unit) : new JumpCodes(0);
    }

    /// <summary>The bytes of a token of this kind and offset before its
    /// literals, where the one-byte form reaches near units.</summary>
    public static int Cost(TokenKind kind, int length, int offset, int unit,
            int near = MaatFormat.NearMost) => kind switch
    {
        TokenKind.Literals => MaatFormat.RunHead(unit) + length * unit,
        TokenKind.Repeat => unit == 1 ? 1 : 2,
        TokenKind.Match => offset <= near ? 2 : 4,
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
            {
                int most = jump ? codes.RunMost : MaatFormat.RunMostAt(unit);
                if (length < 1 || length > most)
                {
                    throw new InvalidOperationException($"a literal run of {length}");
                }
                if (jump)
                {
                    int code = codes.Odd(length, false);
                    if (code > 0)
                    {
                        Put(code);
                    }
                    else
                    {
                        Put(1);
                        Put(256 - 2 * length);
                    }
                }
                else if (unit == 1)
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
                    PutUnit(i);
                }
                break;
            }
            case TokenKind.Repeat:
                if (jump && codes.Repeats > 0)
                {
                    int code = codes.Odd(length, true);
                    if (code == 0)
                    {
                        throw new InvalidOperationException(
                                $"a repeat of {length} in the jump form");
                    }
                    Put(code);
                }
                else if (jump)
                {
                    Put(Control(length));
                    Put(1);
                }
                else if (unit != 1 || length < 1 || length > MaatFormat.RunMost)
                {
                    throw new InvalidOperationException($"a repeat of {length}");
                }
                else
                {
                    Put(0xC0 | (length - 1));
                }
                break;
            case TokenKind.LiteralMatch:
                if (!jump || length < 2 || length > MaatFormat.JumpMost + 1 || t.Value < 1
                        || t.Value > near || t.Value * unit > 254)
                {
                    throw new InvalidOperationException(
                            $"a literal match of {length} units {t.Value} back");
                }
                Put(2 * (length - 1));
                Put(OffsetByte(t.Value));
                PutUnit(t.Span);
                break;
            case TokenKind.Match:
            {
                int offset = t.Value;
                if (offset < 1 || offset * unit > MaatFormat.FarMost)
                {
                    throw new InvalidOperationException($"a match {offset} units back");
                }
                Put(Control(length));
                if (offset <= near)
                {
                    Put(OffsetByte(offset));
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
                int back = start + 4 - t.Value;
                if (back > MaatFormat.BackMost || t.Value < 0 || t.Value + length * unit > start)
                {
                    throw new InvalidOperationException($"a copy {back} bytes back");
                }
                Put(Control(length));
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

    /// <summary>The control byte of a match, copy or repeat of n units: n,
    /// or in the jump form 256 - 2n, minus its moves.</summary>
    private int Control(int n)
    {
        CheckLength(n);
        if (!jump)
        {
            return n;
        }
        if (n > MaatFormat.JumpMost)
        {
            throw new InvalidOperationException(
                    $"a match, copy or repeat of {n} in the jump form");
        }
        return 256 - 2 * n;
    }

    /// <summary>The one-byte form of an offset of o units: 256 - o, or in
    /// the jump form minus its bytes.</summary>
    private int OffsetByte(int o) => jump ? 256 - unit * o : 256 - o;

    /// <summary>Writes the unit at index at of the input.</summary>
    private void PutUnit(int at)
    {
        uint v = input[at];
        for (int shift = (unit - 1) * 8; shift >= 0; shift -= 8)
        {
            Put((int)(v >> shift));
        }
    }
}
