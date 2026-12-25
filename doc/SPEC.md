# MAAT format, versions 1 to 5

MAAT packs a sequence of units of k bytes, k being 1, 2 or 4, into one
stream of tokens. Every token is a whole number of bytes, and a decoder
reads one byte to learn the kind and the length of a token. This document
defines the file, the tokens, and the decoding of a stream, in terms an
implementer can check. Version 4 writes the tokens of version 3 in other
bytes, the jump form of 3.9, with two tokens more. Version 5 packs the
columns of a table, a stream each, and section 9 defines it: sections 2, 3
and 5 to 7 are of versions 1 to 4.

## 1. Terms

- **unit**: k bytes: a literal is one unit, and a match and a copy are a
  number of units. A length or an offset counts units unless this document
  says bytes.
- **output**: the units a stream decodes to, O bytes, a multiple of k.
- **ring**: the memory the output is written through, N bytes, a multiple
  of k. A match reads the ring.
- **reach**: M, the furthest a match reaches back, in units. A ring of
  M·k bytes or more decodes the stream.
- **token**: one operation of the stream, from its control byte to the
  first byte of the next token.
- **period** and **cap**: at most the cap of tokens begin in every period
  of P units of the first pass (section 6).
- **open call**: a call from its token to the read of the next token behind
  its span (3.5).
- **frame**: the two stream positions a decoder keeps for open calls: where
  a span ends and where the stream goes on behind it (3.5).
- **depth**: D, the most frames a decoder keeps at once.

## 2. The file

A file is a header of twenty bytes and the stream. Every field is
big-endian.

| offset | bytes | field |
|---:|---:|---|
| 0 | 4 | the signature: `M`, `A`, the version (section 8), and k |
| 4 | 4 | O, the output in bytes, a multiple of k above 0, at most `$7FFFFFFF` |
| 8 | 4 | the rewind point in bytes, a multiple of k below O, or `$FFFFFFFF` where the stream does not rewind |
| 12 | 2 | M, the reach in units, 1 to 32768/k |
| 14 | 2 | P, the period in units, or 0 for a stream without a cap |
| 16 | 2 | the cap, tokens a period, or 0 where P is 0 |
| 18 | 2 | D, the depth, 1 to 255, and 0 at version 1 |
| 20 | .. | the stream |

The stream runs to the end of the file. The stream begins at byte 20, a
multiple of 4, so a stream on a long boundary in memory has every even
byte of it on an even address.

A decoder keeps D frames at most (section 4), and a caller reserves room
for them from D.

## 3. Tokens

A token begins with its control byte, `c`. At k = 2 and k = 4 every token
is an even number of bytes and begins at an even byte of the stream.
Sections 3.1 to 3.8 define the bytes of versions 1 to 3, and 3.9 those of
version 4.

### 3.1 Literal run

At k = 1, `c` = `10nnnnnn`: n + 1 literal bytes follow, 1 to 64.

At k = 2 and k = 4, `c` = `$80` and one byte `n` follows, 1 to 255: n
literal units follow, n·k bytes. A control byte of `$81` to `$FF` is an
error at these units.

The decoder writes the literals in order. The next token begins behind the
last literal.

### 3.2 Repeat

At k = 1 only, `c` = `11nnnnnn`: the byte before the write position, n + 1
times, 1 to 64. This is the match of 3.3 at an offset of one unit.

### 3.3 Match

`c` = `0nnnnnnn` with n from 1 to 127, then one byte `b`.

- `b` from 1 to 255: a match of n units at an offset of 256 - b units.
- `b` = 0: a word `w` follows, hh then ll. Where `w` is `$8000` to `$FFFF`,
  a match of n units at an offset of 65536 - `w` bytes, a multiple of k.
  Where `w` is 1 to `$7FFF`, a copy of 3.4. A `w` of 0 is an error.

