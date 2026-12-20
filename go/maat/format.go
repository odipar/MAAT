// Package maat packs and unpacks the MAAT format, byte for byte as the Java
// tree of this repository does: doc/SPEC.md defines the format, and
// GoParityTest reads the two trees against each other.
package maat

import (
	"encoding/binary"
	"fmt"
)

// The header and the limits of the format, as MaatFormat defines them.
const (
	Magic        = 0x4D410000 // 'MA', the top half of every signature
	Version      = 3          // the third byte of the signature of a file whose spans contain calls
	NestVersion  = 2          // a file whose spans contain calls, a frame a call
	FlatVersion  = 1          // the version of a file whose spans do not contain a call
	ProtoVersion = 4          // the jump form of proto/README.md at k = 2, with a repeat and a literal match
	HeaderSize   = 20         // the bytes before the stream
	NoRewind     = -1         // the rewind field of a stream without a rewind
	MatchMost    = 127        // the longest match, copy or call of one token, in units
	RunMost      = 64         // the longest literal run at k = 1, and of a repeat
	WideRunMost  = 255        // the longest literal run at k = 2 or 4, in units
	NearMost     = 255        // the furthest offset of the one-byte form, in units
	FarMost      = 32768      // the furthest offset a match reaches, in bytes
	BackMost     = 32767      // the furthest a copy or a span begins before its token ends
	SpanMost     = 255        // the most stream bytes one call replays
	DepthMost    = 255        // the largest D, the most frames open at once
	offsetRewind = 8
	offsetDepth  = 18
)

// The limits of the jump form of version 4, in units: a match, copy or
// repeat, and the match of a literal match; a literal run; and the offset
// of the one-byte form.
const (
	JumpMost     = 63
	JumpRunMost  = 127
	JumpNearMost = 127
)

// Signature is magic, version and k in one long, of a file of D = depth.
func Signature(unit, depth int) uint32 {
	return SignatureOf(unit, VersionOf(depth))
}

// SignatureOf is magic, version and k in one long.
func SignatureOf(unit, version int) uint32 {
	return Magic | uint32(version)<<8 | uint32(unit)
}

// VersionOf is the version a file of D = depth is written as where its
// Version is 0: version 3 above a D of 1, and version 1 at 1.
func VersionOf(depth int) int {
	if depth > 1 {
		return Version
	}
	return FlatVersion
}

// IsUnitSize reports whether unit is 1, 2 or 4.
func IsUnitSize(unit int) bool {
	return unit == 1 || unit == 2 || unit == 4
}

// CheckUnit is the reason unit is an error, or an empty string.
func CheckUnit(unit int) string {
	if IsUnitSize(unit) {
		return ""
	}
	return fmt.Sprintf("unit size %d is not 1, 2 or 4", unit)
}

// RunMostAt is the longest literal run of one token at unit size unit.
func RunMostAt(unit int) int {
	if unit == 1 {
		return RunMost
	}
	return WideRunMost
}

// RunHead is the bytes of a literal run before its literals.
func RunHead(unit int) int {
	if unit == 1 {
		return 1
	}
	return 2
}

// ReachMost is the widest reach at unit size unit, in units.
func ReachMost(unit int) int {
	return FarMost / unit
}

// File is a file read back: the unit size, the output size in bytes, the
// rewind point in bytes or NoRewind, the reach in units, the period and the
// cap, D, the format version, and the stream. A Depth of 0 is a D of 1, and
// a Version of 0 is VersionOf(D).
type File struct {
	Unit, Size, Rewind, Reach, Period, Cap, Depth, Version int
	Stream                                                 []byte
}

// D is the most frames open at once: Depth, or 1 where Depth is 0.
func (f File) D() int {
	return max(f.Depth, 1)
}

// FormatVersion is Version, or VersionOf(D) where Version is 0.
func (f File) FormatVersion() int {
	if f.Version != 0 {
		return f.Version
	}
	return VersionOf(f.D())
}

