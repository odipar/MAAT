// Command dmaat unpacks a MAAT file with the reference decoder: standard
// input in, standard output out, the report on standard error.
// doc/tools.md.

using System.Globalization;
using Maat;

const string usage = """
Usage: dmaat [-rN] [-silent] < input.maat > output
  -rN     Play a looping stream's loop N times: the whole pass, then
          N-1 repeats of its loop section (default 1, the pass)
  -silent Leave the report off standard error
The output is padded to a whole number of units, and that of a file of
version 5 is its columns, one after another.
""";

bool silent = false;
int passes = 1;
int i = 0;
for (; i < args.Length && args[i].StartsWith('-'); i++)
{
    if (args[i] == "-silent")
    {
        silent = true;
    }
    else if (args[i].StartsWith("-r", StringComparison.Ordinal))
    {
        if (!int.TryParse(args[i][2..], NumberStyles.AllowLeadingSign,
                CultureInfo.InvariantCulture, out int value) || value < 1)
        {
            return Fail("Invalid parameter value " + args[i][2..]);
        }
        passes = value;
    }
    else
    {
        return Fail("Invalid parameter " + args[i]);
    }
}
if (i != args.Length)
{
    Console.Error.WriteLine(usage);
    return 1;
}
if (!silent)
{
    Console.Error.WriteLine($"DMAAT: a byte-coded LZ unpacker, format version {MaatFormat.Version}, by Robbert van Dalen");
}
using MemoryStream read = new();
Console.OpenStandardInput().CopyTo(read);
byte[] input = read.ToArray();
byte[] output;
int unit;
string looping = "";
try
{
    if (RowFile.IsRows(input))
    {
        RowFile file = RowFile.Read(input);
        output = [.. RowDecoder.Decode(file, passes).SelectMany(column => column)];
        unit = file.Unit;
        looping = $", {file.Columns} columns"
                + (file.Loop >= 0 ? $", looping from byte {file.Loop}" : "");
    }
    else
    {
        MaatFormat.File file = MaatFormat.Read(input);
        output = MaatDecoder.Decode(file, passes);
        unit = file.Unit;
        if (file.Rewind >= 0)
        {
            looping = $", looping by rewind from byte {file.Rewind}";
        }
    }
}
catch (InvalidDataException e)
{
    return Fail(e.Message);
}
using (Stream stdout = Console.OpenStandardOutput())
{
    stdout.Write(output);
}
if (!silent)
{
    string bytesWord = output.Length == 1 ? "byte" : "bytes";
    string played = passes != 1 ? $", played {passes} times" : "";
    Console.Error.WriteLine($"Unpacked {input.Length} bytes into {output.Length} {bytesWord},"
            + $" k={unit}{looping}{played}");
}
return 0;

static int Fail(string message)
{
    Console.Error.WriteLine("Error: " + message);
    return 1;
}
