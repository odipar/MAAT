#!/bin/sh
# The standalone MAAT executables: one pair a platform, so a machine with
# neither this repository nor a runtime can pack and unpack. Each zip also
# has the LICENSE, with the notices of the packer and the Go runtime.
#
#   release/publish.sh [version]      # the six platforms below
#   TARGETS="linux-x64" release/publish.sh
#   OUT=dir release/publish.sh
#
# They are built from go/: go build cross-compiles to any target from any
# host with no toolchain installed for it. The three trees write the same
# bytes and the parity tests read them against one another, so a release is
# built from one tree, and no Java or dotnet runs here.
set -e
cd "$(dirname "$0")/.."
REPO=$(pwd)
OUT=${OUT:-dist}
# A relative OUT counts from the repository: a build runs from go/, where a
# relative path counts from somewhere else.
case $OUT in /*) ;; *) OUT=$REPO/$OUT ;; esac
TARGETS=${TARGETS:-"win-x64 win-arm64 osx-x64 osx-arm64 linux-x64 linux-arm64"}
TOOLS="maat dmaat"

# The version names the zips, read from the pom's text. It is the version of
# the tools and of the Go module, not of the format.
VERSION=${1:-$(sed -n 's/.*<version>\(.*\)<\/version>.*/\1/p' pom.xml | head -1)}
if [ -z "$VERSION" ]; then
    echo "publish: pom.xml does not name a version" >&2
    exit 1
fi

rm -rf "$OUT/release"
mkdir -p "$OUT/release"

for target in $TARGETS; do
    case "$target" in
        win-*)   os=windows; ext=.exe ;;
        osx-*)   os=darwin;  ext= ;;
        linux-*) os=linux;   ext= ;;
        *) echo "publish: $target is not a platform this builds" >&2; exit 1 ;;
    esac
    case "$target" in
        *-x64)   arch=amd64 ;;
        *-arm64) arch=arm64 ;;
        *) echo "publish: $target does not name an architecture" >&2; exit 1 ;;
    esac
    rm -rf "$OUT/$target"
    mkdir -p "$OUT/$target"
    cp LICENSE "$OUT/$target/LICENSE.txt"
    for tool in $TOOLS; do
        # CGO off makes the binary static and the cross-build runs; -s -w
        # drop the symbol and debug tables, and -trimpath the paths of this
        # computer.
        (cd go && CGO_ENABLED=0 GOOS=$os GOARCH=$arch \
            go build -trimpath -ldflags="-s -w" -o "$OUT/$target/$tool$ext" ./cmd/"$tool")
    done
done

# The host's pair, run as a caller runs it: from a directory outside this
# repository, with no other file beside it and an empty environment. A file
# goes in on standard input and the same bytes come back out: as a stream,
# in the jump form, and as a table of one column.
case "$(uname -s)-$(uname -m)" in
    Darwin-arm64) host=osx-arm64 ;;
    Darwin-x86_64) host=osx-x64 ;;
    Linux-x86_64) host=linux-x64 ;;
    Linux-aarch64) host=linux-arm64 ;;
    *) host=unknown ;;
esac
# only a pair that this run has built
case " $TARGETS " in *" $host "*) ;; *) host= ;; esac
if [ -n "$host" ]; then
    try=$(mktemp -d)
    cp README.md "$try/in"
    for form in "" -f16 -c1; do
        (cd "$try" && env -i "$OUT/$host/maat" -k1 $form -silent < in > packed \
            && env -i "$OUT/$host/dmaat" -silent < packed > out)
        if cmp -s "$try/in" "$try/out"; then
            echo "run: README.md through maat -k1 $form and dmaat from $OUT/$host, outside" \
                 "the repository, $(wc -c < "$try/packed" | tr -d ' ') bytes packed and back"
        else
            echo "publish: the host's pair does not read back the input of -k1 $form" >&2
            exit 1
        fi
    done
    rm -rf "$try"
fi

for target in $TARGETS; do
    zip="maat-tools-$target-v$VERSION.zip"
    (cd "$OUT/$target" && zip -q -X "../release/$zip" *)
    echo "$OUT/release/$zip: $(wc -c < "$OUT/release/$zip" | tr -d ' ') bytes"
done

release/manifest.sh "$VERSION" "$OUT/release"

echo "$OUT/release is this release: the tools, one zip a platform."
