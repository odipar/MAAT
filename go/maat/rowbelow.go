package maat

import "slices"

// This file writes the columns of a table with a limit for the cycles of each
// refill. A refill is first written along the plan. Where it is above its
// limit it is written once more, along the cheapest tokens that are below it.

const (
	rowGrain   = 8   // the cycles in which two ways of a unit differ
	rowGrains  = 768 // the grains that are apart, 6144 cycles
	rowReserve = 300 // the cycles left in a refill where a call ends
)

// rowWay is a way from a unit to the end of its refill: the cycles it uses in
// the refill, its price up to the end of the column, its first token, where
// that token ends, and the calls open at once in it.
type rowWay struct {
	within, price    int
	token            rowToken
	next, then, deep int
}

// rowWays is the ways from the units of a refill of a section, along its plan.
type rowWays struct {
	l     *rowColumn
	p     *rowPlan
	turn  int        // the refill
	at    [][]rowWay // by unit of the refill, from the fewest cycles to the least price
	grain []rowWay   // the cheapest ways from the unit in hand, by their cycles
}

// turnAt is the refill that reads a token at unit q. fresh is 1 where the
// refill begins at q, and 0 where the token is read behind another one.
func (c *rowCost) turnAt(q, fresh int) int { return (q - 1 + fresh) / c.refill }

// cyclesTo is the cycles of a token up to the end of refill i: those in a table
// whose refills end there. A literal match without a budget is read again by
// the next refill, and its cycles before are the first 256.
func (c *rowCost) cyclesTo(i, q, fresh int, t *rowToken) int {
	if t.kind == rowLiteralMatch && fresh == 0 && q == (i+1)*c.refill {
		return 256
	}
	last := c.last
	c.last = min(last, (i+1)*c.refill)
	cycles, _, _ := c.step(q, fresh, t)
	c.last = last
	return cycles
}

// over is whether the refills end before a token is read at unit q.
func (c *rowCost) over(q, fresh int) bool {
	return q > c.last || q == c.last && fresh == 1
}

// rowUsed is the cycles of each refill, from refill first on.
type rowUsed struct {
	first  int
	cycles []int
}

func (s *rowUsed) add(i, cycles int) {
	for len(s.cycles) <= i-s.first {
		s.cycles = append(s.cycles, 0)
	}
	s.cycles[i-s.first] += cycles
}

// charge counts cycles in the refill a reader is in.
func (c *rowCost) charge(r *rowReplay, cycles int) {
	if r.used != nil {
		r.used.add(c.turnAt(r.q, r.fresh), cycles)
	}
}

// spread counts the cycles of a token in each of its refills, up to the one
// that reads the next token.
func (c *rowCost) spread(r *rowReplay, t *rowToken, cycles, next, then int) {
	before := 0
	for i := c.turnAt(r.q, r.fresh); i < c.turnAt(next, then); i++ {
		v := c.cyclesTo(i, r.q, r.fresh, t)
		r.used.add(i, v-before)
		before = v
	}
	r.used.add(c.turnAt(next, then), cycles-before)
}

// limit is the most cycles of refill i.
func (c *rowParser) limit(i int) int {
	if i < len(c.limits) {
		return c.limits[i]
	}
	return never
}

// within is the cycles of a call in the refill that reads it, where the call ends
// behind token t, read at unit q. room is the cycles below the limit in the
// refill where it ends, for the tokens behind the call. It is below 0 where a
// refill before that one is above its limit.
func (c *rowParser) within(r *rowReplay, t *rowWritten, q, fresh int) (within, room int) {
	used := r.used.cycles
	within, last := used[0], len(used)-1
	back := c.unread()
	if t.kind == rowCall {
		// the last call of a span is without a frame, and without a return
		back = 0
		if c.turnAt(q, fresh) == r.used.first {
			within += c.shared() - c.open() + c.unread()
		}
	}
	if last == 0 {
		return within + back, never
	}
	for i := 1; i < last; i++ {
		if used[i] > c.limit(r.used.first+i) {
			return 0, -1
		}
	}
	return within, max(0, c.limit(r.used.first+last)-used[last]-back)
}

