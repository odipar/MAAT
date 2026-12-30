package maat

import (
	"bytes"
	"math/rand"
	"reflect"
	"testing"
	"time"
)

// rowTable is a table with the shapes of a register dump: steps, a melody
// with variations, a vibrato on two notes, noise, runs, and a column that
// repeats another one some rows later.
func rowTable(rnd *rand.Rand, columns, rows int) [][]byte {
	phrase := make([]byte, 24<<rnd.Intn(3))
	for i := range phrase {
		phrase[i] = byte(30 + rnd.Intn(190))
	}
	table := make([][]byte, columns)
	for j := range table {
		column := make([]byte, rows)
		kind, step, shift, value := rnd.Intn(6), 3+rnd.Intn(37), 1+rnd.Intn(400), byte(0)
		from := column
		if j > 0 {
			from = table[rnd.Intn(j)]
		}
		for r := range column {
			switch kind {
			case 0:
				column[r] = byte((r/step*7 + j) % 16)
			case 1:
				column[r] = phrase[r%len(phrase)]
				if r%97 == 5 {
					column[r] ^= byte(rnd.Intn(8))
				}
			case 2:
				column[r] = byte(100 + r/64%3*20 + []int{0, 1, 2, 3, 2, 1, 0, -1, -2, -3, -2, -1}[r%12])
			case 3:
				column[r] = byte(rnd.Intn(256))
			case 4:
				if rnd.Intn(60) == 0 {
					value = byte(rnd.Intn(256))
				}
				column[r] = value
			default:
				column[r] = from[max(0, r-shift)]
			}
		}
		table[j] = column
	}
	return table
}

// try prices a token at a unit, and keeps the cheapest, the first of equal
// ones.
func (c *rowParser) try(p *rowPlan, q, fresh int, t rowToken) {
	cycles, next, then := c.step(q, fresh, &t)
	if v := c.weight*c.size(&t) + cycles + p.value[then][next]; v < c.low {
		c.low, c.pick = v, t
	}
}

// leastPrice is the least price of a section without a loop, over every
// token at every unit: each literal run, and each match, repeat, literal
// match and added match at every offset and of every length.
func leastPrice(c *rowParser, l *rowColumn) int {
	p := &rowPlan{value: [2][]int{make([]int, l.end+1), make([]int, l.end+1)}}
	c.last = l.last
	for q := l.end - 1; q >= 0; q-- {
		for fresh := range 2 {
			if fresh == 1 && q%c.refill != 0 {
				p.value[1][q] = never
				break
			}
			if l.over(q, fresh) {
				continue
			}
			c.low = never
			for n := 1; n <= min(c.codes.literals, l.end-q); n++ {
				c.try(p, q, fresh, rowToken{kind: rowLiterals, n: int32(n)})
			}
			for off := 1; off <= c.ring; off++ {
				k, o := rowMatch, int32(off)
				if off == c.ring {
					k, o = rowSkip, 0
				}
				for n := 1; q+n <= l.end && l.same(q+n-1, off); n++ {
					c.try(p, q, fresh, rowToken{kind: k, n: int32(n), off: o})
					if off == 1 && n <= c.codes.repeats {
						c.try(p, q, fresh, rowToken{kind: rowRepeat, n: int32(n), off: 1})
					}
				}
				for n := 1; n <= RowMatchMost && q+1+n <= l.end && l.same(q+n, off); n++ {
					c.try(p, q, fresh, rowToken{kind: rowLiteralMatch, n: int32(n + 1), off: o})
				}
				if off == c.ring || q >= l.rows {
					continue
				}
				add, ok := c.changed(l, q, off)
				for n := 1; ok && n <= c.codes.addMost && q+n <= l.end; n++ {
					if q+n <= l.rows {
						if v, same := c.changed(l, q+n-1, off); !same || v != add {
							break
						}
					} else if q+n-l.rows > c.ahead(l, off, add) {
						break
					}
					if n >= c.codes.addLeast {
						c.try(p, q, fresh, rowToken{kind: rowAdded, n: int32(n), off: o, add: int32(add)})
					}
				}
			}
			p.value[fresh][q] = c.low
		}
	}
	return p.value[1][0]
}

