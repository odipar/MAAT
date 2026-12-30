package maat

import (
	"bytes"
	"math/rand"
	"slices"
	"testing"
)

// leastBelow is the least price from unit q of refill i to the end of a
// section without a loop, over every token, as leastPrice, where the refill
// has at most room cycles more. It is the plan's price behind the refill.
func leastBelow(c *rowParser, l *rowColumn, p *rowPlan, i, q, fresh, room int) int {
	type state struct{ q, fresh, room int }
	prices := map[state]int{}
	var least func(s state) int
	least = func(s state) int {
		if s.q == l.end || l.over(s.q, s.fresh) {
			return 0
		}
		if price, ok := prices[s]; ok {
			return price
		}
		low := never
		everyToken(c, l, s.q, func(t rowToken) {
			cycles, next, then := c.step(s.q, s.fresh, &t)
			v := c.weight*c.size(&t) + cycles
			switch inside := c.turnAt(next, then) == i; {
			case inside && cycles <= s.room:
				v += least(state{next, then, s.room - cycles})
			case !inside && c.cyclesTo(i, s.q, s.fresh, &t) <= s.room:
				v += when(!l.over(next, then), p.value[then][next])
			default:
				return
			}
			low = min(low, v)
		})
		prices[s] = low
		return low
	}
	return least(state{q, fresh, room})
}

// everyToken calls a function with each token at a unit that is not a call.
func everyToken(c *rowParser, l *rowColumn, q int, try func(t rowToken)) {
	for n := 1; n <= min(c.codes.literals, l.end-q); n++ {
		try(rowToken{kind: rowLiterals, n: int32(n)})
	}
	for off := 1; off <= c.ring; off++ {
		k, o := rowMatch, int32(off)
		if off == c.ring {
			k, o = rowSkip, 0
		}
		for n := 1; q+n <= l.end && l.same(q+n-1, off); n++ {
			try(rowToken{kind: k, n: int32(n), off: o})
			if off == 1 && n <= c.codes.repeats {
				try(rowToken{kind: rowRepeat, n: int32(n), off: 1})
			}
		}
		for n := 1; n <= RowMatchMost && q+1+n <= l.end && l.same(q+n, off); n++ {
			try(rowToken{kind: rowLiteralMatch, n: int32(n + 1), off: o})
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
				try(rowToken{kind: rowAdded, n: int32(n), off: o, add: int32(add)})
			}
		}
	}
}

// TestTheWaysOfARefill compares the cheapest way from a unit to the end of its
// refill, below a number of cycles, with a search over every token: at units
// where a refill begins and at units in it. At a unit two ways that are less
// than 8 cycles apart are one, so the shortest way is up to 24 cycles longer
// than that of the search. The prices are within 0.5% of the least in sum, and
// the tokens of a way have its cycles and its price.
func TestTheWaysOfARefill(t *testing.T) {
	rnd := rand.New(rand.NewSource(9))
	price, least, ways, none := 0, 0, 0, 0
	for range 30 {
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Plain, o.Pairs = 1+rnd.Intn(2), 16<<rnd.Intn(2), true, rnd.Intn(2) == 0
		o.Ring = o.Refill * (2 + rnd.Intn(3))
		c := newRowParser(o, o.Ring).columnAt(rnd.Intn(2))
		l := c.column(Split(rowTable(rnd, 3, 200)[2], o.Unit), -1)
		c.planned(l)
		p := &c.plans[0]
		i := rnd.Intn(l.last / c.refill)
		q, fresh := i*c.refill, 1
		if rnd.Intn(2) == 0 {
			q, fresh = q+1+rnd.Intn(c.refill), 0
		}
		c.last = l.last
		all := c.waysOf(l, p, i, q, fresh, 0)
		from := all.at[q-i*c.refill]
		for range 8 {
			room := from[0].within + rnd.Intn(from[len(from)-1].within-from[0].within+100) - 20
			low, v := leastBelow(c, l, p, i, q, fresh, room), all.below(q-i*c.refill, room)
			if low == never {
				none++
				if v != &from[0] {
					t.Fatalf("%+v: a way of %d cycles, and none is below %d", o, v.within, room)
				}
				continue
			}
			if v.within > room+24 || v.price < low && v.within <= room {
				t.Fatalf("%+v: a way of %d cycles at %d, and the least price below %d is %d", o, v.within,
					v.price, room, low)
			}
			if v.within <= room {
				ways, price, least = ways+1, price+v.price, least+low
			}
			within, sum := 0, 0
			for at, then := q, fresh; ; {
				w := all.below(at-i*c.refill, v.within-within)
				cycles, next, begins := c.step(at, then, &w.token)
				inside := c.turnAt(next, begins) == i && !l.over(next, begins) && next < l.end
				if c.turnAt(next, begins) != i {
					within += c.cyclesTo(i, at, then, &w.token)
				} else {
					within += cycles
				}
				sum += c.weight*c.size(&w.token) + cycles
				if !inside {
					sum += when(!l.over(next, begins), p.value[begins][next])
					break
				}
				at, then = next, begins
			}
			if within > v.within || sum > v.price {
				t.Fatalf("%+v: tokens of %d cycles at %d, in a way of %d at %d", o, within, sum, v.within, v.price)
			}
		}
	}
	t.Logf("%d ways, and %d without one: %.3f%% above the least", ways, none, 100*float64(price-least)/float64(least))
	if ways < 150 || price-least > least/200 {
		t.Errorf("%d ways, and a price of %d for %d", ways, price, least)
	}
}

