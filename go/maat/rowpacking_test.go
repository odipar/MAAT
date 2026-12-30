package maat

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"hash/crc32"
	"math/rand"
	"reflect"
	"slices"
	"testing"
)

// outputOf returns the output of a job.
func outputOf(t *testing.T, r *RowPacking, job int) []byte {
	t.Helper()
	output, err := r.Run(job)
	if err != nil {
		t.Fatal(err)
	}
	return output
}

// outputsOf returns the outputs of a round.
func outputsOf(t *testing.T, r *RowPacking) [][]byte {
	t.Helper()
	outputs := make([][]byte, r.Jobs())
	for job := range outputs {
		outputs[job] = outputOf(t, r, job)
	}
	return outputs
}

// inRounds packs a table as separate programs do: each job and each end of a
// round reads the state from bytes, and the jobs run in any order.
func inRounds(t *testing.T, rnd *rand.Rand, table [][]byte, o RowOptions) RowResult {
	t.Helper()
	first, err := NewRowPacking(table, o)
	if err != nil {
		t.Fatalf("%+v: %v", o, err)
	}
	state, _ := first.MarshalBinary()
	open := func() *RowPacking {
		r := &RowPacking{}
		if err := r.UnmarshalBinary(state); err != nil {
			t.Fatalf("%+v: %v", o, err)
		}
		return r
	}
	for left := first.Left(); ; {
		r := open()
		if left > 0 && r.Jobs() == 0 && o.Shorter > 0 {
			left = 0 // the file does not have the added match
		}
		if r.Left() != left {
			t.Fatalf("%+v: %d jobs left, not %d", o, r.Left(), left)
		}
		if r.Jobs() == 0 {
			result, err := r.Result()
			if err != nil || left != 0 {
				t.Fatalf("%+v: %d jobs left: %v", o, left, err)
			}
			return result
		}
		outputs := make([][]byte, r.Jobs())
		for _, job := range rnd.Perm(len(outputs)) {
			outputs[job] = outputOf(t, open(), job)
		}
		if err := r.Next(outputs); err != nil {
			t.Fatalf("%+v: %v", o, err)
		}
		left -= len(outputs)
		state, _ = r.MarshalBinary()
	}
}

// TestRoundsPackTheSame packs tables in rounds and at once: both units and
// refills, a ring of the options and the one of the least price, one ring a
// page and two, with and without calls, loops longer than the ring and in it,
// and for a reader that is shorter without the added match.
func TestRoundsPackTheSame(t *testing.T) {
	rnd := rand.New(rand.NewSource(11))
	for i := range 48 {
		rows := 1 + rnd.Intn(900)
		table := rowTable(rnd, 1+rnd.Intn(9), rows)
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Plain, o.Pairs = 1+i&1, 16<<(i>>1&1), i%11 == 5, i%3 == 1
		if i&4 != 0 {
			o.Ring = o.Refill * (2 + rnd.Intn(256/o.Refill-1))
		}
		if i&8 != 0 {
			o.Loop = rnd.Intn(rows)
			if i&16 != 0 {
				o.Loop = max(0, rows-1-rnd.Intn(200))
			}
			o.Loop -= o.Loop % o.Unit
		}
		if i%2 == 0 {
			o.Shorter = 1 + rnd.Intn(500)
		}
		if i%5 == 2 || i%5 == 3 {
			o.Extra = 1 + rnd.Intn(30)
		}
		if i%5 == 3 || i%5 == 4 {
			o.Busy = make([]int, rows)
			for n := range o.Busy {
				o.Busy[n] = rnd.Intn(2000)
			}
		}
		want, err := PackRows(table, o)
		if err != nil {
			t.Fatalf("%+v: %v", o, err)
		}
		if got := inRounds(t, rnd, table, o); !reflect.DeepEqual(got, want) {
			t.Fatalf("%+v, %d columns of %d rows: %d bytes in rounds, and %d at once", o, len(table),
				rows, len(got.File), len(want.File))
		}
	}
}

