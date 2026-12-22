#!/usr/bin/env python3
"""The packer and rows.S on small tables made here: every row equal, at each
unit, over rings, refills, loops and the parts of the format.

    python3 proto/rows/check.py

The columns are from a seeded generator: vibrato on several notes, slides,
volume curves, long stretches of one value, and random bytes. A table of 16
columns has a slot in every turn of a refill of 16 rows, and one of 1 column
has 15 idle turns: the tunes of README.md have neither. It needs go, rmac and
unicorn, and ends in less than a minute.
"""

import json
import random
import subprocess
import tempfile
from pathlib import Path

import rig

HERE = Path(__file__).resolve().parent


def column(r, rows):
    """A column of sections, each of one kind."""
    notes = [r.randrange(20, 230) for _ in range(5)]
    curves = [[r.randrange(16) for _ in range(r.randrange(6, 40))]
              for _ in range(3)]
    out = []
    while len(out) < rows:
        n, kind = r.randrange(5, 120), r.randrange(6)
        if kind == 0:
            note, depth = r.choice(notes), r.randrange(1, 5)
            out += [note + abs(i % (4 * depth) - 2 * depth) for i in range(n)]
        elif kind == 1:
            note, step = r.choice(notes), r.choice((-3, -1, 1, 2))
            out += [note + step * i & 255 for i in range(n)]
        elif kind == 2:
            curve, level = r.choice(curves), r.randrange(4)
            out += [curve[min(i, len(curve) - 1)] + level for i in range(n)]
        elif kind == 3:
            out += [r.choice(notes)] * r.randrange(100, 400)
        elif kind == 4 and len(out) > 300:
            back = r.randrange(1, 300)
            out += [out[-back] for _ in range(n)]
        else:
            out += [r.randrange(256) for _ in range(r.randrange(1, 40))]
    return bytes(out[:rows])


def cases():
    """The tables, as columns and rows, with the flags of the packer."""
    parts = [[], ["-adds", "0"], ["-apart"], ["-nolong"], ["-noskip"],
             ["-nocalls"], ["-d", "1"], ["-w", "0"]]
    for unit in ("1", "2"):
        for part in parts + ([["-norepeats"]] if unit == "1" else []):
            yield 12, 1002, ["-k", unit] + part
        for ring in ("32", "144", "192", "240"):
            yield 11, 1002, ["-k", unit, "-n", ring]
        for loop in ("0", "0.371", "0.9"):
            yield 11, 1002, ["-k", unit, "-loop", loop]
            yield 11, 1002, ["-k", unit, "-loop", loop, "-n", "160"]
        for ring in ("256", "176"):
            yield 16, 1008, ["-k", unit, "-n", ring]
            yield 1, 1008, ["-k", unit, "-n", ring]
        yield 7, 1000, ["-k", unit, "-p", "8"]
        yield 15, 1002, ["-k", unit, "-p", "20", "-n", "240"]
        yield 13, 1002, ["-k", unit, "-p", "32", "-adds", "0"]
        yield 13, 1002, ["-k", unit, "-p", "32", "-adds", "0", "-n", "192"]
    yield 13, 1002, ["-k", "2", "-p", "32"]
    yield 32, 1002, ["-k", "2", "-p", "32", "-n", "224"]


def ended(packs):
    """The end token, behind the last token of a column: the ring then keeps
    its bytes."""
    table = json.loads((packs / "01.json").read_text())
    table["stream"] += "00" * 6
    p = rig.Player(table)
    for _ in range(len(Path(table["columns"][0]).read_bytes()) + 2 * p.refill):
        p.advance()
    ring = [p.row() for _ in range(p.ring) if p.advance()]
    if p.path() not in ("p_end", "p_idle", "p_last"):
        raise SystemExit("%s: a token behind the end" % packs)
    if ring != [p.row() for _ in range(p.ring) if p.advance()]:
        raise SystemExit("%s: a ring that changes behind the end" % packs)


def main():
    r = random.Random(68000)
    count = rows = 0
    with tempfile.TemporaryDirectory() as work:
        packer = str(Path(work, "pack"))
        subprocess.run(["go", "build", "-o", packer, "."], cwd=HERE / "pack",
                       check=True)
        for columns, length, flags in cases():
            count += 1
            tables, packs = Path(work, "t%d" % count), Path(work, "p%d" % count)
            tables.mkdir()
            for c in range(columns):
                (tables / ("01-c%02d.col" % c)).write_bytes(column(r, length))
            subprocess.run([packer] + flags + [str(tables), str(packs)],
                           check=True, capture_output=True)
            try:
                rows += rig.play(packs / "01.json")["rows"]
                if columns == 1:
                    ended(packs)
            except SystemExit as e:
                raise SystemExit("pack %s, %d columns: %s"
                                 % (" ".join(flags), columns, e))
    print("%d packs, %d rows, every row equal" % (count, rows))


if __name__ == "__main__":
    main()
