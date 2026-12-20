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
| `MAAT_fast.S` | The decoder, k = 2, for a ring of N bytes on a boundary of 256 (`MAAT_ALIGNED` N, even, at most 256) |
| `rig.py` | Cycles a refill and an output byte of a decoder on MAAT files, every output byte compared with `bin/dmaat`, or at version 4 with the column |
| `constants.py` | The cycles of each kind of token and cut on each decoder, which the weighted parse uses |
| `bottom.py` | Bytes and cycles of runs against a first run, in all and as the mean of the tunes |
| `repack/` | Packs every live column of DTX4 and DTX5 tune files again, at a period, a ring, a weight and a count of passes, inside the jump form or not, at version 3 or 4 |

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
on a boundary of 256, at any even N up to 256. Where N is a multiple of
the refill, the ring ends where a refill ends, and the caller makes one
call a refill: 120 or 240 bytes at 30 rows of k = 2. At 128 or 256 bytes
the caller splits a refill at the ring's end, every 64/15 or 128/15
refills, and the parse prices a token cut there.

## Version 4

Version 4 is version 3 at k = 2 in the jump form, the form the decoder
reads, with two tokens more. The control byte of a token is minus its
bytes, the distance of the jump into a ladder of moves, or a positive
code, and a one-byte offset counts bytes:

| Token | Version 3 | Version 4 |
|---|---|---|
| match or copy of n units | `n`, then `b` | `256 - 2n`, then `b` |
| one-byte offset of o units | `b` = `256 - o` | `b` = `256 - 2o` |
| literal run of n units | `$80`, then `n` | `$01`, then `256 - 2n` |
| call, loop token, end code | `$00` | `$00` |

The long form, an offset byte of 0 and a word, and the words of a call
and a copy are as in version 3. The two tokens more:

- a repeat of n units, the unit before the write position n times:
  `256 - 2n`, then `$01`.
- a literal match: one literal unit, then a match of n units o units back
  from behind it: `2n`, then `256 - 2o`, then the unit.

A match, copy or repeat is 1 to 63 units, the match of a literal match 1
to 63, a literal run 1 to 127 and a one-byte offset 1 to 127. A control
byte or offset byte is even, but for the `$01` of a literal run and of a
repeat; an odd one elsewhere is an error, and so is a control byte of
`$80`. The third byte of the signature is 4, and bytes 18 and 19 are D,
as at version 3. Version 4 is defined at k = 2, and a reader of version 3
rejects the file. doc/SPEC.md defines versions 1 to 3, and version 4 is
this folder's.

The decoder adds the control byte to the budget, which counts bytes, and
jumps by it. `rig.py` reads a file of version 4 as written. It rewrites a
file of version 3 in the jump form, where `-fast` in `repack` keeps the
file inside the limits above: each token keeps its length, so calls and
copies keep their offsets.

A match adds its offset byte to the low byte of the write position, and
a carry marks a source in the ring. The tests for the long form, an
offset byte of 0, and the repeat, an offset byte of 1, are on the path
without a carry, with a source behind the ring's first byte, so a match
in the ring skips them. A repeat moves its unit from a register, in 8
cycles a unit against 12 for a match. A literal match costs 148 cycles
beside its unit moves, against 176 for a literal run of one unit and a
match.

## Reproducing the figures

YMXR in a checkout beside this one, at `../YMXR`, converts the dumps of
its `ym/test` folder; `repack` needs it, and DTX's Go module, through
`repack/go.mod`. From the root of this checkout:

    (cd ../YMXR/go && go build -o /tmp/ym-to-ymxr ./cmd/ym-to-ymxr)
    mkdir -p /tmp/tunes /tmp/today /tmp/w48
    i=0; for y in ../YMXR/ym/test/*.ym; do
        i=$((i+1)); /tmp/ym-to-ymxr -dtx5 < "$y" > /tmp/tunes/$i.ymxr
    done

Then today's parse and a weighted one at version 4 in four passes, a ring
of 256 bytes and 30 rows, decoded by MAAT_wrap.S and by MAAT_fast.S:

    (cd proto/repack && go build -o /tmp/repack .)
    /tmp/repack -p 30 -n 256 /tmp/today /tmp/tunes/*.ymxr
    /tmp/repack -p 30 -n 256 -fast -v4 -w 48 -passes 4 /tmp/w48 /tmp/tunes/*.ymxr
    PERFILE=/tmp/today.txt python3 proto/rig.py wrap /tmp/today/*.maat
    PERFILE=/tmp/w48.txt python3 proto/rig.py fast256 /tmp/w48/*.maat
    python3 proto/bottom.py /tmp/today.txt /tmp/w48.txt
    python3 proto/constants.py

For a ring of 120 bytes, run `repack` with `-n 120` and `rig.py` with
`fast120`. The tunes are numbered in the order of their names, as in the
issue. `rig.py` decodes the first pass and three passes of the loop
section; `REPEATS` sets another count. Each run of `rig.py` is one
process at a full core: run a few at a time.
