package maat

import (
	"bytes"
	"fmt"
)

// D of DefaultOptions, and the latest tokens a call is tried at.
const (
	Depth      = 6  // D of DefaultOptions
	parseTries = 64 // the tokens a call is tried at, where D is above 1
	flatTries  = 16 // the tokens a call is tried at, where D is 1
)

// Options is how a stream is packed: the unit size, the reach in units,
// the period and the cap (both 0 for none), the loop point in units or
// -1, whether copies and calls are written, and Depth, the most calls open
// at once. D of the file is the most frames open at once, Depth at most. A
// Depth of 0 is 1.
//
// Near is the furthest offset of the one-byte form in units, 255
// where it is 0. Longest is the longest match or copy in units, 127 where
// it is 0, and LongestRun the longest literal run in units, 64 at k = 1
// and 255 at k = 2 or 4 where it is 0. At k = 2 a Near of 127, a Longest of 63
// and a LongestRun of 127 keep every token inside the jump form that
// doc/SPEC.md 3.9 defines. Weight above 0 parses for the cycles of
// 68k/MAAT_fast.S as well as the bytes, at Weight cycles a byte, for
// refills of Refill units through a ring of Ring units: a match whose
// source is behind the ring's first byte, and where the ring is not a
// multiple of the refill, a cut at the ring's end. A Ring of 0 leaves both
// out. A Weight of 0 parses for bytes alone, and the stream is the same as
// without these fields.
//
// Version 4 writes a file of version 4: the jump form of doc/SPEC.md 3.9,
// with the repeat and the literal match. It caps Near at 254 bytes,
// 254/Unit units, Longest at 63 units and LongestRun at 127, or
// 16 at k = 1, and a LongestRun of 0 is that cap. A Version of 0 writes
// version 1 or 3, as D sets.
//
// Passes above 1 parses up to Passes times. Each pass after the first
// plans with the calls the pass before found at each unit, and Pack keeps
// the pass whose tokens cost the least: the fewest bytes at a Weight of 0.
// A parse under the cap, or without calls, is one pass, and so is a Passes
// of 0 or 1.
type Options struct {
	Unit, Reach, Period, Cap, Loop int
	Calls, Copies                  bool
	Depth                          int
	Near, Longest, LongestRun      int
	Weight, Refill, Ring           int
	Version, Passes                int
}

// DefaultOptions is the widest reach, without a cap or a loop, D = 6.
func DefaultOptions(unit int) Options {
	return Options{Unit: unit, Reach: reachMost(unit), Loop: -1, Calls: true, Copies: true,
		Depth: Depth}
}

// The weight and the passes of JumpOptions: the sum of the changes of
// bytes and cycles a tune is the least from a weight of 128 to 256, and
// four passes write the bytes of nine (proto/README.md).
const (
	jumpWeight = 128
	jumpPasses = 4
)

// JumpOptions is the options of version 4 for 68k/MAAT_fast.S at unit
// size unit, through a ring of ring bytes, refilled refill units at a
// time: a reach of the ring, the parse weighed at 128 cycles a byte
// in 4 passes, D = 6, without a cap or a loop. The ring is a
// multiple of the unit size, at most 256 bytes, and the refill is 1 to the
// budget of a call of the decoder, 32 units at k = 1 and 16 at k = 2 or 4.
func JumpOptions(unit, ring, refill int) (Options, error) {
	if problem := CheckUnit(unit); problem != "" {
		return Options{}, fmt.Errorf("%s", problem)
	}
	if ring < unit || ring > 256 || ring%unit != 0 {
		return Options{}, fmt.Errorf("a ring of %d bytes is not a multiple of %d up to 256",
			ring, unit)
	}
	if budget := JumpBudgetMost(unit); refill < 1 || refill > budget {
		return Options{}, fmt.Errorf("a refill of %d units is not 1..%d", refill, budget)
	}
	o := DefaultOptions(unit)
	o.Reach, o.Version, o.Passes = ring/unit, JumpVersion, jumpPasses
	o.Weight, o.Refill, o.Ring = jumpWeight, refill, ring/unit
	return o, nil
}

// JumpBudgetMost is the most units a call of 68k/MAAT_fast.S writes at
// unit size unit: the moves of its ladders, MAAT_RUNG.
func JumpBudgetMost(unit int) int {
	if unit == 1 {
		return 32
	}
	return 16
}

// Result is a packed file and its figures, as MaatPacker.Result: Depth is
// D of the file.
type Result struct {
	File                       []byte
	Unit, Size, Stream, Tokens int
	Copies, Calls, Depth       int
	LoopUnits, Rewind          int
	MostReads                  int
}

// tableMost is the most entries of the table for a parse under a cap, which
// has one for each unit and number of tokens. It is 2 GB in this tree.
const tableMost = 1 << 27

