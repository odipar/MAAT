# The 68000 decoders

Three decoders, each built for one unit size with `MAAT_UNIT`. Each file
defines its contract and its numbered assumptions; this document covers
what they share and which one a caller uses. The format they read
is [SPEC.md](SPEC.md).

| decoder | k = 1 | k = 2 | k = 4 | calls |
|---|---:|---:|---:|---|
| [MAAT.S](../68k/MAAT.S) | 304 B | 284 B | 292 B | `MAAT_init`, `MAAT_decompress`, `MAAT_resume` |
| [MAAT_wrap.S](../68k/MAAT_wrap.S) | 314 B | 296 B | 304 B | `MAAT_init`, `MAAT_resume` |
| [MAAT_ring.S](../68k/MAAT_ring.S) | 360 B | 346 B | 354 B | `MAAT_init`, `MAAT_resume` |

ConsistencyTest assembles each with rmac and reads the table back.

## Which one

MAAT.S decodes into one buffer, in one call or by stopping and resuming.
The other two decode through a ring. MAAT_wrap.S is for a caller that
counts its calls and wraps the write pointer itself, as a DTX reader does:
it reads a token only where its budget is left, so a stream packed with a
cap reads at most the cap a refill of a period. MAAT_ring.S stops each call
at the ring's end, for callers with calls of any size, and reads the next
token as soon as the one in hand ends, so `d1.w` = 0 after a call means
done.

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
| `a4` | where the span of a call ends, or 0 outside a call |
| `a5` | where the stream goes on behind a call |
| `d0.w` | `-ring_start.low`, in the ring decoders |
| `d1.w` | the units left of the token in hand |
| `d2.l` | N in the upper word, in the ring decoders; the source in the lower: `-offset` bytes back from `a1` where negative, `a2` where 0 |

A match keeps its offset rather than an address, so the source is `a1`
plus `d2.w`, back in the ring by N where that is before its first byte. A
rewind restores every register but `a1`, and a token in hand at the rewind
point decodes against the ring where `a1` is then. The ring's place in
memory is `d0` and `d2`, written by `MAAT_init`, so the code does not move
with the ring.

Only `d6`, `d7` and `a6` survive a call, and in MAAT.S `d0` too. `d3.w` is
the budget in units on the way in.

## A call, step by step

A call copies segments: the fewer of the units left of the token in hand
and of the budget, cut where a match's source reaches the ring's end.
Sixteen moves of one unit end each of two ladders: a segment of at most 16
units jumps into the first and falls into the epilogue, and a longer one
runs the second, which counts passes of 16.

A token is one control byte, read with `move.b`, and its operands. At k = 2
and k = 4 a word operand is on an even byte and read with one `move.w`; at
k = 1 its high byte goes through the stack. A call token saves the stream
position in `a5`, points `a0` at the span and sets `a4` to its end; the
read of the next token compares `a0` with `a4` and returns to `a5` there.
The end code and the loop token step `a0` back four bytes, so the next read
reads them again: the end code ends the call, and the loop token arms a
match of 65535 units at its offset.

## The rewind

A loop longer than the reach is replayed by the caller, and no decoder has
code for it: where the output reaches the rewind point, the caller saves
`d0-d2/a0/a2/a4-a5`; where it reaches O, the caller restores them, every
pass. A DTX reader does this with the mark that splits a refill.