A match writes, n times, the unit that the offset reaches back from the
write position. A match longer than its offset reads units it writes.

### 3.4 Copy

The form `0nnnnnnn 00 w` with `w` from 1 to `$7FFF`: n units of the stream,
from the byte `w` bytes before the end of this token. The stream is read as
data, from that byte for n·k bytes; at k = 2 and k = 4 that byte is even.
The next token begins behind this one: a copy leaves the stream position
as it was.

### 3.5 Call

`c` = 0, then a byte `m` from 1 to 255, then a word `w` from 1 to `$7FFF`:
the m bytes of the stream from the byte `w` bytes before the end of this
token, the span, are read as tokens, and then the stream goes on behind
this token. The span is whole tokens, each a literal run, a repeat, a
match, a copy or a call. The span ends at or before the first byte of this
token, so every span of a call is earlier in the stream than the call.

A call opens where a decoder reads its token, and closes where the decoder
reads the next token behind the end of its span (section 4). So a call
whose last token ends where the output reaches R is open at R. A call in a
span opens while the call that reads the span is open, so calls nest. A
call opens a frame: where its span ends, and the position behind its token.
Where a call is the last token of a span, the position behind it is the end
of that span, and the call does not open a frame: the frame of the
innermost open call gets the end of the span of this call, and keeps the
position behind the token of that call, so the stream goes on there once
the span of this call ends. At most D frames are open at once. At versions
3 and 4 the position behind, in a frame a call changes this way, is at most
32,767 bytes past the end of the span.

A token of the span is decoded at the write position where the span reaches
it, so a match in a span reads the ring as it is then.

A stream at k = 1 with D = 1, of 14 bytes of output. The span of the call
at byte 9 ends with the call at byte 5, which goes on in the frame of the
call at 9:

| byte | what the decoder reads | frames, as the end of a span and where the stream goes on | output |
|---:|---|---|---|
| 0 | `81 41 42`, a literal run of 2 | none | `AB` |
| 3 | `02 FE`, a match of 2 at an offset of 2 | none | `ABAB` |
| 5 | `00 05 00 09`, a call of bytes 0 to 4 | 5, 9 | |
| 0 | the literal run | 5, 9 | `ABABAB` |
| 3 | the match | 5, 9 | `ABABABAB` |
| 5 | the end of a span: the frame closes, and the stream goes on at 9 | none | |
| 9 | `00 06 00 0A`, a call of bytes 3 to 8 | 9, 13 | |
| 3 | the match | 9, 13 | `ABABABABAB` |
| 5 | the call of bytes 0 to 4, the last token of the span: the frame gets its span's end | 5, 13 | |
| 0 | the literal run | 5, 13 | `ABABABABABAB` |
| 3 | the match | 5, 13 | `ABABABABABABAB` |
| 5 | the end of a span: the frame closes, and the stream goes on at 13 | none | |
| 13 | `00 00 00 00`, the end code | none | |

At version 2 the call at 5 opens a second frame, 5 and 9, inside the frame
9 and 13, and the stream needs a D of 2 (section 8).

### 3.6 End code

`c` = 0, `m` = 0 and `w` = 0: the output has ended. A decoder that reads
the end code reads it again at every read after, and its output ends there.

### 3.7 Loop token

`c` = 0, `m` = 0 and `w` from `$8000` to `$FFFF`: a match at an offset of
65536 - `w` bytes, a multiple of k and at most M·k, of 65535 units. After
those units a decoder reads this token again, so the match goes on without
an end.

### 3.8 The control byte, in one table

At versions 1 to 3:

| `c` | k = 1 | k = 2 or 4 |
|---|---|---|
| `$00` | call, loop token or end code (3.5 to 3.7) | the same |
| `$01` to `$7F` | match or copy of n = `c` units (3.3, 3.4) | the same |
| `$80` to `$BF` | literal run of `c` - `$7F` bytes (3.1) | `$80`: literal run of n units (3.1) |
| `$C0` to `$FF` | repeat of `c` - `$BF` bytes (3.2) | an error |