// Pack packs data, reads the file back, and returns it.
func Pack(data []byte, o Options) (Result, error) {
	unit := o.Unit
	if problem := CheckUnit(unit); problem != "" {
		return Result{}, fmt.Errorf("%s", problem)
	}
	if len(data) == 0 {
		return Result{}, fmt.Errorf("an empty input")
	}
	if o.Reach < 1 || o.Reach > reachMost(unit) {
		return Result{}, fmt.Errorf("a reach of %d is not 1..%d units", o.Reach, reachMost(unit))
	}
	if (o.Period == 0) != (o.Cap == 0) || o.Period < 0 || o.Period > 65535 ||
		o.Cap < 0 || o.Cap > 65535 {
		return Result{}, fmt.Errorf("a period of %d units with a cap of %d", o.Period, o.Cap)
	}
	if o.Depth < 0 || o.Depth > DepthMost {
		return Result{}, fmt.Errorf("a D of %d is not 1..%d", o.Depth, DepthMost)
	}
	if o.Near < 0 || o.Near > nearMost {
		return Result{}, fmt.Errorf("a one-byte reach of %d is not 0..%d", o.Near, nearMost)
	}
	runMost := runMostAt(unit)
	if o.Version == JumpVersion {
		runMost = max(runMost, jumpRunMost)
	}
	if o.Longest < 0 || o.Longest > matchMost || o.LongestRun < 0 || o.LongestRun > runMost {
		return Result{}, fmt.Errorf("a longest match of %d and run of %d units", o.Longest, o.LongestRun)
	}
	if o.Weight < 0 || o.Refill < 0 || o.Ring < 0 || (o.Weight > 0 && o.Refill == 0) {
		return Result{}, fmt.Errorf("a weight of %d for refills of %d units through %d",
			o.Weight, o.Refill, o.Ring)
	}
	if o.Version != 0 && o.Version != JumpVersion {
		return Result{}, fmt.Errorf("a version of %d", o.Version)
	}
	if o.Passes < 0 {
		return Result{}, fmt.Errorf("%d passes", o.Passes)
	}
	o.Depth = max(o.Depth, 1)
	units := split(data, unit)
	n := len(units)
	if o.Loop >= n {
		return Result{}, fmt.Errorf("the loop point %d is not a unit of the input, which is %d units",
			o.Loop, n)
	}
	if o.Cap > 0 {
		// The program without the cap is the fewest bytes of any parse, so
		// where its stream keeps the cap it is the fewest under it (R2.5),
		// and the program under the cap, whose work grows with the cap, is
		// left out.
		free, err := parse(data, units, o, false)
		if err != nil {
			return Result{}, err
		}
		if free.MostReads <= o.Cap {
			return free, nil
		}
		if entries := int64(o.Cap+1) * int64(n+1); entries > tableMost {
			return Result{}, fmt.Errorf("a cap of %d tokens over %d units is a table of %d"+
				" entries, more than %d", o.Cap, n, entries, tableMost)
		}
	}
	return parse(data, units, o, true)
}

// parse parses and writes units, by the program under the cap where capped
// is set and by the program without it otherwise; the file records the
// period and the cap of o either way.
func parse(data []byte, units []uint32, o Options, capped bool) (Result, error) {
	passes := max(o.Passes, 1)
	if (capped && o.Cap > 0) || !o.Calls {
		passes = 1
	}
	var kept Result
	var edges map[int][]edge
	least := 0
	for pass := 0; pass < passes; pass++ {
		result, total, found, err := parseOnce(data, units, o, capped, edges, pass+1 < passes)
		if err == errTooDeep {
			if pass == 0 {
				// Where the stream would go on more than backMost bytes past
				// the span of a call that is the last token of a span, it is
				// packed again without calls inside calls.
				o.Depth = 1
				return parse(data, units, o, capped)
			}
			edges = found
			continue
		}
		if err != nil {
			return Result{}, err
		}
		if kept.File == nil || total < least {
			kept, least = result, total
		}
		edges = found
	}
	return kept, nil
}

// errTooDeep is a stream that goes on more than backMost bytes past the span
// of a call that is the last token of a span.
var errTooDeep = fmt.Errorf("a stream too far past the span of a call")