// TestTheRowParseIsNearTheLeastPrice compares the plan of a column with a
// search over every token, at both units and refills, rings from two refills
// to 256 bytes, one a page and either one of two, and weights from the cycles
// alone to mostly bytes. The plan tries the longest token of a class, not each
// offset, and its prices are within 0.1% of the least in sum. The tokens it
// writes have the price it plans.
func TestTheRowParseIsNearTheLeastPrice(t *testing.T) {
	rnd := rand.New(rand.NewSource(3))
	planned, least := 0, 0
	for range 60 {
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Plain, o.Pairs = 1+rnd.Intn(2), 16<<rnd.Intn(2), true, rnd.Intn(2) == 0
		o.Weight = []int{0, 40, 160, 160, 1000}[rnd.Intn(5)]
		o.Ring = o.Refill * (2 + rnd.Intn(256/o.Refill-1))
		for j, column := range rowTable(rnd, 3, 20+rnd.Intn(400)) {
			c := newRowParser(o, o.Ring).columnAt(j)
			l := c.column(Split(column, o.Unit), -1)
			got, want := c.planned(l), leastPrice(c, l)
			if got < want {
				t.Fatalf("%+v: a price of %d, below the least of %d", o, got, want)
			}
			c.written(l, &c.plans)
			if c.price != got+c.readsFirst() {
				t.Fatalf("%+v: the tokens have a price of %d, and the plan one of %d", o, c.price,
					got+c.readsFirst())
			}
			planned, least = planned+got, least+want
		}
	}
	if planned-least > least/1000 {
		t.Fatalf("a price of %d, and the least is %d", planned, least)
	}
}

// TestASpanIsEachOfItsLengths compares span, which counts the first length on a
// path, with a count of every length: every kind of token, at units in every
// place of a ring in either half of a page, up and down in the order of equal
// prices.
func TestASpanIsEachOfItsLengths(t *testing.T) {
	rnd := rand.New(rand.NewSource(7))
	kinds := []rowKind{rowLiterals, rowMatch, rowSkip, rowRepeat, rowLiteralMatch, rowAdded}
	for range 20000 {
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Weight = 1+rnd.Intn(2), 16<<rnd.Intn(2), []int{0, 12, 160}[rnd.Intn(3)]
		o.Ring, o.Pairs = o.Refill*(2+rnd.Intn(256/o.Refill-1)), rnd.Intn(2) == 0
		c := newRowParser(o, o.Ring).columnAt(rnd.Intn(2))
		q, token := rnd.Intn(3*c.ring), rowToken{kind: kinds[rnd.Intn(len(kinds))]}
		most := RowMatchMost
		switch token.kind {
		case rowRepeat:
			token.off = 1
		case rowAdded:
			token.off, token.add = int32(1+rnd.Intn(c.ring-1)), int32(1-2*rnd.Intn(2))
		case rowMatch:
			token.off, most = int32(1+rnd.Intn(c.ring-1)), 600
		case rowSkip:
			most = 600
		case rowLiteralMatch:
			token.off = int32(rnd.Intn(c.ring))
		}
		from := 1 + rnd.Intn(most)
		if token.kind == rowLiteralMatch {
			from++
		}
		// the lengths a span has are all of the short form or all of the long one
		to := from + rnd.Intn(64)
		if from <= RowMatchMost && (token.kind == rowMatch || token.kind == rowSkip) {
			to = min(to, RowMatchMost)
		}
		p := &rowPlan{}
		for fresh := range p.value {
			p.value[fresh] = make([]int, q+to+1)
			for i := range p.value[fresh] {
				p.value[fresh][i] = rnd.Intn(200)
			}
		}
		c.last = never
		if rnd.Intn(4) == 0 {
			c.last = (q/c.refill + 1 + rnd.Intn(6)) * c.refill
			to = min(to, c.last+1-q)
		}
		fresh := when(q%c.refill == 0, rnd.Intn(2))
		for even := range 2 {
			c.low, c.pick = never, rowToken{}
			for i := from; i <= to; i++ {
				token.n = int32(i)
				if even == 1 {
					token.n = int32(from + to - i)
				}
				c.try(p, q, fresh, token)
			}
			low, pick := c.low, c.pick
			c.low, c.pick = never, rowToken{}
			c.span(p, q, fresh, token, from, to, even)
			if c.low != low || low < never && c.pick != pick {
				t.Fatalf("%+v at unit %d, fresh %d, lengths %d to %d, refills up to %d: %+v at %d, and span has %+v at %d",
					o, q, fresh, from, to, c.last, pick, low, c.pick, c.low)
			}
		}
	}
}