// TestTheMatchesOfARefill compares the matches of the units of a refill with
// those of the whole column: random columns, with a loop and without one, and
// columns with matches that are longer than a token.
func TestTheMatchesOfARefill(t *testing.T) {
	rnd := rand.New(rand.NewSource(21))
	for i := range 24 {
		o := DefaultRowOptions()
		o.Unit, o.Refill = 1+i&1, 16<<(i>>1&1)
		o.Ring = o.Refill * (2 + rnd.Intn(256/o.Refill-1))
		units := Split(rowTable(rnd, 3, 900)[2], o.Unit)
		if i%8 >= 6 {
			for range 2 * RowLongMost {
				units = append(units, units[len(units)-1]+uint32(i&1))
			}
			units = append(units, 7, 9)
		}
		c := newRowParser(o, o.Ring)
		for l := c.column(units, rnd.Intn(len(units)*2)-len(units)); l != nil; l = l.loop {
			for range 40 {
				from := l.first + rnd.Intn(l.end-l.first)
				to := min(from+1+rnd.Intn(c.refill+2), l.end)
				n := c.matchesOf(l, from, to)
				if !slices.Equal(n.matches[from:to], l.matches[from:to]) ||
					!slices.Equal(n.adds[from:to], l.adds[from:to]) ||
					!slices.Equal(n.skips[from:to], l.skips[from:to]) ||
					!slices.Equal(n.runs[from:to], l.runs[from:to]) ||
					!slices.Equal(n.fills[from:to], l.fills[from:to]) {
					t.Fatalf("%+v: other matches of the units from %d to %d of %d", o, from, to, l.end)
				}
			}
		}
	}
}

// TestTheRefillsHaveTheCyclesOfTheirTokens writes tables with calls, with a
// limit for every refill. The refills have the cycles of the tokens in sum,
// and they are shorter than without the limits.
func TestTheRefillsHaveTheCyclesOfTheirTokens(t *testing.T) {
	rnd := rand.New(rand.NewSource(15))
	free, below := 0, 0
	for range 30 {
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Pairs = 1+rnd.Intn(2), 16<<rnd.Intn(2), rnd.Intn(2) == 0
		o.Ring = o.Refill * (2 + rnd.Intn(3))
		one, other := newRowParser(o, o.Ring), newRowParser(o, o.Ring)
		sum, sumBelow := 0, 0
		for j, units := range rowTable(rnd, 6, 1+rnd.Intn(900)) {
			l := one.columnAt(j).column(Split(units, o.Unit), -1)
			one.planned(l)
			one.written(l, &one.plans)
			used, cycles := one.refills(l, j, l.last/one.refill)
			sum, free = sum+cycles, free+slices.Max(used)
			limits := slices.Repeat([]int{slices.Max(used) * 8 / 10}, l.end/one.refill+1)
			other.limits = limits
			other.columnAt(j).writtenBelow(l, &one.plans)
			used, cycles = other.refills(l, j, l.last/one.refill)
			sumBelow, below = sumBelow+cycles, below+slices.Max(used)
		}
		if sum != one.cycles || sumBelow != other.cycles {
			t.Fatalf("%+v: refills of %d cycles and %d, and tokens of %d and %d", o, sum, sumBelow,
				one.cycles, other.cycles)
		}
	}
	t.Logf("longest refills of %d cycles in sum, and of %d with limits", free, below)
	if below*100 > free*92 {
		t.Errorf("longest refills of %d cycles in sum, and of %d with limits", free, below)
	}
}

