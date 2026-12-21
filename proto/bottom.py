#!/usr/bin/env python3
"""The stream bytes and the cycles an output byte of each run against the
first, in all and as the mean of the tunes' ratios, from the PERFILE
lines of proto/rig.py. A tune is the name of a file up to "-c".

    python3 proto/bottom.py base.txt run.txt ...
"""

import collections
import os
import statistics
import sys


def tunes(path):
    t = collections.defaultdict(lambda: [0, 0, 0])
    for line in open(path):
        name, cyc, out, stream = line.rsplit(None, 3)
        tune = os.path.basename(name).split("-c")[0]
        t[tune][0] += int(cyc)
        t[tune][1] += int(out)
        t[tune][2] += int(stream)
    return t


def main():
    base = tunes(sys.argv[1])
    bc = sum(v[0] for v in base.values()) / sum(v[1] for v in base.values())
    bb = sum(v[2] for v in base.values())
    print("%-24s %7s %8s %8s %8s %8s %8s" % ("run", "bytes", "total", "tune mean",
                                              "c/B", "total", "tune mean"))
    for path in sys.argv[1:]:
        t = tunes(path)
        assert set(t) == set(base), path
        c = sum(v[0] for v in t.values()) / sum(v[1] for v in t.values())
        b = sum(v[2] for v in t.values())
        db = [t[k][2] / base[k][2] - 1 for k in t]
        dc = [(t[k][0] / t[k][1]) / (base[k][0] / base[k][1]) - 1 for k in t]
        print("%-24s %7d %+7.1f%% %+7.1f%% %8.2f %+7.1f%% %+7.1f%%" % (
            path, b, 100 * (b / bb - 1), 100 * statistics.mean(db), c,
            100 * (c / bc - 1), 100 * statistics.mean(dc)))


if __name__ == "__main__":
    main()
