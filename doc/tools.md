# Tools

`maat` and `dmaat` read standard input and write standard output. With
`-help`, `-h` or `--help` a tool prints its flags, and with `-version` or
`--version` its release.

| exit code | result |
|---|---|
| 0 | the output is written |
| 1 | the input has an error, or a value does not fit it |
| 2 | a flag is wrong, or reading or writing failed |

## maat

    bin/maat [-kK] [-mN] [-pP -tC | -fF | -cC [-fF] [-pairs] [-extraN] [-busyN,N,...] [-wW]
              [-noadded[N]]]
             [-rR] [-dD] [-plain] [-silent] < input > output.maat

Packs standard input into a MAAT file on standard output. The report goes
to standard error.

| flag | effect |
|---|---|
| `-kK` | the unit size, 1, 2 or 4 bytes; the input is padded with zeros to a whole number of units; the default is 2 |
| `-mN` | the reach, N units: a match goes back at most N units, and a ring of N·K bytes decodes the stream; the default is 256/K, a ring of 256 bytes |
| `-pP` | the period: a reader refills P units at a time |
| `-tC` | the cap: at most C tokens begin in a period; with `-p` |
| `-fF` | version 4 for MAAT_fast.S, refilled F units a call, 1 to 32 at k = 1 and to 16 at k = 2 or 4, through a ring of N·K bytes, at most 256; without `-p` and `-t` |
| `-cC` | version 5 for MAAT_rows.S: the input is C columns of one length, 1 to 256, one after another; without `-p` and `-t` |
| `-rR` | the loop point: after the last unit the output goes on from unit R, without an end |
| `-dD` | the depth: at most D calls open at once, 1 to 255; the default is 6. Without -f and -c, a file whose spans do not contain a call is version 1 |
| `-plain` | leave copies and calls out |
| `-pairs` | two rings a page, with `-c`: a ring of at most 128 bytes is for the build of MAAT_rows.S at a `MAAT_STRIDE` of 128 |
| `-extraN` | a shorter longest row, with `-c`: the streams are at most N thousandths longer than without it, 0 to 1000 |
| `-busyN,N,...` | the cycles of the caller in each row, with `-c`: the packer selects the order of the columns for the shortest longest row. A table with more rows has the numbers over again from the first |
| `-wW` | the width, with `-c`: a row is W bytes of each column, 1, 2 or 4; the default is 1 |
| `-noadded[N]` | leave out the added match, with `-c`, for the build of MAAT_rows.S at a `MAAT_ADDED` of 0. With an N, the bytes that this build is shorter, only where the file, its reader and its state are smaller together |
| `-silent` | leave the report out |

A loop of at most N units ends in the loop token. A longer loop is a rewind:
the report names the units where the caller saves and restores the
decoder's registers.

Where the parse without a cap does not keep the cap, the packer needs a
table of C + 1 entries for each unit of the input, up to 16 bytes an entry.
A table of more than 134,217,728 entries is an error.

Under `-c` the unit size is 1 or 2, and 1 by default. The ring of `-m` is
a multiple of the refill, from two refills to 256 bytes; without `-m` the
packer selects a length from 64 bytes on. A refill is 16 or 32 bytes, and
16 by default: `-f16` or `-f32` at k = 1, and `-f8` or `-f16` at k = 2, as
`-f` counts units. MAAT_rows.S is built for the same refill, its
`MAAT_REFILL` ([decoders.md](decoders.md)). A loop does not need a rewind.

`-pairs` is for a table of two columns or more, whose reader has a state for
it alone. A ring of at most 128 bytes is then one of two in a page, and the
bytes of the state ([decoders.md](decoders.md)) are in the price of each ring
length the packer tries. The report has `two a page` behind the ring where
the table is for the build of 128. The build of 256 of the same refill plays
the file too.

`-extraN` and `-busy` are for a caller whose longest row has to be short, as a
player with a part of each frame. With either of them the report has the
cycles of the longest row: a call of `MAAT_rows_next` with the refills in it,
and the cycles of the caller. The packer makes that row shorter, and the
streams are at most N thousandths longer, or at most as long without
`-extra`. `-busy` is the cycles of the caller beside the call, from row 0 on.
With it the columns can be in another order in the file, so that a long refill
is in a row with few other cycles. The report lists the column of the input at
each place in the file. `-w` is the `MAAT_WIDTH` of the reader, on which the
row of each refill depends ([decoders.md](decoders.md)).

