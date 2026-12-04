package maat

import (
	"bytes"
	"fmt"
)

// Options is how a stream is packed: the unit size, the reach in units,
// the period and the cap (both 0 for none), the loop point in units or
// -1, and whether copies and calls are written.
type Options struct {
	Unit, Reach, Period, Cap, Loop int
	Calls, Copies                  bool
}

// DefaultOptions is the widest reach, without a cap or a loop.
func DefaultOptions(unit int) Options {
	return Options{Unit: unit, Reach: ReachMost(unit), Loop: -1, Calls: true, Copies: true}
}

// Result is a packed file and its figures, as MaatPacker.Result.
type Result struct {
	File                             []byte
	Unit, Size, Stream, Tokens       int
	Copies, Calls, LoopUnits, Rewind int
	MostReads                        int
}

// Pack packs data, reads the file back, and returns it.
func Pack(data []byte, o Options) (Result, error) {
	unit := o.Unit
	if problem := CheckUnit(unit); problem != "" {
		return Result{}, fmt.Errorf("%s", problem)
	}
	if len(data) == 0 {
		return Result{}, fmt.Errorf("an empty input")
	}
	if o.Reach < 1 || o.Reach > ReachMost(unit) {
		return Result{}, fmt.Errorf("a reach of %d is not 1..%d units", o.Reach, ReachMost(unit))
	}
	if (o.Period == 0) != (o.Cap == 0) || o.Period < 0 || o.Period > 65535 ||
		o.Cap < 0 || o.Cap > 65535 {
		return Result{}, fmt.Errorf("a period of %d units with a cap of %d", o.Period, o.Cap)
	}
	units := Split(data, unit)
	n := len(units)
	if o.Loop >= n {
		return Result{}, fmt.Errorf("the loop point %d is not a unit of the input, which is %d units",
			o.Loop, n)
	}
	r := newParser(units, parseOptions{unit, o.Reach, o.Period, o.Cap, o.Calls, o.Copies})
	levels := 1
	if o.Cap > 0 {
		levels = o.Cap + 1
	}
	loopUnits, rewind := 0, -1
	switch {
	case o.Loop < 0:
		if _, err := r.write(r.plan(0, n, make([]int, levels)), 0); err != nil {
			return Result{}, err
		}
		r.tail(Token{Kind: End})
	case n-o.Loop <= o.Reach:
		terminal := make([]int, levels)
		if o.Cap > 0 {
			terminal[o.Cap] = inf
		}
		loopUnits = n - o.Loop
		if _, err := r.write(r.plan(0, n, terminal), 0); err != nil {
			return Result{}, err
		}
		r.tail(Token{Kind: Loop, Value: loopUnits})
	default:
		rewind = o.Loop
		tail := r.plan(o.Loop, n, make([]int, levels))
		begun := 0
		if o.Loop > 0 {
			terminal := make([]int, levels)
			for t := range levels {
				terminal[t] = tail.value(t)
			}
			var err error
			if begun, err = r.write(r.plan(0, o.Loop, terminal), 0); err != nil {
				return Result{}, err
			}
		}
		if _, err := r.write(tail, begun); err != nil {
			return Result{}, err
		}
		r.tail(Token{Kind: End})
	}
	stream := r.stream.Bytes()
	rewindBytes := NoRewind
	if rewind >= 0 {
		rewindBytes = rewind * unit
	}
	f := File{unit, n * unit, rewindBytes, o.Reach, o.Period, o.Cap, stream}
	padded := make([]byte, n*unit)
	copy(padded, data)
	most, err := check(f, padded, loopUnits, rewind)
	if err != nil {
		return Result{}, err
	}
	return Result{Write(f), unit, n * unit, len(stream), len(r.tokens), r.copies, r.calls,
		loopUnits, rewind, most}, nil
}

// check reads a file back: three passes against the input, and the first
// pass a period at a time against the cap.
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
	d := NewDecoder(f.Stream, unit, f.Reach*unit)
	most := 0
	for at := 0; at < f.Size/unit; at += f.Period {
		if _, err := d.Refill(min(f.Period, f.Size/unit-at)); err != nil {
			return 0, err
		}
		most = max(most, d.Reads())
	}
	if most > f.Cap {
		return 0, fmt.Errorf("a refill read %d tokens under a cap of %d", most, f.Cap)
	}
	return most, nil
}
