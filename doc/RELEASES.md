# The releases

What a release contains is defined here, and each one published is listed
below it.

## What a release contains

`release/publish.sh` writes `dist/release` ([tools.md](tools.md)), and
`release/manifest.sh` the manifest in it:

- one zip a platform, over six: `win-x64`, `win-arm64`, `osx-x64`,
  `osx-arm64`, `linux-x64` and `linux-arm64`. A zip has `maat` and `dmaat`
  in it as executables, with no runtime to install beside them, and the
  licence, `LICENSE.txt`
- `MANIFEST.txt`: every zip's size and sha256, what is in it, and the
  source commit the release was built from

The version names every zip. It is read out of `pom.xml`, or named as the
script's one argument.

The six are built from `go/`, since `go build` cross-compiles to any target
from any host: a release build runs the Go tree alone. The three trees
write the same bytes ([requirements.md](requirements.md), R4), so a release
is built from one of them. Before the release directory is written, the
pair built for the host runs from outside the repository with an empty
environment, a file in and the same bytes back. An error there ends the
script before it writes an archive.

## The tags

A release is tagged `go/vX.Y.Z`, which also versions the Go module
`github.com/odipar/maat/go`: a Go module in a subdirectory is versioned by
a tag with the directory in front of it. The number is the tools', not the
format's: the tools write version 3, and 1 for a file whose spans do not
contain a call, under `-f` version 4 ([SPEC.md](SPEC.md) 8), and under
`-c` version 5 ([SPEC.md](SPEC.md) 9).

## Version 1.0

Five projects have the number 1.0.0 together. A tune goes through them from
text to sound, and MAAT packs its columns:

| Project | Release | What it contains |
|---|---|---|
| [MAAT](https://github.com/odipar/MAAT) | [`go/v1.0.0`](https://github.com/odipar/MAAT/releases/tag/go/v1.0.0) | The packer, and its decoders for the 68000 |
| [DTX](https://github.com/odipar/DTX) | [`v1.0.0`](https://github.com/odipar/DTX/releases/tag/v1.0.0) | The tables, and their readers for the 68000 |
| [YMXS](https://github.com/odipar/YMXS) | [`v1.0.0`](https://github.com/odipar/YMXS/releases/tag/v1.0.0) | The tune as text, and the rules of its playback |
| [YMXR](https://github.com/odipar/YMXR) | [`v1.0.0`](https://github.com/odipar/YMXR/releases/tag/v1.0.0) | The encoder, and the 68000 player |
| [YMX](https://github.com/odipar/YMX) | [`v1.0.0`](https://github.com/odipar/YMX/releases/tag/v1.0.0) | The overview of the projects |

The file format is complete in 1.0.0. Every later release 1.x unpacks the
files that 1.0.0 writes, with the packers in the three languages and with the
decoders in 68k/.

## Published

### go/v1.0.0, 2026-12-30

<https://github.com/odipar/MAAT/releases/tag/go/v1.0.0>, built from the
commit tagged `go/v1.0.0`.

The packers and the decoders in 68k/ are those of 0.5.9, and the files are the
same. The number is that of the [five projects](#version-10).

### go/v0.5.9, 2026-12-30

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.9>, built from the
commit tagged `go/v0.5.9`.

The packers write the files of 0.5.8, and the decoders in 68k/ have the same
code.

- **Help and release.** `maat` and `dmaat` print their flags with `-help`,
  `-h` or `--help`, and their release with `-version` or `--version`.
- **Exit codes.** A wrong flag, and a read or a write that failed, exits with
  2. An error in the input still exits with 1 ([tools.md](tools.md)). A script
  that checks for 1 after a wrong flag needs a change.
- **Fewer public Go names.** Package `maat` has 43 public names instead of
  91: the API of [tools.md](tools.md), the names that DTX and YMXR use, and
  the types in their signatures. `Signature` and `Cost` are removed. A Go
  program that uses a removed name needs a change.

### go/v0.5.8, 2026-12-30

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.8>, built from the
commit tagged `go/v0.5.8`.

MAAT_rows.S can be smaller for a table without the added match, a token of
version 5 ([decoders.md](decoders.md)). At a `MAAT_ADDED` of 0 the reader is
278 to 526 bytes smaller, and the cycles of the other tokens are the same.
`maat -noadded` packs such a table.

`-noaddedN` is for a program that has the reader for one table
([tools.md](tools.md)). N is the difference between the two readers in bytes.
If the file has the token, the packer packs the table twice more without it,
and keeps the file that is smaller together with its state and its reader.

The options in the API are `NoAdded` and `Shorter` in Go and C#, and
`withAdded` and `withShorter` in Java. The constructor of `RowPacker.Options`
in Java has two more parameters. `RowFile.Added` in Go, and `added` of
`RowDecoder` in Java and C#, report whether a file has the token. Without the
options the files are those of 0.5.7.

### go/v0.5.7, 2026-12-27

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.7>, built from the
commit tagged `go/v0.5.7`.

The decoders have the code of 0.5.6, and without the new flags the tools
write the same files.

- **A shorter longest call.** With `-extra10` the streams of a table are at
  most 1% longer, and the packer makes the longest call of `MAAT_rows_next`
  shorter. For the tables of 27 tunes of YMXR at `-k1 -f32` that is 17% on
  average and at most 34%, in files that are 0.7% larger on average. The tool
  needs about 6% more processor time ([tools.md](tools.md)).
- **The cycles of the caller.** `-busyN,N,...` is the cycles of the caller in
  each row. The packer then selects the order of the columns too, so that a
  long refill is in a row with few other cycles. The report has the longest
  row and the order. `-wW` is the bytes of a value.
- **The API** has these options as `Extra`, `Busy` and `Width`, and the result
  has `Longest` and `Order`. The constructor of `RowPacker.Options` in Java
  has three more parameters.
- **Damaged tables.** `dmaat` could need a long time for a table whose loop
  has another length in a stream than in the header, 23 s for a file of 36
  bytes. It reads that file in 0.1 s now.

### go/v0.5.6, 2026-12-27

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.6>, built from the
commit tagged `go/v0.5.6`.

The decoders have the code of 0.5.5. The tools write the same files, except
in the two cases of the packer below.

- **`dmaat` reports more broken files.** A file of versions 1 to 4 with a
  wrong token where the output ends, and a table with a loop that is cut off
  behind the last row, had an exit code of 0 ([SPEC.md](SPEC.md) 5 and 9.6).
- **The packer at a loop point.** With `-f`, `-d1` and a loop longer than the
  ring, a few inputs were an error: 1 of 1,145 random ones. With `-p` and
  `-t`, a refill in which a pass ends with the loop token could read one token
  more than the cap.
- **Large sizes.** `maat -f` packs 3.8 MB of data that does not compress,
  which was an error. A number, a table or an output that is too large is an
  error with a message.
- **The Java tools** return 1 where they cannot write their output. In a pipe
  or on a full disk they returned 0.
- **SPEC.md** has the rules that a second implementation needs, among them the
  range of each field, where a call closes, and the cap of a refill in which a
  pass ends.
- **README.md** compares version 5 with version 3: at the same unit version 3
  needs 0.2 to 2.6% less memory, and a play call costs 41 to 52% more cycles.
  The steps have rmac, and the command that allows the tools on macOS.
- **The headers of the 68000 readers** have the registers that a call
  changes, and the versions that a build reads.

### go/v0.5.5, 2026-12-25

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.5>, built from the
commit tagged `go/v0.5.5`.

The tools write the files of 0.5.4, and the decoders have the same code.

- **Each zip has the licence**, `LICENSE.txt`, with the notice of the Go
  runtime at its end. LICENSE now lists each source file, also those of
  versions 4 and 5: the packers are under the BSD 3-Clause License, and a
  program can use the decoders freely if its documentation mentions MAAT.
- **A build of `MAAT_rows.S` for refills of 32 bytes** does not read each
  file for 16. The ring of such a file must be a multiple of 32 bytes, from
  64 on. With a ring of 32 the rows are wrong, and with one of 48 or 80 the
  program crashes. Without `-f` the packer uses 16, so a table for that build
  needs `-f32` at k = 1, or `-f16` at k = 2. The documents and the help text
  of `maat` now have this rule, and the refill in bytes
  ([decoders.md](decoders.md)).
- **README.md** begins with a graph of ten tunes in YMXR, packed with ST4 and
  with versions 1, 3, 4 and 5. A table lists the versions with their flag,
  their decoder and its size.

### go/v0.5.4, 2026-12-23

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.4>, built from the
commit tagged `go/v0.5.4`.

- **`MAAT_rows.S` has a build with two rings a page**, `MAAT_STRIDE` = 128,
  for files with a ring of at most 128 bytes. Its state is smaller, and the
  code is 60 bytes larger at k = 1 and 58 at k = 2. At values of 1 byte and a
  refill of 32, in bytes:

  | columns | ring | D | one ring a page | two |
  |---:|---:|---:|---:|---:|
  | 13 | 96 | 3 | 3,438 | 2,150 |
  | 26 | 96 | 4 | 6,766 | 4,234 |
  | 40 | 96 | 3 | 10,350 | 6,408 |
  | 26 | 64 | 3 | 6,734 | 3,598 |

- **`maat -cC -pairs` packs for it**: the packer has the cycles of that build
  at a ring of at most 128 bytes, and the bytes of the state in the price of
  each ring length, where they count twice ([tools.md](tools.md)). `Pairs` is
  the option of the API, and `maat.RowStateBytes` returns the size of a
  state. Nine tunes of YMXR of 13 to 29 columns, each file with its state,
  and the mean cycles of a row:

  | | k = 1 | k = 2 |
  |---|---:|---:|
  | without `-pairs` | 158,151 bytes, 317 cycles | 167,122 bytes, 272 cycles |
  | with `-pairs` | 148,369 bytes, 322 cycles | 158,236 bytes, 276 cycles |

  Four of the nine have two rings a page, and 7 to 27% less in total each. The
  file of each of the other five is the same.
- From two columns on, a state for two rings a page needs at most the bytes of
  one ring a page at the same ring up to a D of 11. Some tables with a D of 12
  to 24 need more, and so does one column.
- The same file with a ring of 96 bytes plays at 2.6 to 11.8 cycles a row
  more with two rings a page, 5.2 on average over the nine tunes, and the
  start costs 3,346 to 7,602 cycles more.
- In Java the records `RowPacker.Options` and `RowPacker.Result` have one
  component more, `pairs` and `stride`. A call of `new RowPacker.Options` with
  `false` for it packs the files of `go/v0.5.3`.
- The format, the files without `-pairs`, and the bytes of `MAAT_rows.S`
  without `MAAT_STRIDE` are those of `go/v0.5.3`.

### go/v0.5.3, 2026-12-23

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.3>, built from the
commit tagged `go/v0.5.3`.

- **The state of `MAAT_rows.S` is smaller** at a ring of fewer than 256
  bytes. Each ring is on a boundary of 256, and the state of a column is in
  the free bytes behind a ring where it fits. At values of 1 byte and a
  refill of 32, by the rule of each release, in bytes:

  | columns | ring | D | state, `go/v0.5.2` | state |
  |---:|---:|---:|---:|---:|
  | 14 | 192 | 3 | 4,562 | 3,790 |
  | 26 | 192 | 4 | 8,394 | 6,862 |
  | 40 | 192 | 3 | 12,482 | 10,446 |
  | 26 | 256 | 3 | 8,250 | 8,156 |

- **The size of a state has another rule**, in [decoders.md](decoders.md).
  At a D of up to 6, the rule of `go/v0.5.2` is still enough for up to 42
  columns, and up to 854 bytes too small for a larger table.
- A call costs the same cycles in a table with fewer columns than a refill
  has rows. With as many columns or more, one call in each refill costs 4
  cycles more. The start of a table of 26 columns costs 39,120 cycles, and
  35,486 in `go/v0.5.2`.
- The decoder is 70 bytes larger at k = 1 and 64 at k = 2: 2,290 and 1,776
  bytes at a refill of 32.
- The packers, the format, the files, the calls of `MAAT_rows.S` and the
  other 68000 decoders are those of `go/v0.5.2`.

### go/v0.5.2, 2026-12-23

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.2>, built from the
commit tagged `go/v0.5.2`.

- **The Go packer of version 5 needs half the memory**, in the same time,
  and writes the bytes of `go/v0.5.1`: `maat -cC`, and `maat.PackRows` in
  the API. At k = 1 and a refill of 32 bytes, on four processors, in MB of
  1,048,576 bytes:

  | rows | columns | MB, `go/v0.5.1` | MB |
  |---:|---:|---:|---:|
  | 9,903 | 26 | 85 | 40 |
  | 12,800 | 24 | 124 | 49 |
  | 98,304 | 29 | 764 | 361 |

- **`maat.RowPacking` packs the same file in rounds of jobs**, for a
  caller that runs the jobs in several programs. The jobs of a round are
  independent. A program reads the state of the packing as bytes and
  returns the output of a job as bytes. Both have a checksum: a damaged
  one, and the output of another job, is an error that leaves the packing
  as it was. In WebAssembly, where a program has one processor, a page can
  run the jobs in its workers.
- The packers in Java and C#, the format, the readers, the 68000 decoders
  and the files of versions 1 to 4 are those of `go/v0.5.1`.

### go/v0.5.1, 2026-12-23

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.1>, built from the
commit tagged `go/v0.5.1`.

- **Packing version 5 needs less time and memory** in the three trees, and
  writes the bytes of `go/v0.5.0`: `maat -cC`, and in the API
  `maat.PackRows` in Go, `RowPacker.pack` in Java and `RowPacker.Pack` in
  C#. The longest table measured has 98,304 rows and 29 columns. At k = 1
  and a refill of F bytes, on ten processors, it needs these seconds, and
  this memory at most, in MB of 1,048,576 bytes:

  | tree | F | seconds, `go/v0.5.0` | seconds | MB, `go/v0.5.0` | MB |
  |---|---:|---:|---:|---:|---:|
  | Go, as in the zips | 16 | 790 | 40 | 6,695 | 1,238 |
  | Java | 32 | 438 | 16 | 5,831 | 3,931 |
  | C# | 32 | 441 | 29 | 7,010 | 1,777 |

- **The packers plan several columns at the same time**: one a processor in
  Go and Java, four in C#. On one processor the Go and Java packers plan
  one column after another, to the same bytes.
- **In WebAssembly the Go packer has one processor and 4 GB of memory at
  most.** At k = 1 and a refill of 32 bytes `go/v0.5.0` runs out of memory
  there on a table of 12,800 rows and 24 columns. This release packs it in
  59 seconds under Node, and the longest table above in 459 seconds and
  1,051 MB.
- The format, the readers, the 68000 decoders and the files of versions 1
  to 4 are those of `go/v0.5.0`.

### go/v0.5.0, 2026-12-22

<https://github.com/odipar/MAAT/releases/tag/go/v0.5.0>, built from the
commit tagged `go/v0.5.0`.

- **Format version 5, the columns of a table** (SPEC.md 9): a file of up to
  256 columns of one length, a stream each, at k = 1 or 2, decoded through
  a ring of 32 to 256 bytes a column in refills of 16 or 32 bytes. A stream
  with a loop point ends in a go to, so a caller plays a loop without
  saving registers. The readers of `go/v0.4.0` reject a file of version 5;
  `dmaat` and the readers of the three trees read versions 1 to 5.
- **68k/MAAT_rows.S reads version 5, a row a call** (decoders.md), in 1454
  to 2220 bytes of code. A call returns the address of the row and refills
  the ring of one column. A refill inside one token is a path without a
  loop or a test of the kind of the token. On the twelve tunes of
  [performance.md](https://github.com/odipar/DTX/blob/main/doc/performance.md)
  in odipar/DTX, sixteen columns each, a row at k = 1 costs 256 cycles on
  the mean through DTX7, which reads version 5, and 642 through DTX6, which
  reads version 4, from 18.4% fewer bytes of file. The costliest row of a
  tune is 1612 cycles against 1569, on the mean of the twelve.
- **`maat -cC` writes version 5** from C columns, one after another. The
  refill is 16 bytes, or `-fF`, and without `-m` the packer selects the
  ring length. A token costs 160 times its bytes plus its cycles on
  MAAT_rows.S, and k is 1 without `-k`. The three trees write the same
  bytes. In the API, `maat.PackRows` in Go, `RowPacker.pack` in Java and
  `RowPacker.Pack` in C# pack the columns of a table.
- The other versions are written and read as by `go/v0.4.0`, to the same
  bytes.

### go/v0.4.0, 2026-12-21

<https://github.com/odipar/MAAT/releases/tag/go/v0.4.0>, built from the
commit tagged `go/v0.4.0`.

- **Format version 4, the jump form** (SPEC.md 3.9): version 3 in which
  the control byte of a match, copy or repeat is minus twice its units,
  the distance a 68000 decoder jumps into its ladder of moves, and a
  one-byte offset counts bytes. Two tokens use codes the jump form leaves
  unused: the repeat of the unit before the write position at every k,
  and the literal match, one literal unit and then a match. The readers
  of `go/v0.3.0` reject a file of version 4; the readers of this release,
  in the Go, Java and C# trees and `dmaat`, read versions 1 to 4.
- **68k/MAAT_fast.S decodes version 4** at k = 1, 2 and 4 through a ring
  of at most 256 bytes on a boundary of 256, in calls of at most 32 units
  at k = 1 and 16 at k = 2 and 4 (decoders.md). At k = 2, a ring of 256
  bytes and 30 rows a refill, the 177 live columns of the eleven tunes of
  issue #7 decode at 12.57 cycles an output byte, 36.7% fewer than
  version 3 under MAAT_wrap.S, from 5.8% fewer stream bytes.
- **`maat -fF` writes version 4** for MAAT_fast.S, refilled F units a
  call through a ring of the reach, at most 256 bytes: a parse that
  prices each token at 128 times its bytes plus its cycles on the
  decoder, in four passes, each planned with the calls the pass before
  found. The three trees write the same bytes. In the API,
  `maat.JumpOptions(unit, ring, refill)` in Go, `MaatPacker.Options.jump`
  in Java and `MaatPacker.Options.Jump` in C# return these options;
  `Version`, `Weight`, `Refill`, `Ring`, `Passes`, `Near`, `Longest` and
  `LongestRun` set them one at a time, and with all eight at 0 the packer
  writes the bytes of `go/v0.3.0`.
- **The defaults are k = 2 and a ring of 256 bytes.** Without `-k` and
  `-m`, `maat` in the three trees packs at k = 2 and a reach of 256/K
  units, where it packed at k = 1 and a reach of 32768/K. MAAT.S,
  MAAT_wrap.S and MAAT_ring.S build at a `MAAT_UNIT` of 2 where it is not
  set, and MAAT_fast.S at k = 2 and a ring of 256 bytes.

### go/v0.3.0, 2026-12-07

<https://github.com/odipar/MAAT/releases/tag/go/v0.3.0>, built from the
commit tagged `go/v0.3.0`.

- **Format version 3: a call that is the last token of a span does not
  open a frame.** It goes on in the frame of the call around it, which
  gets the end of its span, so the stream goes on behind the call around
  it once its span ends (SPEC.md 3.5). D counts frames, and is at most the
  D of the stream at version 2. The decoders of `go/v0.2.1` reject a file
  of version 3; a decoder of this release reads versions 1, 2 and 3.
- **A frame a call changes goes on at most 32,767 bytes past the end of
  its span** (SPEC.md 3.5, error 9). Where a stream at the depth asked
  breaks this, the packer packs it again at a D of 1, as version 1.
- **The 68000 decoders share a frame at the end of a span.** Above a
  `MAAT_DEPTH` of 1 a call token that is the last of a span adds to the
  word on top of the stack where it pushed two words, in 62 cycles against
  68 for a push, and the end of its span pops one frame where it popped
  two. A call inside a call costs 8 cycles more to open and one outside a
  call 2 more, by the 68000's timing tables. A build of a `MAAT_DEPTH`
  above 1 is 28 bytes longer than one of 1, and MAAT.S and MAAT_ring.S 30;
  a build of 1 assembles to the bytes of `go/v0.2.1`. A build above 1 has
  the signature of version 3 and reads a file of version 2 as version 3.
- **The packer writes version 3** where a span contains a call, with D
  the most frames open at once; `-dD` sets the most calls open at once.

### go/v0.2.1, 2026-12-07

<https://github.com/odipar/MAAT/releases/tag/go/v0.2.1>, built from the
commit tagged `go/v0.2.1`.

- **An open call is 4 bytes on the stack of a 68000 decoder, where it was
  8.** Above a `MAAT_DEPTH` of 1 a call token pushes two words: how far
  past the position behind the call the span around it ends, 0 to 251 or
  -1 outside a call, and how far that position is past the end of the
  call's span, 4 to 32766. The end of the span adds them back. A caller
  reserves `MAAT_DEPTH`*4 bytes, and outside a call `a4` is 0 after
  `MAAT_init` and below `a0` after a call closes (decoders.md).
- **A call costs 14 cycles more to open and 4 more to close**, 16 more to
  open outside a call, by the 68000's timing tables. A build of a
  `MAAT_DEPTH` above 1 is 12 bytes longer than one of 1, and MAAT.S 14; a
  build of 1 assembles to the bytes of `go/v0.2.0`.
- The file format, the packer and the tools are those of `go/v0.2.0`.

### go/v0.2.0, 2026-12-06

<https://github.com/odipar/MAAT/releases/tag/go/v0.2.0>, built from the
commit tagged `go/v0.2.0`.

- **Format version 2: calls inside a call.** A span may contain calls, at
  most D open at once, and the header records D at bytes 18 and 19
  (SPEC.md 3.5). A file whose calls are 1 deep is written as version 1, so
  the decoders of earlier releases read it; a decoder of this release
  reads both versions.
- **The packer nests calls 6 deep by default.** `-dD` sets D, and `-d1`
  packs as `go/v0.1.3` did. At a D above 1 a call is tried at the 64 latest
  tokens. On the twelve tunes of DTX's research at a ring of 96 under a cap
  of 3, the streams are 71,716 bytes at the default against 88,208 at
  `-d1`.
- **The 68000 decoders keep a stack of open calls.** Assembled with
  `MAAT_DEPTH` above 1, `a5` is the top of a stack of 8 bytes a call that
  the caller reserves; each build is the size of its build at a depth of
  1, and a build of `MAAT_DEPTH` 1 is the one of `go/v0.1.3`
  (decoders.md).
- **No call is open at a rewind point at version 2** (SPEC.md 7), so a
  caller of `MAAT_wrap.S` saves the registers at a rewind as before.

### go/v0.1.3, 2026-12-05

<https://github.com/odipar/MAAT/releases/tag/go/v0.1.3>, built from the
commit tagged `go/v0.1.3`.

- **The ring decoders keep N in `d0`.** `MAAT_ring.S` and `MAAT_wrap.S`
  keep N in the upper word of `d0`, beside `-ring_start.low`, and the
  source in `d2.w` alone (decoders.md, The state). A match with a one-byte
  offset loads it into `d2` with no move after, 4 cycles less, and a far
  match branches once in place of twice, 8 less.
- **`MAAT_wrap.S` reaches its ladder with a short branch.** The ladder
  for 17 units or more is within a `bcc.s` of the segment, 4 cycles less a
  segment. On the capped setups of `test_maat_wrap.py` a call costs 1.5,
  1.7 and 1.3 per cent fewer cycles on the mean at units of 1, 2 and 4,
  and the decoder is 308, 292 and 300 bytes against 314, 296 and 304.
  `MAAT_ring.S` is 354, 342 and 350 bytes against 360, 346 and 354.
- **The packers are `go/v0.1.2`'s.** A file packed by either release is
  the same.

### go/v0.1.2, 2026-12-05

<https://github.com/odipar/MAAT/releases/tag/go/v0.1.2>, built from the
commit tagged `go/v0.1.2`.

- **A cap costs about a pack without it where the stream keeps it
  (R2.5).** Under a cap the packer parses without the cap first, and writes
  that stream where every refill of its first pass reads at most the cap
  of tokens. The program under the cap, whose work grows with the cap,
  runs only where a refill reads more. In the three trees.
- **A stream can differ from `go/v0.1.1`'s under a cap.** Where two
  parses under the cap are the fewest bytes, the parse without the cap can
  be the other one; the size is the same.

### go/v0.1.1, 2026-12-04

<https://github.com/odipar/MAAT/releases/tag/go/v0.1.1>, built from the
commit tagged `go/v0.1.1`. The first release with executables.

- **The C# tree.** `csharp/` packs and unpacks every input to the bytes of
  the Java tree, and CSharpParityTest compares the two under the flags of
  GoParityTest (R4.2).
- **Packing is as it was.** The Java tree, the Go tree and the 68000
  decoders are those of `go/v0.1.0`, so a file packed by either release is
  the same.

### go/v0.1.0, 2026-12-04

The Go module, tagged without executables: the packer, the decoder and
the two commands of the Java tree in Go (R4.1).
