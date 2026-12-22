package maat

import "slices"

const never = 1 << 60

// rowColumn is a section of a column: all of it, or the part before or
// behind the unit where the loop begins.
type rowColumn struct {
	units []uint32
	rows  int        // the units of the column, with the copies of a short loop
	first int        // the first unit of the section
	last  int        // the refills end here
	end   int        // the last token runs to here
	loop  *rowColumn // the section behind the loop point

	// by unit, the units a skip, a repeat and a match two bytes back can write
	skips, runs, fills []int16

	matches [][5]rowSource // by unit and class, the longest match
	adds    [][4]rowSum    // by unit and class, the longest added match
}

// rowSource is the most units a token can write from off units back.
type rowSource struct {
	n   int16
	off uint8
}

// rowSum is a rowSource with the constant an added match adds.
type rowSum struct {
	n   int16
	off uint8
	add int16
}

// rowShortLoop is the units, at the least, of the copies of a loop that fits
// in the ring.
const rowShortLoop = 1024

// newRowColumn is a column of units whose loop begins at unit loop, or -1.
//
// Without a loop the refills go on for one past the last unit, and the last
// token runs a unit past that: a reader refills a ring a period ahead, and
// the units behind the column are free. With one the column is two sections,
// and the refills go on in the loop. A loop that fits in the ring is played
// once in the first section, and the second is copies of it, so that a pass
// is mostly one token.
func newRowColumn(units []uint32, loop, refill, ring int) *rowColumn {
	rows := len(units)
	if loop < 0 {
		last := (rows+refill-1)/refill*refill + refill
		return &rowColumn{units: units, rows: rows, last: last, end: last + 1}
	}
	if size := rows - loop; size <= ring {
		units = append([]uint32(nil), units...)
		loop = rows
		for len(units) < rows+rowShortLoop {
			units = append(units, units[rows-size:rows]...)
		}
		rows = len(units)
	}
	l := &rowColumn{units: units, rows: rows, first: loop, last: never, end: rows}
	return &rowColumn{units: units, rows: rows, last: never, end: loop, loop: l}
}

// whole is the unit the last token of the column runs to.
func (l *rowColumn) whole() int {
	if l.loop != nil {
		return l.loop.end
	}
	return l.end
}

// over is whether the refills end before a token is read at unit q.
func (l *rowColumn) over(q, fresh int) bool {
	return q > l.last || q == l.last && fresh == 1
}

// again is the unit a reader has at unit at of the output, before the
// section, in the passes behind the first: the end of the loop.
func (l *rowColumn) again(at int) uint32 { return l.units[at+l.rows-l.first] }

// same is whether the unit off units before unit i is the unit there, in
// every pass. A unit behind the column is free.
func (l *rowColumn) same(i, off int) bool {
	at := i - off
	switch {
	case at < 0:
		return false
	case i >= l.rows:
		return true
	case l.units[i] != l.units[at]:
		return false
	}
	return at >= l.first || l.units[i] == l.again(at)
}

// rowToken is a token of a parse. Lengths and offsets count units, and a
// literal match has its literal in n. A call has the bytes and the first
// token of its span in n and off.
type rowToken struct {
	kind        rowKind
	n, off, add int32
}

// rowWritten is a token in the stream: the units of its literals, its first
// byte, its bytes, and of a call how many are open at once in it, itself
// among them. It writes the units from from on, up to the one before to.
type rowWritten struct {
	rowToken
	literals       []uint32
	at, size, deep int32
	from, to       int32
}

// rowEdge is a call at a unit to tokens of the pass before: the place where it
// ends, 2 * next + fresh, and the cycles of the tokens in it.
type rowEdge struct{ to, cycles int32 }

// rowCalls is the calls at the units of a column. Of the calls at a unit that
// end at one place it has the cheapest.
type rowCalls struct {
	edges  []rowEdge
	starts []int32 // by the place of a unit, its first edge
	last   []int32 // by the place where a call ends, the last edge to it
}

