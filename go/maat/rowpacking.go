package maat

import (
	"cmp"
	"encoding/binary"
	"fmt"
	"hash/crc32"
	"slices"
)

// RowPacking is the packing of a table in rounds of jobs, for a caller that
// runs them in several programs. The jobs of a round are independent: Run
// returns the output of one, and Next ends the round with the outputs of all.
// The first round prices the columns at each ring length, and is left out
// where the options have a ring. Each round behind it is a pass, with a job a
// column. The result is that of PackRows.
//
// MarshalBinary writes the state between two rounds, and UnmarshalBinary
// reads it in another program.
type RowPacking struct {
	columns [][]byte
	o       RowOptions
	order   []int      // the columns, from the most changes to the fewest
	pass    int        // the passes written
	before  *rowParser // the last of them
	kept    rowPacked  // the cheapest of them
}

// NewRowPacking is the packing of a table before its first round.
func NewRowPacking(columns [][]byte, o RowOptions) (*RowPacking, error) {
	if err := checkRowOptions(columns, o); err != nil {
		return nil, err
	}
	if o.Plain {
		o.Passes = 1
	}
	r := &RowPacking{columns: columns, o: o, kept: rowPacked{price: never}}
	changes := make([]int, len(columns))
	for j := range columns {
		r.order = append(r.order, j)
		units := r.units(j)
		for i := 1; i < len(units); i++ {
			changes[j] += when(units[i] != units[i-1], 1)
		}
	}
	slices.SortStableFunc(r.order, func(a, b int) int { return cmp.Compare(changes[b], changes[a]) })
	return r, nil
}

// units is the units of column j, and loop the unit where the loop begins, or
// -1.
func (r *RowPacking) units(j int) []uint32 { return Split(r.columns[j], r.o.Unit) }
func (r *RowPacking) loop() int {
	if r.o.Loop < 0 {
		return -1
	}
	return r.o.Loop / r.o.Unit
}

// rings is the number of ring lengths that are tried, ring a length of them,
// and leastRing the one of the least price, the shortest of equal ones.
func (r *RowPacking) rings() int     { return (RowRingMost-rowRingLeast)/r.o.Refill + 1 }
func (r *RowPacking) ring(i int) int { return rowRingLeast + i*r.o.Refill }
func (r *RowPacking) leastRing(prices []int) int {
	best := 0
	for i := range prices {
		if prices[i] < prices[best] {
			best = i
		}
	}
	return r.ring(best)
}

// rowRingJobs is the jobs of a column in the round of the ring lengths, each
// with every rowRingJobs-th of them.
const rowRingJobs = 2

// Jobs is the number of jobs of the next round, or 0 behind the last one.
func (r *RowPacking) Jobs() int {
	switch {
	case r.o.Ring == 0:
		return rowRingJobs * len(r.columns)
	case r.pass < r.o.Passes:
		return len(r.columns)
	}
	return 0
}

// Left is the number of jobs of the next round and of the rounds behind it.
func (r *RowPacking) Left() int {
	left := (r.o.Passes - r.pass) * len(r.columns)
	if r.o.Ring == 0 {
		left += r.Jobs()
	}
	return left
}

// column is the column of a job. The first jobs of a round have the most work:
// without calls that is where a column changes the most, and with calls where
// it changes the least, because more tokens write its units.
func (r *RowPacking) column(job int) int {
	switch {
	case r.o.Ring == 0:
		return r.order[job/rowRingJobs]
	case r.pass > 0:
		return r.order[len(r.order)-1-job]
	}
	return r.order[job]
}

// Run returns the output of a job of the next round, from 0 to Jobs() - 1.
// The first jobs have the most work.
func (r *RowPacking) Run(job int) []byte {
	out := &rowState{}
	j := r.column(job)
	units, loop := r.units(j), r.loop()
	if r.o.Ring == 0 {
		for i := job % rowRingJobs; i < r.rings(); i += rowRingJobs {
			c := newRowParser(r.o, r.ring(i))
			price := c.planned(c.column(units, loop))
			number(out, &price)
		}
		return out.b
	}
	c := newRowParser(r.o, r.o.Ring)
	l := c.column(units, loop)
	out.plans(l, r.plan(c, l, j), c.refill)
	return out.b
}

