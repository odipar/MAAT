// Command maat packs a file into a MAAT file: standard input in, standard
// output out, the report on standard error. doc/tools.md.

using System.Globalization;
using Maat;

const string usage = """
Usage: maat [-kK] [-mN] [-pP -tC | -fF | -cC [-fF] [-pairs]] [-rR] [-dD] [-plain]
            [-silent] < input > output.maat
  -kK     Unit size: 1, 2 or 4 bytes (default 2). Lengths and
          offsets count units, so the output is padded to a
          whole number of them
  -mN     Reach: a match goes back at most N units, and a ring
          of N*K bytes decodes the stream (default 256/K, a
          ring of 256 bytes)
  -pP     Period: a caller refills P units at a time
  -tC     Cap: at most C tokens begin in one period (with -p)
  -fF     Fast: version 4 for 68k/MAAT_fast.S, refilled F
          units a call, 1 to 32 at K = 1 and to 16 at K = 2
          or 4; the ring of -m is at most 256 bytes
  -cC     Columns: version 5 for 68k/MAAT_rows.S. The input is
          C columns of one length, one after another. K is 1 or
          2 (default 1), a refill of F units is 16 or 32 bytes
          (default 16 bytes), and without -m the ring is the
          best one from 64 to 256 bytes
  -rR     Loop: after the last unit, the output continues
          from unit R, forever
  -dD     Depth: at most D calls open at once; a span may
          contain calls where D is above 1 (default 6)
  -plain  Leave out copies and calls
  -pairs  Two rings a page (with -c): a ring of up to 128 bytes
          is for the reader of MAAT_STRIDE = 128, and without
          -m the best ring is that of the file with its state
  -silent Leave the report off standard error
""";

// The unit size without -k, and the ring without -m, in bytes: a reach of
// Ring/K units.
const int UnitSize = 2, Ring = 256;

int unit = 0, reach = -1, period = 0, capped = 0, loop = -1, depth = MaatPacker.Depth;
int refill = 0, columns = 0;
bool plain = false, pairs = false, silent = false;
int i = 0;
for (; i < args.Length && args[i].StartsWith('-'); i++)
{
    string arg = args[i];
    if (arg == "-silent")
    {
        silent = true;
    }
    else if (arg == "-plain")
    {
        plain = true;
    }
    else if (arg == "-pairs")
    {
        pairs = true;
    }
    else if (arg.StartsWith("-k", StringComparison.Ordinal))
    {
        unit = Number(arg[2..], 1);
    }
    else if (arg.StartsWith("-m", StringComparison.Ordinal))
    {
        reach = Number(arg[2..], 1);
    }
    else if (arg.StartsWith("-p", StringComparison.Ordinal))
    {
        period = Number(arg[2..], 1);
    }
    else if (arg.StartsWith("-t", StringComparison.Ordinal))
    {
        capped = Number(arg[2..], 1);
    }
    else if (arg.StartsWith("-r", StringComparison.Ordinal))
    {
        loop = Number(arg[2..], 0);
    }
    else if (arg.StartsWith("-d", StringComparison.Ordinal))
    {
        depth = Number(arg[2..], 1);
    }
    else if (arg.StartsWith("-f", StringComparison.Ordinal))
    {
        refill = Number(arg[2..], 1);
    }
    else if (arg.StartsWith("-c", StringComparison.Ordinal))
    {
        columns = Number(arg[2..], 1);
    }
    else
    {
        return Fail("Invalid parameter " + arg);
    }
}
if (i != args.Length)
{
    Console.Error.WriteLine(usage);
    return 1;
}
if ((period == 0) != (capped == 0))
{
    return Fail("-p and -t go together");
}
if ((refill > 0 || columns > 0) && period > 0)
{
    return Fail("-f and -c go without -p and -t");
}
if (pairs && columns == 0)
{
    return Fail("-pairs goes with -c");
}
if (columns > 0)
{
    return Rows();
}
if (unit == 0)
{
    unit = UnitSize;
}
if (MaatFormat.CheckUnit(unit) is string problem)
{
    return Fail(problem);
}
if (reach < 0)
{
    reach = Ring / unit;
}
if (!silent)
{
    int version = refill > 0 ? MaatFormat.JumpVersion : MaatFormat.Version;
    Console.Error.WriteLine($"MAAT: a byte-coded LZ packer, format version {version}, by Robbert van Dalen");
}
using MemoryStream read = new();
Console.OpenStandardInput().CopyTo(read);
byte[] input = read.ToArray();
MaatPacker.Result result;
try
{
    MaatPacker.Options options = refill > 0
            ? MaatPacker.Options.Jump(unit, reach * unit, refill) with { Loop = loop, Depth = depth }
            : new MaatPacker.Options(unit, reach, period, capped, loop, true, true, depth);
    result = MaatPacker.Pack(input, plain ? options.Plain() : options);
}
catch (Exception e) when (e is ArgumentException or InvalidOperationException
        or InvalidDataException)
{
    return Fail(e.Message);
}
using (Stream stdout = Console.OpenStandardOutput())
{
    stdout.Write(result.File);
}
if (silent)
{
    return 0;
}
string padded = result.Size != input.Length ? $" padded to {result.Size}" : "";
string capping = capped != 0
        ? $", at most {result.MostReads} tokens a period of {period}" : "";
