// Command pack5 packs the columns of a table to a file of version 5 with
// every option of maat.RowOptions, for test_maat_rows.py: standard input is
// the columns, one after another, and standard output the file. The cycles
// the packer counts go to standard error.
//
//	pack5 [-cN] [-kK] [-nN] [-fF] [-rR] [-wW] [-dD] [-passesN] [-plain] [-pairs]
//	      [-noadded[N]] [-extraN] [-widthN] [-busyN,N,...]
//
// -c is the number of columns, -k the unit size, -n the ring and -f the
// refill in bytes, and -r the byte of a column where the loop begins. -extra
// is the thousandths of the streams that a shorter longest row may add, -width
// the bytes of a value, and -busy the cycles of a caller in each row, from the
// first again where the table has more rows. The state on standard error is
// that of values of a byte, and the last word is the column at each place in
// the file.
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
	}{{"-passes", &o.Passes}, {"-c", &columns}, {"-k", &o.Unit}, {"-noadded", &o.Shorter}, {"-n", &o.Ring},
		{"-f", &o.Refill}, {"-r", &o.Loop}, {"-width", &o.Width}, {"-w", &o.Weight}, {"-d", &o.Depth},
		{"-extra", &o.Extra}}
	var busy []int
arguments:
	for _, arg := range os.Args[1:] {
		switch arg {
		case "-plain":
			o.Plain = true
			continue
		case "-pairs":
			o.Pairs = true
			continue
		case "-noadded":
			o.NoAdded = true
			continue
		}
		if text, ok := strings.CutPrefix(arg, "-busy"); ok {
			for _, word := range strings.Split(text, ",") {
				value, err := strconv.Atoi(word)
				check(err)
				busy = append(busy, value)
			}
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
	for n := 0; busy != nil && n < size/o.Width; n++ {
		o.Busy = append(o.Busy, busy[n%len(busy)])
	}
	result, err := maat.PackRows(table, o)
	check(err)
	order := make([]string, columns)
	for turn := range order {
		order[turn] = strconv.Itoa(turn)
		if result.Order != nil {
			order[turn] = strconv.Itoa(result.Order[turn])
		}
	}
	fmt.Fprintf(os.Stderr, "ring %d stream %d tokens %d calls %d depth %d cycles %d stride %d state %d"+
		" longest %d order %s\n", result.Ring, result.Stream, result.Tokens, result.Calls,
		result.Depth, result.Cycles, result.Stride,
		maat.RowStateBytes(columns, result.Depth, result.Refill, result.Ring, result.Stride),
		result.Longest, strings.Join(order, ","))
	_, err = os.Stdout.Write(result.File)
	check(err)
}

func check(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, "pack5:", err)
		os.Exit(1)
	}
}
