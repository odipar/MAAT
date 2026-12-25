namespace Maat;

/// <summary>
/// The reference decoder, a refill at a time, in the steps the 68000
/// decoders make. A refill reads a token only where its budget is left and
/// the token in hand has ended. A call opens with its span and the
/// position behind it, and closes where the stream reaches the end of its
/// span; at most D calls are open at once. At version 4 the tokens are
/// in the jump form of doc/SPEC.md 3.9. Every rule of doc/SPEC.md a stream
/// can break is checked, and a broken rule is an InvalidDataException.
/// </summary>
public sealed class MaatDecoder
{
    /// <summary>The registers of the decoder but the write pointer, and the
    /// frames, outermost first: a rewind saves these. At version 4 Pending is
    /// the units of the match of a literal match, and PendingAt its offset in
    /// bytes.</summary>
    public record struct Saved(int At, int Left, int Pending, int PendingAt, bool FromRing,
            int Source, int Offset, int[] SpanEnds, int[] Backs, bool Ended);

    /// <summary>The registers of the decoder but the write pointer and the
    /// frames.</summary>
    private struct Registers
    {
        internal int At;        // the stream position
        internal int Left;      // units left of the token in hand
        internal int Pending;   // version 4: the units of the match of a literal match
        internal int PendingAt; // and its offset in bytes
        internal bool FromRing; // the source is the ring, at Offset
        internal int Source;    // or the stream, from this byte on
        internal int Offset;    // bytes back from the write pointer
        internal bool Ended;
    }

    private readonly byte[] stream;
    private readonly int unit;
    private readonly byte[] ring;
    private readonly int[] spanEnds;    // where the span of each frame ends
    private readonly int[] backs;       // where the stream goes on behind each
    private int open;                   // the frames, the innermost last
    private readonly bool fold;         // version 3: a span's last call shares a frame
    private readonly bool jump;         // version 4: the jump form
    private readonly int repeats;       // version 4: the repeats of one control byte
    private int write;
    private long written;
    private bool loop;                  // whether a loop token was read
    private Registers s;

    /// <summary>A decoder of stream at unit size unit through a ring of
    /// ringSize bytes, with at most depth frames open, of the version
    /// VersionOf(depth).</summary>
    public MaatDecoder(byte[] stream, int unit, int ringSize, int depth = 1)
            : this(stream, unit, ringSize, depth, MaatFormat.VersionOf(depth))
    {
    }

    /// <summary>A decoder of a stream of format version version at unit
    /// size unit through a ring of ringSize bytes, with at most depth calls
    /// open. At version 3 a call that is the last token of a span goes on in
    /// the frame of the call around it. Version 4 is version 3 in the jump
    /// form of doc/SPEC.md 3.9.</summary>
    public MaatDecoder(byte[] stream, int unit, int ringSize, int depth, int version)
    {
        if (version < MaatFormat.FlatVersion || version > MaatFormat.JumpVersion)
        {
            throw new ArgumentException($"a version of {version}");
        }
        fold = version >= MaatFormat.Version;
        jump = version == MaatFormat.JumpVersion;
        repeats = jump ? MaatFormat.JumpAt(unit).Repeats : 0;
        if (ringSize < unit || ringSize % unit != 0)
        {
            throw new ArgumentException($"a ring of {ringSize} bytes at k = {unit}");
        }
        if (depth < 1 || depth > MaatFormat.DepthMost)
        {
            throw new ArgumentException($"a D of {depth}");
        }
        this.stream = stream;
        this.unit = unit;
        ring = new byte[ringSize];
        spanEnds = new int[depth];
        backs = new int[depth];
    }

    /// <summary>The tokens the last refill read, calls among them.</summary>
    public int Reads { get; private set; }

    /// <summary>The most frames open at once since the first refill.</summary>
    public int Deepest { get; private set; }

    /// <summary>Whether the decoder has read the end code.</summary>
    public bool Ended => s.Ended;

    /// <summary>The registers a rewind saves.</summary>
    public Saved Save() => new(s.At, s.Left, s.Pending, s.PendingAt, s.FromRing, s.Source,
            s.Offset, spanEnds[..open], backs[..open], s.Ended);

    /// <summary>Restores the registers a rewind saves; the write pointer is
    /// left as it is.</summary>
    public void Restore(Saved saved)
    {
        s = new Registers
        {
            At = saved.At,
            Left = saved.Left,
            Pending = saved.Pending,
            PendingAt = saved.PendingAt,
            FromRing = saved.FromRing,
            Source = saved.Source,
            Offset = saved.Offset,
            Ended = saved.Ended,
        };
        open = saved.SpanEnds.Length;
        saved.SpanEnds.CopyTo(spanEnds, 0);
        saved.Backs.CopyTo(backs, 0);
    }

