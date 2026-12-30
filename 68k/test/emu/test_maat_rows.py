#!/usr/bin/env python3
"""MAAT_rows.S against the columns of every file it reads.

Tables from a seeded generator are packed at version 5 by pack5, the Go
packer beside this rig, at both unit sizes and both refills, for rings from
two refills to 256 bytes, and at the ring length the packer selects. Each
file is played by the build of its unit and refill at a width of 1, 2 or 4,
with the state at an even address, from the first row on:

- every row is where the first ring has it, and is the row of the columns;
- the long at 8 bytes into the state is the row's address after every call;
- a table with a loop is played for three passes, and one without goes on for
  four periods behind its last row;
- a seek to a row leaves that row, and the rows behind it;
- the cycles of the turns of the columns are those the packer counts, for a
  table without a loop, and of a go to: the parse weighs the cycles of
  go/maat/rowcost.go;
- the longest call of a row, with the cycles of a caller beside it, is the one
  the packer reports, for a loop over every pass until its refills begin at
  the same units again, and with the options for a short longest row the
  columns are in the order that the packer reports;
- the rings, the blocks and the frames of the columns are apart from each
  other in every state;
- the tables are packed for two rings a page as well, and played by the build
  of MAAT_STRIDE = 128 where the ring is at most 128 bytes;
- some files are played by the build of the other refill, at ring lengths
  where decoders.md has the same rows for it;
- every write is in the state, of the bytes MAAT_rows.S defines, or in the
  stack, and every read of the file is before its end, for some tables with
  the state on every even address of a page;
- d6, d7 and a6 survive every call.

    python3 68k/test/emu/test_maat_rows.py

Needs go, rmac on the path or at $RMAC, and `pip install unicorn`.
"""

import gc
import math
import random
import re
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

from unicorn import (Uc, UC_ARCH_M68K, UC_HOOK_MEM_READ, UC_HOOK_MEM_WRITE,
                     UC_MEM_WRITE, UC_MODE_BIG_ENDIAN)
from unicorn.m68k_const import UC_CPU_M68K_M68000

import m68k_blocks
import maat68k as m

CODE, STACK, DONE, STATE, FILE = 0x10000, 0x20000, 0x30000, 0x40000, 0x100000
SIZES = ((CODE, 0x10000), (STACK, 0x10000), (DONE, 0x1000), (STATE, 0x80000),
         (FILE, 0x200000))
TOP = STACK + 0x8000
SURVIVE = {m.D[6]: 0x6D6D6D6D, m.D[7]: 0x7D7D7D7D}
SOURCE = (m.ROOT / "68k" / "MAAT_rows.S").read_text()
SIGNATURE = int(re.search(r"^MAAT_ROWS_SIGNATURE equ \$([0-9A-F]{8})\+MAAT_UNIT$",
                          SOURCE, re.M).group(1), 16)

# The labels whose cycles are beside the turns of the columns.
BESIDE = ("MAAT_rows_init", "MAAT_rows_seek", "maat_more", "maat_last256",
          "maat_idle", "maat_last", "maat_period", "maat_period256",
          "maat_first", "maat_outside")
TURN = 32               # the jump into a turn, at MAAT_rows_next
ROW = 8                 # where a state has the row's address


def packer(into):
    """pack5, built into the directory `into`: a function of the columns and
    the switches that returns the file and the figures it prints."""
    binary = str(Path(into, "pack5"))
    done = subprocess.run(["go", "build", "-o", binary, "."], cwd=m.HERE / "pack5",
                          capture_output=True)
    if done.returncode:
        raise SystemExit("go build of pack5: " + done.stderr.decode(errors="replace"))

    def pack(columns, *flags):
        done = subprocess.run([binary, "-c%d" % len(columns)] + list(flags),
                              input=b"".join(columns), capture_output=True)
        if done.returncode:
            raise SystemExit("pack5 %s: %s" % (" ".join(flags), done.stderr.decode()))
        *words, _, order = done.stderr.decode().split()
        figures = dict(zip(words[::2], map(int, words[1::2])))
        figures["order"] = list(map(int, order.split(",")))
        return done.stdout, figures
    return pack


