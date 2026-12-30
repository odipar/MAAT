// Command dmaat unpacks a MAAT file with the reference decoder: standard
// input in, standard output out, the report on standard error.
// doc/tools.md.
package main

import (
	"bytes"
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"

	"github.com/odipar/maat/go/internal/help"
	"github.com/odipar/maat/go/maat"
)

const usage = `Usage: dmaat [-rN] [-silent] < input.maat > output
  -rN     Play a looping stream's loop N times: the whole pass, then
          N-1 repeats of its loop section (default 1, the pass)
  -silent Leave the report off standard error
  -help   This text, as do -h and --help
  -version
          The release
The output is padded to a whole number of units, and that of a file of
version 5 is its columns, one after another.`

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

func main() {
	silent, passes := false, 1
	args := os.Args[1:]
	if help.Printed("dmaat", usage, args) {
		return
	}
	i := 0
	for ; i < len(args) && strings.HasPrefix(args[i], "-"); i++ {
		switch {
		case args[i] == "-silent":
			silent = true
		case strings.HasPrefix(args[i], "-r"):
			value, err := strconv.ParseInt(args[i][2:], 10, 32)
			if err != nil || value < 1 {
				wrong("Invalid parameter value " + args[i][2:])
			}
			passes = int(value)
		default:
			wrong("Invalid parameter " + args[i])
		}
	}
	if i != len(args) {
		fmt.Fprintln(os.Stderr, usage)
		os.Exit(2)
	}
	if !silent {
		fmt.Fprintf(os.Stderr, "DMAAT: a byte-coded LZ unpacker, format versions %d to %d, by Robbert van Dalen\n",
			maat.FlatVersion, maat.RowVersion)
	}
	in, err := io.ReadAll(os.Stdin)
	if err != nil {
		wrong("Cannot read standard input")
	}
	var out []byte
	unit, looping := 0, ""
	if maat.IsRows(in) {
		file, err := maat.ReadRows(in)
		if err != nil {
			fail(err.Error())
		}
		columns, err := maat.DecodeRows(file, passes)
		if err != nil {
			fail(err.Error())
		}
		out, unit = bytes.Join(columns, nil), file.Unit
		looping = fmt.Sprintf(", %d columns", len(columns))
		if file.Loop >= 0 {
			looping += fmt.Sprintf(", looping from byte %d", file.Loop)
		}
	} else {
		file, err := maat.Read(in)
		if err != nil {
			fail(err.Error())
		}
		if out, err = maat.Decode(file, passes); err != nil {
			fail(err.Error())
		}
		unit = file.Unit
		if file.Rewind >= 0 {
			looping = fmt.Sprintf(", looping by rewind from byte %d", file.Rewind)
		}
	}
	if _, err := os.Stdout.Write(out); err != nil {
		wrong("Cannot write standard output")
	}
	if !silent {
		bytesWord := "bytes"
		if len(out) == 1 {
			bytesWord = "byte"
		}
		played := ""
		if passes != 1 {
			played = fmt.Sprintf(", played %d times", passes)
		}
		fmt.Fprintf(os.Stderr, "Unpacked %d bytes into %d %s, k=%d%s%s\n", len(in), len(out),
			bytesWord, unit, looping, played)
	}
}