    private static InvalidDataException Bad(string reason) => new(reason);

    /// <summary>Up to budget units more of the output: fewer only where the
    /// stream ends.</summary>
    public byte[] Refill(int budget)
    {
        List<byte> out_ = new(budget * unit);
        Reads = 0;
        while (budget > 0)
        {
            if (s.Left == 0 && !Token())
            {
                break;
            }
            int count = Math.Min(s.Left, budget);
            for (int i = 0; i < count * unit; i++)
            {
                byte b;
                if (s.FromRing)
                {
                    int at = (write - s.Offset) % ring.Length;
                    if (at < 0)
                    {
                        at += ring.Length;
                    }
                    b = ring[at];
                }
                else
                {
                    b = stream[s.Source++];
                }
                ring[write++] = b;
                if (write == ring.Length)
                {
                    write = 0;
                }
                out_.Add(b);
            }
            written += count * unit;
            s.Left -= count;
            budget -= count;
        }
        return [.. out_];
    }

    private bool Token()
    {
        if (s.Pending > 0)
        {
            s.Left = s.Pending;
            s.Pending = 0;
            RingAt(s.PendingAt);
            return true;
        }
        while (true)
        {
            while (open > 0 && s.At == spanEnds[open - 1])
            {
                open--;
                s.At = backs[open];
            }
            if (unit > 1 && s.At % 2 != 0)
            {
                throw Bad($"a token at the odd byte {s.At}");
            }
            Need(s.At, 1);
            int start = s.At;
            int control = U8(s.At);
            s.At++;
            if (control == 0)
            {
                Need(s.At, 3);
                int span = U8(s.At);
                int word = U16(s.At + 1);
                s.At += 3;
                if (span == 0)
                {
                    if (open > 0)
                    {
                        throw Bad($"a loop or the end code inside the span of a call, at {start}");
                    }
                    s.At = start;
                    if (word == 0)
                    {
                        s.Ended = true;
                        return false;
                    }
                    if (word < 0x8000)
                    {
                        throw Bad($"a reserved token at {start}");
                    }
                    Reads++;
                    loop = true;
                    RingAt(65536 - word);
                    s.Left = 65535;
                    return true;
                }
                if (word < 1 || word > MaatFormat.BackMost || s.At - word < 0)
                {
                    throw Bad($"a call before the stream, at {start}");
                }
                if (s.At - word + span > start)
                {
                    throw Bad($"the span of the call at {start} runs past it");
                }
                // A call that is the last token of a span: the call around it
                // goes on behind the span this one calls, in the same frame.
                if (fold && open > 0 && s.At == spanEnds[open - 1])
                {
                    if (backs[open - 1] - (s.At - word + span) > MaatFormat.BackMost)
                    {
                        throw Bad($"the stream goes on more than {MaatFormat.BackMost} bytes"
                                + $" past the span of the call at {start}");
                    }
                    Reads++;
                    s.At -= word;
                    spanEnds[open - 1] = s.At + span;
                    continue;
                }
                if (open == spanEnds.Length)
                {
                    throw Bad(open == 1 ? $"a call inside the span of a call, at {start}"
                            : $"a call while {open} calls are open, at {start}");
                }
                Reads++;
                backs[open] = s.At;
                s.At -= word;
                spanEnds[open++] = s.At + span;
                Deepest = Math.Max(Deepest, open);
                continue;
            }
            if (jump)
            {
                JumpForm(start, control);
            }
            else if (control < 0x80)
            {
                s.Left = control;
                Need(s.At, 1);
                int b = U8(s.At);
                s.At++;
                if (b != 0)
                {
                    RingAt((256 - b) * unit);
                }
                else
                {
                    LongForm(start);
                }
            }
            else if (unit > 1)
            {
                if (control != 0x80)
                {
                    throw Bad($"the control byte {control} at k = {unit}, at {start}");
                }
                Need(s.At, 1);
                s.Left = U8(s.At);
                s.At++;
                if (s.Left == 0)
                {
                    throw Bad($"a literal run of no units, at {start}");
                }
                s.FromRing = false;
                s.Source = s.At;
                s.At += s.Left * unit;
                Need(s.Source, s.Left * unit);
            }
            else if (control < 0xC0)
            {
                s.Left = control - 0x7F;
                s.FromRing = false;
                s.Source = s.At;
                s.At += s.Left;
                Need(s.Source, s.Left);
            }
            else
            {
                s.Left = control - 0xBF;
                RingAt(1);
            }
            if (open > 0 && s.At > spanEnds[open - 1])
            {
                throw Bad($"the token at {start} runs past the end of its span");
            }
            Reads++;
            return true;
        }
    }

