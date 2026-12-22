package main

import "fmt"

const never = 1 << 60

// longest is the most units of a long form, 16383: twice them fits a word.
const longest = 16383

// column is a section of a column: the whole table, or a part of it before
// or behind the row where the loop begins.
type column struct {
	units       []uint32
	rows        int     // the units of the table
	first       int     // the first unit of the section
	last, end   int     // the refills end at last, and the last token runs to end
	loop        *column // the section behind the loop's row
	skips, runs []int32
	matches     [][5]source
	adds        [][4]source
}

// over is whether the refills end before a token is read at unit q.
func (l *column) over(q, fresh int) bool {
	return q > l.last || q == l.last && fresh == 1
}

// source is the most units a token can write from off units back.
type source struct{ n, off, add int32 }

// The matches of a unit in five classes, by what they cost: a fast source in
// the ring, the part of a fast source before the ring's end, all of it past
// that end, and the two of an odd offset at k = 1.
func (c *coder) findMatches(l *column) {
	l.matches = make([][5]source, l.end+1)
	l.skips, l.runs = make([]int32, l.end+1), make([]int32, l.end+1)
	for off := 1; off <= c.ring && off < l.end; off++ {
		n := 0
		fast := !c.slow(off)
		for i := l.end - 1; i >= off+l.first; i-- {
			if i < l.rows && l.units[i] != l.units[i-off] {
				n = 0
				continue
			}
			n = min(n+1, longest)
			if off == c.ring {
				if c.skips {
					l.skips[i] = int32(n)
				}
				continue
			}
			if off == 1 && c.repeats {
				l.runs[i] = int32(n)
			}
			p := i % c.ring
			keep := func(class, n int) {
				if m := &l.matches[i][class]; n > int(m.n) {
					*m = source{n: int32(n), off: int32(off)}
				}
			}
			switch {
			case fast && p >= off:
				keep(0, n)
			case fast:
				keep(1, min(n, off-p))
				keep(2, n)
			case p >= off:
				keep(3, n)
			default:
				keep(4, n)
			}
		}
	}
}

// change is the constant an added match adds to b for a.
func (c *coder) change(a, b uint32) (int32, bool) {
	if c.bytes {
		by := int32(a) - int32(b)
		return by, by != 0 && by >= -128 && by <= 127
	}
	return int32(uint16(a - b)), a != b
}

// findAdds is the longest added match of a unit in four classes: whether the
// source passes the ring's end, and whether its offset is slow.
func (c *coder) findAdds(l *column) {
	l.adds = make([][4]source, l.end+1)
	for off := 1; off < c.ring && off < l.end; off++ {
		n, by := 0, int32(0)
		for q := l.end - 1; q >= off+l.first; q-- {
			if q >= l.rows {
				n++
				by = 0
				continue
			}
			v, ok := c.change(l.units[q], l.units[q-off])
			switch {
			case !ok:
				n = 0
				continue
			case by == 0 || v == by:
				n = min(n+1, longest)
			default:
				n = 1
			}
			by = v
			class := when(q%c.ring < off, 1) + when(c.slow(off), 2)
			if m := &l.adds[q][class]; n > int(m.n) {
				*m = source{int32(n), int32(off), v}
			}
		}
	}
}

// edge is a call found at a unit in the pass before: where it ends, and its
// price.
type edge struct{ next, fresh, price int }

// plan prices every unit of a section from its end: the least sum of bytes
// at the weight and of cycles, over the tokens at the unit and the calls of
// the pass before.
func (c *coder) plan(l *column, calls map[int][]edge, end [2]int) {
	c.l = l
	for fresh := range 2 {
		c.value[fresh] = make([]int, l.end+1)
		c.alone[fresh] = make([]int, l.end+1)
		c.choice[fresh] = make([]token, l.end+1)
		c.value[fresh][l.end] = end[fresh]
	}
	for q := l.end - 1; q >= l.first; q-- {
		for fresh := range 2 {
			if fresh == 1 && q%c.refill != 0 {
				c.value[1][q] = never
				continue
			}
			if l.over(q, fresh) {
				continue // the last refill has run
			}
			low := c.tokensAt(q, fresh)
			for _, e := range calls[2*q+fresh] {
				low = min(low, e.price+c.value[e.fresh][e.next])
			}
			c.value[fresh][q] = low
		}
	}
}

