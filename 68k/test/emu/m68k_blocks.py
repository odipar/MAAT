"""The cycles of 68000 code under Unicorn, a basic block at a time.

m68k_cycles.py counts an instruction at a time, a callback each. Every
instruction of MAAT_rows.S and of proto/rows/rows.S costs the same cycles
each time it runs, beside the branches, and a branch is the last instruction
of a block. This counts a block once, with a branch that jumps and one that
falls through, and adds the count at each run by where the machine went next:
a callback a block. The cycles of a mulu depend on its operand, and it counts
as the most, 70: only the init of MAAT_rows.S has one."""

import bisect
import collections
import struct

from unicorn import UC_HOOK_BLOCK

import m68k_cycles


class Block:
    """A block: its size, its cycles where the branch falls through and where
    it jumps, the address behind it, and how often it ran."""

    def __init__(self, mu, address, size):
        self.size, self.runs, self.cycles = size, 0, 0
        code = bytes(mu.mem_read(address, size + 10))
        at = before = 0
        while True:
            words = struct.unpack(">5H", code[at:at + 10])
            if words[0] & 0xF1C0 == 0xC0C0:         # mulu, by a register or a word
                cycles, length = 70, 1 if words[0] & 0x38 == 0 else 2
            else:
                cycles, length = m68k_cycles.cycles_of(words, 0, None, address + at, None)
            self.behind = address + at + 2 * length
            if at + 2 * length >= size:
                break
            before += cycles
            at += 2 * length
        self.falls = before + self._last(words, address + at, self.behind)
        self.jumps = before + self._last(words, address + at, self.behind + 0x7000)

    @staticmethod
    def _last(words, address, goes):
        return m68k_cycles.cycles_of(words, 0, None, address, goes)[0]


class Counter:
    """The cycles of every block a machine runs while `on` is set."""

    def __init__(self, mu, on=True):
        self.mu = mu
        self.on = on
        self.cycles = 0
        self.blocks = {}
        self.pending = None
        self.mark = None        # an address, and whether a block had it
        self.marked = False
        mu.hook_add(UC_HOOK_BLOCK, self._runs)

    def _runs(self, mu, address, size, data):
        if not self.on:
            return
        self.settle(address)
        block = self.blocks.get(address)
        if block is None or block.size != size:
            block = self.blocks[address] = Block(mu, address, size)
        self.pending = block
        if self.mark is not None and address <= self.mark < address + size:
            self.marked = True

    def settle(self, goes=None):
        """Adds the block that ran last, whose branch went to `goes`. The end
        of a run is a return, a jump to an address outside the code."""
        block, self.pending = self.pending, None
        if block is not None:
            cycles = block.falls if goes == block.behind else block.jumps
            self.cycles += cycles
            block.runs += 1
            block.cycles += cycles

    def labels(self, at, base):
        """The cycles by label: a block belongs to the label at its first byte
        or before it."""
        marks = sorted((address, name) for name, address in at.items())
        starts = [address for address, _ in marks]
        out = collections.Counter()
        for address, block in self.blocks.items():
            i = bisect.bisect_right(starts, address - base) - 1
            out[marks[i][1]] += block.cycles
        return out
