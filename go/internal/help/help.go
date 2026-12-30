// Package help prints the help of a tool for -help, -h and --help, and the
// release for -version and --version. The release is in version.txt, which the
// Java and C# builds copy.
package help

import (
	_ "embed"
	"fmt"
	"slices"
	"strings"
)

//go:embed version.txt
var version string

// Version returns the release of the tools, such as 0.5.8.
func Version() string {
	return strings.TrimSpace(version)
}

// Printed prints text where args has a flag for the help, or else the release
// of the tool where args has a flag for that. It reports whether it printed
// one of them, and the tool then exits.
func Printed(tool, text string, args []string) bool {
	has := func(names ...string) bool {
		return slices.ContainsFunc(args, func(arg string) bool {
			return slices.Contains(names, arg)
		})
	}
	switch {
	case has("-help", "-h", "--help"):
		fmt.Println(text)
	case has("-version", "--version"):
		fmt.Println(tool, Version())
	default:
		return false
	}
	return true
}
