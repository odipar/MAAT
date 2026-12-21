#!/usr/bin/env python3
"""The Unicorn harness the MAAT rigs share: rmac, the Java packer, a 68000
with the memory map below, a call into a decoder, and the inputs.

Every word or long the decoder reads or writes at an odd address fails the
call: a 68000 raises an address error there, and Unicorn does not.

The inputs are built here, from a seeded generator, and from the files of
$MAAT_CORPUS where that names a directory: a rig reads them all at every
unit and every option it covers.

A rig packs every input at each D of DEPTHS and decodes it with a build of
that MAAT_DEPTH: D = 1 writes version 1, which the build of the default
MAAT_DEPTH reads, and D = 6, the packer's default, writes version 3, which
nests calls. A decoder of a MAAT_DEPTH above 1 keeps its open calls at
CALLS, below CALLS_TOP.
"""

import os
import random
import struct
import subprocess
import tempfile
from pathlib import Path

from unicorn import (Uc, UC_ARCH_M68K, UC_HOOK_CODE, UC_HOOK_MEM_READ,
                     UC_HOOK_MEM_WRITE, UC_MODE_BIG_ENDIAN)
from unicorn.m68k_const import (
    UC_CPU_M68K_M68000,
    UC_M68K_REG_A0, UC_M68K_REG_A1, UC_M68K_REG_A2, UC_M68K_REG_A3,
    UC_M68K_REG_A4, UC_M68K_REG_A5, UC_M68K_REG_A6, UC_M68K_REG_A7,
    UC_M68K_REG_D0, UC_M68K_REG_D1, UC_M68K_REG_D2, UC_M68K_REG_D3,
    UC_M68K_REG_D4, UC_M68K_REG_D5, UC_M68K_REG_D6, UC_M68K_REG_D7)

import m68k_cycles

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
CLASSES = ROOT / "target" / "classes"
RMAC = os.environ.get("RMAC", "rmac")

CODE = 0x10000           # the decoder
RING = 0x20000           # the ring, or the output of MAAT.S
STACK = 0x80000
DONE = 0x90000           # the return address a call comes back to
CALLS = 0xA0000          # the stack of open calls, MAAT_DEPTH above 1
CALLS_TOP = CALLS + 0x800
STREAM = 0x100000        # the stream, behind the header of the file
SIZES = ((CODE, 0x10000), (RING, 0x60000), (STACK, 0x10000), (DONE, 0x1000),
         (CALLS, 0x1000), (STREAM, 0x100000))

# The D a rig packs each input at, and the MAAT_DEPTH of the build it
# decodes the file with.
DEPTHS = (1, 6)

A = [UC_M68K_REG_A0, UC_M68K_REG_A1, UC_M68K_REG_A2, UC_M68K_REG_A3,
     UC_M68K_REG_A4, UC_M68K_REG_A5, UC_M68K_REG_A6, UC_M68K_REG_A7]
D = [UC_M68K_REG_D0, UC_M68K_REG_D1, UC_M68K_REG_D2, UC_M68K_REG_D3,
     UC_M68K_REG_D4, UC_M68K_REG_D5, UC_M68K_REG_D6, UC_M68K_REG_D7]
# The registers of the state, in the order DTX moves them.
STATE = [D[0], D[1], D[2], A[0], A[1], A[2], A[4], A[5]]


def run(argv, stdin=None):
    """The standard output of `argv`, which must exit with 0."""
    done = subprocess.run(argv, input=stdin, capture_output=True)
    if done.returncode:
        raise SystemExit("%s exited with %d: %s" % (
            argv[0], done.returncode, done.stderr.decode(errors="replace")))
    return done.stdout


_BUILT = {}


