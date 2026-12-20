module github.com/odipar/maat/proto/repack

go 1.26

require (
	github.com/odipar/dtx/go v0.17.0
	github.com/odipar/maat/go v0.3.0
	github.com/odipar/ymxr/go v0.0.0
)

require (
	github.com/odipar/st4/go v0.1.11 // indirect
	github.com/odipar/ymxs/go v0.14.0 // indirect
)

// The packer of this tree, and YMXR from a checkout beside this one.
replace github.com/odipar/maat/go => ../../go

replace github.com/odipar/ymxr/go => ../../../YMXR/go