// newRowCalls is the calls of a column of so many units, none yet.
func newRowCalls(units int) *rowCalls {
	return &rowCalls{starts: make([]int32, 0, 2*units+3), last: make([]int32, 2*units+2)}
}

// begin begins the calls at a unit. The units come in order.
func (f *rowCalls) begin(q, fresh int) {
	for len(f.starts) <= 2*q+fresh {
		f.starts = append(f.starts, int32(len(f.edges)))
	}
}

// add adds a call to those of the last unit begun.
func (f *rowCalls) add(e rowEdge) {
	i := f.last[e.to]
	if i >= f.starts[len(f.starts)-1] && int(i) < len(f.edges) && f.edges[i].to == e.to {
		f.edges[i].cycles = min(f.edges[i].cycles, e.cycles)
		return
	}
	f.last[e.to] = int32(len(f.edges))
	f.edges = append(f.edges, e)
}

// at is the calls at a unit.
func (f *rowCalls) at(q, fresh int) []rowEdge {
	return f.edges[f.starts[2*q+fresh]:f.starts[2*q+fresh+1]]
}

// rowEnd is a place where a call may end: the unit, the bytes of its span,
// the cycles of the tokens in it, and the most calls open at once in it.
type rowEnd struct{ next, fresh, span, cycles, deep int }

// rowPlan is the prices of a section. By unit, and by whether a refill
// begins there: the least price from the unit to the end, the price of the
// best token at the unit that is not a call, and that token.
type rowPlan struct {
	value, alone [2][]int
	choice       [2][]rowToken
}

// rowParser packs the columns of one table.
type rowParser struct {
	*rowCost
	codes        rowCodes
	weight       int // cycles a byte
	depth, tries int
	calls        bool

	plans  [2]rowPlan // of the section before the loop point, and behind it
	tokens []rowWritten
	firsts []int // the first token of each column
	stream []byte
	index  map[uint32][]int32 // the tokens by the first 4 bytes they write, in order
	cycles int
	price  int

	// the unit in hand of plan: the least price so far, and its token
	low  int
	pick rowToken
}

// newRowParser is a parser for the options, at a ring of so many bytes.
func newRowParser(o RowOptions, ring int) *rowParser {
	return &rowParser{rowCost: newRowCost(o.Unit, o.Refill/o.Unit, ring/o.Unit),
		codes: rowCodesAt(o.Unit), weight: o.Weight, depth: o.Depth, tries: o.Tries, calls: !o.Plain,
		index: map[uint32][]int32{}}
}

// column is a column with the matches of its units.
func (c *rowParser) column(units []uint32, loop int) *rowColumn {
	column := newRowColumn(units, loop, c.refill, c.ring)
	for l := column; l != nil; l = l.loop {
		c.findMatches(l)
		c.findAdds(l)
	}
	return column
}

// findMatches is the matches of every unit in five classes, by what they
// cost: a fast source in the ring, the part of a fast source before the
// ring's end, all of it past that end, and the two of an odd offset at k = 1.
func (c *rowParser) findMatches(l *rowColumn) {
	l.matches = make([][5]rowSource, l.end+1)
	l.skips, l.runs = make([]int16, l.end+1), make([]int16, l.end+1)
	l.fills = make([]int16, l.end+1)
	for off := 1; off <= c.ring && off < l.end; off++ {
		n := 0
		first := when(c.slow(off), 3) // the class of a source in the ring
		for i := l.end - 1; i >= max(off, l.first); i-- {
			if !l.same(i, off) {
				n = 0
				continue
			}
			n = min(n+1, RowLongMost)
			if off == c.ring {
				l.skips[i] = int16(n)
				continue
			}
			if off == 1 && c.codes.repeats > 0 {
				l.runs[i] = int16(n)
			}
			m := &l.matches[i]
			p := i % c.ring
			if off*c.unit == 2 && p >= off {
				l.fills[i] = int16(n)
			}
			switch {
			case p >= off:
				m[first].longer(n, off)
			case first == 3:
				m[4].longer(n, off)
			default:
				m[1].longer(min(n, off-p), off)
				m[2].longer(n, off)
			}
		}
	}
}

