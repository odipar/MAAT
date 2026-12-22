#!/usr/bin/env python3
"""Plays the packs of proto/rows/pack under rows.S on an emulated 68000:
every row against the columns, and the cycles of every row.

    python3 proto/rows/rig.py [-q] [-turns] [-labels] [-costs file] packs-dir

A line a table is printed, and the sum; -q prints the sum alone. -turns adds
the rows by what their turn did, and -labels the cycles by label of rows.S.
-costs writes the cycles of every row to a file for stops.py. A table with a
loop is played with its loop twice more. A run is one process at a full core.

Every word or long at an odd address fails the run, as on a 68000. So does a
count of cycles other than the one in the pack: the parse weighs the cycles
of pack/cost.go, and they are those of rows.S. A build for 20 or 32 rows may
have branches too long for a byte, which cost 4 cycles more where they fall
through; there the count is not compared.
"""

import argparse
import collections
import json
import os
import re
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

from unicorn import (Uc, UC_ARCH_M68K, UC_HOOK_MEM_READ, UC_HOOK_MEM_WRITE,
                     UC_MODE_BIG_ENDIAN)
from unicorn.m68k_const import (UC_CPU_M68K_M68000, UC_M68K_REG_A1,
                                UC_M68K_REG_A6, UC_M68K_REG_A7)

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "68k" / "test" / "emu"))
import m68k_blocks as blocks  # noqa: E402

RMAC = os.environ.get("RMAC", "rmac")

CODE, STATE, RINGS, STACK, DONE, STREAM = (
    0x10000, 0x20000, 0x30000, 0x80000, 0x90000, 0x100000)
SIZES = ((CODE, 0x10000), (STATE, 0x10000), (RINGS, 0x10000),
         (STACK, 0x10000), (DONE, 0x1000), (STREAM, 0x40000))

# What a slot does in its turn, by the path of the token in hand, where the
# turn does not read a token.
TURNS = {"p_skip": "a whole skip", "p_match": "a whole match",
         "p_any": "a whole match", "p_fill1": "a whole match",
         "p_fill2": "a whole match", "p_lit": "a whole literal run",
         "p_add": "a whole added match", "p_add_any": "a whole added match",
         "p_idle": "idle", "p_last": "idle", "p_end": "behind the end"}

_BUILT = {}


def assemble(**symbols):
    """rows.S with its constants, as rmac assembles it: the bytes, the address
    of every label that is not local, and how many short branches were out of
    range and are widened: the longer refills need it."""
    key = tuple(sorted(symbols.items()))
    if key in _BUILT:
        return _BUILT[key]
    lines = (HERE / "rows.S").read_text().split("\n")
    with tempfile.TemporaryDirectory() as work:
        source, listing, binary = (Path(work, n) for n in ("t.s", "t.lst", "t.bin"))
        source.write_text("".join("%s equ %d\n" % item for item in key)
                          + '        include "rows.S"\n')
        widened = 0
        while True:
            Path(work, "rows.S").write_text("\n".join(lines))
            done = subprocess.run(
                [RMAC, "-m68000", "-fr", "+o3", "-i" + work, "-l*" + str(listing),
                 "-o", str(binary), str(source)], capture_output=True, text=True,
                cwd=work)
            printed = done.stdout + done.stderr
            if not done.returncode and "rror" not in printed:
                break
            wide = [int(n) - 1 for n in re.findall(
                r"rows\.S (\d+): Error: expression out of range", printed)]
            if not wide or any(".s " not in lines[n] for n in wide):
                raise SystemExit("rmac: " + printed[:2000])
            for n in wide:
                lines[n] = lines[n].replace(".s ", ".w ")
            widened += len(wide)
        at = {}
        for line in listing.read_text().splitlines():
            cell = line.split()
            for c in range(0, len(cell) - 2, 3):
                if (cell[c][0] != "." and len(cell[c + 1]) == 16
                        and cell[c + 2] in ("t", "d", "b")):
                    at[cell[c]] = int(cell[c + 1], 16)
        _BUILT[key] = binary.read_bytes(), at, widened
    return _BUILT[key]