// put keeps a way from the unit in hand where it is the cheapest of its grain.
func (w *rowWays) put(v rowWay) {
	at := &w.grain[min(v.within/rowGrain, rowGrains-1)]
	if v.price < at.price || v.price == at.price && v.within < at.within {
		*at = v
	}
}

// place puts a token in front of the ways from the unit where it ends.
func (c *rowParser) place(v rowWay) {
	w := c.ways
	switch {
	case w.l.over(v.next, v.then):
		w.put(v)
	case c.turnAt(v.next, v.then) != w.turn:
		v.price += w.p.value[v.then][v.next]
		w.put(v)
	default:
		within, price := v.within, v.price
		for _, behind := range w.at[v.next-w.turn*c.refill] {
			v.within, v.price = within+behind.within, price+behind.price
			w.put(v)
		}
	}
}

// spanBelow is span for the ways from a unit.
func (c *rowParser) spanBelow(q, fresh int, t rowToken, from, to int) {
	more := c.more(&t)
	bytes := 0
	if t.kind == rowLiterals {
		bytes = c.weight * c.unit
	}
	for n := from; n <= to; n++ {
		t.n = int32(n)
		cycles, next, then := c.step(q, fresh, &t)
		v := rowWay{within: cycles, price: c.weight*c.size(&t) + cycles, token: t, next: next, then: then}
		inside := c.turnAt(next, then) == c.ways.turn
		if !inside {
			v.within = c.cyclesTo(c.ways.turn, q, fresh, &t)
		}
		c.place(v)
		for range min(c.path(q+n, int(t.off)), to-n) {
			n++
			v.token.n++
			v.next++
			v.price += more + bytes
			v.within += when(inside, more)
			c.place(v)
		}
	}
}

// waysOf is the ways of refill i from unit from on. ending is the cycles
// behind the last unit of the section, in the same refill.
func (c *rowParser) waysOf(l *rowColumn, p *rowPlan, i, from, fresh, ending int) *rowWays {
	w := &rowWays{l: l, p: p, turn: i, at: make([][]rowWay, c.refill+1), grain: make([]rowWay, rowGrains)}
	c.ways = w
	for k := range w.grain {
		w.grain[k].price = never
	}
	first, near := i*c.refill, l
	if l.matches == nil {
		// the last token of the refill may be a literal match, a unit further
		near = c.matchesOf(l, from, min(first+c.refill+2, l.end))
	}
	for q := min(first+c.refill, l.end); q >= from; q-- {
		begins := 0
		if q == from {
			begins = fresh
		}
		if q == l.end || l.over(q, begins) {
			v := rowWay{next: q, then: begins}
			if !l.over(q, begins) {
				v.within, v.price = ending, p.value[begins][q]
			}
			w.at[q-first] = []rowWay{v}
			continue
		}
		c.tokensAt(near, p, q, begins)
		if key, ok := c.key(l, q); ok && c.calls {
			for _, called := range slices.Backward(c.before(len(c.tokens), key)) {
				// the stream is longer where the call is written
				at := len(c.stream) + 4*c.refill
				c.ends = c.replay(l, int(called), len(c.tokens), at, q, begins, c.ends)
				for _, e := range c.ends {
					c.place(rowWay{within: e.within, price: 4*c.weight + c.open() + e.cycles,
						token: rowToken{kind: rowCall, n: int32(e.span), off: called},
						next:  e.next, then: e.fresh, deep: e.deep + 1})
				}
			}
		}
		// a way that is longer than a cheaper one is left out
		low := never
		for k := range w.grain {
			if v := &w.grain[k]; v.price < low {
				low = v.price
				w.at[q-first] = append(w.at[q-first], *v)
			}
			w.grain[k].price = never
		}
	}
	c.ways = nil
	return w
}