// plan is the plans of column j, with the calls to the tokens of the pass
// before.
func (r *RowPacking) plan(c *rowParser, l *rowColumn, j int) *[2]rowPlan {
	if before := r.before; before != nil {
		c.tokens, c.firsts, c.index = before.tokens, before.firsts, before.index
		_, c.upTo = c.tokensOf(j)
	}
	c.planned(l)
	return &c.plans
}

// Next ends a round. outputs has the output of each job, in the order of the
// jobs.
func (r *RowPacking) Next(outputs [][]byte) error {
	if len(outputs) != r.Jobs() || len(outputs) == 0 {
		return fmt.Errorf("%d outputs of a round of %d jobs", len(outputs), r.Jobs())
	}
	var failed error
	read := func(job int, fields func(in *rowState)) {
		in := &rowState{b: outputs[job], reads: true}
		fields(in)
		if !in.ends() && failed == nil {
			failed = fmt.Errorf("the output of job %d is not one of this round", job)
		}
	}
	if r.o.Ring == 0 {
		prices := make([]int, r.rings())
		for job := range outputs {
			read(job, func(in *rowState) {
				for i := job % rowRingJobs; i < len(prices); i += rowRingJobs {
					price := 0
					number(in, &price)
					prices[i] += price
				}
			})
		}
		if failed == nil {
			r.o.Ring = r.leastRing(prices)
		}
		return failed
	}
	jobs := make([]int, len(outputs))
	for job := range jobs {
		jobs[r.column(job)] = job
	}
	plans := &[2]rowPlan{}
	r.write(func(c *rowParser, j int) {
		l := newRowColumn(r.units(j), r.loop(), c.refill, c.ring)
		read(jobs[j], func(in *rowState) { in.plans(l, plans, c.refill) })
		if failed == nil {
			c.written(l, plans)
		}
	})
	return failed
}

// write writes a pass: the columns behind one another, so that a call reaches
// the tokens of the columns before it. column writes one of them. The pass is
// kept where it is the cheapest so far. The end token follows the streams of a
// table without a loop.
func (r *RowPacking) write(column func(c *rowParser, j int)) {
	c := newRowParser(r.o, r.o.Ring)
	starts := make([]int, len(r.columns))
	for j := range starts {
		starts[j] = len(c.stream)
		column(c, j)
	}
	r.before = c
	r.pass++
	if c.price >= r.kept.price {
		return
	}
	if r.o.Loop < 0 {
		c.goTo(0)
	}
	r.kept = rowPacked{stream: c.stream, starts: starts, depth: c.frames(), cycles: c.cycles,
		price: c.price}
	for i := range c.tokens {
		r.kept.tokens += when(c.tokens[i].kind != rowSection, 1)
		r.kept.calls += when(c.tokens[i].kind == rowCall, 1)
	}
}

// Result reads the file back and returns it, behind the last round.
func (r *RowPacking) Result() (RowResult, error) {
	if r.Jobs() > 0 {
		return RowResult{}, fmt.Errorf("a packing with %d jobs left", r.Left())
	}
	o, p := r.o, r.kept
	f := RowFile{Unit: o.Unit, Size: PaddedLength(len(r.columns[0]), o.Unit), Loop: o.Loop,
		Ring: o.Ring, Refill: o.Refill, Depth: p.depth, Starts: p.starts}
	file := writeRows(f, p.stream)
	if err := checkRows(file, r.columns); err != nil {
		return RowResult{}, err
	}
	return RowResult{File: file, Unit: o.Unit, Ring: o.Ring, Refill: o.Refill, Size: f.Size,
		Stream: len(p.stream), Tokens: p.tokens, Calls: p.calls, Depth: p.depth, Cycles: p.cycles}, nil
}

// MarshalBinary returns the state between two rounds, for a program of the
// same version.
func (r *RowPacking) MarshalBinary() ([]byte, error) {
	s := &rowState{}
	s.packing(r)
	return binary.BigEndian.AppendUint32(s.b, crc32.ChecksumIEEE(s.b)), nil
}

// UnmarshalBinary reads a state of MarshalBinary.
func (r *RowPacking) UnmarshalBinary(b []byte) error {
	n := len(b) - 4
	if n < 0 || crc32.ChecksumIEEE(b[:n]) != binary.BigEndian.Uint32(b[n:]) {
		return fmt.Errorf("not the state of a packing")
	}
	s := &rowState{b: b[:n], reads: true}
	*r = RowPacking{}
	s.packing(r)
	if !s.ends() {
		return fmt.Errorf("the state of a packing of another version")
	}
	return nil
}

