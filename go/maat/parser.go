package maat

import "fmt"

// inf is a price above that of every parse.
const inf = 1 << 60

// The kinds of choice the program records, in the low three bits.
const (
	chooseLiterals     = 1
	chooseRepeat       = 2
	chooseNear         = 3
	chooseFar          = 4
	chooseLiteralMatch = 5
	chooseCall         = 6
)

// edge is a call one pass of a parse finds at a unit, for the plan of the
// next pass: the unit after the call, and its price.
type edge struct{ end, price int }

// matches is the longest match at every unit of a section, as Matches
// computes it in the Java tree: one pass an offset, from the last unit to
// the first.
type matches struct {
	nearLength, nearOffset, farLength, farOffset, run []int
}

func newMatches(input []uint32, from, to, reach, nearMost, longest int) *matches {
	size := to - from
	m := &matches{make([]int, size), make([]int, size), make([]int, size),
		make([]int, size), make([]int, size)}
	near := min(reach, nearMost)
	most := min(reach, size-1)
	for offset := 1; offset <= most; offset++ {
		length := 0
		for i := size - 1; i >= offset; i-- {
			if input[from+i] == input[from+i-offset] {
				length = min(length+1, longest)
			} else {
				length = 0
			}
			if length == 0 {
				continue
			}
			if offset == 1 {
				m.run[i] = length
			}
			if offset <= near && length > m.nearLength[i] {
				m.nearLength[i] = length
				m.nearOffset[i] = offset
			}
			if length > m.farLength[i] {
				m.farLength[i] = length
				m.farOffset[i] = offset
			}
		}
	}
	return m
}

// parseOptions is how a stream is parsed. A period of 0 leaves the parse
// without a cap; depth is D, and tries the latest tokens a call is tried
// at.
type parseOptions struct {
	unit, reach, period, cap int
	calls, copies            bool
	depth, tries             int
	// near is the furthest offset of the one-byte form, longest the
	// longest match or copy, and longestRun the longest literal run, all in
	// units. Above a weight of 0 the cost of a token is weight times its
	// bytes and its cycles, for refills of refill units through a ring of
	// ring units (0 for none), from the rewind point from on a loop of loop
	// units (-1 and 0 without a rewind).
	near, longest, longestRun        int
	weight, refill, ring, from, loop int
	// jump writes version 4: the jump form, with the repeat and the
	// literal match, in the codes of the unit size. c is the cycles of the
	// tokens.
	jump  bool
	codes jumpCodes
	c     tokenCycles
}

// tokenCycles is the cycles of a token on 68k/MAAT_fast.S at a
// MAAT_ALIGNED of 256, beside its unit moves, and of a cut inside it, as
// proto/constants.py measures them at a unit size.
type tokenCycles struct {
	literals, near, far, copy, call       int
	cutLiterals, cutNear, cutFar, cutCopy int
	// A match in the one-byte form whose source is behind the ring's first
	// byte: the source ends before the ring's last byte, or goes on from
	// its first byte.
	wrapEnds, wrapOn int
	// Version 4: a repeat, whose units move repeatSave cycles faster than
	// those of a match, and a literal match.
	repeat, cutRepeat, repeatSave int
	literalMatch, cutLiteralMatch int
}

// cyclesAt is the cycles of the tokens at unit size unit. Below 256 a match
// whose source is behind the ring's first byte is 8 cycles more, and a
// repeat 10.
func cyclesAt(unit int) tokenCycles {
	switch unit {
	case 1:
		return tokenCycles{literals: 128, near: 88, far: 236, copy: 252, call: 236,
			cutLiterals: 0, cutNear: 0, cutFar: 2, cutCopy: 2, wrapEnds: 24, wrapOn: 98,
			repeat: 146, cutRepeat: 0, repeatSave: 4, literalMatch: 128, cutLiteralMatch: 42}
	case 4:
		return tokenCycles{literals: 102, near: 80, far: 216, copy: 232, call: 216,
			cutLiterals: 0, cutNear: 0, cutFar: 2, cutCopy: 2, wrapEnds: 28, wrapOn: 102,
			repeat: 166, cutRepeat: 0, repeatSave: 8, literalMatch: 122, cutLiteralMatch: 42}
	}
	return tokenCycles{literals: 102, near: 80, far: 216, copy: 232, call: 216,
		cutLiterals: 0, cutNear: 0, cutFar: 2, cutCopy: 2, wrapEnds: 20, wrapOn: 94,
		repeat: 162, cutRepeat: 0, repeatSave: 4, literalMatch: 122, cutLiteralMatch: 42}
}

