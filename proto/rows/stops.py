#!/usr/bin/env python3
"""An estimate of a stop token: the costliest row of every table where the
packer ends the work of a row at a budget of cycles, and the next row goes on
with it before the refill of its slot.

    python3 proto/rows/rig.py -q -costs costs.json packs-dir
    python3 proto/rows/stops.py costs.json

rows.S does not have the token. The refills of a period write what the next
period reads, so a refill may end in a later row of its period. The estimate
starts from the measured cycles of every row. The least budget of a table is
the lowest at which the refills of each period end in its rows.
"""

import json
import sys
from pathlib import Path

ROW = 92        # an idle row: the cycles beside the work of a slot
STOP = 230      # the cycles of a stop and of going on
EARLY = 350     # the most cycles a stop comes early, since it is at a token
BYTES = 2       # a stop in the stream


def stops(work, turns, budget):
    """The stops of a period whose refills cost `work`, or None where they do
    not end in its rows."""
    work, at, count = list(work), 0, 0
    for row in range(turns):
        left = budget - ROW
        while at <= min(row, len(work) - 1):
            if work[at] > left:
                part = left - STOP // 2 - EARLY
                if part > 0:
                    work[at] += STOP // 2 - part
                count += 1
                break
            left -= work[at]
            at += 1
    return count if at == len(work) else None


def least(periods, turns):
    """The least budget of a table, to 4 cycles."""
    budget = 400
    for work in periods:
        while stops(work, turns, budget) is None:
            budget += 4
    while any(stops(work, turns, budget) is None for work in periods):
        budget += 4
    return budget


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: stops.py costs.json")
    tables = json.loads(Path(sys.argv[1]).read_text())
    rows = sum(t["rows"] for t in tables)
    size = sum(t["bytes"] for t in tables)
    most = [max(t["costs"]) for t in tables]
    print("measured: costliest row %d, mean of the tables %.0f"
          % (max(most), sum(most) / len(most)))
    work = [[[c - ROW for c in t["costs"][i:i + t["refill"]][:t["slots"]]]
             for i in range(0, t["rows"], t["refill"])] for t in tables]
    budgets = [least(w, t["refill"]) for w, t in zip(work, tables)]
    for more in (0, 100, 200, 300):
        count = sum(stops(p, t["refill"], b + more) or 0
                    for w, t, b in zip(work, tables, budgets) for p in w)
        print("the least budget and %3d: costliest row %d, mean of the tables "
              "%.0f, %d stops, %+.1f%% bytes, %+.1f cycles a row" % (
                  more, max(budgets) + more, sum(budgets) / len(budgets) + more,
                  count, 100 * BYTES * count / size, STOP * count / rows))


if __name__ == "__main__":
    main()
