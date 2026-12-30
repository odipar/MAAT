package maat

// The cycles of 68k/MAAT_rows.S, path by path: the parse of version 5 weighs
// them with the bytes, and 68k/test/emu/test_maat_rows.py measures them. A
// method has the name of the label it follows.

type rowKind uint8

const (
	rowLiterals rowKind = iota + 1
	rowMatch
	rowSkip
	rowRepeat
	rowLiteralMatch // at offset 0 the units behind the literal are a skip
	rowAdded
	rowCall
	rowSection // between two sections, where a span ends
)

// rowHalf is where in its page a ring is: with one ring a page, or the first
// or the second one of two.
type rowHalf uint8

const (
	rowWhole rowHalf = iota
	rowFirst
	rowSecond
)

// most is the longest ring there, in bytes.
func (h rowHalf) most() int {
	if h == rowWhole {
		return RowRingMost
	}
	return RowPairMost
}

// rowCost is the cycles of the reader at a unit size, for a refill and a ring
// in units.
type rowCost struct {
	unit, refill, ring int
	half               rowHalf
	bytes              bool    // k = 1
	added              bool    // the reader has the added match
	short              bool    // a ring that ends before its page, or its half of one
	near               int     // the second test of a source in the ring: 0, or 8 with two rings a page
	rounds             [][]int // by offset, the cycles of whole refills over two rounds of the ring
	last               int     // the refills of the section end here
}

func newRowCost(unit, refill, ring int, half rowHalf, added bool) *rowCost {
	c := &rowCost{unit: unit, refill: refill, ring: ring, half: half, bytes: unit == 1,
		added: added, short: ring*unit < half.most(), near: when(half != rowWhole, 8)}
	c.rounds = make([][]int, ring)
	turns := ring / refill
	for off := 1; off < ring; off++ {
		c.rounds[off] = make([]int, 2*turns+1)
		for i := range 2 * turns {
			c.rounds[off][i+1] = c.rounds[off][i] + c.whole(off, (i%turns)*refill)
		}
	}
	return c
}

// turns is the cycles of so many whole refills of a match, from the one at
// unit q on.
func (c *rowCost) turns(off, q, whole int) int {
	turns := c.ring / c.refill
	i := q / c.refill % turns
	sum := c.rounds[off]
	return whole/turns*sum[turns] + sum[i+whole%turns] - sum[i]
}

// whole is a refill that a match in hand covers, whose first unit is at p in
// the ring: maat_fill1, maat_fill2 and maat_match.
func (c *rowCost) whole(off, p int) int {
	size := c.refill * c.unit
	switch {
	case c.slow(off): // with a round of the ring or more in hand
		v, _ := c.from(p, off, c.ring+c.refill, c.refill)
		return 166 + v
	case off*c.unit == 1:
		return 228 + 3*size + c.fills(p)
	case off*c.unit == 2:
		return 198 + 3*size + c.fills(p)
	case p >= off:
		return 180 + 5*size + c.near
	case p-off+c.refill <= 0:
		return 216 + 5*size + c.far(p, c.refill) + c.near
	}
	return 300 + 6*size + c.far(p, c.refill) + c.near // maat_match_split
}

// fills is the tests of maat_fill1 and maat_fill2 for a source before the
// refill, beside those in the ring with one ring a page.
func (c *rowCost) fills(p int) int {
	if p == 0 {
		return 10 + when(c.half == rowFirst, 2) + when(c.half == rowSecond, 8)
	}
	return c.near
}

// far is the second test for a source behind the ring's first byte, of a
// token at unit q with a budget of g. The first test finds it in the first
// half of a page, and the second one in the second half. A token at the end of
// a ring of a half has its address in the other half.
func (c *rowCost) far(q, g int) int {
	second := c.half == rowSecond
	if q%c.ring == 0 && g == 0 && c.half != rowWhole && !c.short {
		second = !second
	}
	return when(second, 8)
}

