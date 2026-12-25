#!/usr/bin/env python3
"""The loops of MAAT under the three decoders: the loop token, and the
rewind, where a caller saves the registers but a1 at the rewind point and
restores them at O, every pass.

Every input is packed at a D of 1 and of 6 with a loop point at a third of
it, which a ring of 256 bytes replays by rewind where the loop is longer
than the reach, and with a loop point half the reach before its end, which
the loop token plays. Each file is decoded by the builds of that
MAAT_DEPTH for three passes and compared with the input and two repeats of
its loop section. At version 3 MAAT_wrap.S of MAAT_DEPTH 6 is outside a
call at the rewind point with an empty stack of frames, and the
registers are the whole state there. MAAT.S and MAAT_ring.S read the next
token as soon as the one in hand ends, so a call may be open at the rewind
point, and the caller saves the stack of open calls with the registers:

- MAAT_wrap.S in calls of one period, the call that a mark falls inside
  split there, as a DTX reader splits a refill, with the cap of three
  tokens a period on the first pass, at most twice the cap on every pass
  after, and at most four times the cap where a pass ends in the period;
- MAAT_ring.S in calls of seeded random budgets, cut at the marks;
- MAAT.S into one buffer, in calls cut at the marks.

ENDS is one more file, through a reach of 8 units with a cap of one token:
a period where a pass ends reads four.

    python3 68k/test/emu/test_maat_loops.py
"""

import random
import sys

import maat68k as m

PERIOD = 16
CAP = 3
ENDS = b"abcdefghijklmnopqrstuvwxyzABCD0123333333333333333333333333EFGHIJJJ"
SAVED = [m.D[0], m.D[1], m.D[2], m.A[0], m.A[2], m.A[4], m.A[5]]


def marks(size, rewind, loop, passes):
    """The units a call is cut at, and what the caller does there."""
    if rewind is None:
        return []
    out = [(rewind, "save")]
    for p in range(1, passes):
        out.append((size + (p - 1) * loop, "restore"))
    return out


def drive(machine, name, unit, size, rewind, loop, passes, budgets, ring=None, depth=1,
          ahead=False):
    """The output of `passes` passes, in calls of the sizes `budgets` returns
    for the units done, cut at the marks; the most tokens a call of one
    period read; and whether a call was open at the rewind point.

    At a MAAT_DEPTH above 1, a decoder that reads the next token as soon as
    the one in hand ends, `ahead`, may open calls at the rewind point, and
    the caller saves the stack of open calls with the registers there. The
    other decoder is outside a call there with an empty stack."""
    total = size + (passes - 1) * loop
    cut = marks(size, rewind, loop, passes)
    saved = None
    frames = b""
    opened = False
    out = bytearray()
    done = 0
    most = []
    while done < total:
        budget = min(budgets(done), total - done)
        while cut and cut[0][0] == done:
            what = cut.pop(0)[1]
            if what == "save":
                opened = machine.opened(depth)
                if depth > 1 and ahead:
                    top = machine.get(m.A[5])
                    frames = machine.read(top, m.CALLS_TOP - top)
                elif depth > 1:
                    assert not opened, "a call open at the rewind point"
                    assert machine.get(m.A[5]) == m.CALLS_TOP, \
                        "the stack of open calls is not empty at the rewind point"
                saved = [machine.get(r) for r in SAVED]
            else:
                for r, v in zip(SAVED, saved):
                    machine.set(r, v)
                if frames:
                    machine.mu.mem_write(m.CALLS_TOP - len(frames), frames)
        if cut:
            budget = min(budget, cut[0][0] - done)
        start = machine.get(m.A[1])
        if ring and start == m.RING + ring:
            start = m.RING
        machine.reads = 0
        machine.call(name, d3=budget)
        end = machine.get(m.A[1])
        out += machine.read(start, end - start)
        done += (end - start) // unit
        most.append((done, machine.reads))
        if ring and name == "MAAT_resume" and machine.labels.get("maat_short") is None \
                and end == m.RING + ring:
            machine.set(m.A[1], m.RING)
    return bytes(out), most, opened


def periods(most, size, loop, passes, period):
    """The most tokens read in a period that lies in the first pass; in one of
    the passes after; and in one where a pass ends, which has units of two
    passes."""
    ends = {(size + p * loop) // period for p in range(passes - 1)
            if (size + p * loop) % period}
    count = {}
    for done, reads in most:
        key = (done - 1) // period
        count[key] = count.get(key, 0) + reads
    whole = size // period
    return (max((v for k, v in count.items() if k < whole), default=0),
            max((v for k, v in count.items() if k >= whole and k not in ends), default=0),
            max((v for k, v in count.items() if k in ends), default=0))