// matchesOf is a column with the matches of the units from from up to to.
func (c *rowParser) matchesOf(l *rowColumn, from, to int) *rowColumn {
	n := &c.near
	matches, adds, skips, runs, fills := n.matches, n.adds, n.skips, n.runs, n.fills
	if *n = *l; len(matches) <= l.end {
		n.fit()
	} else {
		n.matches, n.adds, n.skips, n.runs, n.fills = matches, adds, skips, runs, fills
		clear(n.matches[from:to])
		clear(n.adds[from:to])
		clear(n.skips[from:to])
		clear(n.runs[from:to])
		clear(n.fills[from:to])
	}
	c.findMatches(n, from, to)
	c.findAdds(n, from, to)
	return n
}

// below is the cheapest way from unit q that is at most room cycles, or the
// shortest one.
func (w *rowWays) below(at, room int) *rowWay {
	ways := w.at[at]
	best := &ways[0]
	for k := range ways {
		if ways[k].within <= room {
			best = &ways[k]
		}
	}
	return best
}

// rowMark is a reader at a unit, and the stream before it.
type rowMark struct {
	q, fresh, tokens, stream, cycles, price, used int
}

func (c *rowParser) mark(r *rowReplay) rowMark {
	c.charge(r, 0)
	return rowMark{r.q, r.fresh, len(c.tokens), len(c.stream), c.cycles, c.price,
		r.used.cycles[c.turnAt(r.q, r.fresh)]}
}

// undo removes the tokens behind a mark, all of one section.
func (c *rowParser) undo(l *rowColumn, r *rowReplay, m rowMark) {
	for _, t := range slices.Backward(c.tokens[m.tokens:]) {
		if key, ok := c.key(l, int(t.from)); ok && c.calls {
			c.index[key] = c.index[key][:len(c.index[key])-1]
		}
	}
	c.tokens, c.stream, c.cycles, c.price = c.tokens[:m.tokens], c.stream[:m.stream], m.cycles, m.price
	i := c.turnAt(m.q, m.fresh)
	r.q, r.fresh, r.used.cycles = m.q, m.fresh, r.used.cycles[:i+1]
	r.used.cycles[i] = m.used
}

// writeBelow is write from the unit of a reader on, with the limits.
func (c *rowParser) writeBelow(l *rowColumn, p *rowPlan, r *rowReplay, ending int) {
	c.last = l.last
	at := c.mark(r)
	var ways *rowWays // of a refill that is written once more
	for r.q < l.end && !l.over(r.q, r.fresh) {
		i := c.turnAt(r.q, r.fresh)
		var v rowWay
		if ways != nil {
			v = *ways.below(r.q-i*c.refill, c.limit(i)-r.used.cycles[i])
		} else {
			v = c.cheapest(l, p, r.q, r.fresh)
		}
		c.emit(l, v.token, r.q, v.next, v.deep)
		cycles := -r.cycles
		c.run(r, len(c.tokens)-1, false)
		over := l.over(r.q, r.fresh)
		cycles += r.cycles - when(over && v.token.kind == rowCall, c.unread())
		c.cycles += cycles
		c.price += cycles + c.weight*c.size(&v.token)
		same := c.turnAt(r.q, r.fresh) == i
		if same && r.q < l.end && !over {
			continue
		}
		// the refill is written, or the section
		if used := r.used.cycles[i] + when(same && !over, ending); used > c.limit(i) && ways == nil {
			c.undo(l, r, at)
			ways = c.waysOf(l, p, i, r.q, r.fresh, ending)
			continue
		}
		at, ways = c.mark(r), nil
	}
}

// writtenBelow is written with the limits.
func (c *rowParser) writtenBelow(l *rowColumn, plans *[2]rowPlan) {
	c.firsts = append(c.firsts, len(c.tokens))
	r := &rowReplay{fresh: 1, used: &rowUsed{}}
	c.charge(r, c.readsFirst())
	c.cycles += c.readsFirst()
	c.price += c.readsFirst()
	c.writeBelow(l, &plans[0], r, 0)
	if l.loop == nil {
		return
	}
	c.section(func() { c.writeBelow(l.loop, &plans[1], r, c.back()) })
}
