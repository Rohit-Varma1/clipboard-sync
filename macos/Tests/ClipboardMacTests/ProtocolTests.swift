import Foundation

final class ProtocolTests {
    func testPinOrderIsOnlyAnOrder() throws {
        let key = SyncCrypto.token(), group = newID(), list = (0..<SyncCrypto.maxOrder).map { _ in newID() }
        let header = Envelope(v: 4, group: group, id: newID(), origin: newID(), clip: group, kind: "order", clock: 3)
        let sealed = try SyncCrypto.seal(Payload(text: "", name: "Pixel", order: list), header: header, key: key)
        expectTrue(sealed.data.count <= 45000)
        expectEqual(try SyncCrypto.open(sealed, key: key).order, list)
        var moved = sealed; moved.kind = "pin"; expectThrows(try SyncCrypto.open(moved, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel", order: list + [newID()]), header: header, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel", order: ["../x"]), header: header, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel"), header: header, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "x", name: "Pixel", order: [newID()]), header: header, key: key))
        var copy = header; copy.v = 1
        expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel", order: [newID()]), header: copy, key: key))
        copy.kind = "copy"; expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel", order: [newID()]), header: copy, key: key))
        // An ordinary payload never carries the key, so older devices see exactly what they did.
        let plain = try JSONEncoder().encode(Payload(text: "hi", name: "Mac"))
        expectFalse(String(decoding: plain, as: UTF8.self).contains("order"))
    }
    /// Envelopes sealed by the website (relay/web/crypto.js) open here exactly; a deletion is only version 5.
    func testWebsiteEnvelopesOpenAndDeletionIsOnlyVersionFive() throws {
        struct Fixture: Decodable { var key: String; var copy: Envelope; var del: Envelope; var pin: Envelope }
        let f = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: URL(fileURLWithPath: "../test-fixtures/web-envelopes.json")))
        expectEqual(try SyncCrypto.open(f.copy, key: f.key).text, "From the browser नमस्ते 🌍\nline 2")
        expectEqual(try SyncCrypto.open(f.pin, key: f.key).label, "Named in browser")
        let gone = try SyncCrypto.open(f.del, key: f.key); expectEqual(gone.sha256, String(repeating: "a", count: 64)); expectEqual(gone.text, "")
        let key = SyncCrypto.token(), group = newID()
        let header = Envelope(v: 5, group: group, id: newID(), origin: newID(), clip: newID(), kind: "delete", clock: 4)
        expectEqual(try SyncCrypto.open(try SyncCrypto.seal(Payload(text: "gone", name: "Browser"), header: header, key: key), key: key).text, "gone")
        var v1 = header; v1.v = 1
        expectThrows(try SyncCrypto.seal(Payload(text: "x", name: "Browser"), header: v1, key: key))
        var copy = header; copy.kind = "copy"
        expectThrows(try SyncCrypto.seal(Payload(text: "x", name: "Browser"), header: copy, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "x", name: "Browser", label: "n"), header: header, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "x", name: "Browser", sha256: "nothex"), header: header, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "x", name: "Browser", sha256: String(repeating: "a", count: 64)), header: v1.withKind("copy"), key: key))
        // The website's pairing link is a code too: it never becomes a clip.
        let invite = Invitation(v: 1, url: "https://example.com", group: newID(), key: SyncCrypto.token(), invite: newID(), secret: SyncCrypto.token(), expires: wallMS() + 60_000)
        let bare = SyncCrypto.encode(try JSONEncoder().encode(invite))
        expectTrue(Invitation.isCode("https://rohit-clipboard-sync.your-subdomain.workers.dev/#pair=" + bare))
        expectTrue(Invitation.isCode(bare)); expectFalse(Invitation.isCode("https://example.com/#pair=hello"))
    }
    private let key = SyncCrypto.encode(Data(repeating: 7, count: 32))
    private func envelope(kind: String = "copy", clock: Int64 = 42) -> Envelope {
        Envelope(group: "11111111-1111-4111-8111-111111111111", id: "22222222-2222-4222-8222-222222222222", origin: "33333333-3333-4333-8333-333333333333", clip: "44444444-4444-4444-8444-444444444444", kind: kind, clock: clock)
    }
    func testNodeAESGCMFixtureMatchesAndroidWireFormat() throws {
        // Created independently with Node's createCipheriv, the same ciphertext +
        // 16-byte tag layout used by the Android Java implementation.
        var e = envelope(); e.nonce = "CQkJCQkJCQkJCQkJ"
        e.data = "XKfw8caE41uCKq5UioWDkrXTQxGyfNcgywWmA16UpdLzFXhSaQ5EQxrQynggFI-9EjG8uDD6zyMATTu1Bn8C6wBf_Gv6Us7enrhpzhKBHWUoVmDUpa32Aw"
        expectEqual(try SyncCrypto.open(e, key: key), Payload(text: "Hello Mac → फोन 👋\nSecond line", name: "Pixel test"))
    }
    func testRoutingIsAuthenticatedAndUnicodeSurvives() throws {
        let text = "Hello Mac → फोन 👋\nSecond line"
        let sealed = try SyncCrypto.seal(Payload(text: text, name: "Mac test"), header: envelope(), key: key)
        expectEqual(try SyncCrypto.open(sealed, key: key).text, text)
        var changed = sealed; changed.kind = "pin"
        expectThrows(try SyncCrypto.open(changed, key: key))
        changed = sealed; changed.clip = newID()
        expectThrows(try SyncCrypto.open(changed, key: key))
        expectThrows(try SyncCrypto.open(sealed, key: SyncCrypto.token()))
        changed = sealed; changed.clock = -1
        expectThrows(try SyncCrypto.open(changed, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: String(repeating: "🙂", count: 7000), name: "test"), header: envelope(), key: key))
    }
    func testInvitationRejectsExpiredCredentialsAndUnsafeURLs() throws {
        var invitation = Invitation(v: 1, url: "https://clipboard.example", group: newID(), key: key, invite: newID(), secret: SyncCrypto.token(), expires: wallMS() + 60_000)
        func code() throws -> String { "clipboard://pair#" + SyncCrypto.encode(try JSONEncoder().encode(invitation)) }
        expectEqual(try Invitation.parse(code()).group, invitation.group)
        for url in ["http://clipboard.example", "https://secret@clipboard.example", "https://clipboard.example/path", "https://clipboard.example?key=value"] {
            invitation.url = url; expectThrows(try Invitation.parse(code()))
        }
        invitation.url = "https://clipboard.example"; invitation.expires = wallMS() - 1
        expectThrows(try Invitation.parse(code()))
        expectThrows(try Invitation.parse("clipboard://pair#"))
    }
    func testDelayedEventsAndNewLocalCopiesNeverReplaceCurrentClipboard() {
        expectTrue(SyncPolicy.live(sentAt: 101_000, anchor: 100_000, sessionStart: 50_000, now: 51_030))
        expectFalse(SyncPolicy.live(sentAt: 101_000, anchor: 100_000, sessionStart: 50_000, now: 65_000))
        expectFalse(SyncPolicy.live(sentAt: 101_000, anchor: 0, sessionStart: 50_000, now: 51_030))
        func apply(live: Bool = true, available: Bool = true, clock: Int64 = 4, localAt: Double = 0) -> Bool {
            SyncPolicy.apply(live: live, available: available, clock: clock, origin: "b", currentClock: 3, currentOrigin: "a", localAt: localAt, now: 10_000)
        }
        expectTrue(apply()); expectFalse(apply(live: false)); expectFalse(apply(available: false))
        expectFalse(apply(clock: 2)); expectFalse(apply(localAt: 9_000)); expectTrue(apply(localAt: 8_000))
        let queued = Queued(envelope: envelope(), created: 10_000, process: "old-run")
        expectTrue(queued.isFresh(process: "old-run", now: 10_500))
        expectFalse(queued.isFresh(process: "new-run", now: 10_500))
        expectFalse(queued.isFresh(process: "old-run", now: 21_000))
    }
    func testSnapshotCannotResurrectNewerUnpinAndPinnedItemsSurviveRetention() throws {
        var state = StoreState(); let payload = Payload(text: "durable pin", name: "Pixel test")
        try state.applyPin(envelope(kind: "pin", clock: 3), payload: payload, local: false)
        try state.applyPin(envelope(kind: "unpin", clock: 5), payload: payload, local: false)
        try state.applyPin(envelope(kind: "pin", clock: 4), payload: payload, local: false)
        expectFalse(state.clips[0].pinned)
        try state.applyPin(envelope(kind: "pin", clock: 6), payload: payload, local: false)
        let originalTime = state.clips[0].time
        try state.applyPin(envelope(kind: "pin", clock: 7), payload: Payload(text: payload.text, name: "Mac actor"), local: true)
        expectEqual(state.clips[0].source, "Pixel test")
        expectEqual(state.clips[0].time, originalTime)
        for i in 0..<510 { try state.insert(id: newID(), text: "local \(i)", source: "Mac test") }
        expectEqual(state.clips.count, 501)
        expectTrue(state.clips.contains { $0.text == "durable pin" && $0.pinned })
        state.detach()
        expectTrue(state.clips.contains { $0.text == "durable pin" && $0.localPinned && !$0.sharedPinned })
        expectTrue(state.pins.isEmpty)
    }
    func testDiskTransactionsRollBackAndRestartPreservesPendingChanges() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir)
        try store.update { s in
            try s.insert(id: envelope().clip, text: "retained", source: "test")
            s.outbox = [Queued(envelope: envelope(), created: 100, process: "test")]; s.cursor = 7; s.enabled = true
        }
        expectThrows(try store.update { s in try s.insert(id: envelope().clip, text: "changed", source: "test") })
        let restored = try DiskStore(directory: dir)
        expectEqual(restored.state.clips.first?.text, "retained")
        expectEqual(restored.state.outbox.count, 1); expectEqual(restored.state.cursor, 7)
        expectTrue(restored.state.enabled)
        let mode = try FileManager.default.attributesOfItem(atPath: restored.file.path)[.posixPermissions] as? Int
        expectEqual(mode, 0o600)
    }
    /// The vector Node made for the Android checks too: one recording part, bound to its place.
    func testRecordingPartsMatchAndroidAndStayInPlace() throws {
        let video = VideoInfo(blob: "66666666-7777-8888-9999-000000000000", name: "Screen_recording_20261125_175910.mp4", mime: "video/mp4", size: 2 * SyncCrypto.videoPart + 5, sha256: String(repeating: "a", count: 64), parts: 3, duration: 1, width: 1, height: 1)
        let sealed = SyncCrypto.decode("CQkJCQkJCQkJCQkJVeDn-8yUqA_HQrtZlJ6DsLrVQxGofVQiv8qV8sdL_iFQDGdH5jM")!
        expectEqual(String(decoding: try SyncCrypto.openPart(sealed, index: 1, video: video, group: "11111111-2222-3333-4444-555555555555", key: key), as: UTF8.self), "recording part one ✓")
        expectThrows(try SyncCrypto.openPart(sealed, index: 0, video: video, group: "11111111-2222-3333-4444-555555555555", key: key))
        var other = video; other.blob = newID()
        expectThrows(try SyncCrypto.openPart(sealed, index: 1, video: other, group: "11111111-2222-3333-4444-555555555555", key: key))
        var header = envelope(); header.v = 3; header.blob = video.blob
        let sealedEvent = try SyncCrypto.seal(Payload(text: "", name: "Pixel", video: video), header: header, key: key)
        expectEqual(try SyncCrypto.open(sealedEvent, key: key).video, video)
        var moved = sealedEvent; moved.blob = newID(); expectThrows(try SyncCrypto.open(moved, key: key))
        var pin = header; pin.kind = "pin"; expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel", video: video), header: pin, key: key))
        expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel", video: video), header: envelope(), key: key))
        var unsafe = video; unsafe.name = "../evil.mp4"; header.blob = unsafe.blob
        expectThrows(try SyncCrypto.seal(Payload(text: "", name: "Pixel", video: unsafe), header: header, key: key))
    }
}
extension Envelope { func withKind(_ kind: String) -> Envelope { var e = self; e.kind = kind; return e } }
