package maat

import (
	"bytes"
	"math/rand"
	"testing"
)

func inputs() [][]byte {
	rnd := rand.New(rand.NewSource(11))
	noise := make([]byte, 900)
	rnd.Read(noise)
	column := make([]byte, 2500)
	for i := range column {
		column[i] = byte([]int{0, 7, 7, 12, 3}[(i/11)%5] + (i/300)%4)
	}
	return [][]byte{{42}, {1, 2, 3, 4, 5, 6, 7}, bytes.Repeat([]byte{0x33}, 700), noise, column}
}

// TestEveryInputReadsBack packs every input at every unit, reach, cap and
// loop; Pack reads every file back before it returns it.
func TestEveryInputReadsBack(t *testing.T) {
	for _, input := range inputs() {
		for _, unit := range []int{1, 2, 4} {
			n := (len(input) + unit - 1) / unit
			for _, reach := range []int{16, 64, ReachMost(unit)} {
				for _, cap := range []int{0, 3} {
					for _, loop := range []int{-1, 0, n / 2} {
						o := DefaultOptions(unit)
						o.Reach, o.Loop = reach, loop
						if cap > 0 {
							o.Period, o.Cap = 16, cap
						}
						r, err := Pack(input, o)
						if err != nil {
							t.Fatalf("k=%d m=%d t=%d r=%d: %v", unit, reach, cap, loop, err)
						}
						f, err := Read(r.File)
						if err != nil {
							t.Fatal(err)
						}
						out, err := Decode(f, 1)
						if err != nil || !bytes.Equal(out[:len(input)], input) {
							t.Fatalf("k=%d m=%d: the output differs (%v)", unit, reach, err)
						}
					}
				}
			}
		}
	}
}

// least is the fewest bytes of every parse of input from at on.
func least(input []uint32, at, begun, unit, reach, period, cap int) int {
	n := len(input)
	if at == n {
		return 0
	}
	if cap > 0 && begun == cap {
		return inf
	}
	edge := int(^uint32(0) >> 1)
	if cap > 0 {
		edge = (at/period + 1) * period
	}
	next := func(q int) int {
		if q < edge {
			return begun + 1
		}
		return 0
	}
	best := inf
	for n1 := 1; n1 <= min(RunMostAt(unit), n-at); n1++ {
		best = min(best, RunHead(unit)+n1*unit+least(input, at+n1, next(at+n1), unit, reach, period, cap))
	}
	for offset := 1; offset <= min(reach, at); offset++ {
		for l := 0; at+l < n && l < MatchMost && input[at+l] == input[at+l-offset]; {
			l++
			cost := 4
			if unit == 1 && offset == 1 && l <= RunMost {
				cost = 1
			} else if offset <= NearMost {
				cost = 2
			}
			best = min(best, cost+least(input, at+l, next(at+l), unit, reach, period, cap))
		}
	}
	return best
}

// TestTheProgramFindsTheFewestBytes checks the plain parse against every
// parse of short inputs.
func TestTheProgramFindsTheFewestBytes(t *testing.T) {
	rnd := rand.New(rand.NewSource(3))
	for round := range 60 {
		unit := []int{1, 2, 4}[round%3]
		n := 4 + rnd.Intn(7)
		units := make([]uint32, n)
		data := make([]byte, 0, n*unit)
		for i := range units {
			units[i] = uint32(rnd.Intn(3))
			for b := unit - 1; b >= 0; b-- {
				data = append(data, byte(units[i]>>(8*uint(b))))
			}
		}
		cap, period, reach := 0, 4, 1+rnd.Intn(5)
		if round%2 == 1 {
			cap = 2
		}
		o := Options{Unit: unit, Reach: reach, Loop: -1}
		if cap > 0 {
			o.Period, o.Cap = period, cap
		}
		r, err := Pack(data, o)
		if err != nil {
			t.Fatal(err)
		}
		if want := least(units, 0, 0, unit, reach, period, cap) + 4; r.Stream != want {
			t.Fatalf("round %d: %d bytes, the fewest are %d", round, r.Stream, want)
		}
	}
}