`-noaddedN` is for a program that has the reader for one table. The packer
writes the table with the added match. Where a column has that token, it
packs the table again without it: two passes at the same ring, the first of
them with the calls of the last pass before. A file with the token counts N
bytes more, and the packer keeps the file with the fewest bytes together with
its state. The sizes of the builds are in [decoders.md](decoders.md).

The packer reads every file back with the reference decoder before it
writes it, for three passes where it loops, and checks the cap a period at
a time.

## dmaat

    bin/dmaat [-rN] [-silent] < input.maat > output

Unpacks a MAAT file of version 1 to 5 with the reference decoder, which
checks every rule of SPEC.md 5, and of 9.6 at version 5. `-rN` writes the
pass and then N-1 repeats of its loop section. The output of version 5 is
the columns, one after another. An output of more than 2,147,483,647 bytes is
an error.

## The parse

A dynamic program over literal runs, repeats and matches finds the fewest
bytes under the cap, exactly: a literal run is a token of any length up to
the longest one token encodes, and the state at a unit is the count of
tokens begun in its period. A pass forward then walks the program's path
and writes a copy of stream bytes or a call of tokens already written where
four bytes and the program's value behind it cost less than the path. The
loop of a rewind is planned first, and its values at the loop point end
the program over the units before it.

Where D is above 1, a call is tried at the 64 latest tokens that begin
with the four bytes at the write position, calls among them, and the
replay reads a call of the span whole where its calls go less than D deep:
a call is as deep as the deepest call of its span and one more. Before a
rewind point a call ends before R, so no call is open there (SPEC.md 7).

Under `-f` a token costs 128 times its bytes plus its cycles on
MAAT_fast.S, by the constants proto/constants.py measures, and the cycles
of a cut for each refill end inside it. The parse runs four passes: each
pass after the first plans with the calls the pass before found, as edges
of the program, and the packer keeps the pass of the least cost.

ParserTest checks the program against a search over every parse of short
inputs.

Under `-c` a token costs 160 times its bytes plus its cycles on
MAAT_rows.S, path by path: its reads, the refills it is in hand for, and
the place of its source in the ring (go/maat/rowcost.go). The program runs
over the units of a column and whether a refill begins at the unit. The
columns are written one after another, so a call replays tokens of the
columns before, and the passes are those of `-f`. Without `-m` the program
prices every ring length without calls, and the packer writes the one of
the least price. Under `-pairs` it adds 320 times the bytes of the state: a
byte of the state counts as two of the file, because calls lower the price of
the file and not that of the state. Under `-plain`, without calls, it adds
160 times those bytes.

Under `-extra` or `-busy` the packer goes on from the last pass. It counts the
cycles of every row. With `-busy` it moves columns to other turns as long as
the longest row becomes shorter. Then it writes the columns for eight goals,
0.25% to 16% below the longest row. The refills of a row above the goal share
the difference, and a refill above its limit is written once more, along the
cheapest tokens below the limit. The best of the eight is the start of the
next round, of at most four.

In a later pass of a loop the refills begin at other units, unless the loop is
a multiple of the refill. The packer counts the rows of four passes at least,
and of every pass until the refills begin at the same units again, up to
1,048,576 rows. If these are more than four passes, it goes on with a goal for
the first four alone, for at most four rounds more, and the longest row of all
passes stays as short. In the passes behind these the columns are at other
places in the ring, and a source can be on both sides of its end. In 40 random
tables a row was up to 348 cycles longer there.

A match is tried at the longest offset of each kind of path, not at each
offset. The Go tests compare the program with a search over every token:
its prices are within 0.1% of the least.

## The Go tree

    cd go && go build ./cmd/maat ./cmd/dmaat

`go/cmd/maat` and `go/cmd/dmaat` read the flags of the Java tools and
write the same bytes; `maat.Pack`, `maat.Decode` and `maat.NewDecoder`
are the API, and `maat.JumpOptions` returns the options of `-f` at a unit
size, a ring and a refill. `maat.PackRows`, `maat.ReadRows` and
`maat.DecodeRows` are those of version 5, with `maat.DefaultRowOptions`, and
`maat.RowStateBytes` returns the size of the state of MAAT_rows.S.
A `maat.RowPacking` packs the file of `maat.PackRows` in rounds of jobs,
for a caller that runs the jobs in several programs, as a page does with
its workers. GoParityTest packs and unpacks its inputs under eighteen
sets of flags in both trees, the defaults and five sets of `-f` among
them, and compares the files and the outputs. It packs the inputs with
pack4 under eleven sets of switches, packs them again in the Java tree to
the same bytes, and unpacks those files and the streams that break each
rule of SPEC.md 3.9 in both trees. Under `-c` it packs and unpacks twenty-one
tables, and unpacks files that break each rule of SPEC.md 9.6.

