import Foundation

private final class ClearVault: IdentityVault {
    var value: Identity? = Identity(url: "https://clipboard.invalid", group: newID(), key: SyncCrypto.token(), id: newID(), token: SyncCrypto.token(), name: "Mac test", pending: false)
    func load() throws -> Identity? { value }
    func save(_ identity: Identity) throws { value = identity }
    func clear() throws { value = nil }
}
@MainActor private final class ClearBoard: ClipboardPort {
    var version = 1; let available = true; let accessNote: String? = nil; var writes = 0
    var text: String?
    func readText(requestAccess: Bool) -> String? { text }
    func write(_ text: String, sensitive: Bool) -> Bool { writes += 1; return true }
}

final class ClearTests {
    /// Clear unpinned on the Mac: everything unpinned hides at once (all kinds, whatever the search); Undo brings it all
    /// back; left alone it goes for good, and lasts after a restart. Pins, a clip pinned meanwhile and one arriving
    /// meanwhile stay; nothing is sent and the clipboard is untouched; a second clear finishes the first.
    @MainActor func testClearUnpinnedWithUndo() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
        let movies = dir.appendingPathComponent("movies")
        let store = try DiskStore(directory: dir, movies: movies)
        let shot = try ImageCodec.capture(Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==")!)
        try store.saveImage(shot.bytes, info: shot.info)
        try FileManager.default.createDirectory(at: movies, withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: movies.appendingPathComponent("Screen.mp4").path, contents: Data("mp4".utf8))
        let video = VideoInfo(blob: newID(), name: "Screen.mp4", mime: "video/mp4", size: 3, sha256: String(repeating: "c", count: 64), parts: 1, duration: 1000, width: 10, height: 10)
        let now = wallMS()
        try store.update { s in
            s.enabled = true
            s.clips = [Clip(id: "pin", text: "shared pin", time: now - 1000, source: "Pixel", sharedPinned: true, label: "Kept name"),
                       Clip(id: "mine", text: "Mac's own pin", time: now - 2000, source: "MacBook", localPinned: true),
                       Clip(id: "a", text: "text", time: now - 3000, source: "Pixel"), Clip(id: "b", text: "https://example.com", time: now - 4000, source: "Oppo"),
                       Clip(id: "c", text: "", time: now - 5000, source: "Pixel", image: shot.info),
                       Clip(id: "d", text: "", time: now - 6000, source: "Pixel", video: video, videoState: "ready", videoFile: "Screen.mp4"),
                       Clip(id: "e", text: "to be pinned meanwhile", time: now - 7000, source: "Pixel")]
        }
        let board = ClearBoard(), client = try SyncClient(store: store, vault: ClearVault(), clipboard: board); defer { client.stop() }
        let pending = PendingClear(seconds: 0.4)
        expectEqual(pending.unpinnedCount(client), 5)
        // Undo brings every clip back.
        expectEqual(pending.clear(client), 5); expectEqual(pending.ids, ["a", "b", "c", "d", "e"]); expectEqual(pending.unpinnedCount(client), 0)
        pending.undo(); try await Task.sleep(for: .milliseconds(700))
        expectEqual(pending.ids, []); expectEqual(client.state.clips.count, 7)
        // Left alone: gone for good, except what was pinned or arrived meanwhile.
        expectEqual(pending.clear(client), 5)
        client.pin(client.state.clips.first { $0.id == "e" }!)
        try store.update { $0.clips.append(Clip(id: "new", text: "arrived meanwhile", time: wallMS(), source: "Pixel")) }
        let reopened = try SyncClient(store: store, vault: ClearVault(), clipboard: board); defer { reopened.stop() }
        _ = reopened // a second client reads the same store; the first holds the pending clear
        try await Task.sleep(for: .milliseconds(900))
        expectEqual(pending.ids, [])
        let after = try DiskStore(directory: dir, movies: movies).state
        expectEqual(after.clips.map(\.id).sorted(), ["e", "mine", "new", "pin"])
        expectEqual(after.clips.first { $0.id == "pin" }?.label, "Kept name")
        expectThrows(try store.imageData(shot.info)) // its picture file went with it
        expectFalse(FileManager.default.fileExists(atPath: movies.appendingPathComponent("Screen.mp4").path)) // as Remove does
        expectEqual(after.outbox.filter { $0.envelope.kind == "copy" }.count, 0); expectEqual(board.writes, 0)
        // A second clear finishes the first at once and takes a fresh selection.
        try store.update { $0.clips.append(Clip(id: "x", text: "x", time: wallMS(), source: "Pixel")) }
        let c2 = try SyncClient(store: try DiskStore(directory: dir, movies: movies), vault: ClearVault(), clipboard: board); defer { c2.stop() }
        let p2 = PendingClear(seconds: 30)
        expectEqual(p2.clear(c2), 2) // "new" and "x"
        expectEqual(p2.clear(c2), 0); expectEqual(p2.ids, []) // the first went at once; nothing left to clear
        expectEqual(c2.state.clips.map(\.id).sorted(), ["e", "mine", "pin"])
    }
    /// Copying a cleared clip's text again during Undo (the same clip comes back, fresher): it shows at once and stays.
    @MainActor func testCopyingAClearedClipAgainKeepsIt() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir)
        try store.update { $0.enabled = true; $0.clips = [Clip(id: "a", text: "copy me again", time: wallMS() - 5000, source: "MacBook"), Clip(id: "b", text: "other", time: wallMS() - 6000, source: "Pixel")] }
        let board = ClearBoard(), client = try SyncClient(store: store, vault: ClearVault(), clipboard: board); defer { client.stop() }
        let pending = PendingClear(seconds: 0.5)
        expectEqual(pending.clear(client), 2)
        try await Task.sleep(for: .milliseconds(20))
        board.text = "copy me again"; board.version += 1; client.pollClipboard() // copied again on the Mac
        let again = client.state.clips.first { $0.text == "copy me again" }!
        expectFalse(pending.hides(again)); expectTrue(pending.hides(client.state.clips.first { $0.id == "b" }!))
        try await Task.sleep(for: .milliseconds(900))
        expectEqual(try DiskStore(directory: dir).state.clips.map(\.text), ["copy me again"])
    }
    /// The same clip copied again on the Pixel arrives during Undo (same clip id, from the relay): it shows at once and
    /// stays, on the Mac and the iPhone alike (both use this client and this rule).
    @MainActor func testTheSameClipArrivingAgainDuringUndoStays() async throws {
        let vault = ClearVault(), identity = vault.value!
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(newID()); defer { try? FileManager.default.removeItem(at: dir) }
        let store = try DiskStore(directory: dir)
        try store.update { $0.enabled = true; $0.cursor = 10; $0.clips = [Clip(id: "a1a1a1a1-0000-4000-8000-000000000001", text: "from the Pixel", time: wallMS() - 5000, source: "Pixel"), Clip(id: "b", text: "other", time: wallMS() - 6000, source: "Pixel")] }
        let client = try SyncClient(store: store, vault: vault, clipboard: ClearBoard()); defer { client.stop() }
        let pending = PendingClear(seconds: 0.6)
        expectEqual(pending.clear(client), 2)
        try await Task.sleep(for: .milliseconds(20))
        let e = try SyncCrypto.seal(Payload(text: "from the Pixel", name: "Pixel"), header: Envelope(group: identity.group, id: newID(), origin: newID(), clip: "a1a1a1a1-0000-4000-8000-000000000001", kind: "copy", clock: 5), key: identity.key)
        try await client.receive(EventRow(seq: 11, envelope: e), live: true, snapshot: false, deadline: monotonicMS() + 9000)
        expectTrue(pending.chosen["a1a1a1a1-0000-4000-8000-000000000001"] != nil) // it arrived while the clear was still waiting
        let again = client.state.clips.first { $0.text == "from the Pixel" }!
        expectEqual(again.id, "a1a1a1a1-0000-4000-8000-000000000001"); expectFalse(pending.hides(again))
        try await Task.sleep(for: .milliseconds(1000))
        expectEqual(try DiskStore(directory: dir).state.clips.map(\.text), ["from the Pixel"])
    }
}