// crossings is the expected count of refill ends inside a token of n units
// at unit at, times 1024: the ends at the multiples of the refill, and of
// the ring where the caller splits a refill there.
func (o parseOptions) crossings(at, n int) int {
	if o.refill == 0 || n < 2 {
		return 0
	}
	c := o.ends(at, n, o.refill)
	if o.ring > 0 && o.ring%o.refill != 0 {
		c += o.ends(at, n, o.ring)
	}
	return c
}

// ends is the expected count of the multiples of period inside a token,
// times 1024.
func (o parseOptions) ends(at, n, period int) int {
	return o.between(at, at+n-1, at, period)
}

// between is the expected count of the multiples of period in (lo, hi],
// times 1024, for a token at unit at. Where the stream reads the token once
// it is the count. A rewind replays a token at or behind the rewind point L
// units further on every pass, so over the passes a unit that is a
// multiple of g = gcd(L, period) is an end in g/period of them, and any
// other unit in none.
func (o parseOptions) between(lo, hi, at, period int) int {
	g, scale := period, 1024
	if o.from >= 0 && at >= o.from {
		g = gcd(o.loop, period)
		scale = 1024 * g / period
	}
	return scale * (hi/g - lo/g)
}

// wraps is the expected cycles of a match in the one-byte form of n units
// at unit at, offset units back, whose source is behind the ring's first
// byte. A ring's end between the source and unit at puts the source
// behind the ring's first byte, and one inside the source makes it go on
// from that byte.
func (o parseOptions) wraps(at, n, offset int) int {
	if o.weight == 0 || o.ring == 0 {
		return 0
	}
	source := at - offset
	split := min(at, source+n-1)
	return (o.c.wrapOn*o.between(source, split, at, o.ring) +
		o.c.wrapEnds*o.between(split, at, at, o.ring)) / 1024
}

func gcd(a, b int) int {
	for b != 0 {
		a, b = b, a%b
	}
	return a
}

// repeat is the cycles of a repeat of n units beside its unit moves, and
// of a cut inside it: at k = 1 and version 3 those of a literal run, and at
// version 4 each unit moves in repeatSave cycles fewer than a unit of a
// match.
func (o parseOptions) repeat(n int) (int, int) {
	if !o.jump {
		return o.c.literals, o.c.cutLiterals
	}
	return o.c.repeat - o.c.repeatSave*n, o.c.cutRepeat
}

// head is the bytes of a literal run of n units before its literals.
func (o parseOptions) head(n int) int {
	switch {
	case !o.jump:
		return runHead(o.unit)
	case o.codes.odd(n, false) > 0:
		return 1
	}
	return 2
}

// price is the cost of a token of n units at unit at: its bytes, or above
// a weight of 0, weight times its bytes, its cycles, and the cycles of
// a cut for each refill end inside it.
func (o parseOptions) price(bytes, cycles, cut, at, n int) int {
	if o.weight == 0 {
		return bytes
	}
	return o.weight*bytes + cycles + cut*o.crossings(at, n)/1024
}

// replayed is the cycles of a token a call replays at unit at.
func (o parseOptions) replayed(t streamToken, at int) int {
	cycles, cut := o.c.far, o.c.cutFar
	switch t.Kind {
	case literalsKind:
		cycles, cut = o.c.literals, o.c.cutLiterals
	case repeatKind:
		cycles, cut = o.repeat(t.Length)
	case literalMatchKind:
		cycles, cut = o.c.literalMatch+o.wraps(at+1, t.Length-1, t.Value), o.c.cutLiteralMatch
	case copyKind:
		cycles, cut = o.c.copy, o.c.cutCopy
	case matchKind:
		if t.Value <= o.near {
			cycles, cut = o.c.near+o.wraps(at, t.Length, t.Value), o.c.cutNear
		}
	}
	return cycles + cut*o.crossings(at, t.Length)/1024
}

