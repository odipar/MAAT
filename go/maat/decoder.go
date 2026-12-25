package maat

import (
	"fmt"
	"slices"
)

// Saved is the registers of the decoder but the write pointer, and the
// frames, outermost first: a rewind saves these.
type Saved struct {
	at, left           int
	pending, pendingAt int // version 4: the units of the match of a literal match, and its offset in bytes
	fromRing           bool
	source, offset     int
	spanEnds           []int // where the span of each frame ends
	backs              []int // where the stream goes on behind each
	ended              bool
}

// Decoder is the reference decoder, a refill at a time, in the steps the
// 68000 decoders make. A refill reads a token only where its budget is
// left and the token in hand has ended. A call opens a frame with its span
// and the position behind it, and the frame closes where the stream
// reaches the end of the span; at most D frames are open at once. Every rule of doc/SPEC.md a
// stream can break is checked.
type Decoder struct {
	stream  []byte
	unit    int
	ring    []byte
	write   int
	written int
	depth   int
	fold    bool // version 3: the last call of a span shares the frame around it
	jump    bool // version 4: the jump form
	codes   jumpCodes
	deepest int // the most frames open at once so far
	Saved
	reads int
	loop  bool // whether a loop token was read
}

// broken is a rule of the format a stream breaks.
type broken struct{ reason string }

func bad(format string, args ...any) broken {
	return broken{fmt.Sprintf(format, args...)}
}

// catch turns a broken rule into an error.
func catch(err *error) {
	if r := recover(); r != nil {
		b, ok := r.(broken)
		if !ok {
			panic(r)
		}
		*err = fmt.Errorf("%s", b.reason)
	}
}

// NewDecoder returns a decoder of stream at unit size unit through a ring
// of ringSize bytes, D = 1.
func NewDecoder(stream []byte, unit, ringSize int) *Decoder {
	return NewDecoderDepth(stream, unit, ringSize, 1)
}

// NewDecoderDepth returns a decoder of stream at unit size unit through a
// ring of ringSize bytes, with at most depth frames open, of the version
// VersionOf(depth).
func NewDecoderDepth(stream []byte, unit, ringSize, depth int) *Decoder {
	return NewDecoderVersion(stream, unit, ringSize, depth, VersionOf(depth))
}

// NewDecoderVersion returns a decoder of a stream of format version version
// at unit size unit through a ring of ringSize bytes, with at most depth
// frames open. At version 3 a call that is the last token of a span goes on
// in the frame of the call around it. Version 4 is version 3 in the jump
// form of doc/SPEC.md 3.9, with the repeat and the literal match.
func NewDecoderVersion(stream []byte, unit, ringSize, depth, version int) *Decoder {
	if ringSize < unit || ringSize%unit != 0 {
		panic(fmt.Sprintf("a ring of %d bytes at k = %d", ringSize, unit))
	}
	if depth < 1 || depth > DepthMost {
		panic(fmt.Sprintf("a D of %d", depth))
	}
	if version < FlatVersion || version > JumpVersion {
		panic(fmt.Sprintf("a version of %d", version))
	}
	return &Decoder{stream: stream, unit: unit, ring: make([]byte, ringSize), depth: depth,
		fold: version >= Version, jump: version == JumpVersion, codes: jumpAt(unit)}
}

// Deepest is the most frames open at once since the first refill.
func (d *Decoder) Deepest() int { return d.deepest }

// Reads is the tokens the last refill read, calls among them.
func (d *Decoder) Reads() int { return d.reads }

// Ended reports whether the decoder has read the end code.
func (d *Decoder) Ended() bool { return d.ended }

// Save returns the registers a rewind saves.
func (d *Decoder) Save() Saved {
	s := d.Saved
	s.spanEnds = slices.Clone(d.spanEnds)
	s.backs = slices.Clone(d.backs)
	return s
}

// Restore restores the registers a rewind saves; the write pointer is left
// as it is.
func (d *Decoder) Restore(s Saved) {
	d.Saved = s
	d.spanEnds = slices.Clone(s.spanEnds)
	d.backs = slices.Clone(s.backs)
}

// Open is the frames open at a saved point.
func (s Saved) Open() int { return len(s.spanEnds) }

