# Clipboard

Cross-platform clipboard history with end-to-end encrypted synchronisation across Android, macOS, iOS, Windows and the browser.

## Overview

- **Android:** a floating history panel opened from a screen-edge handle, with pinned items, search, type filters (text, links, code, images, per device), image support and an inline calculator. It captures in the background through Shizuku and can paste directly into the focused text field through an accessibility service.
- **Synchronisation:** clips, pins, pin order and labels stay consistent across all paired devices, including images and screen recordings.
- **Clients:** a macOS menu-bar app (SwiftUI), an iOS app with a Shortcuts action, a Windows tray app (WPF) and a browser view.
- **Relay:** a Cloudflare Worker with Durable Objects and R2 storage. It stores and forwards encrypted envelopes only.

## Technical highlights

- **End-to-end encryption across four implementations.** AES-256-GCM in Java, Swift, C# and JavaScript, with shared test vectors confirming that every platform opens every other platform's envelopes.
- **Deterministic ordering.** A per-group logical clock orders pins and edits, so devices converge on the same result whatever order they reconnect in.
- **Resilience.** Catch-up after extended offline periods, recovery from interrupted writes, paused devices, and image transfers queued without blocking text.

## Tests

| Suite | Tests | Command |
|---|---|---|
| Android unit tests (JUnit) | 103 | `./gradlew :app:testDebugUnitTest` |
| Relay (Node test runner) | 29 | `cd relay && npm install && npm test` |
| Windows core (.NET) | 27 | `cd windows/Clipboard.Windows.Tests && dotnet run` |
| macOS (isolated from the system clipboard and Keychain) | 31 | `cd macos && ./test.sh` |

Instrumented Android tests (`app/src/androidTest`), iOS UI tests and end-to-end scripts are also included.

## Development process

Built with AI coding agents (Claude Code and OpenAI Codex) working from my specifications. Each change was reviewed by a second model and accepted only after verification on physical devices. The running development log is in [DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md).

**Stack:** Java (Android, API 31+), Swift and SwiftUI (macOS, iOS), C# and .NET 8 (Windows), JavaScript (Cloudflare Workers, web).
