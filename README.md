# MAAT - compression for the Atari ST, a few bytes a frame

MAAT packs data on a PC, and a small 68000 decoder unpacks it as the
program runs, a few bytes a frame. [YMXR](https://github.com/odipar/YMXR)
plays chiptunes that way.

**AI wrote most of MAAT.** See [attribution](#attribution) and
[LICENSE](LICENSE).

[![Ten tunes in YMXR. With ST4 they need 495,484 bytes and 1,982 cycles a play call, and with MAAT version 5 407,818 bytes and 1,488 cycles](doc/ten-tunes.svg)](doc/ten-tunes.svg)

**Version 5** is the newest format. It packs a whole table, and its reader
returns one row a call. The ten tunes need 18% less memory than with
[ST4](https://github.com/odipar/ST4), the default packer of YMXR up to
0.45.0, and a play call costs 25% fewer cycles. With one unit for both, that
is 14% less memory and 27 to 33% fewer cycles. The tunes are nine songs of
RhYMe and one more
([measurements](https://github.com/odipar/YMXR/blob/main/doc/dtx7/measurements.md)).

Against version 3, version 5 saves cycles and not bytes: with one unit for
both, version 3 needs 0.2 to 2.6% less memory, and a play call costs 41 to
52% more cycles.

## Getting started

1. [Download MAAT](https://github.com/odipar/MAAT/releases) for Windows,
   macOS or Linux (x64 or arm64). Unzip it and add the folder to your
   `PATH`. macOS blocks tools that a browser downloaded, because they are not
   signed by a registered developer. Allow them once, in Terminal, with
   `xattr -dr com.apple.quarantine FOLDER`, in which FOLDER is the folder of
   the tools.
2. Write the columns of your table to one file, one after another, and
   pack it. This table has 16 columns of bytes.

```bash
maat -c16 < table.bin > table.maat
```

3. Include [MAAT_rows.S](68k/MAAT_rows.S) in your 68000 program, call it once
   for each row, and assemble the program with
   [rmac](http://rmac.is-slick.com).

```
        lea     state,a6                ; memory for the rings
        lea     table,a1                ; table.maat
        bsr     MAAT_rows_init

row:    bsr     MAAT_rows_next          ; the next row
        move.b  (a1),d0                 ; column 0
        move.b  MAAT_STRIDE(a1),d1      ; column 1

        include "MAAT_rows.S"
```

The [decoder guide](doc/decoders.md#maat_rowss-version-5) has the size of
the state and the options of a build. The [command guide](doc/tools.md)
has every flag.

## The versions

| Version | For | Flag | 68000 decoder | Code (bytes) | In YMXR |
|---|---|---|---|---:|---|
| **5** | A table, one row a call | `-c16` | [MAAT_rows.S](68k/MAAT_rows.S) | 1,874 | `-dtx7` |
| 4 | One stream, in few cycles | `-f16` | [MAAT_fast.S](68k/MAAT_fast.S) | 1,024 | `-dtx6` |
| 3 | One stream, any ring length | none | [MAAT_wrap.S](68k/MAAT_wrap.S) | 336 | `-dtx5` |
| 1 | Version 3 without nested calls | `-d1` | [MAAT_wrap.S](68k/MAAT_wrap.S) | 308 | `-dtx4` |

The code is for a unit of 1 byte. Version 4 needs a ring of at most 256
bytes. `dmaat` unpacks every version on the PC. YMXR has `-dtx7` since 0.44.0.

**What is new in version 5?**

- The columns are refilled in turn, so the work is spread over the rows. A
  row of a tune costs [256 cycles][rows] on average, against 642 with
  version 4.
- A column can replay a part of another column, and a match can add a
  constant to its values.
- The packer works in advance for the decoder. It weighs the bytes and the
  cycles of each token, selects the ring length, and writes the jumps of
  the decoder into the file.
- With `-pairs`, two rings share 256 bytes, so the buffers are smaller.
- With `-extra10`, a file is at most 1% larger and the longest call is
  shorter, by 17% on average in 27 tunes of YMXR.

[rows]: https://github.com/odipar/DTX/blob/main/doc/performance.md

## MAAT or ST4

MAAT is for many streams that are unpacked together, each through a small
ring. A token can replay an earlier part of the packed file, so output that
has left the ring is not lost. ST4 is for a file that is unpacked at once,
or for a ring of more than 1 KB.

| Ring (bytes) | ST4 (bytes) | MAAT 3 (bytes) |
|---:|---:|---:|
| 64 | 182,986 | 91,936 |
| 256 | 123,584 | 82,941 |
| 1,024 | 82,166 | 80,995 |
| 4,096 | 71,490 | 78,864 |
| 32,512 | 67,842 | 78,102 |

The sizes are for 120 columns of 40 tunes, 884,964 bytes unpacked, each
packed alone (`st4 -k1 -c -mN`, `maat -k1 -mN`).

**Where does version 5 save cycles in YMXR?** In the step to the next row,
[329 cycles][figures] on average against 823 with ST4. The rest of the play
call is the same. The longest call fell less, from 9,286 cycles to 8,862.

**What does it cost?** Code. The reader in YMXR is 2,376 bytes, against
1,460 with ST4. A set of tunes has it once.

[figures]: https://github.com/odipar/YMXR/blob/main/doc/dtx7/measurements.md#the-play-call

<details>
<summary>Packing one stream</summary>

```bash
maat -k1 -m256 -f16 < stream.bin > stream.maat
maat -k1 -m1024 < stream.bin > stream.maat
dmaat < stream.maat > back.bin
```

The first line writes version 4, for refills of 16 bytes. The second writes
version 3, for a ring of 1,024 bytes, or version 1 if the calls are not
nested. `-k` is the unit of every length, 1, 2 or 4 bytes. A wider unit
needs fewer cycles and more bytes.

Set `MAAT_UNIT equ 1` in the decoder for both files, and `MAAT_DEPTH equ 6`
in MAAT_wrap.S for the second.

</details>

<details>
<summary>Format, decoder and design references</summary>

| Task | Guide |
|---|---|
| Include a decoder | [68000 decoders](doc/decoders.md) |
| Use the tools | [Command guide](doc/tools.md) |
| Write a packer or a decoder | [Format specification](doc/SPEC.md) |
| Compare releases | [Release notes](doc/RELEASES.md) |
| Repeat the measurements | [Version 4](proto/README.md) and [version 5](proto/rows/README.md) |

See the [glossary](doc/glossary.md) and the
[requirements](doc/requirements.md).

</details>

<details>
<summary>Building and testing</summary>

The tools exist in Java, Go and C#, and the three write the same files.
`bin/suite` runs every test, the 68000 decoders on an emulator among them.
It needs Maven with Java 23, Go 1.24, .NET 10,
[rmac](http://rmac.is-slick.com) and `pip install unicorn`.

```bash
bin/suite
(cd go && go build -o ../dist/ ./cmd/...)
```

</details>

## License

The packer is under the BSD 3-Clause License. You may use the decoders in
any program, also in a commercial one. Credit MAAT in your documentation.
See [LICENSE](LICENSE) for the full terms.

## Attribution

MAAT © 2026 Robbert van Dalen. Claude (Anthropic's Claude Code) wrote the
tools, the 68000 decoders, the tests and most of the documents, under
Robbert van Dalen's direction: he requested, read and merged every change.

The byte tokens come from Steven Tattersall's
[MinYMiser](https://clarets.org/steve/projects/minymiser.html), and the
rings and copies from ST4, which derives from Einar Saukas's
[ZX1](https://github.com/einar-saukas/ZX1). The
[research](https://github.com/odipar/DTX/blob/main/doc/research.md) behind
MAAT is in DTX, which has the tables of YMXR.
[YMX](https://github.com/odipar/YMX) describes the related projects.

Maat is the Egyptian principle of balance, and *maat* is Dutch for a
measure and for a bar of music.
