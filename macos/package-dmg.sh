#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

version="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' Info.plist)"
commit="$(git rev-parse --short=7 HEAD)"
architecture="$(uname -m)"
output="${1:-$PWD/dist/Clipboard-v${version}-dev.${commit}-macOS-${architecture}.dmg}"

if [[ -e "$output" ]]; then
    echo "Refusing to replace an existing disk image: $output" >&2
    exit 1
fi

./build-app.sh
mkdir -p "$(dirname "$output")"
staging="$(mktemp -d "$PWD/.build/dmg.XXXXXX")"
trap 'rm -rf "$staging"' EXIT

ditto dist/Clipboard.app "$staging/Clipboard.app"
ln -s /Applications "$staging/Applications"
cp Install.txt "$staging/Read Me.txt"
codesign --verify --strict "$staging/Clipboard.app"

hdiutil create -volname Clipboard -srcfolder "$staging" -format UDZO -fs HFS+ "$output"
hdiutil verify "$output"
shasum -a 256 "$output"
echo "Packaged: $output"
