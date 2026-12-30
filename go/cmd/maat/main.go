// Command maat packs a file into a MAAT file: standard input in, standard
// output out, the report on standard error. doc/tools.md.
package main

import (
	"fmt"
	"io"
	"math"
	"os"
	"strconv"
	"strings"

	"github.com/odipar/maat/go/internal/help"
	"github.com/odipar/maat/go/maat"
)

const usage = `Usage: maat [-kK] [-mN] [-pP -tC | -fF | -cC [-fF] [-pairs] [-extraN]
            [-busyN,N,...] [-wW] [-noadded[N]]] [-rR] [-dD] [-plain]
            [-silent]
            < input > output.maat
  -kK     Unit size: 1, 2 or 4 bytes (default 2). Lengths and
          offsets count units, so the output is padded to a
          whole number of them
  -mN     Reach: a match goes back at most N units, and a ring
          of N*K bytes decodes the stream (default 256/K, a
          ring of 256 bytes)
  -pP     Period: a caller refills P units at a time
  -tC     Cap: at most C tokens begin in one period (with -p)
  -fF     Fast: version 4 for 68k/MAAT_fast.S, refilled F
          units a call, 1 to 32 at K = 1 and to 16 at K = 2
          or 4; the ring of -m is at most 256 bytes
  -cC     Columns: version 5 for 68k/MAAT_rows.S. The input is
          C columns of one length, one after another. K is 1 or
          2 (default 1), a refill of F units is 16 or 32 bytes
          (default 16 bytes), and without -m the ring is the
          best one from 64 to 256 bytes
  -rR     Loop: after the last unit, the output continues
          from unit R, forever
  -dD     Depth: at most D calls open at once; a span may
          contain calls where D is above 1 (default 6)
  -plain  Leave out copies and calls
  -pairs  Two rings a page (with -c): a ring of up to 128 bytes
          is for the reader of MAAT_STRIDE = 128, and without
          -m the best ring is that of the file with its state
  -extraN A shorter longest row (with -c): the streams are at
          most N thousandths longer, 0 to 1000
  -busyN,N,...
          The cycles of the caller in each row (with -c), over
          again from the first where the table has more rows:
          the packer selects the order of the columns for the
          shortest longest row
  -wW     Width (with -c): a row is W bytes of each column, 1, 2
          or 4 (default 1)
  -noadded[N]
          Leave out the added match (with -c), for the reader of
          MAAT_ADDED = 0, which is shorter: by N bytes, where N
          is there, and the file with the fewest bytes together
          with its reader and its state is written
  -silent Leave the report off standard error
  -help   This text, as do -h and --help
  -version
          The release`

// fail reports an error in the input, and exits with 1.
func fail(message string) {
	fmt.Fprintln(os.Stderr, "Error: "+message)
	os.Exit(1)
}

// wrong reports a wrong flag, or a read or a write that failed, and exits
// with 2.
func wrong(message string) {
	fmt.Fprintln(os.Stderr, "Error: "+message)
	os.Exit(2)
}

func number(text string, least int) int {
	value, err := strconv.ParseInt(text, 10, 32)
	if err != nil || int(value) < least {
		wrong("Invalid parameter value " + text)
	}
	return int(value)
}

// times is the value of a flag in units as a count of bytes, of 32 bits as in
// the other trees.
func times(value, unit int) int {
	if value > math.MaxInt32/unit {
		wrong(fmt.Sprintf("Invalid parameter value %d", value))
	}
	return value * unit
}

// percent is packed bytes as a percentage of size bytes, to a tenth, with a
// tie rounded up.
func percent(packed, size int) string {
	tenths := (2000*int64(packed) + int64(size)) / (2 * int64(size))
	return fmt.Sprintf("%d.%d%%", tenths/10, tenths%10)
}

func count(n int, one, many string) string {
	if n == 1 {
		return fmt.Sprintf("%d %s", n, one)
	}
	return fmt.Sprintf("%d %s", n, many)
}

// The unit size without -k, and the ring without -m, in bytes: a reach of
// ring/K units.
const unitSize, ring = 2, 256

