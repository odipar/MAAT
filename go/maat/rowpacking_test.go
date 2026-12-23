package maat

import (
	"math/rand"
	"reflect"
	"testing"
)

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
			outputs[job] = open().Run(job)
		}
		if err := r.Next(outputs); err != nil {
			t.Fatalf("%+v: %v", o, err)
		}
		left -= len(outputs)
		state, _ = r.MarshalBinary()
	}
}

// TestRoundsPackTheSame packs tables in rounds and at once: both units and
// refills, a ring of the options and the one of the least price, with and
// without calls, and loops longer than the ring and in it.
func TestRoundsPackTheSame(t *testing.T) {
	rnd := rand.New(rand.NewSource(11))
	for i := range 48 {
		rows := 1 + rnd.Intn(900)
		table := rowTable(rnd, 1+rnd.Intn(9), rows)
		o := DefaultRowOptions()
		o.Unit, o.Refill, o.Plain = 1+i&1, 16<<(i>>1&1), i%11 == 5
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

// TestAPackingRejectsOtherOutputsAndStates ends a round with too few outputs
// and with one of another length, reads a state with a byte changed and with
// its end cut off, and reads the result before the last round.
func TestAPackingRejectsOtherOutputsAndStates(t *testing.T) {
	table := rowTable(rand.New(rand.NewSource(5)), 4, 300)
	o := DefaultRowOptions()
	for range 2 { // the round of the ring lengths, and a pass
		r, err := NewRowPacking(table, o)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := r.Result(); err == nil {
			t.Errorf("%+v: a result before the first round", o)
		}
		outputs := make([][]byte, r.Jobs())
		for job := range outputs {
			outputs[job] = r.Run(job)
		}
		short := append([][]byte{outputs[0][:len(outputs[0])-1]}, outputs[1:]...)
		long := append([][]byte{append(outputs[0][:len(outputs[0]):len(outputs[0])], 0)}, outputs[1:]...)
		for i, wrong := range [][][]byte{nil, outputs[1:], short, long} {
			r, _ := NewRowPacking(table, o)
			if r.Next(wrong) == nil {
				t.Errorf("%+v: a round ends with outputs %d", o, i)
			}
		}
		state, _ := r.MarshalBinary()
		for _, at := range []int{0, len(state) / 2, len(state) - 1} {
			damaged := append([]byte(nil), state...)
			damaged[at] ^= 1
			if (&RowPacking{}).UnmarshalBinary(damaged) == nil ||
				(&RowPacking{}).UnmarshalBinary(state[:at]) == nil {
				t.Errorf("%+v: a state damaged at byte %d of %d is read", o, at, len(state))
			}
		}
		o.Ring = 128
	}
	if _, err := NewRowPacking(nil, o); err == nil {
		t.Error("a packing of 0 columns")
	}
}
