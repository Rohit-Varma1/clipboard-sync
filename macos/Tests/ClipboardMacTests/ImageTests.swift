import Foundation

struct ImageFixture: Decodable {
    var key: String; var group: String; var image: ImageInfo; var png: String; var encrypted: String; var envelope: Envelope
    static func load() throws -> ImageFixture { try JSONDecoder().decode(Self.self, from: Data(contentsOf: URL(fileURLWithPath: "../test-fixtures/image-wire.json"))) }
}
final class ImageTests {
    func testIndependentNodeImageFixtureAndAuthenticatedMetadata() throws {
        let f = try ImageFixture.load(), plain = SyncCrypto.decode(f.png)!, encrypted = SyncCrypto.decode(f.encrypted)!
        expectEqual(try SyncCrypto.open(f.envelope, key: f.key).image, f.image)
        expectEqual(try SyncCrypto.openImage(encrypted, image: f.image, group: f.group, key: f.key), plain)
        try ImageCodec.validate(plain, info: f.image)
        let captured = try ImageCodec.capture(plain)
        expectEqual(captured.bytes, plain); expectEqual(captured.info.width, 4); expectEqual(captured.info.height, 3)
        var corrupted = encrypted; corrupted[18] ^= 1
        expectThrows(try SyncCrypto.openImage(corrupted, image: f.image, group: f.group, key: f.key))
        expectThrows(try SyncCrypto.openImage(encrypted, image: f.image, group: newID(), key: f.key))
        var moved = f.envelope; moved.blob = newID(); expectThrows(try SyncCrypto.open(moved, key: f.key))
        var huge = f.image; huge.width = 32768; expectThrows(try huge.validate())
        var unsafe = f.image; unsafe.sha256 = "../../private"; expectThrows(try unsafe.validate())
        expectThrows(try ImageCodec.capture(Data("not an image".utf8)))
    }
    func testImageFilesAndEncryptedOutboxSurviveHistoryRemoval() throws {
        let f = try ImageFixture.load(), bytes = SyncCrypto.decode(f.png)!
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        defer { try? FileManager.default.removeItem(at: directory) }
        let disk = try DiskStore(directory: directory)
        let identity = Identity(url: "https://clipboard.invalid", group: f.group, key: f.key, id: newID(), token: SyncCrypto.token(), name: "Test", pending: false)
        try disk.saveImage(bytes, info: f.image); try disk.queueImage(f.image, config: identity)
        try disk.update { $0.outbox.append(Queued(envelope: f.envelope, created: 1, process: "test")) }
        try disk.pruneImages()
        expectFalse(FileManager.default.fileExists(atPath: disk.imageURL(f.image).path))
        let outgoing = try disk.outgoingURL(group: f.group, blob: f.image.blob)
        let restored = try DiskStore(directory: directory); try restored.pruneImages()
        expectEqual(try SyncCrypto.openImage(Data(contentsOf: outgoing), image: f.image, group: f.group, key: f.key), bytes)
        let mode = try FileManager.default.attributesOfItem(atPath: outgoing.path)[.posixPermissions] as? Int
        expectEqual(mode, 0o600)
        try restored.update { $0.outbox = [] }; try restored.pruneImages()
        expectFalse(FileManager.default.fileExists(atPath: outgoing.path))
    }
    func testImagesRespectPinAndLocalStorageRetention() throws {
        let f = try ImageFixture.load(); var state = StoreState()
        var image = f.image; image.size = SyncCrypto.maxImage
        for i in 0..<40 { var clip = Clip(id: newID(), text: "", time: Int64(i), source: "Test", image: image); if i == 0 { clip.localPinned = true }; state.clips.append(clip) }
        for i in 0..<10 { state.clips.append(Clip(id: newID(), text: "older text \(i)", time: Int64(i - 10), source: "Test")) }
        state.trim(); expectEqual(state.clips.count, 43); expectTrue(state.clips.contains { $0.localPinned })
        expectEqual(state.clips.filter { $0.image == nil }.count, 10, "The image budget never evicts text")
        var pin = f.envelope; pin.kind = "pin"; pin.clock = 2
        let payload = Payload(text: "", name: "Image source", image: f.image)
        try state.applyPin(pin, payload: payload, local: false)
        expectTrue(state.clips.first { $0.id == pin.clip }!.sharedPinned)
        var unpin = pin; unpin.kind = "unpin"; unpin.clock = 3; try state.applyPin(unpin, payload: payload, local: false)
        try state.applyPin(pin, payload: payload, local: false)
        expectFalse(state.clips.first { $0.id == pin.clip }!.pinned)
    }
    func testHistoryLimitsRemoveOldClipsAndShrinkImageBudget() throws {
        let f = try ImageFixture.load(); var state = StoreState(); let day: Int64 = 86_400_000, now: Int64 = 1_000 * day
        state.clips = [Clip(id: newID(), text: "stale", time: now - 8 * day, source: "Test"),
                       Clip(id: newID(), text: "fresh", time: now - day, source: "Test")]
        var pinned = Clip(id: newID(), text: "pinned", time: now - 400 * day, source: "Test"); pinned.localPinned = true; state.clips.append(pinned)
        state.trim(now: now); expectEqual(state.clips.count, 3, "Forever keeps old clips")
        state.keepDays = 7; state.trim(now: now)
        expectEqual(Set(state.clips.map(\.text)), ["fresh", "pinned"])
        var image = f.image; image.size = 60 * 1024 * 1024
        for i in 0..<3 { state.clips.append(Clip(id: newID(), text: "", time: now - Int64(3 - i), source: "Test", image: image)) }
        state.imageMB = 128; state.trim(now: now)
        expectEqual(state.clips.filter { $0.image != nil }.count, 2); expectTrue(state.clips.contains { $0.text == "fresh" })
        let legacy = try JSONDecoder().decode(StoreState.self, from: Data(#"{"clips":[],"outbox":[],"pins":{},"cursor":0,"clock":0,"clipboardClock":0,"clipboardOrigin":"","enabled":false,"pinsOnly":false}"#.utf8))
        expectEqual(legacy.keepDays, nil); expectEqual(legacy.imageMB, nil)
        expectTrue(HistoryLimits.shorter(0, 30)); expectFalse(HistoryLimits.shorter(7, 0))
    }
}
