// Command repack packs every live column of DTX4 and DTX5 tune files again
// as a MAAT file whose header records the period of the table in units,
// for the rig of proto/. Usage:
//
//	repack [-p rows] [-n bytes] [-k unit] [-fast] [-v4] [-w weight] [-passes n] out-dir tune.ymxr...
//
// -p is the period in rows and -n the ring in bytes, both the writer's
// where they are 0; the reach is the ring. -k packs at that unit size, the
// tune's where it is 0. -fast keeps every token inside the jump form of
// proto/MAAT_fast.S: one-byte offsets of at most 254 bytes, matches and
// copies of at most 63 units and literal runs of at most 127. -v4 writes
// version 4 of proto/README.md: the jump form, inside the limits of -fast,
// with the repeat and the literal match. -w is the weight of the parse in
// cycles a byte, 0 for bytes alone; where it is not set it is 128 at -v4
// and 0 otherwise. -passes parses up to n
// times, each pass after the first planned with the calls of the pass
// before, and keeps the cheapest. Each column is written to out-dir as
// tune-cNN.maat, at -v4 with the column beside it as tune-cNN.col, and a
// line a tune is printed.
package main

import (
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/odipar/dtx/go/dtx"
	"github.com/odipar/maat/go/maat"
	"github.com/odipar/ymxr/go/ymxr"
)

// v4Weight is the weight of the parse at -v4 where -w is not set: of the
// weights proto/README.md compares, the one with the least sum of the
// changes of stream bytes and cycles an output byte, as the mean of the
// tunes.
const v4Weight = 128

func main() {
	rows := flag.Int("p", 0, "the period in rows, 0 for the writer's")
	ringBytes := flag.Int("n", 0, "the ring in bytes, 0 for the writer's")
	fast := flag.Bool("fast", false, "keep every token inside the jump form of proto/MAAT_fast.S")
	v4 := flag.Bool("v4", false, "write version 4: the jump form, with the repeat and the literal match")
	passes := flag.Int("passes", 0, "parse up to this many times, each pass after the first planned with the calls of the pass before")
	weight := flag.Int("w", -1, "the weight of the parse in cycles a byte, 0 for bytes alone; 128 at -v4 and 0 otherwise where it is not set")
	k := flag.Int("k", 0, "the unit size, 0 for the tune's")
	flag.Parse()
	if flag.NArg() < 2 {
		fmt.Fprintln(os.Stderr, "usage: repack [-p rows] [-n bytes] [-k unit] [-fast] [-v4] [-w weight] [-passes n] out-dir tune.ymxr...")
		os.Exit(2)
	}
	if *weight < 0 {
		*weight = 0
		if *v4 {
			*weight = v4Weight
		}
	}
	out := flag.Arg(0)
	for _, name := range flag.Args()[1:] {
		data, err := os.ReadFile(name)
		check(err)
		f, err := ymxr.Read(data)
		check(err)
		h, err := dtx.ReadHeader(f.Packed)
		check(err)
		p, err := dtx.ReadPayload4(f.Packed, h)
		check(err)
		t := f.Table
		unit := p.Unit
		if *k > 0 {
			unit = *k
		}
		loop, err := dtx.Loop(t, unit)
		if err != nil && *k > 0 {
			fmt.Fprintf(os.Stderr, "%s: skipped at k = %d: %v\n", name, unit, err)
			continue
		}
		check(err)
		replayed := loop >= 0 && t.Rows()*t.Width()/unit-loop > p.Ring/unit
		period := *rows
		if period == 0 {
			period, err = dtx.PeriodOf(t.Rows(), t.Repeat(), t.Columns(), t.Width(),
				p.Ring, unit, replayed, p.Multiple)
			check(err)
		}
		ring := p.Ring
		if *ringBytes > 0 {
			ring = *ringBytes
		}
		if period*t.Width()%unit != 0 {
			check(fmt.Errorf("%s: a period of %d rows is not a whole number of units at k = %d",
				name, period, unit))
		}
		budget := period * t.Width() / unit
		base := strings.TrimSuffix(filepath.Base(name), ".ymxr")
		for c := 0; c < t.Columns(); c++ {
			if !p.IsLive(c) {
				continue
			}
			o := maat.DefaultOptions(unit)
			o.Reach = ring / unit
			o.Loop = loop
			o.Period, o.Cap = budget, 65535
			if *fast || *v4 {
				o.Near, o.Longest = maat.JumpNearMost(unit), maat.JumpMost
				o.LongestRun = min(maat.JumpRunMost, maat.RunMostAt(unit))
				if *v4 {
					o.LongestRun = maat.JumpRunMost
				}
			}
			if *weight > 0 {
				o.Weight, o.Refill, o.Ring = *weight, budget, ring/unit
			}
			if *v4 {
				o.Version = maat.ProtoVersion
			}
			o.Passes = *passes
			r, err := maat.Pack(t.Column(c), o)
			check(err)
			file := filepath.Join(out, fmt.Sprintf("%s-c%02d", base, c))
			check(os.WriteFile(file+".maat", r.File, 0o644))
			if *v4 {
				check(os.WriteFile(file+".col", t.Column(c), 0o644))
			}
		}
		fmt.Printf("%s: rows %d, columns %d, k %d, ring %d bytes, period %d rows, %d units\n",
			base, t.Rows(), t.Columns(), unit, ring, period, budget)
	}
}

func check(err error) {
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
