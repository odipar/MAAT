# The 68000 decoders

Three decoders of versions 1 to 3, each built for one unit size with
`MAAT_UNIT`, 2 where it is not set, and for at most `MAAT_DEPTH` frames
open at once, 1 where it is not set; MAAT_fast.S, the decoder of version
4; and MAAT_rows.S, the reader of version 5 (the last two sections). Each
file defines its contract and its assumptions; this document covers what
they share and which one a caller uses. The format they read is
[SPEC.md](SPEC.md).

A build of `MAAT_DEPTH` 1 reads files of version 1, where a span does not
contain a call. A build of a `MAAT_DEPTH` above 1 reads files of the three
versions whose D is at most `MAAT_DEPTH`, and reads a file of version 2 as
version 3 (SPEC.md 8). A file of version 3 needs a build above 1 at a D of
1 too, since its spans may contain calls; the packer's default D is 6. The
code is the same at every `MAAT_DEPTH` above 1, so the build at 6 is the
size of any of them.

| decoder | `MAAT_DEPTH` | k = 1 | k = 2 | k = 4 | calls |
|---|---:|---:|---:|---:|---|
| [MAAT.S](../68k/MAAT.S) | 1 | 304 B | 284 B | 292 B | `MAAT_init`, `MAAT_decompress`, `MAAT_resume` |
| [MAAT.S](../68k/MAAT.S) | 6 | 334 B | 314 B | 322 B | `MAAT_init`, `MAAT_decompress`, `MAAT_resume` |
| [MAAT_wrap.S](../68k/MAAT_wrap.S) | 1 | 308 B | 292 B | 300 B | `MAAT_init`, `MAAT_resume` |
| [MAAT_wrap.S](../68k/MAAT_wrap.S) | 6 | 336 B | 320 B | 328 B | `MAAT_init`, `MAAT_resume` |
| [MAAT_ring.S](../68k/MAAT_ring.S) | 1 | 354 B | 342 B | 350 B | `MAAT_init`, `MAAT_resume` |
| [MAAT_ring.S](../68k/MAAT_ring.S) | 6 | 384 B | 372 B | 380 B | `MAAT_init`, `MAAT_resume` |

The sources have the syntax of rmac. For another assembler, assemble the
decoder with rmac and include the binary.

ConsistencyTest assembles each with rmac and reads the table back. A
build of a `MAAT_DEPTH` above 1 is 28 bytes longer than the build of 1, 30
for MAAT.S and MAAT_ring.S: a call computes and pushes two words where it
sets one register, a call that is the last token of a span adds to the
word on top instead, a close adds two words where it sets two registers,
and `MAAT_init` leaves `a5` as the caller passes it.

## Which one

MAAT.S decodes into one buffer, in one call or by stopping and resuming.
The other two decode through a ring. MAAT_wrap.S is for a caller that
counts its calls and wraps the write pointer itself, as a DTX reader does:
it reads a token only where its budget is left, so a stream packed with a
cap reads at most the cap a refill of a period. MAAT_ring.S stops each call
at the ring's end, for callers with calls of any size, and reads the next
token as soon as the one in hand ends, so `d1.w` = 0 after a call means
done. A file of version 4 needs MAAT_fast.S. For the rows of a table of
bytes, words or longs MAAT_rows.S reads version 5: it has the calls of
the columns, their rings and their streams in one routine.

Every build decodes every token, copies and calls among them, and the code
is the same in ROM or RAM.

## The state

Eight registers, in the order a DTX reader moves them with
`movem.l d0-d2/a0-a2/a4-a5`:

| register | contents |
|---|---|
| `a0` | the next byte of the stream |
| `a1` | the write pointer |
| `a2` | the stream source of a literal run or a copy |
| `a4` | where the span of the innermost frame ends; outside a call 0, or at a `MAAT_DEPTH` above 1 an address below `a0` |
| `a5` | at `MAAT_DEPTH` 1, where the stream goes on behind the call; above 1, the top of the stack of frames |
| `d0.l` | N in the upper word and `-ring_start.low` in the lower, in the ring decoders |
| `d1.w` | the units left of the token in hand |
| `d2.w` | the source: `-offset` bytes back from `a1` where negative, `a2` where 0 |

A match keeps its offset rather than an address, so the source is `a1`
plus `d2.w`, back in the ring by N where that is before its first byte. A
rewind restores every register but `a1`, and a token in hand at the rewind
point decodes against the ring where `a1` is then. The ring's place in
memory is `d0`, written by `MAAT_init`, so the code does not move with the
ring.

