# A faster ring decoder: the prototype of issue #7

Issue [#7](https://github.com/odipar/MAAT/issues/7) measures a 68000
decoder that keeps the cuts at a refill's end and at the ring's end, which
depend on the write position, and a parse that weighs that decoder's
cycles with the bytes. The decoder is
[68k/MAAT_fast.S](../68k/MAAT_fast.S), of version 4, and
[doc/decoders.md](../doc/decoders.md) defines its caller's part. This
folder has the tools that measured it, and the steps that reproduce the
figures. The figures are in the issue and in the description of pull
request [#8](https://github.com/odipar/MAAT/pull/8).

## What is here

| Path | What it is |
|---|---|
| `rig.py` | Cycles a refill and an output byte of a decoder on MAAT files, every output byte compared with `bin/dmaat`, or at version 4 with the column |
| `constants.py` | The cycles of each kind of token and cut on each decoder, which the weighted parse uses |
| `bottom.py` | Bytes and cycles of runs against a first run, in all and as the mean of the tunes |
| `repack/` | Packs every live column of DTX4 and DTX5 tune files again, at a period, a ring, a k, a weight and a count of passes, inside the jump form or not, at version 3 or 4 |
| `rows/` | The prototype of version 5: the rows of a table in one routine, with a packer, a rig and the [report](rows/report.md) of what it saves |

The Go packer in `go/maat` has the parse. `Options.Near`, `Longest` and
`LongestRun` are the furthest one-byte offset, the longest match or copy
and the longest literal run, and `Options.Weight`, `Refill` and `Ring`
weigh the cycles of `MAAT_fast.S` with the bytes: each token, a cut at a
refill's end, a match whose source is behind the ring's first byte, and
a cut at the ring's end where the ring is not a multiple of the refill.
`Options.Version` 4 writes version 4. `Options.Passes` parses up to that
many times: each pass after the first plans with the calls the pass
before found at each unit, and the packer keeps the pass whose tokens
cost the least. With the eight at 0 the packer writes the streams it
writes without them. The Java and C# packers have the same options.

## The ring

The decoder reads a source with one byte add, through a ring of N bytes
on a boundary of 256, at any N up to 256 that is a multiple of k. Where N is a multiple of
the refill, the ring ends where a refill ends, and the caller makes one
call a refill: 120 or 240 bytes at 30 rows of k = 2. At 128 or 256 bytes
the caller splits a refill at the ring's end, every 64/15 or 128/15
refills, and the parse prices a token cut there.

## Version 4

doc/SPEC.md 3.9 defines version 4: version 3 in the jump form, the form
the decoder reads, with a repeat at k = 2 and 4 and the literal match.
The control byte of a match, copy or repeat is minus twice its units,
the distance of the jump into a ladder of moves of a unit, 2 bytes each,
and a one-byte offset counts bytes.

At k = 2 or 4 every token is a whole number of words, and the decoder
reads the word of a token in one move. A token of one byte would leave
the next on an odd byte, so the odd control bytes are codes at k = 1
alone, where the decoder reads a word a byte at a time. There the 64 odd
control bytes `2j - 1` are 48 repeats and 16 literal runs, and `not.b`
makes the control byte minus twice j. Of the splits from 40 to 56
repeats, 48 writes the fewest bytes on the tunes below: 30,945 at a ring
of 256 bytes and 30 rows. A `$01` head of a longer literal run, beside 15
runs of one byte, writes 54 bytes fewer and costs a test on every odd
control byte.

The decoder adds the control byte to the budget, which counts 2 a unit,
and jumps by it into a ladder of moves of a unit: `move.b` at k = 1,
`move.w` at k = 2 and `move.l` at k = 4. `rig.py` reads a file of
version 4 as written. At k = 2 it rewrites a file of version 3 in the
jump form, where `-fast` in `repack` keeps the file inside the limits
of version 4: each token keeps its length, so calls and copies keep their
offsets.

A match adds its offset byte to the low byte of the write position, and
a carry marks a source in the ring. The tests for the long form, an
offset byte of 0, and at k = 2 or 4 the repeat, an offset byte of 1, are
on the path without a carry, with a source behind the ring's first byte,
so a match in the ring skips them. A repeat moves its unit from a
register.

A token that passes the end of the budget is cut: the call copies the
units the budget covers and returns with the address of the path of its
kind in a2, and the next call jumps there. A token that ends at the end
of the budget goes on to the read of the next token, so a cut inside a
match, a literal run or a repeat costs the cycles of a refill end
between two tokens, a cut inside a long match or a copy 2 cycles more,
and one inside a literal match 42. `constants.py` measures the cycles of
each token at a ring of 256 bytes:

| Cycles | k = 1 | k = 2 | k = 4 |
|---|---|---|---|
| a unit of a match or literal run | 12 | 12 | 20 |
| a unit of a repeat | 8 | 8 | 12 |
| a match, beside its unit moves | 88 | 80 | 80 |
| a literal run, beside its unit moves | 128 | 102 | 102 |
| a repeat, beside the moves of a match | 146 | 162 | 166 |
| a literal match, beside its unit moves | 128 | 122 | 122 |

At k = 1 two branches on the path of a match are long, past ladders of
32 moves, and a match is 8 cycles more. A literal match costs 128 cycles
at k = 1 against 216 for a literal run of one unit and a match, and 122
at k = 2 or 4 against 182.

## The weight

The parse prices a token at the weight w times its bytes, plus its
cycles on `MAAT_fast.S`, and at w = 0 by its bytes alone. A greater w
writes fewer bytes and costs more cycles. At k = 2, a ring of 256 bytes
and 30 rows, in four passes, against today's parse decoded by
MAAT_wrap.S, as the mean of the tunes:

| w | Stream bytes | Against today | Cycles an output byte | Against today | Sum of the two |
|---|---|---|---|---|---|
| 0 | 33,112 | -3.4% | 13.28 | -29.2% | -32.6 |
| 32 | 35,870 | +3.1% | 12.17 | -34.6% | -31.4 |
| 48 | 34,482 | +0.2% | 12.32 | -33.9% | -33.7 |
| 64 | 33,912 | -1.6% | 12.39 | -33.1% | -34.7 |
| 96 | 33,536 | -2.6% | 12.46 | -32.8% | -35.4 |
| 128 | 33,202 | -3.1% | 12.57 | -32.5% | -35.6 |
| 192 | 33,068 | -3.3% | 12.63 | -32.3% | -35.6 |
| 256 | 32,992 | -3.4% | 12.66 | -32.2% | -35.6 |

The sum is the least from w = 128 to 256, the heaviest weight measured:
above 128 a pack is smaller by about the share of cycles it adds. At w =
256 it is smaller than at w = 0, at 4.7% fewer cycles. The sum at the
other rings and k:

| Ring and k | w = 0 | w = 32 | w = 48 | w = 128 |
|---|---|---|---|---|
| 256 bytes, k = 1 | -26.8 | -23.9 | -26.1 | -29.1 |
| 256 bytes, k = 4 | -32.5 | -33.9 | -35.4 | -36.2 |
| 128 bytes, k = 2 | -37.9 | -37.5 | -39.9 | -41.9 |
| 120 bytes, k = 2 | -37.4 | -37.5 | -39.8 | -41.7 |

At k = 1, w = 256 equals w = 128 to one decimal, and at k = 4 it is 0.1
above. `repack -v4` weighs the parse at w = 128 where `-w` is not set.

## Reproducing the figures

YMXR at v0.35.0 in a checkout beside this one, at `../YMXR`, converts the
dumps of its `ym/test` folder. Later releases write fewer live columns and
need a newer DTX. `repack` needs YMXR, and DTX's Go module, through
`repack/go.mod`. From the root of this checkout:

    git clone --branch v0.35.0 https://github.com/odipar/YMXR ../YMXR
    (cd ../YMXR/go && go build -o /tmp/ym-to-ymxr ./cmd/ym-to-ymxr)
    mkdir -p /tmp/tunes /tmp/today /tmp/v4
    i=0; for y in ../YMXR/ym/test/*.ym; do
        i=$((i+1)); /tmp/ym-to-ymxr -dtx5 < "$y" > /tmp/tunes/$i.ymxr
    done

Then today's parse and one at version 4 in four passes at w = 128, a ring
of 256 bytes and 30 rows, decoded by MAAT_wrap.S and by MAAT_fast.S:

    (cd proto/repack && go build -o /tmp/repack .)
    /tmp/repack -p 30 -n 256 /tmp/today /tmp/tunes/*.ymxr
    /tmp/repack -p 30 -n 256 -v4 -passes 4 /tmp/v4 /tmp/tunes/*.ymxr
    PERFILE=/tmp/today.txt python3 proto/rig.py wrap /tmp/today/*.maat
    PERFILE=/tmp/v4.txt python3 proto/rig.py fast256 /tmp/v4/*.maat
    python3 proto/bottom.py /tmp/today.txt /tmp/v4.txt
    python3 proto/constants.py

For another weight, run `repack` with `-w`. For a ring of 120 bytes, run
`repack` with `-n 120` and `rig.py` with `fast120`. At k = 1, run
`repack` with `-k 1`, and at k = 4 with `-k 4 -p 32`, a period of a
whole number of units; `rig.py` reads k from each file, and
`constants.py -k 1` measures the cycles at k = 1. At k = 4 `repack`
skips the columns of tune 10, whose loop begins inside a unit. The tunes
are numbered in the order of their names, as in the issue. `rig.py`
decodes the first pass and three passes of the loop section; `REPEATS`
sets another count. Each run of `rig.py` is one process at a full core:
run a few at a time.
