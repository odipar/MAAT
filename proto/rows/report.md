# MAAT improvement report

2026-12-22

The prototype in this folder reads a row in 222 cycles in place of the 563
of DTX6, from 18% fewer bytes. With units of one byte it needs 246 cycles,
from 40% fewer bytes than DTX6 at k = 2. Both figures are with the first six
findings below, and every row is equal to its table on the rig. Version 5
of MAAT ([SPEC.md](../../doc/SPEC.md) 9) was built from the prototype
after this report.

| Finding | What it saves | What it needs |
|---|---|---|
| One routine for the reader and the decoder | 49% of the cycles of a row, for 3.5% more bytes | Version 5 of MAAT and a DTX variant |
| The skip and the long form, two new tokens | 16% of the cycles left, and 3.4% of the bytes | Version 5 |
| The added match, a new token | 11% to 13% of the bytes | Version 5 |
| A ring length for each tune | 11% of the cycles left, for 2% more bytes | The DTX variant |
| One stream for all columns of a tune | 4% of the bytes | The DTX variant |
| Unheard registers repeat their value | 4% of the bytes, 3% under DTX6 | A step in the converter of YMXR |
| DTX6 written with `-period2` | 27% of the cycles of a row, today | A flag; the costliest row rises by 24% |
| `MAAT_ring.S`, `MAAT.S` and k = 4 removed | 749 lines of 68000 code, and a build of each decoder | A change of DTX's research scripts |

What to do first:

1. Write DTX6 with `-period2` where a row of 2,146 cycles fits. It works
   today.
2. Add the step for unheard registers to the converter. DTX6 gains 3% from
   it as it is.
3. Build version 5 from the prototype, the specification first: the merged
   reader, the skip, the long form, the added match and the go to token.
4. Remove the two decoders and k = 4 in the same release.
5. Try a stop token on the merged reader, for the costliest row.

## Baseline

Version 4 writes an output byte in 12.57 cycles at k = 2, 36% below
version 1, from 11.5% fewer stream bytes. Version 3 saves bytes against
version 1 and costs about 1% more cycles.

| Unit size | Version | Stream bytes | Cycles a byte | Costliest refill, cycles | Decoder, bytes |
|---|---|---|---|---|---|
| k = 2 | 1 | 37,496 | 19.64 | 2,580 | 292 |
| k = 2 | 3 | 35,254 | 19.86 | 2,580 | 320 |
| k = 2 | 4 | 33,202 | 12.57 | 1,302 | 746 |
| k = 1 | 1 | 33,564 | 28.15 | 3,598 | 308 |
| k = 1 | 3 | 30,898 | 28.39 | 3,598 | 336 |
| k = 1 | 4 | 30,470 | 18.99 | 1,650 | 1,024 |
| k = 4 | 1 | 46,438 | 17.63 | 2,326 | 300 |
| k = 4 | 3 | 44,130 | 17.85 | 2,326 | 328 |
| k = 4 | 4 | 42,602 | 11.12 | 1,584 | 750 |

These are eleven YMXR tunes through a ring of 256 bytes, refilled 30 rows at
a time, or 32 at k = 4, where one tune is left out. The packer of release
0.4.0 wrote all three versions. The rig compared every output byte with its
column.

### A row of a DTX table

A DTX6 row costs 563 cycles, and the caller around the decoder is 393 of
them. DTX4 reads version 1, DTX5 version 3 and DTX6 version 4, each at k = 2
with a ring of 256 bytes.

| Table | Files, bytes | Cycles a row | Of them the caller | Of them the decoder | Costliest row, cycles | State, bytes |
|---|---|---|---|---|---|---|
| DTX4 | 90,984 | 624.6 | 369 | 255 | 2,124 | 3,667 |
| DTX5 | 85,344 | 627.3 | 369 | 258 | 2,130 | 3,752 |
| DTX6 | 83,964 | 563.1 | 393 | 170 | 1,736 | 4,010 |

The files are the sum over the twelve tunes of DTX's research set, 135,964
rows, and the state is the mean of a tune.

## Fewer cycles

One routine that reads the table and decodes its streams needs 222 cycles a
row at k = 2, 61% below the 563 of DTX6. At k = 1 it needs 246, 62% below
DTX6 at k = 1.

