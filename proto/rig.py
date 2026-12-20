#!/usr/bin/env python3
"""Cycles of a ring decoder on MAAT files at k = 2, over the first pass and
REPEATS passes of the loop section (3 where it is not set), against the
output of dmaat -r.

    python3 proto/rig.py wrap|fast|fastN file.maat ...

wrap is 68k/MAAT_wrap.S on each file as written. fast is proto/MAAT_fast.S
on each file rewritten in the jump form, and fastN its build for a ring of
N bytes on a boundary of 256, fast256 or fast120 say. Each column is
decoded in calls of P units, the period its header records, through a
ring of M*2 bytes: a call is split where the output reaches R or O, or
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

BUILDS = {"wrap": (ROOT / "68k" / "MAAT_wrap.S", {}),
          "fast": (ROOT / "proto" / "MAAT_fast.S", {"MAAT_ALIGNED": 0})}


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


def in_bytes(stream):
    """The stream with each one-byte match offset of b, 256 - b units back,
    rewritten as 256 - 2(256 - b) bytes back."""
    s = bytearray(stream)
    p = 0
    while p < len(s):
        c = s[p]
        if c >= 0x80:
            p += 2 + 2 * s[p + 1]
        elif c == 0 or s[p + 1] == 0:
            p += 4
        else:
            back = 256 - s[p + 1]
            assert back <= 127, "a one-byte offset of %d units" % back
            s[p + 1] = 256 - 2 * back
            p += 2
    assert p == len(s)
    return bytes(s)


def in_jump(stream):
    """The stream in the jump form of proto/MAAT_fast.S: each one-byte
    offset in bytes, the control byte of a match or copy of n units 256 -
    2n, and a literal run of n units $01 and 256 - 2n."""
    s = bytearray(in_bytes(stream))
    p = 0
    while p < len(s):
        c = s[p]
        if c >= 0x80:
            n = s[p + 1]
            assert n <= 127, "a literal run of %d units" % n
            s[p], s[p + 1] = 0x01, 256 - 2 * n
            p += 2 + 2 * n
        elif c == 0:
            p += 4
        else:
            assert c <= 63, "a match or copy of %d units" % c
            s[p] = 256 - 2 * c
            p += 4 if s[p + 1] == 0 else 2
    assert p == len(s)
    return bytes(s)


def expected(raw, passes):
    return subprocess.run([str(ROOT / "bin" / "dmaat"), "-r%d" % passes],
                          input=raw, capture_output=True, check=True).stdout


def run(kind, path, code, labels, aligned):
    raw = open(path, "rb").read()
    assert raw[3] == 2, "%s is not of k = 2" % path
    size = int.from_bytes(raw[4:8], "big") // 2
    rewind = int.from_bytes(raw[8:12], "big")
    rewind = None if rewind == 0xFFFFFFFF else rewind // 2
    reach = int.from_bytes(raw[12:14], "big")
    period = int.from_bytes(raw[14:16], "big")
    stream = raw[20:] if kind == "wrap" else in_jump(raw[20:])
    scale = 1 if kind == "wrap" else 2      # MAAT_fast.S counts bytes
    ring = reach * 2
    assert aligned in (0, ring), "%s has a ring of %d bytes" % (path, ring)
    want = expected(raw, 1 + REPEATS)
    machine = m.Machine(code, labels, stream)
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=ring, a5=m.CALLS_TOP)
    saved = machine.state() if rewind == 0 else None
    total = len(want) // 2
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
            step = min(step, (m.RING + ring - machine.get(m.A[1])) // 2)
            start = machine.get(m.A[1])
            cycles += machine.call("MAAT_resume", d3=step * scale)
            assert machine.get(m.D[3]) & 0xFFFF == 0, "the end code inside a pass"
            got += machine.read(start, step * 2)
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
        (first if done < size else loop).append((cycles, budget))
        done += budget
    assert bytes(got) == want, "%s decodes to other bytes" % path
    return first, loop, len(stream)


def main():
    kind = sys.argv[1]
    source, symbols = build(kind)
    code, labels = m.assemble(str(source), 2, MAAT_DEPTH=6, **symbols)
    first, loop = [], []
    stream_bytes = 0
    for path in sys.argv[2:]:
        f, l, b = run(kind, path, code, labels, symbols.get("MAAT_ALIGNED", 0))
        first += f
        loop += l
        stream_bytes += b
        if os.environ.get("PERFILE"):
            with open(os.environ["PERFILE"], "a") as out:
                out.write("%s %d %d %d\n" % (path, sum(c for c, _ in f + l),
                                              2 * sum(u for _, u in f + l), b))
    names = sorted((at, name) for name, at in labels.items())
    starts = [at for at, _ in names]
    parts = collections.Counter()
    for pc, cycles in BY_PC.items():
        i = bisect.bisect_right(starts, pc - m.CODE) - 1
        parts[names[i][1] if i >= 0 else "?"] += cycles
    print("%s: columns %d, stream bytes %d, decoder %d bytes"
          % (kind, len(sys.argv) - 2, stream_bytes, len(code)))
    for name, refills in (("first pass", first), ("loop passes", loop),
                          ("all", first + loop)):
        if refills:
            c = [x for x, _ in refills]
            print("  %-12s refills %6d  mean %6.1f  sd %5.1f  most %5d  %5.2f cycles a byte"
                  % (name, len(c), statistics.mean(c), statistics.pstdev(c), max(c),
                     sum(c) / (2.0 * sum(u for _, u in refills))))
    refills = len(first + loop)
    for name, cycles in parts.most_common():
        print("    %-14s %5.1f%%  %6.1f a refill"
              % (name, 100.0 * cycles / sum(parts.values()), cycles / refills))


if __name__ == "__main__":
    main()
