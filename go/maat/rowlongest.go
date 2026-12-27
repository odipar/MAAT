package maat

import "slices"

// This file counts the cycles of each row of a table, and makes the longest
// one shorter. A row is a call of MAAT_rows_next, which refills the column of
// its turn, and the cycles of the caller, RowOptions.Busy. Behind the last
// pass the packer exchanges the turns of columns, so that a long refill runs
// in a row with few other cycles. Then it writes the columns again with a goal
// for every row. A refill has a limit for it: the goal less the other cycles
// of its row.
//
// The plays of a loop begin at different rows of a period, unless the loop is
// a whole number of periods. A row then has the refill of another column in
// each play, up to the play that begins at the same row of a period as the
// first one. The rows of all these plays are counted. The longest of them all
// becomes shorter first, and then that of the first plays.

const (
	rowGoals   = 8       // the goals of a round
	rowRounds  = 4       // the most rounds
	rowPlays   = 4       // the first plays of a loop, or of its copies
	rowCounted = 1 << 20 // the most rows that are counted, if the first plays have fewer
	rowAbove   = 1 << 30 // added to a row behind the first plays that is too long
)

// rowTurns is the rows of a table. A turn is the place of a column in the
// file, and a period is the rows from one refill of a column to its next.
type rowTurns struct {
	o       RowOptions
	columns []*rowColumn
	period  int
	row     []int // by turn, its row in a period
	turns   []int // by row of a period, its turns
	busy    []int // by row, the cycles beside the turns, over the table and the plays of a loop
	first   int   // the rows of the table and of the first plays
	shifts  bool  // the plays begin at different rows of a period
	near    int   // the rows that a goal is for, from the first one
	most    int   // the most cycles of the rows behind them
	idle    int   // the longest row without a turn, of those that a goal is for
}

// rowTry is the columns as one parser writes them: the limits of the refills
// of each column, its turn, the cycles of its refills, those of all tokens, and
// those of the longest row.
type rowTry struct {
	c               *rowParser
	limits          [][]int
	turns           []int
	used            [][]int
	cycles, longest int
}

// turnsOf is the rows of the table. With fewer columns than rows in a period
// the first row has the last idle turn of the period before. With more some
// rows have two turns or more.
func (r *RowPacking) turnsOf(columns []*rowColumn) *rowTurns {
	s := &rowTurns{o: r.o, columns: columns, period: r.o.Refill / r.o.Width,
		row: make([]int, len(columns))}
	s.turns = make([]int, s.period)
	for turn := range s.row {
		s.row[turn] = turn * s.period / len(columns)
		if len(columns) < s.period {
			s.row[turn] = turn + 1
		}
		s.turns[s.row[turn]]++
	}
	s.first = PaddedLength(len(r.columns[0]), r.o.Unit) / r.o.Width
	s.busy = make([]int, s.first)
	copy(s.busy, r.o.Busy)
	if l := columns[0].loop; l != nil {
		loop, play := s.first-r.o.Loop/r.o.Width, (l.end-l.first)*r.o.Unit/r.o.Width
		same := play | s.period
		same &= -same // the rows that a play and a period are both a multiple of
		s.shifts = same < s.period
		s.first = l.end*r.o.Unit/r.o.Width + (rowPlays-1)*play
		rows := max(s.first, min(s.first+(s.period/same+1-rowPlays)*play, rowCounted))
		for len(s.busy) < rows {
			s.busy = append(s.busy, s.busy[len(s.busy)-loop])
		}
	}
	c := newRowParser(r.o, r.o.Ring)
	for n := range s.busy {
		row := n % s.period
		s.busy[n] += c.beside(n/s.period, row, s.turns[row])
	}
	s.goalFor(len(s.busy), never)
	return s
}

// goalFor makes the first near rows those that a goal is for, with the most
// cycles of the rows behind them.
func (s *rowTurns) goalFor(near, most int) {
	s.near, s.most, s.idle = near, most, 0
	for n, cycles := range s.busy[:near] {
		if s.turns[n%s.period] == 0 {
			s.idle = max(s.idle, cycles)
		}
	}
}

// shorten replaces the streams that are kept by those with the shortest
// longest row, of all rows and then of the first plays of a loop.
func (r *RowPacking) shorten(columns []*rowColumn, plans []*[2]rowPlan) {
	s := r.turnsOf(columns)
	size := len(r.kept.stream) + len(r.kept.stream)*r.o.Extra/1000
	from := s.rows(r.before, nil)
	s.exchange(from)
	best := s.shortest(from, plans, r.kept.longest, size)
	if best != nil {
		from = best
	}
	if s.first < len(s.busy) && from.longest <= r.kept.longest {
		s.goalFor(s.first, from.longest)
		s.count(from)
		if t := s.shortest(from, plans, from.longest, size); t != nil {
			best = t
		}
		s.goalFor(len(s.busy), never)
	}
	if best != nil {
		s.count(best)
		r.kept = best.packed()
	}
}