// TestTheTurnsWithTheShortestLongestRow compares exchange with every order of
// the columns, for tables with a row for each turn and with more columns than
// rows. In the second case the result is an order that is at least as good as
// that of the table. In a third of the tables the goal is for the first rows,
// and the others have a most.
func TestTheTurnsWithTheShortestLongestRow(t *testing.T) {
	rnd := rand.New(rand.NewSource(4))
	least, table, found := 0, 0, 0
	for i := range 400 {
		columns, rows := 1+rnd.Intn(6), 1+rnd.Intn(200)
		o := DefaultRowOptions()
		o.Refill, o.Width = 16, 4
		if i&1 == 0 {
			o.Refill = 32
		}
		o.Busy = make([]int, rows)
		for n := range o.Busy {
			o.Busy[n] = rnd.Intn(4) / 3 * rnd.Intn(3000)
		}
		data := make([][]byte, columns)
		for j := range data {
			data[j] = make([]byte, 4*rows)
		}
		r, err := NewRowPacking(data, o)
		if err != nil {
			t.Fatal(err)
		}
		r.o.Ring = 64
		c := newRowParser(r.o, r.o.Ring)
		s := r.turnsOf(slices.Repeat([]*rowColumn{{}}, columns))
		try := &rowTry{c: c, turns: rnd.Perm(columns)}
		for range columns {
			used := make([]int, (rows-1)/s.period+2)
			for i := range used {
				used[i] = 124 + rnd.Intn(2)*rnd.Intn(2000)
			}
			try.used = append(try.used, used)
		}
		if i%3 == 0 {
			s.goalFor(1+rnd.Intn(rows), 1000+rnd.Intn(4000))
		}
		longest := func(owner []int) int {
			all := s.idle
			for turn, j := range owner {
				all = max(all, s.longest(try, owner, turn, j))
			}
			return all
		}
		before, low := longest(try.owner()), never
		everyOrder(columns, func(owner []int) { low = min(low, longest(owner)) })
		s.exchange(try)
		if got := longest(try.owner()); got != try.longest {
			t.Fatalf("a longest row of %d cycles, and the search has %d", got, try.longest)
		}
		if columns <= s.period && try.longest != low || try.longest > before || try.longest < low {
			t.Fatalf("%d columns, %d rows a period: %d cycles before, %d after, and %d at the least",
				columns, s.period, before, try.longest, low)
		}
		if columns > s.period {
			least, table, found = least+low, table+before, found+try.longest
		}
	}
	t.Logf("more columns than rows: %d before, %d after, %d at the least", table, found, least)
}

// everyOrder calls a function with each order of the numbers below n.
func everyOrder(n int, try func(order []int)) {
	order := make([]int, 0, n)
	var next func()
	next = func() {
		if len(order) == n {
			try(order)
			return
		}
		for i := range n {
			if !slices.Contains(order, i) {
				order = append(order, i)
				next()
				order = order[:len(order)-1]
			}
		}
	}
	next()
}

// TestTheRowsOfTheFirstPlays counts the rows of loops, up to the play that
// begins at the same row of a period as the first one. Then it makes the
// longest row of the first plays shorter, and the rows behind them are at most
// as long as before. In twice as many plays a row is up to 400 cycles longer,
// because a play further on is at another place in the ring: there a source can
// be on both sides of its end.
func TestTheRowsOfTheFirstPlays(t *testing.T) {
	rnd := rand.New(rand.NewSource(27))
	shorter, more := 0, 0
	for i := range 40 {
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Pairs, o.Width, o.Passes = 1+i&1, 16<<(i>>1&1), i%5 == 1, 1<<(i%3), 2
		rows := 90 + rnd.Intn(300)
		o.Loop = rnd.Intn(rows/2) * max(o.Unit, o.Width)
		o.Busy = make([]int, rows*max(o.Unit, o.Width)/o.Width)
		for n := range o.Busy {
			o.Busy[n] = rnd.Intn(4) / 3 * rnd.Intn(2000)
		}
		r, err := NewRowPacking(rowTable(rnd, 2+rnd.Intn(o.Refill/o.Width), len(o.Busy)*o.Width), o)
		if err != nil {
			t.Fatalf("%+v: %v", o, err)
		}
		r.o.Ring = o.Refill * (2 + rnd.Intn(256/o.Refill-1))
		columns := r.matched()
		plans := r.passes(columns)
		s := r.turnsOf(columns)
		play, again := (columns[0].loop.end-columns[0].loop.first)*o.Unit/o.Width, 1
		for again*play%s.period != 0 {
			again++ // the plays until one begins at the same row of a period
		}
		if s.shifts != (again > 1) || len(s.busy) != s.first+max(0, again+1-rowPlays)*play {
			t.Fatalf("%+v: %d rows, %d of them in the first plays of %d rows", o, len(s.busy), s.first, play)
		}
		from := s.rows(r.before, nil)
		s.exchange(from)
		first, behind := from.rowsOf(s)
		if from.longest != max(first, behind) {
			t.Fatalf("%+v: a longest row of %d cycles, and the rows have %d and %d", o, from.longest,
				first, behind)
		}
		long, far := *s, *from
		long.busy = slices.Clone(s.busy)
		for range s.busy {
			long.busy = append(long.busy, long.busy[len(long.busy)-again*play])
		}
		long.goalFor(len(long.busy), never)
		long.count(&far)
		if more = max(more, far.longest-from.longest); more > 400 {
			t.Fatalf("%+v: a row of %d cycles further on, and a longest one of %d", o, far.longest,
				from.longest)
		}
		most := from.longest
		s.goalFor(s.first, most)
		s.count(from)
		size := len(from.c.stream) * 105 / 100
		best := s.shortest(from, plans, from.longest, size)
		if best == nil {
			continue
		}
		less, after := best.rowsOf(s)
		if best.longest != less || less >= first || after > most || len(best.c.stream) > size {
			t.Fatalf("%+v: rows of %d and %d cycles in %d bytes, for %d and %d in %d", o, less, after,
				len(best.c.stream), first, most, size)
		}
		shorter++
	}
	t.Logf("%d of 40 tables have a shorter longest row in the first plays, and up to %d cycles more further on",
		shorter, more)
	if shorter < 15 {
		t.Errorf("%d of 40 tables have a shorter longest row in the first plays", shorter)
	}
}

