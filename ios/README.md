# Clipboard for iPhone
SwiftUI app, keyboard and Share extension. The protocol, storage and sync are the Mac's own files (`macos/Sources/ClipboardMac`).
- Generate and build: `xcodegen generate`, then the `Clipboard` scheme (iOS 18+).
- Unit checks: `Checks/`. Tap-through: `UITests/`, after `node e2e/relay-e2e.mjs <fresh simulator> <Debug Clipboard.app> --keep`.
- IPA for sideloading: Release build without signing, ad-hoc sealed with the entitlements, zipped as `Payload/`.