### 3.9 Version 4, the jump form

Version 4 writes the literal run, the match, the copy and the repeat in
the bytes below, adds a repeat at k = 2 and 4 and the literal match, and
writes the call, the loop token and the end code as 3.5 to 3.7 define
them. An offset of o units in one byte is `256 - k·o`, with o from 1 to
254/k: 254 at k = 1, 127 at k = 2 and 63 at k = 4.

| Token | Bytes | n |
|---|---|---|
| match of n units at an offset of o units | `256 - 2n`, then `256 - k·o` | 1 to 63 |
| match or copy of n units in the long form | `256 - 2n`, then 0 and the word `w` of 3.3 and 3.4 | 1 to 63 |
| repeat of n units at k = 2 or 4 | `256 - 2n`, then `$01` | 1 to 63 |
| repeat of n bytes at k = 1 | `2n - 1` | 1 to 48 |
| literal run of n units at k = 2 or 4 | `$01`, then `256 - 2n`, then the n·k bytes | 1 to 127 |
| literal run of n bytes at k = 1 | `2n + 95`, then the n bytes | 1 to 16 |
| literal match | `2n`, then `256 - k·o`, then the k bytes of a unit | 1 to 63 |

A repeat writes, n times, the unit before the write position: the match
of 3.3 at an offset of one unit. A literal match writes its unit, and
then n units as the match of 3.3 at an offset of o units from the write
position behind that unit. The next token begins behind the unit. A
literal match is one token: section 6 counts it once, and to section 4
its units are the unit, from the stream, and then the n units of the
match, from the ring.

The control byte at version 4:

| `c` | k = 1 | k = 2 or 4 |
|---|---|---|
| `$00` | call, loop token or end code (3.5 to 3.7) | the same |
| `$01` | repeat of 1 byte | literal run |
| odd, `$03` to `$5F` | repeat of (`c` + 1)/2 bytes | an error |
| odd, `$61` to `$7F` | literal run of (`c` + 1)/2 - 48 bytes | an error |
| even, `$02` to `$7E` | literal match of `c`/2 units | the same |
| `$80` | an error | the same |
| even, `$82` to `$FE` | match or copy of (256 - `c`)/2 units | match, copy or repeat of (256 - `c`)/2 units |
| odd, `$81` to `$FF` | an error | the same |

The byte behind a control byte of `$82` to `$FE` is 0 for the long form,
`$01` for a repeat at k = 2 or 4, or an offset in one byte; at k = 1 a
byte of `$01` is an error. The byte behind a control byte of `$01` at k =
2 or 4 is even and above 0. The byte behind a control byte of `$02` to
`$7E` is an offset in one byte.

## 4. Decoding

A decoder keeps the stream position, the write position, the units left
of the token in hand, the source of those units, and for each frame,
the innermost last, where a span ends and where the stream goes on behind
it.

The source is the ring at an offset, for a match, a repeat and the loop
token, or a position in the stream, for a literal run and a copy. A unit
from the ring is read at the write position less the offset; where that is
before the first byte of the ring, it is read N bytes further on. The write
position wraps to the first byte of the ring behind its last.

To decode u units, a decoder repeats until u units are written:

1. Where units of the token in hand are left, it writes the fewer of those
   and of the units still to write, from the source, and the source moves
   on by what it wrote.
2. Otherwise it reads the next token. First, while the stream position is
   the end of the span of the innermost frame, that frame closes and the
   stream position becomes the position behind it. A call opens a frame
   with its span and the position behind it, innermost, or, where the
   position behind it is the end of the span of the innermost frame, sets
   that frame's end of a span to its span's end (3.5); the decoder then
   reads the first token of the span.

