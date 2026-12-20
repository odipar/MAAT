// Command maat packs a file into a MAAT file: standard input in, standard
// output out, the report on standard error. doc/tools.md.
package main

import (
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"

	"github.com/odipar/maat/go/maat"
)

const usage = `Usage: maat [-kK] [-mN] [-pP -tC] [-rR] [-dD] [-plain] [-silent] < input > output.maat
  -kK     Unit size: 1, 2 or 4 bytes (default 2). Lengths and
          offsets count units, so the output is padded to a
          whole number of them
  -mN     Reach: a match goes back at most N units, and a ring
          of N*K bytes decodes the stream (default 256/K, a
          ring of 256 bytes)
  -pP     Period: a caller refills P units at a time
  -tC     Cap: at most C tokens begin in one period (with -p)
  -rR     Loop: after the last unit, the output continues
          from unit R, forever
  -dD     Depth: at most D calls open at once; a span may
          contain calls where D is above 1 (default 6)
  -plain  Leave out copies and calls
  -silent Leave the report off standard error`

func fail(message string) {
	fmt.Fprintln(os.Stderr, "Error: "+message)
	os.Exit(1)
}

func number(text string, least int) int {
	value, err := strconv.Atoi(text)
	if err != nil || value < least {
		fail("Invalid parameter value " + text)
	}
	return value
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
	unit, reach, period, capped, loop := unitSize, -1, 0, 0, -1
	depth := maat.Depth
	plain, silent := false, false
	args := os.Args[1:]
	i := 0
	for ; i < len(args) && strings.HasPrefix(args[i], "-"); i++ {
		arg := args[i]
		switch {
		case arg == "-silent":
			silent = true
		case arg == "-plain":
			plain = true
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
		default:
			fail("Invalid parameter " + arg)
		}
	}
	if i != len(args) {
		fmt.Fprintln(os.Stderr, usage)
		os.Exit(1)
	}
	if (period == 0) != (capped == 0) {
		fail("-p and -t go together")
	}
	if problem := maat.CheckUnit(unit); problem != "" {
		fail(problem)
	}
	if reach < 0 {
		reach = ring / unit
	}
	if !silent {
		fmt.Fprintf(os.Stderr, "MAAT: a byte-coded LZ packer, format version %d, by Robbert van Dalen\n", maat.Version)
	}
	input, err := io.ReadAll(os.Stdin)
	if err != nil {
		fail("Cannot read standard input")
	}
	result, err := maat.Pack(input, maat.Options{Unit: unit, Reach: reach, Period: period,
		Cap: capped, Loop: loop, Calls: !plain, Copies: !plain, Depth: depth})
	if err != nil {
		fail(err.Error())
	}
	if _, err := os.Stdout.Write(result.File); err != nil {
		fail("Cannot write standard output")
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
	fmt.Fprintf(os.Stderr, "Packed %s%s into %d (%.1f%%): %s, %d copies, %d calls %d deep%s%s\n",
		count(len(input), "byte", "bytes"), padded, len(result.File),
		100.0*float64(len(result.File))/float64(len(input)),
		count(result.Tokens, "token", "tokens"), result.Copies, result.Calls, result.Depth,
		capping, looping)
	if result.Rewind >= 0 {
		fmt.Fprintf(os.Stderr, "The loop is longer than the reach of %d units, so the decoder"+
			" does not loop it alone: save its registers at unit %d and restore them"+
			" at unit %d, every pass\n", reach, loop, result.Size/unit)
	}
}
