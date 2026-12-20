# A faster ring decoder: the prototype of issue #7

Issue [#7](https://github.com/odipar/MAAT/issues/7) measures a 68000
decoder that keeps the cuts at a refill's end and at the ring's end, which
depend on the write position, and a parse that weighs that decoder's
cycles with the bytes. This folder has the decoder, the tools that
measured it, and the steps that reproduce the figures. The figures are
in the issue and in the description of pull request
[#8](https://github.com/odipar/MAAT/pull/8).

## What is here

| Path | What it is |
|---|---|
| `MAAT_fast.S` | The decoder, k = 1, 2 or 4, for a ring of N bytes on a boundary of 256 (`MAAT_ALIGNED` N, a multiple of k, at most 256); without `MAAT_UNIT` and `MAAT_ALIGNED` it is k = 2 and a ring of 256 bytes |
| `rig.py` | Cycles a refill and an output byte of a decoder on MAAT files, every output byte compared with `bin/dmaat`, or at version 4 with the column |
| `constants.py` | The cycles of each kind of token and cut on each decoder, which the weighted parse uses |
| `bottom.py` | Bytes and cycles of runs against a first run, in all and as the mean of the tunes |
| `repack/` | Packs every live column of DTX4 and DTX5 tune files again, at a period, a ring, a k, a weight and a count of passes, inside the jump form or not, at version 3 or 4 |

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
writes without them; the Java and C# packers do not have them yet.

## The ring

The decoder reads a source with one byte add, through a ring of N bytes
on a boundary of 256, at any N up to 256 that is a multiple of k. Where N is a multiple of
the refill, the ring ends where a refill ends, and the caller makes one
call a refill: 120 or 240 bytes at 30 rows of k = 2. At 128 or 256 bytes
the caller splits a refill at the ring's end, every 64/15 or 128/15
refills, and the parse prices a token cut there.

## Version 4

Version 4 is version 3 in the jump form, the form the decoder reads, with
two tokens more, at k = 1, 2 or 4. The control byte of a token is minus
twice its units, the distance of the jump into a ladder of moves of a
unit, 2 bytes each, or a positive code, and a one-byte offset counts
bytes:

| Token | Version 3 | Version 4 |
|---|---|---|
| match or copy of n units | `n`, then `b` | `256 - 2n`, then `b` |
| one-byte offset of o units | `b` = `256 - o` | `b` = `256 - ko` |
| literal run of n units at k = 2 or 4 | `$80`, then `n` | `$01`, then `256 - 2n` |
| literal run of n units at k = 1 | `$7F + n` | `2n + 95` |
| call, loop token, end code | `$00` | `$00` |

The long form, an offset byte of 0 and a word, and the words of a call
and a copy are as in version 3. The two tokens more:

- a repeat of n units, the unit before the write position n times: at k
  = 2 or 4 `256 - 2n`, then `$01`; at k = 1 `2n - 1`.
- a literal match: one literal unit, then a match of n units o units back
  from behind it: `2n`, then `256 - ko`, then the unit.

A match, copy or repeat is 1 to 63 units, the match of a literal match 1
to 63, and a one-byte offset 1 to 254/k units. At k = 2 or 4 a literal
run is 1 to 127 units. At k = 1 a repeat is 1 to 48 units, a literal run
1 to 16, and a longer one is several. A control byte or offset byte is
even, but for the odd control bytes of k = 1 and, at k = 2 or 4, the
`$01` of a literal run and of a repeat; an odd one elsewhere is an error,
and so is a control byte of `$80`. The third byte of the signature is 4,
and bytes 18 and 19 are D, as at version 3. A reader of version 3
rejects the file. doc/SPEC.md defines versions 1 to 3, and version 4 is
this folder's.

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
above: each token keeps its length, so calls and copies keep their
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
| 0 | 33,112 | -3.4% | 13.15 | -29.8% | -33.2 |
| 32 | 35,870 | +3.1% | 12.03 | -35.3% | -32.2 |
| 48 | 34,482 | +0.2% | 12.17 | -34.6% | -34.4 |
| 64 | 33,912 | -1.6% | 12.25 | -33.9% | -35.5 |
| 96 | 33,536 | -2.6% | 12.32 | -33.5% | -36.1 |
| 128 | 33,202 | -3.1% | 12.43 | -33.2% | -36.3 |
| 192 | 33,068 | -3.3% | 12.49 | -33.0% | -36.3 |
| 256 | 32,992 | -3.4% | 12.52 | -32.9% | -36.3 |

The sum is the least from w = 128 to 256, the heaviest weight measured:
above 128 a pack is smaller by about the share of cycles it adds. At w =
256 it is smaller than at w = 0, at 4.8% fewer cycles. The sum at the
other rings and k:

| Ring and k | w = 0 | w = 32 | w = 48 | w = 128 |
|---|---|---|---|---|
| 256 bytes, k = 1 | -27.3 | -24.5 | -26.6 | -29.7 |
| 256 bytes, k = 4 | -33.2 | -34.9 | -36.4 | -37.1 |
| 128 bytes, k = 2 | -37.9 | -37.5 | -39.9 | -41.9 |
| 120 bytes, k = 2 | -37.4 | -37.5 | -39.8 | -41.7 |

At k = 1 and 4, w = 256 is 0.1 above w = 128. `repack -v4` weighs the
parse at w = 128 where `-w` is not set.

## Reproducing the figures

YMXR in a checkout beside this one, at `../YMXR`, converts the dumps of
its `ym/test` folder; `repack` needs it, and DTX's Go module, through
`repack/go.mod`. From the root of this checkout:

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
