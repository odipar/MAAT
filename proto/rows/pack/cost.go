package main

// The cycles of rows.S, path by path: what the parse weighs with the bytes,
// and what rig.py measures. A method has the name of the label it follows.

type kind uint8

const (
	literalRun kind = iota + 1
	match
	skip
	repeat
	literalMatch // at offset 0 the units behind the literal are a skip
	added
	call
	section // between two sections, where a span ends
)

type options struct {
	unit, refill, ring   int // the unit in bytes, a refill and the ring in units
	weight               int // cycles a byte
	depth, tries, passes int
	repeats, adds        bool
	codes                int // k = 1: the control bytes of the added matches
	long, skips, calls   bool
}

type token struct {
	kind        kind
	n, off, add int32
	literals    []uint32
	span, first int32 // a call: the bytes and the first token of its span
	deep        int32 // the calls around the innermost token of a call
	at, size    int32 // its place in the stream
}

// coder packs the columns of one table.
type coder struct {
	options
	bytes  bool    // k = 1
	short  bool    // a ring below 256 bytes
	rounds [][]int // by offset, the cycles of whole refills over two rounds of the ring
	l      *column

	value  [2][]int   // by unit, the least price from there to the end
	choice [2][]token // the token of the least price beside the calls
	alone  [2][]int   // its price
	tokens []token
	stream []byte
	index  map[uint32][]int32 // the tokens by the first 4 bytes they write
	cycles int
	price  int
}

func when(b bool, n int) int {
	if b {
		return n
	}
	return 0
}

func newCoder(o options) *coder {
	c := &coder{options: o, bytes: o.unit == 1, short: o.ring*o.unit < 256}
	c.rounds = make([][]int, o.ring)
	turns := o.ring / o.refill
	for off := range o.ring {
		c.rounds[off] = make([]int, 2*turns+1)
		for i := range 2 * turns {
			c.rounds[off][i+1] = c.rounds[off][i] + c.whole(off, (i%turns)*o.refill)
		}
	}
	return c
}

// whole is a refill that a match in hand covers, whose first unit is at p in
// the ring: p_fill1, p_fill2 and p_match.
func (c *coder) whole(off, p int) int {
	size := c.refill * c.unit
	switch {
	case off*c.unit == 1:
		return 218 + 3*size + when(c.short, 18+when(p == 0, 6))
	case off*c.unit == 2:
		return 184 + 3*size + when(c.short, 22+when(p == 0, 6))
	case p >= off:
		return 180 + 5*size
	case p-off+c.refill <= 0:
		return 200 + 5*size + when(c.short, 8)
	}
	return 272 + 6*size + when(c.short, 8) // p_match_split
}

// slow is whether a match in hand reads its bytes one by one, at p_any.
func (c *coder) slow(off int) bool { return c.bytes && off&1 == 1 && off >= 3 }