// longer sets a source to n units at off where it has fewer.
func (m *rowSource) longer(n, off int) {
	if n > int(m.n) {
		m.n, m.off = int16(n), uint8(off)
	}
}

// changed is the constant between unit i and the unit off units before it,
// the same in every pass, and whether there is one. i is below l.rows.
func (c *rowParser) changed(l *rowColumn, i, off int) (int16, bool) {
	at := i - off
	if at < 0 {
		return 0, false
	}
	by := int32(l.units[i]) - int32(l.units[at])
	if by == 0 || c.bytes && by != int32(int8(by)) || at < l.first && l.units[at] != l.again(at) {
		return 0, false
	}
	return int16(by), true
}

// ahead is the units behind the column that an added match of its last unit
// can write: at k = 1 a sum there is a byte too.
func (c *rowParser) ahead(l *rowColumn, off int, add int16) int {
	units := l.end - l.rows
	for i := 0; c.bytes && i < units; i++ {
		if v := int(l.units[l.rows-off+i%off]) + (i/off+1)*int(add); v < 0 || v > 255 {
			return i
		}
	}
	return units
}

// findAdds is the longest added match of every unit in four classes: whether
// the source passes the ring's end, and whether its offset is slow.
func (c *rowParser) findAdds(l *rowColumn) {
	l.adds = make([][4]rowSum, l.end+1)
	for off := 1; off < c.ring && off < l.end; off++ {
		n, by := 0, int16(0)
		slow := when(c.slow(off), 2)
		for i := min(l.end, l.rows) - 1; i >= max(off, l.first); i-- {
			v, ok := c.changed(l, i, off)
			switch {
			case !ok:
				n = 0
				continue
			case i == l.rows-1:
				n = 1 + c.ahead(l, off, v)
			case v == by:
				n = min(n+1, RowLongMost)
			default:
				n = 1
			}
			by = v
			m := &l.adds[i][slow+when(i%c.ring < off, 1)]
			if n > int(m.n) {
				*m = rowSum{int16(n), uint8(off), v}
			}
		}
	}
}

// plan prices every unit of a section from its end: the least sum of bytes
// at the weight and of cycles, over the tokens at the unit and the calls of
// the pass before.
func (c *rowParser) plan(l *rowColumn, p *rowPlan, calls *rowCalls, end [2]int) {
	c.last = l.last
	call := 4*c.weight + c.open()
	for fresh := range 2 {
		if len(p.value[fresh]) <= l.end {
			p.value[fresh] = make([]int, l.end+1)
			p.alone[fresh] = make([]int, l.end+1)
			p.choice[fresh] = make([]rowToken, l.end+1)
		}
		p.value[fresh][l.end] = end[fresh]
	}
	for q := l.end - 1; q >= l.first; q-- {
		p.value[1][q] = never
		for fresh := range 2 {
			if fresh == 1 && q%c.refill != 0 {
				break
			}
			if l.over(q, fresh) {
				p.value[fresh][q] = 0 // the last refill has run
				continue
			}
			c.low = never
			c.tokensAt(l, p, q, fresh)
			p.alone[fresh][q], p.choice[fresh][q] = c.low, c.pick
			low := c.low
			if calls != nil {
				for _, e := range calls.at(q, fresh) {
					low = min(low, call+int(e.cycles)+p.value[e.to&1][e.to>>1])
				}
			}
			p.value[fresh][q] = low
		}
	}
}

