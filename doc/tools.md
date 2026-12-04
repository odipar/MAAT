# Tools

## maat

    bin/maat [-kK] [-mN] [-pP -tC] [-rR] [-plain] [-silent] < input > output.maat

Packs standard input into a MAAT file on standard output. The report goes
to standard error.

| flag | effect |
|---|---|
| `-kK` | the unit size, 1, 2 or 4 bytes; the input is padded with zeros to a whole number of units |
| `-mN` | the reach, N units: a match goes back at most N units, and a ring of N·K bytes decodes the stream; the default is 32768/K |
| `-pP` | the period: a reader refills P units at a time |
| `-tC` | the cap: at most C tokens begin in a period; with `-p` |
| `-rR` | the loop point: after the last unit the output goes on from unit R, without an end |
| `-plain` | leave copies and calls out |
| `-silent` | leave the report out |

A loop of at most N units ends in the loop token. A longer loop is a rewind:
the report names the units where the caller saves and restores the
decoder's registers.

The packer reads every file back with the reference decoder before it
writes it, for three passes where it loops, and checks the cap a period at
a time.

## dmaat

    bin/dmaat [-rN] [-silent] < input.maat > output

Unpacks a MAAT file with the reference decoder, which checks every rule of
SPEC.md 5. `-rN` writes the pass and then N-1 repeats of its loop section.

## The parse

A dynamic program over literal runs, repeats and matches finds the fewest
bytes under the cap, exactly: a literal run is a token of any length up to
the longest one token encodes, and the state at a unit is the count of
tokens begun in its period. A pass forward then walks the program's path
and writes a copy of stream bytes or a call of tokens already written where
four bytes and the program's value behind it cost less than the path. The
loop of a rewind is planned first, and its values at the loop point end
the program over the units before it.

ParserTest checks the program against a search over every parse of short
inputs.

## The Go tree

    cd go && go build ./cmd/maat ./cmd/dmaat

`go/cmd/maat` and `go/cmd/dmaat` read the flags of the Java tools and
write the same bytes; `maat.Pack`, `maat.Decode` and `maat.NewDecoder` are
the API. GoParityTest packs and unpacks its inputs under ten sets of flags
in both trees and compares the files and the outputs.

## The C# tree

    cd csharp && dotnet build Maat.slnx -c Release

`csharp/src/Maat.Cli` builds `maat` and `csharp/src/Dmaat.Cli` builds
`dmaat`, with the flags of the Java tools and the same bytes;
`MaatPacker.Pack`, `MaatDecoder.Decode` and `MaatFormat.Read` in
`csharp/src/Maat` are the API. CSharpParityTest packs and unpacks the
inputs of GoParityTest under its ten sets of flags in both trees and
compares the files and the outputs.

## The Java API

`MaatPacker.pack(bytes, options)` returns the file and its figures;
`MaatDecoder` decodes a refill at a time and saves and restores its
registers for a rewind; `MaatFormat` reads and writes the header.

## release/publish.sh

    release/publish.sh [version]

Builds `maat` and `dmaat` from the Go tree for six platforms, one zip a
platform in `dist/release`, and `MANIFEST.txt` beside them with
`release/manifest.sh`. `TARGETS` names fewer platforms and `OUT` another
directory. [RELEASES.md](RELEASES.md) defines a release and lists each one
published.

## bin/suite

    bin/suite [maven argument ...]

The Java suite, the rigs in it, the Go tests, and a count of skipped
tests that must read 0. It requires go and dotnet, which GoParityTest and
CSharpParityTest use, and rmac and Python's unicorn, which RigsTest and
ConsistencyTest use.

## The rigs

Under 68k/test/emu, each runs alone with `python3`:

| rig | what it checks |
|---|---|
| `test_maat_wrap.py` | MAAT_wrap.S in calls of one period through rings of 64, 256 and 4096 bytes, every unit, with and without a cap, and the tokens a call reads against the cap |
| `test_maat_ring.py` | MAAT_ring.S in calls of random budgets, its done state, and MAAT.S in one call and in resumed calls |
| `test_maat_loops.py` | the loop token and the rewind under all three decoders, for three passes, and the cap on the first pass and on the passes after |
| `m68k_cycles.py` | the cycle tables, against the encodings of the M68000 user's manual |

`$MAAT_CORPUS`, a directory, adds its files to the inputs of every rig.
