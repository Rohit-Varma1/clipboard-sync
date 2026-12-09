# Clipboard for Mac

A native menu-bar companion for the Android app. It joins the **same existing group** through an invitation from any member; it does not create another relay or require Shizuku. A Mac counts toward the existing six-device limit.

## Build and run

Requires an Apple Silicon Mac with macOS 15 or later, Swift 6 / Apple's Command Line Tools, and Python 3. Creating a signing identity also requires OpenSSL 3. No external Swift packages or full Xcode installation are needed.

```sh
cd macos
./test.sh
./setup-signing.sh
./test-signing.sh
./build-app.sh
```

Copy `dist/Clipboard.app` into `~/Applications` and open it. Builds use one persistent local signing certificate and a bundled Keychain helper whose signed bytes remain unchanged across ordinary app updates. This is a development signature, not an Apple Developer ID signature or notarized distribution.

### Persistent signing and Keychain access

`setup-signing.sh` creates the signing identity once, or verifies and reuses the existing one. Its private key is non-extractable in the default user Keychain, with `/usr/bin/codesign` allowed to use it. macOS may ask you to approve the signing tool's first use. Only the public certificate and its fingerprints are stored in `Signing/`; no private key or password belongs in the repository, app bundle or DMG. Setup does not change global certificate trust or access to existing Keychain items.

`build-app.sh` requires this exact certificate and private key. It never falls back to ad-hoc signing or silently replaces a missing identity. A certificate alone does not solve this for local builds: current macOS file Keychains also check a per-build fingerprint in their partition list. An isolated test reproduced that rejection even when two signed builds had the same designated requirement.

**Clipboard Vault** therefore owns Keychain operations in a small bundled XPC service. Its exact signed bundle is retained in `Vault/Prebuilt`, and a manifest verifies its source, file hashes and code-directory hash before every build. Normal builds copy it without recompiling or re-signing it. The app and service both use hardened runtime and verify their XPC peer before exchanging credentials: the service requires Clipboard's exact app identifier and signing certificate; the app requires the service identifier, certificate and frozen code-directory hash. No broad Keychain access rules or global trust settings are added.

The first transition from an older build may require **one new Always Allow approval for Clipboard Vault** to read the same saved pairing item. Future main-app updates retain the helper's identity and that approval. An intentional helper update, Keychain locking or a separate permission change can still require interaction. The pairing item, group and local history are not reset or moved into a plaintext credential file.

Keep the original signing identity available in the Mac's protected Keychain and backup plan. A fresh machine cannot reproduce this identity from the checked-in public certificate alone, and the non-extractable key cannot be exported as a PKCS#12 file. If the identity is missing, restore the original Keychain or deliberately plan a signing-identity transition; generating a replacement would cause another trust transition. Other maintainers need their own identity for independently signed builds.

`test-signing.sh` creates two different app builds with the same signing identity and frozen helper. One creates a disposable Keychain item; the other must read it with prompts disabled. It also requires rejection of an ad-hoc client with the correct app identifier, a correctly signed client with the wrong identifier, and a changed helper. The test deletes its own item and never reads Clipboard's real pairing credentials.

To develop a deliberate helper update, `python3 -B Scripts/vault.py candidate` builds into `.build/vault-candidate`; `./test-signing.sh --candidate` validates that candidate. `python3 -B Scripts/vault.py freeze` records a first validated helper, refusing to overwrite an existing frozen version. Changes to the helper or shared wire protocol require an explicit new frozen version and may cause a new Keychain approval; ordinary UI/sync changes do not rebuild it. This version includes an arm64 helper and refuses to package it for another architecture.

References: Apple's [partition identity implementation](https://github.com/apple-oss-distributions/Security/blob/main/securityd/src/clientid.cpp), [XPC peer signature checks](https://developer.apple.com/documentation/foundation/nsxpclistener/setconnectioncodesigningrequirement(_:)), and [code-signing guidance](https://developer.apple.com/library/archive/technotes/tn2206/).

On a paired phone, open **Across your devices → Add a device → Copy pairing code**. Paste the invitation into the Mac's secure pairing field and join. For a controlled local setup, `open Clipboard.app --args --pairing-file /path/to/private-code.txt` accepts a UTF-8 invitation file on first launch. Keep that file private and remove it after pairing; its contents never belong in shell arguments or logs.

## Package a DMG

```sh
./package-dmg.sh
```

This rebuilds the app and creates `dist/Clipboard-v<VERSION>-dev.<COMMIT>-macOS-<ARCH>.dmg`, containing Clipboard, an Applications shortcut and installation notes. It uses the current Mac's architecture (the published build is `arm64`, for Apple Silicon), verifies the disk image, and prints its SHA-256 checksum. An optional first argument chooses a different output filename. Existing DMGs are never overwritten.

Open the DMG, quit any running Clipboard instance, drag Clipboard into Applications, then launch that installed copy. Updating the app preserves history, settings and pairing in Application Support and Keychain. The first transition to Clipboard Vault may ask for Keychain access once; later main-app updates retain the same helper. The DMG does not include any local history, credentials, private signing key or pairing state. It remains a development distribution without Developer ID signing or Apple notarization.

## Everyday use