// TestAMatchInHandIsEachOfItsRefills compares the cycles of a match that reads
// its bytes one by one with those of its first refill and of the rest: the
// refills with a round of the ring behind them come from a table.
func TestAMatchInHandIsEachOfItsRefills(t *testing.T) {
	for _, half := range []rowHalf{rowWhole, rowFirst, rowSecond} {
		inHandByRefills(t, half)
	}
}

func inHandByRefills(t *testing.T, half rowHalf) {
	for _, refill := range []int{16, 32} {
		for ring := 2 * refill; ring <= half.most(); ring += refill {
			c := newRowCost(1, refill, ring, half, true)
			c.last = never
			for off := 3; off < ring; off += 2 {
				for q := 0; q < ring; q += refill {
					for left := refill; left < 2*ring+3*refill; left++ {
						want, rest := c.from(q, off, left, refill)
						want += 166
						if rest >= 0 {
							cycles, _, _ := c.inHand(rowMatch, off, q+refill, rest)
							want += cycles
						}
						if got, _, _ := c.inHand(rowMatch, off, q, left); got != want {
							t.Fatalf("ring %d, refill %d, offset %d, %d units from unit %d: %d cycles, not %d",
								ring, refill, off, left, q, got, want)
						}
					}
				}
			}
		}
	}
}

// TestEveryTableReadsBackInRows packs tables at both units and refills,
// without a loop and with loops from the points behind their columns and
// bytes: loops longer than the ring, and loops that fit in it. It plays them
// from the file.
func TestEveryTableReadsBackInRows(t *testing.T) {
	rnd := rand.New(rand.NewSource(7))
	for _, shape := range [][]int{{1, 1, 0}, {1, 700, 0, 350, 698}, {3, 95, 0}, {17, 300, 0},
		{5, 1201, 400}} {
		table := rowTable(rnd, shape[0], shape[1])
		for _, unit := range []int{1, 2} {
			for _, refill := range []int{16, 32} {
				o := DefaultRowOptions()
				o.Unit, o.Refill = unit, refill
				o.Ring = refill * (2 + rnd.Intn(256/refill-1))
				readsBackInRows(t, table, o)
				for _, o.Loop = range shape[2:] {
					readsBackInRows(t, table, o)
				}
			}
		}
	}
}

