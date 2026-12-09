import Foundation
import CryptoKit

private final class MemoryVault: IdentityVault {
    var value: Identity?
    init() { value = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "Mac test", pending: false) }
    func load() throws -> Identity? { value }
    func save(_ identity: Identity) throws { value = identity }
    func clear() throws { value = nil }
}
@MainActor private final class TestClipboard: ClipboardPort {
    var version = 1, reads = 0
    var available = true
    var accessNote: String? = nil
    var text = "preexisting clipboard must stay private"
    var image: Data?
    func readImage() -> Data? { image }
    func writeImage(_ data: Data, mime: String) -> Bool { image = data; text = ""; version += 1; return true }
    func readText(requestAccess: Bool) -> String? { reads += 1; return text }
    func write(_ text: String, sensitive: Bool) -> Bool { self.text = text; image = nil; version += 1; return true }
    var file: URL?
    func writeFile(_ url: URL) -> Bool { file = url; text = ""; image = nil; version += 1; return true }
}
/// Serves recording parts at `/v1/videos/<blob>/<n>` and notes each "received" confirmation.
private final class VideoRelayStub: URLProtocol {
    nonisolated(unsafe) static var parts: [String: Data] = [:]
    nonisolated(unsafe) static var confirmed: [String] = []
    nonisolated(unsafe) static var requested: [URLRequest] = []
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let path = request.url!.path; Self.requested.append(request)
        var body = Self.parts[path]
        if path.hasSuffix("/received") { Self.confirmed.append(path); body = Data("{\"ok\":true}".utf8) }
        let response = HTTPURLResponse(url: request.url!, statusCode: body == nil ? 404 : 200, httpVersion: nil, headerFields: ["Content-Length": String(body?.count ?? 0)])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        if let body { client?.urlProtocol(self, didLoad: body) }
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
/// Serves `/v1/images/<blob>` from a table; anything missing is a 404.
private final class RelayStub: URLProtocol {
    static var images: [String: Data] = [:]
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let body = Self.images[request.url!.lastPathComponent]
        let response = HTTPURLResponse(url: request.url!, statusCode: body == nil ? 404 : 200, httpVersion: nil, headerFields: ["Content-Length": String(body?.count ?? 0)])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        if let body { client?.urlProtocol(self, didLoad: body) }
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
/// A pin change or pin order sent by a paired phone.
private func phoneEvent(_ config: Identity, kind: String, clip: String = newID(), clock: Int64, text: String = "", order: [String]? = nil) throws -> Envelope {
    let phone = "aaaaaaaa-0000-4000-8000-000000000001"
    if kind == "order" { return try SyncCrypto.seal(Payload(text: "", name: "Pixel", order: order), header: Envelope(v: 4, group: config.group, id: newID(), origin: phone, clip: config.group, kind: "order", clock: clock), key: config.key) }
    return try SyncCrypto.seal(Payload(text: text, name: "Pixel"), header: Envelope(group: config.group, id: newID(), origin: phone, clip: clip, kind: kind, clock: clock), key: config.key)
}
final class ClientTests {
    @MainActor func testPinOrderTravelsAndTheMacsOwnPinsStayPut() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let board = TestClipboard(), vault = MemoryVault(), config = vault.value!
        let client = try SyncClient(store: store, vault: vault, clipboard: board); defer { client.stop() }
        let a = newID(), b = newID(), c = newID()
        var seq: Int64 = 0
        func receive(_ e: Envelope) async throws { seq += 1; try await client.receive(EventRow(seq: seq, envelope: e), live: false, snapshot: false) }
        func pins() -> [String] { client.state.pinnedInOrder().map { $0.text } }
        for (clip, text, clock) in [(a, "A", Int64(1)), (b, "B", 2), (c, "C", 3)] { try await receive(phoneEvent(config, kind: "pin", clip: clip, clock: clock, text: text)) }
        expectEqual(pins(), ["C", "B", "A"])
        // A pin of the Mac's own (too long to sync) sits on top and keeps its place.
        _ = board.write(String(repeating: "x", count: SyncCrypto.maxText + 1), sensitive: false); client.pollClipboard(); client.notice = nil
        let big = client.state.clips.first { $0.text.count > SyncCrypto.maxText }!
        client.pin(big); expectTrue(client.state.clips.first { $0.id == big.id }!.localPinned)
        expectEqual(pins().first?.count, SyncCrypto.maxText + 1)
        expectTrue(client.state.outbox.allSatisfy { $0.envelope.v != 4 })
        // The Mac never starts the group's first order: a new shared pin without one sends no order.
        _ = board.write("D on the Mac", sensitive: false); client.pollClipboard()
        let d = client.state.clips.first { $0.text == "D on the Mac" }!
        client.pin(d); expectEqual(pins().first, "D on the Mac")
        expectTrue(client.state.outbox.allSatisfy { $0.envelope.v != 4 }); expectTrue(client.state.order == nil)
        client.pin(client.state.clips.first { $0.id == d.id }!); expectFalse(client.state.clips.first { $0.id == d.id }!.pinned)
        try await receive(phoneEvent(config, kind: "order", clock: 10, order: [a, newID(), b, c]))
        expectEqual(pins().map { $0.count > 100 ? "mine" : $0 }, ["mine", "A", "B", "C"])
        expectEqual(client.state.order?.clock, 10)
        // A move here queues one order of the shared pins only, and replaces one still waiting.
        let cID = client.state.clips.first { $0.text == "C" }!.id
        client.movePin(cID, to: 1); client.movePin(cID, to: 1, share: true)
        let orders = client.state.outbox.filter { $0.envelope.v == 4 }
        expectEqual(orders.count, 1)
        let sent = try SyncCrypto.open(orders[0].envelope, key: config.key)
        expectEqual(sent.order, [c, a, b]); expectEqual(orders[0].envelope.kind, "order"); expectEqual(orders[0].envelope.clip, config.group)
        expectEqual(client.state.order?.origin, config.id)
        // Moving only the Mac's own pin changes nothing shared and sends nothing.
        let outboxBefore = client.state.outbox.count, orderBefore = client.state.order
        client.movePin(big.id, to: 3, share: true)
        expectEqual(client.state.outbox.count, outboxBefore); expectTrue(client.state.order == orderBefore)
        expectEqual(pins().last?.count, SyncCrypto.maxText + 1)
        // An older order arriving late changes nothing; after the drop, a newer one wins.
        try await receive(phoneEvent(config, kind: "order", clock: 5, order: [b, a, c]))
        expectEqual(pins().prefix(3).map { $0 }, ["C", "A", "B"])
        try await receive(phoneEvent(config, kind: "order", clock: 50, order: [b, c, a]))
        expectEqual(pins().prefix(3).map { $0 }, ["B", "C", "A"])
        // A clip pinned again goes to the top, and the group's order is refreshed with it there.
        let aClip = client.state.clips.first { $0.id == a }!
        client.pin(aClip); client.pin(client.state.clips.first { $0.id == a }!)
        expectEqual(pins().first, "A")
        let refreshed = try SyncCrypto.open(client.state.outbox.last { $0.envelope.v == 4 }!.envelope, key: config.key)
        expectEqual(refreshed.order?.first, a)
        // A pin arriving from the group after the order takes its place in it.
        let e = newID()
        try await receive(phoneEvent(config, kind: "order", clock: 90, order: [b, e, a, c]))
        try await receive(phoneEvent(config, kind: "pin", clip: e, clock: 91, text: "E"))
        expectEqual(pins().prefix(4).map { $0 }, ["B", "E", "A", "C"])
        // Pins the order doesn't name (pinned by a device that hasn't sent an order) come first, newest by the
        // group's clock, whatever order they arrived in here.
        let f = newID(), g = newID()
        try await receive(phoneEvent(config, kind: "pin", clip: g, clock: 201, text: "G"))
        try await receive(phoneEvent(config, kind: "pin", clip: f, clock: 200, text: "F"))
        expectEqual(pins().prefix(2).map { $0 }, ["G", "F"])
        try await receive(phoneEvent(config, kind: "order", clock: 202, order: [b, e, a, c]))
        expectEqual(pins().prefix(6).map { $0 }, ["G", "F", "B", "E", "A", "C"])
        client.pin(client.state.clips.first { $0.id == f }!); client.pin(client.state.clips.first { $0.id == g }!)
        try await receive(phoneEvent(config, kind: "order", clock: 210, order: [b, e, a, c]))
        // The order survives a restart.
        let reopened = try DiskStore(directory: dir)
        expectEqual(reopened.state.pinnedInOrder().prefix(4).map { $0.text }, ["B", "E", "A", "C"])
        expectEqual(reopened.state.order?.clock, 210)
    }
    /// Deleted on every device from the website: the clip and any unpinned twin leave, live or caught up; pins stay.
    @MainActor func testWebsiteDeletionsApply() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let board = TestClipboard(), vault = MemoryVault(), config = vault.value!
        let client = try SyncClient(store: store, vault: vault, clipboard: board); defer { client.stop() }
        var seq: Int64 = 0
        // As the relay sends them: each with the moment it got it.
        func row(_ e: Envelope, at time: Int64 = wallMS()) -> EventRow { seq += 1; return EventRow(seq: seq, envelope: e, time: time) }
        let web = "bbbbbbbb-0000-4000-8000-000000000002"
        func deletion(_ clip: String, _ text: String, sha256: String? = nil) throws -> Envelope {
            try SyncCrypto.seal(Payload(text: text, name: "Chrome on Mac", sha256: sha256), header: Envelope(v: 5, group: config.group, id: newID(), origin: web, clip: clip, kind: "delete", clock: 100 + seq), key: config.key)
        }
        let a = newID(), b = newID(), pinned = newID()
        for (clip, text) in [(a, "delete me"), (b, "keep me"), (pinned, "pinned stays")] { try await client.receive(row(phoneEvent(config, kind: "copy", clip: clip, clock: 1 + seq, text: text)), live: false, snapshot: false) }
        try await client.receive(row(phoneEvent(config, kind: "pin", clip: pinned, clock: 50, text: "pinned stays")), live: false, snapshot: false)
        // The same text saved here under its own id (copied here before it synced) goes too; the clipboard is left alone.
        try store.update { try $0.insert(id: newID(), text: "delete me", source: "Mac") }
        expectEqual(store.state.clips.filter { $0.text == "delete me" }.count, 2)
        _ = board.write("delete me", sensitive: false)
        let clipboardBefore = board.version
        try await client.receive(row(deletion(a, "delete me")), live: true, snapshot: false)
        expectEqual(client.state.clips.filter { $0.text == "delete me" }.count, 0)
        expectTrue(client.state.clips.contains { $0.text == "keep me" })
        expectEqual(board.version, clipboardBefore); expectEqual(board.text, "delete me")
        try await client.receive(row(deletion(pinned, "pinned stays")), live: false, snapshot: false)
        expectTrue(client.state.clips.contains { $0.text == "pinned stays" && $0.pinned })
        // Caught up in a batch, as after days away.
        try await client.receiveBatch([row(phoneEvent(config, kind: "copy", clip: newID(), clock: 300, text: "batch copy")), row(deletion(b, "keep me"))], snapshot: false)
        expectFalse(client.state.clips.contains { $0.text == "keep me" }); expectTrue(client.state.clips.contains { $0.text == "batch copy" })
        expectEqual(client.state.cursor, seq)
        // It lasts after a restart.
        expectFalse(try DiskStore(directory: dir).state.clips.contains { $0.text == "keep me" || $0.text == "delete me" })
        // A deletion made a while ago, caught up late, leaves a clip copied again since then alone.
        let again = newID()
        try await client.receive(row(phoneEvent(config, kind: "copy", clip: again, clock: 400, text: "copied again later")), live: false, snapshot: false)
        var late = row(try deletion(again, "copied again later")); late.time = wallMS() - 5 * 60_000
        try await client.receive(late, live: false, snapshot: true)
        expectTrue(client.state.clips.contains { $0.text == "copied again later" })
        var recent = row(try deletion(again, "copied again later")); recent.time = wallMS()
        try await client.receive(recent, live: false, snapshot: true)
        expectFalse(client.state.clips.contains { $0.text == "copied again later" })
        // Copied here again only 30 seconds after the deletion, before this Mac heard of it: the fresh copy stays.
        try store.update { try $0.insert(id: newID(), text: "copied 30 s after", source: "Mac") }
        try await client.receive(row(try deletion(newID(), "copied 30 s after"), at: wallMS() - 30_000), live: false, snapshot: false)
        expectTrue(client.state.clips.contains { $0.text == "copied 30 s after" })
        // Away while it was pinned, unpinned and deleted: the catch-up shows the clip at the top for a moment, but its
        // deletion still takes it, judged by when the relay got each event, not by when this Mac saw them.
        let away = newID(), t0 = wallMS() - 3 * 60_000
        try await client.receiveBatch([
            row(phoneEvent(config, kind: "pin", clip: away, clock: 500, text: "pinned while away"), at: t0),
            row(phoneEvent(config, kind: "unpin", clip: away, clock: 501, text: "pinned while away"), at: t0 + 10_000),
            row(try deletion(away, "pinned while away"), at: t0 + 60_000),
        ], snapshot: false)
        expectFalse(client.state.clips.contains { $0.text == "pinned while away" })
        // The same, one by one.
        let away2 = newID()
        try await client.receive(row(phoneEvent(config, kind: "pin", clip: away2, clock: 510, text: "one by one"), at: t0), live: false, snapshot: false)
        try await client.receive(row(phoneEvent(config, kind: "unpin", clip: away2, clock: 511, text: "one by one"), at: t0 + 10_000), live: false, snapshot: false)
        try await client.receive(row(try deletion(away2, "one by one"), at: t0 + 60_000), live: false, snapshot: false)
        expectFalse(client.state.clips.contains { $0.text == "one by one" })
        // A deletion sent again (a catch-up that dropped before it was saved) changes nothing more.
        try store.update { try $0.insert(id: newID(), text: "pinned while away", source: "Mac") }
        try await client.receive(row(try deletion(away, "pinned while away"), at: t0 + 60_000), live: false, snapshot: true)
        expectTrue(client.state.clips.contains { $0.text == "pinned while away" })
        expectTrue(try DiskStore(directory: dir).state.clips.contains { $0.text == "pinned while away" && $0.copiedAt != nil })
    }
    /// A pin being dragged, or just dropped, stays where it is whatever arrives before its order is sent.
    @MainActor func testADraggedPinNeverSnapsBack() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let vault = MemoryVault(), config = vault.value!
        let client = try SyncClient(store: store, vault: vault, clipboard: TestClipboard()); defer { client.stop() }
        let a = newID(), b = newID(), c = newID(), d = newID()
        var seq: Int64 = 0
        func receive(_ e: Envelope) async throws { seq += 1; try await client.receive(EventRow(seq: seq, envelope: e), live: true, snapshot: false) }
        func pins(_ s: StoreState? = nil) -> String { (s ?? client.state).pinnedInOrder().map { $0.text }.joined() }
        func waiting(_ s: StoreState? = nil) throws -> [[String]] { try (s ?? client.state).outbox.filter { $0.envelope.v == 4 }.map { try SyncCrypto.open($0.envelope, key: config.key).order ?? [] } }
        for (clip, text, clock) in [(a, "A", Int64(1)), (b, "B", 2), (c, "C", 3)] { try await receive(phoneEvent(config, kind: "pin", clip: clip, clock: clock, text: text)) }
        try await receive(phoneEvent(config, kind: "order", clock: 10, order: [a, b, c]))
        expectEqual(pins(), "ABC")
        // Mid-drag: a pin change (a rename, a phone re-sending a pin) arrives.
        client.movePin(c, to: 0); expectEqual(pins(), "CAB")
        try await receive(phoneEvent(config, kind: "pin", clip: b, clock: 11, text: "B"))
        expectEqual(pins(), "CAB", "a pin change must not undo the drag")
        // Mid-drag: an older order, then a newer one from another device.
        try await receive(phoneEvent(config, kind: "order", clock: 9, order: [b, a, c]))
        expectEqual(pins(), "CAB", "an older order must not undo the drag")
        try await receive(phoneEvent(config, kind: "order", clock: 20, order: [b, a, c]))
        expectEqual(pins(), "CAB", "the drag is the later rearrangement")
        // The pin is held still over its place for longer than the order waits to be sent: still a drag.
        var held = true; client.mouseHeld = { held }
        try await Task.sleep(for: .milliseconds(1500))
        try await receive(phoneEvent(config, kind: "order", clock: 60, order: [b, a, c]))
        expectEqual(pins(), "CAB", "a drag held still is not undone")
        // A drag that ended outside the window (no drop): the button is up, so a later order applies.
        held = false
        try await receive(phoneEvent(config, kind: "order", clock: 70, order: [b, a, c]))
        expectEqual(pins(), "BAC"); held = true; client.movePin(c, to: 0); client.movePin(a, to: 1); expectEqual(pins(), "CAB")
        // Mid-drag: a new pin goes on top, the dragged one keeps its place among the rest.
        try await receive(phoneEvent(config, kind: "pin", clip: d, clock: 81, text: "D"))
        expectEqual(pins(), "DCAB")
        // The app quits before the drop: the move is saved and still waits to be sent.
        let reopened = try DiskStore(directory: dir)
        expectEqual(pins(reopened.state), "DCAB"); expectEqual(try waiting(reopened.state).count, 1, "the move waits to be sent after a quit")
        client.rearranged()
        expectEqual(try waiting().count, 1, "one order waits")
        expectTrue((client.state.order?.clock ?? 0) > 70)
        // A move away and back, and two quick moves: one order waits, the last one.
        client.movePin(b, to: 0); client.movePin(b, to: 2, share: true)
        expectEqual(try waiting().count, 1)
        expectEqual(try waiting().last, pins().compactMap { ["A": a, "B": b, "C": c, "D": d][String($0)] })
        // After the drop, another device's later order wins, as everywhere.
        try await receive(phoneEvent(config, kind: "order", clock: 900, order: [a, b, c, d]))
        expectEqual(pins(), "ABCD"); client.movePin(b, to: 0, share: true); expectEqual(pins(), "BACD")
        try await receive(phoneEvent(config, kind: "pin", clip: c, clock: 902, text: "C"))
        expectEqual(pins(), "BACD", "a pin change after the drop must not undo it")
        // Rearranged while sync is paused: kept, and waiting for sync to resume.
        client.options(enabled: false); client.movePin(a, to: 0, share: true)
        expectEqual(pins().first, "A"); expectEqual(try waiting().last?.first, a, "a paused move is sent on resume")
    }
    @MainActor func testScreenshotCaptureRecopyPinsAndPause() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let board = TestClipboard(), vault = MemoryVault(), f = try ImageFixture.load(), bytes = SyncCrypto.decode(f.png)!
        let client = try SyncClient(store: store, vault: vault, clipboard: board); defer { client.stop() }
        _ = board.writeImage(bytes, mime: "image/png"); client.pollClipboard()
        for _ in 0..<100 { if !client.state.outbox.isEmpty { break }; try await Task.sleep(for: .milliseconds(10)) }
        expectEqual(client.state.outbox.count, 1); expectEqual(client.state.clips.count, 1)
        let clip = client.state.clips[0]; expectEqual(try store.imageData(clip.image!), bytes)
        expectEqual(try SyncCrypto.open(client.state.outbox[0].envelope, key: vault.value!.key).image?.sha256, f.image.sha256)
        expectTrue(client.copy(clip)); client.pollClipboard(); expectEqual(client.state.outbox.count, 2)
        expectEqual(client.state.outbox[0].envelope.blob, client.state.outbox[1].envelope.blob)
        client.pin(clip); expectTrue(client.state.clips[0].pinned); expectEqual(client.state.outbox.last?.envelope.kind, "pin")
        client.pin(client.state.clips[0]); expectFalse(client.state.clips[0].pinned)
        client.options(enabled: false)
        _ = board.writeImage(bytes, mime: "image/png"); client.pollClipboard()
        try await Task.sleep(for: .milliseconds(150))
        expectEqual(client.state.outbox.count, 4); expectEqual(board.image, bytes)
    }
    @MainActor func testNamingPinsKeepsOriginalAndSurvivesRestart() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let board = TestClipboard(), vault = MemoryVault()
        let client = try SyncClient(store: store, vault: vault, clipboard: board)
        _ = board.write("ssh deploy@10.0.0.4", sensitive: false); client.pollClipboard()
        let original = client.state.clips[0]
        client.rename(original, to: "   Server login   ")
        expectEqual(client.state.clips[0].label, "Server login"); expectTrue(client.state.clips[0].pinned)
        expectEqual(client.state.clips[0].text, "ssh deploy@10.0.0.4")
        client.rename(client.state.clips[0], to: String(repeating: "x", count: 90))
        expectEqual(client.state.clips[0].label?.count, 60)
        client.pin(client.state.clips[0]); expectFalse(client.state.clips[0].pinned)
        expectEqual(client.state.clips[0].label?.count, 60, "Unpinning keeps the name")
        client.rename(client.state.clips[0], to: "  "); expectEqual(client.state.clips[0].label, nil)
        expectFalse(client.state.clips[0].pinned) // Clearing a name does not pin
        client.rename(client.state.clips[0], to: "Server login")
        expectTrue(client.copyText("ssh deploy@10.0.0.9")); client.pollClipboard()
        expectEqual(client.state.clips.count, 2, "Copying edited text adds a new clip")
        expectEqual(client.state.clips.first { $0.id == original.id }?.text, "ssh deploy@10.0.0.4")
        expectEqual(client.state.clips.first { $0.id != original.id }?.label, nil)
        client.stop()
        let reopened = try DiskStore(directory: dir)
        expectEqual(reopened.state.clips.first { $0.id == original.id }?.label, "Server login")
        let old = #"{"clips":[{"id":"a","text":"t","time":1,"source":"Pixel","localPinned":false,"sharedPinned":true}],"outbox":[],"pins":{},"cursor":0,"clock":0,"clipboardClock":0,"clipboardOrigin":"","enabled":true,"pinsOnly":false}"#
        expectEqual(try JSONDecoder().decode(StoreState.self, from: Data(old.utf8)).clips[0].label, nil, "Older saved history still loads")
    }
    @MainActor func testNamesTravelWithSharedPins() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let board = TestClipboard(), vault = MemoryVault(), config = vault.value!
        let client = try SyncClient(store: store, vault: vault, clipboard: board); defer { client.stop() }
        func sent() throws -> (kind: String, label: String?) {
            let e = client.state.outbox.last!.envelope; return (e.kind, try SyncCrypto.open(e, key: config.key).label)
        }
        _ = board.write("ssh deploy@10.0.0.4", sensitive: false); client.pollClipboard()
        let clip = client.state.clips[0], copies = client.state.outbox.count
        client.rename(clip, to: " Server login "); expectEqual(try sent().kind, "pin"); expectEqual(try sent().label, "Server login")
        client.rename(client.state.clips[0], to: "Prod box"); expectEqual(try sent().label, "Prod box", "Renaming a shared pin sends the new name")
        client.rename(client.state.clips[0], to: ""); expectEqual(try sent().label, "", "Clearing a shared pin's name clears it everywhere")
        expectTrue(client.state.clips[0].pinned); expectEqual(client.state.outbox.count, copies + 3)
        // Another device's pins: a name arrives, an older version's re-pin keeps it, a newer name replaces it.
        let phone = newID(), remote = newID()
        func pin(_ label: String?, clock: Int64, kind: String = "pin") throws -> Envelope {
            try SyncCrypto.seal(Payload(text: "door code 4471", name: "Pixel", label: label), header: Envelope(group: config.group, id: newID(), origin: phone, clip: remote, kind: kind, clock: clock), key: config.key)
        }
        func named() -> String? { client.state.clips.first { $0.id == remote }?.label }
        try await client.receive(EventRow(seq: 1, envelope: pin("  Front door  ", clock: 50)), live: false, snapshot: false)
        expectEqual(named(), "Front door"); expectEqual(client.state.pins[remote]?.named, true)
        try await client.receive(EventRow(seq: 2, envelope: pin(nil, clock: 51)), live: false, snapshot: false)
        expectEqual(named(), "Front door", "A pin without a name never wipes one")
        try await client.receive(EventRow(seq: 3, envelope: pin("Old", clock: 40)), live: false, snapshot: false)
        expectEqual(named(), "Front door", "An older name loses")
        try await client.receive(EventRow(seq: 4, envelope: pin(String(repeating: "y", count: 80), clock: 60)), live: false, snapshot: false)
        expectEqual(named()?.count, 60)
        // Names given before they synced go out once, only for pins whose latest version has none.
        try await client.receive(EventRow(seq: 5, envelope: pin(nil, clock: 70)), live: false, snapshot: false)
        let before = client.state.outbox.count
        client.shareMissingNames(); expectEqual(client.state.outbox.count, before + 1)
        expectEqual(client.state.outbox.last!.envelope.clip, remote); expectEqual(try sent().label, String(repeating: "y", count: 60))
        client.shareMissingNames(); expectEqual(client.state.outbox.count, before + 1, "Each missing name is sent once")
        try await client.receive(EventRow(seq: 6, envelope: pin("", clock: 90, kind: "unpin")), live: false, snapshot: false)
        expectEqual(named(), nil); expectFalse(client.state.clips.first { $0.id == remote }!.pinned)
        // A pin saved by an older version takes the name when the same version arrives again in a snapshot.
        let legacyClip = newID(), legacyPin = try SyncCrypto.seal(Payload(text: "wifi pass", name: "Pixel", label: "Home wifi"), header: Envelope(group: config.group, id: newID(), origin: phone, clip: legacyClip, kind: "pin", clock: 95), key: config.key)
        try store.update { s in s.clips.append(Clip(id: legacyClip, text: "wifi pass", time: 1, source: "Pixel", sharedPinned: true)); s.pins[legacyClip] = PinVersion(clock: 95, pinned: true, origin: phone) }
        try await client.receive(EventRow(seq: 7, envelope: legacyPin), live: false, snapshot: true)
        expectEqual(client.state.clips.first { $0.id == legacyClip }?.label, "Home wifi"); expectEqual(client.state.pins[legacyClip]?.named, true)
        try store.update { s in if let i = s.clips.firstIndex(where: { $0.id == legacyClip }) { s.clips[i].label = "Mine" } }
        try await client.receive(EventRow(seq: 7, envelope: legacyPin), live: false, snapshot: true)
        expectEqual(client.state.clips.first { $0.id == legacyClip }?.label, "Mine") // Only once
        let old = #"{"clock":3,"pinned":true,"origin":"a"}"#
        expectEqual(try JSONDecoder().decode(PinVersion.self, from: Data(old.utf8)).named, nil, "Older saved pins still load")
        let legacy = #"{"text":"t","name":"Pixel"}"#
        expectEqual(try JSONDecoder().decode(Payload.self, from: Data(legacy.utf8)).label, nil)
        expectFalse(String(decoding: try JSONEncoder().encode(Payload(text: "t", name: "Mac")), as: UTF8.self).contains("label")) // Unnamed pins send no name field
    }
    @MainActor func testOnlyNewCopiesAreQueuedAndAppWritesDoNotLoop() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let board = TestClipboard(), vault = MemoryVault()
        let client = try SyncClient(store: store, vault: vault, clipboard: board)
        defer { client.stop() }
        client.pollClipboard()
        expectEqual(board.reads, 0); expectTrue(client.state.clips.isEmpty)
        _ = board.write("new local copy", sensitive: false); client.pollClipboard()
        expectEqual(client.state.outbox.count, 1)
        expectEqual(try SyncCrypto.open(client.state.outbox[0].envelope, key: vault.value!.key).text, "new local copy")
        expectTrue(client.copy(client.state.clips[0])); client.pollClipboard()
        expectEqual(client.state.outbox.count, 2, "Explicit re-copy sends once; polling its own write must not send again")
        expectEqual(client.state.clips.count, 1)
    }
    @MainActor func testPinsOnlyAndPauseDoNotUploadOrdinaryCopies() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true; $0.pinsOnly = true }
        let board = TestClipboard(), client = try SyncClient(store: store, vault: MemoryVault(), clipboard: board)
        defer { client.stop() }
        _ = board.write("only share if pinned", sensitive: false); client.pollClipboard()
        expectEqual(client.state.clips.count, 1); expectTrue(client.state.outbox.isEmpty)
        client.pin(client.state.clips[0])
        expectEqual(client.state.outbox.first?.envelope.kind, "pin"); expectTrue(client.state.clips[0].pinned)
        client.options(enabled: false)
        _ = board.write("copy while paused", sensitive: false); client.pollClipboard()
        expectEqual(client.state.clips.count, 2); expectEqual(client.state.outbox.count, 1)
    }
    @MainActor func testOversizedCopyStaysLocalWithoutStallingQueue() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let board = TestClipboard(), client = try SyncClient(store: store, vault: MemoryVault(), clipboard: board)
        defer { client.stop() }
        _ = board.write(String(repeating: "x", count: 25_000), sensitive: false); client.pollClipboard()
        expectTrue(client.state.outbox.isEmpty); expectEqual(client.state.clips.count, 1)
        _ = board.write("ordinary copy after large copy", sensitive: false); client.pollClipboard()
        expectEqual(client.state.outbox.count, 1)
    }
    @MainActor func testUnreadableImageAdvancesCursorAndLaterTextStillSyncs() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir); RelayStub.images = [:] }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let vault = MemoryVault(), config = vault.value!, f = try ImageFixture.load(), plain = SyncCrypto.decode(f.png)!
        let encrypted = try SyncCrypto.sealImage(plain, image: f.image, group: config.group, key: config.key)
        var corrupted = encrypted; corrupted[20] ^= 1
        RelayStub.images = [f.image.blob: corrupted]
        let client = try SyncClient(store: store, vault: vault, clipboard: TestClipboard(), protocolClasses: [RelayStub.self])
        defer { client.stop() }
        let phone = newID()
        func copy(_ payload: Payload, clock: Int64) throws -> Envelope {
            try SyncCrypto.seal(payload, header: Envelope(v: payload.image == nil ? 1 : 2, group: config.group, id: newID(), origin: phone, clip: newID(), kind: "copy", clock: clock, blob: payload.image?.blob), key: config.key)
        }
        let image = Payload(text: "", name: "Phone", image: f.image)
        try await client.receive(EventRow(seq: 1, envelope: copy(image, clock: 5)), live: false, snapshot: false)
        expectEqual(client.state.cursor, 1, "A permanently unreadable image must not be replayed")
        expectThrows(try store.imageData(f.image))
        try await client.receive(EventRow(seq: 2, envelope: copy(Payload(text: "after the bad image", name: "Phone"), clock: 6)), live: false, snapshot: false)
        expectEqual(client.state.cursor, 2); expectTrue(client.state.clips.contains { $0.text == "after the bad image" })
        RelayStub.images = [f.image.blob: encrypted]
        try await client.receive(EventRow(seq: 3, envelope: copy(image, clock: 7)), live: false, snapshot: false)
        expectEqual(client.state.cursor, 3); expectEqual(try store.imageData(f.image), plain)
    }
    /// A phone's recording arrives in parts, is checked whole, lands in Movies/Clipboard and goes on the
    /// clipboard as a file only when clicked; an expired or altered one says so and never becomes a file.
    /// Wi-Fi gone after the first part, mobile data off: no further part is asked for, and it resumes when allowed.
    @MainActor func testRecordingStopsWhenNoLongerAllowed() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir); VideoRelayStub.parts = [:]; VideoRelayStub.confirmed = []; VideoRelayStub.requested = [] }
        let store = try DiskStore(directory: dir, movies: dir.appendingPathComponent("movies")); try store.update { $0.enabled = true }
        let vault = MemoryVault(), config = vault.value!
        let client = try SyncClient(store: store, vault: vault, clipboard: TestClipboard(), protocolClasses: [VideoRelayStub.self]); defer { client.stop() }
        let bytes = Data(repeating: 7, count: SyncCrypto.videoPart * 2 + 9)
        let video = VideoInfo(blob: newID(), name: "Screen_recording_1.mp4", mime: "video/mp4", size: bytes.count, sha256: SyncCrypto.sha256(bytes), parts: 3, duration: 1, width: 1, height: 1)
        for i in 0..<3 {
            let box = try AES.GCM.seal(bytes.subdata(in: i * SyncCrypto.videoPart..<min(bytes.count, (i + 1) * SyncCrypto.videoPart)), using: SymmetricKey(data: SyncCrypto.decode(config.key)!), authenticating: Data("clipboard-video-v1|\(config.group)|\(video.blob)|\(i)|3".utf8))
            VideoRelayStub.parts["/v1/videos/\(video.blob)/\(i)"] = box.nonce.withUnsafeBytes { Data($0) } + box.ciphertext + box.tag
        }
        VideoRelayStub.requested = []
        var wifi = true
        client.videosOnMobileData = { false }; client.videosAllowed = { wifi && VideoRelayStub.requested.isEmpty }
        let e = try SyncCrypto.seal(Payload(text: "", name: "Pixel", video: video), header: Envelope(v: 3, group: config.group, id: newID(), origin: newID(), clip: newID(), kind: "copy", clock: 1, blob: video.blob), key: config.key)
        try await client.receive(EventRow(seq: 1, envelope: e), live: true, snapshot: false)
        try await Task.sleep(for: .milliseconds(900))
        expectEqual(VideoRelayStub.requested.count, 1); expectEqual(VideoRelayStub.requested.first?.allowsExpensiveNetworkAccess, false)
        expectEqual(client.state.clips.first?.videoState, "receiving")
        wifi = true; client.videosAllowed = { wifi }; client.resumeVideos()
        for _ in 0..<200 { if client.state.clips.first?.videoState == "ready" { break }; try await Task.sleep(for: .milliseconds(20)) }
        expectEqual(client.state.clips.first?.videoState, "ready")
    }
    @MainActor func testRecordingArrivesWholeAndCopiesAsAFile() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: dir); VideoRelayStub.parts = [:]; VideoRelayStub.confirmed = [] }
        let movies = dir.appendingPathComponent("movies")
        let store = try DiskStore(directory: dir, movies: movies); try store.update { $0.enabled = true }
        let vault = MemoryVault(), config = vault.value!, board = TestClipboard()
        let client = try SyncClient(store: store, vault: vault, clipboard: board, protocolClasses: [VideoRelayStub.self]); defer { client.stop() }
        func recording(_ bytes: Data, name: String = "Screen_recording_20261125_175910.mp4") -> VideoInfo {
            VideoInfo(blob: newID(), name: name, mime: "video/mp4", size: bytes.count, sha256: SyncCrypto.sha256(bytes), parts: (bytes.count + SyncCrypto.videoPart - 1) / SyncCrypto.videoPart, duration: 17_352, width: 1080, height: 2410)
        }
        func upload(_ bytes: Data, _ video: VideoInfo, spoil: Int? = nil) throws {
            for i in 0..<video.parts {
                let plain = bytes.subdata(in: i * SyncCrypto.videoPart..<min(bytes.count, (i + 1) * SyncCrypto.videoPart))
                let box = try AES.GCM.seal(plain, using: SymmetricKey(data: SyncCrypto.decode(config.key)!), authenticating: Data("clipboard-video-v1|\(config.group)|\(video.blob)|\(i)|\(video.parts)".utf8))
                var sealed = box.nonce.withUnsafeBytes { Data($0) } + box.ciphertext + box.tag
                if spoil == i { sealed[40] ^= 1 }
                VideoRelayStub.parts["/v1/videos/\(video.blob)/\(i)"] = sealed
            }
        }
        let phone = newID(); var seq: Int64 = 0
        func announce(_ video: VideoInfo) async throws {
            seq += 1
            let e = try SyncCrypto.seal(Payload(text: "", name: "Pixel 11 Pro", video: video), header: Envelope(v: 3, group: config.group, id: newID(), origin: phone, clip: newID(), kind: "copy", clock: seq, blob: video.blob), key: config.key)
            try await client.receive(EventRow(seq: seq, envelope: e), live: true, snapshot: false)
        }
        func settled(_ blob: String) async throws -> Clip? {
            for _ in 0..<300 { if let c = client.state.clips.first(where: { $0.video?.blob == blob }), c.videoState != "receiving" { return c }; try await Task.sleep(for: .milliseconds(20)) }
            return client.state.clips.first { $0.video?.blob == blob }
        }
        var bytes = Data(count: SyncCrypto.videoPart + 123_457); for i in stride(from: 0, to: bytes.count, by: 4093) { bytes[i] = UInt8(i % 251) }
        let video = recording(bytes); try upload(bytes, video)
        let before = board.version
        try await announce(video)
        expectEqual(board.version, before, "a recording never replaces the Mac clipboard by itself")
        let arrived = try await settled(video.blob)
        expectEqual(arrived?.videoState, "ready"); expectEqual(arrived?.source, "Pixel 11 Pro")
        expectEqual(try Data(contentsOf: movies.appendingPathComponent(video.name)), bytes)
        expectEqual(VideoRelayStub.confirmed, ["/v1/videos/\(video.blob)/received"])
        expectEqual(arrived?.videoConfirmed, true)
        // A confirmation that didn't get through is sent again on the next connection, without downloading again.
        try store.update { s in if let i = s.clips.firstIndex(where: { $0.video?.blob == video.blob }) { s.clips[i].videoConfirmed = false } }
        let retry = try SyncClient(store: store, vault: vault, clipboard: board, protocolClasses: [VideoRelayStub.self]); defer { retry.stop() }
        VideoRelayStub.parts = [:]; retry.resumeVideos()
        for _ in 0..<200 { if retry.state.clips.first(where: { $0.video?.blob == video.blob })?.videoConfirmed == true { break }; try await Task.sleep(for: .milliseconds(10)) }
        expectEqual(retry.state.clips.first { $0.video?.blob == video.blob }?.videoConfirmed, true)
        expectEqual(VideoRelayStub.confirmed.count, 2); retry.stop()
        try upload(bytes, video)
        expectTrue(client.copy(arrived!)); expectEqual(board.file, movies.appendingPathComponent(video.name))
        client.pollClipboard(); expectTrue(client.state.outbox.isEmpty)
        try await announce(video); expectEqual(client.state.clips.filter { $0.video?.blob == video.blob }.count, 1)
        // The same name again gets its own file; the first stays.
        let second = recording(bytes); try upload(bytes, second); try await announce(second)
        let secondClip = try await settled(second.blob); expectEqual(secondClip?.videoFile, "Screen_recording_20261125_175910 2.mp4")
        let expired = recording(Data(repeating: 1, count: 300)); try await announce(expired)
        let expiredClip = try await settled(expired.blob); expectEqual(expiredClip?.videoState, "expired"); expectFalse(client.copy(client.state.clips.first { $0.video?.blob == expired.blob }!))
        let altered = recording(bytes); try upload(bytes, altered, spoil: 1); try await announce(altered)
        let alteredClip = try await settled(altered.blob); expectEqual(alteredClip?.videoState, "failed")
        expectFalse(FileManager.default.fileExists(atPath: movies.appendingPathComponent("Screen_recording_20261125_175910 3.mp4").path))
        // Removing it from history removes its saved file; pinning stays on this Mac.
        let saved = client.state.clips.first { $0.video?.blob == video.blob }!
        client.pin(saved); expectTrue(client.state.clips.first { $0.id == saved.id }!.pinned); expectTrue(client.state.outbox.isEmpty)
        client.pin(client.state.clips.first { $0.id == saved.id }!); client.remove(client.state.clips.first { $0.id == saved.id }!)
        expectFalse(FileManager.default.fileExists(atPath: movies.appendingPathComponent(video.name).path))
        // Three days on, an unpinned recording leaves history and its file.
        try store.update { s in if let i = s.clips.firstIndex(where: { $0.video?.blob == second.blob }) { s.clips[i].time = wallMS() - StoreState.keepRecordingsMS - 1 } }
        let later = try SyncClient(store: store, vault: vault, clipboard: board, protocolClasses: [VideoRelayStub.self]); defer { later.stop() }
        expectFalse(later.state.clips.contains { $0.video?.blob == second.blob })
        expectFalse(FileManager.default.fileExists(atPath: movies.appendingPathComponent("Screen_recording_20261125_175910 2.mp4").path))
    }
}