Only `d6`, `d7` and `a6` survive a call, and in MAAT.S `d0` too. `d3.w` is
the budget in units on the way in.

At a `MAAT_DEPTH` above 1 the frames are a stack in memory, 4 bytes a
call, that grows down. The caller reserves `MAAT_DEPTH`*4 bytes for a
decoder, at an even address, and passes the address just past them in `a5`
to `MAAT_init`, which sets `a4` to 0 and leaves `a5` as it is. The caller
keeps the bytes between calls, as it keeps the registers.

## A call, step by step

A call copies segments: the fewer of the units left of the token in hand
and of the budget, cut where a match's source reaches the ring's end.
Sixteen moves of one unit end each of two ladders: a segment of at most 16
units jumps into the first and falls into the epilogue, and a longer one
runs the second, which counts passes of 16.

A token is one control byte, read with `move.b`, and its operands. At k = 2
and k = 4 a word operand is on an even byte and read with one `move.w`; at
k = 1 its high byte goes through the stack. At `MAAT_DEPTH` 1 a call token
saves the stream position in `a5`, points `a0` at the span and sets `a4` to
its end; the read of the next token compares `a0` with `a4` and returns to
`a5` there, with `a4` set to 0.

Above a `MAAT_DEPTH` of 1 a call token pushes two words onto the stack at
`a5`. The first is how far past the position behind the token the span of
the call around it ends: the token is inside that span, of 255 bytes at
most, so 1 to 251, and -1 outside a call. The second is how far the
position behind the token is past the end of the span it calls: that span
ends at or before the token, so 4 to 32766. Where the span around it ends
at the position behind the token, the token is the last of that span: in
place of a push it adds the second to the word on top of the stack, and
the call around it goes on in the same frame (SPEC.md 3.5). Either way the
token then points `a0` at the span and `a4` at its end, as at 1. Where the
read of a token finds `a0` equal to `a4`, it adds the first word it pops
to `a0`, which is the end of the span there, sets `a4` to `a0` plus the
second, and compares again. Outside a call `a4` is then one byte below the
position behind the outermost call, an address `a0` has passed, so the
compare fails until the next call.

A build of `MAAT_DEPTH` 1 assembles to the bytes of the decoders of
version 1, at the same cycles. Above 1, a call token computes two words
and pushes them where it moves one register at 1, and a close pops two
words and compares again where it moves two registers at 1.

The end code and the loop token step `a0` back four bytes, so the next read
reads them again: the end code ends the call, and the loop token arms a
match of 65535 units at its offset.

## The rewind

A loop longer than the reach is replayed by the caller, and no decoder has
code for it: where the output reaches the rewind point, the caller saves
`d0-d2/a0/a2/a4-a5`; where it reaches O, the caller restores them, every
pass. A DTX reader does this with the mark that splits a refill.

At versions 2 and 3 no call is open where the output reaches R (SPEC.md
7).
MAAT_wrap.S reads a token only where its budget is left, so after a
`MAAT_resume` that ends at R it is outside a call with the stack
empty, and the registers are the whole state there. At version 1 a call may
be open at R, and a file of version 1 that rewinds with a call open there
needs a build of MAAT_wrap.S at `MAAT_DEPTH` 1.

MAAT.S and MAAT_ring.S read the next token as soon as the one in hand
ends, so a `MAAT_resume` that ends at R has read the token after R, and
where that is a call token, its call is open. Above a `MAAT_DEPTH` of 1 the
caller saves the bytes from `a5` up to the `a5` it passed to `MAAT_init`
with the registers, `MAAT_DEPTH`*4 bytes at most, and restores them with
the registers. Files of every version rewind this way.

## MAAT_fast.S, version 4

MAAT_fast.S decodes files of version 4, the jump form of SPEC.md 3.9,
through a ring of N bytes that begins on a boundary of 256: `MAAT_ALIGNED`
N, a multiple of the unit size and at most 256, and 256 where it is not
set. It keeps the frames in memory, so `MAAT_DEPTH` is above 1, and 6
where it is not set. The table is the build at a ring of 256 bytes.

| decoder | `MAAT_DEPTH` | k = 1 | k = 2 | k = 4 | calls |
|---|---:|---:|---:|---:|---|
| [MAAT_fast.S](../68k/MAAT_fast.S) | 6 | 1024 B | 746 B | 750 B | `MAAT_init`, `MAAT_resume` |

