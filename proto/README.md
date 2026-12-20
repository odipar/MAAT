# A faster ring decoder: the prototype of issue #7

Issue [#7](https://github.com/odipar/MAAT/issues/7) measures a 68000
decoder that keeps the cuts at a refill's end and at the ring's end, which
depend on the write position, and a parse that weighs that decoder's
cycles with the bytes. This folder has the decoder, the tools that
measured it, and the steps that reproduce the figures of the issue. The
figures themselves are in the issue.

## What is here

| Path | What it is |
|---|---|
| `MAAT_fast.S` | The decoder, k = 2: a build for any ring, and one for a ring of N bytes on a boundary of 256 (`MAAT_ALIGNED` N, even, at most 256) |
| `rig.py` | Cycles a refill and an output byte of a decoder on MAAT files, every output byte compared with `bin/dmaat` |
| `constants.py` | The cycles of each kind of token and cut on each decoder, which the weighted parse uses |
| `bottom.py` | Bytes and cycles of runs against a first run, in all and as the mean of the tunes |
| `repack/` | Packs every live column of DTX4 and DTX5 tune files again, at a period, a ring, a one-byte reach and a weight |

The Go packer in `go/maat` has the parse: `Options.Near` is the furthest
offset of the one-byte form, and `Options.Weight`, `Refill` and `Ring`
weigh the cycles of `MAAT_fast.S` with the bytes: each token, a cut at a
refill's end, a match whose source is behind the ring's first byte, and
a cut at the ring's end where the ring is not a multiple of the refill.
With the four at 0 the packer writes the streams it writes without them;
the Java and C# packers do not have them yet.

## The ring

The build for a ring of N bytes on a boundary of 256 reads a source with
one byte add, at any even N up to 256. Where N is a multiple of the
refill, the ring ends where a refill ends, and the caller makes one call
a refill: 120 or 240 bytes at 30 rows of k = 2. At 128 or 256 bytes the
caller splits a refill at the ring's end, every 64/15 or 128/15 refills,
and the parse prices a token cut there.

## The stream the decoder reads

The decoder reads a stream of version 3 whose one-byte match offset counts
bytes, not units: `rig.py` rewrites a one-byte offset of n units as 2n
bytes. A file whose one-byte offsets are at most 127 units can be
rewritten, which `-near 127` sets in `repack`; a match further back is in
the long form, whose offset counts bytes already. The rewrite changes one
byte in place for each such match, so calls and copies keep their
offsets.

## Reproducing the figures

YMXR in a checkout beside this one, at `../YMXR`, converts the dumps of
its `ym/test` folder; `repack` needs it, and DTX's Go module, through
`repack/go.mod`. From the root of this checkout:

    (cd ../YMXR/go && go build -o /tmp/ym-to-ymxr ./cmd/ym-to-ymxr)
    mkdir -p /tmp/tunes /tmp/today /tmp/w32
    i=0; for y in ../YMXR/ym/test/*.ym; do
        i=$((i+1)); /tmp/ym-to-ymxr -dtx5 < "$y" > /tmp/tunes/$i.ymxr
    done

Then today's parse and a weighted one at a ring of 256 bytes and 30 rows,
decoded by MAAT_wrap.S and by the aligned build:

    (cd proto/repack && go build -o /tmp/repack .)
    /tmp/repack -p 30 -n 256 /tmp/today /tmp/tunes/*.ymxr
    /tmp/repack -p 30 -n 256 -near 127 -w 32 /tmp/w32 /tmp/tunes/*.ymxr
    PERFILE=/tmp/today.txt python3 proto/rig.py wrap /tmp/today/*.maat
    PERFILE=/tmp/w32.txt python3 proto/rig.py fast256 /tmp/w32/*.maat
    python3 proto/bottom.py /tmp/today.txt /tmp/w32.txt
    python3 proto/constants.py

For a ring of 120 bytes, run `repack` with `-n 120` and `rig.py` with
`fast120`. The tunes are numbered in the order of their names, as in the
issue. `rig.py` decodes the first pass and three passes of the loop
section; `REPEATS` sets another count. Each run of `rig.py` is one
process at a full core: run a few at a time.