// TestTwoRingsAPage packs tables for two rings a page: a ring of up to 128
// bytes costs more cycles than one ring a page, a longer one packs to the same
// file, and the bytes of the state lead to a short ring for many columns of a
// few rows. A long table whose rows never repeat keeps a long ring, where the
// file is smaller by more than the state is larger.
func TestTwoRingsAPage(t *testing.T) {
	rnd := rand.New(rand.NewSource(29))
	for _, unit := range []int{1, 2} {
		table := rowTable(rnd, 5, 700)
		for _, ring := range []int{64, 96, 128, 160, 256} {
			o := DefaultRowOptions()
			o.Unit, o.Refill, o.Ring = unit, 32, ring
			one, err := PackRows(table, o)
			if err != nil {
				t.Fatal(err)
			}
			o.Pairs = true
			readsBackInRows(t, table, o)
			two, err := PackRows(table, o)
			if err != nil {
				t.Fatal(err)
			}
			switch {
			case ring > RowPairMost:
				if one.Stride != RowRingMost || !reflect.DeepEqual(one, two) {
					t.Errorf("a ring of %d bytes packs in another way with Pairs", ring)
				}
			case one.Stride != RowRingMost || two.Stride != RowPairMost || two.Cycles <= one.Cycles:
				t.Errorf("a ring of %d bytes: %d cycles at a stride of %d, and %d at %d", ring, two.Cycles,
					two.Stride, one.Cycles, one.Stride)
			}
		}
	}
	table := rowTable(rnd, 40, 64)
	o := DefaultRowOptions()
	o.Refill, o.Pairs = 32, true
	if r, err := PackRows(table, o); err != nil || r.Ring > RowPairMost {
		t.Errorf("40 short columns have a ring of %d bytes: %v", r.Ring, err)
	}
	table = make([][]byte, 5)
	for j := range table {
		table[j] = make([]byte, 8192)
		for i := range table[j] {
			table[j][i] = byte(rnd.Intn(8))
		}
	}
	if r, err := PackRows(table, o); err != nil || r.Calls > 0 || r.Ring <= RowPairMost {
		t.Errorf("5 columns without a repeat have %d calls and a ring of %d bytes: %v", r.Calls, r.Ring, err)
	}
}

// TestRowStateBytes compares sizes of the state with those of the reader's
// rig (68k/test/emu/test_maat_rows.py).
func TestRowStateBytes(t *testing.T) {
	for _, c := range []struct{ columns, depth, period, ring, stride, bytes int }{
		{1, 0, 16, 32, 256, 302}, {25, 3, 32, 192, 256, 6606}, {33, 4, 32, 256, 256, 10586}, {40, 255, 8, 64, 256, 95072},
		{1, 0, 16, 32, 128, 398}, {25, 3, 32, 64, 128, 3470}, {25, 3, 32, 96, 128, 3878}, {25, 3, 32, 128, 128, 4628},
		{33, 4, 32, 96, 128, 5370}, {40, 2, 8, 96, 128, 6904}, {40, 255, 8, 128, 128, 90110},
	} {
		if got := RowStateBytes(c.columns, c.depth, c.period, c.ring, c.stride); got != c.bytes {
			t.Errorf("%+v: %d bytes", c, got)
		}
	}
}

// readsBackInRows packs a table, and compares the header and the output of
// the file with the options and the columns.
func readsBackInRows(t *testing.T, table [][]byte, o RowOptions) {
	t.Helper()
	size := PaddedLength(len(table[0]), o.Unit)
	r, err := PackRows(table, o)
	if err != nil {
		t.Fatalf("%+v: %v", o, err)
	}
	f, err := ReadRows(r.File)
	if err != nil || !IsRows(r.File) {
		t.Fatalf("%+v: %v", o, err)
	}
	if f.Unit != o.Unit || f.Size != size || f.Loop != o.Loop || f.Ring != o.Ring ||
		f.Refill != o.Refill || f.Depth != r.Depth || f.Columns() != len(table) {
		t.Fatalf("%+v: a header of %+v", o, f)
	}
	passes := 1 + when(o.Loop >= 0, 2)
	columns, err := DecodeRows(f, passes)
	if err != nil {
		t.Fatalf("%+v: %v", o, err)
	}
	for j, column := range table {
		want := append(append([]byte(nil), column...), make([]byte, size-len(column))...)
		for pass := 1; pass < passes; pass++ {
			want = append(want, want[o.Loop:size]...)
		}
		if !bytes.Equal(columns[j], want) {
			t.Fatalf("%+v: column %d of %d differs", o, j, len(table))
		}
	}
}

