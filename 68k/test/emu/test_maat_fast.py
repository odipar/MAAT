#!/usr/bin/env python3
"""MAAT_fast.S against the input of every file it decodes.

Every input is packed at version 4 by pack4, the Go packer beside this
rig, at every unit and at a D of 1 and of 6, for rings of 256, 128 and
120 bytes, at a weight of 0 and of 128, and decoded by the build of that
unit and ring in refills of PERIOD units, as a DTX reader refills a
column: the caller splits a call where it would write past the ring's
last byte, and sets a1 back to the ring's first byte there.

At a ring of 256 bytes and a weight of 128, each input is packed too with
a loop point at a third of it, which the ring replays by rewind where the
loop is longer than the reach, and with a loop point half the reach
before its end, which the loop token plays, and decoded for three passes.
The caller splits a call at the rewind point and at the end of each
pass, saves the registers but a1 at the rewind point, and restores them
at the end of each pass.

Every file begins with the signature the decoder defines, and every byte
written is compared with the input and the repeats of its loop section.
Every call writes its budget and returns with d3 at 0 or below, the stack
of open calls is empty at the rewind point, and the calls on the stack at
once are at most D.

    python3 68k/test/emu/test_maat_fast.py

Needs go, rmac on the path or at $RMAC, and `pip install unicorn`.
"""

import re
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

import maat68k as m

PERIOD = 15             # units a refill, at most the 16 of a call at k = 2 and 4
RINGS = (256, 128, 120)
WEIGHTS = (0, 128)
PASSES = 3
SAVED = [m.D[0], m.D[1], m.D[2], m.A[0], m.A[2], m.A[4], m.A[5]]
SIGNATURE = int(re.search(r"^MAAT_SIGNATURE\s+equ\s+\$([0-9A-F]{8})\+MAAT_UNIT$",
                          (m.ROOT / "68k" / "MAAT_fast.S").read_text(), re.M).group(1), 16)


def packer(into):
    """pack4, built into the directory `into`: a function of the data and
    the switches that returns the file."""
    binary = str(Path(into, "pack4"))
    done = subprocess.run(["go", "build", "-o", binary, "."], cwd=m.HERE / "pack4",
                          capture_output=True)
    if done.returncode:
        raise SystemExit("go build of pack4: " + done.stderr.decode(errors="replace"))
    return lambda data, *flags: m.run([binary] + list(flags), data)


def build(unit, ring, depth):
    """MAAT_fast.S at `unit` for a ring of `ring` bytes and a MAAT_DEPTH of
    `depth`: at k = 2 the build without MAAT_UNIT, and at 256 bytes the
    build without MAAT_ALIGNED."""
    built = m.assemble("MAAT_fast.S", unit, MAAT_DEPTH=depth, MAAT_ALIGNED=ring)
    if unit == 2:
        assert built[0] == m.assemble("MAAT_fast.S", None, MAAT_DEPTH=depth,
                                      MAAT_ALIGNED=ring)[0], "MAAT_UNIT 2 differs from the default"
    if ring == 256:
        assert built[0] == m.assemble("MAAT_fast.S", unit, MAAT_DEPTH=depth)[0], \
            "MAAT_ALIGNED 256 differs from the default"
    return built


def decode(file, ring, total, marks):
    """The `total` units MAAT_fast.S writes of `file` through a ring of
    `ring` bytes, cut at the marks, and the most calls on the stack at
    once."""
    unit = m.header(file)[0]
    assert struct.unpack(">I", file[:4])[0] == SIGNATURE + unit, "the signature differs"
    code, labels = build(unit, ring, m.build(file))
    machine = m.Machine(code, labels, file[20:])
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, a5=m.CALLS_TOP)
    out = bytearray()
    done = 0
    saved = None
    marks = list(marks)
    while done < total:
        while marks and marks[0][0] == done:
            if marks.pop(0)[1] == "save":
                assert machine.get(m.A[5]) == m.CALLS_TOP, "a frame open at the rewind point"
                saved = [machine.get(r) for r in SAVED]
            else:
                for r, v in zip(SAVED, saved):
                    machine.set(r, v)
        step = min(PERIOD - done % PERIOD, total - done)
        if marks:
            step = min(step, marks[0][0] - done)
        start = machine.get(m.A[1])
        step = min(step, (m.RING + ring - start) // unit)
        machine.call("MAAT_resume", d3=2 * step)
        left = machine.get(m.D[3]) & 0xFFFF
        assert left == 0 or left & 0x8000, "a call returned with budget left"
        assert machine.get(m.A[1]) == start + step * unit, "a call wrote short of its budget"
        out += machine.read(start, step * unit)
        if machine.get(m.A[1]) == m.RING + ring:
            machine.set(m.A[1], m.RING)
        done += step
    return bytes(out), machine.stacked()


def main():
    count = 0
    deepest = 0
    rewound = 0
    looped = 0
    with tempfile.TemporaryDirectory() as work:
        pack = packer(work)
        for name, data in m.inputs():
            for unit in (1, 2, 4):
                want = m.padded(data, unit)
                n = len(want) // unit
                for ring in RINGS:
                    reach = ring // unit
                    for depth in m.DEPTHS:
                        for weight in WEIGHTS:
                            file = pack(data, "-k%d" % unit, "-m%d" % reach, "-d%d" % depth,
                                        "-f%d" % PERIOD, "-w%d" % weight)
                            got, stacked = decode(file, ring, n, [])
                            assert got == want, "%s k=%d ring %d -d%d -w%d: the output differs" % (
                                name, unit, ring, depth, weight)
                            assert stacked <= m.depth(file)
                            deepest = max(deepest, stacked)
                            count += 1
                ring = 256
                reach = ring // unit
                points = {n // 3}
                if n > reach:
                    points.add(n - reach // 2)
                for point in sorted(p for p in points if 0 < p < n):
                    for depth in m.DEPTHS:
                        file = pack(data, "-k%d" % unit, "-m%d" % reach, "-d%d" % depth,
                                    "-f%d" % PERIOD, "-w128", "-r%d" % point)
                        rewind = m.header(file)[2]
                        loop = n - point
                        total = n + (PASSES - 1) * loop
                        marks = []
                        if rewind is not None:
                            marks = [(rewind // unit, "save")] + [
                                (n + p * loop, "restore") for p in range(PASSES - 1)]
                            rewound += 1
                        else:
                            looped += 1
                        got, stacked = decode(file, ring, total, marks)
                        assert got == want + want[len(want) - loop * unit:] * (PASSES - 1), \
                            "%s k=%d -r%d -d%d: the output differs" % (name, unit, point, depth)
                        assert stacked <= m.depth(file)
                        count += 1
            print("  %-8s %5d bytes at k = 1, 2 and 4" % (name, len(data)))
    assert deepest > 1, "no file opened a call inside a span"
    assert rewound and looped, "%d files rewind and %d loop by the loop token" % (rewound, looped)
    print("test_maat_fast: %d files decode as packed, %d of them for %d passes: %d by rewind"
          " and %d by the loop token" % (count, rewound + looped, PASSES, rewound, looped))
    return 0


if __name__ == "__main__":
    sys.exit(main())