// cut is t_cend: the path of the match in hand, by its offset.
func (c *coder) cut(off int) int {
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

// in is t_in: n units under a budget of g, and the units in hand behind the
// refill, or -1 where the token ends in it.
func (c *coder) in(off, n, g int) (cycles, left int) {
	if n <= g {
		return 36 + 12*n, -1
	}
	return 148 + 12*g + c.cut(off), n - g
}

// at is the place in the ring where a token writes unit q. A token read with
// no budget left at the end of a ring below 256 bytes writes at that end: the
// address wraps in the next refill.
func (c *coder) at(q, g int) int {
	p := q % c.ring
	if p == 0 && g == 0 && c.short {
		return c.ring
	}
	return p
}

// low is t_low, a source behind the ring's first byte.
func (c *coder) low(q, off, n, g int) (cycles, left int) {
	cycles = 24 + when(c.bytes, 4) + when(c.short, 8)
	end := off - q%c.ring // the units up to the ring's end
	switch {
	case n <= end:
		cycles += 10
	case g <= end:
		cycles += 26
	default:
		cycles += 66 + 12*end
		n -= end
		g -= end
	}
	rest, left := c.in(off, n, g)
	return cycles + rest, left
}

// match is t_match.
func (c *coder) match(q, off, n, g int) (cycles, left int) {
	if c.at(q, g) >= off {
		cycles, left = c.in(off, n, g)
		return cycles + 20, left
	}
	cycles, left = c.low(q, off, n, g)
	return cycles + 32, left
}

// add is t_add.
func (c *coder) add(q, off, n, g int, by int32) (cycles, left int) {
	if p := c.at(q, g); p >= off {
		cycles = 16
	} else {
		end := off - p
		cycles = 38 + when(c.short, 8) + when(c.bytes, 4)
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
func (c *coder) inHand(k kind, off, q, left int) (cycles, next, fresh int) {
	r, last := c.refill, c.l.last
	if k == match && c.slow(off) {
		for left >= r && q < last {
			v, rest := c.match(q, off, left, r)
			cycles += 166 + v
			q += r
			if rest < 0 {
				return cycles, q, 0
			}
			left -= r
		}
	} else if whole := min(left/r, (last-q)/r); whole > 0 {
		switch k {
		case skip:
			cycles += 124 * whole
		case literalRun:
			cycles += (188 + 12*r) * whole
		default:
			turns := c.ring / r
			i := q / r % turns
			sum := c.rounds[off]
			cycles += whole/turns*sum[turns] + sum[i+whole%turns] - sum[i]
		}
		q += whole * r
		left -= whole * r
	}
	if q >= last {
		if left == 0 {
			return cycles, q, 1
		}
		return cycles, q + left, 0
	}
	switch {
	case k == skip:
		cycles += c.readsFirst()
	case k == literalRun:
		cycles += 158 + 12*left
	case q%c.ring >= off:
		cycles += 176 + 12*left
	case left == 0:
		cycles += 174
	default:
		v, _ := c.low(q, off, left, r)
		cycles += 194 + v
	}
	return cycles, q + left, when(left == 0, 1)
}

// addInHand is the refills of an added match in hand: p_add and p_add_any.
func (c *coder) addInHand(off, q, left int, by int32) (cycles, next, fresh int) {
	r, size := c.refill, c.refill*c.unit
	words := !c.bytes || off&1 == 0
	for q < c.l.last {
		p := q % c.ring
		switch {
		case left == 0:
			return cycles + 144, q, 1
		case words && left >= r && (p >= off || p+r <= off):
			cycles += 192 + 10*size + when(p < off, 20+when(c.short, 8))
			q += r
			left -= r
			continue
		case words && left >= r:
			cycles += 126 + when(c.short, 8)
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

// readsFirst is a refill that reads a token at its first unit: p_skip_ends.
func (c *coder) readsFirst() int { return 148 + when(c.bytes, 8) }

func (c *coder) after(cycles, left int, k kind, off, q, n, g int) (int, int, int) {
	if left < 0 {
		return cycles, q + n, 0
	}
	v, next, fresh := c.inHand(k, off, q+g, left)
	return cycles + v, next, fresh
}

// skipped is t_skip.
func (c *coder) skipped(cycles, q, n, g int) (int, int, int) {
	if n <= g {
		return cycles + 30 + when(c.bytes, 12), q + n, 0
	}
	v, next, fresh := c.inHand(skip, 0, q+g, n-g)
	return cycles + 148 + v, next, fresh
}

// step is a token read at unit q: its cycles up to the read of the next,
// and where that is. fresh is 1 where the refill begins at q, and 0 where the
// token is read behind another one of the same refill.
func (c *coder) step(q, fresh int, t *token) (cycles, next, then int) {
	r := c.refill
	g := (r - q%r) % r
	if g == 0 && fresh == 1 {
		g = r
	}
	n, off := int(t.n), int(t.off)
	inside := c.at(q, g) >= off
	switch t.kind {
	case added:
		v, left := c.add(q, off, n, g, t.add)
		cycles = 94 + when(c.bytes, 40) + v
		if left < 0 {
			return cycles, q + n, 0
		}
		v, next, then = c.addInHand(off, q+g, left, t.add)
		return cycles + v, next, then
	case skip:
		if n > 63 {
			return c.skipped(130+when(c.bytes, 20), q, n, g)
		}
		return c.skipped(92, q, n, g)
	case match:
		if n > 63 {
			v, left := c.match(q, off, n, g)
			return c.after(100+when(inside, 36)+when(c.bytes, 20)+v, left, match, off, q, n, g)
		}
		if !inside {
			v, left := c.low(q, off, n, g)
			return c.after(94+v, left, match, off, q, n, g)
		}
		if n <= g {
			return 80 + 12*n, q + n, 0
		}
		return c.after(232+12*g+c.cut(off), n-g, match, off, q, n, g)
	case repeat:
		v, left := c.match(q, 1, n, g)
		return c.after(100+when(c.adds, 18)+v, left, match, 1, q, n, g)
	case literalRun:
		head := 70 + when(c.adds, 18)
		if c.bytes {
			head = 72 + when(c.repeats, 28) - when(c.adds, 4)
		}
		if n <= g {
			return head + 32 + 12*n, q + n, 0
		}
		return c.after(head+162+12*g, n-g, literalRun, 0, q, n, g)
	case literalMatch:
		return c.literal(q, n, off, g, t)
	}
	panic("a call has a span, and its cycles are those of the tokens in it")
}

// literal is a literal match, n units with the literal.
func (c *coder) literal(q, n, off, g int, t *token) (cycles, next, then int) {
	head := 80 + when(c.bytes || c.adds, 6)
	switch {
	case g == 0: // t_lmagain: the next refill reads it again
		cycles, next, then = c.step(q, 1, t)
		return cycles + head + 170 + c.readsFirst(), next, then
	case n <= g:
		if off > 0 && (q+1)%c.ring >= off {
			return head + 42 + 12*n, q + n, 0
		}
		if off == 0 {
			return c.skipped(head+64, q+1, n-1, g-1)
		}
		v, left := c.low(q+1, off, n-1, g-1)
		return c.after(head+66+v, left, match, off, q+1, n-1, g-1)
	case off == 0: // t_lmcut
		return c.skipped(head+74, q+1, n-1, g-1)
	}
	v, left := c.match(q+1, off, n-1, g-1)
	return c.after(head+44+v, left, match, off, q+1, n-1, g-1)
}

// open is a call that opens a frame, with the end of its span, and shared one
// that is the last token of a span.
func (c *coder) open() int   { return 274 + when(c.bytes, 20) }
func (c *coder) shared() int { return 122 + when(c.bytes, 20) }

// back is a go to.
func (c *coder) back() int { return 106 + when(c.bytes, 62) }

// size is the bytes of a token.
func (c *coder) size(t *token) int {
	switch t.kind {
	case literalRun:
		return 2 - when(c.bytes, 1) + int(t.n)*c.unit
	case repeat:
		return 1
	case literalMatch:
		return 2 + c.unit
	case call:
		return 4
	case added:
		return 2 + c.unit
	}
	return 2 + when(t.n > 63, 2)
}