func (o parseOptions) capped() bool { return o.cap > 0 }

// plan is the program over one section of the input.
type plan struct {
	from, size   int
	cost, choice [][]int
	m            *matches
	// the cost and choice at the level of 0 without the edges of the pass
	// before
	tokenCost, tokenChoice []int
}

func (p *plan) value(begun int) int { return p.cost[begun][0] }

// parser is the program and the pass forward of MaatParser. Where D is
// above 1, a span may contain a call whose calls go less than D deep: the
// replay reads such a call whole, the tokens of its span in the order a
// decoder reads them, and a call is as deep as the deepest call of its span
// and one more.
type parser struct {
	input     []uint32
	o         parseOptions
	stream    *tokenStream
	tokens    []streamToken
	placed    []int
	sizes     []int
	firsts    []int // the first token of a call, or -1
	depths    []int // how deep a call goes, or 0
	callIndex map[uint64][]int
	copyIndex map[uint64][]int
	copies    int
	calls     int
	deepest   int
	// edges is the calls of the pass before at each unit, found the calls
	// of this pass where record is set, and total the price of its tokens.
	edges, found map[int][]edge
	record       bool
	total        int
}

func newParser(input []uint32, o parseOptions) *parser {
	o.c = cyclesAt(o.unit)
	if o.jump {
		o.codes = jumpAt(o.unit)
	}
	stream := newStream(input, o.unit)
	stream.near = o.near
	stream.jump = o.jump
	stream.codes = o.codes
	return &parser{input: input, o: o, stream: stream,
		callIndex: map[uint64][]int{}, copyIndex: map[uint64][]int{}, deepest: 1}
}

func (r *parser) after(at, length, begun int) int {
	if !r.o.capped() {
		return 0
	}
	edge := (at/r.o.period + 1) * r.o.period
	if at+length < edge {
		return begun + 1
	}
	return 0
}

