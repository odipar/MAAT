package maat

import (
	"encoding/binary"
	"fmt"
)

// The limits of version 5, the row form of doc/SPEC.md 9: a table of
// columns, each a stream, for a reader that refills one column a row.
const (
	RowVersion     = 5     // the version of a file of columns
	RowRingMost    = 256   // the longest ring, in bytes, and a page
	RowPairMost    = 128   // the longest ring of two in a page, and half a page
	RowColumnsMost = 256   // the most columns of a file
	RowDepthMost   = 255   // the largest D, the most frames open at once
	RowMatchMost   = 63    // the longest match, skip and match of a literal match, in units
	RowLongMost    = 16383 // the longest match and skip of the long form
	rowHeader      = 20    // the bytes before the starts of the columns
	rowGoto        = 6     // the bytes of a go to and of the end token
)

// RowUnit reports whether unit is a unit size of version 5, 1 or 2.
func RowUnit(unit int) bool { return unit == 1 || unit == 2 }

// RowRefill reports whether refill is the bytes of a refill of version 5, 16
// or 32.
func RowRefill(refill int) bool { return refill == 16 || refill == 32 }

// rowCodes is the lengths in units that the odd control bytes of version 5
// select at a unit size: a literal run of 1 to literals, a repeat of 1 to
// repeats, or 0 without repeats, and an added match of addLeast to addMost.
type rowCodes struct{ literals, repeats, addLeast, addMost int }

func rowCodesAt(unit int) rowCodes {
	if unit == 1 {
		return rowCodes{literals: 16, repeats: 16, addLeast: 2, addMost: 33}
	}
	return rowCodes{literals: 64, addLeast: 1, addMost: 64}
}

// RowFile is a file of version 5 read back: the unit size, the bytes of a
// column, the byte of a column where the loop begins or NoRewind, the ring
// and the refill in bytes, D, and where the stream of each column begins,
// from the first byte of the file.
type RowFile struct {
	Unit, Size, Loop, Ring, Refill, Depth int
	Starts                                []int
	bytes                                 []byte
}

// Columns is the number of columns.
func (f RowFile) Columns() int { return len(f.Starts) }

// Bytes is the file.
func (f RowFile) Bytes() []byte { return append([]byte(nil), f.bytes...) }

// writeRows returns a file of version 5: the header, the starts and the
// streams. The starts count from the first byte of the streams.
func writeRows(f RowFile, streams []byte) []byte {
	head := rowHeader + 4*len(f.Starts)
	out := make([]byte, head, head+len(streams))
	binary.BigEndian.PutUint32(out[0:], SignatureOf(f.Unit, RowVersion))
	binary.BigEndian.PutUint32(out[4:], uint32(f.Size))
	binary.BigEndian.PutUint32(out[8:], uint32(int32(f.Loop)))
	binary.BigEndian.PutUint16(out[12:], uint16(f.Ring))
	binary.BigEndian.PutUint16(out[14:], uint16(f.Refill))
	binary.BigEndian.PutUint16(out[16:], uint16(len(f.Starts)))
	binary.BigEndian.PutUint16(out[18:], uint16(f.Depth))
	for j, start := range f.Starts {
		binary.BigEndian.PutUint32(out[rowHeader+4*j:], uint32(head+start))
	}
	return append(out, streams...)
}

func when(b bool, n int) int {
	if b {
		return n
	}
	return 0
}