// tokensAt leaves the token of the least price at a unit in choice, and
// returns the price.
func (c *coder) tokensAt(q, fresh int) int {
	l := c.l
	low, pick := never, token{}
	try := func(t token) {
		cycles, next, then := c.step(q, fresh, &t)
		if v := c.weight*c.size(&t) + cycles + c.value[then][next]; v < low {
			low, pick = v, t
		}
	}
	most := 64
	if c.repeats {
		most = 16
	}
	for n := 1; n <= min(most, l.end-q); n++ {
		try(token{kind: literalRun, n: int32(n)})
	}
	// every length a control byte has, and the longest of a long form by
	// where they end in a refill
	lengths := func(k kind, m source, from int) {
		to := int(m.n)
		for n := from; n <= min(63, to); n++ {
			try(token{kind: k, n: int32(n), off: m.off})
		}
		if to > 63 && c.long {
			for n := to; n > max(63, to-c.refill); n-- {
				try(token{kind: k, n: int32(n), off: m.off})
			}
		}
	}
	lengths(skip, source{n: l.skips[q]}, 1)
	for n := 1; n <= min(48-c.codes, int(l.runs[q])); n++ {
		try(token{kind: repeat, n: int32(n), off: 1})
	}
	// a class is tried at the lengths the cheaper ones leave
	classes := func(at int, each func(m source, from int)) {
		m := &l.matches[at]
		fast := m[0].n
		near := max(fast, m[1].n)
		each(m[0], 1)
		each(m[1], int(fast)+1)
		each(m[2], int(near)+1)
		each(m[3], int(fast)+1)
		each(m[4], int(max(near, m[2].n, m[3].n))+1)
	}
	classes(q, func(m source, from int) { lengths(match, m, from) })
	if q+1 < l.end {
		literal := func(m source, from int) {
			for n := from; n <= min(63, int(m.n)); n++ {
				try(token{kind: literalMatch, n: int32(n + 1), off: m.off})
			}
		}
		classes(q+1, literal)
		literal(source{n: l.skips[q+1]}, 1)
	}
	if l.adds != nil {
		most := 64
		if c.bytes {
			most = c.codes + 1
		}
		for _, m := range l.adds[q] {
			for n := 2; n <= min(most, int(m.n)); n++ {
				try(token{kind: added, n: int32(n), off: m.off, add: m.add})
			}
		}
	}
	c.alone[fresh][q], c.choice[fresh][q] = low, pick
	return low
}

// key is the 4 bytes of the column at a unit, for the index of the tokens.
func (c *coder) key(q int) (uint32, bool) {
	count := 4 / c.unit
	if q+count > c.l.rows {
		return 0, false
	}
	var key uint32
	for _, v := range c.l.units[q : q+count] {
		key = key<<(8*uint(c.unit)) | v
	}
	return key, true
}

// writes is whether a token written before writes the units of the column at
// q.
func (c *coder) writes(t *token, q int) bool {
	l := c.l
	n, off := int(t.n), int(t.off)
	if q+n > l.end {
		return false
	}
	same := func(at, off, n int) bool {
		if at-off < l.first {
			return false
		}
		for i := at; i < at+n && i < l.rows; i++ {
			if l.units[i] != l.units[i-off] {
				return false
			}
		}
		return true
	}
	switch t.kind {
	case section:
		return false
	case added:
		if q-off < l.first {
			return false
		}
		for i := q; i < q+n && i < l.rows; i++ {
			if v, ok := c.change(l.units[i], l.units[i-off]); !ok || v != t.add {
				return false
			}
		}
		return true
	case literalRun:
		for i, v := range t.literals {
			if q+i < l.rows && l.units[q+i] != v {
				return false
			}
		}
		return true
	case skip:
		return int(l.skips[q]) >= n || same(q, c.ring, n)
	case literalMatch:
		if q < l.rows && l.units[q] != t.literals[0] {
			return false
		}
		if off == 0 {
			off = c.ring
		}
		return same(q+1, off, n-1)
	}
	return same(q, off, n)
}

// end is a place where a call may end: the unit, the bytes of its span and
// the cycles of the tokens in it.
type end struct{ next, fresh, span, cycles, deep int }

