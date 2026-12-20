#!/usr/bin/env python3
"""Cycles of a ring decoder on MAAT files of one k, over the first pass
and REPEATS passes of the loop section (3 where it is not set), against
the output of dmaat -r, or for a file of version 4 against the column
file.col beside it, which repack writes.

    python3 proto/rig.py wrap|fastN file.maat ...

wrap is 68k/MAAT_wrap.S on each file as written. fastN is
proto/MAAT_fast.S for a ring of N bytes on a boundary of 256, fast256 or
fast120 say, on a file of version 4 as written, and on one of version 3
at k = 2 rewritten in the jump form. Each column is decoded in calls of P
units, the period its header records, through a ring of M*k bytes: a
call is split where the output reaches R or O, or
where it would write past the ring's last byte, and a1 is set back to the
ring's first byte there. A rewind saves the state registers but a1 where
the output reaches R and restores them at O, as DTX does.

Where PERFILE is set, a line a file is appended to it: the path, the
cycles, the output bytes and the stream bytes.
"""

import bisect
import collections
import os
import statistics
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "68k" / "test" / "emu"))
import maat68k as m  # noqa: E402
import m68k_cycles  # noqa: E402

BUILDS = {"wrap": (ROOT / "68k" / "MAAT_wrap.S", {})}


def build(kind):
    """The source and symbols of a build: fastN is the aligned build for a
    ring of N bytes."""
    if kind.startswith("fast") and kind[4:].isdigit():
        return ROOT / "proto" / "MAAT_fast.S", {"MAAT_ALIGNED": int(kind[4:])}
    return BUILDS[kind]
REPEATS = int(os.environ.get("REPEATS", "3"))

BY_PC = collections.Counter()
settled = m68k_cycles.Cycles._settle


def settle(self, next_pc):
    pending = self.pending
    before = self.cycles
    settled(self, next_pc)
    if pending is not None:
        BY_PC[pending[0]] += self.cycles - before


m68k_cycles.Cycles._settle = settle


def in_jump(stream):
    """A stream of version 3 in the jump form of proto/MAAT_fast.S: the
    control byte of a match or copy of n units 256 - 2n, each one-byte
    offset of o units 256 - 2o, and a literal run of n units $01 and 256 -
    2n."""
    s = bytearray(stream)
    p = 0
    while p < len(s):
        c = s[p]
        if c == 0x80:
            n = s[p + 1]
            assert n <= 127, "a literal run of %d units" % n
            s[p], s[p + 1] = 0x01, 256 - 2 * n
            p += 2 + 2 * n
        elif c == 0:
            p += 4
        else:
            assert c <= 63, "a match or copy of %d units" % c
            s[p] = 256 - 2 * c
            if s[p + 1] == 0:
                p += 4
                continue
            back = 256 - s[p + 1]
            assert back <= 127, "a one-byte offset of %d units" % back
            s[p + 1] = 256 - 2 * back
            p += 2
    assert p == len(s)
    return bytes(s)


def expected(path, raw, passes):
    """The output of passes passes: dmaat -r of the file, or at version 4
    the column with zeros up to whole units, then its loop section, units R
    to O, passes - 1 times. The loop section of a stream without a rewind
    point is the loop token's."""
    if raw[2] != 4:
        return subprocess.run([str(ROOT / "bin" / "dmaat"), "-r%d" % passes],
                              input=raw, capture_output=True, check=True).stdout
    column = open(os.path.splitext(path)[0] + ".col", "rb").read()
    pad = int.from_bytes(raw[4:8], "big") - len(column)
    assert 0 <= pad < raw[3], "%s: another column" % path
    column += bytes(pad)        # the packer pads a column to whole units
    rewind = int.from_bytes(raw[8:12], "big")
    if rewind == 0xFFFFFFFF:
        tail = raw[-4:]
        assert tail[:2] == b"\0\0" and tail[2:] != b"\0\0", "%s does not loop" % path
        rewind = len(column) - (0x10000 - int.from_bytes(tail[2:], "big"))
    return column + column[rewind:] * (passes - 1)


