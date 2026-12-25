#!/usr/bin/env python3
"""MAAT_wrap.S against the input of every file it decodes.

Every input is packed by the Java packer at every unit and at a D of 1 and
of 6, for rings of 64, 256 and 4096 bytes, with and without a cap of three
tokens a period, and decoded by the build of the MAAT_DEPTH it needs through
the ring in calls of one period, as a DTX reader refills a column: the caller
resets a1 to the ring's first byte where a call ends at its last. Every
byte written is compared with the input, the tokens a call reads with the
cap, and the calls on the stack at once with D.

    python3 68k/test/emu/test_maat_wrap.py

Needs `mvn compile`, rmac on the path or at $RMAC, and `pip install
unicorn`.
"""

import statistics
import sys

import maat68k as m

# (ring bytes, period units) at a unit: the period's bytes divide the ring
SETUPS = [(64, 8), (256, 16), (4096, 16)]


def decode(file, ring, period, cap):
    """The bytes MAAT_wrap writes of `file` through a ring of `ring` bytes in
    calls of `period` units, the cycles of every call, and the most calls on
    the stack at once."""
    unit, size = m.header(file)[:2]
    depth = m.depth(file)
    code, labels = m.decoder("MAAT_wrap.S", unit, m.build(file))
    machine = m.Machine(code, labels, file[20:])
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=ring, a5=m.CALLS_TOP)
    out = bytearray()
    cycles = []
    left = size // unit
    while left:
        budget = min(period, left)
        machine.reads = 0
        start = machine.get(m.A[1])
        cycles.append(machine.call("MAAT_resume", d3=budget))
        assert machine.get(m.D[3]) & 0xFFFF == 0, "a call wrote short of its budget"
        assert cap == 0 or machine.reads <= cap, \
            "a call read %d tokens under a cap of %d" % (machine.reads, cap)
        end = machine.get(m.A[1])
        assert end - start == budget * unit
        out += machine.read(start, end - start)
        if end == m.RING + ring:
            machine.set(m.A[1], m.RING)
        left -= budget
    assert machine.stacked() <= depth, "%d calls open under a D of %d" % (
        machine.stacked(), depth)
    return bytes(out), cycles, machine.stacked()


def main():
    count = 0
    deepest = 0
    for name, data in m.inputs():
        for unit in (1, 2, 4):
            expected = m.padded(data, unit)
            for depth in m.DEPTHS:
                for ring, period in SETUPS:
                    for cap in (0, 3):
                        flags = ["-k%d" % unit, "-m%d" % (ring // unit), "-d%d" % depth]
                        if cap:
                            flags += ["-p%d" % period, "-t%d" % cap]
                        file = m.pack(data, *flags)
                        got, cycles, stacked = decode(file, ring, period, cap)
                        assert got == expected, \
                            "%s k=%d -d%d ring %d cap %d: the output differs" % (
                                name, unit, depth, ring, cap)
                        count += 1
                        deepest = max(deepest, stacked)
                        if cap and len(cycles) > 1:
                            print("  %-8s k=%d -d%d ring %4d cap %d: %5d bytes into %5d,"
                                  " a call %4.0f cycles, sd %4.0f, most %5d" % (
                                      name, unit, depth, ring, cap, len(data),
                                      len(file) - 20, statistics.mean(cycles),
                                      statistics.pstdev(cycles), max(cycles)))
    assert deepest > 1, "no file opened a call inside a span"
    print("test_maat_wrap: %d files read back, at most %d calls open" % (count, deepest))
    return 0


if __name__ == "__main__":
    sys.exit(main())