| Step, each with the ones above it | k = 2: cycles a row | Stream bytes | Costliest row | k = 1: cycles a row | Stream bytes | Costliest row |
|---|---|---|---|---|---|---|
| DTX6 | 563.1 | 82,544 | 1,736 | 641.7 | 64,297 | 1,712 |
| DTX6 with `-period2` | 410.8 | 82,492 | 2,146 | 489.8 | 64,218 | 2,708 |
| The merged reader, with the tokens of version 4 | 289.9 | 85,466 | 1,498 | | | |
| The skip and the long form | 244.3 | 82,570 | 1,498 | | | |
| One stream for all columns | 245.0 | 79,586 | 1,498 | 272.3 | 57,906 | 1,866 |
| The added match | 248.9 | 69,094 | 1,938 | 273.8 | 51,328 | 1,868 |
| A ring length for each tune | 222.2 | 70,492 | 1,566 | 245.8 | 52,181 | 1,866 |
| Unheard registers repeated | 221.9 | 67,598 | 1,488 | 245.8 | 49,931 | 1,978 |

Each line is measured on the rig, over 135,964 rows, and the rig compared
each row with its table. The steps start from DTX6 without `-period2`.

### DTX6 today

`dtx-write -period2` refills 32 rows at a time and reads a row in 411
cycles, 27% below the default, from files of the same size. The costliest
row rises from 1,736 to 2,146 cycles. `-period4` reads a row in 362 cycles,
and its costliest row is 3,292.

The merged reader gains from longer refills too. At 32 rows and k = 2, with
every step of the table, it reads a row in 195 cycles from 67,238 bytes, and
its costliest row is 2,010.

### Where the cycles go away

1. The state of a slot begins with the address of the code for its token in
   hand. A turn is one jump of 32 cycles, where DTX6 loads and stores eight
   registers in about 146.
2. Every slot writes at the same place of its ring. One byte in the state
   block replaces a write pointer for each slot.
3. A token in hand that covers a whole refill runs straight code: 260 cycles
   for a match, and 124 for a skip.
4. A skip is a new token for units the ring already has, from one ring
   length back. At 256 bytes that covers 33% of all refills of 16 rows.
   Without the skip, a row costs 31 cycles more.
5. The rings are on pages of 256 bytes, so the row pointer steps with one
   add to a byte.
6. A ring as long as the pattern a tune repeats, 144 to 256 bytes, makes
   more refills a skip. It saves 27 cycles a row for 2% more bytes.

### Where the cycles are now

One row in seven reads a token, and these rows are 43% of the cycles. The
token paths are the next target.

| Turn | Share of the rows | Cycles each | Share of the cycles |
|---|---|---|---|
| Reads tokens | 15.0% | 640 | 43.2% |
| Whole skip | 39.9% | 124 | 22.3% |
| Whole match or fill | 16.8% | 259 | 19.6% |
| Idle | 26.8% | 104 | 12.6% |
| Whole added match | 1.0% | 362 | 1.7% |
| Whole literal run | 0.5% | 284 | 0.7% |

This is k = 2 with every step of the table.

## Fewer bytes

A new token, the added match, saves 11% to 13% of the stream bytes. One
stream for all columns of a tune saves 4%, and a register that keeps its
value while nobody hears it another 4%. With the three, and a ring length
for each tune, the twelve tunes are 18% smaller than under DTX6 at k = 2,
and 22% at k = 1.

### The added match

An added match copies units from the ring and adds a constant to each. The
same vibrato on another note, a volume curve at another level and a slide
each become one token. Two thirds of these tokens are in the registers of
the fine tone period.

| Unit size | The token | Stream bytes before | Stream bytes after | Cycles a row | Code, bytes |
|---|---|---|---|---|---|
| k = 2 | Control byte, offset byte, a word to add | 79,586 | 69,094 | +3.9 | +274 |
| k = 1 | Control byte, offset byte, a byte to add | 57,906 | 51,328 | +1.5 | +362 |

The control bytes are there already. At k = 2 the odd ones above 1 are an
error in version 4, and at k = 1 the token gets the 32 codes of the repeats
above 16 units.

### One stream for all columns

The columns of a tune are one stream with a start for each, so a call
reaches the tokens of every column. Three voices often play the same volume
curve. It saves 3.6% at k = 2 and 4.3% at k = 1, for less than a cycle a
row.

### Registers nobody hears

A voice at volume 0, or with its tone off in the mixer, sounds the same at
any tone period. The envelope period is unheard where every voice has a
fixed volume. The noise period is unheard in 60% to 90% of the rows, in
seven of the nine tunes where it changes.

