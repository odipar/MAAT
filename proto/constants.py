#!/usr/bin/env python3
"""The cycle constants of the parse, measured on the rig: small streams
that differ by one token, decoded in refills of 16 units through a ring
of 256 bytes, or of N for fastN, on a boundary of 256, at k = 2, or at
the k of -k. Each constant is a difference of cycles over the same
refills, so the unit moves and the entry and return of a refill cancel.
go/maat/parser.go records the column of fast256 at each k.

    python3 proto/constants.py [-k 1|2|4] [wrap] [fastN] ...
"""

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "68k" / "test" / "emu"))
import maat68k as m  # noqa: E402

BUILDS = {"wrap": (ROOT / "68k" / "MAAT_wrap.S", {})}


def build(kind):
    """The source and symbols of a build: fastN is the aligned build for a
    ring of N bytes."""
    if kind.startswith("fast") and kind[4:].isdigit():
        return ROOT / "proto" / "MAAT_fast.S", {"MAAT_ALIGNED": int(kind[4:])}
    return BUILDS[kind]
BUDGET = 16
K = 2
REPEATS = 48            # the repeats of one byte at k = 1


class Stream:
    """Tokens as bytes at k = K: version 3 for wrap, and the jump form of
    proto/MAAT_fast.S for the others."""

    def __init__(self, v3):
        self.b = bytearray()
        self.v3 = v3
        self.data = None

    def control(self, n):
        return n if self.v3 else 256 - 2 * n

    def lit(self, n):
        if self.v3:
            head = [0x80 | (n - 1)] if K == 1 else [0x80, n]
        elif K == 1:
            assert n <= 64 - REPEATS
            head = [2 * (REPEATS + n) - 1]
        else:
            head = [0x01, 256 - 2 * n]
        self.b += bytes(head)
        if self.data is None:
            self.data = len(self.b)
        self.b += bytes(i & 0xFF for i in range(K * n))
        return self

    def mat(self, n, off):
        self.b += bytes([self.control(n), 256 - (off if self.v3 else K * off)])
        return self

    def far(self, n, off):
        self.b += bytes([self.control(n), 0]) + (0x10000 - K * off).to_bytes(2, "big")
        return self

    def copy(self, n):
        end = len(self.b) + 4
        self.b += bytes([self.control(n), 0]) + (end - self.data).to_bytes(2, "big")
        return self

    def repeat(self, n):
        self.b += bytes([2 * n - 1] if K == 1 else [256 - 2 * n, 1])
        return self

    def literal_match(self, n, off):
        """A literal match: one unit, then a match of n units off units back."""
        self.b += bytes([2 * n, 256 - K * off]) + bytes([0x12, 0x34, 0x56, 0x78][:K])
        return self

    def mark(self):
        return len(self.b)

    def call(self, start, end):
        after = len(self.b) + 4
        self.b += bytes([0, end - start]) + (after - start).to_bytes(2, "big")
        return self

    def end(self):
        self.b += bytes(4)
        return bytes(self.b)


def cycles(kind, stream, refills):
    source, symbols = build(kind)
    code, labels = m.assemble(str(source), K, MAAT_DEPTH=6, **symbols)
    ring = symbols.get("MAAT_ALIGNED") or 256
    assert refills * BUDGET * K <= ring, "%d refills pass the end of a ring of %d bytes" % (refills, ring)
    machine = m.Machine(code, labels, stream)
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=ring, a5=m.CALLS_TOP)
    out = []
    for _ in range(refills):
        out.append(machine.call("MAAT_resume",
                                d3=BUDGET if kind == "wrap" else 2 * BUDGET))
        if machine.get(m.A[1]) == m.RING + ring:
            machine.set(m.A[1], m.RING)
    return out


def refill2(build, body, refills=3):
    """Cycles of refills 2 on, after a literal run of 16 that fills
    refill 1; body adds the tokens of refill 2 on."""
    s = Stream(build == "wrap")
    s.lit(BUDGET)
    body(s)
    return sum(cycles(build, s.end(), refills)[1:])