// Refill returns up to budget units more of the output: fewer only where
// the stream ends.
func (d *Decoder) Refill(budget int) (out []byte, err error) {
	defer catch(&err)
	out = make([]byte, 0, budget*d.unit)
	d.reads = 0
	for budget > 0 {
		if d.left == 0 && !d.token() {
			break
		}
		count := min(d.left, budget)
		for i := 0; i < count*d.unit; i++ {
			var b byte
			if d.fromRing {
				at := (d.write - d.offset) % len(d.ring)
				if at < 0 {
					at += len(d.ring)
				}
				b = d.ring[at]
			} else {
				b = d.stream[d.source]
				d.source++
			}
			d.ring[d.write] = b
			d.write++
			if d.write == len(d.ring) {
				d.write = 0
			}
			out = append(out, b)
		}
		d.written += count * d.unit
		d.left -= count
		budget -= count
	}
	return out, nil
}

func (d *Decoder) token() bool {
	if d.pending > 0 {
		d.left, d.pending = d.pending, 0
		d.ringAt(d.pendingAt)
		return true
	}
	for {
		for open := len(d.spanEnds); open > 0 && d.at == d.spanEnds[open-1]; open-- {
			d.at = d.backs[open-1]
			d.spanEnds = d.spanEnds[:open-1]
			d.backs = d.backs[:open-1]
		}
		if d.unit > 1 && d.at%2 != 0 {
			panic(bad("a token at the odd byte %d", d.at))
		}
		d.need(d.at, 1)
		start := d.at
		control := d.u8(d.at)
		d.at++
		if control == 0 {
			d.need(d.at, 3)
			span := d.u8(d.at)
			word := d.u16(d.at + 1)
			d.at += 3
			if span == 0 {
				if len(d.spanEnds) > 0 {
					panic(bad("a loop or the end code inside the span of a call, at %d", start))
				}
				d.at = start
				if word == 0 {
					d.ended = true
					return false
				}
				if word < 0x8000 {
					panic(bad("a reserved token at %d", start))
				}
				d.reads++
				d.loop = true
				d.ringAt(65536 - word)
				d.left = 65535
				return true
			}
			if word < 1 || word > BackMost || d.at-word < 0 {
				panic(bad("a call before the stream, at %d", start))
			}
			if d.at-word+span > start {
				panic(bad("the span of the call at %d runs past it", start))
			}
			// A call that is the last token of a span: the call around it
			// goes on behind the span this one calls, in the same frame.
			if open := len(d.spanEnds); d.fold && open > 0 && d.at == d.spanEnds[open-1] {
				if d.backs[open-1]-(d.at-word+span) > BackMost {
					panic(bad("the stream goes on more than %d bytes past the span of the"+
						" call at %d", BackMost, start))
				}
				d.reads++
				d.at -= word
				d.spanEnds[open-1] = d.at + span
				continue
			}
			if open := len(d.spanEnds); open == d.depth {
				if open == 1 {
					panic(bad("a call inside the span of a call, at %d", start))
				}
				panic(bad("a call while %d calls are open, at %d", open, start))
			}
			d.reads++
			d.backs = append(d.backs, d.at)
			d.at -= word
			d.spanEnds = append(d.spanEnds, d.at+span)
			d.deepest = max(d.deepest, len(d.spanEnds))
			continue
		}
		if d.jump {
			d.jumpForm(start, control)
		} else if control < 0x80 {
			d.left = control
			d.need(d.at, 1)
			b := d.u8(d.at)
			d.at++
			if b != 0 {
				d.ringAt((256 - b) * d.unit)
			} else {
				d.longForm(start)
			}
		} else if d.unit > 1 {
			if control != 0x80 {
				panic(bad("the control byte %d at k = %d, at %d", control, d.unit, start))
			}
			d.need(d.at, 1)
			d.left = d.u8(d.at)
			d.at++
			if d.left == 0 {
				panic(bad("a literal run of no units, at %d", start))
			}
			d.fromRing = false
			d.source = d.at
			d.at += d.left * d.unit
			d.need(d.source, d.left*d.unit)
		} else if control < 0xC0 {
			d.left = control - 0x7F
			d.fromRing = false
			d.source = d.at
			d.at += d.left
			d.need(d.source, d.left)
		} else {
			d.left = control - 0xBF
			d.ringAt(1)
		}
		if open := len(d.spanEnds); open > 0 && d.at > d.spanEnds[open-1] {
			panic(bad("the token at %d runs past the end of its span", start))
		}
		d.reads++
		return true
	}
}

