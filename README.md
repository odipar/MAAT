# MAAT

MAAT is an LZ of whole-byte tokens for the plain 68000, at a unit size of
1, 2 or 4 bytes. A decoder reads one control byte to learn the kind and the
length of a token, so a refill of a few units runs a few instructions a
token, and a packer can cap the tokens a refill reads. It is written to be
the coding of DTX4: a DTX reader refills one column of a register table a
period at a time through a ring, and MAAT keeps the time of a refill close
to its mean.

The name is the Egyptian principle of balance, and the Dutch word for a
measure and a bar of music: the cap keeps every bar of a tune to one
measure of work.

## The format

Seven tokens, each a whole number of bytes ([doc/SPEC.md](doc/SPEC.md)):

| token | bytes | does |
|---|---|---|
| literal run | 1 + n at k = 1, 2 + n·k at k = 2 and 4 | writes the units behind it |
| repeat | 1 | writes the unit before, again, at k = 1 |
| match | 2 or 4 | writes units from up to 255 units back, or up to 32768 bytes |
| copy | 4 | writes units of the stream, read as data |
| call | 4 | replays a span of earlier tokens, calls among them |
| loop token | 4 | matches the loop section without an end |
| end code | 4 | ends the output |

A loop shorter than the reach ends in the loop token; a longer one is a
rewind, where the caller saves the decoder's registers at the loop point
and restores them at the end, as ST4 defines it.

A span may contain calls, so a call of a bar replays the calls of its
patterns. A call that is the last token of a span goes on in the frame
of the call around it. The header records D, the most frames open at
once, and a decoder keeps a stack of D frames. A file whose spans do not
contain a call is version 1 of the format, and any other file version 3.
Version 4 is version 3 in the jump form, whose control byte is the jump
into the ladder of moves of a 68000 decoder; `maat -fF` writes it
([doc/SPEC.md](doc/SPEC.md) 3.9).

Version 5 is a table of columns, each a stream, for a reader that returns
one row a call and refills one column in it. It adds a match with a
constant added to each unit, and a match the ring has already, which moves
the write position alone; `maat -cC` writes it
([doc/SPEC.md](doc/SPEC.md) 9).

## Quick start

    mvn -q compile
    bin/maat -k2 -m128 -p16 -t3 < column > column.maat
    bin/dmaat < column.maat > column.out

`-m128` packs for a ring of 128 units, `-p16 -t3` caps a refill of 16 units
at three tokens, and calls go 6 deep by default (`-d1` for version 1).

    bin/maat -c14 < columns > table.maat

packs 14 columns of bytes, one after another in the input, to a file of
version 5.
[doc/tools.md](doc/tools.md) lists every flag.

## The decoders

[MAAT.S](68k/MAAT.S) decodes into one buffer, [MAAT_wrap.S](68k/MAAT_wrap.S)
through a ring in counted calls, as DTX does, and
[MAAT_ring.S](68k/MAAT_ring.S) through a ring in calls of any size.
[MAAT_fast.S](68k/MAAT_fast.S) decodes version 4 through a ring of at most
256 bytes on a boundary of 256, in counted calls.
[MAAT_rows.S](68k/MAAT_rows.S) reads version 5, a row a call, with one ring
in a page of 256 bytes or two.
[doc/decoders.md](doc/decoders.md) defines the state and the sizes.

## The repository

| path | contents |
|---|---|
| `src/main/java/org/maat` | the packer `maat`, the unpacker `dmaat` and the reference decoder |
| `go` | the Go module `github.com/odipar/maat/go`: the same packer, decoder and commands, which write the same bytes |
| `csharp` | the C# tree: the same packer, decoder and commands, which write the same bytes |
| `68k` | the four decoders, and the reader of version 5 |
| `68k/test/emu` | the Unicorn rigs that decode every packed file on a 68000 |
| `doc` | the format, the decoders, the tools, the requirements and the glossary |
| `proto` | the prototypes: the tools that measured version 4 ([proto/README.md](proto/README.md)), and those that measured version 5 ([proto/rows](proto/rows/README.md)) |
| `bin` | the tools and `bin/suite` |
| `release` | the scripts that build a release ([doc/RELEASES.md](doc/RELEASES.md)) |

## Lineage

MAAT grew out of research in the DTX repository (doc/research.md there):
MinYMiser's byte-coded tokens with ST4's ring refills, a unit of a word or
a long, copies of the stream as ST4 has them, and calls of earlier tokens.

## License

[LICENSE](LICENSE): BSD 3-Clause for the packer, and free use of the
decoders with attribution.