class Player:
    """A table under rows.S, from its first row: the caller's part."""

    def __init__(self, table):
        self.refill, self.ring = table["refill"], table["ring"]
        self.code, self.at, self.widened = assemble(
            UNIT=table["unit"], RING=self.ring, REFILL=self.refill,
            REPEATS=table["repeats"], ADDS=table["adds"])
        self.slots = len(table["starts"])
        self.slot = 26 if table["adds"] else 24
        self.mu = Uc(UC_ARCH_M68K, UC_MODE_BIG_ENDIAN)
        self.mu.ctl_set_cpu_model(UC_CPU_M68K_M68000)
        for address, size in SIZES:
            self.mu.mem_map(address, size)
        self.odd = []
        self.mu.hook_add(UC_HOOK_MEM_READ | UC_HOOK_MEM_WRITE, self._aligned)
        self.mu.mem_write(CODE, self.code)
        stream = bytes.fromhex(table["stream"])
        self.mu.mem_write(STREAM, stream + bytes(64))
        self.counter = blocks.Counter(self.mu)
        state = self._state(table["starts"], max(1, table["frames"]))
        self.state_bytes = len(state)
        self.mu.mem_write(STATE, state)
        self.mu.reg_write(UC_M68K_REG_A6, STATE)
        # the first period of every ring, before the table's first row
        self.begin = [self.advance() for _ in range(self.refill)]

    def _aligned(self, mu, access, address, size, value, data):
        if size > 1 and address & 1:
            self.odd.append(address)

    def _state(self, starts, frames):
        """The state of README.md: a skip at its end in every slot, a path for
        every turn behind the last slot, and the frames."""
        idle = self.refill - self.slots
        if idle < 0:
            raise SystemExit("%d columns, and a refill of %d rows has a turn "
                             "for %d" % (self.slots, self.refill, self.refill))
        stacks = STATE + 10 + self.slot * self.slots + 4 * max(1, idle)
        # the row steps before it is read, and is the first of a ring at row 0
        row = RINGS + (256 - self.refill) % 256 - 1
        out = struct.pack(">IIBB", STATE + 10, row, 0, 0)
        for j, start in enumerate(starts):
            out += struct.pack(
                ">IhHIIII", CODE + self.at["p_skip"], 0, 0, RINGS + 256 * j,
                STREAM + start, 0, stacks + 8 * frames * (j + 1))
            out += bytes(self.slot - 24)
        if idle:
            out += struct.pack(">I", CODE + self.at["p_idle"]) * (idle - 1)
            out += struct.pack(">I", CODE + self.at["p_last"])
        else:
            out += struct.pack(">I", CODE + self.at["p_period"])
        return out + bytes(8 * frames * self.slots)

    def advance(self):
        """A call of rows_advance: its cycles."""
        stack = STACK + 0x8000
        self.mu.mem_write(stack - 4, struct.pack(">I", DONE))
        self.mu.reg_write(UC_M68K_REG_A7, stack - 4)
        before = self.counter.cycles
        self.mu.emu_start(CODE + self.at["rows_advance"], DONE, count=100000)
        self.counter.settle()
        if self.odd:
            raise SystemExit("a word or long at the odd address %x" % self.odd[0])
        return self.counter.cycles - before

    def counted(self, costs):
        """The cycles of the turns of the slots, which the packer counts: the
        calls so far without the idle ones and without the path p_period,
        which steps the phase where every turn has a slot."""
        turns = sum(c for r, c in enumerate(self.begin + costs)
                    if r % self.refill < self.slots)
        return turns - self.counter.labels(self.at, CODE)["p_period"]

    def row(self):
        """The row the last call left at a1: its address and its bytes, one a
        page of 256."""
        a1 = self.mu.reg_read(UC_M68K_REG_A1)
        return a1, bytes(self.mu.mem_read(a1, 256 * (self.slots - 1) + 1))[::256]

    def path(self):
        """The label of the path of the next turn, of the first slot where
        p_period comes before it."""
        slot, = struct.unpack(">I", self.mu.mem_read(STATE, 4))
        path, = struct.unpack(">I", self.mu.mem_read(slot, 4))
        if path == CODE + self.at["p_period"]:
            path, = struct.unpack(">I", self.mu.mem_read(STATE + 10, 4))
        return next(n for n, a in self.at.items()
                    if a == path - CODE and n.startswith("p_"))


