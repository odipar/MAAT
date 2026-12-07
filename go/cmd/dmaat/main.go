// Command dmaat unpacks a MAAT file with the reference decoder: standard
// input in, standard output out, the report on standard error.
// doc/tools.md.
package main

import (
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"

	"github.com/odipar/maat/go/maat"
)

const usage = `Usage: dmaat [-rN] [-silent] < input.maat > output
  -rN     Play a looping stream's loop N times: the whole pass, then
          N-1 repeats of its loop section (default 1, the pass)
  -silent Leave the report off standard error
The output is padded to a whole number of units.`

func fail(message string) {
	fmt.Fprintln(os.Stderr, "Error: "+message)
	os.Exit(1)
}

func main() {
	silent, passes := false, 1
	args := os.Args[1:]
	i := 0
	for ; i < len(args) && strings.HasPrefix(args[i], "-"); i++ {
		switch {
		case args[i] == "-silent":
			silent = true
		case strings.HasPrefix(args[i], "-r"):
			value, err := strconv.Atoi(args[i][2:])
			if err != nil || value < 1 {
				fail("Invalid parameter value " + args[i][2:])
			}
			passes = value
		default:
			fail("Invalid parameter " + args[i])
		}
	}
	if i != len(args) {
		fmt.Fprintln(os.Stderr, usage)
		os.Exit(1)
	}
	if !silent {
		fmt.Fprintf(os.Stderr, "DMAAT: a byte-coded LZ unpacker, format version %d, by Robbert van Dalen\n", maat.Version)
	}
	in, err := io.ReadAll(os.Stdin)
	if err != nil {
		fail("Cannot read standard input")
	}
	file, err := maat.Read(in)
	if err != nil {
		fail(err.Error())
	}
	out, err := maat.Decode(file, passes)
	if err != nil {
		fail(err.Error())
	}
	if _, err := os.Stdout.Write(out); err != nil {
		fail("Cannot write standard output")
	}
	if !silent {
		bytesWord := "bytes"
		if len(out) == 1 {
			bytesWord = "byte"
		}
		rewound := ""
		if file.Rewind >= 0 {
			rewound = fmt.Sprintf(", looping by rewind from byte %d", file.Rewind)
		}
		played := ""
		if passes != 1 {
			played = fmt.Sprintf(", played %d times", passes)
		}
		fmt.Fprintf(os.Stderr, "Unpacked %d bytes into %d %s, k=%d%s%s\n", len(in), len(out),
			bytesWord, file.Unit, rewound, played)
	}
}
