#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p .build/checks
swiftc -swift-version 5 -parse-as-library \
    Sources/ClipboardMac/Protocol.swift Sources/ClipboardMac/Images.swift Sources/ClipboardMac/VaultWire.swift Sources/ClipboardMac/VaultTransport.swift Sources/ClipboardMac/Storage.swift Sources/ClipboardMac/KeychainVault.swift Sources/ClipboardMac/SyncClient.swift Sources/ClipboardMac/PendingClear.swift \
    Tests/ClipboardMacTests/*.swift -o .build/checks/ClipboardChecks
.build/checks/ClipboardChecks
