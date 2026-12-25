# The rows of a table in one routine

The prototype of version 5 of MAAT. One routine reads the row of a table
and decodes the streams of its columns, and the packer weighs the cycles of
that routine with the bytes. [report.md](report.md) has the figures against
DTX6 and version 4, the ideas that were tried, and the ones that are left.

Version 5 itself is [doc/SPEC.md](../../doc/SPEC.md) 9, its reader
[68k/MAAT_rows.S](../../68k/MAAT_rows.S) and its packer `maat -cC`
([doc/tools.md](../../doc/tools.md)). The bytes of its tokens differ from
those here, a table of it may have more columns than a refill has rows, and
its header has the ring length. A pack here is a JSON file for the rig.

## What is here

| Path | What it is |
|---|---|
| `rows.S` | The routine, at k = 1 or 2, a ring of up to 256 bytes and a refill of up to 32 rows |
| `pack/` | The packer, with the cycles of `rows.S` in `cost.go` and the parse in `parse.go` |
| `rig.py` | Plays packs under `rows.S` on an emulated 68000: each row against its table, and the cycles of each row |
| `check.py` | The packer and `rows.S` on 55 small tables from a generator, in less than a minute |
| `columns.py` | The columns of YM dumps, as dumped or with the registers nobody hears repeated |
| `dtx.py` | The cycles of each row of the same dumps under a reader of DTX |
| `stops.py` | An estimate of a stop token from the cycles of each row |

## The state

A table has at most as many columns as a refill has rows. Each column has a
ring at the start of a page of 256 bytes, each page behind the one before.
A call of `rows_advance` returns one row, and in the turn of slot j it
writes a refill into the ring of column j, for the rows of the next period.

The caller builds this state, its address in a6:

| Offset | Size | What it is | At the start |
|---|---|---|---|
| 0 | long | The slot whose turn is next | The address of the first slot |
| 4 | long | The row in the first ring | The first byte of that ring, plus 255 - REFILL |
| 8 | word | Where in its ring a refill writes, in the high byte | 0 |
| 10 | 24 bytes a slot, or 26 with ADDS | The slots | The next table |
| Behind them | a long for each turn without a slot | The path of an idle turn | `p_idle`, and `p_last` in the last of them |

Where every turn has a slot, the address of `p_period` is behind them in
place of the idle turns. A slot:

| Offset | Size | What it is | At the start |
|---|---|---|---|
| 0 | long | The path of the token in hand | `p_skip` |
| 4 | word | Minus twice the units of the token that are left | 0 |
| 6 | word | The offset byte of the token, in the low byte | 0 |
| 8 | long | The ring | Its first byte |
| 12 | long | The stream | The first token of the column |
| 16 | long | The end of the span | 0 |
| 20 | long | The frames, a stack of 8 bytes each | The end of the frames of this slot |
| 24 | word | With ADDS, the word that an added match adds | 0 |

The caller then calls `rows_advance` once for each row of a refill, for the
first period of the rings. Each call after that returns a row: a1 is the
address of the first column's byte, and the byte of column j is at
a1 + 256j. The routine changes d0 to d5 and a0 to a5. A table without a
loop ends with its last row, and the caller stops there.

## The tokens

A unit is k bytes. The header of `rows.S` defines the bytes of each token.

| Token | Bytes at k = 2 | Bytes at k = 1 | What it writes |
|---|---|---|---|
| match | 2 | 2 | n units from o units back in the ring, n from 1 to 63 |
| skip | 2 | 2 | n units that the ring has already, from one ring length back: the write position moves by n |
| long form | 4 | 4 | a match or a skip of 64 to 16,383 units |
| literal match | 4 | 3 | one unit of the stream, then a match or a skip of n units |
| literal run | 2 + 2n | 1 + n | n units of the stream |
| repeat | - | 1 | the unit before, n times |
| added match | 4 | 3 | n units from o units back, with a constant added to each |
| call | 4 | 4 | the tokens of an earlier span, of this column or a column before it |
| go to | 6 | 6 | the units from the first token of the loop on; with a distance of 0, the end of the stream |