// TestAnAddedMatchStopsAtAByte packs steps that go up and down by a constant
// each 2 steps, to 0 and to 15 or 255: a reader writes units behind the last
// row, and a sum there is a byte too, in a token and in a call of it.
func TestAnAddedMatchStopsAtAByte(t *testing.T) {
	for step := 3; step < 24; step++ {
		for _, size := range []int{96, 128} {
			table := make([][]byte, 8)
			for j := range table {
				table[j] = make([]byte, size)
				for r := range table[j] {
					table[j][r] = byte((r/step*7+j)%16) ^ byte(j%2*255)
				}
			}
			for _, refill := range []int{16, 32} {
				o := DefaultRowOptions()
				o.Refill, o.Ring = refill, 128
				readsBackInRows(t, table, o)
			}
		}
	}
}

// TestAnAddedMatchOfACallStopsAtAByte packs a column that ends in tokens of
// the column before it: 14 literals, and an added match whose source is before
// them. Behind the last row its sums are below 0, so the packer does not call
// both tokens.
func TestAnAddedMatchOfACallStopsAtAByte(t *testing.T) {
	rnd := rand.New(rand.NewSource(2))
	first, last := make([]byte, 96), make([]byte, 96)
	rnd.Read(first)
	rnd.Read(last)
	copy(last[73:79], []byte{90, 70, 80, 3, 5, 1})
	copy(last[79:93], first[40:54])
	for i := range 6 {
		first[10+i] = byte(40 + 13*i)
		first[34+i] = first[10+i] // a match, and the source of the added match
		first[54+i] = first[34+i] - 9
		if i < 3 {
			last[93+i] = last[73+i] - 9
		}
	}
	o := DefaultRowOptions()
	o.Ring = 64
	readsBackInRows(t, [][]byte{first, last}, o)
}

// TestALoopOfAnotherLength reads a column of one value whose loop in the stream
// is 16,381 bytes and in the header 100,003. The two meet after 1.6 thousand
// million bytes, and the reader finds in a few passes that they write the same.
func TestALoopOfAnotherLength(t *testing.T) {
	stream := []byte{0x61, 'A', 0x80, 0xFF, 0x80, 0x06, 0, 0, 0, 0, 0, 10}
	f, err := ReadRows(writeRows(RowFile{Unit: 1, Size: 100013, Loop: 10, Ring: 32, Refill: 16,
		Starts: []int{0}}, stream))
	if err != nil {
		t.Fatal(err)
	}
	start := time.Now()
	columns, err := DecodeRows(f, 2)
	if err != nil || !bytes.Equal(columns[0], bytes.Repeat([]byte{'A'}, 200016)) {
		t.Fatalf("%v, or other bytes", err)
	}
	if spent := time.Since(start); spent > 5*time.Second {
		t.Errorf("%v for a file of %d bytes", spent, len(stream)+24)
	}
}

// TestRowOptions packs with options outside their range, and tables that are
// not columns of one length.
func TestRowOptions(t *testing.T) {
	table := [][]byte{make([]byte, 10), make([]byte, 10)}
	for _, change := range []func(*RowOptions){
		func(o *RowOptions) { o.Unit = 4 }, func(o *RowOptions) { o.Refill = 8 },
		func(o *RowOptions) { o.Ring = 16 }, func(o *RowOptions) { o.Ring = 40 },
		func(o *RowOptions) { o.Ring = 272 }, func(o *RowOptions) { o.Refill, o.Ring = 32, 48 },
		func(o *RowOptions) { o.Loop = 10 }, func(o *RowOptions) { o.Loop = -2 },
		func(o *RowOptions) { o.Unit, o.Loop = 2, 3 }, func(o *RowOptions) { o.Depth = 0 },
		func(o *RowOptions) { o.Depth = 256 }, func(o *RowOptions) { o.Weight = -1 },
		func(o *RowOptions) { o.Tries = 0 }, func(o *RowOptions) { o.Passes = 0 },
		func(o *RowOptions) { o.Width = 0 }, func(o *RowOptions) { o.Width = 3 },
		func(o *RowOptions) { o.Extra = -1 }, func(o *RowOptions) { o.Extra = 1001 },
		func(o *RowOptions) { o.Busy = []int{} }, func(o *RowOptions) { o.Busy = make([]int, 9) },
		func(o *RowOptions) { o.Width = 4 }, func(o *RowOptions) { o.Width, o.Loop = 2, 3 },
		func(o *RowOptions) { o.Width, o.Busy = 2, []int{0, 0, -1, 0, 0} },
		func(o *RowOptions) { o.Width, o.Busy = 2, []int{0, 0, 1000001, 0, 0} },
	} {
		o := DefaultRowOptions()
		change(&o)
		if _, err := PackRows(table, o); err == nil {
			t.Errorf("%+v packs", o)
		}
	}
	for _, wrong := range [][][]byte{{}, {{}}, {{1}, {1, 2}}, make([][]byte, 257)} {
		if _, err := PackRows(wrong, DefaultRowOptions()); err == nil {
			t.Errorf("%d columns pack", len(wrong))
		}
	}
	r, err := PackRows(table, DefaultRowOptions())
	if err != nil {
		t.Fatal(err)
	}
	if f, err := ReadRows(r.File); err != nil {
		t.Fatal(err)
	} else if _, err := DecodeRows(f, 2); err == nil {
		t.Error("a table that ends plays a second pass")
	}
}

