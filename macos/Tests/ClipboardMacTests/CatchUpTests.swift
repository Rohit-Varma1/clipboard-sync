import Foundation
import CoreGraphics
import ImageIO

/// Serves `/v1/images/<blob>` from a table for the catch-up checks; anything missing is a 404.
private final class CatchUpRelay: URLProtocol {
    nonisolated(unsafe) static var images: [String: Data] = [:]
    nonisolated(unsafe) static var asked: [String] = []
    /// These lose the connection on their first request.
    nonisolated(unsafe) static var dropOnce: Set<String> = []
    /// These always lose the connection; these answer only after a wait (seconds).
    nonisolated(unsafe) static var dropAlways: Set<String> = []
    nonisolated(unsafe) static var slow: [String: Double] = [:]
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let blob = request.url!.lastPathComponent; Self.asked.append(blob)
        if Self.dropOnce.remove(blob) != nil || Self.dropAlways.contains(blob) { client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost)); return }
        if let wait = Self.slow[blob] {
            DispatchQueue.global().asyncAfter(deadline: .now() + wait) { [self] in self.answer(blob) }; return
        }
        answer(blob)
    }
    private func answer(_ blob: String) {
        let body = Self.images[blob]
        let response = HTTPURLResponse(url: request.url!, statusCode: body == nil ? 404 : 200, httpVersion: nil, headerFields: ["Content-Length": String(body?.count ?? 0)])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        if let body { client?.urlProtocol(self, didLoad: body) }
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
private final class Vault: IdentityVault {
    var value: Identity?
    init(_ identity: Identity) { value = identity }
    func load() throws -> Identity? { value }
    func save(_ identity: Identity) throws { value = identity }
    func clear() throws { value = nil }
}
@MainActor private final class Board: ClipboardPort {
    var version = 1; let available = true; let accessNote: String? = nil; var writes = 0
    func readText(requestAccess: Bool) -> String? { nil }
    func write(_ text: String, sensitive: Bool) -> Bool { writes += 1; version += 1; return true }
    func writeImage(_ data: Data, mime: String) -> Bool { writes += 1; version += 1; return true }
}
/// A small PNG that differs with `seed`.
private func png(_ seed: Int) throws -> CapturedImage {
    let c = CGContext(data: nil, width: 40 + seed, height: 30, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    c.setFillColor(red: CGFloat(seed % 7) / 7, green: 0.4, blue: 0.8, alpha: 1); c.fill(CGRect(x: 0, y: 0, width: 20, height: 30))
    let out = NSMutableData(), d = CGImageDestinationCreateWithData(out, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(d, c.makeImage()!, nil); CGImageDestinationFinalize(d)
    return try ImageCodec.capture(out as Data)
}

final class CatchUpTests {
    /// Days of copies, pins, unpins, names, an order, pictures (one expired) and a recording, caught up in batches of
    /// 50, end the same as one by one: same clips, pins, names, order, cursor and clock. The newest copy is on top,
    /// nothing goes on the clipboard, and on the iPhone the pictures follow (the expired one is marked, not retried).
    @MainActor func testCatchingUpInBatchesEndsTheSameAsOneByOne() async throws {
        let identity = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "Mac test", pending: false)
        let pixel = "aaaaaaaa-0000-4000-8000-000000000001", oppo = "aaaaaaaa-0000-4000-8000-000000000002"
        var clock: Int64 = 0, rows: [EventRow] = []
        func add(_ origin: String, _ kind: String, clip: String = newID(), text: String = "", image: ImageInfo? = nil, label: String? = nil, order: [String]? = nil, video: VideoInfo? = nil) throws {
            clock += 1
            let v = order != nil ? 4 : video != nil ? 3 : image != nil ? 2 : 1
            let e = try SyncCrypto.seal(Payload(text: text, name: origin == pixel ? "Pixel" : "Oppo", image: image, label: label, video: video, order: order),
                                        header: Envelope(v: v, group: identity.group, id: newID(), origin: origin, clip: order != nil ? identity.group : clip, kind: kind, clock: clock, blob: image?.blob ?? video?.blob), key: identity.key)
            rows.append(EventRow(seq: Int64(rows.count + 1), envelope: e))
        }
        let pictures = try (0..<4).map { try png($0) }
        CatchUpRelay.images = [:]
        for (i, p) in pictures.enumerated() where i != 1 { CatchUpRelay.images[p.info.blob] = try SyncCrypto.sealImage(p.bytes, image: p.info, group: identity.group, key: identity.key) }
        var copied: [String] = [], pinIDs: [String] = []
        for i in 1...130 {
            let id = newID(); copied.append(id)
            try add(i % 3 == 0 ? oppo : pixel, "copy", clip: id, text: "copy \(i)")
            if i % 10 == 0 { try add(pixel, "copy", clip: id, text: "copy \(i)") } // copied again
            if i % 17 == 0 { try add(pixel, "pin", clip: id, text: "copy \(i)", label: i % 34 == 0 ? "Name \(i)" : nil); pinIDs.append(id) }
            if i == 40 { try add(oppo, "unpin", clip: copied[16], text: "copy 17") }
            if i % 31 == 0 { try add(i % 2 == 0 ? pixel : oppo, "copy", image: pictures[(i / 31) % 3].info) }
            if i == 60 { try add(identity.id, "copy", text: "made on this device earlier") }
            if i == 70 { try add(pixel, "pin", text: "", image: pictures[3].info, label: "Photo pin") }
            if i == 90 { try add(pixel, "order", order: Array(pinIDs.reversed())) }
            if i == 100 { try add(pixel, "copy", video: VideoInfo(blob: newID(), name: "Screen.mp4", mime: "video/mp4", size: 10, sha256: String(repeating: "a", count: 64), parts: 1, duration: 1000, width: 10, height: 10)) }
        }
        try add(pixel, "copy", text: "NEWEST")

        func client(later: Bool) throws -> (SyncClient, DiskStore, Board, URL) {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
            let store = try DiskStore(directory: dir, movies: dir.appendingPathComponent("movies")); try store.update { $0.enabled = true }
            let board = Board(), c = try SyncClient(store: store, vault: Vault(identity), clipboard: board, protocolClasses: [CatchUpRelay.self])
            c.picturesLater = later; return (c, store, board, dir)
        }
        let (one, _, oneBoard, d1) = try client(later: false), (mac, _, macBoard, d2) = try client(later: false), (phone, phoneStore, phoneBoard, d3) = try client(later: true)
        defer { for c in [one, mac, phone] { c.stop() }; for d in [d1, d2, d3] { try? FileManager.default.removeItem(at: d) } }
        for row in rows { try await one.receive(row, live: false, snapshot: false) }
        for start in stride(from: 0, to: rows.count, by: 50) { try await mac.receiveBatch(Array(rows[start..<min(start + 50, rows.count)]), snapshot: false) }
        CatchUpRelay.asked = []; CatchUpRelay.dropOnce = [pictures[0].info.blob, pictures[3].info.blob] // A dropped connection is tried again.
        for start in stride(from: 0, to: rows.count, by: 50) { try await phone.receiveBatch(Array(rows[start..<min(start + 50, rows.count)]), snapshot: false) }
        // On the iPhone the copies are all there before any picture was asked for.
        expectTrue(phone.state.clips.contains { $0.text == "NEWEST" })
        expectTrue(phone.state.clips.contains { $0.image != nil && phone.pictureWaiting($0) })

        func summary(_ c: SyncClient) -> [String] {
            c.state.clips.map { "\($0.id)|\($0.text)|\($0.source)|\($0.pinned)|\($0.label ?? "")|\($0.image?.blob ?? "")|\($0.video?.blob ?? "")" }.sorted()
        }
        for c in [mac, phone] {
            expectEqual(summary(c), summary(one))
            expectEqual(c.state.pinnedInOrder().map(\.id), one.state.pinnedInOrder().map(\.id))
            expectEqual(c.state.cursor, one.state.cursor); expectEqual(c.state.clock, one.state.clock)
            expectEqual(c.state.pins.mapValues { "\($0.clock)|\($0.pinned)|\($0.origin)|\($0.named ?? false)" }, one.state.pins.mapValues { "\($0.clock)|\($0.pinned)|\($0.origin)|\($0.named ?? false)" })
            expectEqual(c.state.order?.list, one.state.order?.list); expectEqual(c.state.order?.clock, one.state.order?.clock)
            // Newest on top, and every caught-up copy in the order it was made. (The Mac takes batches with pictures one
            // by one, as it always did, where copies saved within the same millisecond can tie.)
            guard c === phone else { continue }
            let recent = c.state.clips.filter { !$0.pinned }.sorted { $0.time > $1.time }
            expectEqual(recent.first?.text, "NEWEST")
            let texts = recent.compactMap { clip in clip.text.hasPrefix("copy ") ? Int(clip.text.dropFirst(5)) : nil }
            expectEqual(texts, texts.sorted(by: >))
            // The recording (sent after copy 100) sits between copy 101 and copy 100.
            let film = recent.firstIndex { $0.video != nil }
            expectTrue(film != nil && recent[film! - 1].text == "copy 101" && recent[film! + 1].text == "copy 100")
        }
        expectEqual(oneBoard.writes + macBoard.writes + phoneBoard.writes, 0)
        expectEqual(mac.status, "History caught up · current clipboard kept")
        // The pictures follow on the iPhone: three arrive, the expired one is marked and not asked for again.
        let deadline = Date().addingTimeInterval(10)
        while Date() < deadline, phone.state.clips.contains(where: { phone.pictureWaiting($0) }) { try await Task.sleep(for: .milliseconds(20)) }
        for (i, p) in pictures.enumerated() {
            let clip = phone.state.clips.first { $0.image?.blob == p.info.blob }
            expectTrue(clip != nil)
            if i == 1 { expectEqual(clip?.imageGone, true); expectThrows(try phoneStore.imageData(p.info)) }
            else { expectEqual(try phoneStore.imageData(p.info), p.bytes); expectFalse(phone.pictureWaiting(clip!)) }
        }
        expectEqual(phone.picturesArrived, 3)
        let asked = CatchUpRelay.asked.count
        phone.fetchPictures(); try await Task.sleep(for: .milliseconds(200))
        expectEqual(CatchUpRelay.asked.count, asked)
        // Survives a restart as saved.
        expectEqual(try DiskStore(directory: d3, movies: d3.appendingPathComponent("movies")).state.clips.first { $0.image?.blob == pictures[1].info.blob }?.imageGone, true)
    }
    /// A batch with something unexpected (a clip id reused for other text) stops exactly where one by one stops.
    @MainActor func testABadEventInABatchStopsWhereOneByOneStops() async throws {
        let identity = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "Mac test", pending: false)
        let pixel = "aaaaaaaa-0000-4000-8000-000000000001", reused = newID()
        var rows: [EventRow] = []
        for (i, (clip, text)) in [(newID(), "a"), (reused, "b"), (newID(), "c"), (reused, "not b"), (newID(), "e")].enumerated() {
            rows.append(EventRow(seq: Int64(i + 1), envelope: try SyncCrypto.seal(Payload(text: text, name: "Pixel"), header: Envelope(group: identity.group, id: newID(), origin: pixel, clip: clip, kind: "copy", clock: Int64(i + 1)), key: identity.key)))
        }
        var ends: [[String]] = [], cursors: [Int64] = []
        for batch in [false, true] {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
            let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
            let c = try SyncClient(store: store, vault: Vault(identity), clipboard: Board()); defer { c.stop() }
            var threw = false
            do { if batch { try await c.receiveBatch(rows, snapshot: false) } else { for row in rows { try await c.receive(row, live: false, snapshot: false) } } } catch { threw = true }
            expectTrue(threw); ends.append(c.state.clips.map(\.text).sorted()); cursors.append(c.state.cursor)
        }
        expectEqual(ends[0], ends[1]); expectEqual(cursors[0], cursors[1]); expectEqual(cursors[1], 3)
        // An unreadable row (altered on the way) and a repeated row: rows before it are kept, as one by one keeps them.
        var tampered = rows; tampered[2].envelope.data = String(tampered[2].envelope.data.reversed())
        let repeated = [rows[0], rows[1], rows[1], rows[0]] + tampered.suffix(3)
        var keptEnds: [[String]] = [], keptCursors: [Int64] = []
        for batch in [false, true] {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
            let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
            let c = try SyncClient(store: store, vault: Vault(identity), clipboard: Board()); defer { c.stop() }
            do { if batch { try await c.receiveBatch(repeated, snapshot: false) } else { for row in repeated { try await c.receive(row, live: false, snapshot: false) } } } catch {}
            keptEnds.append(c.state.clips.map(\.text).sorted()); keptCursors.append(c.state.cursor)
        }
        expectEqual(keptEnds[0], keptEnds[1]); expectEqual(keptEnds[1], ["a", "b"]); expectEqual(keptCursors[0], keptCursors[1]); expectEqual(keptCursors[1], 2)
    }
    /// A picture whose download is bigger than the picture can be is refused and marked, never saved.
    @MainActor func testAnOversizedPictureIsRefused() async throws {
        let identity = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "x", pending: false)
        let p = try png(3)
        CatchUpRelay.images = [p.info.blob: try SyncCrypto.sealImage(p.bytes, image: p.info, group: identity.group, key: identity.key) + Data(count: 5000)]
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let c = try SyncClient(store: store, vault: Vault(identity), clipboard: Board(), protocolClasses: [CatchUpRelay.self]); defer { c.stop() }
        c.picturesLater = true
        let e = try SyncCrypto.seal(Payload(text: "", name: "Pixel", image: p.info), header: Envelope(v: 2, group: identity.group, id: newID(), origin: newID(), clip: newID(), kind: "copy", clock: 1, blob: p.info.blob), key: identity.key)
        try await c.receiveBatch([EventRow(seq: 1, envelope: e)], snapshot: false)
        let deadline = Date().addingTimeInterval(5)
        while Date() < deadline, c.state.clips.first?.imageGone != true { try await Task.sleep(for: .milliseconds(20)) }
        expectEqual(c.state.clips.first?.imageGone, true); expectThrows(try store.imageData(p.info)); expectEqual(c.picturesArrived, 0)
    }
    /// Clear unpinned: the chosen unpinned clips leave in one save; pins, one pinned since, and new arrivals stay.
    @MainActor func testClearUnpinnedKeepsPinsAndNewArrivals() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir)
        let picture = try png(9)
        try store.saveImage(picture.bytes, info: picture.info)
        try store.update { s in
            s.clips = [Clip(id: "p", text: "pin", time: 5, source: "Pixel", sharedPinned: true), Clip(id: "a", text: "a", time: 4, source: "Pixel"),
                       Clip(id: "b", text: "", time: 3, source: "Pixel", image: picture.info), Clip(id: "c", text: "c", time: 2, source: "Pixel")]
        }
        let c = try SyncClient(store: store, vault: Vault(Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "x", pending: false)), clipboard: Board()); defer { c.stop() }
        let chosen = Dictionary(uniqueKeysWithValues: c.state.clips.filter { !$0.pinned }.map { ($0.id, $0.time) })
        try store.update { s in s.clips.append(Clip(id: "new", text: "arrived meanwhile", time: 9, source: "Oppo")); s.clips[3].localPinned = true }
        let reopened = try SyncClient(store: store, vault: Vault(Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "x", pending: false)), clipboard: Board()); defer { reopened.stop() }
        reopened.removeUnpinned(chosen)
        expectEqual(reopened.state.clips.map(\.id).sorted(), ["c", "new", "p"])
        expectThrows(try store.imageData(picture.info)) // Its picture file went with it.
        expectEqual(reopened.state.outbox.count, 0) // Nothing is sent.
        expectEqual(try DiskStore(directory: dir).state.clips.count, 3)
    }
    /// Picture storage full, and the clips before stamped a moment ahead of the clock (an earlier batch): the newest
    /// caught-up picture is kept and the oldest picture leaves, never the other way round.
    @MainActor func testTheNewestPictureSurvivesAFullPictureAllowance() async throws {
        let identity = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "x", pending: false)
        let p = try png(5)
        let big = ImageInfo(blob: newID(), mime: "image/png", size: 1024 * 1024 - 10, sha256: String(repeating: "b", count: 64), width: 10, height: 10)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir)
        try store.update { $0.enabled = true; $0.imageMB = 1; $0.clips = [Clip(id: "old", text: "", time: wallMS() + 5000, source: "Pixel", image: big)] }
        let c = try SyncClient(store: store, vault: Vault(identity), clipboard: Board(), protocolClasses: [CatchUpRelay.self]); defer { c.stop() }
        c.picturesLater = true
        let e = try SyncCrypto.seal(Payload(text: "", name: "Pixel", image: p.info), header: Envelope(v: 2, group: identity.group, id: newID(), origin: newID(), clip: newID(), kind: "copy", clock: 1, blob: p.info.blob), key: identity.key)
        try await c.receiveBatch([EventRow(seq: 1, envelope: e)], snapshot: false)
        expectEqual(c.state.clips.map { $0.image?.blob }, [p.info.blob])
        expectEqual(c.state.cursor, 1)
    }
    /// A picture that used up its tries while others still download: a tap gets it fetched in that same run.
    @MainActor func testATapRetriesAPictureWhileOthersDownload() async throws {
        let identity = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "x", pending: false)
        let a = try png(6), b = try png(7)
        for p in [a, b] { CatchUpRelay.images[p.info.blob] = try SyncCrypto.sealImage(p.bytes, image: p.info, group: identity.group, key: identity.key) }
        CatchUpRelay.dropAlways = [a.info.blob]; CatchUpRelay.slow = [b.info.blob: 7]
        defer { CatchUpRelay.dropAlways = []; CatchUpRelay.slow = [:] }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
        let c = try SyncClient(store: store, vault: Vault(identity), clipboard: Board(), protocolClasses: [CatchUpRelay.self]); defer { c.stop() }
        c.picturesLater = true
        var rows: [EventRow] = []
        for (i, p) in [a, b].enumerated() {
            rows.append(EventRow(seq: Int64(i + 1), envelope: try SyncCrypto.seal(Payload(text: "", name: "Pixel", image: p.info), header: Envelope(v: 2, group: identity.group, id: newID(), origin: newID(), clip: newID(), kind: "copy", clock: Int64(i + 1), blob: p.info.blob), key: identity.key)))
        }
        try await c.receiveBatch(rows, snapshot: false)
        try await Task.sleep(for: .milliseconds(5000)) // a's three tries are used up (1 s + 3 s apart); b still on its way
        let clipA = c.state.clips.first { $0.image?.blob == a.info.blob }!
        expectTrue(c.pictureWaiting(clipA))
        CatchUpRelay.dropAlways = []
        c.retryPicture(clipA)
        let deadline = Date().addingTimeInterval(8)
        while Date() < deadline, c.state.clips.contains(where: { c.pictureWaiting($0) }) { try await Task.sleep(for: .milliseconds(50)) }
        expectEqual(try store.imageData(a.info), a.bytes); expectEqual(try store.imageData(b.info), b.bytes)
    }
    /// On the Mac (pictures before their clips): a picture that can't be fetched stops the batch with the same saved
    /// clock, cursor and clips as one by one, even when a later picture in it has a higher clock.
    @MainActor func testAFailedPictureOnTheMacStopsWithTheSameClock() async throws {
        let identity = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "x", pending: false)
        let a = try png(11), b = try png(12)
        for p in [a, b] { CatchUpRelay.images[p.info.blob] = try SyncCrypto.sealImage(p.bytes, image: p.info, group: identity.group, key: identity.key) }
        CatchUpRelay.dropAlways = [a.info.blob]; defer { CatchUpRelay.dropAlways = [] }
        let phone = newID()
        func row(_ seq: Int64, _ clock: Int64, _ payload: Payload) throws -> EventRow {
            EventRow(seq: seq, envelope: try SyncCrypto.seal(payload, header: Envelope(v: payload.image == nil ? 1 : 2, group: identity.group, id: newID(), origin: phone, clip: newID(), kind: "copy", clock: clock, blob: payload.image?.blob), key: identity.key))
        }
        let rows = [try row(1, 1, Payload(text: "before", name: "Pixel")), try row(2, 10, Payload(text: "", name: "Pixel", image: a.info)),
                    try row(3, 15, Payload(text: "after", name: "Pixel")), try row(4, 20, Payload(text: "", name: "Pixel", image: b.info))]
        var ends: [String] = []
        for batch in [false, true] {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
            let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
            let c = try SyncClient(store: store, vault: Vault(identity), clipboard: Board(), protocolClasses: [CatchUpRelay.self]); defer { c.stop() }
            var threw = false
            do { if batch { try await c.receiveBatch(rows, snapshot: false) } else { for r in rows { try await c.receive(r, live: false, snapshot: false) } } } catch { threw = true }
            expectTrue(threw)
            let saved = try DiskStore(directory: dir).state
            ends.append("clock \(saved.clock) cursor \(saved.cursor) clips \(saved.clips.map(\.text).sorted())")
        }
        expectEqual(ends[1], ends[0]); expectEqual(ends[0], "clock 10 cursor 1 clips [\"before\"]")
        // A bad text row (a clip id reused for other text) before a picture with a higher clock: stops at that row.
        CatchUpRelay.dropAlways = []
        let reused = newID()
        func text(_ seq: Int64, _ clock: Int64, _ clip: String, _ t: String) throws -> EventRow {
            EventRow(seq: seq, envelope: try SyncCrypto.seal(Payload(text: t, name: "Pixel"), header: Envelope(group: identity.group, id: newID(), origin: phone, clip: clip, kind: "copy", clock: clock), key: identity.key))
        }
        let bad = [try text(1, 1, reused, "first"), try text(2, 12, reused, "other text"), try row(3, 20, Payload(text: "", name: "Pixel", image: b.info))]
        var badEnds: [String] = []
        for batch in [false, true] {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
            let store = try DiskStore(directory: dir); try store.update { $0.enabled = true }
            let c = try SyncClient(store: store, vault: Vault(identity), clipboard: Board(), protocolClasses: [CatchUpRelay.self]); defer { c.stop() }
            do { if batch { try await c.receiveBatch(bad, snapshot: false) } else { for r in bad { try await c.receive(r, live: false, snapshot: false) } } } catch {}
            let saved = try DiskStore(directory: dir).state
            badEnds.append("clock \(saved.clock) cursor \(saved.cursor) clips \(saved.clips.map(\.text).sorted())")
        }
        expectEqual(badEnds[1], badEnds[0]); expectEqual(badEnds[0], "clock 1 cursor 1 clips [\"first\"]")
    }
}