def expected_output(data, unit, rewind_units, loop, passes):
    base = m.padded(data, unit)
    body = base[len(base) - loop * unit:]
    return base + body * (passes - 1)


def ends():
    """The figures of `periods` for ENDS, five passes in MAAT_wrap.S."""
    file = m.pack(ENDS, "-k1", "-m8", "-p%d" % PERIOD, "-t1", "-r30")
    _, size, rewind, _, _, _ = m.header(file)
    assert rewind == 30, "ENDS does not loop by rewind"
    code, labels = m.decoder("MAAT_wrap.S", 1, m.build(file))
    machine = m.Machine(code, labels, file[20:])
    machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=256, a5=m.CALLS_TOP)
    got, most, _ = drive(machine, "MAAT_resume", 1, size, rewind, size - 30, 5,
                         lambda done: PERIOD - done % PERIOD, 256, m.build(file))
    assert got == expected_output(ENDS, 1, rewind, size - 30, 5), "ENDS: MAAT_wrap.S differs"
    return periods(most, size, size - 30, 5, PERIOD)


def main():
    rnd = random.Random(3)
    count = 0
    deepest = 0
    rewound = 0
    open_at_rewind = 0
    ring = 256
    for name, data in m.inputs():
        for unit in (1, 2, 4):
            n = (len(data) + unit - 1) // unit
            reach = ring // unit
            points = {n // 3}
            if n > reach:
                points.add(n - reach // 2)
            for point, depth in sorted((p, d) for p in points for d in m.DEPTHS):
                if point >= n:
                    continue
                file = m.pack(data, "-k%d" % unit, "-m%d" % reach, "-p%d" % PERIOD,
                              "-t%d" % CAP, "-r%d" % point, "-d%d" % depth)
                _, size, rewind, _, _, _ = m.header(file)
                size //= unit
                rewind_units = None if rewind is None else rewind // unit
                loop = n - point
                want = expected_output(data, unit, rewind_units, loop, 3)
                case = "%s k=%d -r%d -d%d" % (name, unit, point, depth)

                code, labels = m.decoder("MAAT_wrap.S", unit, depth)
                machine = m.Machine(code, labels, file[20:])
                machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=ring, a5=m.CALLS_TOP)
                got, most, _ = drive(machine, "MAAT_resume", unit, size, rewind_units, loop,
                                     3, lambda done: PERIOD - done % PERIOD, ring, depth)
                assert got == want, "%s: MAAT_wrap.S differs" % case
                first, later, last = periods(most, size, loop, 3, PERIOD)
                assert first <= CAP and later <= 2 * CAP and last <= 4 * CAP, \
                    "%s: %d, %d and %d tokens a period" % (case, first, later, last)
                assert machine.stacked() <= depth

                code, labels = m.decoder("MAAT_ring.S", unit, depth)
                machine = m.Machine(code, labels, file[20:])
                machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, d3=ring, a5=m.CALLS_TOP)
                got, _, opened = drive(machine, "MAAT_resume", unit, size, rewind_units, loop,
                                       3, lambda done: rnd.randrange(1, 2 * reach), ring,
                                       depth, ahead=True)
                assert got == want, "%s: MAAT_ring.S differs" % case
                assert machine.stacked() <= depth

                code, labels = m.decoder("MAAT.S", unit, depth)
                machine = m.Machine(code, labels, file[20:])
                machine.call("MAAT_init", a0=m.STREAM, a1=m.RING, a5=m.CALLS_TOP)
                got, _, opened_too = drive(machine, "MAAT_resume", unit, size, rewind_units,
                                           loop, 3, lambda done: rnd.randrange(1, 300),
                                           depth=depth, ahead=True)
                assert got == want, "%s: MAAT.S differs" % case
                assert machine.stacked() <= depth
                deepest = max(deepest, machine.stacked())
                if rewind is not None and depth > 1:
                    rewound += 1
                    open_at_rewind += opened + opened_too
                count += 1
                print("  %-8s k=%d -r%-5d -d%d %s" % (name, unit, point, depth,
                                                       "by rewind" if rewind is not None
                                                       else "by the loop token"))
    assert ends() == (1, 1, 4), "ENDS: %d, %d and %d tokens a period" % ends()
    assert deepest > 1, "no file opened a call inside a span"
    assert rewound, "no file of D above 1 rewinds"
    assert open_at_rewind, "no decoder of MAAT_DEPTH 6 had a call open at a rewind point"
    print("test_maat_loops: %d files, three passes under three decoders; %d files of -d6"
          " rewind, with a call open at the rewind point %d times" % (
              count, rewound, open_at_rewind))
    return 0


if __name__ == "__main__":
    sys.exit(main())
