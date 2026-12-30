package maat

import (
	"bytes"
	"fmt"
	"runtime"
	"slices"
	"sync"
)

// The most RowOptions.Extra, and the most cycles of a row in RowOptions.Busy.
const (
	RowExtraMost = 1000
	RowBusyMost  = 1000000
)

// The weight, the depth, the tries and the passes of DefaultRowOptions.
const (
	RowWeight = 160 // cycles a byte
	RowDepth  = 6
	RowTries  = 64
	RowPasses = 4
)

// RowOptions is how the columns of a table are packed to a file of version 5
// (doc/SPEC.md 9), for 68k/MAAT_rows.S.
//
// Unit is k, 1 or 2, and Refill the bytes of a refill, 16 or 32: a reader
// refills one column a row, so 16 fits a table of up to 16 columns of bytes
// and 32 one of up to 32. Ring is N in bytes, a multiple of the refill from
// two of them to 256. A Ring of 0 is the ring length of the least price: each
// is tried without calls. Loop is the byte of a column where the loop begins,
// or -1.
//
// The parse finds the least price: Weight cycles a byte, plus the cycles of
// the reader. Depth is the most calls open at once, Tries the tokens a call
// is tried at, and Passes the passes of the parse, each planned with the
// calls the pass before found. Plain leaves the calls out. NoAdded leaves the
// added match out, for the reader's build of MAAT_ADDED = 0, which is shorter.
// Shorter is the bytes of that difference, for a caller that has the reader
// and one table: a file with the added match is then packed again without it,
// at the same ring, and the file is the one of the least bytes with its reader
// and its state. At 0 the file can have the added match.
//
// Pairs is for a table whose reader has a state for it alone: a ring of up to
// RowPairMost bytes is one of two in a page, which is the reader's build of
// MAAT_STRIDE = 128, and for a Ring of 0 the bytes of the state are in the
// price of each length. The build of 256 of the same refill reads the file
// too.
//
// Extra and Busy are for a short longest row, for a caller that keeps the time
// of the longest one free in every frame. Extra is the most bytes that this
// may add to the streams, in thousandths of them. Busy is the cycles of the
// caller in each row, beside the call of MAAT_rows_next, or nil. With it the
// packer selects the order of the columns in the file, which RowResult.Order
// has. At 0 and nil the streams are those of the least price. A row is Width
// bytes of each column, 1, 2 or 4.
type RowOptions struct {
	Unit, Ring, Refill, Loop     int
	Weight, Depth, Tries, Passes int
	Plain, Pairs, NoAdded        bool
	Busy                         []int
	Extra, Width, Shorter        int
}

// stride is the bytes from one ring to the next in the reader of a file, at a
// ring of so many bytes.
func (o *RowOptions) stride(ring int) int {
	if o.Pairs && ring <= RowPairMost {
		return RowPairMost
	}
	return RowRingMost
}

// DefaultRowOptions is k = 1, a refill of 16 bytes and the ring length of the
// least price, without a loop.
func DefaultRowOptions() RowOptions {
	return RowOptions{Unit: 1, Refill: 16, Loop: -1, Weight: RowWeight, Depth: RowDepth,
		Tries: RowTries, Passes: RowPasses, Width: 1}
}

// RowResult is a packed file and its figures: the ring, the refill and the
// bytes of a column, the bytes of the streams, the tokens and the calls of
// them, D, and the cycles of the turns of the columns, from the first refill
// to the last one a table without a loop has. Stride is the MAAT_STRIDE of the
// reader these are the cycles of.
//
// Longest is the cycles of the longest row: a call of MAAT_rows_next, and
// RowOptions.Busy. A loop is played for it until its refills begin at the same
// units again, and at least three times more. Order is the column of the table
// at each place in the file.
type RowResult struct {
	File                         []byte
	Unit, Ring, Refill, Size     int
	Stream, Tokens, Calls, Depth int
	Cycles, Stride               int
	Longest                      int
	Order                        []int
}