func (r *parser) plan(from, to int, terminal []int) *plan {
	unit := r.o.unit
	levels := 1
	if r.o.capped() {
		levels = r.o.cap + 1
	}
	m := newMatches(r.input, from, to, r.o.reach, r.o.near, r.o.longest)
	size := to - from
	p := &plan{from: from, size: size, m: m,
		cost: make([][]int, levels), choice: make([][]int, levels)}
	for t := range levels {
		p.cost[t] = make([]int, size+1)
		p.choice[t] = make([]int, size)
		p.cost[t][size] = terminal[t]
	}
	cost, choice := p.cost, p.choice
	p.tokenCost, p.tokenChoice = make([]int, size), make([]int, size)
	runMost := r.o.longestRun
	for q0 := size - 1; q0 >= 0; q0-- {
		at := from + q0
		edge := int(^uint32(0) >> 1)
		if r.o.capped() {
			edge = (at/r.o.period+1)*r.o.period - from
		}
		repeat, repeatBytes := 0, 1
		switch {
		case r.o.codes.repeats > 0:
			repeat = min(m.run[q0], r.o.longest, r.o.codes.repeats)
		case r.o.jump:
			repeat, repeatBytes = min(m.run[q0], r.o.longest), 2
		case unit == 1:
			repeat = min(m.run[q0], shortRunMost)
		}
		literalMatch, literalOffset := 0, 0
		if r.o.jump && q0+1 < size && m.nearOffset[q0+1] <= r.o.near {
			literalMatch = min(m.nearLength[q0+1], r.o.longest)
			literalOffset = m.nearOffset[q0+1]
		}
		near, nearOffset := m.nearLength[q0], m.nearOffset[q0]
		far := m.farLength[q0]
		farCost := costNear(matchKind, 1, m.farOffset[q0], unit, r.o.near)
		literals := min(runMost, size-q0)
		for t := range levels {
			if r.o.capped() && t == r.o.cap {
				cost[t][q0] = inf
				continue
			}
			next := 0
			if r.o.capped() {
				next = t + 1
			}
			level := func(q int) int {
				if q < edge {
					return next
				}
				return 0
			}
			best, pick := inf, 0
			for n := 1; n <= literals; n++ {
				q := q0 + n
				if v := r.o.price(r.o.head(n)+n*unit, r.o.c.literals, r.o.c.cutLiterals, at, n) + cost[level(q)][q]; v < best {
					best, pick = v, n<<3|chooseLiterals
				}
			}
			for n := 1; n <= repeat; n++ {
				q := q0 + n
				cycles, cut := r.o.repeat(n)
				if v := r.o.price(repeatBytes, cycles, cut, at, n) + cost[level(q)][q]; v < best {
					best, pick = v, n<<3|chooseRepeat
				}
			}
			for n := 1; n <= near; n++ {
				q := q0 + n
				if v := r.o.price(2, r.o.c.near, r.o.c.cutNear, at, n) + r.o.wraps(at, n, nearOffset) +
					cost[level(q)][q]; v < best {
					best, pick = v, n<<3|chooseNear
				}
			}
			for n := 1; n <= literalMatch; n++ {
				q := q0 + 1 + n
				if v := r.o.price(2+unit, r.o.c.literalMatch, r.o.c.cutLiteralMatch, at, n+1) +
					r.o.wraps(at+1, n, literalOffset) + cost[level(q)][q]; v < best {
					best, pick = v, n<<3|chooseLiteralMatch
				}
			}
			if far > near {
				for n := near + 1; n <= far; n++ {
					q := q0 + n
					if v := r.o.price(farCost, r.o.c.far, r.o.c.cutFar, at, n) + cost[level(q)][q]; v < best {
						best, pick = v, n<<3|chooseFar
					}
				}
			}
			if t == 0 {
				p.tokenCost[q0], p.tokenChoice[q0] = best, pick
				for _, e := range r.edges[at] {
					if e.end <= to {
						if v := e.price + cost[0][e.end-from]; v < best {
							best, pick = v, chooseCall
						}
					}
				}
			}
			cost[t][q0] = best
			choice[t][q0] = pick
		}
	}
	return p
}

// write writes the tokens of a planned section, from begun tokens begun in
// its first period, and returns the count where it ends. Where closed is
// set, a call ends before the section ends, so no call is open at its end
// (doc/SPEC.md 7).
func (r *parser) write(p *plan, begun int, closed bool) (int, error) {
	q0, t := 0, begun
	if p.cost[t][0] >= inf {
		return 0, fmt.Errorf("no parse of units %d to %d keeps a cap of %d tokens in %d units",
			p.from, p.from+p.size, r.o.cap, r.o.period)
	}
	for q0 < p.size {
		at := p.from + q0
		best := p.cost[t][q0]
		pick := p.choice[t][q0]
		if pick&7 == chooseCall {
			// a call of the pass before; the calls below find it where the
			// stream of this pass has it
			best, pick = p.tokenCost[q0], p.tokenChoice[q0]
		}
		var token streamToken
		switch pick & 7 {
		case chooseLiterals:
			token = streamToken{Kind: literalsKind, Length: pick >> 3, Value: at}
		case chooseRepeat:
			token = streamToken{Kind: repeatKind, Length: pick >> 3, Value: 1}
		case chooseNear:
			token = streamToken{Kind: matchKind, Length: pick >> 3, Value: p.m.nearOffset[q0]}
		case chooseLiteralMatch:
			token = streamToken{Kind: literalMatchKind, Length: pick>>3 + 1, Value: p.m.nearOffset[q0+1],
				Span: at}
		default:
			token = streamToken{Kind: matchKind, Length: pick >> 3, Value: p.m.farOffset[q0]}
		}
		tokenEnd, first, deep := -1, -1, 0
		if r.o.copies {
			key, ok := r.key(at)
			if ok {
				for _, source := range r.copyIndex[key] {
					length := r.copyLength(source, at, p)
					for n := length; n >= 1; n-- {
						if v := r.o.price(4, r.o.c.copy, r.o.c.cutCopy, at, n) + p.cost[r.after(at, n, t)][q0+n]; v < best {
							best = v
							token = streamToken{Kind: copyKind, Length: n, Value: source}
						}
					}
				}
			}
		}
		if r.o.calls && (!r.o.capped() || t+1 < r.o.cap) {
			key, ok := r.key(at)
			if ok {
				for _, from := range r.callIndex[key] {
					reach := r.replay(from, at, t, p)
					for k := 0; k < len(reach); k += 5 {
						if closed && reach[k] == p.from+p.size {
							continue
						}
						call := 4
						if r.o.weight > 0 {
							call = 4*r.o.weight + r.o.c.call + reach[k+4]
						}
						if v := call + p.cost[reach[k+2]][reach[k]-p.from]; v < best {
							best = v
							token = streamToken{Kind: callKind, Length: reach[k] - at,
								Value: r.placed[from], Span: reach[k+1]}
							tokenEnd = reach[k+2]
							first = from
							deep = reach[k+3] + 1
						}
					}
				}
			}
		}
		if r.record {
			r.findCalls(p, at, token.Length, closed)
		}
		r.emit(token, at, first, deep)
		if token.Kind == callKind {
			t = tokenEnd
		} else {
			t = r.after(at, token.Length, t)
		}
		r.total += best - p.cost[t][q0+token.Length]
		q0 += token.Length
		if p.cost[t][q0] >= inf {
			return 0, fmt.Errorf("the pass left the program's paths at unit %d", at)
		}
	}
	return t, nil
}

