#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
python3 Scripts/signing.py check
python3 -B Scripts/vault.py check
swift build -c release
binary_dir="$(swift build -c release --show-bin-path)"
app_dir="$PWD/dist/Clipboard.app"
mkdir -p "$app_dir/Contents/MacOS" "$app_dir/Contents/Resources"
cp "$binary_dir/ClipboardMac" "$app_dir/Contents/MacOS/ClipboardMac"
cp Info.plist "$app_dir/Contents/Info.plist"
swift Scripts/CreateIcon.swift .build/Clipboard.iconset
iconutil --convert icns --output "$app_dir/Contents/Resources/Clipboard.icns" .build/Clipboard.iconset
python3 -B Scripts/vault.py embed "$app_dir"
python3 Scripts/signing.py sign "$app_dir"
echo "Built: $app_dir"