def assemble(name, unit, **symbols):
    """68k/`name` at `unit`, as rmac assembles it: the bytes and the
    address of every label, from the start of the code. A `unit` of None
    leaves MAAT_UNIT unset."""
    key = (name, unit, tuple(sorted(symbols.items())))
    if key in _BUILT:
        return _BUILT[key]
    with tempfile.TemporaryDirectory() as work:
        source = Path(work, "t.s")
        listing = Path(work, "t.lst")
        binary = Path(work, "t.bin")
        lines = ["MAAT_UNIT equ %d" % unit] if unit else []
        lines += ["%s equ %d" % item for item in sorted(symbols.items())]
        lines.append('        include "%s"' % name)
        source.write_text("\n".join(lines) + "\n")
        run([RMAC, "-m68000", "-fr", "+o3", "-i" + str(ROOT / "68k"),
             "-l*" + str(listing), "-o", str(binary), str(source)])
        at = {}
        for line in listing.read_text().splitlines():
            cell = line.split()
            for c in range(0, len(cell) - 2, 3):
                if len(cell[c + 1]) == 16 and cell[c + 2] in ("t", "d", "b"):
                    try:
                        at[cell[c]] = int(cell[c + 1], 16)
                    except ValueError:
                        pass
        built = (binary.read_bytes(), at)
    _BUILT[key] = built
    return built


def decoder(name, unit, depth):
    """68k/`name` at `unit` built for files of D = `depth`: the default
    MAAT_DEPTH at 1, and MAAT_DEPTH = `depth` above it. The build of
    MAAT_DEPTH 1 is the build of the default, and the build at k = 2 the
    build of the default MAAT_UNIT."""
    symbols = {} if depth == 1 else {"MAAT_DEPTH": depth}
    built = assemble(name, unit, **symbols)
    if depth == 1:
        assert built[0] == assemble(name, unit, MAAT_DEPTH=1)[0], \
            "%s at k=%d: MAAT_DEPTH 1 differs from the default" % (name, unit)
    if unit == 2:
        assert built[0] == assemble(name, None, **symbols)[0], \
            "%s at MAAT_DEPTH %d: MAAT_UNIT 2 differs from the default" % (name, depth)
    return built


def pack(data, *flags):
    """The MAAT file the Java packer writes of `data` under `flags`."""
    return run(["java", "-ea", "-cp", str(CLASSES), "org.maat.Maat", "-silent"]
               + list(flags), data)


def depth(file):
    """D of a file: the word at byte 18 at versions 2 to 4, and 1 at 1."""
    version = file[2]
    assert version in (1, 2, 3, 4), "version %d" % version
    return struct.unpack(">H", file[18:20])[0] if version > 1 else 1


def build(file):
    """The MAAT_DEPTH a file needs: 1 at version 1, and D but 2 at the least
    at versions 2 to 4, whose spans may contain calls at any D."""
    return 1 if file[2] == 1 else max(2, depth(file))


def header(file):
    """The fields of a file's header: k, O, the rewind point, M, P, the cap."""
    signature, size, rewind = struct.unpack(">III", file[:12])
    reach, period, cap = struct.unpack(">HHH", file[12:18])
    assert signature >> 16 == 0x4D41, "not a MAAT file"
    return (signature & 0xFF, size, None if rewind == 0xFFFFFFFF else rewind,
            reach, period, cap)