// span tries a token at every length from from to to. Of equal prices it keeps
// the shortest, or with even at 1 the longest. step counts the first length on
// a path, and each length behind it on the path adds the same.
func (c *rowParser) span(p *rowPlan, q, fresh int, t rowToken, from, to, even int) {
	low, best, more := never, 0, c.more(&t)
	if t.kind == rowLiterals {
		more += c.weight * c.unit
	}
	for n := from; n <= to; n++ {
		t.n = int32(n)
		cycles, next, then := c.step(q, fresh, &t)
		price := c.weight*c.size(&t) + cycles
		if v := price + p.value[then][next]; v < low+even {
			low, best = v, n
		}
		for _, v := range p.value[0][q+n+1:][:min(c.path(q+n, int(t.off)), to-n)] {
			n++
			price += more
			if v += price; v < low+even {
				low, best = v, n
			}
		}
	}
	if low < c.low {
		t.n = int32(best)
		c.low, c.pick = low, t
	}
}

// tokensAt tries the tokens at a unit, but for the calls.
func (c *rowParser) tokensAt(l *rowColumn, p *rowPlan, q, fresh int) {
	c.span(p, q, fresh, rowToken{kind: rowLiterals}, 1, min(c.codes.literals, l.end-q), 0)
	c.lengths(p, q, fresh, rowSkip, rowSource{n: l.skips[q]}, 1)
	c.span(p, q, fresh, rowToken{kind: rowRepeat, off: 1}, 1, min(c.codes.repeats, int(l.runs[q])), 0)
	// a class is tried at the lengths the cheaper ones leave
	m := &l.matches[q]
	near := max(m[0].n, m[1].n)
	c.lengths(p, q, fresh, rowMatch, m[0], 1)
	c.lengths(p, q, fresh, rowMatch, m[1], int(m[0].n)+1)
	c.lengths(p, q, fresh, rowMatch, m[2], int(near)+1)
	c.lengths(p, q, fresh, rowMatch, m[3], int(m[0].n)+1)
	c.lengths(p, q, fresh, rowMatch, m[4], int(max(near, m[2].n, m[3].n))+1)
	if two := 2 / c.unit; int(m[0].off) != two {
		// two bytes back is the fastest source of a refill
		c.lengths(p, q, fresh, rowMatch, rowSource{l.fills[q], uint8(two)}, 1)
	}
	if q+1 < l.end {
		m := &l.matches[q+1]
		near := max(m[0].n, m[1].n)
		c.literal(p, q, fresh, m[0], 1)
		c.literal(p, q, fresh, m[1], int(m[0].n)+1)
		c.literal(p, q, fresh, m[2], int(near)+1)
		c.literal(p, q, fresh, m[3], int(m[0].n)+1)
		c.literal(p, q, fresh, m[4], int(max(near, m[2].n, m[3].n))+1)
		c.literal(p, q, fresh, rowSource{n: l.skips[q+1]}, 1)
	}
	for _, m := range l.adds[q] {
		c.span(p, q, fresh, rowToken{kind: rowAdded, off: int32(m.off), add: int32(m.add)}, 2,
			min(c.codes.addMost, int(m.n)), 0)
	}
}

// lengths tries a match or a skip: every length a control byte has from from
// on, and the longest of a long form by where they end in a refill.
func (c *rowParser) lengths(p *rowPlan, q, fresh int, k rowKind, m rowSource, from int) {
	t, to := rowToken{kind: k, off: int32(m.off)}, int(m.n)
	c.span(p, q, fresh, t, from, min(RowMatchMost, to), 0)
	c.span(p, q, fresh, t, max(RowMatchMost, to-c.refill)+1, to, 1)
}

// literal tries a literal match, at every length from from on.
func (c *rowParser) literal(p *rowPlan, q, fresh int, m rowSource, from int) {
	c.span(p, q, fresh, rowToken{kind: rowLiteralMatch, off: int32(m.off)}, from+1,
		min(RowMatchMost, int(m.n))+1, 0)
}

