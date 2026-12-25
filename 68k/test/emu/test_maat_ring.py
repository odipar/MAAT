#!/usr/bin/env python3
"""MAAT_ring.S and MAAT.S against the input of every file they decode.

MAAT_ring.S: every input packed at every unit and at a D of 1 and of 6 for
rings of 64, 256 and 4096 bytes, decoded by the build of that MAAT_DEPTH in
calls of seeded random budgets of 1 to three rings. A call stops at the
ring's end and the next wraps a1. The output of a call is [old a1 .. new
a1), and where the old a1 is the ring's end, [ring start .. new a1). After
the last unit d1.w is 0, and stays 0 through a call more, which leaves the
bytes of the ring as they are. After the end code the stack of open calls is
empty. A file of D = 1, version 1, is decoded by the build of MAAT_DEPTH 6
too.

MAAT.S: the same files decoded into one buffer by MAAT_decompress, and again
by MAAT_resume in calls of random budgets.

    python3 68k/test/emu/test_maat_ring.py
"""

import random
import sys

import maat68k as m


def ring_decode(file, ring, rnd, build):
    unit, size = m.header(file)[:2]
    code, labels = m.decoder("MAAT_ring.S", unit, build)
    machine = m.Machine(code, labels, file[20:])
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=ring, a5=m.CALLS_TOP)
    out = bytearray()
    while len(out) < size:
        budget = rnd.randrange(1, 3 * ring // unit + 1)
        start = machine.get(m.A[1])
        if start == m.RING + ring:
            start = m.RING
        machine.call("MAAT_resume", d3=budget)
        end = machine.get(m.A[1])
        assert m.RING <= start <= end <= m.RING + ring
        assert end - start <= budget * unit
        assert end > start, "a call left a1 where it was"
        out += machine.read(start, end - start)
        if len(out) < size:
            assert machine.get(m.D[1]) & 0xFFFF, "done before the end"
    assert machine.get(m.D[1]) & 0xFFFF == 0, "not done at the end"
    before = machine.get(m.A[1])
    machine.call("MAAT_resume", d3=5)
    after = machine.get(m.A[1])
    assert after == before or (before == m.RING + ring and after == m.RING), \
        "a call after the end wrote"
    assert machine.get(m.D[1]) & 0xFFFF == 0
    closed(machine, build, m.depth(file))
    return bytes(out), machine.stacked()


def closed(machine, build, depth):
    """After the end code: outside a call, the stack of frames empty, and at
    most D frames on it at once."""
    assert not machine.opened(build), "a call open at the end code"
    if build > 1:
        assert machine.get(m.A[5]) == m.CALLS_TOP, "the stack of open calls is not empty"
    assert machine.stacked() <= depth, "%d calls open under a D of %d" % (
        machine.stacked(), depth)


def buffer_decode(file, rnd):
    unit, size = m.header(file)[:2]
    depth, build = m.depth(file), m.build(file)
    code, labels = m.decoder("MAAT.S", unit, build)
    machine = m.Machine(code, labels, file[20:])
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, a5=m.CALLS_TOP)
    machine.call("MAAT_decompress")
    assert machine.get(m.A[1]) == m.RING + size
    closed(machine, build, depth)
    whole = machine.read(m.RING, size)
    machine = m.Machine(code, labels, file[20:])
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, a5=m.CALLS_TOP)
    while machine.get(m.D[1]) & 0xFFFF or machine.get(m.A[1]) == m.RING:
        machine.call("MAAT_resume", d3=rnd.randrange(1, 200))
    assert machine.get(m.A[1]) == m.RING + size
    assert machine.read(m.RING, size) == whole, "resumed calls differ from one call"
    closed(machine, build, depth)
    return whole


def main():
    rnd = random.Random(7)
    count = 0
    deepest = 0
    for name, data in m.inputs():
        for unit in (1, 2, 4):
            expected = m.padded(data, unit)
            for depth in m.DEPTHS:
                for ring in (64, 256, 4096):
                    file = m.pack(data, "-k%d" % unit, "-m%d" % (ring // unit),
                                  "-d%d" % depth)
                    builds = [depth] if depth > 1 else [1, max(m.DEPTHS)]
                    for build in builds:
                        got, stacked = ring_decode(file, ring, rnd, build)
                        assert got == expected, \
                            "%s k=%d -d%d ring %d: MAAT_ring.S of MAAT_DEPTH %d differs" % (
                                name, unit, depth, ring, build)
                        deepest = max(deepest, stacked)
                        count += 1
                file = m.pack(data, "-k%d" % unit, "-m%d" % (32768 // unit),
                              "-d%d" % depth)
                assert buffer_decode(file, rnd) == expected, "%s k=%d -d%d: MAAT.S differs" % (
                    name, unit, depth)
                count += 1
    assert deepest > 1, "no file opened a call inside a span"
    print("test_maat_ring: %d files read back, at most %d calls open" % (count, deepest))
    return 0


if __name__ == "__main__":
    sys.exit(main())