func main() {
	unit, reach, period, capped, loop := 0, -1, 0, 0, -1
	depth, refill, columns := maat.Depth, 0, 0
	plain, pairs, silent, noAdded := false, false, false, false
	extra, width, shorter, busy, ofRows := 0, 1, 0, []int(nil), ""
	args := os.Args[1:]
	if help.Printed("maat", usage, args) {
		return
	}
	i := 0
	for ; i < len(args) && strings.HasPrefix(args[i], "-"); i++ {
		arg := args[i]
		switch {
		case arg == "-silent":
			silent = true
		case arg == "-plain":
			plain = true
		case arg == "-pairs":
			pairs, ofRows = true, "-pairs"
		case arg == "-noadded":
			noAdded, ofRows = true, "-noadded"
		case strings.HasPrefix(arg, "-noadded"):
			shorter, ofRows = number(arg[8:], 1), "-noadded"
		case strings.HasPrefix(arg, "-extra"):
			extra, ofRows = number(arg[6:], 0), "-extra"
		case strings.HasPrefix(arg, "-busy"):
			busy, ofRows = []int{}, "-busy"
			for _, cycles := range strings.Split(arg[5:], ",") {
				busy = append(busy, number(cycles, 0))
			}
		case strings.HasPrefix(arg, "-w"):
			width, ofRows = number(arg[2:], 1), "-w"
		case strings.HasPrefix(arg, "-k"):
			unit = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-m"):
			reach = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-p"):
			period = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-t"):
			capped = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-r"):
			loop = number(arg[2:], 0)
		case strings.HasPrefix(arg, "-d"):
			depth = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-f"):
			refill = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-c"):
			columns = number(arg[2:], 1)
		default:
			wrong("Invalid parameter " + arg)
		}
	}
	if i != len(args) {
		fmt.Fprintln(os.Stderr, usage)
		os.Exit(2)
	}
	if (period == 0) != (capped == 0) {
		wrong("-p and -t go together")
	}
	if (refill > 0 || columns > 0) && period > 0 {
		wrong("-f and -c go without -p and -t")
	}
	if ofRows != "" && columns == 0 {
		wrong(ofRows + " goes with -c")
	}
	if columns > 0 {
		o := maat.DefaultRowOptions()
		o.Depth, o.Plain, o.Pairs, o.Extra, o.Width, o.Busy = depth, plain, pairs, extra, width, busy
		o.NoAdded, o.Shorter = noAdded, shorter
		rows(o, columns, unit, reach, refill, loop, silent)
		return
	}
	if unit == 0 {
		unit = unitSize
	}
	if problem := maat.CheckUnit(unit); problem != "" {
		wrong(problem)
	}
	if reach < 0 {
		reach = ring / unit
	}
	if !silent {
		versions := fmt.Sprintf("versions %d and %d", maat.FlatVersion, maat.Version)
		if refill > 0 {
			versions = fmt.Sprintf("version %d", maat.JumpVersion)
		}
		fmt.Fprintf(os.Stderr, "MAAT: a byte-coded LZ packer, format %s, by Robbert van Dalen\n", versions)
	}
	input, err := io.ReadAll(os.Stdin)
	if err != nil {
		wrong("Cannot read standard input")
	}
	o := maat.Options{Unit: unit, Reach: reach, Period: period, Cap: capped, Loop: loop,
		Calls: !plain, Copies: !plain, Depth: depth}
	if refill > 0 {
		if o, err = maat.JumpOptions(unit, times(reach, unit), refill); err != nil {
			fail(err.Error())
		}
		o.Loop, o.Depth, o.Calls, o.Copies = loop, depth, !plain, !plain
	}
	result, err := maat.Pack(input, o)
	if err != nil {
		fail(err.Error())
	}
	if _, err := os.Stdout.Write(result.File); err != nil {
		wrong("Cannot write standard output")
	}
	if silent {
		return
	}
	padded := ""
	if result.Size != len(input) {
		padded = fmt.Sprintf(" padded to %d", result.Size)
	}
	capping := ""
	if capped != 0 {
		capping = fmt.Sprintf(", at most %d tokens a period of %d", result.MostReads, period)
	}
	looping := ""
	if result.LoopUnits > 0 {
		looping = fmt.Sprintf(", loops from unit %d", loop)
	} else if result.Rewind >= 0 {
		looping = fmt.Sprintf(", loops from unit %d by rewind", loop)
	}
	fmt.Fprintf(os.Stderr, "Packed %s%s into %d (%s): %s, %d copies, %d calls %d deep%s%s\n",
		count(len(input), "byte", "bytes"), padded, len(result.File),
		percent(len(result.File), len(input)),
		count(result.Tokens, "token", "tokens"), result.Copies, result.Calls, result.Depth,
		capping, looping)
	if result.Rewind >= 0 {
		fmt.Fprintf(os.Stderr, "The loop is longer than the reach of %d units, so the decoder"+
			" does not loop it alone: save its registers at unit %d and restore them"+
			" at unit %d, every pass\n", reach, loop, result.Size/unit)
	}
}