string looping = result.LoopUnits > 0 ? $", loops from unit {loop}"
        : result.Rewind >= 0 ? $", loops from unit {loop} by rewind" : "";
string percent = (100.0 * result.File.Length / input.Length)
        .ToString("F1", CultureInfo.InvariantCulture);
Console.Error.WriteLine($"Packed {Count(input.Length, "byte", "bytes")}{padded} into"
        + $" {result.File.Length} ({percent}%): {Count(result.Tokens, "token", "tokens")},"
        + $" {result.Copies} copies, {result.Calls} calls {result.Depth} deep"
        + $"{capping}{looping}");
if (result.Rewind >= 0)
{
    Console.Error.WriteLine($"The loop is longer than the reach of {reach} units, so the"
            + $" decoder does not loop it alone: save its registers at unit {loop} and"
            + $" restore them at unit {result.Size / unit}, every pass");
}
return 0;

// Packs the columns of a table to a file of version 5. A unit, a reach and a
// refill that are not set are 0, -1 and 0.
int Rows()
{
    int k = unit > 0 ? unit : 1;
    if (!RowFile.IsUnitSize(k))
    {
        return Fail($"unit size {k} is not 1 or 2");
    }
    RowPacker.Options o = new(Unit: k, Ring: reach > 0 ? reach * k : 0,
            Refill: refill > 0 ? refill * k : 16, Loop: loop >= 0 ? loop * k : -1, Depth: depth,
            Plain: plain, Pairs: pairs);
    if (!silent)
    {
        Console.Error.WriteLine($"MAAT: a byte-coded LZ packer, format version {RowFile.Version}, by Robbert van Dalen");
    }
    using MemoryStream stdin = new();
    Console.OpenStandardInput().CopyTo(stdin);
    byte[] table = stdin.ToArray();
    if (table.Length % columns != 0)
    {
        return Fail($"{table.Length} bytes are not {columns} columns of one length");
    }
    int size = table.Length / columns;
    RowPacker.Result packed;
    try
    {
        packed = RowPacker.Pack([.. Enumerable.Range(0, columns).Select(j =>
                table[(j * size)..((j + 1) * size)])], o);
    }
    catch (ArgumentException e)
    {
        return Fail(e.Message);
    }
    using (Stream stdout = Console.OpenStandardOutput())
    {
        stdout.Write(packed.File);
    }
    if (!silent)
    {
        string pads = packed.Size != size ? $" padded to {packed.Size}" : "";
        string share = (100.0 * packed.File.Length / table.Length)
                .ToString("F1", CultureInfo.InvariantCulture);
        string pair = packed.Stride == RowFile.PairMost ? ", two a page" : "";
        string loops = loop >= 0 ? $", loops from unit {loop}" : "";
        Console.Error.WriteLine($"Packed {Count(columns, "column", "columns")} of"
                + $" {Count(size, "byte", "bytes")}{pads} into {packed.File.Length} ({share}%):"
                + $" a ring of {packed.Ring} bytes{pair}, {Count(packed.Tokens, "token", "tokens")},"
                + $" {packed.Calls} calls {packed.Depth} deep{loops}");
    }
    return 0;
}

static int Fail(string message)
{
    Console.Error.WriteLine("Error: " + message);
    Environment.Exit(1);
    return 1;
}

static int Number(string text, int least)
{
    if (!int.TryParse(text, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture,
            out int value) || value < least)
    {
        Fail("Invalid parameter value " + text);
    }
    return value;
}

static string Count(int n, string one, string many) => n == 1 ? $"{n} {one}" : $"{n} {many}";