    /// <summary>Reads the word of a match or a copy in the long
    /// form.</summary>
    private void LongForm(int start)
    {
        Need(s.At, 2);
        int word = U16(s.At);
        s.At += 2;
        if (word == 0)
        {
            throw Bad($"a reserved token at {start}");
        }
        if (word >= 0x8000)
        {
            RingAt(65536 - word);
            return;
        }
        s.FromRing = false;
        s.Source = s.At - word;
        if (s.Source < 0 || (unit > 1 && s.Source % 2 != 0))
        {
            throw Bad($"a copy from the byte {s.Source}, at {start}");
        }
        Need(s.Source, s.Left * unit);
    }

    /// <summary>Reads a token of version 4 whose control byte is not 0: a
    /// literal run, $01 and minus its moves, or 2j - 1 for a literal run or
    /// a repeat where the unit size has codes of one byte; a literal match,
    /// twice the units of its match, then minus the bytes of the offset,
    /// then the unit; and a match, copy or repeat, minus its moves, then
    /// minus the bytes of the offset, 0 and the word of the long form, or 1
    /// for a repeat. A move is two bytes of code, one a unit.</summary>
    private void JumpForm(int start, int control)
    {
        if (repeats > 0 && control < 0x80 && control % 2 != 0)
        {
            int j = (control + 1) / 2;
            if (j <= repeats)
            {
                s.Left = j;
                RingAt(unit);
            }
            else
            {
                Literals(j - repeats);
            }
            return;
        }
        if (control > 1 && control < 0x80 && control % 2 != 0)
        {
            throw Bad($"the control byte {control}, at {start}");
        }
        Need(s.At, 1);
        int b = U8(s.At);
        s.At++;
        if (control == 1)
        {
            if (b == 0 || b % 2 != 0)
            {
                throw Bad($"a literal run of {256 - b} moves, at {start}");
            }
            Literals((256 - b) / 2);
        }
        else if (control < 0x80)
        {
            if (b < 2 || (256 - b) % unit != 0)
            {
                throw Bad($"the control byte {control} and offset byte {b}, at {start}");
            }
            Need(s.At, unit);
            s.FromRing = false;
            s.Source = s.At;
            s.At += unit;
            s.Left = 1;
            s.Pending = control / 2;
            s.PendingAt = 256 - b;
        }
        else
        {
            if (control % 2 != 0 || control == 0x80)
            {
                throw Bad($"the control byte {control}, at {start}");
            }
            s.Left = (256 - control) / 2;
            if (b == 0)
            {
                LongForm(start);
            }
            else if (b == 1 && repeats == 0)
            {
                RingAt(unit);
            }
            else if (b == 1 || (256 - b) % unit != 0)
            {
                throw Bad($"an offset byte of {b}, at {start}");
            }
            else
            {
                RingAt(256 - b);
            }
        }
    }

    /// <summary>Reads a literal run of n units.</summary>
    private void Literals(int n)
    {
        s.Left = n;
        s.FromRing = false;
        s.Source = s.At;
        s.At += n * unit;
        Need(s.Source, n * unit);
    }

    private void RingAt(int bytes)
    {
        if (bytes % unit != 0)
        {
            throw Bad($"an offset of {bytes} bytes at k = {unit}");
        }
        if (bytes > ring.Length)
        {
            throw Bad($"an offset of {bytes} bytes, beyond the ring of {ring.Length}");
        }
        if (bytes > written)
        {
            throw Bad($"an offset of {bytes} bytes, before the first byte of the output");
        }
        s.FromRing = true;
        s.Offset = bytes;
    }

    private void Need(int from, int count)
    {
        if (from < 0 || from + count > stream.Length)
        {
            throw Bad($"the stream ends before byte {from + count}");
        }
    }

    private int U8(int i) => stream[i];

    private int U16(int i) => U8(i) << 8 | U8(i + 1);