// slow is whether a match in hand reads its bytes one by one, at
// maat_match_odd.
func (c *rowCost) slow(off int) bool { return c.bytes && off&1 == 1 && off >= 3 }

// cut is maat_cend: the path of the match in hand, by its offset.
func (c *rowCost) cut(off int) int {
	switch {
	case !c.bytes:
		return 26 + when(off == 1, 6)
	case off == 1 || off == 2:
		return 60
	case off&1 == 1:
		return 54
	}
	return 44
}

// in is maat_in: n units under a budget of g, and the units in hand behind
// the refill, or -1 where the token ends in it.
func (c *rowCost) in(off, n, g int) (cycles, left int) {
	if n <= g {
		return 36 + 12*n, -1
	}
	return 148 + 12*g + c.cut(off), n - g
}

// at is the place in the ring where a token writes unit q. A token read with
// no budget left at the end of a ring that ends before its page, or before its
// half of one, writes at that end: the address wraps in the next refill.
func (c *rowCost) at(q, g int) int {
	p := q % c.ring
	if p == 0 && g == 0 && c.short {
		return c.ring
	}
	return p
}

// low is maat_low, a source behind the ring's first byte.
func (c *rowCost) low(q, off, n, g int) (cycles, left int) {
	cycles = 40 + when(c.bytes, 4)
	end := off - q%c.ring // the units up to the ring's end
	switch {
	case n <= end:
		cycles += 10
	case g <= end:
		cycles += 26
	default: // and maat_from, for the units at the ring's first byte
		cycles += 66 + 12*end + c.near
		n -= end
		g -= end
	}
	rest, left := c.in(off, n, g)
	return cycles + rest, left
}

// from is maat_from.
func (c *rowCost) from(q, off, n, g int) (cycles, left int) {
	if c.at(q, g) >= off {
		cycles, left = c.in(off, n, g)
		return cycles + 20 + c.near, left
	}
	cycles, left = c.low(q, off, n, g)
	return cycles + 32 + c.far(q, g), left
}

// add is maat_add.
func (c *rowCost) add(q, off, n, g int, by int32) (cycles, left int) {
	if p := c.at(q, g); p >= off {
		cycles = 16 + c.near
	} else {
		end := off - p
		cycles = 54 + when(c.bytes, 4) + c.far(q, g)
		switch {
		case n <= end:
			cycles += 10
		case g <= end:
			cycles += 26
		default:
			rest, left := c.add(q+end, off, n-end, g-end, by)
			return cycles + 44 + 34*end + rest, left
		}
	}
	if n <= g {
		return cycles + 62 + 20*n, -1
	}
	return cycles + 212 + 20*g + when(c.bytes, 54+6*(off&1)+when(by < 0, 6)), n - g
}

// inHand is the refills of a token in hand from the refill at q on, up to
// the token's end. It returns the unit where the next token is read, and 1
// where a refill begins there, 0 where the refill has a budget left.
func (c *rowCost) inHand(k rowKind, off, q, left int) (cycles, next, fresh int) {
	r := c.refill
	if k == rowMatch && c.slow(off) {
		if whole := min((left-c.ring)/r, (c.last-q)/r); whole > 0 {
			cycles = c.turns(off, q, whole)
			q += whole * r
			left -= whole * r
		}
		for left >= r && q < c.last {
			v, rest := c.from(q, off, left, r)
			cycles += 166 + v
			q += r
			if rest < 0 {
				return cycles, q, 0
			}
			left -= r
		}
	} else if whole := min(left/r, (c.last-q)/r); whole > 0 {
		switch k {
		case rowSkip:
			cycles += 124 * whole
		case rowLiterals:
			cycles += (188 + 12*r) * whole
		default:
			cycles += c.turns(off, q, whole)
		}
		q += whole * r
		left -= whole * r
	}
	if q >= c.last {
		if left == 0 {
			return cycles, q, 1
		}
		return cycles, q + left, 0
	}
	switch {
	case k == rowSkip:
		cycles += c.readsFirst()
	case k == rowLiterals:
		cycles += 158 + 12*left
	case q%c.ring >= off:
		cycles += 176 + 12*left + c.near
	case left == 0:
		cycles += 174 + c.far(q, r)
	default:
		v, _ := c.low(q, off, left, r)
		cycles += 194 + v + c.far(q, r)
	}
	return cycles, q + left, when(left == 0, 1)
}