// shortest is the try with the shortest longest row, from one try on, or nil
// where all rows are as long as longest or the streams longer than size. Each
// round writes the columns for goals below the longest row so far, and the
// best of them is the start of the next round.
func (s *rowTurns) shortest(from *rowTry, plans []*[2]rowPlan, longest, size int) *rowTry {
	var best *rowTry
	keep := func(t *rowTry) {
		if t.longest < longest && len(t.c.stream) <= size {
			best, longest = t, t.longest
		}
	}
	keep(from)
	for i := 0; i < rowRounds && from.longest > s.idle; i++ {
		tries, before := make([]*rowTry, rowGoals), best
		onAll(rowGoals, func(i int) {
			goal := from.longest - max(1, from.longest*(i+1)*(i+1)/400)
			tries[i] = s.write(from, plans, goal)
			s.exchange(tries[i])
		})
		for _, t := range tries {
			keep(t)
		}
		if best == before {
			break
		}
		from = best
	}
	return best
}

// write writes the columns for a goal, with the turns of a try before.
func (s *rowTurns) write(from *rowTry, plans []*[2]rowPlan, goal int) *rowTry {
	c, limits := newRowParser(s.o, s.o.Ring), make([][]int, len(s.columns))
	for j, l := range s.columns {
		limits[j] = s.limits(from, j, goal)
		c.limits = limits[j]
		c.columnAt(from.turns[j]).writtenBelow(l, plans[j])
	}
	if s.o.Loop < 0 {
		c.goTo(0)
	}
	t := s.rows(c, from.turns)
	t.limits = limits
	return t
}

// limits is the most cycles of each refill of column j for a goal. The
// refills of a row share the cycles that it is above the goal or below it.
// Where the plays of a loop begin at different rows of a period, a limit of
// the try before is not raised again, unless that try is above it.
func (s *rowTurns) limits(t *rowTry, j, goal int) []int {
	l, used, refill := s.columns[j], t.used[j], s.o.Refill/s.o.Unit
	first, end := 0, l.end
	if l.loop != nil {
		first, end = l.loop.first, l.loop.end
	}
	limits := make([]int, end/refill+1)
	for i := range limits {
		limits[i] = never
		if s.shifts && t.limits != nil {
			limits[i] = max(t.limits[j][i], used[i])
		}
	}
	row := s.row[t.turns[j]]
	for i := 1; i < len(used); i++ {
		n := (i-1)*s.period + row
		if n >= len(s.busy) {
			break
		}
		all := 0
		for k, turn := range t.turns {
			if s.row[turn] == row {
				all += t.used[k][i]
			}
		}
		over := s.busy[n] + all - goal
		if n >= s.near {
			over = s.busy[n] + all - s.most
		}
		// a refill of a later play is one of the first, or parts of two
		unit := i * refill
		if l.loop != nil && unit+refill > end {
			unit = first + (unit-first)%(end-first)
		}
		a, b := unit/refill, (unit+refill-1)/refill
		if l.loop != nil && unit+refill > end {
			b = first / refill
		}
		if a == b {
			limits[a] = min(limits[a], used[a]-(over*used[i]+when(over > 0, all-1))/all)
		} else if over > 0 {
			limits[a] = min(limits[a], used[a]-(over+1)/2)
			limits[b] = min(limits[b], used[b]-(over+1)/2)
		}
	}
	return limits
}

// rows is the rows of the columns that a parser wrote, with the turn of each
// column, or nil for the columns in order.
func (s *rowTurns) rows(c *rowParser, turns []int) *rowTry {
	t := &rowTry{c: c, turns: slices.Clone(turns)}
	for j := len(turns); j < len(s.columns); j++ {
		t.turns = append(t.turns, j)
	}
	s.count(t)
	return t
}

// count counts the cycles of every refill, and of the longest row.
func (s *rowTurns) count(t *rowTry) {
	t.used, t.cycles, t.longest = make([][]int, len(s.columns)), 0, s.idle
	for j, l := range s.columns {
		used, cycles := t.c.columnAt(t.turns[j]).refills(l, j, (len(s.busy)-1)/s.period+2)
		t.used[j], t.cycles = used, t.cycles+cycles
	}
	owner := t.owner()
	for turn, j := range owner {
		t.longest = max(t.longest, s.longest(t, owner, turn, j))
	}
}