## The C# tree

    cd csharp && dotnet build Maat.slnx -c Release

`csharp/src/Maat.Cli` builds `maat` and `csharp/src/Dmaat.Cli` builds
`dmaat`, with the flags of the Java tools and the same bytes;
`MaatPacker.Pack`, `MaatDecoder.Decode` and `MaatFormat.Read` in
`csharp/src/Maat` are the API, and `RowPacker.Pack`, `RowFile.Read`,
`RowDecoder.Decode` and `RowFile.StateBytes` that of version 5.
CSharpParityTest packs and unpacks the inputs of GoParityTest under the sets
of flags of GoParityTest and six of a D, in both trees, and compares the
files and the outputs, and unpacks the files and streams of version 4 of
GoParityTest in both trees. Its tables and files of version 5 are those of
GoParityTest.

## The Java API

`MaatPacker.pack(bytes, options)` returns the file and its figures, and
`MaatPacker.Options.jump` the options of `-f`; `MaatDecoder` decodes a
refill at a time and saves and restores its registers for a rewind;
`MaatFormat` reads and writes the header. At version 5 they are
`RowPacker.pack(columns, options)`, `RowDecoder` and `RowFile`, whose
`stateBytes` returns the size of the state of MAAT_rows.S.

## release/publish.sh

    release/publish.sh [version]

Builds `maat` and `dmaat` from the Go tree for six platforms, one zip a
platform in `dist/release`, and `MANIFEST.txt` beside them with
`release/manifest.sh`. Each zip also has the licence, `LICENSE.txt`.
`TARGETS` names fewer platforms and `OUT` another directory.
[RELEASES.md](RELEASES.md) defines a release and lists each one published.

## bin/suite

    bin/suite [maven argument ...]

The Java suite, the rigs in it, the Go tests, and a count of skipped
tests that must read 0. It requires go and dotnet, which GoParityTest and
CSharpParityTest use, and rmac and Python's unicorn, which RigsTest and
ConsistencyTest use.

## The rigs

Under 68k/test/emu, each runs alone with `python3`, after `mvn compile`: the
first three pack with the Java classes in `target/classes`, and the next two
with the Go packer. Each of the first four packs every input with `-d1` and
with `-d6`. `test_maat_wrap.py`, `test_maat_fast.py` and the runs of MAAT.S in
`test_maat_ring.py` decode a file with the build for its version and D.
`test_maat_loops.py` and the runs of MAAT_ring.S decode a file of `-d6` with
the build of `MAAT_DEPTH` 6:

| rig | what it checks |
|---|---|
| `test_maat_wrap.py` | MAAT_wrap.S in calls of one period through rings of 64, 256 and 4096 bytes, every unit, with and without a cap, the tokens a call reads against the cap, and the frames open at once against D |
| `test_maat_ring.py` | MAAT_ring.S in calls of random budgets, its done state, an empty stack of frames after the end code, a file of `-d1` under the build of `MAAT_DEPTH` 6 too, and MAAT.S in one call and in resumed calls |
| `test_maat_loops.py` | the loop token and the rewind under all three decoders, for three passes, the cap on the first pass and on the passes after, MAAT_wrap.S outside a call at the rewind point of a file of `-d6`, and MAAT.S and MAAT_ring.S, which may have a call open there, with the stack of frames saved and restored with the registers |
| `test_maat_fast.py` | MAAT_fast.S on files of version 4 from the Go packer, every unit, rings of 256, 128 and 120 bytes, the parse by bytes and at a weight of 128, in calls of a refill of 15 units split at the ring's end, the loop token and the rewind for three passes, each file's signature, and the frames open at once against D; a file of `-d1` decodes with the build of `MAAT_DEPTH` 2 |
| `test_maat_rows.py` | MAAT_rows.S on tables of version 5 from the Go packer, both unit sizes, both refills, values of 1, 2 and 4 bytes, and one ring a page and two: every row, a loop for three passes, a seek, every write inside the state, files in the build of the other refill, and against the packer's count the longest row of every table, with and without the cycles of a caller, and the cycles of every table without a loop that it plays to its last row |
| `m68k_cycles.py` | the cycle tables, against the encodings of the M68000 user's manual |

`$MAAT_CORPUS`, a directory, adds its files to the inputs of the first four.