A token may run past the end of a refill. The slot then keeps the address
of the path for the rest, and the next turn of the slot jumps to it. The
last token of a span goes on in the frame of the call around it.

## The packer

    pack [flags] columns-dir [packs-dir]

| Flag | Default | What it sets |
|---|---|---|
| `-k` | 2 | The unit in bytes, 1 or 2 |
| `-p` | 16 | The rows of a refill, a multiple of 4 up to 32 |
| `-n` | 256 | The ring in bytes, a multiple of the refill: one for all tables, or one for each with commas between them |
| `-w` | 160 | The cycles that a stream byte weighs in the parse |
| `-d` | 6 | The most calls open at once |
| `-passes` | 4 | The passes of the parse, each planned with the calls of the pass before |
| `-adds` | 32 | At k = 1, the control bytes of the added matches, out of the 48 of the repeats; 0 leaves the added matches out at both k |
| `-loop` | -1 | The row where the loop begins, as a share of the table; at -1 the table ends |
| `-apart` | off | A stream for each column, in place of one for the table |
| `-norepeats`, `-nolong`, `-noskip`, `-nocalls` | off | Leaves that part of the format out |
| `-j` | 2 | The tables packed at once |
| `-v` | off | A line for each table |

## Reproducing the figures

The tools need Go, `rmac` and Python with Unicorn. `check.py` makes the
tables it checks:

    python3 proto/rows/check.py

The twelve tunes of the report are every 45th of the 517 dumps in
`ym_example` of [jm2149](https://github.com/odipar/jm2149), here in a
checkout beside this one. `columns.py` reads them with `research/ym.py` of
[DTX](https://github.com/odipar/DTX), from a checkout beside this one too.
The dumps are not public. For another set, pass its folder to `columns.py`
and `dtx.py` in place of `../jm2149/ym_example`. From the root of this
checkout:

    python3 proto/rows/columns.py -every 45 ../jm2149/ym_example /tmp/dumped
    python3 proto/rows/columns.py -unheard -every 45 ../jm2149/ym_example /tmp/unheard
    (cd proto/rows/pack && go build -o /tmp/pack .)

The last line of the table at k = 2, and the estimate of the stop token:

    R=160,256,256,144,256,192,160,192,256,224,160,192
    /tmp/pack -n $R /tmp/unheard /tmp/packs
    python3 proto/rows/rig.py -turns -costs /tmp/costs.json /tmp/packs
    python3 proto/rows/stops.py /tmp/costs.json

`R` is a ring length for each tune: the one of 64, 96, 128, 144, 160, 176,
192, 224 and 256 bytes with the least sum of cycles and 160 cycles for each
stream byte, in packs of one pass without the added match. Both k have the
same lengths. The other lines have these flags, with `-k 1` for k = 1:

| Step | Columns | Flags |
|---|---|---|
| The tokens of version 4 | `/tmp/dumped` | `-adds 0 -apart -nolong -noskip` |
| The skip and the long form | `/tmp/dumped` | `-adds 0 -apart` |
| One stream for all columns | `/tmp/dumped` | `-adds 0` |
| The added match | `/tmp/dumped` | |
| A ring length for each tune | `/tmp/dumped` | `-n $R` |
| Unheard registers repeated | `/tmp/unheard` | `-n $R` |
| Refills of 32 rows | `/tmp/unheard` | `-p 32 -n` and the lengths of `R`, with 160 for 144 |
| A loop | `/tmp/dumped` | `-loop 0.371 -passes 2 -n $R` |

The rows of DTX6, by default and with `-period2`:

    python3 proto/rows/dtx.py -every 45 ../jm2149/ym_example
    python3 proto/rows/dtx.py -multiple 2 -every 45 ../jm2149/ym_example

Each run of `rig.py` or `dtx.py` is one process at a full core, and `pack`
is two with `-j 2`: run a few at a time.

## Limits

- The columns are one byte wide, and the caller builds the state.
- At k = 1 a refill with added matches is at most 20 rows, as the jump into
  their ladder reaches 128 bytes and a unit is 6. With `-adds 0` it is at
  most 32, as at k = 2.
- `stops.py` is an estimate: `rows.S` does not have a stop token.
