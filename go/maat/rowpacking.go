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
// The first round prices the columns at the ring lengths from 64 to 256
// bytes, and is left out where the options have a ring. Each round behind it
// is a pass, with a job a column. The result is that of PackRows.
//
// MarshalBinary writes the state between two rounds, and UnmarshalBinary
// reads it in another program of the same version. Next and UnmarshalBinary
// change a packing. The other methods can run at the same time.
type RowPacking struct {
	columns [][]byte
	table   uint32 // their checksum
	o       RowOptions
	order   []int      // the columns, from the most changes to the fewest
	pass    int        // the passes written
	before  *rowParser // the last of them
	kept    rowPacked  // the cheapest of them
	first   rowPacked  // the cheapest with the added match, where others follow
}

// NewRowPacking is the packing of a table before its first round. It reads
// the columns until the last round, so a caller must not change them.
func NewRowPacking(columns [][]byte, o RowOptions) (*RowPacking, error) {
	if err := checkRowOptions(columns, o); err != nil {
		return nil, err
	}
	if o.Plain {
		o.Passes = 1
	}
	r := &RowPacking{columns: columns, table: tableSum(columns), o: o,
		kept: rowPacked{price: never}}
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
func (r *RowPacking) units(j int) []uint32 { return split(r.columns[j], r.o.Unit) }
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
	best, least := 0, never
	for i, price := range prices {
		if r.o.Pairs {
			price = r.withState(price, r.ring(i))
		}
		if price < least {
			best, least = i, price
		}
	}
	return r.ring(best)
}