A converter can repeat the value of the row before, and the row becomes a
part of a longer match or a skip. This saves 4.1% of the prototype's bytes
at k = 2 and 4.3% at k = 1. DTX6 can have it today: its streams are 3.2%
smaller at k = 2.

The table then differs from the dump where a register is unheard. The tone
counter of the chip runs on in silence, so a tone may return at another
phase. The step leaves a period register alone where its high bits carry the
flags of a timer effect. `columns.py -unheard` has the rule.

### Units of one byte

With the merged reader k = 1 costs 24 cycles a row more than k = 2 and saves
26% of the bytes. Under DTX6 the same choice costs 79 cycles a row and saves
22%. A version 5 could make k = 1 the default.

### What each part is worth

Calls save the most. Each line leaves one part out of the packer at k = 2,
with a ring of 256 bytes, a stream for each column and without the added
match.

| Part left out | Stream bytes | Cycles a row |
|---|---|---|
| All calls | +76% | -5.7 |
| Calls inside calls | +5.4% | +0.2 |
| The long form, 64 to 16,383 units in 4 bytes | +3.6% | +13.3 |
| The three passes after the first | +1.9% | +0.5 |
| The skip | -0.9% | +30.5 |

The remaining literal bytes are 42% of the streams at k = 2, and 73% of them
are fine tone periods.

## Simplifications

Two of the four decoders can go now, and the unit size k = 4 with them. A
version 5 would replace six parts of the format with four, and merge the
reader and the decoder.

| What can go | Size | What uses it today |
|---|---|---|
| `68k/MAAT_ring.S` | 390 lines | The tests of MAAT |
| `68k/MAAT.S` | 359 lines | The tests of MAAT, and a copy in the research folder of DTX |
| The unit size k = 4 | A build of each decoder | DTX6 at k = 4: 27% more bytes than k = 2 for 2.7% fewer cycles |
| `68k/MAAT_wrap.S`, and versions 1 to 3 | 355 lines, and a part of each packer | DTX4 and DTX5, which YMXR writes |
| The C# tree | 2,693 lines, and 2,401 more in DTX | The dotnet tools of DTX |
| The prototype of version 4 in `proto/` | 778 lines | A link in `doc/decoders.md` and two mentions of its constants |

`MAAT.S` is the one decoder that writes into one buffer, and `MAAT_ring.S`
the one for calls of any size. In DTX and YMXR the table readers use the
other two. A caller outside these repositories would stay on release 0.4.0.

A format change is written three times today, in Go, Java and C#, and copied
to DTX twice. The copies there are equal to the line: 2,694 lines of Java
and 2,401 of C#. A release is built from the Go tree alone, and DTX imports
that tree as a module.

### The format

1. The copy, the far match and the repeat at k = 2 can go. The prototype is
   without them, and before the added match its packs are the size of
   version 4's. Without the copy alone, version 4 packs 3.7% larger; the
   long form makes up for it.
2. One go to token replaces the loop token, the rewind and the end code. It
   moves the stream back to the first token of the loop. A reader then drops
   the mark before the loop's row, and the copy of the registers there, 32
   bytes a slot.
3. The last token of a column may run past the last row, so a table that
   ends costs 0 bytes there. The end code of version 4 is 4 bytes a column,
   560 bytes in the twelve tunes.
4. The cap and its period can leave the header. DTX6 accepts a cap of 0
   only.

The rig played the go to token: each tune, and two more rounds of a loop,
307,024 rows in all, each equal to its table.

### One reader

The start, the advance and the decoder are 1,108 bytes of code in the
prototype at k = 2, 274 of them for the added match, against 1,298 bytes in
DTX6. Both figures leave out the init, the header check and the constant
columns, which the prototype does not have yet.

## Wild ideas

A stop token is the first to try: on paper it cuts the costliest row of a
tune by 20% for 1% to 2% more bytes. These are estimates, and the rig has
yet to run them.

| Idea | Estimate |
|---|---|
| A stop token of 2 bytes: the packer writes it where a row goes over its budget, and the next row goes on from there | The costliest row of a tune is 1,074 cycles at k = 2, against 1,348 in the mean of the tunes |
| The caller leaves two registers alone, with the state pointer and the row pointer in them | 48 cycles a row less: 174 in place of 222 |
| A call that adds a constant to the literals of its span | Fewer literal runs, of which the added match has a part already |
| A token for a triangle wave: a base, a depth and a speed | Vibrato in the fine tone periods, 73% of the literal bytes that are left |
| The Go packer as WebAssembly inside the Java and C# tools | Two packers of about 1,230 lines go here, and their copies in DTX |