// findCalls keeps each call at the n units from unit at on as an edge for
// the next pass.
func (r *parser) findCalls(p *plan, at, n int, closed bool) {
	for a := at; a < at+n; a++ {
		key, ok := r.key(a)
		if !ok {
			continue
		}
		for _, from := range r.callIndex[key] {
			reach := r.replay(from, a, 0, p)
			for k := 0; k < len(reach); k += 5 {
				if closed && reach[k] == p.from+p.size {
					continue
				}
				price := 4
				if r.o.weight > 0 {
					price = 4*r.o.weight + r.o.c.call + reach[k+4]
				}
				r.found[a] = append(r.found[a], edge{reach[k], price})
			}
		}
	}
}

func (r *parser) tail(t streamToken) {
	r.stream.Write(t)
	r.tokens = append(r.tokens, t)
	r.firsts = append(r.firsts, -1)
	r.depths = append(r.depths, 0)
}

// replay returns the places a call to the tokens from first on may end, as
// five figures: the unit, the span in bytes, the count of tokens begun, how
// deep the calls of the span go, and the cycles of the tokens it replays. A replay stops at a call D deep, at
// the end of the section, at a token that does not write the input there,
// or at the cap; a call of the span is replayed whole or not at all.
func (r *parser) replay(first, at, begun int, p *plan) []int {
	var out []int
	if r.stream.Size()+4-r.placed[first] > backMost {
		return nil
	}
	here, span, deep, count, cycles := at, 0, 0, begun+1, 0 // the call
	var sequence []int
	for which := first; which < len(r.tokens); which++ {
		token := r.tokens[which]
		if span+r.sizes[which] > spanMost {
			break
		}
		sequence = append(sequence[:0], which)
		if token.Kind == callKind {
			if r.depths[which] >= r.o.depth {
				break
			}
			sequence = r.leaves(r.firsts[which], token.Span, sequence)
		}
		h, c, y, fits := here, count, cycles, true
		for _, k := range sequence {
			leaf := r.tokens[k]
			if r.o.capped() && c >= r.o.cap {
				fits = false
				break
			}
			if leaf.Kind == callKind {
				c++
				y += r.o.c.call
				continue
			}
			if !r.writes(leaf, h, p) {
				fits = false
				break
			}
			y += r.o.replayed(leaf, h)
			c = r.after(h, leaf.Length, c)
			h += leaf.Length
		}
		if !fits {
			break
		}
		here, count, cycles = h, c, y
		span += r.sizes[which]
		deep = max(deep, r.depths[which])
		out = append(out, here, span, count, deep, cycles)
	}
	return out
}

