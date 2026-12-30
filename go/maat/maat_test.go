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

// TestTheVersionFollowsD writes a file of D = 3 as version 3 with D at
// bytes 18 and 19, a file of D = 1, or of a Depth of 0, as version 1 with
// zero there, and a file of version 3 and D = 1 with 1 there; version 2
// reads, and version 5 is an error.
func TestTheVersionFollowsD(t *testing.T) {
	stream := []byte{0, 0, 0, 0}
	deep := Write(File{Unit: 1, Size: 4, Rewind: NoRewind, Reach: 100, Depth: 3, Stream: stream})
	if got := binary.BigEndian.Uint32(deep); got != 0x4D410301 {
		t.Fatalf("the signature of D = 3 is %08X", got)
	}
	if got := binary.BigEndian.Uint16(deep[18:]); got != 3 {
		t.Fatalf("bytes 18 and 19 of D = 3 are %d", got)
	}
	if f, err := Read(deep); err != nil || f.Depth != 3 || f.Version != Version {
		t.Fatalf("D = 3 reads back as %d, version %d (%v)", f.Depth, f.Version, err)
	}
	folded := Write(File{Unit: 1, Size: 4, Rewind: NoRewind, Reach: 100, Depth: 1,
		Version: Version, Stream: stream})
	if f, err := Read(folded); err != nil || f.Depth != 1 || f.Version != Version ||
		binary.BigEndian.Uint16(folded[18:]) != 1 {
		t.Fatalf("version 3 at D = 1 reads back as %d, version %d (%v)", f.Depth,
			f.Version, err)
	}
	nest := bytes.Clone(deep)
	nest[2] = NestVersion
	if f, err := Read(nest); err != nil || f.Depth != 3 || f.Version != NestVersion {
		t.Fatalf("version 2 reads back as %d, version %d (%v)", f.Depth, f.Version, err)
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
	wrong[2] = 5
	for _, b := range [][]byte{none, flatWithD, wrong} {
		if _, err := Read(b); err == nil {
			t.Fatalf("the header % X reads", b[:HeaderSize])
		}
	}
}

// nested is the stream of the example of doc/SPEC.md 3.5, two calls open
// at once at version 2, and one at version 3.
var nested = []byte{0x81, 'A', 'B', 2, 0xFE, 0, 5, 0, 9, 0, 6, 0, 10, 0, 0, 0, 0}

// TestTheExampleOfTheSpecification decodes the example at version 2 and a D
// of 2, at version 3 and a D of 1, and finds an error at version 2 and a D
// of 1.
func TestTheExampleOfTheSpecification(t *testing.T) {
	want := "ABABABABABABAB"
	for _, c := range []struct{ version, depth, deepest int }{
		{NestVersion, 2, 2}, {Version, 1, 1}, {Version, 2, 1}} {
		f := File{Unit: 1, Size: 14, Rewind: NoRewind, Reach: 256, Depth: c.depth,
			Version: c.version, Stream: nested}
		if out, err := Decode(f, 1); err != nil || string(out) != want {
			t.Fatalf("version %d at D = %d decodes to %q (%v)", c.version, c.depth, out, err)
		}
		d := NewDecoderVersion(nested, 1, 256, c.depth, c.version)
		if _, err := d.Refill(14); err != nil || d.Deepest() != c.deepest {
			t.Fatalf("version %d opens %d calls at once (%v)", c.version, d.Deepest(), err)
		}
	}
	if got := frames(nested, 1); got != 1 {
		t.Fatalf("the example's frames are %d", got)
	}
	f := File{Unit: 1, Size: 14, Rewind: NoRewind, Reach: 256, Depth: 1,
		Version: NestVersion, Stream: nested}
	if _, err := Decode(f, 1); err == nil {
		t.Fatalf("the example decodes at version 2 and a D of 1")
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
				if want := versionOf(f.Depth); int(r.File[2]) != want {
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
			for _, reach := range []int{16, 64, reachMost(unit)} {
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
	for n1 := 1; n1 <= min(runMostAt(unit), n-at); n1++ {
		best = min(best, runHead(unit)+n1*unit+least(input, at+n1, next(at+n1), unit, reach, period, cap))
	}
	for offset := 1; offset <= min(reach, at); offset++ {
		for l := 0; at+l < n && l < matchMost && input[at+l] == input[at+l-offset]; {
			l++
			cost := 4
			if unit == 1 && offset == 1 && l <= shortRunMost {
				cost = 1
			} else if offset <= nearMost {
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

// TestTheWeightReadsBack packs every input for the cycles of
// 68k/MAAT_fast.S at several weights, with and without the limits of the
// jump form and a ring that is not a multiple of the refill, and at version
// 4, which is the jump form with or without the limits; Pack reads every
// file back. A weight of 0 writes the stream of the options without these
// fields.
//
// Across the inputs, version 4 writes a repeat and a literal match.
func TestTheWeightReadsBack(t *testing.T) {
	var repeats, literalMatches int
	for _, input := range inputs() {
		n := (len(input) + 1) / 2
		for _, loop := range []int{-1, 0, n / 2} {
			o := DefaultOptions(2)
			o.Loop = loop
			plain, err := Pack(input, o)
			if err != nil {
				t.Fatal(err)
			}
			o.Refill, o.Ring = 15, 128
			same, err := Pack(input, o)
			if err != nil || !bytes.Equal(same.File, plain.File) {
				t.Fatalf("r=%d: a weight of 0 changed the stream (%v)", loop, err)
			}
			for _, weight := range []int{0, 8, 32} {
				for _, c := range []struct {
					version int
					limits  bool
				}{{0, false}, {0, true}, {JumpVersion, true}, {JumpVersion, false}} {
					version := c.version
					o.Weight, o.Near, o.Longest, o.LongestRun, o.Version = weight, 0, 0, 0, version
					if c.limits {
						o.Near, o.Longest, o.LongestRun = 127, 63, 127
					}
					r, err := Pack(input, o)
					if err != nil {
						t.Fatalf("w=%d v=%d r=%d: %v", weight, version, loop, err)
					}
					if (c.limits || version == JumpVersion) &&
						!jumpForm(r.File[HeaderSize:], version) {
						t.Fatalf("w=%d v=%d r=%d: a token outside the jump form",
							weight, version, loop)
					}
					if version == JumpVersion {
						if r.File[2] != JumpVersion {
							t.Fatalf("w=%d r=%d: version %d", weight, loop, r.File[2])
						}
						repeats += count(r.File[HeaderSize:], true)
						literalMatches += count(r.File[HeaderSize:], false)
					}
				}
			}
		}
	}
	if repeats == 0 || literalMatches == 0 {
		t.Fatalf("version 4 wrote %d repeats and %d literal matches", repeats, literalMatches)
	}
}

// count is the repeats, or the literal matches, of a stream of version 4.
func count(stream []byte, repeats bool) int {
	n := 0
	for p := 0; p < len(stream); {
		c, b := int(stream[p]), int(stream[p+1])
		switch {
		case c == 1:
			p += 2 + 256 - b
		case c == 0 || c < 0x80 || b == 0:
			if !repeats && c > 0 && c < 0x80 {
				n++
			}
			p += 4
		default:
			if repeats && b == 1 {
				n++
			}
			p += 2
		}
	}
	return n
}

// jumpForm reports whether every token of a stream at k = 2 is inside the
// jump form of 68k/MAAT_fast.S. At version 3: a match or copy of at most 63
// units, a literal run of at most 127 units, and a one-byte offset of at
// most 127 units. At version 4, the stream is the jump form: every control
// byte and one-byte offset is even, but for the $01 of a literal run and
// the $01 of a repeat.
func jumpForm(stream []byte, version int) bool {
	if version == JumpVersion {
		for p := 0; p < len(stream); {
			c, b := int(stream[p]), int(stream[p+1])
			switch {
			case c == 0:
				p += 4
			case c == 1 && b > 0 && b%2 == 0:
				p += 2 + 256 - b
			case c%2 != 0 || c == 0x80 || (c < 0x80 && b == 0) || (b%2 != 0 && (c < 0x80 || b != 1)):
				return false
			case c < 0x80 || b == 0:
				p += 4
			default:
				p += 2
			}
		}
		return true
	}
	for p := 0; p < len(stream); {
		c := int(stream[p])
		switch {
		case c == 0x80:
			if stream[p+1] > 127 {
				return false
			}
			p += 2 + 2*int(stream[p+1])
		case c > 0x80:
			return false
		case c == 0:
			p += 4
		case c > 63:
			return false
		case stream[p+1] == 0:
			p += 4
		case 256-int(stream[p+1]) > 127:
			return false
		default:
			p += 2
		}
	}
	return true
}

// TestPassesKeepTheCheapest packs every input in one pass and in four, at a
// reach of 128 units as through a ring, at versions 3 and 4 and at weights
// of 0 and 32. Each reads back, and at a weight of 0 four passes write at
// most the bytes of one. Across the inputs, four passes write fewer bytes
// than one at least once.
func TestPassesKeepTheCheapest(t *testing.T) {
	fewer := 0
	for _, input := range inputs() {
		n := (len(input) + 1) / 2
		for _, loop := range []int{-1, 0, n / 2} {
			for _, version := range []int{0, JumpVersion} {
				for _, weight := range []int{0, 32} {
					o := DefaultOptions(2)
					o.Reach, o.Loop, o.Version = 128, loop, version
					o.Weight, o.Refill, o.Ring = weight, 15, 128
					one, err := Pack(input, o)
					if err != nil {
						t.Fatalf("v=%d w=%d r=%d: %v", version, weight, loop, err)
					}
					o.Passes = 4
					four, err := Pack(input, o)
					if err != nil {
						t.Fatalf("v=%d w=%d r=%d, four passes: %v", version, weight, loop, err)
					}
					if weight == 0 && four.Stream > one.Stream {
						t.Fatalf("v=%d r=%d: four passes wrote %d bytes, one %d",
							version, loop, four.Stream, one.Stream)
					}
					if four.Stream < one.Stream {
						fewer++
					}
				}
			}
		}
	}
	if fewer == 0 {
		t.Fatal("four passes never wrote fewer bytes than one")
	}
}

// TestVersion4AtEveryUnit packs every input at version 4 at k = 1, 2 and
// 4, through a ring of 256 bytes, at weights of 0 and 32, in one pass and
// in four, and decodes it. Every token is inside the jump form of its k.
// Across the inputs, each k writes a repeat, a literal match and a literal
// run.
func TestVersion4AtEveryUnit(t *testing.T) {
	for _, unit := range []int{1, 2, 4} {
		var kinds [3]int
		for _, input := range inputs() {
			n := (len(input) + unit - 1) / unit
			for _, loop := range []int{-1, 0, n / 2} {
				for _, weight := range []int{0, 32} {
					for _, passes := range []int{1, 4} {
						o := DefaultOptions(unit)
						o.Reach, o.Loop, o.Version, o.Passes = 256/unit, loop, JumpVersion, passes
						o.Weight, o.Refill, o.Ring = weight, 16, 256/unit
						r, err := Pack(input, o)
						if err != nil {
							t.Fatalf("k=%d w=%d r=%d p=%d: %v", unit, weight, loop, passes, err)
						}
						f, err := Read(r.File)
						if err != nil {
							t.Fatal(err)
						}
						out, err := Decode(f, 1)
						if err != nil || !bytes.Equal(out[:len(input)], input) {
							t.Fatalf("k=%d w=%d r=%d p=%d: the output differs (%v)",
								unit, weight, loop, passes, err)
						}
						got, ok := jumpKinds(r.File[HeaderSize:], unit)
						if !ok {
							t.Fatalf("k=%d w=%d r=%d p=%d: a token outside the jump form",
								unit, weight, loop, passes)
						}
						for i := range kinds {
							kinds[i] += got[i]
						}
					}
				}
			}
		}
		if kinds[0] == 0 || kinds[1] == 0 || kinds[2] == 0 {
			t.Fatalf("k=%d: %d repeats, %d literal matches and %d literal runs",
				unit, kinds[0], kinds[1], kinds[2])
		}
	}
}

// TestJumpOptions packs every input with JumpOptions at k = 1, 2 and 4,
// through rings of 256 and 120 bytes in refills of the most units of a
// call, and of one unit, and decodes it: version 4, every token inside the
// jump form. A ring or a refill outside the limits of the decoder is an
// error.
func TestJumpOptions(t *testing.T) {
	for _, unit := range []int{1, 2, 4} {
		for _, ring := range []int{256, 120} {
			for _, refill := range []int{JumpBudgetMost(unit), 1} {
				o, err := JumpOptions(unit, ring, refill)
				if err != nil {
					t.Fatal(err)
				}
				for _, input := range inputs()[:4] {
					r, err := Pack(input, o)
					if err != nil {
						t.Fatalf("k=%d ring %d refill %d: %v", unit, ring, refill, err)
					}
					f, err := Read(r.File)
					if err != nil || f.Version != JumpVersion || f.Reach*unit != ring {
						t.Fatalf("k=%d ring %d: version %d, reach %d (%v)", unit, ring,
							f.Version, f.Reach, err)
					}
					out, err := Decode(f, 1)
					if err != nil || !bytes.Equal(out[:len(input)], input) {
						t.Fatalf("k=%d ring %d refill %d: the output differs (%v)",
							unit, ring, refill, err)
					}
					if _, ok := jumpKinds(r.File[HeaderSize:], unit); !ok {
						t.Fatalf("k=%d ring %d: a token outside the jump form", unit, ring)
					}
				}
			}
		}
		for _, bad := range [][2]int{{258, 1}, {unit - 1, 1}, {256, 0},
			{256, JumpBudgetMost(unit) + 1}} {
			if _, err := JumpOptions(unit, bad[0], bad[1]); err == nil {
				t.Fatalf("k=%d: a ring of %d and a refill of %d", unit, bad[0], bad[1])
			}
		}
	}
	if _, err := JumpOptions(3, 120, 1); err == nil {
		t.Fatal("a unit size of 3")
	}
	if _, err := JumpOptions(4, 122, 1); err == nil {
		t.Fatal("a ring of 122 bytes at k = 4")
	}
}

// jumpKinds reports the repeats, literal matches and literal runs of a
// stream of version 4 at unit size unit, and whether every token is inside
// the jump form of that unit size: a control byte of a match, copy or
// repeat 256 - 2n, a one-byte offset a multiple of unit bytes, and at k = 1
// a repeat and a literal run of one byte.
func jumpKinds(stream []byte, unit int) (kinds [3]int, ok bool) {
	codes := jumpAt(unit)
	for p := 0; p < len(stream); {
		c := int(stream[p])
		switch {
		case c == 0:
			p += 4
		case c%2 != 0 && c < 0x80 && codes.repeats > 0:
			if j := (c + 1) / 2; j <= codes.repeats {
				kinds[0]++
				p++
			} else {
				kinds[2]++
				p += 1 + (j-codes.repeats)*unit
			}
		case c == 1:
			b := int(stream[p+1])
			if b == 0 || b%2 != 0 {
				return kinds, false
			}
			kinds[2]++
			p += 2 + (256-b)/2*unit
		case c%2 != 0 || c == 0x80:
			return kinds, false
		case c < 0x80:
			if b := int(stream[p+1]); b < 2 || (256-b)%unit != 0 {
				return kinds, false
			}
			kinds[1]++
			p += 2 + unit
		default:
			switch b := int(stream[p+1]); {
			case b == 0:
				p += 4
			case b == 1 && codes.repeats == 0:
				kinds[0]++
				p += 2
			case b == 1 || (256-b)%unit != 0:
				return kinds, false
			default:
				p += 2
			}
		}
	}
	return kinds, true
}
