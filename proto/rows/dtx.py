#!/usr/bin/env python3
"""The cycles of every row of YM dumps under a reader of DTX, on the counter
of rig.py: the figures the prototype is compared with.

    python3 proto/rows/dtx.py [-dtx 6] [-k 2] [-n 256] [-multiple 1] [-every n] dumps-dir

Each dump is written as a DTX table with dtx-write and played by the packaged
reader, a row at a time, each row against the dump. -multiple is the period
in units of 16 rows: 2 and 4 are the flags -period2 and -period4 of dtx-write.
The init runs once, and is not counted. It needs a built checkout of DTX
beside this one, or at $DTX.
"""

import argparse
import os
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "68k" / "test" / "emu"))
import m68k_blocks as blocks  # noqa: E402

DTX = Path(os.environ.get("DTX", Path(__file__).resolve().parents[3] / "DTX"))


def main():
    words = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    words.add_argument("-dtx", type=int, default=6)
    words.add_argument("-k", type=int, default=2)
    words.add_argument("-n", type=int, default=256)
    words.add_argument("-multiple", type=int, default=1)
    words.add_argument("-every", type=int, default=1)
    words.add_argument("dumps", type=Path)
    args = words.parse_args()
    args.dumps = args.dumps.resolve()
    sys.path[:0] = [str(DTX / "research"), str(DTX / "68k" / "test" / "emu")]
    os.chdir(DTX)
    import test_dtx
    import ym

    rows = size = cycles = decoder = 0
    most = []
    names = sorted(n for n in os.listdir(args.dumps) if n.lower().endswith(".ym"))
    for t, name in enumerate(names[::args.every], 1):
        dump = ym.load(str(args.dumps / name))
        table = [bytes(c[r] for c in dump.columns)
                 for r in range(dump.frames // 4 * 4)]
        text = "".join(",".join(map(str, row)) + "\n" for row in table)
        blob = test_dtx.write_table(text, args.dtx, 1, None, args.k, args.n,
                                    multiple=args.multiple)
        image, labels = test_dtx.package(blob)
        state, header = struct.unpack(">II", image[20:28])
        stride, = struct.unpack(">I", image[40:44])
        machine = test_dtx.Machine(image, state, test_dtx.base(args.dtx))
        counter = blocks.Counter(machine.mu, on=False)
        machine.call("init", a1=test_dtx.IMAGE + header)
        counter.on = True
        read = test_dtx.caller(image, header, stride)
        costs = []
        for r, row in enumerate(table):
            before = counter.cycles
            machine.call("advance")
            counter.settle()
            costs.append(counter.cycles - before)
            if read(machine, machine.mu.reg_read(test_dtx.A[1])) != row:
                raise SystemExit("%s: row %d differs" % (name, r))
        share = sum(c for n, c in counter.labels(labels, test_dtx.IMAGE).items()
                    if n.lower().startswith("maat"))
        print("%02d: rows %d, file %d, state %d, cycles a row %.1f, costliest "
              "row %d" % (t, len(table), len(blob), state,
                          sum(costs) / len(costs), max(costs)), flush=True)
        rows += len(table)
        size += len(blob)
        cycles += sum(costs)
        decoder += share
        most.append(max(costs))
    print("%d tables, every row equal: rows %d, files %d, cycles a row %.1f, "
          "of them the decoder %.1f, costliest row %d, mean of the tables %.0f"
          % (len(most), rows, size, cycles / rows, decoder / rows, max(most),
             sum(most) / len(most)))


if __name__ == "__main__":
    main()