// withState is the price of a table with its state, from the one without
// calls. Calls lower the price of the file and not that of the state, so a
// byte of the state counts twice, and once where the packer does not write
// calls. The state is that of four calls open at once: the passes behind
// define D, 2 to 4 for most tables.
func (r *RowPacking) withState(price, ring int) int {
	depth, weight := 0, r.o.Weight
	if !r.o.Plain {
		depth, weight = min(r.o.Depth, 4), 2*weight
	}
	return price + weight*RowStateBytes(len(r.columns), depth, r.o.Refill, ring, r.o.stride(ring))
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

// Left is the most jobs of the next round and of the rounds behind it. The
// rounds without the added match are left out where the file does not have it.
func (r *RowPacking) Left() int {
	left := (r.o.Passes - r.pass) * len(r.columns)
	if r.o.Shorter > 0 && !r.o.NoAdded && r.pass < r.o.Passes {
		left += r.passesAgain() * len(r.columns)
	}
	if r.o.Ring == 0 {
		left += r.Jobs()
	}
	return left
}

// column is the column of a job. The jobs of a round are in the order of their
// work, roughly and the most first: without calls that is where a column
// changes the most, and with calls where it changes the least, because more
// tokens write its units.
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
// The jobs are in the order of their work, roughly and the most first.
func (r *RowPacking) Run(job int) ([]byte, error) {
	if job < 0 || job >= r.Jobs() {
		return nil, fmt.Errorf("job %d of a round of %d jobs", job, r.Jobs())
	}
	output := r.run(job)
	return binary.BigEndian.AppendUint32(output, r.sum(job, output)), nil
}

func (r *RowPacking) run(job int) []byte {
	out := &rowState{}
	j := r.column(job)
	units, loop := r.units(j), r.loop()
	if r.o.Ring == 0 {
		for i := job % rowRingJobs; i < r.rings(); i += rowRingJobs {
			c := newRowParser(r.o, r.ring(i)).columnAt(j)
			price := c.planned(c.column(units, loop))
			number(out, &price)
		}
		return out.b
	}
	c := newRowParser(r.o, r.o.Ring).columnAt(j)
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

// sum is the checksum of the output of a job: over the table and its options,
// the passes written, the job and the output.
func (r *RowPacking) sum(job int, output []byte) uint32 {
	o := &rowState{}
	o.options(&r.o)
	for _, n := range []int{int(r.table), r.pass, job} {
		number(o, &n)
	}
	return crc32.Update(crc32.ChecksumIEEE(o.b), crc32.IEEETable, output)
}

// tableSum is the checksum of the columns of a table.
func tableSum(columns [][]byte) uint32 {
	sum := uint32(0)
	for _, column := range columns {
		sum = crc32.Update(sum, crc32.IEEETable, column)
	}
	return sum
}

// Next ends a round. outputs has the output of each job, in the order of the
// jobs. An output that is damaged, or that is one of another job, round or
// table, is an error. After an error the packing is still before the end of
// the round.
func (r *RowPacking) Next(outputs [][]byte) error {
	if len(outputs) != r.Jobs() || len(outputs) == 0 {
		return fmt.Errorf("%d outputs of a round of %d jobs", len(outputs), r.Jobs())
	}
	wrong := func(job int) error {
		return fmt.Errorf("the output of job %d is damaged, or not one of this round", job)
	}
	fields := make([]*rowState, len(outputs))
	for job, output := range outputs {
		n := len(output) - 4
		if n < 0 || r.sum(job, output[:n]) != binary.BigEndian.Uint32(output[n:]) {
			return wrong(job)
		}
		fields[job] = &rowState{b: output[:n], reads: true}
	}
	if r.o.Ring == 0 {
		prices := make([]int, r.rings())
		for job, in := range fields {
			for i := job % rowRingJobs; i < len(prices); i += rowRingJobs {
				price := 0
				number(in, &price)
				prices[i] += price
			}
			if !in.ends() {
				return wrong(job)
			}
		}
		r.o.Ring = r.leastRing(prices)
		return nil
	}
	jobs := make([]int, len(outputs))
	for job := range jobs {
		jobs[r.column(job)] = job
	}
	columns := make([]*rowColumn, len(outputs))
	for j := range columns {
		columns[j] = newRowColumn(r.units(j), r.loop(), r.o.Refill/r.o.Unit, r.o.Ring/r.o.Unit)
	}
	plans, last, shortens := &[2]rowPlan{}, make([]*[2]rowPlan, len(outputs)), r.shortens()
	if err := r.write(columns, func(c *rowParser, l *rowColumn, j int) error {
		if shortens {
			plans = &[2]rowPlan{}
			last[j] = plans
		}
		in := fields[jobs[j]]
		in.plans(l, plans, c.refill)
		if !in.ends() {
			return wrong(jobs[j])
		}
		c.written(l, plans)
		return nil
	}); err != nil {
		return err
	}
	if shortens {
		r.shorten(columns, last)
	}
	r.again()
	return nil
}

// again begins the passes without the added match, where the options are for
// the shorter reader and the passes written end with that token in the file.
func (r *RowPacking) again() {
	if r.pass == r.o.Passes && r.o.Shorter > 0 && !r.o.NoAdded && r.kept.added > 0 {
		r.first, r.kept = r.kept, rowPacked{price: never}
		r.o.NoAdded = true
		r.o.Passes += r.passesAgain()
		if r.o.Plain {
			r.before = nil
		}
	}
}

// passesAgain is the passes without the added match behind those with it. The
// first of them is planned with the calls of the last pass before, so two of
// them end at files as short as those of all the passes.
func (r *RowPacking) passesAgain() int { return when(r.o.Plain, 1) + when(!r.o.Plain, 2) }

// size is the bytes of the streams and of the state of a reader.
func (r *RowPacking) size(p *rowPacked) int {
	return len(p.stream) + RowStateBytes(len(r.columns), p.depth, r.o.Refill, r.o.Ring,
		r.o.stride(r.o.Ring))
}

// matched is the columns with the matches of their units.
func (r *RowPacking) matched() []*rowColumn {
	columns := make([]*rowColumn, len(r.columns))
	onAll(len(columns), func(j int) {
		columns[j] = newRowParser(r.o, r.o.Ring).column(r.units(j), r.loop())
	})
	return columns
}

// shortens is whether the pass in hand is the last one, and the options are
// for a short longest row.
func (r *RowPacking) shortens() bool {
	return (r.o.Busy != nil || r.o.Extra > 0) && r.pass == r.o.Passes-1
}

// write writes a pass: the columns behind one another, so that a call reaches
// the tokens of the columns before it. column writes one of them. The pass is
// kept where it is the cheapest so far. The end token follows the streams of a
// table without a loop. An error of column leaves the packing as it was.
func (r *RowPacking) write(columns []*rowColumn,
	column func(c *rowParser, l *rowColumn, j int) error) error {
	c := newRowParser(r.o, r.o.Ring)
	for j, l := range columns {
		if err := column(c.columnAt(j), l, j); err != nil {
			return err
		}
	}
	if r.o.Loop < 0 {
		c.goTo(0)
	}
	r.before = c
	r.pass++
	if c.price < r.kept.price {
		r.kept = r.turnsOf(columns).rows(c, nil).packed()
	}
	return nil
}

// Result reads the file back and returns it, behind the last round.
func (r *RowPacking) Result() (RowResult, error) {
	if len(r.columns) == 0 {
		return RowResult{}, fmt.Errorf("a packing without a table")
	}
	if r.Jobs() > 0 {
		return RowResult{}, fmt.Errorf("a packing with %d jobs left", r.Left())
	}
	o, p, n := r.o, r.kept, len(r.columns)
	if len(r.first.stream) > 0 && r.size(&r.first)+o.Shorter < r.size(&p) {
		p = r.first
	}
	f := RowFile{Unit: o.Unit, Size: paddedLength(len(r.columns[0]), o.Unit), Loop: o.Loop,
		Ring: o.Ring, Refill: o.Refill, Depth: p.depth, Starts: make([]int, n)}
	order, columns := make([]int, n), make([][]byte, n)
	for j, turn := range p.turns {
		order[turn], columns[turn], f.Starts[turn] = j, r.columns[j], p.starts[j]
	}
	file := writeRows(f, p.stream)
	if err := checkRows(file, columns); err != nil {
		return RowResult{}, err
	}
	return RowResult{File: file, Unit: o.Unit, Ring: o.Ring, Refill: o.Refill, Size: f.Size,
		Stream: len(p.stream), Tokens: p.tokens, Calls: p.calls, Depth: p.depth, Cycles: p.cycles,
		Stride: o.stride(o.Ring), Order: order, Longest: p.longest}, nil
}

// rowStateVersion is the version of the state, the first number in it. It
// goes up with each change of the fields below.
const rowStateVersion = 4

// MarshalBinary returns the state between two rounds, for a program of the
// same version.
func (r *RowPacking) MarshalBinary() ([]byte, error) {
	s, version, packing := &rowState{}, rowStateVersion, *r
	number(s, &version)
	s.packing(&packing)
	return binary.BigEndian.AppendUint32(s.b, crc32.ChecksumIEEE(s.b)), nil
}

// UnmarshalBinary reads a state of MarshalBinary. The packing keeps a copy of
// b. After an error it is as it was.
func (r *RowPacking) UnmarshalBinary(b []byte) error {
	n := len(b) - 4
	if n < 0 || crc32.ChecksumIEEE(b[:n]) != binary.BigEndian.Uint32(b[n:]) {
		return fmt.Errorf("not the state of a packing")
	}
	s, version, packing := &rowState{b: slices.Clone(b[:n]), reads: true}, 0, RowPacking{}
	if number(s, &version); version != rowStateVersion {
		return fmt.Errorf("the state of a packing of another version")
	}
	s.packing(&packing)
	if !s.ends() {
		return fmt.Errorf("the state of a packing of another version")
	}
	packing.table = tableSum(packing.columns)
	*r = packing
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
		if n < 0 || n > len(s.b) { // an entry has a byte at the least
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
	case n < 0 || n > len(s.b):
		s.short = true
	default:
		*b, s.b = s.b[:n:n], s.b[n:]
	}
}

// options is the options of a packing.
func (s *rowState) options(o *RowOptions) {
	plain, pairs, lacks := when(o.Plain, 1), when(o.Pairs, 1), when(o.NoAdded, 1)
	rows := len(o.Busy) + when(o.Busy == nil, -1)
	for _, n := range []*int{&o.Unit, &o.Ring, &o.Refill, &o.Loop, &o.Weight, &o.Depth, &o.Tries,
		&o.Passes, &plain, &pairs, &lacks, &o.Extra, &o.Width, &o.Shorter, &rows} {
		number(s, n)
	}
	if s.reads {
		o.Plain, o.Pairs, o.NoAdded = plain == 1, pairs == 1, lacks == 1
	}
	if rows >= 0 {
		list(s, &o.Busy, func(cycles *int) { number(s, cycles) })
	}
}

// packing is the state of a packing: the options and the columns, the passes
// kept, and the tokens of the last pass.
func (s *rowState) packing(r *RowPacking) {
	s.options(&r.o)
	number(s, &r.pass)
	list(s, &r.columns, s.bytes)
	list(s, &r.order, func(j *int) { number(s, j) })
	for _, k := range []*rowPacked{&r.kept, &r.first} {
		for _, n := range []*int{&k.tokens, &k.calls, &k.added, &k.depth, &k.cycles, &k.price,
			&k.longest} {
			number(s, n)
		}
		s.bytes(&k.stream)
		list(s, &k.starts, func(at *int) { number(s, at) })
		list(s, &k.turns, func(turn *int) { number(s, turn) })
	}
	if r.pass == 0 || r.Jobs() == 0 || r.o.Plain { // without calls, a pass does not read them
		return
	}
	if s.reads {
		r.before = newRowParser(r.o, r.o.Ring)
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