// replay is the places where a call to the tokens from first on may end.
func (c *coder) replay(first, q, fresh int, out []end) []end {
	out = out[:0]
	if len(c.stream)+4-int(c.tokens[first].at) > 32767 {
		return out
	}
	span, cycles, deep := 0, 0, 0
	var run func(which int, last bool) bool
	run = func(which int, last bool) bool {
		t := &c.tokens[which]
		if t.kind != call {
			if !c.writes(t, q) {
				return false
			}
			v, next, then := c.step(q, fresh, t)
			cycles, q, fresh = cycles+v, next, then
			return true
		}
		if last {
			cycles += c.shared()
		} else {
			cycles += c.open()
		}
		for k, sum := int(t.first), 0; sum < int(t.span); k++ {
			sum += int(c.tokens[k].size)
			if !run(k, sum == int(t.span)) {
				return false
			}
		}
		return true
	}
	for which := first; which < len(c.tokens); which++ {
		t := &c.tokens[which]
		if span+int(t.size) > 255 || (t.kind == call && int(t.deep) >= c.depth) ||
			c.l.over(q, fresh) || !run(which, false) {
			break
		}
		span += int(t.size)
		deep = max(deep, int(t.deep))
		e := end{q, fresh, span, cycles, deep}
		if t.kind == call {
			e.cycles += c.shared() - c.open()
		}
		if c.l.over(q, fresh) {
			e.cycles -= 98 // the refills end before the return
		}
		out = append(out, e)
	}
	return out
}

// write writes a section from unit q on, along the prices of plan. A call is
// written where it costs less than the token beside it. The calls it finds
// are added to found, for the plan of the next pass.
func (c *coder) write(l *column, found map[int][]edge, q, fresh int) (int, int) {
	c.l = l
	if q == 0 {
		// the state before the first refill is a skip at its end
		c.cycles += c.readsFirst()
		c.price += c.readsFirst()
	}
	var ends []end
	for q < l.end && !l.over(q, fresh) {
		low, t := c.alone[fresh][q], c.choice[fresh][q]
		cycles, next, then := c.step(q, fresh, &t)
		if key, ok := c.key(q); ok && c.calls {
			for _, first := range c.index[key] {
				ends = c.replay(int(first), q, fresh, ends)
				for _, e := range ends {
					v := 4*c.weight + c.open() + e.cycles + c.value[e.fresh][e.next]
					if v < low {
						low = v
						t = token{kind: call, first: first, span: int32(e.span), deep: int32(e.deep + 1)}
						cycles, next, then = c.open()+e.cycles, e.next, e.fresh
					}
				}
			}
		}
		if found != nil && c.calls {
			c.findCalls(found, q, next, ends)
		}
		c.emit(t, q)
		c.cycles += cycles
		c.price += cycles + c.weight*int(c.tokens[len(c.tokens)-1].size)
		q, fresh = next, then
	}
	return q, fresh
}

// findCalls adds the calls at the units from q to next.
func (c *coder) findCalls(found map[int][]edge, q, next int, ends []end) {
	for at := q; at < next; at++ {
		key, ok := c.key(at)
		if !ok {
			return
		}
		for fresh := range 2 {
			if fresh == 1 && at%c.refill != 0 {
				continue
			}
			for _, first := range c.index[key] {
				ends = c.replay(int(first), at, fresh, ends)
				for _, e := range ends {
					found[2*at+fresh] = append(found[2*at+fresh],
						edge{e.next, e.fresh, 4*c.weight + c.open() + e.cycles})
				}
			}
		}
	}
}

// emit appends a token to the stream, and its place to the index.
func (c *coder) emit(t token, q int) {
	l := c.l
	n, at := int(t.n), len(c.stream)
	put := func(b ...int) {
		for _, v := range b {
			c.stream = append(c.stream, byte(v))
		}
	}
	literals := func(n int) {
		t.literals = make([]uint32, n)
		copy(t.literals, l.units[min(q, l.rows):])
		for _, v := range t.literals {
			if !c.bytes {
				put(int(v >> 8))
			}
			put(int(v))
		}
	}
	back := 0 // the offset byte, 0 for a skip
	if t.off > 0 {
		back = 256 - c.unit*int(t.off)
	}
	switch t.kind {
	case literalRun:
		switch {
		case c.bytes:
			put(2*n - 1 + when(c.repeats, 96))
		case c.adds:
			put(2*n-1, 0)
		default:
			put(1, 256-2*n)
		}
		literals(n)
	case repeat:
		put(2*n - 1)
	case added:
		if c.bytes {
			put(2*(48-c.codes+n-1)-1, back, int(t.add))
		} else {
			put(2*n-1, back, int(t.add>>8), int(t.add))
		}
	case match, skip:
		if n <= 63 {
			put(256-2*n, back)
		} else {
			put(0x80, back, (65536-2*n)>>8, 65536-2*n)
		}
	case literalMatch:
		put(2*(n-1), back)
		literals(1)
	case call:
		w := at + 4 - int(c.tokens[t.first].at)
		put(0, int(t.span), w>>8, w)
	}
	t.at, t.size = int32(at), int32(len(c.stream)-at)
	if int(t.size) != c.size(&t) {
		panic(fmt.Sprintf("a token of kind %d has %d bytes, and its price counts %d", t.kind, t.size, c.size(&t)))
	}
	if key, ok := c.key(q); ok && c.calls {
		list := append([]int32{int32(len(c.tokens))}, c.index[key]...)
		c.index[key] = list[:min(len(list), c.tries)]
	}
	c.tokens = append(c.tokens, t)
}

