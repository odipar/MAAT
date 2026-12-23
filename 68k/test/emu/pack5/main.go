// Command pack5 packs the columns of a table to a file of version 5 with
// every option of maat.RowOptions, for test_maat_rows.py: standard input is
// the columns, one after another, and standard output the file. The cycles
// the packer counts go to standard error.
//
//	pack5 [-cN] [-kK] [-nN] [-fF] [-rR] [-wW] [-dD] [-passesN] [-plain] [-pairs]
//
// -c is the number of columns, -k the unit size, -n the ring and -f the
// refill in bytes, and -r the byte of a column where the loop begins. The
// state on standard error is that of values of a byte.
package main

import (
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"

	"github.com/odipar/maat/go/maat"
)

func main() {
	o, columns := maat.DefaultRowOptions(), 1
	fields := []struct {
		name string
		at   *int
	}{{"-passes", &o.Passes}, {"-c", &columns}, {"-k", &o.Unit}, {"-n", &o.Ring}, {"-f", &o.Refill},
		{"-r", &o.Loop}, {"-w", &o.Weight}, {"-d", &o.Depth}}
arguments:
	for _, arg := range os.Args[1:] {
		if arg == "-plain" || arg == "-pairs" {
			o.Plain, o.Pairs = o.Plain || arg == "-plain", o.Pairs || arg == "-pairs"
			continue
		}
		for _, field := range fields {
			if text, ok := strings.CutPrefix(arg, field.name); ok {
				value, err := strconv.Atoi(text)
				check(err)
				*field.at = value
				continue arguments
			}
		}
		check(fmt.Errorf("the argument %s", arg))
	}
	input, err := io.ReadAll(os.Stdin)
	check(err)
	if columns < 1 || len(input)%columns != 0 {
		check(fmt.Errorf("%d bytes in %d columns", len(input), columns))
	}
	table := make([][]byte, columns)
	size := len(input) / columns
	for j := range table {
		table[j] = input[j*size : (j+1)*size]
	}
	result, err := maat.PackRows(table, o)
	check(err)
	fmt.Fprintf(os.Stderr, "ring %d stream %d tokens %d calls %d depth %d cycles %d stride %d state %d\n",
		result.Ring, result.Stream, result.Tokens, result.Calls, result.Depth, result.Cycles,
		result.Stride, maat.RowStateBytes(columns, result.Depth, result.Refill, result.Ring, result.Stride))
	_, err = os.Stdout.Write(result.File)
	check(err)
}

func check(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, "pack5:", err)
		os.Exit(1)
	}
}
