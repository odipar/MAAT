// Command pack packs the live columns of tables for proto/rows/rows.S. The
// parse weighs the cycles of that reader with the bytes: a token is priced at
// the weight times its bytes, plus its cycles in every refill it runs in.
// Usage:
//
//	pack [-k unit] [-p rows] [-n bytes[,bytes...]] [-w cycles] [-d depth]
//	    [-passes n] [-adds n] [-apart] [-loop share] [-norepeats] [-nolong]
//	    [-noskip] [-nocalls] [-j tables] [-v] columns-dir [packs-dir]
//
// A column is a file NN-cMM.col, register MM of table NN, a byte a row, as
// proto/rows/columns.py writes it. A table is written to packs-dir/NN.json
// for proto/rows/rig.py, and the sum of the tables is printed with their
// tokens by kind. The flags from -norepeats on leave a part of the format
// out, to measure what it is worth.
package main

import (
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
)

func main() {
	unit := flag.Int("k", 2, "the unit in bytes, 1 or 2")
	rows := flag.Int("p", 16, "the rows of a refill, a multiple of 4 up to 32")
	rings := flag.String("n", "256", "the ring in bytes, or one for each table")
	weight := flag.Int("w", 160, "the cycles a byte is priced at")
	depth := flag.Int("d", 6, "the most calls open at once")
	passes := flag.Int("passes", 4, "the passes, each planned with the calls of the pass before")
	adds := flag.Int("adds", 32, "k = 1: the control bytes of the added matches; 0 leaves them out at both k")
	apart := flag.Bool("apart", false, "a stream for each column, in place of one for the table")
	loop := flag.Float64("loop", -1, "the row where the loop begins, as a share of the table; without it the table ends")
	norepeats := flag.Bool("norepeats", false, "k = 1: leave out the repeats, and the added matches with them")
	nolong := flag.Bool("nolong", false, "leave out the long form")
	noskip := flag.Bool("noskip", false, "leave out the skip")
	nocalls := flag.Bool("nocalls", false, "leave out the calls")
	jobs := flag.Int("j", 2, "the tables packed at once")
	verbose := flag.Bool("v", false, "print a line a table")
	flag.Parse()
	if flag.NArg() < 1 || flag.NArg() > 2 {
		fail("usage: pack [flags] columns-dir [packs-dir]")
	}
	o := options{unit: *unit, weight: *weight, depth: *depth, tries: 64, passes: *passes,
		repeats: *unit == 1 && !*norepeats, long: !*nolong, skips: !*noskip, calls: !*nocalls}
	o.adds = *adds > 0 && (o.unit == 2 || o.repeats)
	if o.adds && o.unit == 1 {
		o.codes = *adds
	}
	switch {
	case *unit != 1 && *unit != 2:
		fail("the unit is 1 or 2, not %d", *unit)
	case *rows < 4 || *rows%4 != 0 || *rows > 32:
		fail("a refill is a multiple of 4 rows up to 32, not %d", *rows)
	case o.adds && *rows / *unit > 20:
		fail("a refill with added matches is at most 20 units, and %d rows are %d: use -adds 0", *rows, *rows / *unit)
	case o.codes > 47:
		fail("the added matches have at most 47 control bytes, not %d", o.codes)
	case *loop >= 1:
		fail("the loop begins inside the table, at a share below 1")
	}
	o.refill = *rows / *unit

	tables, order := columnsOf(flag.Arg(0))
	ringOf := ringsOf(*rings, *rows, len(order))
	out := make([]packed, len(order))
	gate := make(chan bool, max(1, *jobs))
	var wait sync.WaitGroup
	for i, name := range order {
		wait.Go(func() {
			gate <- true
			defer func() { <-gate }()
			o := o
			o.ring = ringOf[i] / o.unit
			var columns []*column
			for _, path := range tables[name] {
				columns = append(columns, load(path, o, *loop))
			}
			if !*apart {
				out[i] = pack(columns, o)
				return
			}
			for _, l := range columns {
				out[i].join(pack([]*column{l}, o))
			}
		})
	}
	wait.Wait()

	var all packed
	count := 0
	for i, name := range order {
		data, err := os.ReadFile(tables[name][0])
		check(err)
		count += len(data)
		if flag.NArg() == 2 {
			check(os.MkdirAll(flag.Arg(1), 0o755))
			text, err := json.Marshal(map[string]any{
				"unit": o.unit, "refill": *rows, "ring": ringOf[i],
				"repeats": when(o.repeats, 1), "adds": when(o.adds, max(1, o.codes)),
				"rows": len(data), "loop": loopRow(*loop, len(data), o.unit), "columns": tables[name],
				"starts": out[i].starts, "frames": out[i].frames, "cycles": out[i].cycles,
				"stream": hex.EncodeToString(out[i].stream)})
			check(err)
			check(os.WriteFile(filepath.Join(flag.Arg(1), name+".json"), text, 0o644))
		}
		if *verbose {
			fmt.Printf("%s: ring %d, columns %d, bytes %d, cycles of the slots a row %.1f, frames %d\n", name, ringOf[i],
				len(tables[name]), len(out[i].stream), float64(out[i].cycles)/float64(len(data)), out[i].frames)
		}
		all.join(out[i])
	}
	fmt.Printf("k %d, refill %d, ring %s, weight %d: stream bytes %d, cycles of the slots a row %.1f, frames %d\n",
		o.unit, *rows, *rings, o.weight, len(all.stream), float64(all.cycles)/float64(count), all.frames)
	var names []string
	for name := range all.kinds {
		names = append(names, name)
	}
	sort.Slice(names, func(a, b int) bool { return all.kinds[names[a]][1] > all.kinds[names[b]][1] })
	for _, name := range names {
		n := all.kinds[name]
		fmt.Printf("  %-14s %6d tokens %7d bytes %5.1f%%\n", name, n[0], n[1], 100*float64(n[1])/float64(len(all.stream)))
	}
}