// parseOnce is one pass of parse, planned with edges, the calls the pass
// before found at each unit. It returns the price of the tokens, and where
// record is set, the calls this pass finds at each unit.
func parseOnce(data []byte, units []uint32, o Options, capped bool,
	edges map[int][]edge, record bool) (Result, int, map[int][]edge, error) {
	unit := o.Unit
	n := len(units)
	period, cap := 0, 0
	if capped {
		period, cap = o.Period, o.Cap
	}
	tries := flatTries
	if o.Depth > 1 {
		tries = parseTries
	}
	near, longest, longestRun := o.Near, o.Longest, o.LongestRun
	if near == 0 {
		near = nearMost
	}
	if longest == 0 {
		longest = matchMost
	}
	if longestRun == 0 {
		longestRun = runMostAt(unit)
		if o.Version == JumpVersion {
			longestRun = jumpRunMost
		}
	}
	if o.Version == JumpVersion {
		near, longest = min(near, jumpNearMost(unit)), min(longest, jumpMost)
		longestRun = min(longestRun, jumpAt(unit).runMost())
	}
	from, loop := -1, 0
	if o.Loop >= 0 && n-o.Loop > o.Reach {
		from, loop = o.Loop, n-o.Loop
	}
	r := newParser(units, parseOptions{unit, o.Reach, period, cap, o.Calls, o.Copies,
		o.Depth, tries, near, longest, longestRun, o.Weight, o.Refill, o.Ring, from, loop,
		o.Version == JumpVersion, jumpCodes{}, tokenCycles{}})
	r.edges, r.record = edges, record
	if record {
		r.found = map[int][]edge{}
	}
	levels := 1
	if cap > 0 {
		levels = cap + 1
	}
	loopUnits, rewind := 0, -1
	switch {
	case o.Loop < 0:
		if _, err := r.write(r.plan(0, n, make([]int, levels)), 0, false); err != nil {
			return Result{}, 0, nil, err
		}
		r.tail(streamToken{Kind: endKind})
	case n-o.Loop <= o.Reach:
		terminal := make([]int, levels)
		if cap > 0 {
			terminal[cap] = inf
		}
		loopUnits = n - o.Loop
		if _, err := r.write(r.plan(0, n, terminal), 0, false); err != nil {
			return Result{}, 0, nil, err
		}
		r.tail(streamToken{Kind: loopKind, Value: loopUnits})
	default:
		rewind = o.Loop
		tail := r.plan(o.Loop, n, make([]int, levels))
		begun := 0
		if o.Loop > 0 {
			terminal := make([]int, levels)
			for t := range levels {
				terminal[t] = tail.value(t)
			}
			// from version 2 on no call is open at the rewind point
			closed := o.Depth > 1 || o.Version == JumpVersion
			var err error
			if begun, err = r.write(r.plan(0, o.Loop, terminal), 0, closed); err != nil {
				return Result{}, 0, nil, err
			}
		}
		if _, err := r.write(tail, begun, false); err != nil {
			return Result{}, 0, nil, err
		}
		r.tail(streamToken{Kind: endKind})
	}
	stream := r.stream.Bytes()
	rewindBytes := NoRewind
	if rewind >= 0 {
		rewindBytes = rewind * unit
	}
	// A stream whose spans contain calls is of version 3, and D is the most
	// frames open at once.
	version, depth := FlatVersion, 1
	if r.deepest > 1 {
		frames, furthest := folds(stream, unit, o.Version == JumpVersion)
		if furthest > backMost {
			return Result{}, 0, r.found, errTooDeep
		}
		version, depth = Version, max(1, frames)
	}
	if o.Version == JumpVersion {
		version = JumpVersion
	}
	f := File{unit, n * unit, rewindBytes, o.Reach, o.Period, o.Cap, depth, version, stream}
	padded := make([]byte, n*unit)
	copy(padded, data)
	most, err := check(f, padded, loopUnits, rewind)
	if err != nil {
		return Result{}, 0, nil, err
	}
	if capped && most > o.Cap {
		return Result{}, 0, nil, fmt.Errorf("a refill read %d tokens under a cap of %d", most, o.Cap)
	}
	return Result{Write(f), unit, n * unit, len(stream), len(r.tokens), r.copies, r.calls,
		depth, loopUnits, rewind, most}, r.total, r.found, nil
}

// check reads a file back: three passes against the input, and the first
// pass a period at a time. It returns the most tokens a refill read, or 0
// without a cap.
func check(f File, padded []byte, loopUnits, rewind int) (int, error) {
	unit := f.Unit
	loops := loopUnits > 0 || rewind >= 0
	passes := 1
	if loops {
		passes = 3
	}
	played, err := Decode(f, passes)
	if err != nil {
		return 0, err
	}
	loopBytes := 0
	if loopUnits > 0 {
		loopBytes = loopUnits * unit
	} else if rewind >= 0 {
		loopBytes = len(padded) - rewind*unit
	}
	expected := append([]byte(nil), padded...)
	for range 2 * min(loopBytes, 1) {
		expected = append(expected, padded[len(padded)-loopBytes:]...)
	}
	if !bytes.Equal(played, expected) {
		return 0, fmt.Errorf("the stream does not read back as the input")
	}
	if f.Cap == 0 {
		return 0, nil
	}
	d := NewDecoderVersion(f.Stream, unit, f.Reach*unit, f.D(), f.FormatVersion())
	most := 0
	for at := 0; at < f.Size/unit; at += f.Period {
		// the refill in which a pass ends reads the loop token too
		budget := f.Period
		if loopUnits == 0 {
			budget = min(budget, f.Size/unit-at)
		}
		if _, err := d.Refill(budget); err != nil {
			return 0, err
		}
		most = max(most, d.Reads())
	}
	return most, nil
}