A control byte of a match, a copy or a repeat is minus twice its units:
the decoder adds it to the budget and jumps by it into a ladder of moves.
An offset byte is added to the low byte of `a1`, and a carry marks a
source in the ring. [proto/README.md](../proto/README.md) compares its
cycles with those of MAAT_wrap.S.

The caller's part is that of MAAT_wrap.S, with these differences:

- A budget is 1 to `MAAT_RUNG` units: 32 at k = 1, and 16 at k = 2 and
  4.
- `d3.w` is twice the units of the budget on the way in. At the return it
  is 0, or minus twice the units of the token in hand. A value above 0 is
  the end of the stream: twice the units of the budget that are not written.
- Where a call would write past the ring's last byte, the caller splits
  it there and sets `a1` back to the ring's first byte between the two
  calls. A ring that is a multiple of the refill ends where a refill ends,
  and the caller makes one call a refill.
- `MAAT_init` sets `d1`, `a2` and `a4`, and leaves `a0`, `a1` and `a5`
  as the caller passes them: the stream behind the header, the ring's
  first byte, and the address just past the stack of frames.

Four registers of the state differ:

| register | contents |
|---|---|
| `d0.l` | the stream source of a copy in hand, or the unit of a repeat |
| `d1.w` | minus twice the units of the token in hand |
| `d2.w` | minus the offset in bytes of a match in hand; 0 for a copy |
| `a2` | the path the next call enters |

`a0`, `a1`, `a4` and `a5` are as in MAAT_wrap.S, and the caller moves the
eight with `movem.l d0-d2/a0-a2/a4-a5`. Only `d6`, `d7` and `a6` survive a
call.

A token that ends where the budget ends reads the next token before the
return. Where that is a call token, the read sets `a0` back to it and
returns, and the next call reads it again. No call is open where the
output reaches R (SPEC.md 7), so the stack of frames is empty there, and
the caller saves `d0-d2/a0/a2/a4-a5` at R and restores them at O, every
pass, as for MAAT_wrap.S.

## MAAT_rows.S, version 5

MAAT_rows.S reads files of version 5, the columns of a table (SPEC.md 9).
A call returns one row, and refills the ring of one column. Five symbols
set the build:

| symbol | values | where it is not set |
|---|---|---:|
| `MAAT_UNIT` | k, 1 or 2 | 1 |
| `MAAT_REFILL` | the bytes of a refill, 16 or 32 | 16 |
| `MAAT_WIDTH` | the bytes of a value, 1, 2 or 4 | 1 |
| `MAAT_STRIDE` | the bytes from one ring to the next, 256 for one ring a page and 128 for two | 256 |
| `MAAT_ADDED` | 1 for a reader with the added match, and 0 for one without it | 1 |

The ring length N, the columns and D are fields of the file. One build reads
files with any number of columns and any D, and with a ring of up to
`MAAT_STRIDE` bytes: the reader does not check N.

The refill is F of the file's header. A build of 16 reads a file of F = 32
too, at other cycles. A build of 32 reads a file of F = 16 only where N is a
multiple of 32, from 64 on. At any other N its rows are wrong, or the program
crashes. A table for the build of 32 is therefore packed with `-f32`, or with
`-f16` at k = 2 ([tools.md](tools.md)).

At a `MAAT_ADDED` of 0 the reader does not have the code of the added match
(SPEC.md 9). It plays the files without that token: those of `-noadded`, and
any other for which `RowFile.Added` reports false. At a token of that kind its
rows are wrong, or the program crashes. The cycles of the other tokens are the
same.

| reader | `MAAT_REFILL` | `MAAT_STRIDE` | k = 1 | k = 2 | k = 1, without the added match | k = 2, without it | calls |
|---|---:|---:|---:|---:|---:|---:|---|
| [MAAT_rows.S](../68k/MAAT_rows.S) | 16 | 256 | 1874 B | 1518 B | 1500 B | 1240 B | `MAAT_rows_init`, `MAAT_rows_next`, `MAAT_rows_seek` |
| [MAAT_rows.S](../68k/MAAT_rows.S) | 32 | 256 | 2290 B | 1776 B | 1772 B | 1400 B | `MAAT_rows_init`, `MAAT_rows_next`, `MAAT_rows_seek` |
| [MAAT_rows.S](../68k/MAAT_rows.S) | 16 | 128 | 1934 B | 1576 B | 1552 B | 1290 B | `MAAT_rows_init`, `MAAT_rows_next`, `MAAT_rows_seek` |
| [MAAT_rows.S](../68k/MAAT_rows.S) | 32 | 128 | 2350 B | 1834 B | 1824 B | 1450 B | `MAAT_rows_init`, `MAAT_rows_next`, `MAAT_rows_seek` |