// frames is the most frames open at once.
func (c *coder) frames() int {
	most := 0
	var run func(first, span, open int)
	run = func(first, span, open int) {
		most = max(most, open)
		for k, sum := first, 0; sum < span; k++ {
			t := &c.tokens[k]
			sum += int(t.size)
			if t.kind == call {
				run(int(t.first), int(t.span), open+when(sum < span, 1))
			}
		}
	}
	for i := range c.tokens {
		if t := &c.tokens[i]; t.kind == call {
			run(int(t.first), int(t.span), 1)
		}
	}
	return most
}

// packed is the stream of a table, with the start of each column in it.
type packed struct {
	stream []byte
	starts []int
	frames int
	cycles int
	price  int
	kinds  map[string][2]int // the tokens and the bytes of each kind
}

// pack writes the columns as one stream, in passes: each pass after the first
// is planned with the calls of the pass before, and the cheapest is kept.
func pack(columns []*column, o options) packed {
	c := newCoder(o)
	for _, l := range columns {
		for ; l != nil; l = l.loop {
			c.findMatches(l)
			if o.adds {
				c.findAdds(l)
			}
		}
	}
	passes := o.passes
	if !o.calls {
		passes = 1
	}
	var kept packed
	calls := make([]map[int][]edge, len(columns))
	for pass := range passes {
		c.tokens, c.stream, c.cycles, c.price = nil, nil, 0, 0
		c.index = map[uint32][]int32{}
		found := make([]map[int][]edge, len(columns))
		starts := make([]int, len(columns))
		for i, l := range columns {
			if pass+1 < passes {
				found[i] = map[int][]edge{}
			}
			starts[i] = len(c.stream)
			if l.loop == nil {
				c.plan(l, calls[i], [2]int{})
				c.write(l, found[i], 0, 1)
			} else {
				c.looped(l, calls[i], found[i])
			}
		}
		calls = found
		if kept.stream == nil || c.price < kept.price {
			kept = packed{c.stream, starts, c.frames(), c.cycles, c.price, c.kinds()}
		}
	}
	return kept
}

// looped writes the section before the loop's row, the loop, and the go to
// that moves the stream back to the loop's first token.
func (c *coder) looped(l *column, calls, found map[int][]edge) {
	again := 6*c.weight + c.back()
	at := func(value [2][]int, q int) [2]int {
		if q%c.refill == 0 {
			return [2]int{value[0][q], value[1][q]}
		}
		return [2]int{value[0][q], never}
	}
	end := [2]int{again, never}
	if l.loop.end%c.refill == 0 {
		end[1] = again
	}
	c.plan(l.loop, calls, end)
	value, alone, choice := c.value, c.alone, c.choice
	q, fresh := 0, 1
	if l.end > 0 {
		c.plan(l, calls, at(value, l.end))
		q, fresh = c.write(l, found, q, fresh)
		c.tokens = append(c.tokens, token{kind: section})
	}
	c.value, c.alone, c.choice = value, alone, choice
	first := len(c.stream)
	c.write(l.loop, found, q, fresh)
	back := len(c.stream) + 6 - first
	c.stream = append(c.stream, 0, 0, byte(back>>24), byte(back>>16), byte(back>>8), byte(back))
	c.tokens = append(c.tokens, token{kind: section})
	c.cycles += c.back()
	c.price += again
}

// kinds is the tokens of the stream by kind, with their bytes.
func (c *coder) kinds() map[string][2]int {
	names := map[kind]string{literalRun: "literal run", match: "match", skip: "skip", repeat: "repeat",
		literalMatch: "literal match", added: "added match", call: "call"}
	out := map[string][2]int{}
	for i := range c.tokens {
		t := &c.tokens[i]
		if t.kind == section {
			continue
		}
		name := names[t.kind]
		if (t.kind == match || t.kind == skip) && t.n > 63 {
			name = "long " + name
		}
		sum := out[name]
		out[name] = [2]int{sum[0] + 1, sum[1] + int(t.size)}
	}
	return out
}