A decoder reads a token only where units are still to write and the token
in hand has ended. So the tokens that u units read are the tokens that
begin in those units, the calls among them, and a loop token where the
units reach the end of a pass. A decoder may also read the next token as
soon as the token in hand ends; the output is the same.

## 5. What is an error

A file is an error where a field is outside its range of section 2, or
where a decoder of section 4 would:

1. read a control byte the unit and the version do not define (3.8,
   3.9), a `w` of 0 in a match, a `w` of 1 to `$7FFF` with `m` = 0, or a
   `w` of 0 or above `$7FFF` in a call;
2. read a token at an odd byte of the stream, or copy from an odd byte, at
   k = 2 or 4;
3. read a byte before the first byte of the stream or past its end, the
   bytes of a copy and of a span among them;
4. read a match at an offset beyond the ring, or before the first byte of
   the output, or of part of a unit;
5. read a call whose span ends behind the first byte of the call, a call
   that opens a frame while D frames are open, a loop token or the end code
   while a call is open, or a token that runs past the end of the span of
   the innermost frame;
6. read the end code, or a loop token, before the output has O bytes, a
   token that writes units behind O, or a token other than the end code or
   a loop token at O bytes;
7. read a loop token in a stream with a rewind point;
8. reach R with a call open, in a file of version 2, 3 or 4;
9. read a call that changes a frame to go on more than 32,767 bytes past
   the end of its span;
10. at version 4, read a byte behind a control byte that 3.9 does not
    define for it.

A literal run of no units is an error. A packer writes each match at an
offset of at most M units. The matches of a loop section are as section 7
defines. A decoder does not verify that a token ends at R, or that a match
behind R reaches back to R at the furthest.

## 6. The cap

Where P is above 0, the stream keeps a cap: in every period of P units of
the first pass, units j·P to j·P + P - 1, at most the cap of tokens begin,
calls counted, those in a span too, and a loop token counted in the period
where the pass ends.
A reader that refills a period at a time, and reads a token only where
units are still to write (section 4), reads at most the cap of tokens in a
refill of the first pass, and the end code besides where O is not a multiple
of P. A reader that reads the next token as soon as the one in hand ends
reads the tokens at the first unit of the next period too.

A pass replayed by rewind (section 7) begins at R, which may lie inside a
period, so a refill inside such a pass covers parts of two periods of the
first pass and reads at most twice the cap. A refill in which a pass ends
covers units before O and units from R on, each in up to two periods, and
reads at most four times the cap where the loop is P units or longer. A
shorter loop has more than one pass in a refill.

## 7. Loops

A stream loops in one of two ways, and a stream without either ends with
the end code at O.

**The loop token.** A loop of L units, from the loop point R to O, with L
at most M: the stream ends with the loop token at an offset of L·k bytes.
The output is the pass and then the loop section, units R to O, without
an end.

**The rewind.** A loop longer than M: the header records R·k, and the
stream ends with the end code. A caller saves the state of the decoder
where the output reaches R, the first time, and restores it every time the
output reaches the end of a pass, all but the write position. Every match
of a token that begins at or after R reaches back to R at the furthest,
and the tokens before R end at R, so every pass decodes the same units.

At versions 2 to 4 no call is open where the output reaches R: the token
that ends at R is outside every span, so the state a caller saves is the
registers of the decoder, and a decoder that keeps its frames in
memory leaves that memory as it is. A decoder that reads the next token as
soon as the one in hand ends (section 4) may have read a call behind R,
and its caller saves that call with the registers. At version 1 a call may
be open at R, and the caller saves it with the registers.

## 8. Versions

The version is the third byte of the signature, 1 to 5. Version 2 adds
calls in a span and D, at bytes 18 and 19, and every call opens a frame.
Version 3 is version 2 with a call that is the last token of a span in the
frame of the innermost open call (3.5). A file of version 1 has zero at
bytes 18 and 19, and its spans do not contain a call.