// longForm reads the word of a match or a copy in the long form.
func (d *Decoder) longForm(start int) {
	d.need(d.at, 2)
	word := d.u16(d.at)
	d.at += 2
	if word == 0 {
		panic(bad("a reserved token at %d", start))
	}
	if word >= 0x8000 {
		d.ringAt(65536 - word)
		return
	}
	d.fromRing = false
	d.source = d.at - word
	if d.source < 0 || (d.unit > 1 && d.source%2 != 0) {
		panic(bad("a copy from the byte %d, at %d", d.source, start))
	}
	d.need(d.source, d.left*d.unit)
}

// jumpForm reads a token of version 4 whose control byte is not 0: a
// literal run, $01 and minus its moves, or 2n + 1 for a literal run or a
// repeat of n units where the codes of the unit size have one; a literal
// match, twice the units of its match, then minus the bytes of the offset,
// then the unit; and a match, copy or repeat, minus its moves, then minus
// the bytes of the offset, 0 and the word of the long form, or 1 for a
// repeat. A move is two bytes of code, one a unit.
func (d *Decoder) jumpForm(start, control int) {
	if d.codes.repeats > 0 && control < 0x80 && control%2 != 0 {
		j := (control + 1) / 2
		if j <= d.codes.repeats {
			d.left = j
			d.ringAt(d.unit) // a repeat
		} else {
			d.literals(j - d.codes.repeats)
		}
		return
	}
	if control > 1 && control < 0x80 && control%2 != 0 {
		panic(bad("the control byte %d, at %d", control, start))
	}
	d.need(d.at, 1)
	b := d.u8(d.at)
	d.at++
	switch {
	case control == 1:
		if b == 0 || b%2 != 0 {
			panic(bad("a literal run of %d moves, at %d", 256-b, start))
		}
		d.literals((256 - b) / 2)
	case control < 0x80:
		if b < 2 || (256-b)%d.unit != 0 {
			panic(bad("the control byte %d and offset byte %d, at %d", control, b, start))
		}
		d.need(d.at, d.unit)
		d.fromRing = false
		d.source = d.at
		d.at += d.unit
		d.left = 1
		d.pending, d.pendingAt = control/2, 256-b
	default:
		if control%2 != 0 || control == 0x80 {
			panic(bad("the control byte %d, at %d", control, start))
		}
		d.left = (256 - control) / 2
		switch {
		case b == 0:
			d.longForm(start)
		case b == 1 && d.codes.repeats == 0:
			d.ringAt(d.unit) // a repeat
		case b == 1 || (256-b)%d.unit != 0:
			panic(bad("an offset byte of %d, at %d", b, start))
		default:
			d.ringAt(256 - b)
		}
	}
}

// literals reads a literal run of n units.
func (d *Decoder) literals(n int) {
	d.left = n
	d.fromRing = false
	d.source = d.at
	d.at += n * d.unit
	d.need(d.source, n*d.unit)
}

func (d *Decoder) ringAt(bytes int) {
	if bytes%d.unit != 0 {
		panic(bad("an offset of %d bytes at k = %d", bytes, d.unit))
	}
	if bytes > len(d.ring) {
		panic(bad("an offset of %d bytes, beyond the ring of %d", bytes, len(d.ring)))
	}
	if bytes > d.written {
		panic(bad("an offset of %d bytes, before the first byte of the output", bytes))
	}
	d.fromRing = true
	d.offset = bytes
}

func (d *Decoder) need(from, count int) {
	if from < 0 || from+count > len(d.stream) {
		panic(bad("the stream ends before byte %d", from+count))
	}
}

func (d *Decoder) u8(i int) int  { return int(d.stream[i]) }
func (d *Decoder) u16(i int) int { return d.u8(i)<<8 | d.u8(i+1) }