// addInHand is the refills of an added match in hand: maat_sum and
// maat_sum_odd.
func (c *rowCost) addInHand(off, q, left int, by int32) (cycles, next, fresh int) {
	r, size := c.refill, c.refill*c.unit
	words := !c.bytes || off&1 == 0
	for q < c.last {
		p := q % c.ring
		switch {
		case left == 0:
			return cycles + 144, q, 1
		case words && left >= r && (p >= off || p+r <= off):
			cycles += 192 + 10*size + when(p < off, 36+c.far(q, r)) + c.near
			q += r
			left -= r
			continue
		case words && left >= r:
			cycles += 152 + c.far(q, r) + c.near
		default:
			cycles += 58
		}
		v, rest := c.add(q, off, left, r, by)
		cycles += 130 + v
		if rest < 0 {
			return cycles, q + left, 0
		}
		q += r
		left = rest
	}
	return cycles, q + left, when(left == 0, 1)
}

// readsFirst is a refill that reads a token at its first unit:
// maat_skip_ends.
func (c *rowCost) readsFirst() int { return 148 + when(c.bytes, 8) }

func (c *rowCost) after(cycles, left int, k rowKind, off, q, n, g int) (int, int, int) {
	if left < 0 {
		return cycles, q + n, 0
	}
	v, next, fresh := c.inHand(k, off, q+g, left)
	return cycles + v, next, fresh
}

// skipped is maat_lowtest at an offset byte of 0.
func (c *rowCost) skipped(cycles, q, n, g int) (int, int, int) {
	if n <= g {
		return cycles + 30 + when(c.bytes, 12), q + n, 0
	}
	v, next, fresh := c.inHand(rowSkip, 0, q+g, n-g)
	return cycles + 148 + v, next, fresh
}

// step is a token read at unit q: its cycles up to the read of the next,
// and where that is. fresh is 1 where the refill begins at q, and 0 where the
// token is read behind another one of the same refill.
func (c *rowCost) step(q, fresh int, t *rowToken) (cycles, next, then int) {
	r := c.refill
	g := (r - q%r) % r
	if g == 0 && fresh == 1 {
		g = r
	}
	n, off := int(t.n), int(t.off)
	inside := c.at(q, g) >= off
	test := c.near
	if !inside {
		test = c.far(q, g)
	}
	switch t.kind {
	case rowAdded:
		v, left := c.add(q, off, n, g, t.add)
		cycles = 94 + when(c.bytes, 40) + v
		if left < 0 {
			return cycles, q + n, 0
		}
		v, next, then = c.addInHand(off, q+g, left, t.add)
		return cycles + v, next, then
	case rowSkip:
		if n > RowMatchMost {
			return c.skipped(130+when(c.bytes, 20), q, n, g)
		}
		return c.skipped(92, q, n, g)
	case rowMatch:
		if n > RowMatchMost {
			v, left := c.from(q, off, n, g)
			return c.after(100+when(inside, 36)+when(c.bytes, 20)+test+v, left, rowMatch, off, q, n,
				g)
		}
		if !inside {
			v, left := c.low(q, off, n, g)
			return c.after(94+test+v, left, rowMatch, off, q, n, g)
		}
		if n <= g {
			return 80 + test + 12*n, q + n, 0
		}
		return c.after(232+test+12*g+c.cut(off), n-g, rowMatch, off, q, n, g)
	case rowRepeat:
		v, left := c.from(q, 1, n, g)
		return c.after(100+when(c.added, 18)+v, left, rowMatch, 1, q, n, g)
	case rowLiterals:
		head := 80 // k = 2
		switch {
		case c.bytes:
			head = 100
		case c.added:
			head = 88 + when(r*c.unit == 32, 4)
		}
		if n <= g {
			return head + 32 + 12*n, q + n, 0
		}
		return c.after(head+162+12*g, n-g, rowLiterals, 0, q, n, g)
	case rowLiteralMatch:
		return c.literal(q, n, off, g, t)
	}
	panic("a call has a span, and its cycles are those of the tokens in it")
}