- Leave Clipboard running in the menu bar. New text and images copied to the system clipboard are automatically sent to the group in **All copies + pins** mode. Fresh remote text or image data becomes the Mac clipboard when the Mac is available; use Cmd+V normally.
- Click the clipboard menu-bar icon for history, search, pins, image thumbnails and previews. Click a clip to copy it; Escape closes the panel. Right-click the icon for pause and quit.
- **Pins only** keeps ordinary copies local. Pinning and unpinning updates the group without replacing anyone's current clipboard.
- **Pause sync** retains pairing. New copies made during the pause remain local, while pin changes wait in the outbox. Resuming recovers retained history and shared pin state.
- **Open at login** is optional in Settings and starts disabled. Pairing survives normal app restarts and updates. Launching the app is still required for background sync.
- On macOS versions that ask for pasteboard access, use **Allow access** and choose the system's persistent allow option for automatic detection. If access was denied, change it in the Mac's privacy settings. The app does not repeatedly prompt in the background. Receiving a clip does not require a background read.

## Data and behavior

The same AES-256-GCM envelope and authenticated HTTPS/WebSocket protocol is used on Mac and Android. Group keys, device tokens and the saved identity live in macOS Keychain. The relay receives encrypted text/image metadata, separately encrypted image bytes, routing metadata and device names. Redirects are rejected rather than forwarding authentication to another host.

History and a durable encrypted outbox live in `~/Library/Application Support/com.rohitvarma.clipboard.mac/clipboard-state.json`. The directory is mode 700, the file mode 600, and excluded from backups. **Local history contains plaintext**, like a clipboard manager; the file permissions and the Mac's disk protection protect it. Up to 500 ordinary clips plus pins are retained, with a 256 MiB ordinary image budget. Settings → **History on this Mac** can also remove unpinned clips after 1 year, 3 months, 1 month, 1 week or 1 day (Forever by default) and set the image budget to 128 MB, 256 MB, 512 MB or 1 GB; shortening either asks first. Original images live in the private `images` directory; separately encrypted pending uploads use `image-outbox` with a 128 MiB limit. Removing a Mac history item is local only.

The app starts watching **future clipboard changes**; starting or pairing it does not upload the pre-existing system clipboard. File URLs, pairing URLs and copies marked concealed, temporary or auto-generated by their source app are skipped. Sensitive detection depends on those markers; unmarked passwords or other secrets cannot be identified reliably. Individual text sync is limited to 24 KiB including the protocol's JSON overhead allowance. Larger copies remain local. Copies over 1 MiB are not captured.

PNG/JPEG images preserve their original encoded bytes. TIFF clipboard screenshots are converted to lossless PNG. Static images up to 8 MiB and 32 million pixels can sync; larger images remain on the system clipboard without being added to Mac image history. A screenshot shortcut already configured to copy an image needs no changes. Remote image downloads are bounded and run outside the UI actor; freshness and clipboard version are checked again after download. Shared image pins use the same pause and pins-only policies as text.

Own writes are marked to prevent loops and use `NSPasteboard.ContentsOptions.currentHostOnly` to avoid re-broadcasting through Apple's Universal Clipboard. An intentional copy of the same text in another app can still sync again. Incoming history, stale events and previous-process queued copies never become the live clipboard. Lamport ordering and a short local-copy guard protect concurrent copying. A second clipboard-version check protects copies made between polling ticks.

The client suspends on sleep, display sleep and inactive sessions, reconnecting with history-only catch-up. It also listens for lock notifications and checks the WindowServer lock flag where available; those lock-specific signals are not a documented macOS contract. Actual lock/wake and prolonged overnight tests remain pending. No promise of instant delivery is made while a Mac sleeps or an Android OEM restricts background activity.

There is no group reset button on Mac; the original owner phone still manages the group reset. A Mac with invalidated credentials can join again while retaining its local history. There is no per-device removal, LAN/Wi-Fi Direct transport or delete-everywhere in this version.

## Checks

`./test.sh` runs thirteen isolated checks without accessing the user's system clipboard or Keychain. They cover Node/Android-compatible AES-GCM, Unicode and tamper rejection, invitation validation, delayed-frame/local-copy ordering, outbox freshness, pin conflict/tombstone handling, history retention, atomic persistence, loop suppression, pins-only/pause behavior oversized copies, a shared independent image-encryption fixture, native PNG validation, image recopy/pins/pause, retained image budgets and encrypted-file recovery after history deletion.

Live Mac/Pixel/Oppo validation is recorded in the repository README. Automated device checks are separate from Rohit's physical acceptance.

On 26 September 2026, the Keychain fix was installed locally as **0.3.0 (build 3)**. The signed-build checks passed with fixture interaction disabled: a changed app retained access, while a wrong signer, wrong app identifier and altered helper were rejected. All thirteen core Mac checks and the nested bundle signatures passed. After Rohit approved Clipboard Vault's first access, the real app reconnected to the existing three-device group. Both app and helper were stopped; a fresh launch reconnected without another prompt. All 25 clips, pin state and mode preferences matched the pre-update state, and the outbox was empty. This local update has not been published as a new DMG release.

Platform references: [NSPasteboard](https://developer.apple.com/documentation/appkit/nspasteboard), [currentHostOnly](https://developer.apple.com/documentation/appkit/nspasteboard/contentsoptions/currenthostonly), and the community [pasteboard marker conventions](https://nspasteboard.org/).