// TestWithoutAddedMatches packs small tables with and without the added match:
// both files have the columns of the table, and only a file that was packed
// with it can have that token.
func TestWithoutAddedMatches(t *testing.T) {
	rnd := rand.New(rand.NewSource(30))
	some := 0
	for i := range 24 {
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Pairs = 1+i&1, 16<<(i>>1&1), i%3 == 1
		columns := rowTable(rnd, 3, 300)
		if i%4 == 0 {
			o.Loop = 100
		}
		for _, o.NoAdded = range []bool{false, true} {
			packed, err := PackRows(columns, o)
			if err != nil {
				t.Fatal(err)
			}
			f, err := ReadRows(packed.File)
			if err != nil {
				t.Fatal(err)
			}
			added, err := f.Added()
			if err != nil || added && o.NoAdded {
				t.Fatalf("%+v: an added match is %v, %v", o, added, err)
			}
			some += when(added, 1)
			decoded, err := DecodeRows(f, 1)
			for j := range columns {
				if err != nil || !bytes.Equal(decoded[j], columns[j]) {
					t.Fatalf("%+v: column %d differs, %v", o, j, err)
				}
			}
		}
	}
	if some < 8 {
		t.Fatalf("%d of 24 files have an added match", some)
	}
}

// TestShorterPacksTheLeastBytes packs tables for a reader that is shorter
// without the added match: a file with that token is the one of the default
// options, and a file without it is at most that difference longer. The state of
// each reader is in these sizes.
func TestShorterPacksTheLeastBytes(t *testing.T) {
	rnd := rand.New(rand.NewSource(31))
	with, without := 0, 0
	for i := range 24 {
		o := DefaultRowOptions()
		o.Unit, o.Pairs, o.Plain = 1+i&1, i%3 == 1, i%7 == 3
		columns := rowTable(rnd, 4, 400)
		size := func(o RowOptions) (int, bool) {
			packed, err := PackRows(columns, o)
			if err != nil {
				t.Fatal(err)
			}
			f, _ := ReadRows(packed.File)
			added, err := f.Added()
			if err != nil {
				t.Fatal(err)
			}
			return len(packed.File) + RowStateBytes(len(columns), f.Depth, f.Refill, f.Ring,
				packed.Stride), added
		}
		first, added := size(o)
		o.Shorter = 1 + rnd.Intn(60)
		least, has := size(o)
		switch {
		case has && (least != first || !added), !added && least != first,
			added && !has && least > first+o.Shorter:
			t.Fatalf("%+v: %d bytes, %v, and %d, %v", o, first, added, least, has)
		case has:
			with++
		case added:
			without++
		}
	}
	if with < 3 || without < 3 {
		t.Fatalf("%d files keep the added match and %d do not", with, without)
	}
}