// rowsOf is the longest row of the first plays, and the longest behind them.
func (t *rowTry) rowsOf(s *rowTurns) (first, behind int) {
	for n, cycles := range s.busy {
		for j, turn := range t.turns {
			if s.row[turn] == n%s.period && n >= s.row[turn] {
				cycles += t.used[j][n/s.period+1]
			}
		}
		if n < s.first {
			first = max(first, cycles)
		} else {
			behind = max(behind, cycles)
		}
	}
	return first, behind
}

// TestAShorterLongestRow packs tables with and without the options: the
// streams are at most Extra thousandths longer, the longest row is at most as
// long, and the columns of the file are those of the table in the order of the
// result.
func TestAShorterLongestRow(t *testing.T) {
	rnd := rand.New(rand.NewSource(12))
	shorter, moved := 0, 0
	for i := range 40 {
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Pairs, o.Width = 1+i&1, 16<<(i>>1&1), i%5 == 1, 1<<rnd.Intn(3)
		rows := 1 + rnd.Intn(300)
		table := rowTable(rnd, 1+rnd.Intn(20), rows*o.Width)
		if i%3 == 0 {
			o.Loop = rnd.Intn(rows) * o.Width / o.Unit * o.Unit
			o.Loop -= o.Loop % o.Width
		}
		free, err := PackRows(table, o)
		if err != nil {
			t.Fatalf("%+v: %v", o, err)
		}
		o.Extra = []int{0, 5, 10, 100}[rnd.Intn(4)]
		if i%4 != 0 {
			o.Busy = make([]int, rows) // of no cycles, so that free is without them too
		}
		got, err := PackRows(table, o)
		if err != nil {
			t.Fatalf("%+v: %v", o, err)
		}
		if got.Stream*1000 > free.Stream*(1000+o.Extra) || got.Longest > free.Longest {
			t.Fatalf("%d thousandths: %d bytes and a longest row of %d cycles, for %d and %d", o.Extra,
				got.Stream, got.Longest, free.Stream, free.Longest)
		}
		shorter += when(got.Longest < free.Longest, 1)
		if o.Loop < 0 && got.Longest == free.Longest && !bytes.Equal(got.File, free.File) {
			t.Fatalf("%d thousandths: another file with the same longest row", o.Extra)
		}
		if o.Busy == nil && !slices.IsSorted(got.Order) {
			t.Fatalf("columns out of order without the cycles of the rows")
		}
		f, err := ReadRows(got.File)
		if err != nil {
			t.Fatal(err)
		}
		for turn, j := range got.Order {
			column, err := f.Column(turn).Next(len(table[j]))
			if err != nil || !bytes.Equal(column[:len(table[j])], table[j]) {
				t.Fatalf("place %d of the file is not column %d: %v", turn, j, err)
			}
			moved += when(turn != j, 1)
		}
	}
	t.Logf("%d of 40 tables have a shorter longest row, and %d columns another place", shorter, moved)
	if shorter < 15 {
		t.Errorf("%d of 40 tables have a shorter longest row", shorter)
	}
}