def run(kind, path, code, labels, aligned):
    raw = open(path, "rb").read()
    k = raw[3]
    assert kind != "wrap" or raw[2] != 4, "%s is of version 4" % path
    assert kind == "wrap" or raw[2] == 4 or k == 2, "%s is of version 3 at k = %d" % (path, k)
    size = int.from_bytes(raw[4:8], "big") // k
    rewind = int.from_bytes(raw[8:12], "big")
    rewind = None if rewind == 0xFFFFFFFF else rewind // k
    reach = int.from_bytes(raw[12:14], "big")
    period = int.from_bytes(raw[14:16], "big")
    stream = raw[20:] if kind == "wrap" or raw[2] == 4 else in_jump(raw[20:])
    scale = 1 if kind == "wrap" else 2      # MAAT_fast.S counts 2 a unit
    ring = reach * k
    assert aligned in (0, ring), "%s has a ring of %d bytes" % (path, ring)
    want = expected(path, raw, 1 + REPEATS)
    machine = m.Machine(code, labels, stream)
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=ring, a5=m.CALLS_TOP)
    saved = machine.state() if rewind == 0 else None
    total = len(want) // k
    ends = [size * (j + 1) - j * (rewind or 0) for j in range(1 + REPEATS)]
    first, loop = [], []
    got = bytearray()
    done = 0
    while done < total:
        budget = min(period, total - done)
        cycles = 0
        at = done
        while at < done + budget:
            step = done + budget - at
            for stop in (ends + [rewind]) if rewind is not None else []:
                if at < stop < at + step:
                    step = stop - at
            step = min(step, (m.RING + ring - machine.get(m.A[1])) // k)
            start = machine.get(m.A[1])
            cycles += machine.call("MAAT_resume", d3=step * scale)
            left = machine.get(m.D[3]) & 0xFFFF
            assert left == 0 or left & 0x8000, "the end code inside a pass"
            got += machine.read(start, step * k)
            if machine.get(m.A[1]) == m.RING + ring:
                machine.set(m.A[1], m.RING)
            at += step
            if rewind is not None:
                if at == rewind and saved is None:
                    saved = machine.state()
                if at in ends and at < total:
                    a1 = machine.get(m.A[1])
                    for register, value in zip(m.STATE, saved):
                        machine.set(register, value)
                    machine.set(m.A[1], a1)
        (first if done < size else loop).append((cycles, budget * k))
        done += budget
    assert bytes(got) == want, "%s decodes to other bytes" % path
    return first, loop, len(stream)


def main():
    kind = sys.argv[1]
    source, symbols = build(kind)
    k = open(sys.argv[2], "rb").read()[3]
    code, labels = m.assemble(str(source), k, MAAT_DEPTH=6, **symbols)
    first, loop = [], []
    stream_bytes = 0
    for path in sys.argv[2:]:
        assert open(path, "rb").read()[3] == k, "%s is not of k = %d" % (path, k)
        f, l, b = run(kind, path, code, labels, symbols.get("MAAT_ALIGNED", 0))
        first += f
        loop += l
        stream_bytes += b
        if os.environ.get("PERFILE"):
            with open(os.environ["PERFILE"], "a") as out:
                out.write("%s %d %d %d\n" % (path, sum(c for c, _ in f + l),
                                              sum(u for _, u in f + l), b))
    names = sorted((at, name) for name, at in labels.items())
    starts = [at for at, _ in names]
    parts = collections.Counter()
    for pc, cycles in BY_PC.items():
        i = bisect.bisect_right(starts, pc - m.CODE) - 1
        parts[names[i][1] if i >= 0 else "?"] += cycles
    print("%s: k %d, columns %d, stream bytes %d, decoder %d bytes"
          % (kind, k, len(sys.argv) - 2, stream_bytes, len(code)))
    for name, refills in (("first pass", first), ("loop passes", loop),
                          ("all", first + loop)):
        if refills:
            c = [x for x, _ in refills]
            print("  %-12s refills %6d  mean %6.1f  sd %5.1f  most %5d  %5.2f cycles a byte"
                  % (name, len(c), statistics.mean(c), statistics.pstdev(c), max(c),
                     sum(c) / float(sum(u for _, u in refills))))
    refills = len(first + loop)
    for name, cycles in parts.most_common():
        print("    %-14s %5.1f%%  %6.1f a refill"
              % (name, 100.0 * cycles / sum(parts.values()), cycles / refills))


if __name__ == "__main__":
    main()
