#!/usr/bin/env python3
"""The live columns of YM dumps, as files for proto/rows/pack.

    python3 proto/rows/columns.py [-unheard] [-every n] dumps-dir columns-dir

A dump is a table of a row a frame and a column a register, cut to a multiple
of 4 rows as in DTX's bench. Dump NN, in the order of the names, is written as
columns-dir/NN-cMM.col for every register MM whose value changes, a byte a
row. -every n reads the first dump and every n-th behind it.

-unheard repeats the value of the row before in a register that nobody
hears: the tone period of a voice whose volume is 0 or whose tone is off in
the mixer, the noise period while each voice is at volume 0 or has its noise
off, and the envelope period while every volume is fixed. A period whose
high bits are the flags of a timer effect is left as it is. The table then
differs from the dump in those rows, and a tone may return at another phase:
the counter of the chip runs on in silence.

The dumps are read by research/ym.py of DTX, from a checkout beside this one
or from $DTX.
"""

import argparse
import os
import sys
from pathlib import Path

DTX = Path(os.environ.get("DTX", Path(__file__).resolve().parents[3] / "DTX"))
sys.path.insert(0, str(DTX / "research"))

MIXER, NOISE, VOLUME, ENVELOPE = 7, 6, 8, (11, 12)


def unheard(columns, row):
    """The registers nobody hears in a row."""
    at = [c[row] for c in columns]
    silent = [at[VOLUME + v] & 0x1F == 0 for v in range(3)]
    out = []
    for v in range(3):
        fine, coarse = 2 * v, 2 * v + 1
        if (silent[v] or at[MIXER] >> v & 1) and not at[coarse] & 0xF0:
            out += [fine, coarse]
    if (all(silent[v] or at[MIXER] >> v + 3 & 1 for v in range(3))
            and not at[NOISE] & 0xE0):
        out.append(NOISE)
    if not any(at[VOLUME + v] & 0x10 for v in range(3)):
        out += ENVELOPE
    return out


def main():
    words = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    words.add_argument("-unheard", action="store_true")
    words.add_argument("-every", type=int, default=1)
    words.add_argument("dumps", type=Path)
    words.add_argument("columns", type=Path)
    args = words.parse_args()
    try:
        import ym
    except ImportError:
        raise SystemExit("columns.py reads a dump with research/ym.py of DTX, "
                         "and %s does not have it: set $DTX" % DTX)
    names = sorted(n for n in os.listdir(args.dumps) if n.lower().endswith(".ym"))
    if not names:
        raise SystemExit("%s has no .ym file in it" % args.dumps)
    args.columns.mkdir(parents=True, exist_ok=True)
    if list(args.columns.glob("*.col")):
        raise SystemExit("%s has columns in it already" % args.columns)
    for t, name in enumerate(names[::args.every], 1):
        dump = ym.load(str(args.dumps / name))
        rows = dump.frames // 4 * 4
        columns = [bytearray(c[:rows]) for c in dump.columns]
        if args.unheard:
            heard = [bytes(c) for c in columns]
            for r in range(1, rows):
                for x in unheard(heard, r):
                    columns[x][r] = columns[x][r - 1]
        live = [x for x, c in enumerate(columns) if len(set(c)) > 1]
        for x in live:
            (args.columns / ("%02d-c%02d.col" % (t, x))).write_bytes(columns[x])
        print("%02d: rows %d, live columns %d, %s" % (t, rows, len(live), name))


if __name__ == "__main__":
    main()