// rows packs the columns of a table to a file of version 5. A unit, a reach
// and a refill that are not set are 0, -1 and 0. The Busy of the options is
// that of the flag, as short or as long as it is there.
func rows(o maat.RowOptions, columns, unit, reach, refill, loop int, silent bool) {
	if unit > 0 {
		o.Unit = unit
	}
	if !maat.RowUnit(o.Unit) {
		wrong(fmt.Sprintf("unit size %d is not 1 or 2", o.Unit))
	}
	if reach > 0 {
		o.Ring = times(reach, o.Unit)
	}
	if refill > 0 {
		o.Refill = times(refill, o.Unit)
	}
	if loop >= 0 {
		o.Loop = times(loop, o.Unit)
	}
	if !silent {
		fmt.Fprintf(os.Stderr, "MAAT: a byte-coded LZ packer, format version %d, by Robbert van Dalen\n",
			maat.RowVersion)
	}
	input, err := io.ReadAll(os.Stdin)
	if err != nil {
		wrong("Cannot read standard input")
	}
	if columns > maat.RowColumnsMost {
		wrong(fmt.Sprintf("%d columns are not 1..%d", columns, maat.RowColumnsMost))
	}
	if len(input)%columns != 0 {
		fail(fmt.Sprintf("%d bytes are not %d columns of one length", len(input), columns))
	}
	size := len(input) / columns
	table := make([][]byte, columns)
	for j := range table {
		table[j] = input[j*size : (j+1)*size]
	}
	if busy := o.Busy; busy != nil {
		o.Busy = make([]int, size/o.Width)
		for n := range o.Busy {
			o.Busy[n] = busy[n%len(busy)]
		}
	}
	result, err := maat.PackRows(table, o)
	if err != nil {
		fail(err.Error())
	}
	if _, err := os.Stdout.Write(result.File); err != nil {
		wrong("Cannot write standard output")
	}
	if silent {
		return
	}
	padded, paired, looping := "", "", ""
	if result.Stride == maat.RowPairMost {
		paired = ", two a page"
	}
	if result.Size != size {
		padded = fmt.Sprintf(" padded to %d", result.Size)
	}
	if loop >= 0 {
		looping = fmt.Sprintf(", loops from unit %d", loop)
	}
	fmt.Fprintf(os.Stderr, "Packed %s of %s%s into %d (%s): a ring of %d bytes%s, %s, %d calls %d deep%s\n",
		count(columns, "column", "columns"), count(size, "byte", "bytes"), padded, len(result.File),
		percent(len(result.File), len(input)), result.Ring, paired,
		count(result.Tokens, "token", "tokens"), result.Calls, result.Depth, looping)
	fmt.Fprintf(os.Stderr, "The longest row is %d cycles\n", result.Longest)
	if o.Busy != nil {
		fmt.Fprintf(os.Stderr, "The columns in the file: %s\n",
			strings.Join(strings.Fields(strings.Trim(fmt.Sprint(result.Order), "[]")), ", "))
	}
}