// owner is the column of each turn.
func (t *rowTry) owner() []int {
	owner := make([]int, len(t.turns))
	for j, turn := range t.turns {
		owner[turn] = j
	}
	return owner
}

// exchange exchanges the turns of columns as long as the longest row becomes
// shorter, where the options have Busy. The halves of a page differ in cycles,
// so with two rings a page it counts the rows again.
func (s *rowTurns) exchange(t *rowTry) {
	if s.o.Busy == nil {
		return
	}
	owner := t.owner()
	cycles := make([][]int, len(owner)) // by turn and column: of the longest row
	fill := func(turn int) {
		cycles[turn] = make([]int, len(owner))
		for j := range owner {
			cycles[turn][j] = s.longest(t, owner, turn, j)
		}
	}
	for turn := range owner {
		fill(turn)
	}
	for moved := true; moved; {
		start := 0
		for turn, j := range owner {
			if cycles[turn][j] > cycles[start][owner[start]] {
				start = turn
			}
		}
		t.longest = max(s.idle, cycles[start][owner[start]])
		row := s.row[start]
		moved = false
		for ; !moved && t.longest > s.idle && start < len(owner) && s.row[start] == row; start++ {
			moved = s.move(cycles, owner, start)
		}
		for turn, row := range s.row {
			if turn > 0 && s.row[turn-1] == row || turn+1 < len(owner) && s.row[turn+1] == row {
				fill(turn) // the row has another turn, whose column is another one
			}
		}
	}
	for turn, j := range owner {
		t.turns[j] = turn
	}
	if t.c.halves[0] != t.c.halves[1] {
		s.count(t)
	}
}

// move moves the column of turn start to another turn, the column of that one
// to a third, and so on up to the first turn, in as few steps as there are.
// Each of these rows is shorter than the row of turn start was. It reports
// whether there is such a way.
func (s *rowTurns) move(cycles [][]int, owner []int, start int) bool {
	from := make([]int, len(owner)) // the turn whose column moves to a turn, or -1
	for turn := range from {
		from[turn] = -1
	}
	seen := make([]bool, s.period) // by row, of which one column moves
	seen[s.row[start]] = true
	for queue := []int{start}; from[start] < 0; queue = queue[1:] {
		if len(queue) == 0 {
			return false
		}
		j := owner[queue[0]]
		for turn, row := range s.row {
			if (turn == start || !seen[row]) && cycles[turn][j] < cycles[start][owner[start]] {
				from[turn], seen[row] = queue[0], true
				queue = append(queue, turn)
			}
		}
	}
	turn, first := start, owner[start]
	for ; from[turn] != start; turn = from[turn] {
		owner[turn] = owner[from[turn]]
	}
	owner[turn] = first
	return true
}

// longest is the cycles of the longest of the rows of a turn that a goal is
// for, with column j in it, or rowAbove more than a row behind them that is too
// long. A row has the columns of its other turns too.
func (s *rowTurns) longest(t *rowTry, owner []int, turn, j int) int {
	columns := [][]int{t.used[j]}
	for other, column := range owner {
		if other != turn && s.row[other] == s.row[turn] {
			columns = append(columns, t.used[column])
		}
	}
	longest, behind := 0, 0
	for i, n := 1, s.row[turn]; n < len(s.busy); i, n = i+1, n+s.period {
		cycles := s.busy[n]
		for _, used := range columns {
			cycles += used[i]
		}
		if n < s.near {
			longest = max(longest, cycles)
		} else {
			behind = max(behind, cycles)
		}
	}
	if behind > s.most {
		return rowAbove + behind
	}
	return longest
}

// refills is the cycles of the first n refills of column j, and those of its
// tokens. A loop is played up to the last of these refills.
func (c *rowParser) refills(l *rowColumn, j, n int) (used []int, cycles int) {
	c.last = l.last
	r := &rowReplay{fresh: 1, used: &rowUsed{cycles: make([]int, 0, n+1)}}
	c.charge(r, c.readsFirst())
	which, end := c.tokensOf(j)
	for ; which < end && c.tokens[which].kind != rowSection; which++ {
		c.run(r, which, false)
	}
	for l.loop != nil && c.turnAt(r.q, r.fresh) < n {
		for k := which + 1; c.tokens[k].kind != rowSection; k++ {
			c.run(r, k, false)
		}
		c.charge(r, c.back()) // the go to
		if cycles == 0 {
			cycles = c.readsFirst() + r.cycles + c.back()
		}
	}
	for i := 0; l.loop == nil && i < n; i++ {
		cycles += r.used.cycles[i]
	}
	return r.used.cycles[:n], cycles
}