// PackRows packs the columns of a table, all of one length, reads the file
// back, and returns it. A column is padded with zeros to a whole number of
// units. The jobs of a RowPacking run on all processors.
func PackRows(columns [][]byte, o RowOptions) (RowResult, error) {
	r, err := NewRowPacking(columns, o)
	if err != nil {
		return RowResult{}, err
	}
	if r.o.Ring == 0 {
		r.o.Ring = r.bestRing()
	}
	for columns := r.matched(); r.pass < r.o.Passes; {
		if last := r.passes(columns); last != nil {
			r.shorten(columns, last)
		}
		r.again()
	}
	return r.Result()
}

// passes writes every pass up to o.Passes. It returns the plans of the last
// one where the options are for a short longest row.
func (r *RowPacking) passes(columns []*rowColumn) (last []*[2]rowPlan) {
	for r.pass < r.o.Passes {
		plans, done := r.plans(columns)
		if r.shortens() {
			last = make([]*[2]rowPlan, len(columns))
		}
		r.write(columns, func(c *rowParser, l *rowColumn, j int) error {
			plan := <-plans[j]
			c.written(l, plan)
			if last != nil {
				last[j] = plan
			}
			done()
			return nil
		})
	}
	return last
}

// checkRowOptions returns an error where the columns are not a table, or an
// option is out of its range.
func checkRowOptions(columns [][]byte, o RowOptions) error {
	if len(columns) < 1 || len(columns) > RowColumnsMost {
		return fmt.Errorf("%d columns are not 1..%d", len(columns), RowColumnsMost)
	}
	size := len(columns[0])
	for j, column := range columns {
		if len(column) != size {
			return fmt.Errorf("column %d has %d bytes, and column 0 has %d", j, len(column), size)
		}
	}
	switch {
	case size == 0:
		return fmt.Errorf("an empty input")
	case !RowUnit(o.Unit):
		return fmt.Errorf("unit size %d is not 1 or 2", o.Unit)
	case !RowRefill(o.Refill):
		return fmt.Errorf("a refill of %d bytes is not 16 or 32", o.Refill)
	case o.Ring != 0 && (o.Ring < 2*o.Refill || o.Ring > RowRingMost || o.Ring%o.Refill != 0):
		return fmt.Errorf("a ring of %d bytes is not a multiple of %d, from %d to %d", o.Ring,
			o.Refill, 2*o.Refill, RowRingMost)
	case o.Loop < -1 || o.Loop >= PaddedLength(size, o.Unit) || (o.Loop >= 0 && o.Loop%o.Unit != 0):
		return fmt.Errorf("the loop point %d is not a unit of a column of %d bytes", o.Loop, size)
	case o.Width != 1 && o.Width != 2 && o.Width != 4:
		return fmt.Errorf("a row of %d bytes a column is not 1, 2 or 4", o.Width)
	case size%o.Width != 0:
		return fmt.Errorf("a column of %d bytes is not rows of %d bytes", size, o.Width)
	case o.Loop >= 0 && o.Loop%o.Width != 0:
		return fmt.Errorf("the loop point %d is not a row of %d bytes", o.Loop, o.Width)
	case o.Extra < 0 || o.Extra > RowExtraMost:
		return fmt.Errorf("%d thousandths more bytes are not 0..%d", o.Extra, RowExtraMost)
	case o.Shorter < 0:
		return fmt.Errorf("a reader that is %d bytes shorter", o.Shorter)
	case o.Busy != nil && len(o.Busy)*o.Width != size:
		return fmt.Errorf("the cycles of %d rows are not those of a column of %d bytes",
			len(o.Busy), size)
	case o.Busy != nil && (slices.Min(o.Busy) < 0 || slices.Max(o.Busy) > RowBusyMost):
		return fmt.Errorf("a row of %d to %d cycles is not in 0..%d", slices.Min(o.Busy),
			slices.Max(o.Busy), RowBusyMost)
	case o.Weight < 0 || o.Depth < 1 || o.Depth > RowDepthMost || o.Tries < 1 || o.Passes < 1:
		return fmt.Errorf("a weight of %d, a depth of %d, %d tries and %d passes", o.Weight,
			o.Depth, o.Tries, o.Passes)
	}
	return nil
}