class Machine:
    """A 68000 with a decoder at CODE and a file's stream at STREAM."""

    def __init__(self, code, labels, stream=b""):
        self.mu = Uc(UC_ARCH_M68K, UC_MODE_BIG_ENDIAN)
        self.mu.ctl_set_cpu_model(UC_CPU_M68K_M68000)
        for at, size in SIZES:
            self.mu.mem_map(at, size)
        self.mu.mem_write(CODE, code)
        self.mu.mem_write(STREAM, stream)
        self.labels = labels
        self.odd = []
        self.mu.hook_add(UC_HOOK_MEM_READ | UC_HOOK_MEM_WRITE, self._aligned)
        self.cycles = m68k_cycles.Cycles(self)
        self.reads = 0
        self.low = CALLS_TOP
        read = CODE + labels["maat_read"]
        self.mu.hook_add(UC_HOOK_CODE, self._read, begin=read, end=read)

    def _aligned(self, mu, access, address, size, value, data):
        if size > 1 and address & 1:
            self.odd.append((address, size))

    def _read(self, mu, address, size, data):
        self.reads += 1
        self.low = min(self.low, mu.reg_read(A[5]))

    def stacked(self):
        """The most calls on the stack at CALLS at once so far: 0 for a
        build of MAAT_DEPTH 1, whose a5 is a stream position."""
        return (CALLS_TOP - self.low) // 4

    def opened(self, depth):
        """Whether a call is open: at MAAT_DEPTH 1 where a4 is a span end,
        and above 1 where the stack of open calls is not empty."""
        if depth > 1:
            return self.get(A[5]) != CALLS_TOP
        return self.get(A[4]) != 0

    def get(self, register):
        return self.mu.reg_read(register)

    def set(self, register, value):
        self.mu.reg_write(register, value & 0xFFFFFFFF)

    def state(self):
        return [self.get(r) for r in STATE]

    def call(self, label, **registers):
        """One call of `label`, with registers named d0..a6; returns its
        cycles. d6, d7 and a6 are seeded and must survive."""
        mu = self.mu
        for name, value in registers.items():
            self.set((D if name[0] == "d" else A)[int(name[1])], value)
        marks = {D[6]: 0x6D6D6D6D, D[7]: 0x7D7D7D7D, A[6]: 0x0A6A6A6A}
        for register, value in marks.items():
            self.set(register, value)
        sp = STACK + 0x8000
        mu.mem_write(sp - 4, struct.pack(">I", DONE))
        self.set(A[7], sp - 4)
        before = self.cycles.cycles
        mu.emu_start(CODE + self.labels[label], DONE, count=50_000_000)
        self.cycles._settle(None)
        assert self.get(A[7]) == sp, "the stack moved"
        for register, value in marks.items():
            assert self.get(register) == value, "a register the call leaves alone changed"
        assert not self.odd, "a word or a long at an odd address: %s" % self.odd[:4]
        return self.cycles.cycles - before

    def read(self, at, size):
        return bytes(self.mu.mem_read(at, size))


def inputs():
    """(name, bytes) of every input a rig reads: seeded ones, then
    $MAAT_CORPUS."""
    rnd = random.Random(1)
    out = []
    # a register-dump-like column: a few values, each for many rows
    column = bytearray()
    for i in range(3000):
        column.append([0, 7, 7, 12, 3][(i // 13) % 5] + (i // 400) % 3)
    out.append(("column", bytes(column)))
    # a melody with a period and variations
    tune = bytearray()
    phrase = [rnd.randrange(256) for _ in range(48)]
    for i in range(4000):
        value = phrase[i % 48]
        if (i // 192) % 4 == 3:
            value ^= rnd.randrange(4)
        tune.append(value)
    out.append(("tune", bytes(tune)))
    # noise: literal runs end to end
    out.append(("noise", bytes(rnd.randrange(256) for _ in range(2000))))
    # one byte over and over: the repeat and the counted ladder
    out.append(("flat", bytes([0x55]) * 1500))
    # short repeats at offsets of 300 to 4000 units: the far form
    far = bytearray(rnd.randrange(256) for _ in range(4100))
    while len(far) < 9000:
        back = rnd.choice((300, 1027, 4000))
        for _ in range(rnd.randrange(4, 40)):
            far.append(far[len(far) - back])
        far.append(rnd.randrange(256))
    out.append(("far", bytes(far)))
    # odd lengths
    out.append(("one", b"\x42"))
    out.append(("seven", bytes(range(7))))
    corpus = os.environ.get("MAAT_CORPUS")
    if corpus:
        for name in sorted(os.listdir(corpus)):
            path = Path(corpus, name)
            if path.is_file():
                out.append((name, path.read_bytes()))
    return out


def padded(data, unit):
    """`data` as a decoder writes it: zeros up to a whole number of units."""
    return data + bytes(-len(data) % unit)