// Decode returns the output of a file: the pass of O bytes, then passes-1
// repeats of its loop section, through a ring of M·k bytes.
func Decode(f File, passes int) (out []byte, err error) {
	defer catch(&err)
	unit := f.Unit
	d := NewDecoderVersion(f.Stream, unit, f.Reach*unit, f.D(), f.FormatVersion())
	size := f.Size / unit
	rewind := -1
	if f.Rewind >= 0 {
		rewind = f.Rewind / unit
	}
	var saved *Saved
	if rewind >= 0 {
		out = append(out, d.whole(rewind)...)
		s := d.Save()
		saved = &s
		if version := f.FormatVersion(); version != FlatVersion && s.Open() > 0 {
			panic(bad("a call open at the rewind point, in a file of version %d", version))
		}
		out = append(out, d.whole(size-rewind)...)
	} else {
		out = append(out, d.whole(size)...)
	}
	if d.loop {
		panic(bad("a loop token before the output has %d bytes", f.Size))
	}
	if d.left > 0 || d.pending > 0 {
		panic(bad("a token that writes past the %d bytes of the output", f.Size))
	}
	// the units of the loop: 0 where the stream ends
	tail := 0
	if d.token() {
		if !d.loop {
			panic(bad("the output ends at %d bytes, and the stream goes on", f.Size))
		}
		tail = d.offset / unit
	}
	if tail > 0 && rewind >= 0 {
		panic(bad("a loop token in a stream with a rewind point"))
	}
	if passes > 1 && tail == 0 && rewind < 0 {
		return nil, fmt.Errorf("the stream does not loop, and %d passes repeat a loop", passes)
	}
	loop := tail
	if rewind >= 0 {
		loop = size - rewind
	}
	if err := passesFit(passes, int64(f.Size), int64(loop)*int64(unit)); err != nil {
		return nil, err
	}
	for pass := 1; pass < passes; pass++ {
		if saved != nil {
			d.Restore(*saved)
			out = append(out, d.whole(size-rewind)...)
		} else if tail > 0 {
			out = append(out, d.whole(tail)...)
		}
	}
	return out, nil
}

// OutputMost is the most bytes that a decoder returns for a file.
const OutputMost = 1<<31 - 1

// passesFit reports passes of a file that are more than OutputMost bytes,
// where the first pass is first bytes, and each other one loop bytes.
func passesFit(passes int, first, loop int64) error {
	if first > OutputMost || (passes > 1 && int64(passes-1) > (OutputMost-first)/loop) {
		return fmt.Errorf("%d passes of the file are more than %d bytes", passes, OutputMost)
	}
	return nil
}

func (d *Decoder) whole(units int) []byte {
	var out []byte
	for units > 0 {
		count := min(units, 65535)
		part, err := d.Refill(count)
		if err != nil {
			panic(broken{err.Error()})
		}
		out = append(out, part...)
		if len(part) != count*d.unit {
			panic(bad("the end code after %d units, before the output ends", d.written/d.unit))
		}
		units -= count
	}
	return out
}

// Frames is the most frames open at once in a stream of version 3 at unit,
// read from its first token to its end code or loop token: a call that is
// the last token of a span goes on in the frame of the call around it.
func Frames(stream []byte, unit int) int {
	frames, _ := folds(stream, unit, false)
	return frames
}

// folds is Frames, and the furthest the stream goes on past the span of a
// call that is the last token of a span, of a stream in the jump form of
// version 4 where jump is true.
func folds(stream []byte, unit int, jump bool) (int, int) {
	var backs, ends []int
	deepest, at, furthest := 0, 0, 0
	for {
		for open := len(ends); open > 0 && at == ends[open-1]; open-- {
			at = backs[open-1]
			backs, ends = backs[:open-1], ends[:open-1]
		}
		control := int(stream[at])
		at++
		switch {
		case control == 0:
			span := int(stream[at])
			word := int(stream[at+1])<<8 | int(stream[at+2])
			at += 3
			if span == 0 {
				return deepest, furthest
			}
			if open := len(ends); open > 0 && at == ends[open-1] {
				furthest = max(furthest, backs[open-1]-(at-word+span))
				ends[open-1] = at - word + span
			} else {
				backs, ends = append(backs, at), append(ends, at-word+span)
				deepest = max(deepest, len(ends))
			}
			at -= word
		case jump && control < 0x80 && control%2 != 0 && jumpAt(unit).repeats > 0:
			if j := (control + 1) / 2; j > jumpAt(unit).repeats {
				at += (j - jumpAt(unit).repeats) * unit
			}
		case jump && control == 1:
			at += 1 + (256-int(stream[at]))/2*unit
		case jump && control < 0x80:
			at += 1 + unit
		case jump:
			if stream[at] == 0 {
				at += 2
			}
			at++
		case control < 0x80:
			if stream[at] == 0 {
				at += 2
			}
			at++
		case unit > 1:
			at += 1 + int(stream[at])*unit
		case control < 0xC0:
			at += control - 0x7F
		}
	}
}
