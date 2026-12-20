// Command pack4 packs standard input as a MAAT file of version 4 on
// standard output, for test_maat_fast.py:
//
//	pack4 [-kK] [-mN] [-rR] [-dD] [-fF -wW] < input > output.maat
//
// -k, -m, -r and -d are the switches of maat. -f is the refill of the
// decoder in units and -w the weight of the parse in cycles a byte, 0 for
// bytes alone, through a ring of the reach.
package main

import (
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"

	"github.com/odipar/maat/go/maat"
)

func fail(message string) {
	fmt.Fprintln(os.Stderr, "pack4: "+message)
	os.Exit(1)
}

func number(text string, least int) int {
	value, err := strconv.Atoi(text)
	if err != nil || value < least {
		fail("invalid value " + text)
	}
	return value
}

func main() {
	unit, reach, loop, depth, refill, weight := 2, 0, -1, maat.Depth, 0, 0
	for _, arg := range os.Args[1:] {
		switch {
		case strings.HasPrefix(arg, "-k"):
			unit = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-m"):
			reach = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-r"):
			loop = number(arg[2:], 0)
		case strings.HasPrefix(arg, "-d"):
			depth = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-f"):
			refill = number(arg[2:], 1)
		case strings.HasPrefix(arg, "-w"):
			weight = number(arg[2:], 0)
		default:
			fail("invalid switch " + arg)
		}
	}
	if problem := maat.CheckUnit(unit); problem != "" {
		fail(problem)
	}
	input, err := io.ReadAll(os.Stdin)
	if err != nil {
		fail("cannot read standard input")
	}
	o := maat.DefaultOptions(unit)
	if reach > 0 {
		o.Reach = reach
	}
	o.Loop, o.Depth, o.Version = loop, depth, maat.ProtoVersion
	o.Near, o.Longest, o.LongestRun = maat.JumpNearMost(unit), maat.JumpMost, maat.JumpRunMost
	if weight > 0 {
		o.Weight, o.Refill, o.Ring = weight, refill, o.Reach
	}
	result, err := maat.Pack(input, o)
	if err != nil {
		fail(err.Error())
	}
	if _, err := os.Stdout.Write(result.File); err != nil {
		fail("cannot write standard output")
	}
}