    /// <summary>The output of a file: the pass of O bytes, then passes - 1
    /// repeats of its loop section, through a ring of M·k bytes.</summary>
    /// <exception cref="InvalidDataException">with the rule the stream
    /// breaks</exception>
    public static byte[] Decode(MaatFormat.File f, int passes)
    {
        int unit = f.Unit;
        MaatDecoder d = new(f.Stream, unit, f.Reach * unit, f.Depth, f.Version);
        int size = f.Size / unit;
        int rewind = f.Rewind >= 0 ? f.Rewind / unit : -1;
        List<byte> out_ = [];
        Saved? saved = null;
        if (rewind >= 0)
        {
            out_.AddRange(d.Whole(rewind));
            saved = d.Save();
            if (f.Version != MaatFormat.FlatVersion && d.open > 0)
            {
                throw Bad($"a call open at the rewind point, in a file of version {f.Version}");
            }
            out_.AddRange(d.Whole(size - rewind));
        }
        else
        {
            out_.AddRange(d.Whole(size));
        }
        if (d.loop)
        {
            throw Bad($"a loop token before the output has {f.Size} bytes");
        }
        if (d.s.Left > 0 || d.s.Pending > 0)
        {
            throw Bad($"a token that writes past the {f.Size} bytes of the output");
        }
        // the units of the loop: 0 where the stream ends
        int tail = 0;
        if (d.Token())
        {
            if (!d.loop)
            {
                throw Bad($"the output ends at {f.Size} bytes, and the stream goes on");
            }
            tail = d.s.Offset / unit;
        }
        if (tail > 0 && rewind >= 0)
        {
            throw Bad("a loop token in a stream with a rewind point");
        }
        if (passes > 1 && tail == 0 && rewind < 0)
        {
            throw Bad($"the stream does not loop, and {passes} passes repeat a loop");
        }
        Fits(passes, f.Size, (rewind < 0 ? tail : size - rewind) * (long)unit);
        for (int pass = 1; pass < passes; pass++)
        {
            if (saved is Saved at)
            {
                d.Restore(at);
                out_.AddRange(d.Whole(size - rewind));
            }
            else if (tail > 0)
            {
                out_.AddRange(d.Whole(tail));
            }
        }
        return [.. out_];
    }

    /// <summary>The most bytes that a decoder returns for a file.</summary>
    private const int OutputMost = int.MaxValue;

    /// <summary>Checks that passes of a file are not more than OutputMost
    /// bytes, where the first pass is first bytes, and each other one loop
    /// bytes.</summary>
    internal static void Fits(int passes, long first, long loop)
    {
        if (first > OutputMost || (passes > 1 && passes - 1 > (OutputMost - first) / loop))
        {
            throw Bad($"{passes} passes of the file are more than {OutputMost} bytes");
        }
    }

    private byte[] Whole(int units)
    {
        List<byte> out_ = [];
        while (units > 0)
        {
            int count = Math.Min(units, 65535);
            byte[] part = Refill(count);
            out_.AddRange(part);
            if (part.Length != count * unit)
            {
                throw Bad($"the end code after {written / unit} units, before the output ends");
            }
            units -= count;
        }
        return [.. out_];
    }

    /// <summary>
    /// The most frames open at once in a stream at unit, read from its first
    /// token to its end code or loop token, where a call that is the last
    /// token of a span goes on in the frame of the call around it.
    /// </summary>
    public static int Frames(byte[] stream, int unit) => Folds(stream, unit, false).Frames;

    /// <summary>Frames, and the furthest the stream goes on past the span of
    /// a call that is the last token of a span.</summary>
    internal static (int Frames, int Furthest) Folds(byte[] stream, int unit, bool jump)
    {
        int repeats = jump ? MaatFormat.JumpAt(unit).Repeats : 0;
        var backs = new List<int>();
        var ends = new List<int>();
        int deepest = 0, at = 0, furthest = 0;
        while (true)
        {
            while (ends.Count > 0 && at == ends[^1])
            {
                at = backs[^1];
                backs.RemoveAt(backs.Count - 1);
                ends.RemoveAt(ends.Count - 1);
            }
            int control = stream[at++];
            if (control == 0)
            {
                int span = stream[at];
                int word = stream[at + 1] << 8 | stream[at + 2];
                at += 3;
                if (span == 0)
                {
                    return (deepest, furthest);
                }
                if (ends.Count > 0 && at == ends[^1])
                {
                    furthest = Math.Max(furthest, backs[^1] - (at - word + span));
                    ends[^1] = at - word + span;
                }
                else
                {
                    backs.Add(at);
                    ends.Add(at - word + span);
                    deepest = Math.Max(deepest, ends.Count);
                }
                at -= word;
            }
            else if (jump && control < 0x80 && control % 2 != 0 && repeats > 0)
            {
                int j = (control + 1) / 2;
                if (j > repeats)
                {
                    at += (j - repeats) * unit;
                }
            }
            else if (jump && control == 1)
            {
                at += 1 + (256 - stream[at]) / 2 * unit;
            }
            else if (jump && control < 0x80)
            {
                at += 1 + unit;
            }
            else if (jump || control < 0x80)
            {
                at += stream[at] == 0 ? 3 : 1;
            }
            else if (unit > 1)
            {
                at += 1 + stream[at] * unit;
            }
            else if (control < 0xC0)
            {
                at += control - 0x7F;
            }
        }
    }
}