def play(path, turns=None):
    """The table of a pack, played to its end."""
    table = json.loads(Path(path).read_text())
    columns = [Path(name).read_bytes() for name in table["columns"]]
    loop = table["loop"]
    if loop >= 0:
        columns = [c + 2 * c[loop:] for c in columns]
    rows = len(columns[0])
    p = Player(table)
    if turns is not None:
        p.counter.mark = CODE + p.at["t_token"]
    costs = []
    calls = -(-rows // p.refill) * p.refill
    for r in range(calls):
        if turns is not None:
            kind, p.counter.marked = TURNS[p.path()], False
        costs.append(p.advance())
        if r >= rows:
            continue
        a1, got = p.row()
        want = bytes(c[r] for c in columns)
        if a1 != RINGS + r % p.ring or got != want:
            raise SystemExit("%s: row %d is %s at %x, and the table has %s"
                             % (path, r, got.hex(), a1, want.hex()))
        if turns is not None:
            sums = turns["reads tokens" if p.counter.marked else kind]
            sums[0] += 1
            sums[1] += costs[-1]
    if loop < 0 and not p.widened and p.counted(costs) != table["cycles"]:
        raise SystemExit("%s: %d cycles, and the packer counted %d"
                         % (path, p.counted(costs), table["cycles"]))
    return dict(name=Path(path).stem, rows=rows, slots=p.slots, refill=p.refill,
                ring=p.ring, bytes=len(table["stream"]) // 2,
                state=p.state_bytes, rings=256 * (p.slots - 1) + p.ring,
                code=len(p.code), costs=costs[:rows], player=p)


def main():
    words = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    words.add_argument("-q", action="store_true")
    words.add_argument("-turns", action="store_true")
    words.add_argument("-labels", action="store_true")
    words.add_argument("-costs")
    words.add_argument("packs")
    args = words.parse_args()
    turns = collections.defaultdict(lambda: [0, 0]) if args.turns else None
    labels = collections.Counter()
    out = []
    for path in sorted(Path(args.packs).glob("*.json")):
        o = play(path, turns)
        p = o.pop("player")
        labels.update(p.counter.labels(p.at, CODE))
        out.append(o)
        if not args.q:
            print("%s: ring %d, slots %d, rows %d, bytes %d, cycles a row "
                  "%.1f, costliest row %d, state %d, rings %d" % (
                      o["name"], o["ring"], o["slots"], o["rows"], o["bytes"],
                      sum(o["costs"]) / o["rows"], max(o["costs"]), o["state"],
                      o["rings"]), flush=True)
    if not out:
        raise SystemExit("%s does not have a pack in it" % args.packs)
    rows = sum(o["rows"] for o in out)
    cycles = sum(sum(o["costs"]) for o in out)
    most = [max(o["costs"]) for o in out]
    print("%d tables, every row equal: rows %d, bytes %d, cycles a row %.1f, "
          "costliest row %d, mean of the tables %.0f, state %.0f, rings %.0f, "
          "code %d"
          % (len(out), rows, sum(o["bytes"] for o in out), cycles / rows,
             max(most), sum(most) / len(out),
             sum(o["state"] for o in out) / len(out),
             sum(o["rings"] for o in out) / len(out), out[0]["code"]))
    for kind, (n, c) in sorted((turns or {}).items(), key=lambda t: -t[1][1]):
        print("  %-20s %5.1f%% of the rows, %4.0f cycles each, %5.1f%% of the "
              "cycles" % (kind, 100 * n / rows, c / n, 100 * c / cycles))
    if args.labels:
        for name, c in labels.most_common():
            print("  %-14s %6.1f cycles a row" % (name, c / rows))
    if args.costs:
        Path(args.costs).write_text(json.dumps(out))


if __name__ == "__main__":
    main()