A build is the same size at each `MAAT_WIDTH`.

| call | in | effect |
|---|---|---|
| `MAAT_rows_init` | `a1` the file, on an even address | starts each column, and writes the first refill of each ring |
| `MAAT_rows_next` | | steps to the next row, row 0 at the first call, and returns the address of the value of column 0 in `a1` |
| `MAAT_rows_seek` | `d0.l` a row | starts each column again and steps to that row, and returns `a1` as `MAAT_rows_next` does |

`a6` is the address of the state at each call. The value of column j is at
`a1` + `MAAT_STRIDE`·j until the next call, and the long at `a6` + 8 is the
address `a1` returned. `d6`, `d7` and `a6` survive a call. The code is PC
relative and is not written, so it may be in ROM.

### The turns

A period is P rows, the bytes of a refill over those of a value. Each
column has one turn in a period, and the turn writes the refill of the
next period. A table of at most P columns has at most one turn a row, and
a larger one has two or more in some rows: 16 bytes a refill fit a table
of up to 16 bytes a row, and 32 bytes one of up to 32. The turn of column j is
in row j + 1 of a period where C is below P, counted from 0, and otherwise in
row j·P/C, rounded down.

The state of a column begins with the address of the path of its token in
hand, so a turn is one jump: a refill inside one token runs a path without
a test of the token. A token is read where the one in hand has ended. The
second long is the address of the state of the next turn. Where C is above
P, C - P of the blocks begin with the address of a path that runs a second
turn in the row, before these two.

A stream with a loop point ends in a go to, which the turn reads as a
token, so a caller plays a loop by calling on. A caller of a table that
ends stops at its last row.

### The state

The state is on an even address. With one ring a page it has these parts:

| part | bytes | place |
|---|---|---|
| the fields | 16 | the start of the state |
| the rings | N each | on boundaries of 256, the first of them behind the fields |
| the turns behind the last column | I | before the first ring where they fit, otherwise behind the last one |
| a block for each column | 30 + 8D, and 4 more in C - P of them where C is above P | the first space with room for it, behind the block before: before the first ring, behind each ring, or behind the last one |

I is 4(P - C + 1) where C is below P, and 8 otherwise. A block has the
state of the column and its frames. A ring of N bytes has 256 - N bytes
behind it up to the next ring, and the blocks are there where they fit.
The state is at most

    16 + 256(C - 1) + N + max(254, I + S + b - 2)

bytes, with b the bytes of the largest block, and S those of one block where
b is at most 256 - N, and of all blocks otherwise. A table of 14 columns of
bytes at D = 3 and a refill of 16 bytes has a state of 3790 bytes with a
ring of 192 bytes, and 4420 with one of 256.

### Two rings a page

At a `MAAT_STRIDE` of 128 a ring has at most 128 bytes, and every second
ring is in the second half of a page. The first 30 bytes of a block, or 34,
are behind the ring of its column where N and they are at most 128 bytes.
Its frames, 8D bytes, are behind them where there is room for these as well.
The I bytes and the parts without room there are before the first ring, up
to the first part that does not fit, and behind the last ring from that part
on. The state is at most

    16 + 128C + max(254, O + m - 2)

bytes, with O the bytes of these parts, and m those of the largest one. A
table of 25 columns of bytes at D = 3, a refill of 32 bytes and a ring of 96
bytes has a state of 3878 bytes, and 6510 with one ring a page.

From two columns on, a table with a D of at most 11 needs at most the bytes
of one ring a page at the same N. Some tables with a D of 12 to 24 need
more. So does one column with a ring of at most 64 bytes: 398 bytes in place
of 334 at D = 0 and a ring of 64 bytes. With a longer ring one column needs
more only at a D of at most 14.

The offset byte of a match is added to the low byte of the write address. In
the first half of a page the carry marks a source in the ring, as with one
ring a page, and in the second half the overflow marks a source behind the
ring's first byte. This second test costs 8 cycles for most tokens.

test_maat_rows.py checks that every write is in these bytes, and that the
cycles of every table without a loop that it plays to its last row are those
the packer counts.