### A budget for every row

All refills of a period write the block that is read in the next period, so
a refill may end in a later row of its period. The packer computes the
cycles of every row, so it can write the stops into the stream, and the
decoder reads them as it reads any token.

The estimate starts from the measured cost of every row. It counts 230
cycles for each stop, which may come 350 cycles early, as it is at a token.
The least budget is the lowest at which every period of a tune still ends in
its 16 rows.

| Unit size | Budget | Costliest row, mean of the tunes | Costliest row, the highest | Stream bytes | Cycles a row |
|---|---|---|---|---|---|
| k = 2 | None, as measured | 1,348 | 1,488 | 67,598 | 222 |
| k = 2 | The least and 200 cycles | 1,074 | 1,288 | +1.1% | +0.6 |
| k = 2 | The least | 874 | 1,088 | +8.9% | +5.1 |
| k = 1 | None, as measured | 1,600 | 1,978 | 49,931 | 246 |
| k = 1 | The least and 300 cycles | 1,281 | 1,588 | +2.0% | +0.8 |
| k = 1 | The least | 981 | 1,288 | +24.5% | +10.3 |

## Tried and dropped

These ideas save too little, or cost more than they save. The first eleven
are from this survey, and the last four from the work on version 4.

| Idea | Result |
|---|---|
| A cap on the cycles of a refill, inside the parse | 27% more bytes bring the costliest row from 1,498 to 1,186 cycles |
| Matches from the ring of another column | 0.4% fewer bytes; the shared stream has most of them already |
| A table of 256 literal units a tune | 1.6% fewer bytes for 2 cycles a row more |
| A ring length for each column, in place of one for each tune | 0.7% fewer bytes and 1.6 cycles a row less, before the 32 cycles of a second row pointer |
| The tone period of a voice as its place in a table of periods | 0.2% fewer bytes: 4 of the 12 tunes have at most 256 periods |
| 512 calls tried at each unit, in place of 64 | 0.02% fewer bytes |
| Two registers of 4 bits in one column | 1.2% more bytes for 3.5 cycles a row less |
| A mask of the registers that change | 77% more bytes at k = 1, as 4.2 of 11.7 registers change in a row |
| One stream in the order of the turns | 8.7% more bytes, for 12 bytes of state a slot less |
| The stream as 68000 code | On paper, 8 to 10 bytes a match against 2 |
| A pointer in place of a copy for a refill the ring has elsewhere | On paper, 224 cycles a row more for the caller |
| A call of 2 bytes | 3.4% fewer bytes for 1.1% more cycles |
| A repeat written with `move.l` | 1.0% more cycles |
| Segments, cut wherever a refill or the ring ends | 103% to 143% more bytes |
| Rings of 128 and 120 bytes | 6.7% and 8.5% more bytes for 10% and 7% more cycles |

## How it was measured

The tables are the twelve tunes of DTX's research set: every 45th of 517 YM
dumps, 135,964 rows and 140 columns that change. The first table of Baseline
uses eleven YMXR tunes.

1. Every reader ran on a 68000 in Unicorn, an advance a row. The rig
   compared every row with its table, and it fails on a word access at an
   odd address.
2. The cycles are the processor's, with no wait state. An Atari ST rounds an
   access up and runs longer, as the performance document of DTX defines.
3. The prototype's packer computes the cycles of each token from the
   decoder's paths, and its parse weighs a byte at 160 cycles. At refills
   of 16 rows the computed sum equals the measured one to the cycle, in
   every pack of a table that ends.
4. Of the ideas dropped in this survey, the rig ran the cap. The figures of
   the others are the packer's, and their code is not in this folder.

[README.md](README.md) has the steps that reproduce the figures of the
merged reader, of DTX6 and of the stop token.

### Limits of the prototype

1. It reads tables of width 1. The init, the header check, the constant
   columns and the other widths are still to be written.
2. The twelve tunes have 10 to 14 live columns. A table with a live column
   in every turn has run on small tables from a generator only.
3. At k = 1 the added match is built for refills of at most 20 rows, and it
   has run on the tunes at 16.
