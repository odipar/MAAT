# Requirements

The requirements of this repository, each with the test that checks it.

## R0. The house style

Every document, code comment and string reads against AGENTS.md and the
constructs STRUCK.md lists. HouseStyleTest.

## R1. The format

R1.1. SPEC.md defines every byte of a file and every step of a decoder,
without naming a program or a source file.

R1.2. A token is a whole number of bytes, and at k = 2 and k = 4 an even
number, so a decoder reads every token and every literal at the width of
its unit.

R1.3. MAAT_wrap.S reads the next token only where units are still to write,
so a refill of a period reads the tokens that begin in it. test_maat_wrap.py.

R1.4. A span may contain calls, at most D frames open at once, and the
header records D. Without -f and -c, a file whose spans do not contain a
call is version 1, and a file whose spans do is version 3, at a D of 1 too.
From version 2 on no call is open at the rewind point, so a caller saves
registers alone. RoundTripTest.

R1.5. A file of version 5 is the columns of a table, for a reader that
refills one column a row. Its loop is a token of each stream, so a caller
does not save a state. RowPackerTest, test_maat_rows.py.

## R2. The packer

R2.1. The parse without copies and calls is the fewest bytes of literal
runs, repeats and matches under the cap. ParserTest, against a search over
every parse of short inputs.

R2.2. Copies and calls are written only where they cost less than the
program's path, so a stream with them is at most the stream without.
RoundTripTest.

R2.3. Every file is read back by the reference decoder before the packer
returns it: three passes where it loops, and the cap a period at a time on
the first pass. RoundTripTest.

R2.6. A call in a span is replayed whole, and the cap counts every call
the replay reads. The D of a file is the most frames open at once, at most
the D of the options of the packer. RoundTripTest.

R2.4. A loop of at most M units ends in the loop token, and a longer one is
a rewind whose loop section reaches back to R at the furthest.
RoundTripTest, test_maat_loops.py.

R2.5. Under a cap, the packer parses without the cap first and writes that
stream where every refill of its first pass reads at most the cap of
tokens: the program without the cap is the fewest bytes of any parse, so
its parse is also the fewest under the cap (R2.1). The program under the
cap runs only where a refill reads more. RoundTripTest.

R2.7. The parse of version 5 prices a token at its bytes times a weight,
plus its cycles on MAAT_rows.S, and is within 0.1% of the least price of a
search over every token, without calls. TestTheRowParseIsNearTheLeastPrice.
The cycles are those of the emulated 68000, with one ring a page and with
two. test_maat_rows.py.

R2.8. A pack of version 5 without a ring length has the one of the least
price without calls, from 64 to 256 bytes. With `-pairs` the bytes of the
state are in the price, a byte as two of the file, and as one under `-plain`.
RowPackerTest, TestTwoRingsAPage.

R2.9. With `-extraN` the streams of version 5 are at most N thousandths longer
than without it, and the longest row is at most as long. With `-busy` alone
the streams are at most as long, and the longest row at most that of the
columns in order. RowPackerTest, TestAShorterLongestRow. In a loop the rows of
every pass count, until the refills begin at the same units again.
TestTheRowsOfTheFirstPlays. The cycles of the longest row are those of the
emulated 68000. test_maat_rows.py.

## R3. The decoders

R3.1. Three decoders, MAAT.S, MAAT_wrap.S and MAAT_ring.S, at k = 1, 2 and
4, decode every stream of versions 1 and 3 that the packer writes, byte for
byte. The rigs under 68k/test/emu, through RigsTest.

R3.2. The state is the eight registers a DTX reader moves, `d0-d2/a0-a2/
a4-a5`, and a rewind restores them all but `a1`; only `d3`, `d4`, `d5` and
`a3` are clobbered. The rigs check that `d6`, `d7` and `a6` survive every
call.

R3.3. A word or a long is read and written at an even address. The rigs
fail a call that does otherwise.

R3.4. A call of MAAT_wrap.S of one period reads at most the cap of tokens
on the first pass, and twice the cap on a pass replayed by rewind. A refill
in which a pass ends is two calls, and reads at most four times the cap
where the loop is a period or longer. test_maat_wrap.py, test_maat_loops.py.

R3.5. decoders.md records the size of every build. ConsistencyTest.

R3.6. MAAT_fast.S, at k = 1, 2 and 4, through rings of 256, 128 and 120
bytes, decodes every stream of version 4 the Go packer writes, byte for
byte, in calls of a refill split at the ring's end, and for three passes
of a loop. test_maat_fast.py, through RigsTest.

R3.7. MAAT_rows.S, at k = 1 and 2, refills of 16 and 32 bytes, values of
1, 2 and 4 bytes and one ring a page or two, returns every row of the tables
the Go packer writes, for three passes of a loop and behind a seek. It
writes only the bytes of the state that decoders.md defines, with the state
on any even address, and the long at 8 bytes into it is the address of the
row until the next call. test_maat_rows.py, through RigsTest.

## R4. The trees

R4.1. The Java tree is the reference. The Go tree, the module
`github.com/odipar/maat/go`, packs and unpacks every input to the same
bytes. GoParityTest, and the Go tests in `go/maat`.

R4.2. The C# tree under `csharp` packs and unpacks every input to the
same bytes. CSharpParityTest.

R4.3. The three trees write version 4 under `-f` to the same bytes, and
the Java tree packs the files of pack4, the Go program of the rig of
MAAT_fast.S, to its bytes at a weight of 0 and 128. Each tree unpacks
every file of version 4 to the same bytes, and rejects each stream that
breaks a rule of SPEC.md 3.9. GoParityTest, CSharpParityTest.

R4.4. The three trees write version 5 under `-c` to the same bytes, unpack
it to the same bytes, and reject each file that breaks a rule of SPEC.md
9.6. GoParityTest, CSharpParityTest.

## R5. Releases

`bin/suite` runs every test and reads the count of skipped tests as 0.
A release is the tools of the Go tree for six platforms (RELEASES.md), and
the newest release RELEASES.md lists is the version of `pom.xml`.
ConsistencyTest.

Each source file of the packers and the decoders is in one of the two
lists of `LICENSE`. ConsistencyTest.