def measure(build):
    four = lambda s: s.mat(4, 8).mat(4, 8).mat(4, 8).mat(4, 8)
    base = refill2(build, four, 2)
    t = {}
    t["match"] = base - refill2(build, lambda s: s.mat(8, 8).mat(4, 8).mat(4, 8), 2)
    t["literals"] = t["match"] + refill2(
        build, lambda s: s.mat(4, 8).lit(4).mat(4, 8).mat(4, 8), 2) - base
    t["long match"] = t["match"] + refill2(
        build, lambda s: s.mat(4, 8).far(4, 8).mat(4, 8).mat(4, 8), 2) - base
    t["copy"] = t["match"] + refill2(
        build, lambda s: s.mat(4, 8).copy(4).mat(4, 8).mat(4, 8), 2) - base

    # A call of a span of two matches of 2 written in refill 1.
    def spanned(call):
        s = Stream(build == "wrap")
        s.lit(12)
        start = s.mark()
        s.mat(2, 8).mat(2, 8)
        end = s.mark()
        s.mat(4, 8)
        if call:
            s.call(start, end)
        else:
            s.mat(2, 8).mat(2, 8)
        s.mat(4, 8).mat(4, 8)
        return sum(cycles(build, s.end(), 2)[1:])
    t["call"] = spanned(True) - spanned(False)

    # A refill's end inside a token: one token of 16 across refills 2 and
    # 3, against two of 8 that end there.
    cut = refill2(build, lambda s: s.mat(8, 8).mat(16, 8).mat(8, 8))
    whole = refill2(build, lambda s: s.mat(8, 8).mat(8, 8).mat(8, 8).mat(8, 8))
    t["cut, match"] = cut - whole + t["match"]
    cut = refill2(build, lambda s: s.mat(8, 8).lit(16).mat(8, 8))
    whole = refill2(build, lambda s: s.mat(8, 8).lit(8).lit(8).mat(8, 8))
    t["cut, literals"] = cut - whole + t["literals"]

    cut = refill2(build, lambda s: s.mat(8, 8).far(16, 8).mat(8, 8))
    whole = refill2(build, lambda s: s.mat(8, 8).far(8, 8).far(8, 8).mat(8, 8))
    t["cut, long match"] = cut - whole + t["long match"]
    cut = refill2(build, lambda s: s.mat(8, 8).copy(16).mat(8, 8))
    whole = refill2(build, lambda s: s.mat(8, 8).copy(8).copy(8).mat(8, 8))
    t["cut, copy"] = cut - whole + t["copy"]

    # A source behind the ring's start, at unit 16: one that ends before
    # the ring's end, and one that goes on from the ring's start.
    t["wrap, ends first"] = refill2(
        build, lambda s: s.mat(4, 20).mat(4, 8).mat(4, 8).mat(4, 8), 2) - base
    t["wrap, goes on"] = refill2(
        build, lambda s: s.mat(4, 18).mat(4, 8).mat(4, 8).mat(4, 8), 2) - base
    if build == "wrap":
        return t

    # The tokens of version 4. A repeat moves a unit 4 cycles faster than
    # a match, 8 at k = 4, and its row is the cycles beside the moves of a
    # match.
    save = 8 if K == 4 else 4
    t["repeat"] = t["match"] + refill2(
        build, lambda s: s.mat(4, 8).repeat(4).mat(4, 8).mat(4, 8), 2) - base + save * 4
    t["literal match"] = t["match"] + refill2(
        build, lambda s: s.mat(4, 8).literal_match(3, 8).mat(4, 8).mat(4, 8), 2) - base
    cut = refill2(build, lambda s: s.mat(8, 8).repeat(16).mat(8, 8))
    whole = refill2(build, lambda s: s.mat(8, 8).repeat(8).repeat(8).mat(8, 8))
    t["cut, repeat"] = cut - whole + t["repeat"]
    cut = refill2(build, lambda s: s.mat(8, 8).literal_match(15, 8).mat(8, 8))
    whole = refill2(build, lambda s: s.mat(8, 8).literal_match(7, 8).literal_match(7, 8).mat(8, 8))
    t["cut, literal match"] = cut - whole + t["literal match"]
    return t


def main():
    global K
    args = sys.argv[1:]
    if args[:1] == ["-k"]:
        K, args = int(args[1]), args[2:]
    builds = args or ["wrap", "fast120", "fast256"]
    rows = {b: measure(b) for b in builds}
    names = []
    for b in builds:
        names += [n for n in rows[b] if n not in names]
    print("%-18s" % "cycles" + "".join("%8s" % b for b in builds))
    for name in names:
        print("%-18s" % name + "".join("%8s" % rows[b].get(name, "") for b in builds))


if __name__ == "__main__":
    main()