// rowState is the fields of a packing as bytes. One walk over the fields
// writes them, or reads them back.
type rowState struct {
	b     []byte
	reads bool
	short bool // a read past the last byte
}

// ends is whether the fields read are all of the bytes.
func (s *rowState) ends() bool { return !s.short && len(s.b) == 0 }

// number writes or reads a number, seven bits a byte.
func number[N ~int | ~int32 | ~uint32 | ~uint8](s *rowState, n *N) {
	if !s.reads {
		s.b = binary.AppendVarint(s.b, int64(*n))
		return
	}
	v, size := binary.Varint(s.b)
	if size <= 0 {
		s.short, s.b, size = true, nil, 0
	}
	*n, s.b = N(v), s.b[size:]
}

// list writes or reads a list, each entry by one.
func list[E any](s *rowState, entries *[]E, one func(e *E)) {
	n := len(*entries)
	number(s, &n)
	if s.reads {
		if n > len(s.b) { // an entry has a byte at the least
			s.short, n = true, 0
		}
		*entries = make([]E, n)
	}
	for i := range *entries {
		one(&(*entries)[i])
	}
}

// bytes writes or reads bytes.
func (s *rowState) bytes(b *[]byte) {
	n := len(*b)
	number(s, &n)
	switch {
	case !s.reads:
		s.b = append(s.b, *b...)
	case n > len(s.b):
		s.short = true
	default:
		*b, s.b = s.b[:n:n], s.b[n:]
	}
}

// packing is the state of a packing: the options and the columns, the pass
// kept, and the tokens of the last pass.
func (s *rowState) packing(r *RowPacking) {
	o, k := &r.o, &r.kept
	plain := when(o.Plain, 1)
	for _, n := range []*int{&o.Unit, &o.Ring, &o.Refill, &o.Loop, &o.Weight, &o.Depth, &o.Tries,
		&o.Passes, &plain, &r.pass, &k.tokens, &k.calls, &k.depth, &k.cycles, &k.price} {
		number(s, n)
	}
	o.Plain = plain == 1
	list(s, &r.columns, s.bytes)
	list(s, &r.order, func(j *int) { number(s, j) })
	s.bytes(&k.stream)
	list(s, &k.starts, func(at *int) { number(s, at) })
	if r.pass == 0 || r.Jobs() == 0 {
		return
	}
	if s.reads {
		r.before = newRowParser(r.o, o.Ring)
	}
	c := r.before
	list(s, &c.firsts, func(at *int) { number(s, at) })
	list(s, &c.tokens, func(t *rowWritten) {
		number(s, &t.kind)
		for _, n := range []*int32{&t.n, &t.off, &t.add, &t.at, &t.size, &t.deep, &t.from, &t.to} {
			number(s, n)
		}
		list(s, &t.literals, func(v *uint32) { number(s, v) })
	})
	for j := range c.firsts {
		if s.reads && !s.short {
			c.indexColumn(newRowColumn(r.units(j), r.loop(), c.refill, c.ring), j)
		}
	}
}

// plans is the plans of a column.
func (s *rowState) plans(l *rowColumn, plans *[2]rowPlan, refill int) {
	for i := 0; l != nil; i, l = i+1, l.loop {
		s.plan(l, &plans[i], refill)
	}
}

// plan is the plan of a section, from its end: each price as the difference
// from the one behind it, and the token, most often the one behind it and a
// unit longer.
func (s *rowState) plan(l *rowColumn, p *rowPlan, refill int) {
	p.fit(l)
	value, behind := 0, rowToken{}
	for q := l.end; q >= l.first; q-- {
		behind.n++
		for fresh := range 2 {
			if fresh == 1 && q%refill != 0 {
				break
			}
			v, alone, t := &p.value[fresh][q], &p.alone[fresh][q], &p.choice[fresh][q]
			by, more := *v-value, 2*(*alone-*v)+when(*t != behind, 1)
			number(s, &by)
			number(s, &more)
			value += by
			*v, *alone = value, value+more>>1
			if more&1 == 0 {
				*t = behind
				continue
			}
			number(s, &t.kind)
			number(s, &t.n)
			number(s, &t.off)
			number(s, &t.add)
			behind = *t
		}
	}
}
