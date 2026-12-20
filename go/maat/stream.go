package maat

import "fmt"

// Kind is the kind of a token.
type Kind int

// The kinds of token, as Token.Kind defines them in the Java tree.
const (
	Literals Kind = iota
	Repeat
	Match
	Copy
	Call
	Loop
	End
	// LiteralMatch, of version 4, is outside the Java tree: one literal
	// unit, then a match.
	LiteralMatch
)

// Token is one token of a parse, before it is bytes. Lengths and offsets
// count units; a place in the stream counts bytes. Value is the first unit
// of a literal run, the offset of a match, a literal match or a loop, the
// first byte of a copy or of a span. Span is the bytes of a span, and the
// literal unit of a literal match, whose Length counts that unit.
type Token struct {
	Kind          Kind
	Length, Value int
	Span          int
}

// Cost is the bytes of a token of this kind and offset before its
// literals.
func Cost(kind Kind, length, offset, unit int) int {
	return costNear(kind, length, offset, unit, NearMost)
}

// costNear is Cost where the one-byte form reaches near units.
func costNear(kind Kind, length, offset, unit, near int) int {
	switch kind {
	case Literals:
		return RunHead(unit) + length*unit
	case Repeat:
		if unit == 1 {
			return 1
		}
		return 2
	case Match:
		if offset <= near {
			return 2
		}
		return 4
	}
	return 4
}

// Stream is a stream of tokens as bytes, written a token at a time.
type Stream struct {
	input []uint32
	unit  int
	near  int  // the furthest offset of the one-byte form, in units
	jump  bool // version 4: the jump form of proto/README.md
	codes jumpCodes
	bytes []byte
}

// NewStream returns a stream of the units input at unit size unit.
func NewStream(input []uint32, unit int) *Stream {
	return &Stream{input: input, unit: unit, near: NearMost}
}

// Size is the bytes written so far.
func (s *Stream) Size() int { return len(s.bytes) }

// At is the byte at at.
func (s *Stream) At(at int) int { return int(s.bytes[at]) }

// Bytes is the bytes written so far.
func (s *Stream) Bytes() []byte { return append([]byte(nil), s.bytes...) }

func (s *Stream) put(v int)     { s.bytes = append(s.bytes, byte(v)) }
func (s *Stream) putWord(v int) { s.put(v >> 8); s.put(v) }

// control is the control byte of a match, copy or repeat of n units: n, or
// in the jump form 256 - 2n, minus its moves.
func (s *Stream) control(n int) int {
	checkLength(n)
	if !s.jump {
		return n
	}
	if n > JumpMost {
		panic(fmt.Sprintf("a match, copy or repeat of %d in the jump form", n))
	}
	return 256 - 2*n
}

// offsetByte is the one-byte form of an offset of o units: 256 - o, or in
// the jump form minus its bytes.
func (s *Stream) offsetByte(o int) int {
	if s.jump {
		return 256 - s.unit*o
	}
	return 256 - o
}

// putUnit writes the unit at index at of the input.
func (s *Stream) putUnit(at int) {
	v := s.input[at]
	for shift := (s.unit - 1) * 8; shift >= 0; shift -= 8 {
		s.put(int(v >> uint(shift)))
	}
}

// Write writes one token more and returns where it begins.
func (s *Stream) Write(t Token) int {
	start := len(s.bytes)
	unit := s.unit
	length := t.Length
	switch t.Kind {
	case Literals:
		most := RunMostAt(unit)
		if s.jump {
			most = s.codes.runMost()
		}
		if length < 1 || length > most {
			panic(fmt.Sprintf("a literal run of %d", length))
		}
		switch {
		case s.jump:
			if c := s.codes.odd(length, false); c > 0 {
				s.put(c)
			} else {
				s.put(1)
				s.put(256 - 2*length)
			}
		case unit == 1:
			s.put(0x80 | (length - 1))
		default:
			s.put(0x80)
			s.put(length)
		}
		for i := t.Value; i < t.Value+length; i++ {
			s.putUnit(i)
		}
	case Repeat:
		switch {
		case s.jump && s.codes.repeats > 0:
			c := s.codes.odd(length, true)
			if c == 0 {
				panic(fmt.Sprintf("a repeat of %d in the jump form", length))
			}
			s.put(c)
		case s.jump:
			s.put(s.control(length))
			s.put(1)
		case s.jump || unit != 1 || length < 1 || length > RunMost:
			panic(fmt.Sprintf("a repeat of %d", length))
		default:
			s.put(0xC0 | (length - 1))
		}
	case LiteralMatch:
		if !s.jump || length < 2 || length > JumpMost+1 || t.Value < 1 || t.Value > s.near ||
			t.Value*unit > 254 {
			panic(fmt.Sprintf("a literal match of %d units %d back", length, t.Value))
		}
		s.put(2 * (length - 1))
		s.put(s.offsetByte(t.Value))
		s.putUnit(t.Span)
	case Match:
		offset := t.Value
		if offset < 1 || offset*unit > FarMost {
			panic(fmt.Sprintf("a match %d units back", offset))
		}
		s.put(s.control(length))
		if offset <= s.near {
			s.put(s.offsetByte(offset))
		} else {
			s.put(0)
			s.putWord(65536 - offset*unit)
		}
	case Copy:
		back := start + 4 - t.Value
		if back > BackMost || t.Value < 0 || t.Value+length*unit > start {
			panic(fmt.Sprintf("a copy %d bytes back", back))
		}
		s.put(s.control(length))
		s.put(0)
		s.putWord(back)
	case Call:
		back := start + 4 - t.Value
		if back < 1 || back > BackMost || t.Span < 1 || t.Span > SpanMost {
			panic(fmt.Sprintf("a call %d bytes back", back))
		}
		s.put(0)
		s.put(t.Span)
		s.putWord(back)
	case Loop:
		offset := t.Value * unit
		if offset < 1 || offset > FarMost {
			panic(fmt.Sprintf("a loop %d bytes back", offset))
		}
		s.put(0)
		s.put(0)
		s.putWord(65536 - offset)
	case End:
		s.put(0)
		s.put(0)
		s.put(0)
		s.put(0)
	}
	return start
}

func checkLength(length int) {
	if length < 1 || length > MatchMost {
		panic(fmt.Sprintf("a match or a copy of %d", length))
	}
}