// TestAPackingRejectsOtherOutputs ends each round of a packing with outputs
// that are missing, cut off, too long, damaged in one bit, and those of
// another job, table and round. Each is an error and leaves the packing as it
// was: the right outputs then pack the table as PackRows does.
func TestAPackingRejectsOtherOutputs(t *testing.T) {
	rnd := rand.New(rand.NewSource(5))
	table, o := rowTable(rnd, 4, 300), DefaultRowOptions()
	r, _ := NewRowPacking(table, o)
	other, _ := NewRowPacking(rowTable(rnd, 4, 300), o)
	var before [][]byte
	for r.Jobs() > 0 {
		if _, err := r.Result(); err == nil {
			t.Errorf("a result with %d jobs left", r.Left())
		}
		right, ofOther := outputsOf(t, r), outputsOf(t, other)
		with := func(job int, output []byte) [][]byte {
			outputs := slices.Clone(right)
			outputs[job] = output
			return outputs
		}
		wrong := map[string][][]byte{
			"no output":        nil,
			"one is missing":   right[1:],
			"one is empty":     with(0, nil),
			"one is cut off":   with(1, right[1][:len(right[1])-1]),
			"one is longer":    with(1, append(slices.Clone(right[1]), 0)),
			"of another job":   with(2, right[3]),
			"of another table": with(2, ofOther[2]),
		}
		if before != nil {
			wrong["of the round before"] = with(0, before[0])
		}
		for range 200 {
			job := rnd.Intn(len(right))
			damaged, at := slices.Clone(right[job]), rnd.Intn(8*len(right[job]))
			damaged[at/8] ^= 1 << (at % 8)
			wrong[fmt.Sprintf("bit %d of job %d", at, job)] = with(job, damaged)
		}
		state, _ := r.MarshalBinary()
		for name, outputs := range wrong {
			if r.Next(outputs) == nil {
				t.Errorf("%d jobs left: a round ends with outputs, %s", r.Left(), name)
			}
			if after, _ := r.MarshalBinary(); !bytes.Equal(after, state) {
				t.Fatalf("%d jobs left: an error changes the packing, %s", r.Left(), name)
			}
		}
		if err := r.Next(right); err != nil {
			t.Fatal(err)
		}
		if err := other.Next(ofOther); err != nil {
			t.Fatal(err)
		}
		before = right
	}
	want, _ := PackRows(table, o)
	if got, err := r.Result(); err != nil || !reflect.DeepEqual(got, want) {
		t.Errorf("%d bytes after the errors, and %d at once: %v", len(got.File), len(want.File), err)
	}
}

// TestAPackingRejectsOtherStates reads a state that is damaged in one bit, cut
// off, of another version, with a field more or less, or with a length below
// 0. Each is an error and leaves the packing as it was. A packing keeps a copy
// of the state that it reads.
func TestAPackingRejectsOtherStates(t *testing.T) {
	rnd := rand.New(rand.NewSource(6))
	o := DefaultRowOptions()
	r, _ := NewRowPacking(rowTable(rnd, 4, 300), o)
	sealed := func(fields []byte) []byte {
		return binary.BigEndian.AppendUint32(slices.Clone(fields), crc32.ChecksumIEEE(fields))
	}
	negative, version, below := &rowState{}, rowStateVersion, -1
	number(negative, &version)
	negative.options(&o)
	for n := range 6 { // the pass and the figures of the pass kept
		number(negative, &n)
	}
	number(negative, &below) // the number of columns
	for ; ; r.Next(outputsOf(t, r)) {
		state, _ := r.MarshalBinary()
		fields := state[:len(state)-4]
		wrong := [][]byte{nil, state[:3], state[:len(state)/2], state[:len(state)-1], sealed(nil),
			sealed(fields[:len(fields)-1]), sealed(append(slices.Clone(fields), 0)),
			sealed(append([]byte{fields[0] + 2}, fields[1:]...)), sealed(negative.b)}
		for range 200 {
			damaged, at := slices.Clone(state), rnd.Intn(8*len(state))
			damaged[at/8] ^= 1 << (at % 8)
			wrong = append(wrong, damaged)
		}
		buffer, read := slices.Clone(state), &RowPacking{}
		if err := read.UnmarshalBinary(buffer); err != nil {
			t.Fatal(err)
		}
		clear(buffer)
		for i, b := range wrong {
			if read.UnmarshalBinary(b) == nil {
				t.Errorf("%d jobs left: wrong state %d is read", r.Left(), i)
			}
		}
		if after, _ := read.MarshalBinary(); !bytes.Equal(after, state) {
			t.Errorf("%d jobs left: the packing is not that of the state it read", r.Left())
		}
		if r.Jobs() == 0 {
			return
		}
	}
}

// TestAPackingRejectsOtherJobs runs jobs that are not of the round, and those
// of a packing without a table.
func TestAPackingRejectsOtherJobs(t *testing.T) {
	r, _ := NewRowPacking(rowTable(rand.New(rand.NewSource(7)), 3, 100), DefaultRowOptions())
	for ; ; r.Next(outputsOf(t, r)) {
		for _, job := range []int{-1, r.Jobs(), r.Jobs() + 1} {
			if _, err := r.Run(job); err == nil {
				t.Errorf("job %d of a round of %d jobs", job, r.Jobs())
			}
		}
		if r.Jobs() == 0 {
			break
		}
	}
	if r.Next(nil) == nil {
		t.Error("a round behind the last one")
	}
	empty := &RowPacking{}
	_, ran := empty.Run(0)
	_, packed := empty.Result()
	if ran == nil || packed == nil || empty.Next(nil) == nil {
		t.Error("a packing without a table")
	}
	if _, err := NewRowPacking(nil, DefaultRowOptions()); err == nil {
		t.Error("a packing of 0 columns")
	}
}