// RowStateBytes returns the bytes of a state of 68k/MAAT_rows.S, enough at
// any even address (doc/decoders.md): for a number of columns, D, the rows of
// a refill and a ring in bytes, with one ring a page at a stride of
// RowRingMost and two at RowPairMost.
func RowStateBytes(columns, depth, period, ring, stride int) int {
	const fields, block, frame, address = 16, 30, 8, 4
	turns := address * (max(period-columns, 1) + 1)
	longer := max(columns-period, 0) // the blocks with an address more
	if stride == RowRingMost {
		largest := block + frame*depth + when(longer > 0, address)
		beside := largest
		if largest > RowRingMost-ring {
			beside = columns*(block+frame*depth) + address*longer
		}
		return fields + RowRingMost*(columns-1) + ring +
			max(RowRingMost-2, turns+beside+largest-2)
	}
	beside, largest := turns, turns // the parts that are not behind a ring
	apart := func(parts, size int) {
		if parts > 0 {
			beside += parts * size
			largest = max(largest, size)
		}
	}
	for _, b := range [][2]int{{columns - longer, block}, {longer, block + address}} {
		parts, size := b[0], b[1]
		if ring+size > RowPairMost {
			apart(parts, size)
		}
		if ring+size+frame*depth > RowPairMost {
			apart(parts, frame*depth)
		}
	}
	return fields + RowPairMost*columns + max(RowRingMost-2, beside+largest-2)
}

// IsRows reports whether the bytes begin with the signature of version 5.
func IsRows(b []byte) bool {
	return len(b) >= 4 && binary.BigEndian.Uint32(b)&0xFFFFFF00 == Magic|RowVersion<<8
}

// ReadRows reads a file of version 5 and checks its header, with the reason
// where the bytes are not a file of version 5.
func ReadRows(b []byte) (RowFile, error) {
	none := RowFile{}
	if len(b) < rowHeader {
		return none, fmt.Errorf("too short to be a MAAT file")
	}
	signature := binary.BigEndian.Uint32(b)
	if signature&0xFFFF0000 != Magic {
		return none, fmt.Errorf("not a MAAT file")
	}
	if version := signature >> 8 & 0xFF; version != RowVersion {
		return none, fmt.Errorf("MAAT format version %d, not %d", version, RowVersion)
	}
	word := func(at int) int { return int(binary.BigEndian.Uint16(b[at:])) }
	long := func(at int) int { return int(int32(binary.BigEndian.Uint32(b[at:]))) }
	f := RowFile{Unit: int(signature & 0xFF), Size: long(4), Loop: long(8), Ring: word(12),
		Refill: word(14), Depth: word(18)}
	columns := word(16)
	switch {
	case !RowUnit(f.Unit):
		return none, fmt.Errorf("unit size %d is not 1 or 2", f.Unit)
	case f.Size <= 0 || f.Size%f.Unit != 0:
		return none, fmt.Errorf("a column of %d bytes is not a whole number of %d-byte units"+
			" from 1 unit up to 2147483647 bytes", uint32(f.Size), f.Unit)
	case f.Loop != NoRewind && (f.Loop < 0 || f.Loop >= f.Size || f.Loop%f.Unit != 0):
		return none, fmt.Errorf("loop point %d is not a unit of the output", f.Loop)
	case !RowRefill(f.Refill):
		return none, fmt.Errorf("a refill of %d bytes is not 16 or 32", f.Refill)
	case f.Ring < 2*f.Refill || f.Ring > RowRingMost || f.Ring%f.Refill != 0:
		return none, fmt.Errorf("a ring of %d bytes is not a multiple of %d, from %d to %d", f.Ring,
			f.Refill, 2*f.Refill, RowRingMost)
	case columns < 1 || columns > RowColumnsMost:
		return none, fmt.Errorf("%d columns are not 1..%d", columns, RowColumnsMost)
	case f.Depth > RowDepthMost:
		return none, fmt.Errorf("a D of %d is not 0..%d", f.Depth, RowDepthMost)
	case len(b) < rowHeader+4*columns:
		return none, fmt.Errorf("too short for the starts of %d columns", columns)
	}
	f.bytes = append([]byte(nil), b...)
	for j := range columns {
		start := long(rowHeader + 4*j)
		if start < rowHeader+4*columns || start >= len(b) || start%f.Unit != 0 {
			return none, fmt.Errorf("column %d begins at byte %d", j, start)
		}
		f.Starts = append(f.Starts, start)
	}
	return f, nil
}