// literal is a literal match, n units with the literal.
func (c *rowCost) literal(q, n, off, g int, t *rowToken) (cycles, next, then int) {
	switch {
	case g == 0: // maat_lmagain: the next refill reads it again
		cycles, next, then = c.step(q, 1, t)
		return cycles + 256 + c.readsFirst(), next, then
	case n <= g:
		if off > 0 && (q+1)%c.ring >= off {
			return 128 + c.near + 12*n, q + n, 0
		}
		if off == 0 {
			return c.skipped(150, q+1, n-1, g-1)
		}
		v, left := c.low(q+1, off, n-1, g-1)
		return c.after(152+c.far(q+1, g-1)+v, left, rowMatch, off, q+1, n-1, g-1)
	case off == 0: // maat_lmcut
		return c.skipped(160, q+1, n-1, g-1)
	}
	v, left := c.from(q+1, off, n-1, g-1)
	return c.after(130+v, left, rowMatch, off, q+1, n-1, g-1)
}

// open is a call that opens a frame, with the end of its span, shared one
// that is the last token of a span, and unread the part of open behind the
// span, which does not run where the refills end in the span.
func (c *rowCost) open() int   { return 274 + when(c.bytes, 20) }
func (c *rowCost) shared() int { return 122 + when(c.bytes, 20) }
func (c *rowCost) unread() int { return 98 }

// back is a go to, whose first token is read without a test of a span.
func (c *rowCost) back() int { return 92 + when(c.bytes, 52) }

// beside is the cycles of a call of MAAT_rows_next beside its turns of
// columns, in a row of a period. The first row has maat_last, the last idle
// turn of the period before, or where every row has a turn of a column
// maat_period, from the last column to the first. Each turn has the 32 of the
// jump to it.
func (c *rowCost) beside(period, row, turns int) int {
	phase, page := period*c.refill%c.ring, c.ring*c.unit == RowRingMost
	wraps := when(phase+c.refill == c.ring, 2)
	more := 78 * max(0, turns-1) // maat_more
	switch {
	case row > 0:
		return more + when(turns == 0, 92) // maat_idle
	case turns == 0 && page:
		return 120
	case turns == 0:
		return 150 + wraps
	case page:
		return more + 52
	}
	return more + 106 + wraps + when(phase == 0, 14)
}

// more is the cycles that a token one unit longer adds on the same path.
func (c *rowCost) more(t *rowToken) int {
	switch {
	case t.kind == rowSkip, t.kind == rowLiteralMatch && t.off == 0:
		return 0
	case t.kind == rowAdded:
		return 20
	}
	return 12
}

// path is the units a token that ends at unit at can add on the same path: up
// to the end of the refill, and up to the unit whose source is the ring's
// first. A token that ends with a refill is on a path of one length.
func (c *rowCost) path(at, off int) int {
	if at%c.refill == 0 {
		return 0
	}
	units := c.refill - 1 - at%c.refill
	if off > 0 {
		units = min(units, (off+c.ring-at%c.ring)%c.ring)
	}
	return units
}

// size is the bytes of a token.
func (c *rowCost) size(t *rowToken) int {
	switch t.kind {
	case rowLiterals:
		return 2 - when(c.bytes, 1) + int(t.n)*c.unit
	case rowRepeat:
		return 1
	case rowLiteralMatch, rowAdded:
		return 2 + c.unit
	case rowCall:
		return 4
	}
	return 2 + when(t.n > RowMatchMost, 2) // a match or a skip
}