// key is the 4 bytes of the column at a unit, for the index of the tokens.
func (c *rowParser) key(l *rowColumn, q int) (uint32, bool) {
	if q+4/c.unit > l.rows {
		return 0, false
	}
	var key uint32
	for _, v := range l.units[q : q+4/c.unit] {
		key = key<<(8*uint(c.unit)) | v
	}
	return key, true
}

// writes is whether a token written before writes the units of the column at
// q.
func (c *rowParser) writes(l *rowColumn, t *rowWritten, q int) bool {
	n, off := int(t.n), int(t.off)
	if q+n > l.end {
		return false
	}
	switch t.kind {
	case rowSection:
		return false
	case rowLiterals:
		for i, v := range t.literals {
			if q+i < l.rows && l.units[q+i] != v {
				return false
			}
		}
		return true
	case rowAdded:
		if q < off || c.bytes && q >= l.rows {
			return false
		}
		for i := q; i < min(q+n, l.rows); i++ {
			if v, ok := c.changed(l, i, off); !ok || int32(v) != t.add {
				return false
			}
		}
		return q+n <= l.rows || q+n-l.rows <= c.ahead(l, off, int16(t.add))
	case rowSkip:
		return int(l.skips[q]) >= n
	case rowLiteralMatch:
		if q < l.rows && l.units[q] != t.literals[0] {
			return false
		}
		return c.matched(l, q+1, n-1, off)
	}
	return c.matched(l, q, n, off)
}

// matched is whether the n units at unit q are the ones off units before
// them, or a ring before them at an offset of 0. The longest match of the
// class is enough in most cases.
func (c *rowParser) matched(l *rowColumn, q, n, off int) bool {
	class := 0
	switch past := q%c.ring < off; {
	case off == 0:
		return int(l.skips[q]) >= n
	case c.slow(off):
		class = 3 + when(past, 1)
	case past:
		class = 2
	}
	switch m := l.matches[q][class]; {
	case int(m.n) < n:
		return false
	case int(m.off) == off:
		return true
	}
	for i := q; i < q+n; i++ {
		if !l.same(i, off) {
			return false
		}
	}
	return true
}

// before is the tokens a call from token which is tried at: the last ones
// before it that write the 4 bytes of a key first, in order.
func (c *rowParser) before(which int, key uint32) []int32 {
	list := c.index[key]
	if n := len(list); n > 0 && int(list[n-1]) >= which {
		n, _ = slices.BinarySearch(list, int32(which))
		list = list[:n]
	}
	return list[max(0, len(list)-c.tries):]
}

// replay is the places where a call from byte at of the stream to the tokens
// from first to end may end.
func (c *rowParser) replay(l *rowColumn, first, end, at, q, fresh int, out []rowEnd) []rowEnd {
	out = out[:0]
	if at+4-int(c.tokens[first].at) > BackMost {
		return out
	}
	span, deep := 0, 0
	r := rowReplay{l: l, q: q, fresh: fresh}
	for which := first; which < end; which++ {
		t := &c.tokens[which]
		if span+int(t.size) > SpanMost || int(t.deep) >= c.depth || l.over(r.q, r.fresh) ||
			!c.run(&r, which, false) {
			break
		}
		span += int(t.size)
		deep = max(deep, int(t.deep))
		e := rowEnd{r.q, r.fresh, span, r.cycles, deep}
		if t.kind == rowCall {
			e.cycles += c.shared() - c.open() // it is the last token of the span
		}
		if l.over(r.q, r.fresh) {
			e.cycles -= c.unread() // the refills end before the return
		}
		out = append(out, e)
	}
	return out
}

// rowReplay is a reader at a unit of a section, with the cycles so far.
type rowReplay struct {
	l                *rowColumn
	q, fresh, cycles int
}