A frame a call changes does not change the output, so the three versions
decode a stream to the same bytes: version 3 opens fewer frames, and the D
of a file of version 3 is at most the D of the stream at version 2. A
decoder of version 3 reads files of the three versions, and reads a file
of version 2 as version 2 or as version 3, to the same output; as version
3, error 9 applies to it. A decoder of version 2 reads versions 1 and 2,
and a decoder of version 1 reads version 1 only.
For a decoder of version 3, a writer writes version 1 where a span does
not contain a call, and version 3 otherwise.

Version 4 is version 3 in the jump form of 3.9, with the repeat at k = 2
and 4 and the literal match. Bytes 18 and 19 are D, 1 to 255, as at
version 3, and a call that is the last token of a span is in the frame
of the innermost open call. A decoder of versions 1 to 3 reads a file of
version 4 as an error, and a writer writes version 4 for a decoder of
version 4.

Version 5 is a table of columns, with other fields in the header and other
tokens (section 9). A decoder of versions 1 to 4 reads a file of version 5
as an error. A file of a version above 5 is an error.

## 9. Version 5, the columns of a table

A file of version 5 is a table of C columns of O bytes each. The tokens of
a column are a stream, decoded through a ring of N bytes. A reader has the
row of a caller in the rings, and refills the ring of one column at a
time, F bytes each. Of section 1, unit, output, ring, token, open call,
frame and depth apply.

### 9.1 The file

A file is a header, the start of each column, and the streams. Every field
is big-endian.

| offset | bytes | field |
|---:|---:|---|
| 0 | 4 | the signature: `M`, `A`, 5, and k, 1 or 2 |
| 4 | 4 | O, the output of a column in bytes, a multiple of k above 0, at most `$7FFFFFFF` |
| 8 | 4 | R, the loop point in bytes, a multiple of k below O, or `$FFFFFFFF` where the table ends |
| 12 | 2 | N, the ring in bytes, a multiple of F from 2F to 256 |
| 14 | 2 | F, the refill in bytes, 16 or 32 |
| 16 | 2 | C, the columns, 1 to 256 |
| 18 | 2 | D, the depth, 0 to 255 |
| 20 | 4C | a long a column: the offset in the file of its first token |
| 20 + 4C | .. | the streams of the columns, one after another |

At k = 2 every token is an even number of bytes and begins at an even
offset. F is the refill the packer counts cycles for. The output is the
same at any refill that divides N and is at most half of it.

### 9.2 Decoding

The output of a column is its O bytes. Where the file has a loop point,
the output goes on behind byte O with bytes R to O, again and again,
without an end.

A decoder decodes a column by the steps of section 4, from its first
token, at the first byte of a ring of N bytes and with room for D frames.
The write position, the ring and the frames are separate for each column.
A call may replay the tokens of a column before it, and they write to the
column that reads the call.

A reader that refills ahead of the row of its caller may read tokens
behind byte O of a table that ends. The units they write are not part of
the output.

### 9.3 The tokens

The offset byte of an offset of o units is `256 - k·o`: 1 to 255 at k = 1,
and an even value above 0 at k = 2. An offset is below N bytes. An offset
byte of 0 is the offset of N bytes. The ring has the units of a match at
that offset, so a decoder moves the write position past them and leaves
the ring as it is: this match is a **skip**.

These tokens are the same at k = 1 and k = 2:

| Token | Bytes | n |
|---|---|---|
| match or skip of n units | `256 - 2n`, then the offset byte | 1 to 63 |
| match or skip in the long form | `$80`, the offset byte, then `65536 - 2n` in a word | 1 to 16383 |
| literal match | `2n`, the offset byte, then one unit | 1 to 63 |
| call | 0, `m`, then `w` in a word | |
| go to | 0, 0, then `w` in a long, above 0 | |
| end | 0, 0, then 0 in a long | |

These are of k = 1:

| Token | Bytes | n |
|---|---|---|
| repeat of n bytes | `2n - 1` | 1 to 16 |
| added match of n bytes | `2n + 29`, the offset byte, above 0, then `a` in a byte | 2 to 33 |
| literal run of n bytes | `2n + 95`, then the n bytes | 1 to 16 |

And these of k = 2:

| Token | Bytes | n |
|---|---|---|
| literal run of n units | `2n - 1`, 0, then the n units | 1 to 64 |
| added match of n units | `2n - 1`, the offset byte, above 0, then `a` in a word | 1 to 64 |

A match writes, n times, the unit its offset reaches back from the write
position, and a repeat is the match at an offset of one unit. A literal
run writes the n units behind it. A literal match writes its unit, and
then the n units of a match or a skip from the write position behind that
unit.

An added match writes, n times, the unit its offset reaches back, plus
`a`. Its offset is below N bytes: a skip does not add. At k = 1 `a` is a
signed byte, and each sum is from 0 to 255. At k = 2 a sum is modulo 65536.

A call replays the m bytes, 1 to 255, from the offset in the file `w`
bytes before the end of the call, `w` from 1 to `$7FFF`. The span is whole
tokens before the call, and 3.5 defines how calls nest: a call that is the
last token of a span goes on in the frame of the innermost open call. The
position behind may be further past the end of the span than the 32,767
bytes of versions 3 and 4, so a frame needs two offsets in the file.

A go to moves the stream position to the byte `w` bytes before the end of
the go to, the first byte of a token of its column. The end token comes
behind the stream of the last column of a table that ends, so a reader
that refills ahead reads a token there. It reads the end token again at
every read after, and its output ends there.

### 9.4 The control byte of version 5

| `c` | k = 1 | k = 2 |
|---|---|---|
| `$00` | call, go to or end | the same |
| even, `$02` to `$7E` | literal match of `c`/2 units | the same |
| odd, `$01` to `$1F` | repeat of (`c` + 1)/2 bytes | literal run or added match of (`c` + 1)/2 units |
| odd, `$21` to `$5F` | added match of (`c` - 29)/2 bytes | literal run or added match of (`c` + 1)/2 units |
| odd, `$61` to `$7F` | literal run of (`c` - 95)/2 bytes | literal run or added match of (`c` + 1)/2 units |
| `$80` | match or skip in the long form | the same |
| even, `$82` to `$FE` | match or skip of (256 - `c`)/2 units | the same |
| odd, `$81` to `$FF` | an error | the same |

At k = 2 the byte behind an odd control byte is 0 for a literal run, and an
offset byte above 0 for an added match.

### 9.5 Loops

The stream of a column of a table with a loop point ends in a go to. The
go to moves the stream position back to a token that begins at byte R of
the output or later, and the tokens from there up to the go to write whole
passes of the loop: a packer writes a loop that fits in the ring many
times. A token of the loop writes the same units in every pass, though its
source may be in the pass before. No call is open at a go to.

A decoder reads on at the go to, so a caller does not save its state for a
loop.

### 9.6 What is an error at version 5

A file is an error where a field is outside its range of 9.1, or where a
decoder of 9.2, up to byte O of a column, or without an end where the table
has a loop point, would:

1. read a control byte, an offset byte, a word or a long that 9.3 and 9.4
   do not define;
2. read a byte before the first stream or past the end of the file, or at
   k = 2 a token at an odd offset;
3. read a match other than a skip at an offset of N bytes or more, a unit
   before the first byte of the output, or a skip in the first N bytes of
   it;
4. write a sum below 0 or above 255 at k = 1;
5. read a call that opens a frame while D frames are open, or whose span
   ends behind the first byte of the call;
6. read a token that runs past the end of the span of the innermost frame;
7. read a go to while a call is open, or a go to that leads to a go to;
8. read the end token;
9. write a unit behind byte O of a table with a loop point other than the
   unit O - R bytes before it.