// leaves appends to out the tokens a span of span bytes from token first
// on replays, in the order a decoder reads them: a call, then the tokens
// of its span.
func (r *parser) leaves(first, span int, out []int) []int {
	for k, got := first, 0; got < span; k++ {
		out = append(out, k)
		if r.tokens[k].Kind == callKind {
			out = r.leaves(r.firsts[k], r.tokens[k].Span, out)
		}
		got += r.sizes[k]
	}
	return out
}

// writes reports whether a token other than a call, replayed at unit here,
// writes the input there.
func (r *parser) writes(token streamToken, here int, p *plan) bool {
	length := token.Length
	if here+length > p.from+p.size {
		return false
	}
	switch token.Kind {
	case literalsKind:
		return r.sameUnits(here, token.Value, length)
	case copyKind:
		return r.sameBytes(here, token.Value, length)
	case repeatKind:
		return here-1 >= p.from && r.sameUnits(here, here-1, length)
	case literalMatchKind:
		return r.input[here] == r.input[token.Span] && here+1-token.Value >= p.from &&
			r.sameUnits(here+1, here+1-token.Value, length-1)
	case matchKind:
		return here-token.Value >= p.from && r.sameUnits(here, here-token.Value, length)
	}
	return false
}

func (r *parser) sameUnits(here, there, length int) bool {
	for i := range length {
		if r.input[here+i] != r.input[there+i] {
			return false
		}
	}
	return true
}

func (r *parser) sameBytes(here, source, length int) bool {
	unit := r.o.unit
	for i := range length {
		var v uint32
		for b := range unit {
			v = v<<8 | uint32(r.stream.At(source+i*unit+b))
		}
		if v != r.input[here+i] {
			return false
		}
	}
	return true
}

func (r *parser) copyLength(source, at int, p *plan) int {
	unit := r.o.unit
	if r.stream.Size()+4-source > backMost {
		return 0
	}
	most := min(r.o.longest, p.from+p.size-at, (r.stream.Size()-source)/unit)
	length := 0
	for length < most && r.sameBytes(at+length, source+length*unit, 1) {
		length++
	}
	return length
}

func (r *parser) emit(token streamToken, at, first, deep int) {
	unit := r.o.unit
	start := r.stream.Write(token)
	size := r.stream.Size() - start
	switch token.Kind {
	case copyKind:
		r.copies++
	case callKind:
		r.calls++
		r.deepest = max(r.deepest, deep)
	}
	if token.Kind == literalsKind && r.o.copies {
		step := 2
		if unit == 1 {
			step = 1
		}
		for s := start + r.o.head(token.Length); s+4 <= r.stream.Size(); s += step {
			var key uint64
			for b := range 4 {
				key = key<<8 | uint64(r.stream.At(s+b))
			}
			remember(r.copyIndex, key, s, 32)
		}
	}
	if token.Kind != callKind || r.o.depth > 1 {
		if key, ok := r.key(at); ok {
			remember(r.callIndex, key, len(r.tokens), r.o.tries)
		}
	}
	if token.Kind != callKind {
		first, deep = -1, 0
	}
	r.tokens = append(r.tokens, token)
	r.firsts = append(r.firsts, first)
	r.depths = append(r.depths, deep)
	r.placed = append(r.placed, start)
	r.sizes = append(r.sizes, size)
}

// key is the first four bytes of the input from unit at on.
func (r *parser) key(at int) (uint64, bool) {
	unit := r.o.unit
	count := 4 / unit
	if at+count > len(r.input) {
		return 0, false
	}
	var key uint64
	for i := range count {
		key = key<<(8*uint(unit)) | uint64(r.input[at+i])
	}
	return key, true
}

// remember puts value first in the list of key, keeping the most recent
// most.
func remember(index map[uint64][]int, key uint64, value, most int) {
	list := append([]int{value}, index[key]...)
	if len(list) > most {
		list = list[:most]
	}
	index[key] = list
}