// Write returns the header and the stream, as a file.
func Write(f File) []byte {
	out := make([]byte, HeaderSize+len(f.Stream))
	binary.BigEndian.PutUint32(out[0:], SignatureOf(f.Unit, f.FormatVersion()))
	binary.BigEndian.PutUint32(out[4:], uint32(f.Size))
	binary.BigEndian.PutUint32(out[offsetRewind:], uint32(int32(f.Rewind)))
	binary.BigEndian.PutUint16(out[12:], uint16(f.Reach))
	binary.BigEndian.PutUint16(out[14:], uint16(f.Period))
	binary.BigEndian.PutUint16(out[16:], uint16(f.Cap))
	if f.FormatVersion() != FlatVersion {
		binary.BigEndian.PutUint16(out[offsetDepth:], uint16(f.D()))
	}
	copy(out[HeaderSize:], f.Stream)
	return out
}

// Read reads a file and checks the header, with the reason where the bytes
// are not a MAAT file of version 1, 2 or 3, or of version 4 at k = 2.
func Read(b []byte) (File, error) {
	if len(b) < HeaderSize {
		return File{}, fmt.Errorf("too short to be a MAAT file")
	}
	signature := binary.BigEndian.Uint32(b)
	if signature&0xFFFF0000 != Magic {
		return File{}, fmt.Errorf("not a MAAT file")
	}
	version := int(signature >> 8 & 0xFF)
	unit := int(signature & 0xFF)
	if version != FlatVersion && version != NestVersion && version != Version &&
		(version != ProtoVersion || unit != 2) {
		return File{}, fmt.Errorf("MAAT format version %d, not %d, %d or %d", version,
			FlatVersion, NestVersion, Version)
	}
	if problem := CheckUnit(unit); problem != "" {
		return File{}, fmt.Errorf("%s", problem)
	}
	size := int(int32(binary.BigEndian.Uint32(b[4:])))
	if size <= 0 || size%unit != 0 {
		return File{}, fmt.Errorf("output size %d is not a whole number of %d-byte units", size, unit)
	}
	rewind := int(int32(binary.BigEndian.Uint32(b[offsetRewind:])))
	if rewind != NoRewind && (rewind < 0 || rewind >= size || rewind%unit != 0) {
		return File{}, fmt.Errorf("rewind point %d is not a unit of the output", rewind)
	}
	reach := int(binary.BigEndian.Uint16(b[12:]))
	if reach < 1 || reach > ReachMost(unit) {
		return File{}, fmt.Errorf("reach %d is not 1..%d units", reach, ReachMost(unit))
	}
	period := int(binary.BigEndian.Uint16(b[14:]))
	capped := int(binary.BigEndian.Uint16(b[16:]))
	if (period == 0) != (capped == 0) {
		return File{}, fmt.Errorf("a period of %d with a cap of %d", period, capped)
	}
	depth := int(binary.BigEndian.Uint16(b[offsetDepth:]))
	if version == FlatVersion && depth != 0 {
		return File{}, fmt.Errorf("bytes 18 and 19 of a header of version 1 are not zero")
	}
	if version != FlatVersion && (depth < 1 || depth > DepthMost) {
		return File{}, fmt.Errorf("a D of %d is not 1..%d", depth, DepthMost)
	}
	stream := append([]byte(nil), b[HeaderSize:]...)
	return File{unit, size, rewind, reach, period, capped, max(depth, 1), version, stream}, nil
}

// Split returns the input as k-byte units, big-endian, padded with zeros
// to a whole number of units.
func Split(data []byte, unit int) []uint32 {
	count := (len(data) + unit - 1) / unit
	units := make([]uint32, count)
	for i := range units {
		var value uint32
		for at := i * unit; at < i*unit+unit; at++ {
			value <<= 8
			if at < len(data) {
				value |= uint32(data[at])
			}
		}
		units[i] = value
	}
	return units
}

// PaddedLength is the padded length in bytes: the output of a decoder.
func PaddedLength(length, unit int) int {
	return (length + unit - 1) / unit * unit
}
