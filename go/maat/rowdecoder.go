package maat

import (
	"bytes"
	"fmt"
)

// RowDecoder is the reference decoder of a column of version 5. It writes
// through a ring of N bytes as 68k/MAAT_rows.S does, and checks every rule of
// doc/SPEC.md 9.6 that a stream can break.
type RowDecoder struct {
	file    RowFile
	ring    []byte
	write   int // where the next unit is written, in the ring
	written int // the bytes written so far
	at      int // the next byte of the file
	ends    []int
	backs   []int
	deepest int
	added   bool // whether an added match was read
	moved   bool // whether a go to was read behind the last unit
	turned  int  // the bytes written before the last go to, 0 without one
	turn    int  // the byte of the file to which it leads
	// the token in hand
	left     int // its units left
	literal  bool
	offset   int // of a match in bytes, 0 for a skip
	add      int // the constant of an added match
	then     int // the units of the match behind the unit of a literal match
	thenFrom int // its offset
}

// Column returns a decoder of column j, from its first byte.
func (f RowFile) Column(j int) *RowDecoder {
	return &RowDecoder{file: f, ring: make([]byte, f.Ring), at: f.Starts[j]}
}

// Deepest is the most frames open at once so far.
func (d *RowDecoder) Deepest() int { return d.deepest }

// DecodeRows returns the columns of a file for so many passes: the output of
// each column, and then its loop from the loop point on passes - 1 times.
func DecodeRows(f RowFile, passes int) ([][]byte, error) {
	if passes < 1 || (passes > 1 && f.Loop < 0) {
		return nil, fmt.Errorf("%d passes of a file, and only a loop has more than 1", passes)
	}
	columns := int64(f.Columns())
	loop := columns * int64(f.Size-f.Loop)
	if err := passesFit(passes, columns*int64(f.Size), loop); err != nil {
		return nil, err
	}
	out := make([][]byte, f.Columns())
	for j := range out {
		column, err := f.Column(j).played(passes)
		if err != nil {
			return nil, fmt.Errorf("column %d: %w", j, err)
		}
		out[j] = column
	}
	return out, nil
}

// Added reports whether a column of the file has an added match. A file
// without one plays on the reader's build of MAAT_ADDED = 0.
func (f RowFile) Added() (bool, error) {
	for j := range f.Columns() {
		d := f.Column(j)
		if _, err := d.played(1); err != nil {
			return false, fmt.Errorf("column %d: %w", j, err)
		}
		if d.added {
			return true, nil
		}
	}
	return false, nil
}

// played returns the output of the column and passes - 1 repeats of its loop,
// and checks that every pass behind them is the same. The check ends at a go
// to at byte O + N or later that leads to the same byte of the file, at the
// same byte of the loop, as one before it: from O + N on the ring has bytes
// of the loop alone. The bytes of a loop that repeats a part count from the
// start of that part, so a stream whose loop has another length ends too.
func (d *RowDecoder) played(passes int) ([]byte, error) {
	f := d.file
	out, err := d.Next(f.Size)
	if err != nil || f.Loop < 0 {
		return out, err
	}
	section := out[f.Loop:f.Size:f.Size]
	part := 1
	for len(section)%part != 0 || !bytes.Equal(section[part:], section[:len(section)-part]) {
		part++
	}
	seen := map[[2]int]bool{}
	for {
		before := d.written
		at := (before - f.Size) % len(section)
		next, err := d.Next(f.Unit)
		if err != nil {
			return nil, err
		}
		if d.turned == before && before >= f.Size+f.Ring {
			state := [2]int{d.turn, at % part}
			if seen[state] {
				break
			}
			seen[state] = true
		}
		if !bytes.Equal(next, section[at:][:f.Unit]) {
			return nil, fmt.Errorf("byte %d of the output is not the byte %d before it",
				before, len(section))
		}
	}
	for pass := 1; pass < passes; pass++ {
		out = append(out, section...)
	}
	return out, nil
}

// Next returns the next bytes of the column, a whole number of units.
func (d *RowDecoder) Next(bytes int) (out []byte, err error) {
	defer catch(&err)
	out = make([]byte, 0, bytes)
	for len(out) < bytes {
		if d.left == 0 {
			d.token()
		}
		d.left--
		out = append(out, d.unit()...)
	}
	return out, nil
}

// unit writes a unit of the token in hand, and returns it.
func (d *RowDecoder) unit() []byte {
	unit, ring := d.file.Unit, len(d.ring)
	to := d.ring[d.write : d.write+unit]
	switch {
	case d.literal:
		for i := range to {
			to[i] = d.next()
		}
	case d.offset > 0:
		if d.offset > d.written {
			panic(bad("a match %d bytes back at byte %d of the output", d.offset, d.written))
		}
		from := (d.write - d.offset + ring) % ring
		if unit == 1 {
			value := int(d.ring[from]) + d.add
			if value < 0 || value > 255 {
				panic(bad("a sum of %d in an added match", value))
			}
			to[0] = byte(value)
		} else {
			value := int(d.ring[from])<<8 + int(d.ring[from+1]) + d.add
			to[0], to[1] = byte(value>>8), byte(value)
		}
	case d.written < ring:
		panic(bad("a skip at byte %d of the output", d.written))
	}
	d.write = (d.write + unit) % ring
	d.written += unit
	d.moved = false
	if d.left == 0 && d.then > 0 {
		d.left, d.then = d.then, 0
		d.literal, d.offset, d.add = false, d.thenFrom, 0
	}
	return to
}