// run steps a reader over a token written before, and over the span of a
// call. last is whether the token is the last of a span. It returns false
// where the token writes other units than those of the column.
func (c *rowParser) run(r *rowReplay, which int, last bool) bool {
	t := &c.tokens[which]
	if t.kind != rowCall {
		if !c.writes(r.l, t, r.q) {
			return false
		}
		cycles, next, then := c.step(r.q, r.fresh, &t.rowToken)
		r.cycles, r.q, r.fresh = r.cycles+cycles, next, then
		return true
	}
	if last {
		r.cycles += c.shared()
	} else {
		r.cycles += c.open()
	}
	for k, sum := int(t.off), 0; sum < int(t.n); k++ {
		sum += int(c.tokens[k].size)
		if !c.run(r, k, sum == int(t.n)) {
			return false
		}
	}
	return true
}

// write writes a section from unit q on, along the prices of its plan. A
// call is written where it costs less than the token beside it.
func (c *rowParser) write(l *rowColumn, p *rowPlan, q, fresh int) (int, int) {
	c.last = l.last
	var ends []rowEnd
	for q < l.end && !l.over(q, fresh) {
		low, t, deep := p.alone[fresh][q], p.choice[fresh][q], 0
		cycles, next, then := c.step(q, fresh, &t)
		if key, ok := c.key(l, q); ok && c.calls {
			for _, first := range slices.Backward(c.before(len(c.tokens), key)) {
				ends = c.replay(l, int(first), len(c.tokens), len(c.stream), q, fresh, ends)
				for _, e := range ends {
					v := 4*c.weight + c.open() + e.cycles + p.value[e.fresh][e.next]
					if v < low {
						low, deep = v, e.deep+1
						t = rowToken{kind: rowCall, n: int32(e.span), off: first}
						cycles, next, then = c.open()+e.cycles, e.next, e.fresh
					}
				}
			}
		}
		c.emit(l, t, q, next, deep)
		c.cycles += cycles
		c.price += cycles + c.weight*c.size(&t)
		q, fresh = next, then
	}
	return q, fresh
}

// findCalls is the calls at every unit of column j to the tokens written
// before the one that writes the unit.
func (c *rowParser) findCalls(l *rowColumn, j int) *rowCalls {
	units, end := l.whole(), len(c.tokens)
	if j+1 < len(c.firsts) {
		end = c.firsts[j+1]
	}
	found := newRowCalls(units)
	var ends []rowEnd
	for which := c.firsts[j]; which < end; which++ {
		t := &c.tokens[which]
		if t.kind == rowSection {
			l = l.loop
			continue
		}
		c.last = l.last
		for q := int(t.from); q < int(t.to); q++ {
			key, ok := c.key(l, q)
			if !ok {
				break
			}
			for fresh := range 2 {
				if fresh == 1 && q%c.refill != 0 {
					break
				}
				found.begin(q, fresh)
				for _, to := range c.before(which, key) {
					ends = c.replay(l, int(to), which, int(t.at), q, fresh, ends)
					for _, e := range ends {
						found.add(rowEdge{int32(2*e.next + e.fresh), int32(e.cycles)})
					}
				}
			}
		}
	}
	found.begin(units+1, 0)
	return found
}

// emit appends a token to the stream, and its place to the index.
func (c *rowParser) emit(l *rowColumn, t rowToken, q, next, deep int) {
	w := rowWritten{rowToken: t, at: int32(len(c.stream)), deep: int32(deep),
		from: int32(q), to: int32(next)}
	n := int(t.n)
	back := 0 // the offset byte, 0 for a skip
	if t.off > 0 {
		back = 256 - c.unit*int(t.off)
	}
	switch t.kind {
	case rowLiterals:
		if c.bytes {
			c.put(2*n + 95)
		} else {
			c.put(2*n-1, 0)
		}
		w.literals = c.literals(l, q, n)
	case rowRepeat:
		c.put(2*n - 1)
	case rowAdded:
		if c.bytes {
			c.put(2*(c.codes.repeats+n-1)-1, back, int(t.add))
		} else {
			c.put(2*n-1, back, int(t.add>>8), int(t.add))
		}
	case rowMatch, rowSkip:
		if n <= RowMatchMost {
			c.put(256-2*n, back)
		} else {
			c.put(0x80, back, (65536-2*n)>>8, 65536-2*n)
		}
	case rowLiteralMatch:
		c.put(2*(n-1), back)
		w.literals = c.literals(l, q, 1)
	case rowCall:
		w := len(c.stream) + 4 - int(c.tokens[t.off].at)
		c.put(0, n, w>>8, w)
	}
	w.size = int32(len(c.stream)) - w.at
	if key, ok := c.key(l, q); ok && c.calls {
		c.index[key] = append(c.index[key], int32(len(c.tokens)))
	}
	c.tokens = append(c.tokens, w)
}