def state_bytes(columns, depth, turns, ring, stride=256):
    """The bytes of a state, as MAAT_rows.S defines them."""
    if stride == 128:
        return two_rings_a_page(columns, depth, turns, ring)
    block, more = 30 + 8 * depth, max(0, columns - turns)
    largest = block + 4 * (more > 0)
    idle = 4 * (turns - columns + 1) if columns < turns else 8
    outside = largest if largest <= 256 - ring else columns * block + 4 * more
    return (16 + 256 * (columns - 1) + ring
            + max(254, idle + outside + largest - 2))


def two_rings_a_page(columns, depth, turns, ring):
    """The bytes of a state at a MAAT_STRIDE of 128."""
    beside, row = [4 * (turns - columns + 1) if columns < turns else 8], 0
    for _ in range(columns):
        row, block = row + turns - columns, 30
        if row < 0:
            row, block = row + columns, 34
        if ring + block > 128:
            beside += [block, 8 * depth]
        elif ring + block + 8 * depth > 128:
            beside.append(8 * depth)
    return 16 + 128 * columns + max(254, sum(beside) + max(beside) - 2)


def state_in_the_document():
    """The examples of doc/decoders.md have the size of the state of those
    tables, with one ring a page and with two."""
    text = " ".join((m.ROOT / "doc" / "decoders.md").read_text().split())
    found = re.search(r"A table of (\d+) columns of bytes at D = (\d+), a refill of (\d+) bytes "
                      r"and a ring of (\d+) bytes has a state of (\d+) bytes, and (\d+) with one "
                      r"ring a page\.", text)
    assert found, "decoders.md lacks the example of two rings a page"
    *table_, two, one_ = map(int, found.groups())
    for size, stride in ((two, 128), (one_, 256)):
        assert size == state_bytes(*table_, stride), "a state of %d bytes at a stride of %d, " \
            "and decoders.md has %d" % (state_bytes(*table_, stride), stride, size)
    found = re.search(r"A table of (\d+) columns of bytes at D = (\d+) and a refill of (\d+) "
                      r"bytes has a state of (\d+) bytes with a ring of (\d+) bytes, and (\d+) "
                      r"with one of (\d+)\.", text)
    assert found, "decoders.md lacks the example of a state"
    columns, depth, refill, *rings = map(int, found.groups())
    for size, ring in (rings[:2], rings[2:]):
        assert size == state_bytes(columns, depth, refill, ring), \
            "a state of %d columns and a ring of %d bytes is %d bytes, and decoders.md " \
            "has %d" % (columns, ring, state_bytes(columns, depth, refill, ring), size)