func fail(format string, args ...any) {
	fmt.Fprintf(os.Stderr, "pack: "+format+"\n", args...)
	os.Exit(2)
}

func check(err error) {
	if err != nil {
		fail("%v", err)
	}
}

// join adds the stream of another column or table behind this one.
func (p *packed) join(q packed) {
	for _, at := range q.starts {
		p.starts = append(p.starts, len(p.stream)+at)
	}
	p.stream = append(p.stream, q.stream...)
	p.frames = max(p.frames, q.frames)
	p.cycles += q.cycles
	if p.kinds == nil {
		p.kinds = map[string][2]int{}
	}
	for name, n := range q.kinds {
		sum := p.kinds[name]
		p.kinds[name] = [2]int{sum[0] + n[0], sum[1] + n[1]}
	}
}

// columnsOf is the files of each table, and the tables in order.
func columnsOf(dir string) (tables map[string][]string, order []string) {
	files, err := filepath.Glob(filepath.Join(dir, "*-c*.col"))
	check(err)
	if len(files) == 0 {
		fail("%s does not have a file NN-cMM.col in it", dir)
	}
	sort.Strings(files)
	tables = map[string][]string{}
	for _, path := range files {
		name, _, _ := strings.Cut(filepath.Base(path), "-c")
		if tables[name] == nil {
			order = append(order, name)
		}
		tables[name] = append(tables[name], path)
	}
	return tables, order
}

// ringsOf is the ring of each table in bytes.
func ringsOf(list string, rows, tables int) []int {
	parts := strings.Split(list, ",")
	if len(parts) != 1 && len(parts) != tables {
		fail("%d rings for %d tables", len(parts), tables)
	}
	out := make([]int, tables)
	for i := range out {
		n, err := strconv.Atoi(parts[min(i, len(parts)-1)])
		if err != nil || n < 2*rows || n > 256 || n%rows != 0 {
			fail("a ring is a multiple of the refill, from two of them up to 256 bytes, not %s", parts[min(i, len(parts)-1)])
		}
		out[i] = n
	}
	return out
}

// load reads a column. Without a loop the refills go on for one past the
// last row, and the last token runs a unit past that. With one the column is
// two sections, and its refills go on in the loop.
func load(path string, o options, loop float64) *column {
	data, err := os.ReadFile(path)
	check(err)
	l := &column{rows: len(data) / o.unit}
	for i := range l.rows {
		var v uint32
		for _, b := range data[i*o.unit : (i+1)*o.unit] {
			v = v<<8 | uint32(b)
		}
		l.units = append(l.units, v)
	}
	l.last = (l.rows+o.refill-1)/o.refill*o.refill + o.refill
	l.end = l.last + 1
	if loop >= 0 {
		l.last = 1 << 40
		l.end = loopRow(loop, len(data), o.unit) / o.unit
		l.loop = &column{units: l.units, rows: l.rows, first: l.end, end: l.rows, last: l.last}
	}
	return l
}

// loopRow is the row where the loop begins, a whole number of units, or -1.
func loopRow(loop float64, rows, unit int) int {
	if loop < 0 {
		return -1
	}
	return int(loop*float64(rows/unit)) * unit
}