// next is the next byte of the stream.
func (d *RowDecoder) next() byte {
	if d.at >= len(d.file.bytes) {
		panic(bad("the stream goes on past the end of the file"))
	}
	d.at++
	return d.file.bytes[d.at-1]
}

func (d *RowDecoder) word() int { return int(d.next())<<8 | int(d.next()) }

// match puts a match of n units in hand, whose offset byte is b: 0 is a skip.
func (d *RowDecoder) match(n int, b byte, add int) {
	d.left, d.literal, d.offset, d.add = n, false, d.back(b), add
}

// back is the offset in bytes of an offset byte, 0 for a skip.
func (d *RowDecoder) back(b byte) int {
	if b == 0 {
		return 0
	}
	offset := 256 - int(b)
	if offset >= len(d.ring) || offset%d.file.Unit != 0 {
		panic(bad("an offset of %d bytes in a ring of %d", offset, len(d.ring)))
	}
	return offset
}

// target is a place in the stream so many bytes before the read position.
func (d *RowDecoder) target(back int) int {
	at := d.at - back
	if at < rowHeader+4*len(d.file.Starts) || at%d.file.Unit != 0 {
		panic(bad("a token that goes %d bytes back, to byte %d of the file", back, at))
	}
	return at
}

// token reads tokens up to one that writes units, and puts it in hand.
func (d *RowDecoder) token() {
	codes, unit := rowCodesAt(d.file.Unit), d.file.Unit
	for d.left == 0 {
		for len(d.ends) > 0 && d.at == d.ends[len(d.ends)-1] {
			last := len(d.ends) - 1
			d.at = d.backs[last]
			d.ends, d.backs = d.ends[:last], d.backs[:last]
		}
		c := int(d.next())
		switch {
		case c == 0:
			d.move()
			continue
		case c > 128 && c&1 == 1:
			panic(bad("a control byte of $%02X", c))
		case c == 128:
			b := d.next()
			w := 65536 - d.word()
			if w%2 != 0 || w < 2 || w/2 > rowLongMost {
				panic(bad("a long form of $%04X", 65536-w))
			}
			d.match(w/2, b, 0)
		case c > 128:
			d.match((256-c)/2, d.next(), 0)
		case c&1 == 0:
			d.left, d.literal = 1, true
			d.then, d.thenFrom = c/2, d.back(d.next())
		case unit == 2:
			b := d.next()
			if b == 0 {
				d.left, d.literal = (c+1)/2, true
			} else {
				d.match((c+1)/2, b, d.word())
				d.added = true
			}
		case c > 96:
			d.left, d.literal = (c+1)/2-48, true
		case (c+1)/2 <= codes.repeats:
			d.match((c+1)/2, 255, 0)
		default:
			b := d.next()
			if b == 0 {
				panic(bad("an added match with an offset byte of 0"))
			}
			d.match((c+1)/2-codes.repeats+1, b, int(int8(d.next())))
			d.added = true
		}
		if len(d.ends) > 0 {
			// the units of a literal run and of a literal match are in the span
			behind := d.at
			if d.literal {
				behind += d.left * unit
			}
			if behind > d.ends[len(d.ends)-1] {
				panic(bad("a token that runs past the end of a span"))
			}
		}
	}
}

// move reads the rest of a token whose control byte is 0: a call, a go to or
// the end token.
func (d *RowDecoder) move() {
	m := int(d.next())
	open := len(d.ends)
	if m == 0 {
		back := d.word()<<16 | d.word()
		if back == 0 {
			panic(bad("the end token at byte %d of the output", d.written))
		}
		if open > 0 {
			panic(bad("a go to in the span of a call"))
		}
		if d.moved {
			panic(bad("a go to that leads to a go to"))
		}
		d.moved = true
		d.at = d.target(back)
		d.turned, d.turn = d.written, d.at
		return
	}
	w := d.word()
	if open > 0 && d.at > d.ends[open-1] {
		panic(bad("a token that runs past the end of a span"))
	}
	from := d.target(w)
	if from+m > d.at-4 {
		panic(bad("a call of %d bytes from %d bytes back", m, w))
	}
	if open > 0 && d.at == d.ends[open-1] {
		d.ends[open-1] = from + m // the last token of a span: its frame goes on
	} else {
		if open == d.file.Depth {
			panic(bad("a call with %d frames open, and D is %d", open, d.file.Depth))
		}
		d.ends, d.backs = append(d.ends, from+m), append(d.backs, d.at)
		d.deepest = max(d.deepest, len(d.ends))
	}
	d.at = from
}