class Player:
    """A file of version 5 under MAAT_rows.S, before its first row. The build
    is for the refill of the file, or for `refill` bytes, and without the added
    match where `added` is 0."""

    def __init__(self, file, width=1, offset=0, stride=256, refill=None, added=1):
        signature, self.size, self.loop = struct.unpack(">IIi", file[:12])
        self.ring, packed, self.columns, self.depth = struct.unpack(">4H", file[12:20])
        self.refill = refill or packed
        self.unit, self.width, self.stride = signature & 0xFF, width, stride
        assert signature == SIGNATURE + self.unit, "the signature differs"
        self.turns = self.refill // width
        self.code, labels = m.assemble("MAAT_rows.S", self.unit, MAAT_REFILL=self.refill,
                                       MAAT_WIDTH=width, MAAT_STRIDE=stride,
                                       MAAT_ADDED=added)
        if self.refill == 16 and width == 1 and self.unit == 1 and stride == 256 \
                and added:
            assert self.code == m.assemble("MAAT_rows.S", None)[0], \
                "the symbols at their defaults differ from the default"
        self.at = {n: a for n, a in labels.items()
                   if n in ("MAAT_rows_init", "MAAT_rows_next", "MAAT_rows_seek")
                   or n.startswith("maat_")}
        self.mu = Uc(UC_ARCH_M68K, UC_MODE_BIG_ENDIAN)
        self.mu.ctl_set_cpu_model(UC_CPU_M68K_M68000)
        for address, size in SIZES:
            self.mu.mem_map(address, size)
        self.state = STATE + offset
        self.state_end = self.state + state_bytes(self.columns, self.depth, self.turns, self.ring,
                                                  stride)
        self.file_end = FILE + len(file)
        self.wrong = []
        self.mu.mem_write(CODE, self.code)
        self.mu.mem_write(FILE, file)
        self.mu.hook_add(UC_HOOK_MEM_READ | UC_HOOK_MEM_WRITE, self._access)
        self.counter = m68k_blocks.Counter(self.mu)
        for register, value in SURVIVE.items():
            self.mu.reg_write(register, value)
        self.init = self.call("MAAT_rows_init", a1=FILE)
        self.apart()
        self.rows = 0

    def _access(self, mu, access, address, size, value, data):
        if (size > 1 and address & 1
                or not (self.state <= address < self.state_end
                        or STACK <= address < TOP
                        or access != UC_MEM_WRITE and FILE <= address < self.file_end)):
            self.wrong.append((access == UC_MEM_WRITE, hex(address), size))

    def apart(self):
        """Behind a start, the rings, the blocks and the frames of every
        column without an open call are parts of the state that do not
        overlap."""
        def long(at):
            return struct.unpack(">I", self.mu.mem_read(at, 4))[0]
        at, parts = long(long(self.state) + 4), []
        for _ in range(self.columns):
            block = at + 4 * (long(at) == CODE + self.at["maat_more"])
            ring, frames = long(block + 12), long(block + 24)
            parts += [(at, block + 30, "a block"), (ring, ring + self.ring, "a ring")]
            if self.depth and long(block + 20) == 0:
                parts.append((frames - 8 * self.depth, frames, "a stack of frames"))
            at = long(block + 4)
        parts.sort()
        assert self.state + 16 <= parts[0][0] and parts[-1][1] <= self.state_end, \
            "a part is outside the state"
        for one, other in zip(parts, parts[1:]):
            assert one[1] <= other[0], "%s at %x overlaps %s at %x" % (
                one[2], one[0], other[2], other[0])

    def call(self, label, **registers):
        """A call with registers named d0..a1: its cycles."""
        mu = self.mu
        for name, value in registers.items():
            mu.reg_write((m.D if name[0] == "d" else m.A)[int(name[1])], value)
        mu.reg_write(m.A[6], self.state)
        mu.mem_write(TOP - 4, struct.pack(">I", DONE))
        mu.reg_write(m.A[7], TOP - 4)
        before = self.counter.cycles
        mu.emu_start(CODE + self.at[label], DONE, count=50_000_000)
        self.counter.settle()
        assert not self.wrong, "a write or a read outside its memory, or at an odd " \
            "address: %s" % self.wrong[:4]
        assert mu.reg_read(m.A[7]) == TOP, "the stack moved"
        assert mu.reg_read(m.A[6]) == self.state, "a6 changed"
        for register, value in SURVIVE.items():
            assert mu.reg_read(register) == value, "a register the call leaves alone changed"
        return self.counter.cycles - before

    def next(self):
        """The next row: its cycles."""
        self.rows += 1
        return self.call("MAAT_rows_next")

    def row(self, row):
        """The values of the row a1 points at, which is row `row`."""
        a1 = self.mu.reg_read(m.A[1])
        assert a1 % 256 == row * self.width % self.ring, "a1 is %x at row %d" % (a1, row)
        kept, = struct.unpack(">I", self.mu.mem_read(self.state + ROW, 4))
        assert kept == a1, "the state has the row at %x, and a1 is %x at row %d" % (
            kept, a1, row)
        got = self.mu.mem_read(a1, self.stride * (self.columns - 1) + self.width)
        return [bytes(got[self.stride * j:self.stride * j + self.width])
                for j in range(self.columns)]

    def counted(self):
        """The cycles of the turns of the columns so far."""
        beside = self.counter.labels(self.at, CODE)
        periods, idle = self.rows // self.turns + 1, max(0, self.turns - self.columns)
        idles = idle * periods - (idle > 0)     # the last one is in the next row
        return self.counter.cycles - sum(beside[n] for n in BESIDE) - TURN * idles


