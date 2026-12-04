package maat

import "fmt"

// Saved is the registers of the decoder but the write pointer: a rewind
// saves these.
type Saved struct {
	at, left       int
	fromRing       bool
	source, offset int
	spanEnd, back  int
	ended          bool
}

// Decoder is the reference decoder, a refill at a time, in the steps the
// 68000 decoders make. A refill reads a token only where its budget is
// left and the token in hand has ended. Every rule of doc/SPEC.md a stream
// can break is checked.
type Decoder struct {
	stream  []byte
	unit    int
	ring    []byte
	write   int
	written int
	Saved
	reads int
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
// of ringSize bytes.
func NewDecoder(stream []byte, unit, ringSize int) *Decoder {
	if ringSize < unit || ringSize%unit != 0 {
		panic(fmt.Sprintf("a ring of %d bytes at k = %d", ringSize, unit))
	}
	d := &Decoder{stream: stream, unit: unit, ring: make([]byte, ringSize)}
	d.spanEnd = -1
	return d
}

// Reads is the tokens the last refill read, calls among them.
func (d *Decoder) Reads() int { return d.reads }

// Ended reports whether the decoder has read the end code.
func (d *Decoder) Ended() bool { return d.ended }

// Save returns the registers a rewind saves.
func (d *Decoder) Save() Saved { return d.Saved }

// Restore restores the registers a rewind saves; the write pointer is left
// as it is.
func (d *Decoder) Restore(s Saved) { d.Saved = s }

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

// PeekTail returns what follows a token boundary without reading it: the
// offset in units of a loop token, 0 for the end code, or -1 for any other
// token.
func (d *Decoder) PeekTail() (tail int, err error) {
	defer catch(&err)
	here := d.at
	if here == d.spanEnd {
		here = d.back
	}
	d.need(here, 4)
	if d.u8(here) != 0 || d.u8(here+1) != 0 {
		return -1, nil
	}
	word := d.u16(here + 2)
	if word == 0 {
		return 0, nil
	}
	return (65536 - word) / d.unit, nil
}

func (d *Decoder) token() bool {
	for {
		if d.at == d.spanEnd {
			d.at = d.back
			d.spanEnd = -1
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
				if d.spanEnd >= 0 {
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
				d.ringAt(65536 - word)
				d.left = 65535
				return true
			}
			if d.spanEnd >= 0 {
				panic(bad("a call inside the span of a call, at %d", start))
			}
			if word < 1 || word > BackMost || d.at-word < 0 {
				panic(bad("a call before the stream, at %d", start))
			}
			if d.at-word+span > start {
				panic(bad("the span of the call at %d runs past it", start))
			}
			d.reads++
			d.back = d.at
			d.at -= word
			d.spanEnd = d.at + span
			continue
		}
		if control < 0x80 {
			d.left = control
			d.need(d.at, 1)
			b := d.u8(d.at)
			d.at++
			if b != 0 {
				d.ringAt((256 - b) * d.unit)
			} else {
				d.need(d.at, 2)
				word := d.u16(d.at)
				d.at += 2
				if word == 0 {
					panic(bad("a reserved token at %d", start))
				}
				if word >= 0x8000 {
					d.ringAt(65536 - word)
				} else {
					d.fromRing = false
					d.source = d.at - word
					if d.source < 0 || (d.unit > 1 && d.source%2 != 0) {
						panic(bad("a copy from the byte %d, at %d", d.source, start))
					}
					d.need(d.source, d.left*d.unit)
				}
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
		if d.spanEnd >= 0 && d.at > d.spanEnd {
			panic(bad("the token at %d runs past the end of its span", start))
		}
		d.reads++
		return true
	}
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
	d := NewDecoder(f.Stream, unit, f.Reach*unit)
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
		out = append(out, d.whole(size-rewind)...)
	} else {
		out = append(out, d.whole(size)...)
	}
	tail, err := d.PeekTail()
	if err != nil {
		return nil, err
	}
	if tail < 0 {
		panic(bad("the output ends at %d bytes, and the stream goes on", f.Size))
	}
	if tail > 0 && rewind >= 0 {
		panic(bad("a loop token in a stream with a rewind point"))
	}
	if passes > 1 && tail == 0 && rewind < 0 {
		return nil, fmt.Errorf("the stream does not loop, and %d passes repeat a loop", passes)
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
