import XCTest
@testable import Clipboard

final class PhoneTests: XCTestCase {
    func testKindsMatchAndroid() {
        XCTAssertEqual(ClipKind.of("https://www.Example.com/a?b").host, "example.com")
        XCTAssertEqual(ClipKind.of("https://example.com and more").kind, .text)
        XCTAssertEqual(ClipKind.of("#ff8800").kind, .color); XCTAssertEqual(ClipKind.of("rgb(300,0,0)").kind, .text)
        XCTAssertEqual(ClipKind.of("482 913").kind, .number); XCTAssertEqual(ClipKind.of("12").kind, .text)
        XCTAssertEqual(ClipKind.of("git status").kind, .code); XCTAssertEqual(ClipKind.of("Dinner at 7?").kind, .text)
        XCTAssertEqual(ClipKind.of("").kind, .text)
    }
    func testDroppedPinKeepsItsNeighboursWhenTheListChanged() {
        XCTAssertEqual(PinPlace.index(of: "c", shown: ["c", "a", "b"], now: ["a", "b", "c"]), 0)
        XCTAssertEqual(PinPlace.index(of: "a", shown: ["b", "a", "c"], now: ["a", "b", "c"]), 1)
        // A new pin landed on top and another left while it was held.
        XCTAssertEqual(PinPlace.index(of: "a", shown: ["b", "a", "c"], now: ["new", "a", "c"]), 1)
        XCTAssertEqual(PinPlace.index(of: "c", shown: ["a", "c", "b"], now: ["new", "a", "b", "c"]), 2)
    }
    func testAppGroupIsReadFromTheProfile() {
        let xml = "junk<?xml version=\"1.0\"?><plist version=\"1.0\"><dict><key>Entitlements</key><dict><key>com.apple.security.application-groups</key><array><string>group.com.rohitvarma.clipboard.TEAM</string></array></dict></dict></plist>tail"
        XCTAssertEqual(SharedPlace.groups(inProfile: Data(xml.utf8)), ["group.com.rohitvarma.clipboard.TEAM"])
        XCTAssertEqual(SharedPlace.groups(inProfile: Data("nothing".utf8)), [])
    }
    func testOnlyClipboardsOwnGroupIsUsed() {
        XCTAssertTrue(SharedPlace.isOurs("group.com.rohitvarma.clipboard")); XCTAssertTrue(SharedPlace.isOurs("group.com.rohitvarma.clipboard.2D98PRM8Y5"))
        for other in ["group.com.SideStore.SideStore.2D98PRM8Y5", "group.com.rohitvarma.clipboardother", "group.com.rohitvarma"] { XCTAssertFalse(SharedPlace.isOurs(other)) }
    }
    @MainActor func testPairingCodesAreNeverSavedOrSent() async throws {
        let invite = Invitation(v: 1, url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), invite: newID(), secret: SyncCrypto.token(), expires: wallMS() + 60_000)
        let bare = SyncCrypto.encode(try JSONEncoder().encode(invite)), code = "clipboard://pair#" + bare
        XCTAssertNoThrow(try Invitation.parse(bare)) // It really pairs without its prefix.
        let waiting = Inbox.waiting().count
        for text in [code, "  CLIPBOARD://PAIR#x", "look: " + code, bare, "here: " + bare + ", ok"] {
            do { _ = try await DirectSender.save(text: text, vault: Vault()); XCTFail("saved \(text)") } catch { XCTAssertTrue({ if case ClipboardError.pairingCode = error { return true }; return false }()) }
        }
        XCTAssertEqual(Inbox.waiting().count, waiting)
        let store = try DiskStore(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        let client = try SyncClient(store: store, vault: Vault(), clipboard: PhoneClipboard())
        for text in [code, bare] {
            XCTAssertFalse(client.add(text: text)); _ = client.copyText(text) // The editor's Copy.
            try client.adopt(clip: newID(), text: text, image: nil, time: 1, envelope: nil, sent: false)
        }
        XCTAssertEqual(client.state.clips.count, 0); XCTAssertEqual(client.state.outbox.count, 0)
        for fine in ["https://example.com/" + String(repeating: "a", count: 300), String(repeating: "QUJD", count: 80), "plain"] { XCTAssertFalse(Invitation.isCode(fine)) }
    }
    @MainActor func testShareNeverSaysSavedWhereTheAppCantRead() async throws {
        let waiting = Inbox.waiting().count
        do { _ = try await DirectSender.save(text: "hello", vault: Vault(), handsOver: false); XCTFail() } catch { if case ClipboardError.noShare = error {} else { XCTFail("\(error)") } }
        XCTAssertEqual(Inbox.waiting().count, waiting)
    }
    @MainActor func testBigPhotosAreMadeToFitAndFailuresSaySo() async throws {
        func photo(_ w: Int, _ h: Int, heic: Bool = false) -> Data {
            let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
            c.setFillColor(UIColor.orange.cgColor); c.fill(CGRect(x: 0, y: 0, width: w, height: h / 2))
            let out = NSMutableData(), d = CGImageDestinationCreateWithData(out, (heic ? "public.heic" : "public.jpeg") as CFString, 1, nil)!
            CGImageDestinationAddImage(d, c.makeImage()!, nil); XCTAssertTrue(CGImageDestinationFinalize(d)); return out as Data
        }
        for (raw, label) in [(photo(8064, 6048), "48 MP under 8 MB"), (photo(1200, 900, heic: true), "HEIC")] {
            XCTAssertLessThan(raw.count, SyncCrypto.maxImage, label)
            let source = CGImageSourceCreateWithData(raw as CFData, nil)!
            let data = try ImageCodec.fitting(source, bytes: raw.count, original: { raw }, maxPixels: 4000)
            let store = try DiskStore(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
            let client = try SyncClient(store: store, vault: Vault(), clipboard: PhoneClipboard())
            let refused = await client.add(image: Data("not a picture".utf8)); XCTAssertFalse(refused); XCTAssertNotNil(client.notice); XCTAssertEqual(client.state.clips.count, 0)
            let ok = await client.add(image: data); XCTAssertTrue(ok, label)
            let info = try XCTUnwrap(client.state.clips.first?.image); XCTAssertEqual(info.mime, "image/jpeg"); XCTAssertLessThanOrEqual(max(info.width, info.height), 4000)
        }
        let plain = photo(800, 600), same = try ImageCodec.fitting(CGImageSourceCreateWithData(plain as CFData, nil)!, bytes: plain.count, original: { plain }, maxPixels: 4000)
        XCTAssertEqual(same, plain)
    }
    @MainActor func testSharedItemIsTakenOnceAndGoesOutOnce() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = try DiskStore(directory: folder), vault = Vault()
        try store.update { $0.enabled = true; $0.cursor = 5; $0.clock = 9 }
        let client = try SyncClient(store: store, vault: vault, clipboard: PhoneClipboard())
        let e = try SyncCrypto.seal(Payload(text: "shared", name: "iPhone"), header: Envelope(group: vault.value.group, id: newID(), origin: vault.value.id, clip: newID(), kind: "copy", clock: 10), key: vault.value.key)
        for _ in 0..<2 { try client.adopt(clip: e.clip, text: "shared", image: nil, time: 1234, envelope: e, sent: false) }
        XCTAssertEqual(client.state.clips.count, 1); XCTAssertEqual(client.state.outbox.count, 1); XCTAssertEqual(client.state.clock, 10); XCTAssertEqual(client.state.clips[0].time, 1234)
        // One the Share button already sent isn't sent again.
        let sent = try SyncCrypto.seal(Payload(text: "gone", name: "iPhone"), header: Envelope(group: vault.value.group, id: newID(), origin: vault.value.id, clip: newID(), kind: "copy", clock: 11), key: vault.value.key)
        try client.adopt(clip: sent.clip, text: "gone", image: nil, time: 1235, envelope: sent, sent: true)
        XCTAssertEqual(client.state.clips.count, 2); XCTAssertEqual(client.state.outbox.count, 1)
        // One sealed for a group this iPhone has since left stays here only.
        let old = Envelope(group: newID(), id: newID(), origin: newID(), clip: newID(), kind: "copy", clock: 99)
        try client.adopt(clip: old.clip, text: "old group", image: nil, time: 1, envelope: old, sent: false)
        XCTAssertEqual(client.state.outbox.count, 1); XCTAssertEqual(client.state.clock, 11)
    }
    @MainActor func testArrivingCopiesNeverReplaceTheIPhonesClipboard() async throws {
        let vault = Vault(), store = try DiskStore(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        try store.update { $0.enabled = true }
        let client = try SyncClient(store: store, vault: vault, clipboard: PhoneClipboard())
        let before = UIPasteboard.general.changeCount
        let e = try SyncCrypto.seal(Payload(text: "from Pixel", name: "Pixel"), header: Envelope(group: vault.value.group, id: newID(), origin: newID(), clip: newID(), kind: "copy", clock: 3), key: vault.value.key)
        try await client.receive(EventRow(seq: 1, envelope: e), live: true, snapshot: false, deadline: monotonicMS() + 9000)
        XCTAssertEqual(client.state.clips.first?.text, "from Pixel"); XCTAssertEqual(UIPasteboard.general.changeCount, before)
    }
    @MainActor func testReaderNeverQueuesOrSends() throws {
        let vault = Vault(), store = try DiskStore(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        try store.update { $0.enabled = true; $0.clips = [Clip(id: "x", text: "t", time: 1, source: "s", sharedPinned: true, label: "n")]; $0.pins = ["x": PinVersion(clock: 1, pinned: true, origin: "o")] }
        let client = try SyncClient(store: store, vault: vault, clipboard: PhoneClipboard(), reader: true)
        client.shareMissingNames(); XCTAssertEqual(client.state.outbox.count, 0)
    }
}
private final class Vault: IdentityVault {
    var value = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "iPhone", pending: false)
    func load() throws -> Identity? { value }
    func save(_ identity: Identity) throws { value = identity }
    func clear() throws {}
}