// rowRingLeast is the shortest ring bestRing tries, in bytes.
const rowRingLeast = 64

// onAll runs a job for each number below n, on all processors.
func onAll(n int, job func(i int)) {
	var wait sync.WaitGroup
	turns := make(chan struct{}, runtime.GOMAXPROCS(0))
	for i := range n {
		wait.Add(1)
		turns <- struct{}{}
		go func() {
			job(i)
			<-turns
			wait.Done()
		}()
	}
	wait.Wait()
}

// bestRing is the ring length of the least price without calls.
func (r *RowPacking) bestRing() int {
	prices := make([]int, r.rings())
	onAll(len(prices), func(i int) {
		c := newRowParser(r.o, r.ring(i))
		for j := range r.columns {
			prices[i] += c.columnAt(j).planned(c.column(r.units(j), r.loop()))
		}
	})
	return r.leastRing(prices)
}

// rowPacked is the streams of a table: the start of each column in them, and
// its turn.
type rowPacked struct {
	stream               []byte
	starts, turns        []int
	tokens, calls, depth int
	cycles, price        int
	longest, added       int
}

// packed is the streams of the columns written.
func (t *rowTry) packed() rowPacked {
	c := t.c
	p := rowPacked{stream: c.stream, turns: t.turns, depth: c.frames(), cycles: t.cycles,
		price: c.price, longest: t.longest}
	for _, first := range c.firsts {
		p.starts = append(p.starts, int(c.tokens[first].at))
	}
	for i := range c.tokens {
		p.tokens += when(c.tokens[i].kind != rowSection, 1)
		p.calls += when(c.tokens[i].kind == rowCall, 1)
		p.added += when(c.tokens[i].kind == rowAdded, 1)
	}
	return p
}

// plans plans the columns of a pass on all processors, and sends the plan of a
// column on its channel. The next column begins where done reports a plan as
// written, so that a processor has one plan in memory.
func (r *RowPacking) plans(columns []*rowColumn) (plans []chan *[2]rowPlan, done func()) {
	plans = make([]chan *[2]rowPlan, len(columns))
	for j := range plans {
		plans[j] = make(chan *[2]rowPlan, 1)
	}
	turns := make(chan struct{}, runtime.GOMAXPROCS(0))
	go func() {
		for j, l := range columns {
			turns <- struct{}{}
			go func() { plans[j] <- r.plan(newRowParser(r.o, r.o.Ring).columnAt(j), l, j) }()
		}
	}()
	return plans, func() { <-turns }
}

// checkRows reads a file back: three passes of a loop against the columns,
// and of a table without one the bytes a reader writes a refill ahead of the
// last row.
func checkRows(file []byte, columns [][]byte) error {
	f, err := ReadRows(file)
	if err != nil {
		return err
	}
	for j, column := range columns {
		want := append(append([]byte(nil), column...), make([]byte, f.Size-len(column))...)
		read := (f.Size+f.Refill-1)/f.Refill*f.Refill + f.Refill
		if f.Loop >= 0 {
			want = append(want, want[f.Loop:]...)
			want = append(want, want[f.Size:]...)
			read = len(want)
		}
		got, err := f.Column(j).Next(read)
		if err != nil {
			return fmt.Errorf("column %d: %w", j, err)
		}
		if !bytes.Equal(got[:len(want)], want) {
			return fmt.Errorf("column %d does not read back as the input", j)
		}
	}
	return nil
}
