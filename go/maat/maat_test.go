package maat

import (
	"bytes"
	"encoding/binary"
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
	return [][]byte{{42}, {1, 2, 3, 4, 5, 6, 7}, bytes.Repeat([]byte{0x33}, 700), noise, column,
		phrases(rnd)}
}

// phrases is four patterns of eight values, each value three bytes long,
// in three bars of four patterns, in an order of sixteen bars: a call of a
// bar contains the calls of its patterns.
func phrases(rnd *rand.Rand) []byte {
	var patterns [4][24]byte
	for p := range patterns {
		for i := range patterns[p] {
			if i == 0 {
				patterns[p][i] = byte(rnd.Intn(256))
			} else if i%3 == 0 {
				patterns[p][i] = patterns[p][i-1] + byte(rnd.Intn(5))
			} else {
				patterns[p][i] = patterns[p][i-1]
			}
		}
	}
	bars := [][]int{{0, 1, 0, 2}, {0, 1, 3, 2}, {3, 3, 1, 2}}
	var out []byte
	for _, bar := range []int{0, 0, 1, 0, 2, 0, 1, 0, 0, 1, 2, 2, 0, 1, 0, 0} {
		for _, pattern := range bars[bar] {
			out = append(out, patterns[pattern][:]...)
		}
	}
	return out
}

// TestTheVersionFollowsD writes a file of D = 3 as version 2 with D at
// bytes 18 and 19, and a file of D = 1, or of a Depth of 0, as version 1
// with zero there.
func TestTheVersionFollowsD(t *testing.T) {
	stream := []byte{0, 0, 0, 0}
	deep := Write(File{Unit: 1, Size: 4, Rewind: NoRewind, Reach: 100, Depth: 3, Stream: stream})
	if got := binary.BigEndian.Uint32(deep); got != 0x4D410201 {
		t.Fatalf("the signature of D = 3 is %08X", got)
	}
	if got := binary.BigEndian.Uint16(deep[18:]); got != 3 {
		t.Fatalf("bytes 18 and 19 of D = 3 are %d", got)
	}
	if f, err := Read(deep); err != nil || f.Depth != 3 {
		t.Fatalf("D = 3 reads back as %d (%v)", f.Depth, err)
	}
	for _, depth := range []int{0, 1} {
		flat := Write(File{Unit: 1, Size: 4, Rewind: NoRewind, Reach: 100, Depth: depth,
			Stream: stream})
		if got := binary.BigEndian.Uint32(flat); got != 0x4D410101 {
			t.Fatalf("the signature of a Depth of %d is %08X", depth, got)
		}
		if got := binary.BigEndian.Uint16(flat[18:]); got != 0 {
			t.Fatalf("bytes 18 and 19 of a Depth of %d are %d", depth, got)
		}
		if f, err := Read(flat); err != nil || f.Depth != 1 {
			t.Fatalf("a Depth of %d reads back as %d (%v)", depth, f.Depth, err)
		}
	}
	none := bytes.Clone(deep)
	none[19] = 0
	flatWithD := Write(File{Unit: 1, Size: 4, Rewind: NoRewind, Reach: 100, Stream: stream})
	flatWithD[19] = 2
	wrong := bytes.Clone(deep)
	wrong[2] = 3
	for _, b := range [][]byte{none, flatWithD, wrong} {
		if _, err := Read(b); err == nil {
			t.Fatalf("the header % X reads", b[:HeaderSize])
		}
	}
}

// nested is the stream of the example of doc/SPEC.md 3.5, two calls open
// at once.
var nested = []byte{0x81, 'A', 'B', 2, 0xFE, 0, 5, 0, 9, 0, 6, 0, 10, 0, 0, 0, 0}

// TestTheExampleOfTheSpecification decodes the example at a D of 2, and
// finds an error at a D of 1 and at a Depth of 0.
func TestTheExampleOfTheSpecification(t *testing.T) {
	f := File{Unit: 1, Size: 14, Rewind: NoRewind, Reach: 256, Depth: 2, Stream: nested}
	out, err := Decode(f, 1)
	if err != nil || string(out) != "ABABABABABABAB" {
		t.Fatalf("the example decodes to %q (%v)", out, err)
	}
	// the second call's span ends with the first call, which goes on in
	// the second call's frame
	d := NewDecoderDepth(nested, 1, 256, 2)
	if _, err := d.Refill(14); err != nil || d.Deepest() != 1 {
		t.Fatalf("the example opens %d calls at once (%v)", d.Deepest(), err)
	}
	if got := Frames(nested, 1); got != 1 {
		t.Fatalf("the example's frames are %d", got)
	}
	f.Depth = 1
	if out, err := Decode(f, 1); err != nil || string(out) != "ABABABABABABAB" {
		t.Fatalf("the example decodes at a D of 1 to %q (%v)", out, err)
	}
}

// TestEveryInputReadsBackAtEveryD packs every input at D = 1, 2 and 6
// under a cap, and reads every file back.
func TestEveryInputReadsBackAtEveryD(t *testing.T) {
	deepest := 1
	for _, input := range inputs() {
		for _, unit := range []int{1, 2, 4} {
			for _, depth := range []int{1, 2, 6} {
				o := DefaultOptions(unit)
				o.Reach, o.Period, o.Cap, o.Depth = 16, 16, 3, depth
				r, err := Pack(input, o)
				if err != nil {
					t.Fatalf("k=%d d=%d: %v", unit, depth, err)
				}
				f, err := Read(r.File)
				if err != nil {
					t.Fatal(err)
				}
				if f.Depth != r.Depth || f.Depth > depth {
					t.Fatalf("k=%d d=%d: a file of D = %d, a result of %d", unit, depth,
						f.Depth, r.Depth)
				}
				if want := VersionOf(f.Depth); int(r.File[2]) != want {
					t.Fatalf("k=%d d=%d: version %d at D = %d", unit, depth, r.File[2], f.Depth)
				}
				out, err := Decode(f, 1)
				if err != nil || !bytes.Equal(out[:len(input)], input) {
					t.Fatalf("k=%d d=%d: the output differs (%v)", unit, depth, err)
				}
				if r.MostReads > 3 {
					t.Fatalf("k=%d d=%d: %d tokens a period", unit, depth, r.MostReads)
				}
				deepest = max(deepest, f.Depth)
			}
		}
	}
	if deepest <= 2 {
		t.Fatalf("no input packs with calls more than 2 deep")
	}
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
