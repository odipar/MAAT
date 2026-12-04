#!/bin/sh
# MANIFEST.txt for a release directory: every zip by name, size and sha256,
# so a caller can tell one release's file from another's without opening it.
#
#   release/manifest.sh VERSION DIR
#   COMMIT=ac170c8 release/manifest.sh VERSION DIR
set -e
VERSION=$1
DIR=$2
if [ -z "$VERSION" ] || [ -z "$DIR" ]; then
    echo "usage: release/manifest.sh VERSION DIR" >&2
    exit 1
fi
COMMIT=${COMMIT:-$(git rev-parse --short HEAD 2>/dev/null || echo unknown)}

sha() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | cut -d' ' -f1
    else
        shasum -a 256 "$1" | cut -d' ' -f1
    fi
}

{
    echo "MAAT tools - release $VERSION"
    echo "source commit $COMMIT"
    echo "The format is 1, which the tools print; this version is the tools'"
    echo "and the Go module's. doc/SPEC.md is the format."
    echo
    echo "the zips"
    echo "name  bytes  sha256  contents"
    for zip in "$DIR"/maat-tools-*.zip; do
        [ -e "$zip" ] || continue
        name=$(basename "$zip")
        platform=$(echo "$name" | sed "s/^maat-tools-//; s/-v$VERSION\.zip$//")
        echo "$name  $(wc -c < "$zip" | tr -d ' ')  $(sha "$zip")  maat and dmaat for $platform"
    done
} > "$DIR/MANIFEST.txt"
echo "$DIR/MANIFEST.txt: $(wc -l < "$DIR/MANIFEST.txt" | tr -d ' ') lines"
