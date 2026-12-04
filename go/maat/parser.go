package maat

import "fmt"

// inf is a value no parse reaches.
const inf = int(^uint32(0)>>1) / 4

// The kinds of choice the program records, in the low three bits.
const (
	chooseLiterals = 1
	chooseRepeat   = 2
	chooseNear     = 3
	chooseFar      = 4
)

// matches is the longest match at every unit of a section, as Matches
// computes it in the Java tree: one pass an offset, from the last unit to
// the first.
type matches struct {
	nearLength, nearOffset, farLength, farOffset, run []int
}

func newMatches(input []uint32, from, to, reach int) *matches {
	size := to - from
	m := &matches{make([]int, size), make([]int, size), make([]int, size),
		make([]int, size), make([]int, size)}
	near := min(reach, NearMost)
	most := min(reach, size-1)
	for offset := 1; offset <= most; offset++ {
		length := 0
		for i := size - 1; i >= offset; i-- {
			if input[from+i] == input[from+i-offset] {
				length = min(length+1, MatchMost)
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
// without a cap.
type parseOptions struct {
	unit, reach, period, cap int
	calls, copies            bool
}

func (o parseOptions) capped() bool { return o.cap > 0 }

// plan is the program over one section of the input.
type plan struct {
	from, size   int
	cost, choice [][]int
	m            *matches
}

func (p *plan) value(begun int) int { return p.cost[begun][0] }

// parser is the program and the pass forward of MaatParser.
type parser struct {
	input     []uint32
	o         parseOptions
	stream    *Stream
	tokens    []Token
	placed    []int
	sizes     []int
	callIndex map[uint64][]int
	copyIndex map[uint64][]int
	copies    int
	calls     int
}

func newParser(input []uint32, o parseOptions) *parser {
	return &parser{input: input, o: o, stream: NewStream(input, o.unit),
		callIndex: map[uint64][]int{}, copyIndex: map[uint64][]int{}}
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
	m := newMatches(r.input, from, to, r.o.reach)
	size := to - from
	p := &plan{from: from, size: size, m: m,
		cost: make([][]int, levels), choice: make([][]int, levels)}
	for t := range levels {
		p.cost[t] = make([]int, size+1)
		p.choice[t] = make([]int, size)
		p.cost[t][size] = terminal[t]
	}
	cost, choice := p.cost, p.choice
	head := RunHead(unit)
	runMost := RunMostAt(unit)
	for q0 := size - 1; q0 >= 0; q0-- {
		at := from + q0
		edge := int(^uint32(0) >> 1)
		if r.o.capped() {
			edge = (at/r.o.period+1)*r.o.period - from
		}
		repeat := 0
		if unit == 1 {
			repeat = min(m.run[q0], RunMost)
		}
		near := m.nearLength[q0]
		far := m.farLength[q0]
		farCost := Cost(Match, 1, m.farOffset[q0], unit)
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
				if v := head + n*unit + cost[level(q)][q]; v < best {
					best, pick = v, n<<3|chooseLiterals
				}
			}
			for n := 1; n <= repeat; n++ {
				q := q0 + n
				if v := 1 + cost[level(q)][q]; v < best {
					best, pick = v, n<<3|chooseRepeat
				}
			}
			for n := 1; n <= near; n++ {
				q := q0 + n
				if v := 2 + cost[level(q)][q]; v < best {
					best, pick = v, n<<3|chooseNear
				}
			}
			if far > near {
				for n := near + 1; n <= far; n++ {
					q := q0 + n
					if v := farCost + cost[level(q)][q]; v < best {
						best, pick = v, n<<3|chooseFar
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
// its first period, and returns the count where it ends.
func (r *parser) write(p *plan, begun int) (int, error) {
	q0, t := 0, begun
	if p.cost[t][0] >= inf {
		return 0, fmt.Errorf("no parse of units %d to %d keeps a cap of %d tokens in %d units",
			p.from, p.from+p.size, r.o.cap, r.o.period)
	}
	for q0 < p.size {
		at := p.from + q0
		best := p.cost[t][q0]
		pick := p.choice[t][q0]
		var token Token
		switch pick & 7 {
		case chooseLiterals:
			token = Token{Kind: Literals, Length: pick >> 3, Value: at}
		case chooseRepeat:
			token = Token{Kind: Repeat, Length: pick >> 3, Value: 1}
		case chooseNear:
			token = Token{Kind: Match, Length: pick >> 3, Value: p.m.nearOffset[q0]}
		default:
			token = Token{Kind: Match, Length: pick >> 3, Value: p.m.farOffset[q0]}
		}
		tokenEnd := -1
		if r.o.copies {
			key, ok := r.key(at)
			if ok {
				for _, source := range r.copyIndex[key] {
					length := r.copyLength(source, at, p)
					for n := length; n >= 1; n-- {
						if v := 4 + p.cost[r.after(at, n, t)][q0+n]; v < best {
							best = v
							token = Token{Kind: Copy, Length: n, Value: source}
						}
					}
				}
			}
		}
		if r.o.calls && (!r.o.capped() || t+1 < r.o.cap) {
			key, ok := r.key(at)
			if ok {
				for _, first := range r.callIndex[key] {
					reach := r.replay(first, at, t, p)
					for k := 0; k < len(reach); k += 3 {
						if v := 4 + p.cost[reach[k+2]][reach[k]-p.from]; v < best {
							best = v
							token = Token{Kind: Call, Length: reach[k] - at,
								Value: r.placed[first], Span: reach[k+1]}
							tokenEnd = reach[k+2]
						}
					}
				}
			}
		}
		r.emit(token, at)
		if token.Kind == Call {
			t = tokenEnd
		} else {
			t = r.after(at, token.Length, t)
		}
		q0 += token.Length
		if p.cost[t][q0] >= inf {
			return 0, fmt.Errorf("the pass left the program's paths at unit %d", at)
		}
	}
	return t, nil
}

func (r *parser) tail(t Token) {
	r.stream.Write(t)
	r.tokens = append(r.tokens, t)
}

func (r *parser) replay(first, at, begun int, p *plan) []int {
	var out []int
	if r.stream.Size()+4-r.placed[first] > BackMost {
		return nil
	}
	here, span, count := at, 0, begun+1
	for which := first; which < len(r.tokens); which++ {
		token := r.tokens[which]
		length := token.Length
		if token.Kind == Call || here+length > p.from+p.size || span+r.sizes[which] > SpanMost {
			break
		}
		if r.o.capped() && count >= r.o.cap {
			break
		}
		same := false
		switch token.Kind {
		case Literals:
			same = r.sameUnits(here, token.Value, length)
		case Copy:
			same = r.sameBytes(here, token.Value, length)
		case Repeat:
			same = here-1 >= p.from && r.sameUnits(here, here-1, length)
		case Match:
			same = here-token.Value >= p.from && r.sameUnits(here, here-token.Value, length)
		}
		if !same {
			break
		}
		count = r.after(here, length, count)
		here += length
		span += r.sizes[which]
		out = append(out, here, span, count)
	}
	return out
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
	if r.stream.Size()+4-source > BackMost {
		return 0
	}
	most := min(MatchMost, p.from+p.size-at, (r.stream.Size()-source)/unit)
	length := 0
	for length < most && r.sameBytes(at+length, source+length*unit, 1) {
		length++
	}
	return length
}

func (r *parser) emit(token Token, at int) {
	unit := r.o.unit
	start := r.stream.Write(token)
	size := r.stream.Size() - start
	switch token.Kind {
	case Copy:
		r.copies++
	case Call:
		r.calls++
	}
	if token.Kind == Literals && r.o.copies {
		step := 2
		if unit == 1 {
			step = 1
		}
		for s := start + RunHead(unit); s+4 <= r.stream.Size(); s += step {
			var key uint64
			for b := range 4 {
				key = key<<8 | uint64(r.stream.At(s+b))
			}
			remember(r.copyIndex, key, s, 32)
		}
	}
	if token.Kind != Call {
		if key, ok := r.key(at); ok {
			remember(r.callIndex, key, len(r.tokens), 16)
		}
	}
	r.tokens = append(r.tokens, token)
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
