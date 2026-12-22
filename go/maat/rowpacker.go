package maat

import (
	"bytes"
	"fmt"
	"sync"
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
// the reader. Depth is the most calls inside calls, Tries the tokens a call
// is tried at, and Passes the passes of the parse, each planned with the
// calls the pass before found. Plain leaves the calls out.
type RowOptions struct {
	Unit, Ring, Refill, Loop     int
	Weight, Depth, Tries, Passes int
	Plain                        bool
}

// DefaultRowOptions is k = 1, a refill of 16 bytes and the ring length of the
// least price, without a loop.
func DefaultRowOptions() RowOptions {
	return RowOptions{Unit: 1, Refill: 16, Loop: -1, Weight: RowWeight, Depth: RowDepth,
		Tries: RowTries, Passes: RowPasses}
}

// RowResult is a packed file and its figures: the ring, the refill and the
// bytes of a column, the bytes of the streams, the tokens and the calls of
// them, D, and the cycles of the turns of the columns, from the first refill
// to the last one a table without a loop has.
type RowResult struct {
	File                         []byte
	Unit, Ring, Refill, Size     int
	Stream, Tokens, Calls, Depth int
	Cycles                       int
}

// PackRows packs the columns of a table, all of one length, reads the file
// back, and returns it. A column is padded with zeros to a whole number of
// units.
func PackRows(columns [][]byte, o RowOptions) (RowResult, error) {
	none := RowResult{}
	if len(columns) < 1 || len(columns) > RowColumnsMost {
		return none, fmt.Errorf("%d columns are not 1..%d", len(columns), RowColumnsMost)
	}
	size := len(columns[0])
	for j, column := range columns {
		if len(column) != size {
			return none, fmt.Errorf("column %d has %d bytes, and column 0 has %d", j, len(column), size)
		}
	}
	switch {
	case size == 0:
		return none, fmt.Errorf("an empty input")
	case !RowUnit(o.Unit):
		return none, fmt.Errorf("unit size %d is not 1 or 2", o.Unit)
	case !RowRefill(o.Refill):
		return none, fmt.Errorf("a refill of %d bytes is not 16 or 32", o.Refill)
	case o.Ring != 0 && (o.Ring < 2*o.Refill || o.Ring > RowRingMost || o.Ring%o.Refill != 0):
		return none, fmt.Errorf("a ring of %d bytes is not a multiple of %d, from %d to %d", o.Ring,
			o.Refill, 2*o.Refill, RowRingMost)
	case o.Loop < -1 || o.Loop >= PaddedLength(size, o.Unit) || (o.Loop >= 0 && o.Loop%o.Unit != 0):
		return none, fmt.Errorf("the loop point %d is not a unit of a column of %d bytes", o.Loop, size)
	case o.Weight < 0 || o.Depth < 1 || o.Depth > RowDepthMost || o.Tries < 1 || o.Passes < 1:
		return none, fmt.Errorf("a weight of %d, a depth of %d, %d tries and %d passes", o.Weight,
			o.Depth, o.Tries, o.Passes)
	}
	units := make([][]uint32, len(columns))
	for j, column := range columns {
		units[j] = Split(column, o.Unit)
	}
	loop := o.Loop
	if loop >= 0 {
		loop /= o.Unit
	}
	if o.Ring == 0 {
		o.Ring = bestRing(units, o, loop)
	}
	p := packRows(units, o, loop)
	f := RowFile{Unit: o.Unit, Size: PaddedLength(size, o.Unit), Loop: o.Loop, Ring: o.Ring,
		Refill: o.Refill, Depth: p.depth, Starts: p.starts}
	file := writeRows(f, p.stream)
	if err := checkRows(file, columns); err != nil {
		return none, err
	}
	return RowResult{File: file, Unit: o.Unit, Ring: o.Ring, Refill: o.Refill, Size: f.Size,
		Stream: len(p.stream), Tokens: p.tokens, Calls: p.calls, Depth: p.depth, Cycles: p.cycles}, nil
}

// rowRingLeast is the shortest ring bestRing tries, in bytes.
const rowRingLeast = 64

// bestRing is the ring length of the least price without calls, the shortest
// of equal ones. The ring lengths are priced four at a time.
func bestRing(units [][]uint32, o RowOptions, loop int) int {
	prices := make([]int, (RowRingMost-rowRingLeast)/o.Refill+1)
	var wait sync.WaitGroup
	turns := make(chan struct{}, 4)
	for i := range prices {
		wait.Add(1)
		turns <- struct{}{}
		go func() {
			c := newRowParser(o, rowRingLeast+i*o.Refill)
			for _, column := range units {
				prices[i] += c.planned(c.column(column, loop), nil)
			}
			<-turns
			wait.Done()
		}()
	}
	wait.Wait()
	best := 0
	for i := range prices {
		if prices[i] < prices[best] {
			best = i
		}
	}
	return rowRingLeast + best*o.Refill
}

// rowPacked is the streams of a table, with the start of each column in them.
type rowPacked struct {
	stream               []byte
	starts               []int
	tokens, calls, depth int
	cycles, price        int
}

// packRows writes the columns behind one another, so that a call reaches the
// tokens of the columns before it, in passes: each pass after the first is
// planned with the calls of the pass before, and the cheapest is kept. The
// end token follows the streams of a table without a loop.
func packRows(units [][]uint32, o RowOptions, loop int) rowPacked {
	c := newRowParser(o, o.Ring)
	columns := make([]*rowColumn, len(units))
	for j := range units {
		columns[j] = c.column(units[j], loop)
	}
	passes := o.Passes
	if o.Plain {
		passes = 1
	}
	kept := rowPacked{price: never}
	calls := make([][][]rowEdge, len(columns))
	for pass := range passes {
		c.tokens, c.stream, c.cycles, c.price = nil, nil, 0, 0
		c.index = map[uint32][]int32{}
		found := make([][][]rowEdge, len(columns))
		starts := make([]int, len(columns))
		for j, l := range columns {
			if pass+1 < passes {
				found[j] = make([][]rowEdge, 2*l.whole()+2)
			}
			starts[j] = len(c.stream)
			c.planned(l, calls[j])
			c.written(l, found[j])
			calls[j] = nil
		}
		calls = found
		if c.price >= kept.price {
			continue
		}
		if loop < 0 {
			c.goTo(0)
		}
		kept = rowPacked{stream: c.stream, starts: starts, depth: c.frames(), cycles: c.cycles,
			price: c.price}
		for i := range c.tokens {
			kept.tokens += when(c.tokens[i].kind != rowSection, 1)
			kept.calls += when(c.tokens[i].kind == rowCall, 1)
		}
	}
	return kept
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