def rows_counted(p, size):
    """The rows the packer counts for the longest one: those of the table, and
    of a loop every pass until the refills begin at the same units again, at
    least four. A loop that fits in the ring has copies, and a pass is one of
    them all. `size` is the bytes of a column."""
    if p.loop < 0:
        return -(-size // p.width)
    first = p.loop
    if size - p.loop <= p.ring:
        first, copy = size, size - p.loop
        size += -(-1024 * p.unit // copy) * copy
    rows = (size - first) // p.width
    passes = max(4, p.turns // math.gcd(rows, p.turns) + 1)
    return size // p.width + (passes - 1) * rows


def play(file, columns, width=1, offset=0, passes=3, seeks=(), stride=256, refill=None,
         added=1):
    """The player of a file at the end of its table, or of `passes` passes of
    its loop, with the cycles of every row, and every row compared. Behind them
    the rows go on, up to those the packer counts."""
    p = Player(file, width, offset, stride, refill, added)
    padded = [m.padded(c, p.unit) for c in columns]
    behind = rows_counted(p, len(padded[0]))
    if p.loop >= 0:
        padded = [c + (passes - 1) * c[p.loop:] for c in padded]
    rows = len(padded[0]) // width
    costs = []
    for r in range(-(-rows // p.turns) * p.turns):
        costs.append(p.next())
        if r < rows:
            want = [c[r * width:(r + 1) * width] for c in padded]
            assert p.row(r) == want, "row %d is %s, and the columns have %s" % (
                r, p.row(r), want)
    counted = p.counted()
    for _ in range(4 * p.turns if p.loop < 0 else behind - len(costs)):
        costs.append(p.next())
    for row in seeks:
        p.call("MAAT_rows_seek", d0=row)
        for r in range(row, min(row + 2 * p.turns, rows)):
            if r > row:
                p.next()
            assert p.row(r) == [c[r * width:(r + 1) * width] for c in padded], \
                "row %d behind a seek to %d" % (r, row)
    return p, costs[:behind], counted


def every_place(pack, rnd):
    """Tables played for two periods with the state on every even address of
    a page: with the blocks of the columns between the rings, two of them
    between two rings, behind them at a ring of 256 bytes, and with more
    columns than rows in a refill, then with two rings a page. How many of
    these it played."""
    played = 0
    for columns, ring, stride in ((13, 160, 256), (13, 192, 256), (26, 64, 256), (26, 256, 256),
                                  (33, 96, 256), (40, 256, 256), (13, 128, 128), (26, 64, 128),
                                  (26, 96, 128), (40, 96, 128)):
        data = table(rnd, columns, 640)
        file, _ = pack(data, "-k1", "-f32", "-n%d" % ring)
        want = [[c[r:r + 1] for c in data] for r in range(64)]
        for offset in range(0, 256, 2):
            p = Player(file, 1, offset, stride)
            for r in range(64):
                p.next()
                assert p.row(r) == want[r], "row %d of %d columns at %d differs, a ring " \
                    "every %d bytes" % (r, columns, offset, stride)
            played += 1
            del p
        gc.collect()
    return played


def other_refill(pack, rnd):
    """Files played by the build of the other refill: 32 in the build of 16,
    and 16 in the build of 32 at a ring of a multiple of 32 bytes, from 64 on
    (decoders.md). How many of these it played."""
    played = 0
    for unit in (1, 2):
        for packed, build, ring in ((32, 16, 64), (32, 16, 224), (16, 32, 64), (16, 32, 224)):
            data = table(rnd, 14, 640)
            file, _ = pack(data, "-k%d" % unit, "-f%d" % packed, "-n%d" % ring)
            assert struct.unpack(">HH", file[12:16]) == (ring, packed), "the header differs"
            try:
                play(file, data, seeks=(0, rnd.randrange(640)), refill=build)
            except AssertionError as problem:
                raise SystemExit("a file for refills of %d bytes, a ring of %d and k = %d in the "
                                 "build of %d: %s" % (packed, ring, unit, build, problem))
            played += 1
            gc.collect()
    return played


def go_to(pack, unit):
    """The cycles of a go to: a column of one value whose loop is copies of
    it, up to the turn that reads the go to, against the packer's count, which
    has the go to and the start of that turn."""
    file, figures = pack([bytes(64)], "-k%d" % unit, "-n64", "-r0")
    p = Player(file)
    for _ in range(64 + 1024 * unit - p.turns):
        p.next()
    return figures["cycles"] - p.counted() - {1: 156, 2: 148}[unit]


def table(rnd, columns, rows):
    """A table with the shapes of a register dump: steps, a melody with
    variations, a vibrato on two notes, noise, runs, and a column that
    repeats another one some rows later."""
    out = []
    phrase = [rnd.randrange(30, 220) for _ in range(rnd.choice((24, 48, 96)))]
    for j in range(columns):
        kind = rnd.randrange(6)
        if kind == 0:
            step = rnd.randrange(3, 40)
            column = [(r // step * 7 + j) % 16 for r in range(rows)]
        elif kind == 1:
            column = [phrase[r % len(phrase)] ^ (rnd.randrange(8) if r % 97 == 5 else 0)
                      for r in range(rows)]
        elif kind == 2:
            wave = [0, 1, 2, 3, 2, 1, 0, 255, 254, 253, 254, 255]
            column = [((100 if r // 64 % 3 else 140) + wave[r % 12]) % 256 for r in range(rows)]
        elif kind == 3:
            column = [rnd.randrange(256) for _ in range(rows)]
        elif kind == 4:
            column, value = [], 0
            while len(column) < rows:
                value = rnd.randrange(256)
                column += [value] * rnd.randrange(1, 300)
            column = column[:rows]
        else:
            source, shift = out[rnd.randrange(j)] if j else bytes(rows), rnd.randrange(1, 400)
            column = [source[max(0, r - shift)] for r in range(rows)]
        out.append(bytes(column))
    return out


def one(pack, data, flags, width, rnd, busy=()):
    """A table packed under the flags and played by the build the packer
    reports, with a seek to the first row and one to any row: the player and
    the cycles of every row. `busy` is the cycles of a caller in each row, over
    again from the first."""
    flags = flags + ["-width%d" % width]
    if busy:
        flags += ["-busy" + ",".join(map(str, busy))]
    file, figures = pack(data, *flags)
    assert busy or figures["order"] == list(range(len(data))), "the columns are out of order"
    data = [data[j] for j in figures["order"]]
    name = "%d columns of %d bytes, %s" % (len(data), len(data[0]), " ".join(flags))
    try:
        p, costs, counted = play(file, data, width, 2 * rnd.randrange(130),
                                 seeks=(0, rnd.randrange(len(data[0]) // width)),
                                 stride=figures["stride"], added="-noadded" not in flags)
    except AssertionError as problem:
        raise SystemExit("%s: %s" % (name, problem))
    if p.loop < 0 and counted != figures["cycles"]:
        raise SystemExit("%s: %d cycles, and the packer counts %d" % (
            name, counted, figures["cycles"]))
    beside = [busy[n % len(busy)] if busy else 0 for n in range(len(data[0]) // width)]
    beside += [0] * (len(m.padded(data[0], p.unit)) // width - len(beside))
    body = len(beside) - p.loop // width
    while len(beside) < len(costs):
        beside.append(beside[-body])
    longest = max(map(sum, zip(costs, beside)))
    if longest != figures["longest"]:
        raise SystemExit("%s: the longest row is %d cycles, and the packer has %d" % (
            name, longest, figures["longest"]))
    assert p.depth == figures["depth"], name
    state = state_bytes(p.columns, p.depth, p.refill, p.ring, p.stride)
    assert state == figures["state"], "%s: a state of %d bytes, and the packer has %d" % (
        name, state, figures["state"])
    return p, costs


def main():
    state_in_the_document()
    rnd = random.Random(5)
    files = loops = rows = wide = halves = short = lacks = 0
    deepest = 0
    with tempfile.TemporaryDirectory() as work:
        pack = packer(work)
        for unit, cycles in ((1, 144), (2, 92)):
            assert go_to(pack, unit) == cycles, "a go to is %d cycles at k = %d" % (
                go_to(pack, unit), unit)
        shapes = [(1, 4), (1, 1000), (2, 8), (3, 12), (5, 100), (8, 1500), (16, 300), (17, 260),
                  (33, 160), (40, 96), (12, 1200)]
        for number, (columns, size) in enumerate(shapes):
            data = table(rnd, columns, size)
            for unit in (1, 2):
                for refill in (16, 32):
                    width = rnd.choice((1, 1, 2, 4))
                    rings = [n for n in range(2 * refill, 257, refill)]
                    loop = rnd.choice((0, size // 3, size - 2 * width, size - 4 * width - 4))
                    loop = max(0, loop // 4 * 4)
                    for ring, begin in ((rnd.choice(rings), -1), (0, -1), (rnd.choice(rings), loop)):
                        flags = ["-k%d" % unit, "-f%d" % refill, "-n%d" % ring]
                        if begin >= 0:
                            flags += ["-r%d" % begin]
                        if rnd.randrange(8) == 0:
                            flags += ["-plain"]
                        if rnd.randrange(3) == 0:
                            flags += ["-noadded"]
                        busy = ()
                        if rnd.randrange(3) == 0:
                            flags += ["-extra%d" % rnd.choice((10, 30, 200))]
                            if rnd.randrange(2):
                                busy = [rnd.randrange(rnd.choice((600, 3000)))
                                        for _ in range(rnd.randrange(1, 60))]
                        for pairs in ([], ["-pairs"]) if ring <= 128 else ([],):
                            p, costs = one(pack, data, flags + pairs, width, rnd, busy)
                            assert ring in (0, p.ring) and (p.stride == 128) == (
                                p.ring <= 128 and pairs != []), "a stride of %d" % p.stride
                            files, rows = files + 1, rows + len(costs)
                            loops += begin >= 0
                            wide += p.columns > p.turns
                            halves += p.stride == 128
                            short += "-extra" in " ".join(flags)
                            lacks += "-noadded" in flags
                            deepest = max(deepest, p.depth)
                            del p
                            gc.collect()  # the emulator, before the next pack5 is forked
            print("  %2d columns of %4d bytes at k = 1 and 2" % (columns, size), flush=True)
        places = every_place(pack, rnd)
        others = other_refill(pack, rnd)
    assert deepest > 1, "no file opened a call inside a span"
    assert wide, "every table had a turn a row at most"
    print("test_maat_rows: %d files play as packed, %d of them with a loop for three passes, "
          "%d with more columns than rows in a refill, %d with two rings a page, %d packed "
          "for a short longest row, and %d without the added match: %d rows, %d with the state on every even address of a page, "
          "and %d in the build of the other refill" % (
              files, loops, wide, halves, short, lacks, rows, places, others))
    return 0


if __name__ == "__main__":
    sys.exit(main())