func (c *rowParser) put(values ...int) {
	for _, v := range values {
		c.stream = append(c.stream, byte(v))
	}
}

// literals writes the n units at q, with zeros behind the column, and
// returns them.
func (c *rowParser) literals(l *rowColumn, q, n int) []uint32 {
	out := make([]uint32, n)
	copy(out, l.units[min(q, l.rows):])
	for _, v := range out {
		if !c.bytes {
			c.put(int(v >> 8))
		}
		c.put(int(v))
	}
	return out
}

// planned plans a column: a section without a loop, or the section behind
// the loop point and then the one before it. It returns the least price.
func (c *rowParser) planned(l *rowColumn, calls *rowCalls) int {
	if l.loop == nil {
		c.plan(l, &c.plans[0], calls, [2]int{})
		return c.plans[0].value[1][0]
	}
	// the value of a section's last unit is that of the section behind
	at := func(q, value, fresh int) [2]int {
		if q%c.refill != 0 {
			fresh = never
		}
		return [2]int{value, fresh}
	}
	again := rowGoto*c.weight + c.back()
	front, back := &c.plans[0], &c.plans[1]
	c.plan(l.loop, back, calls, at(l.loop.end, again, again))
	c.plan(l, front, calls, at(l.end, back.value[0][l.end], back.value[1][l.end]))
	return front.value[1][0]
}

// written writes a planned column. Where it has a loop, the go to behind the
// loop moves the stream back to the first token of it.
func (c *rowParser) written(l *rowColumn, plans *[2]rowPlan) {
	c.firsts = append(c.firsts, len(c.tokens))
	// the state before the first refill is a skip at its end
	c.cycles += c.readsFirst()
	c.price += c.readsFirst()
	q, fresh := c.write(l, &plans[0], 0, 1)
	if l.loop == nil {
		return
	}
	c.tokens = append(c.tokens, rowWritten{rowToken: rowToken{kind: rowSection}})
	first := len(c.stream)
	c.write(l.loop, &plans[1], q, fresh)
	c.goTo(len(c.stream) + rowGoto - first)
	c.cycles += c.back()
	c.price += rowGoto*c.weight + c.back()
}

// goTo writes a go to of so many bytes back, or the end token at 0.
func (c *rowParser) goTo(back int) {
	c.put(0, 0, back>>24, back>>16, back>>8, back)
	c.tokens = append(c.tokens, rowWritten{rowToken: rowToken{kind: rowSection}})
}

// frames is the most frames open at once.
func (c *rowParser) frames() int {
	most := 0
	for i := range c.tokens {
		if t := &c.tokens[i]; t.kind == rowCall {
			most = max(most, c.framesIn(t, 1))
		}
	}
	return most
}

// framesIn is the most frames open at once in the span of a call read with
// open of them, its frame among them.
func (c *rowParser) framesIn(t *rowWritten, open int) int {
	most := open
	for k, sum := int(t.off), 0; sum < int(t.n); k++ {
		inner := &c.tokens[k]
		sum += int(inner.size)
		if inner.kind == rowCall {
			// the last token of a span goes on in its frame
			most = max(most, c.framesIn(inner, open+when(sum < int(t.n), 1)))
		}
	}
	return most
}
