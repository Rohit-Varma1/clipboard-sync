import Foundation
import Combine
import CryptoKit
import AVFoundation
import os

private let pictureLog = Logger(subsystem: "com.rohitvarma.clipboard", category: "pictures")

@MainActor protocol ClipboardPort: AnyObject {
    var version: Int { get }
    var available: Bool { get }
    var accessNote: String? { get }
    func readText(requestAccess: Bool) -> String?
    func readImage() -> Data?
    func write(_ text: String, sensitive: Bool) -> Bool
    func writeImage(_ data: Data, mime: String) -> Bool
    func writeFile(_ url: URL) -> Bool
}
extension ClipboardPort {
    func readImage() -> Data? { nil }
    func writeImage(_ data: Data, mime: String) -> Bool { false }
    func writeFile(_ url: URL) -> Bool { false }
}
private final class RedirectGuard: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
private struct Reply: Decodable {
    var devices: [Peer]?; var group: String?; var expires: Int64?; var seq: Int64?
}
struct EventRow: Decodable { var seq: Int64; var envelope: Envelope; var time: Int64? = nil }
private struct RelayMessage: Decodable {
    var type: String; var devices: [Peer]?; var events: [EventRow]?; var seq: Int64?; var envelope: Envelope?
    var head: Int64?; var serverTime: Int64?; var sentAt: Int64?; var live: Bool?; var time: Int64?
}
// Off the UI actor, even for a large screenshot. The picture lands in a file first and is read whole: reading the
// stream a byte at a time cost about as long as the download itself, which is what kept a catch-up waiting.
private actor ImageDownloader {
    func load(_ request: URLRequest, session: URLSession, limit: Int) async throws -> Data? {
        let cap = SizeCap(limit)
        let file: URL, response: URLResponse
        do { (file, response) = try await session.download(for: request, delegate: cap) }
        catch let error as URLError where error.code == .cancelled && cap.tripped && !Task.isCancelled { throw ClipboardError.invalidEnvelope }
        defer { try? FileManager.default.removeItem(at: file) }
        guard let http = response as? HTTPURLResponse else { throw ClipboardError.invalidEnvelope }
        if http.statusCode == 404 { return nil }
        guard http.statusCode == 200 else { throw ClipboardError.relay(http.statusCode, "image_download") }
        let size = (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? Int) ?? nil
        if response.expectedContentLength > limit || (size ?? Int.max) > limit { throw ClipboardError.invalidEnvelope }
        let bytes = try Data(contentsOf: file)
        try Task.checkCancellation(); return bytes
    }
}

/// Stops a picture download as soon as it grows past what the picture can be.
private final class SizeCap: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let limit: Int64, lock = NSLock()
    private var over = false
    var tripped: Bool { lock.lock(); defer { lock.unlock() }; return over }
    init(_ limit: Int) { self.limit = Int64(limit) }
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData _: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        guard totalBytesWritten > limit || totalBytesExpectedToWrite > limit else { return }
        lock.lock(); over = true; lock.unlock(); downloadTask.cancel()
    }
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {}
}

/// Fetches one recording's parts in order, checks each and the whole, and writes it to a partial file.
/// Runs off the UI actor; reports progress as it goes.
private actor VideoDownloader {
    enum Outcome { case saved, expired, broken }
    func fetch(_ video: VideoInfo, config: Identity, session: URLSession, partial: URL, request: @Sendable (Int) async throws -> URLRequest,
               progress: @escaping @Sendable (Int) async -> Void) async throws -> Outcome {
        FileManager.default.createFile(atPath: partial.path, contents: nil, attributes: [.posixPermissions: 0o600])
        let handle = try FileHandle(forWritingTo: partial); defer { try? handle.close() }
        try handle.truncate(atOffset: 0)
        var hasher = SHA256(); var written = 0
        for index in 0..<video.parts {
            try Task.checkCancellation()
            let (data, response) = try await session.data(for: await request(index))
            guard let http = response as? HTTPURLResponse else { throw ClipboardError.invalidEnvelope }
            if http.statusCode == 404 { return .expired }
            guard http.statusCode == 200 else { throw ClipboardError.relay(http.statusCode, "video_download") }
            guard let plain = try? SyncCrypto.openPart(data, index: index, video: video, group: config.group, key: config.key) else { return .broken }
            try handle.write(contentsOf: plain); hasher.update(data: plain); written += plain.count
            await progress((index + 1) * 100 / video.parts)
        }
        try handle.synchronize()
        let digest = hasher.finalize().map { String(format: "%02x", $0) }.joined()
        return written == video.size && digest == video.sha256 ? .saved : .broken
    }
}

@MainActor final class SyncClient: ObservableObject {
    @Published private(set) var state: StoreState
    @Published private(set) var identity: Identity?
    @Published private(set) var peers: [Peer] = []
    @Published private(set) var status = "Join your clipboard"
    @Published private(set) var connected = false
    @Published private(set) var needsPairing = false
    @Published var notice: String?
    @Published private(set) var clipboardNote: String?
    @Published private(set) var joining = false
    private let reader: Bool
    private let store: DiskStore, vault: IdentityVault, clipboard: ClipboardPort
    private let session: URLSession
    private let process = newID()
    private var observed: Int, localAt = 0.0, sessionStart = 0.0, serverAnchor: Int64 = 0
    private var generation = 0, failures = 0, suspended = false
    private var socket: URLSessionWebSocketTask?
    private var receiveTask: Task<Void, Never>?, reconnectTask: Task<Void, Never>?, flushTask: Task<Void, Never>?, pingTask: Task<Void, Never>?
    private var imageTasks: [String: Task<Void, Never>] = [:]
    private let imageDownloader = ImageDownloader()
    private var imageRetryTask: Task<Void, Never>?
    private var videoTasks: [String: Task<Void, Never>] = [:]
    private var shareOrderTask: Task<Void, Never>?
    private let videoDownloader = VideoDownloader()
    private let videoSession: URLSession
    var configured: Bool { identity != nil && identity?.pending == false }
    var name: String { identity?.name ?? (deviceWord == "Mac" ? "MacBook" : deviceWord) }
    var deviceSummary: String { peers.map(\.name).joined(separator: " · ") }

    /// `protocolClasses` lets checks stub relay HTTP responses; the app passes none.
    /// `reader` only reads: it fetches text clips and pins into its own store and never sends or confirms anything
    /// (the iPhone keyboard, which shares the app's pairing but not its saved state).
    init(store: DiskStore, vault: IdentityVault, clipboard: ClipboardPort, reader: Bool = false, protocolClasses: [AnyClass] = []) throws {
        self.reader = reader
        self.store = store; self.vault = vault; self.clipboard = clipboard
        state = store.state; identity = try vault.load(); observed = clipboard.version
        clipboardNote = clipboard.accessNote
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 30; config.timeoutIntervalForResource = 45
        config.httpShouldSetCookies = false; config.urlCache = nil
        if !protocolClasses.isEmpty { config.protocolClasses = protocolClasses }
        session = URLSession(configuration: config, delegate: RedirectGuard(), delegateQueue: nil)
        let long = URLSessionConfiguration.ephemeral
        long.timeoutIntervalForRequest = 60; long.timeoutIntervalForResource = 300
        long.httpShouldSetCookies = false; long.urlCache = nil
        if !protocolClasses.isEmpty { long.protocolClasses = protocolClasses }
        videoSession = URLSession(configuration: long, delegate: RedirectGuard(), delegateQueue: nil)
        try store.pruneImages()
        expireHistory()
    }
    private func commit(_ change: (inout StoreState) throws -> Void) throws { try store.update(change); state = store.state }
    private func describe(_ error: Error) -> String { (error as? ClipboardError)?.errorDescription ?? "Couldn't complete this step. Saved clips are safe; try again." }
    private func changedConnection() { connected = false; serverAnchor = 0 }
    private func request(_ path: String, config: Identity, body: [String: Any]? = nil, authorization: String? = nil) async throws -> Reply {
        guard let url = URL(string: config.url + path) else { throw ClipboardError.invalidInvitation }
        var request = URLRequest(url: url); request.httpMethod = body == nil ? "GET" : "POST"
        request.setValue(authorization ?? "Bearer " + config.token, forHTTPHeaderField: "Authorization")
        request.setValue(config.id, forHTTPHeaderField: "X-Device"); request.setValue(config.group, forHTTPHeaderField: "X-Group")
        if let body { request.httpBody = try JSONSerialization.data(withJSONObject: body, options: [.sortedKeys]); request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        let (data, response) = try await session.data(for: request)
        guard data.count <= 500_000, let http = response as? HTTPURLResponse else { throw ClipboardError.invalidEnvelope }
        guard (200..<300).contains(http.statusCode) else {
            let reason = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String ?? "unavailable"
            throw ClipboardError.relay(http.statusCode, reason)
        }
        return try JSONDecoder().decode(Reply.self, from: data)
    }
    private func object<T: Encodable>(_ value: T) throws -> [String: Any] { try JSONSerialization.jsonObject(with: JSONEncoder().encode(value)) as! [String: Any] }

    func join(code: String, name: String, allowLocal: Bool = false) async {
        guard !joining, !configured else { return }
        joining = true; defer { joining = false }
        do {
            let invite = try Invitation.parse(code, allowLocal: allowLocal)
            let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !name.isEmpty, name.utf16.count <= 60 else { notice = "Use a device name between 1 and 60 characters."; return }
            var config = identity?.pending == true && identity?.group == invite.group ? identity! : Identity(url: invite.url.trimmingCharacters(in: CharacterSet(charactersIn: "/")), group: invite.group, key: invite.key, id: newID(), token: SyncCrypto.token(), name: name)
            config.name = name; config.key = invite.key
            try vault.save(config); identity = config
            let reply = try await request("/v1/join", config: config, body: ["id": config.id, "token": config.token, "name": name, "group": config.group, "invite": invite.invite], authorization: "Invite " + invite.secret)
            try finishPair(config, reply: reply)
            connect()
        } catch { status = "Pairing needs attention"; notice = describe(error) }
    }
    private func finishPair(_ config: Identity, reply: Reply) throws {
        guard reply.group == config.group else { throw ClipboardError.invalidEnvelope }
        // Persist the reset before promoting pending credentials, so a crash can safely retry.
        try commit { $0.outbox = []; $0.pins = [:]; $0.order = nil; $0.cursor = 0; $0.clock = 0; $0.clipboardClock = 0; $0.clipboardOrigin = ""; $0.enabled = true; $0.pinsOnly = false }
        var paired = config; paired.pending = false; try vault.save(paired); identity = paired
        peers = reply.devices ?? []; needsPairing = false; observed = clipboard.version; localAt = monotonicMS()
    }
    func invite() async -> String? {
        guard let config = identity, configured else { return nil }
        do {
            let id = newID(), secret = SyncCrypto.token()
            let reply = try await request("/v1/invite", config: config, body: ["id": id, "token": secret])
            guard let expires = reply.expires else { throw ClipboardError.invalidEnvelope }
            let invite = Invitation(v: 1, url: config.url, group: config.group, key: config.key, invite: id, secret: secret, expires: expires)
            return "clipboard://pair#" + SyncCrypto.encode(try JSONEncoder().encode(invite))
        } catch { notice = describe(error); return nil }
    }
    func copyInvitation(_ code: String) { if clipboard.write(code, sensitive: true) { observed = clipboard.version; localAt = monotonicMS() } }
    func pairAgain() {
        guard needsPairing else { return }
        disconnect()
        do { try commit { $0.detach() }; try vault.clear(); identity = nil; peers = []; needsPairing = false; status = "Join your clipboard" }
        catch { notice = describe(error) }
    }
    func options(enabled: Bool? = nil, pinsOnly: Bool? = nil) {
        do { try commit { if let enabled { $0.enabled = enabled }; if let pinsOnly { $0.pinsOnly = pinsOnly } }; disconnect(); connect() }
        catch { notice = "Couldn't save the sync preference." }
    }
    func history(keepDays: Int? = nil, imageMB: Int? = nil) {
        do { try commit { if let keepDays { $0.keepDays = keepDays }; if let imageMB { $0.imageMB = imageMB }; $0.trim() }; try store.pruneImages() }
        catch { notice = "Couldn't save the history setting." }
    }
    /// Lets clips that outlived the chosen period leave; saves only when something left.
    func expireHistory() {
        var next = state; next.trim()
        guard next.clips != state.clips else { return }
        do { try commit { $0.trim() }; try store.pruneImages() } catch { notice = "Couldn't save that change." }
    }
    func requestClipboardAccess() { _ = clipboard.readText(requestAccess: true); observed = clipboard.version; clipboardNote = clipboard.accessNote }
    func pollClipboard() {
        let note = clipboard.accessNote
        if clipboardNote != note { clipboardNote = note }
        guard configured, clipboard.available, clipboard.version != observed else { return }
        // Count is captured before reading; a concurrent copy is picked up by the next tick.
        let count = clipboard.version; localAt = monotonicMS()
        if let raw = clipboard.readImage() {
            observed = count
            captureImage(raw, created: localAt)
            return
        }
        let text = clipboard.readText(requestAccess: false); observed = count
        do {
            if let text, !text.isEmpty { try localCopy(text) }
            else if let config = identity, state.enabled { try commit { $0.clock += 1; $0.clipboardClock = $0.clock; $0.clipboardOrigin = config.id } }
        } catch { notice = describe(error) }
    }
    func copy(_ clip: Clip) -> Bool {
        if clip.video != nil {
            guard clip.videoReady, let name = clip.videoFile else { notice = videoNote(clip); return false }
            let url = store.movieURL(name)
            guard FileManager.default.fileExists(atPath: url.path), clipboard.writeFile(url) else { notice = "This recording is no longer saved here."; return false }
            // A file on the clipboard is never captured or sent back out; the phones have this one already.
            observed = clipboard.version; localAt = monotonicMS()
            return true
        }
        if let image = clip.image {
            do {
                let bytes = try store.imageData(image)
                guard clipboard.writeImage(bytes, mime: image.mime) else { throw ClipboardError.missingImage }
                observed = clipboard.version; localAt = monotonicMS()
                let clock = try localImageClock()
                try saveImage(CapturedImage(bytes: bytes, info: image), config: identity, created: localAt, copiedAt: wallMS(), clock: clock, share: state.enabled && !state.pinsOnly)
                return true
            } catch { notice = describe(error); return false }
        }
        return copyText(clip.text)
    }
    /// Copies text, such as an edited or selected part of a clip; a changed text becomes its own new clip.
    func copyText(_ text: String) -> Bool {
        guard !text.isEmpty, clipboard.write(text, sensitive: false) else { notice = "Couldn't place this item on the \(deviceWord) clipboard."; return false }
        observed = clipboard.version; localAt = monotonicMS()
        do { try localCopy(text) } catch { notice = describe(error) }
        return true
    }
    /// Saves text as a new copy without touching the system clipboard (pasted or shared into the iPhone app).
    func add(text: String) -> Bool {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { notice = "There's no text to save."; return false }
        localAt = monotonicMS()
        do { try localCopy(text); return true } catch { notice = describe(error); return false }
    }
    /// Saves a picture as a new copy without touching the system clipboard.
    func add(image raw: Data) async -> Bool {
        localAt = monotonicMS()
        let created = localAt, config = identity, copiedAt = wallMS(), share = state.enabled && !state.pinsOnly
        let taskID = newID()
        do {
            let clock = try localImageClock()
            let work = Task.detached(priority: .userInitiated) { try ImageCodec.capture(raw) }
            imageTasks[taskID] = Task { _ = try? await work.value }
            defer { imageTasks[taskID] = nil }
            try saveImage(try await work.value, config: config, created: created, copiedAt: copiedAt, clock: clock, share: share)
            return true
        } catch { notice = describe(error); return false }
    }
    /// Takes in something an extension saved while the app was closed. `envelope` is what it sealed (nil when this
    /// device isn't paired or isn't sharing); unless it already went, it goes out with the rest of the queue.
    func adopt(clip id: String, text: String, image: CapturedImage?, time: Int64, envelope: Envelope?, sent: Bool) throws {
        guard !Invitation.isCode(text) else { return }
        if let image { try store.saveImage(image.bytes, info: image.info) }
        let mine = envelope.flatMap { $0.group == identity?.group ? $0 : nil }
        if let image, mine != nil, !sent, let config = identity { try store.queueImage(image.info, config: config) }
        try commit { s in
            if s.clips.contains(where: { $0.id == id }) == false || s.clips.first(where: { $0.id == id })?.text == text {
                try s.insert(id: id, text: text, source: name, image: image?.info)
                if let i = s.clips.firstIndex(where: { $0.id == id }) { s.clips[i].time = time }
            }
            if let mine {
                s.clock = max(s.clock, mine.clock)
                if mine.clock > s.clipboardClock { s.clipboardClock = mine.clock; s.clipboardOrigin = mine.origin }
                if !sent, !s.outbox.contains(where: { $0.envelope.id == mine.id }) {
                    guard s.outbox.count < 500 else { throw ClipboardError.queueFull }
                    s.outbox.append(Queued(envelope: mine, created: 0, process: "extension"))
                }
            }
            s.trim()
        }
        try store.pruneImages(); flush()
    }
    var hasWork: Bool { !imageTasks.isEmpty || (configured && state.enabled && !state.outbox.isEmpty) }
    /// Waits until everything queued has gone, at most `seconds`. True when nothing is left to send.
    func settle(seconds: Double) async -> Bool {
        let end = monotonicMS() + seconds * 1000
        while monotonicMS() < end, !imageTasks.isEmpty || !state.outbox.isEmpty || (configured && state.enabled && !connected) {
            try? await Task.sleep(for: .milliseconds(100))
        }
        return imageTasks.isEmpty && state.outbox.isEmpty
    }
    /// Names a clip, or removes its name when empty. Naming an unpinned clip pins it, as on Android, and a
    /// shared pin's name (or its removal) goes to every device.
    func rename(_ clip: Clip, to typed: String) {
        let trimmed = StoreState.cleanLabel(typed)
        let label: String? = trimmed.isEmpty ? nil : trimmed
        guard let current = state.clips.first(where: { $0.id == clip.id }), current.label != label else { return }
        do { try commit { if let i = $0.clips.firstIndex(where: { $0.id == clip.id }) { $0.clips[i].label = label } } }
        catch { notice = "Couldn't save the name. Check free storage."; return }
        guard let named = state.clips.first(where: { $0.id == clip.id }) else { return }
        if label != nil, !named.pinned { pin(named) }
        else if named.sharedPinned, configured, named.text.utf8.count <= SyncCrypto.maxText {
            do { try publishPin(named, pinned: true, label: label ?? ""); flush() } catch { notice = describe(error) }
            try? store.pruneImages()
        }
    }
    /// Sends names given before names synced (or replaced by an older version's pin) once the group's pins
    /// have arrived. A pin whose latest version already carries a name is left alone.
    func shareMissingNames() {
        guard !reader, configured, state.enabled else { return }
        for clip in state.clips where clip.sharedPinned && clip.label != nil && clip.text.utf8.count <= SyncCrypto.maxText {
            guard let version = state.pins[clip.id], version.named != true else { continue }
            try? publishPin(clip, pinned: true, label: clip.label)
        }
    }
    private func localCopy(_ text: String) throws {
        // Every way a text becomes a clip here passes this point. A pairing code stays usable on the clipboard only.
        guard !Invitation.isCode(text) else { throw ClipboardError.pairingCode }
        let id = state.clips.first(where: { $0.image == nil && $0.text == text })?.id ?? newID()
        try commit { try $0.insert(id: id, text: text, source: name) }
        guard configured, state.enabled, let config = identity else { return }
        try commit { $0.clock += 1; $0.clipboardClock = $0.clock; $0.clipboardOrigin = config.id }
        guard !state.pinsOnly else { return }
        let envelope = try SyncCrypto.seal(Payload(text: text, name: config.name), header: Envelope(group: config.group, id: newID(), origin: config.id, clip: id, kind: "copy", clock: state.clock), key: config.key)
        try enqueue(envelope, created: localAt); flush()
    }
    func imageURL(_ image: ImageInfo) -> URL { store.imageURL(image) }
    func stillURL(_ clip: Clip) -> URL? { clip.videoStill.map { store.stillURL($0) } }
    func movieURL(_ clip: Clip) -> URL? { clip.videoFile.map { store.movieURL($0) } }
    /// "0:17 · 41 MB", or how far it got.
    func videoLine(_ clip: Clip) -> String {
        guard let video = clip.video else { return "" }
        let seconds = (video.duration + 500) / 1000
        let length = seconds >= 3600 ? String(format: "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60) : String(format: "%d:%02d", seconds / 60, seconds % 60)
        let basics = "Screen recording  ·  \(length)  ·  " + ByteCountFormatter.string(fromByteCount: Int64(video.size), countStyle: .file)
        switch clip.videoState {
        case "receiving": return "Receiving · \(clip.videoProgress ?? 0)%  ·  " + ByteCountFormatter.string(fromByteCount: Int64(video.size), countStyle: .file)
        case "expired": return "Expired before it reached this \(deviceWord)"
        case "failed": return "Didn't arrive whole"
        default: return basics
        }
    }
    func videoNote(_ clip: Clip) -> String {
        switch clip.videoState {
        case "expired": return "This recording expired before it reached this \(deviceWord)."
        case "failed": return "This recording didn't arrive whole. Record it again, or share it from the phone."
        default: return "Still arriving · \(clip.videoProgress ?? 0)%"
        }
    }
    private func localImageClock() throws -> Int64 {
        guard configured, state.enabled, let config = identity else { return state.clock }
        try commit { $0.clock += 1; $0.clipboardClock = $0.clock; $0.clipboardOrigin = config.id }
        return state.clock
    }
    private func captureImage(_ raw: Data, created: Double) {
        let taskID = newID(), config = identity, copiedAt = wallMS(), share = state.enabled && !state.pinsOnly
        do {
            let clock = try localImageClock()
            imageTasks[taskID] = Task { [weak self] in
                guard let self else { return }; defer { imageTasks[taskID] = nil }
                do {
                    let prepared = try await Task.detached(priority: .userInitiated) { try ImageCodec.capture(raw) }.value
                    try Task.checkCancellation()
                    try saveImage(prepared, config: config, created: created, copiedAt: copiedAt, clock: clock, share: share)
                } catch { if !Task.isCancelled { notice = describe(error) } }
            }
        } catch { notice = describe(error) }
    }
    private func saveImage(_ capture: CapturedImage, config: Identity?, created: Double, copiedAt: Int64, clock: Int64, share: Bool) throws {
        defer { try? store.pruneImages() }
        let existing = state.clips.first { $0.image?.sha256 == capture.info.sha256 }
        let info = existing?.image ?? capture.info, id = existing?.id ?? newID()
        try store.saveImage(capture.bytes, info: info)
        try commit { s in
            try s.insert(id: id, text: "", source: name, image: info)
            if let i = s.clips.firstIndex(where: { $0.id == id }) { s.clips[i].time = copiedAt }; s.trim()
        }
        guard share, configured, state.enabled, !state.pinsOnly, let config, config.group == identity?.group else { try store.pruneImages(); return }
        try store.queueImage(info, config: config)
        let payload = Payload(text: "", name: config.name, image: info)
        let envelope = try SyncCrypto.seal(payload, header: Envelope(v: 2, group: config.group, id: newID(), origin: config.id, clip: id, kind: "copy", clock: clock, blob: info.blob), key: config.key)
        try enqueue(envelope, created: created); try store.pruneImages(); flush()
    }
    private func enqueue(_ envelope: Envelope, created: Double) throws {
        try commit { state in
            guard state.outbox.count < 500 else { throw ClipboardError.queueFull }
            state.outbox.append(Queued(envelope: envelope, created: created, process: process))
        }
    }
    func pin(_ clip: Clip) {
        defer { try? store.pruneImages() }
        do {
            let pinned = !clip.pinned
            // A recording's pin stays on this Mac: the phones keep their own copies.
            guard configured, clip.video == nil, clip.text.utf8.count <= SyncCrypto.maxText else {
                try commit { $0.setLocalPinned(clip.id, pinned) }; return
            }
            try publishPin(clip, pinned: pinned, label: state.clips.first(where: { $0.id == clip.id })?.label ?? clip.label)
            // A new pin sits at the top here; the group's order says so too, so a clip pinned again doesn't go back to
            // its old place on the other devices.
            if pinned { try commit { try recordOrder(&$0, moved: false) } }
            flush()
        } catch { notice = describe(error) }
    }
    /// Queues a pin or unpin. A non-nil `label` carries the clip's name ("" removes it on every device);
    /// nil leaves every device's name as it is, as older versions did.
    private func publishPin(_ clip: Clip, pinned: Bool, label: String?) throws {
        guard let config = identity else { return }
        let payload = Payload(text: clip.text, name: config.name, image: clip.image, label: label)
        if let image = clip.image, pinned { try store.queueImage(image, config: config) }
        let envelope = try SyncCrypto.seal(payload, header: Envelope(v: clip.image == nil ? 1 : 2, group: config.group, id: newID(), origin: config.id, clip: clip.id, kind: pinned ? "pin" : "unpin", clock: state.clock + 1, blob: clip.image?.blob), key: config.key)
        try commit { s in
            guard s.outbox.count < 500 else { throw ClipboardError.queueFull }
            s.clock += 1; s.outbox.append(Queued(envelope: envelope, created: monotonicMS(), process: process))
            try s.applyPin(envelope, payload: payload, local: true)
        }
    }
    /// Moves a pin to `index` among the pins (0 is the top), as a drag does while it moves. The new order is saved with
    /// the move, so nothing that arrives can undo it, and goes out shortly after the last move, or at once with `share`
    /// (a menu move; the drop calls `rearranged`). Sync being paused only delays the sending.
    func movePin(_ id: String, to index: Int, share: Bool = false) {
        do { try commit { s in s.movePin(id: id, to: index); try recordOrder(&s, moved: true) } }
        catch { notice = "Couldn't save the new order. Check free storage."; return }
        shareOrderTask?.cancel(); shareOrderTask = nil
        if share { liveMove = false; flush(); return }
        liveMove = true
        shareOrderTask = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(1200)) } catch { return }
            // Held still: what is there so far goes out, and the drag goes on until the button is up.
            self?.shareOrderTask = nil; self?.flush()
        }
    }
    /// The drag ended: sends the order now.
    func rearranged() { shareOrderTask?.cancel(); shareOrderTask = nil; liveMove = false; flush() }
    /// Puts this Mac's order of shared pins in the send queue when it differs from the group's, as part of the change
    /// `s` being saved. `moved`: rearranged here, so it goes even before the group has an order; a pin only refreshes an
    /// order the group already has. The Mac never starts the group's first order by itself: that is the creating phone's.
    /// A move of this Mac's own pins only sends nothing.
    private func recordOrder(_ s: inout StoreState, moved: Bool) throws {
        guard configured, let config = identity else { return }
        let mine = s.sharedOrder()
        if let group = s.order { if StoreState.sameOrder(mine, group.list) { return } }
        else if !moved || mine.count < 2 { return }
        let list = Array(mine.prefix(SyncCrypto.maxOrder)), clock = s.clock + 1
        let envelope = try SyncCrypto.seal(Payload(text: "", name: config.name, order: list), header: Envelope(v: 4, group: config.group, id: newID(), origin: config.id, clip: config.group, kind: "order", clock: clock), key: config.key)
        // Only the newest order matters: one still waiting to go is replaced, so a full queue never refuses it.
        s.outbox.removeAll { $0.envelope.v == 4 }
        s.outbox.append(Queued(envelope: envelope, created: monotonicMS(), process: process))
        s.clock = clock; s.order = PinOrder(clock: clock, origin: config.id, list: list)
    }
    /// Whether recordings may download now; the iPhone says no on mobile data.
    var videosAllowed: () -> Bool = { true }
    /// Whether a recording's parts may use mobile data; enforced on each request, so a switch mid-part stops it too.
    var videosOnMobileData: () -> Bool = { true }
    /// Whether the mouse button is down; the panel says (this class knows no AppKit).
    var mouseHeld: () -> Bool = { false }
    /// A pin was moved by a drag that hasn't been dropped yet. A drag that ended elsewhere shows as the button being up.
    private var liveMove = false
    private var dragging: Bool { if shareOrderTask != nil { return true }; if liveMove && !mouseHeld() { liveMove = false }; return liveMove }
    /// Removes these clips in one save, each only as it was when chosen (`chosen`: id → time). One pinned since, or
    /// copied again since (the same clip, fresher), stays. Only this device's history changes.
    func removeUnpinned(_ chosen: [String: Int64]) {
        func goes(_ clip: Clip) -> Bool { !clip.pinned && chosen[clip.id] == clip.time }
        guard state.clips.contains(where: goes) else { return }
        do { try commit { $0.clips.removeAll(where: goes) }; try store.pruneImages() } catch { notice = "Couldn't save that change." }
    }
    func remove(_ clip: Clip) {
        guard !clip.pinned else { notice = "Unpin this item before removing it from \(deviceWord) history."; return }
        do { try commit { $0.clips.removeAll { $0.id == clip.id } }; try store.pruneImages() } catch { notice = "Couldn't save that change." }
    }

    func disconnect() {
        generation += 1; changedConnection()
        receiveTask?.cancel(); receiveTask = nil; reconnectTask?.cancel(); reconnectTask = nil
        flushTask?.cancel(); flushTask = nil; pingTask?.cancel(); pingTask = nil
        imageRetryTask?.cancel(); imageRetryTask = nil
        pictureTask?.cancel(); pictureTask = nil; pictureRun += 1; pictureAgain = []
        socket?.cancel(with: .goingAway, reason: nil); socket = nil
    }
    func stop() {
        suspended = true; for task in imageTasks.values { task.cancel() }; imageTasks = [:]
        for task in videoTasks.values { task.cancel() }; videoTasks = [:]
        disconnect(); session.invalidateAndCancel(); videoSession.invalidateAndCancel()
    }
    func suspend(_ value: Bool) {
        suspended = value; disconnect()
        if value { status = deviceWord == "Mac" ? "Mac is resting · copies stay in history" : "Not connected" }
        else { localAt = monotonicMS(); connect() }
    }
    func networkChanged() { if configured && !suspended { disconnect(); connect() } }
    func connect() {
        guard !suspended, socket == nil, receiveTask == nil, !needsPairing else { return }
        guard let config = identity else { status = "Join your clipboard"; return }
        guard config.pending || state.enabled else { status = "Sync paused"; return }
        generation += 1; let attempt = generation; status = "Connecting…"
        receiveTask = Task { [weak self] in
            guard let self else { return }
            do {
                let reply = try await request("/v1/devices", config: config)
                guard attempt == generation else { return }
                if config.pending { try finishPair(config, reply: reply) }
                peers = reply.devices ?? []
                var url = URLComponents(string: config.url + "/v1/socket")!
                url.scheme = url.scheme == "https" ? "wss" : "ws"; url.queryItems = [URLQueryItem(name: "after", value: String(state.namesResynced == true ? state.cursor : 0)), URLQueryItem(name: "images", value: reader ? "0" : "1"), URLQueryItem(name: "videos", value: reader ? "0" : "1"), URLQueryItem(name: "order", value: "1"), URLQueryItem(name: "deletes", value: "1")]
                var request = URLRequest(url: url.url!); request.setValue("Bearer " + config.token, forHTTPHeaderField: "Authorization")
                request.setValue(config.id, forHTTPHeaderField: "X-Device"); request.setValue(config.group, forHTTPHeaderField: "X-Group")
                let socket = session.webSocketTask(with: request); socket.maximumMessageSize = 3_000_000
                self.socket = socket; sessionStart = monotonicMS(); socket.resume()
                pingTask = Task { [weak self] in
                    while !Task.isCancelled {
                        do { try await Task.sleep(for: .seconds(45)); try Task.checkCancellation(); try await socket.send(.string("ping")) }
                        catch { if !Task.isCancelled { self?.failed(error, attempt: attempt) }; return }
                    }
                }
                while !Task.isCancelled {
                    let message = try await socket.receive(); guard attempt == generation else { return }
                    let data: Data
                    switch message { case .string(let text): if text == "pong" { continue }; data = Data(text.utf8)
                    case .data(let bytes): data = bytes
                    @unknown default: throw ClipboardError.invalidEnvelope }
                    let received = monotonicMS()
                    try await handle(JSONDecoder().decode(RelayMessage.self, from: data), received: received)
                }
            } catch { if !Task.isCancelled { failed(error, attempt: attempt) } }
        }
    }
    private func failed(_ error: Error, attempt: Int) {
        guard attempt == generation else { return }
        disconnect()
        if case ClipboardError.relay(let code, _) = error, code == 401 || code == 403 {
            if identity?.pending == true { status = "Finish pairing with a fresh code"; return }
            needsPairing = true; status = "Pair this \(deviceWord) again"; return
        }
        status = state.outbox.isEmpty ? "Waiting for connection" : "Waiting for connection · \(state.outbox.count) queued"
        let delay = min(60, 1 << min(failures, 6)); failures += 1
        reconnectTask = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(delay)); try Task.checkCancellation(); self?.reconnectTask = nil; self?.connect() } catch {}
        }
    }
    private func handle(_ message: RelayMessage, received: Double) async throws {
        switch message.type {
        case "devices":
            peers = message.devices ?? []; if connected && status.hasPrefix("Connected") { status = "Connected · \(peers.count) devices" }
        case "ready":
            guard let head = message.head, let anchor = message.serverTime else { throw ClipboardError.invalidEnvelope }
            try commit { $0.cursor = max($0.cursor, head) }; serverAnchor = anchor; connected = true; failures = 0
            status = "Connected · \(peers.count) devices"
            // Names sent while this Mac ran an older version arrived in the snapshot above; share the rest.
            shareMissingNames(); if state.namesResynced != true { try commit { $0.namesResynced = true } }
            flush(); acknowledge(); resumeVideos()
            // Pictures a catch-up left for later, including ones an earlier opening didn't finish.
            pictureMisses = []; fetchPictures()
        case "batch", "snapshot":
            try await receiveBatch(message.events ?? [], snapshot: message.type == "snapshot")
        case "event":
            guard let seq = message.seq, let envelope = message.envelope else { throw ClipboardError.invalidEnvelope }
            let live = connected && message.live == true && monotonicMS() - received <= 10_000 && SyncPolicy.live(sentAt: message.sentAt ?? 0, anchor: serverAnchor, sessionStart: sessionStart, now: monotonicMS())
            let deadline = sessionStart + Double((message.sentAt ?? 0) - serverAnchor) + 10_000
            try await receive(EventRow(seq: seq, envelope: envelope, time: message.time), live: live, snapshot: false, deadline: deadline); acknowledge()
        default: throw ClipboardError.invalidEnvelope
        }
    }
    /// Catching up: what waited at the relay (50 at a time) is saved in one go, oldest first as one by one did, so the
    /// newest copy is there as soon as its batch is read, with one write and one redraw instead of one per copy. With
    /// `picturesLater` (the iPhone) pictures follow on their own, newest first (`fetchPictures`); otherwise a batch
    /// with pictures goes one by one, as before. Nothing that catches up is put on the clipboard. Anything unexpected goes back to one
    /// by one, which behaves exactly as before.
    func receiveBatch(_ rows: [EventRow], snapshot: Bool) async throws {
        guard let config = identity else { return }
        // As one by one: only rows past the cursor, each past the one before.
        var last = state.cursor
        let rows = rows.filter { row in
            guard !snapshot else { return true }
            guard row.seq > last else { return false }
            last = row.seq; return true
        }
        guard !rows.isEmpty else { return }
        do { try await applyBatch(rows, snapshot: snapshot, config: config) }
        catch {
            if Task.isCancelled { throw error }
            // Something unreadable, a clip that changed, or pictures to fetch first: one by one, exactly as before. It
            // saves what came before a problem and stops there.
            for row in rows { try await receive(row, live: false, snapshot: snapshot) }
        }
    }
    private func applyBatch(_ rows: [EventRow], snapshot: Bool, config: Identity) async throws {
        var opened: [(row: EventRow, payload: Payload)] = []
        for row in rows {
            guard row.envelope.group == config.group else { throw ClipboardError.invalidEnvelope }
            opened.append((row, try SyncCrypto.open(row.envelope, key: config.key)))
        }
        guard state.enabled else { return }
        if !picturesLater {
            let wanted = opened.filter { item in
                let e = item.row.envelope
                guard item.payload.image != nil, item.payload.video == nil else { return false }
                return e.kind == "copy" && e.origin != config.id && !state.pinsOnly
                    || e.kind == "pin" && (state.pins[e.clip].map { PinVersion(clock: e.clock, pinned: true, origin: e.origin).isNewer(than: $0) } ?? true)
            }
            // Pictures that must be fetched before their clips (the Mac): one by one, exactly as before, so a failed
            // download leaves the clock, cursor and history where it always did. The Mac is rarely behind.
            if !wanted.isEmpty { throw PicturesFirst() }
        }
        var videos = false, orders = false, copies = false
        // Each caught-up clip gets its own moment, in the order it was made and after the batch before, so the newest is on top.
        let first = max(wallMS() - Int64(opened.count), (state.clips.map(\.time).max() ?? 0) + 1)
        try commit { s in
            for (n, item) in opened.enumerated() {
                let e = item.row.envelope, payload = item.payload
                s.clock = max(s.clock, e.clock)
                if let video = payload.video {
                    if e.kind == "copy" && e.origin != config.id && !s.pinsOnly {
                        s.insertVideo(id: e.clip, video: video, source: payload.name, time: first + Int64(n)); videos = true
                    }
                } else if e.kind == "order" {
                    guard let list = payload.order else { throw ClipboardError.invalidEnvelope }
                    let incoming = PinOrder(clock: e.clock, origin: e.origin, list: list)
                    if s.order.map({ incoming.isNewer(than: $0) }) ?? true {
                        s.order = incoming
                        if dragging { try recordOrder(&s, moved: true) } else { s.applyGroupOrder(list) }
                    }
                    orders = true
                } else if e.kind == "delete" {
                    s.deleteEverywhere(clip: e.clip, text: payload.text, sha256: payload.sha256, madeAt: item.row.time)
                } else if e.kind != "copy" {
                    try s.applyPin(e, payload: payload, local: e.origin == config.id, arrange: true, time: first + Int64(n), copiedAt: item.row.time ?? 0)
                } else if e.origin != config.id && !s.pinsOnly {
                    try s.insert(id: e.clip, text: payload.text, source: payload.name, image: payload.image, time: first + Int64(n), copiedAt: item.row.time ?? 0)
                    copies = true
                }
                if !snapshot { s.cursor = max(s.cursor, item.row.seq) }
            }
            s.trim()
        }
        if copies { status = "History caught up · current clipboard kept" }
        try? store.pruneImages()
        if videos { resumeVideos() }
        if orders { flush() } // A drag put above an order still has to go, even if it ends without a drop.
        if picturesLater { fetchPictures() }
    }
    private struct PicturesFirst: Error {}
    /// The iPhone shows caught-up clips before their pictures arrive.
    var picturesLater = false
    /// Counts pictures saved by `fetchPictures`, so a card waiting for one looks again.
    @Published private(set) var picturesArrived = 0
    private var pictureTask: Task<Void, Never>?, pictureRun = 0
    /// Pictures this connection already failed to fetch (network trouble): tried again on the next connection.
    private var pictureMisses = Set<String>()
    /// Tapped after their tries ran out: one more go, even in a run that already tried them.
    private var pictureAgain = Set<String>()
    /// A picture history names that isn't saved here yet and can still come.
    func pictureWaiting(_ clip: Clip) -> Bool {
        guard let image = clip.image, clip.imageGone != true else { return false }
        return !FileManager.default.fileExists(atPath: store.imageURL(image).path)
    }
    /// Fetches the pictures history names but this device hasn't saved, newest first, three at a time.
    func fetchPictures() {
        guard picturesLater, !reader, pictureTask == nil, configured, state.enabled, !suspended, let config = identity else { return }
        pictureRun += 1; let run = pictureRun
        pictureTask = Task { [weak self] in
            guard let self else { return }
            defer {
                if pictureRun == run {
                    pictureTask = nil; if status == "Receiving image…" { status = "Connected · \(peers.count) devices" }
                    // A tap that came as this run was ending still gets its go.
                    pictureAgain = pictureAgain.filter { blob in self.state.clips.contains { $0.image?.blob == blob && self.pictureWaiting($0) } }
                    if !pictureAgain.isEmpty { fetchPictures() }
                }
            }
            var started = Set<String>()
            await withTaskGroup(of: Void.self) { group in
                var running = 0
                while !Task.isCancelled {
                    // Looked up afresh each time: a clip may have left, been cleared or arrived meanwhile.
                    let next = self.state.clips.first { clip in
                        guard let image = clip.image, !started.contains(image.blob) || self.pictureAgain.contains(image.blob), !self.pictureMisses.contains(image.blob) else { return false }
                        return self.pictureWaiting(clip)
                    }?.image
                    if let next, running < 3 {
                        started.insert(next.blob); self.pictureAgain.remove(next.blob); running += 1
                        group.addTask { @MainActor [weak self] in await self?.fetchPicture(next, config: config, run: run) }
                        continue
                    }
                    if running == 0 { break }
                    await group.next(); running -= 1
                }
            }
        }
    }
    /// Tapped while its picture is on the way: asks again now, even if this connection already failed to get it.
    func retryPicture(_ clip: Clip) {
        if let blob = clip.image?.blob, pictureMisses.remove(blob) != nil { pictureAgain.insert(blob) }
        fetchPictures()
    }
    private func fetchPicture(_ image: ImageInfo, config: Identity, run: Int) async {
        do {
            // A dropped connection is common on a phone: two more tries, a moment apart, before waiting for the next connection.
            var tries = 0, got: Data??
            while got == nil {
                do { got = .some(try await downloadImage(image, config: config)) }
                catch {
                    tries += 1
                    if Task.isCancelled || run != pictureRun || tries >= 3 { throw error }
                    pictureLog.notice("picture \(image.blob.prefix(8), privacy: .public) try \(tries) failed: \(String(describing: error), privacy: .public)")
                    try await Task.sleep(for: .seconds(tries == 1 ? 1 : 3))
                }
            }
            let bytes = got!
            // Cleared, disconnected or paired again meanwhile: nothing is marked, and a file no clip names goes.
            guard run == pictureRun, !Task.isCancelled, identity?.group == config.group, state.clips.contains(where: { $0.image?.blob == image.blob }) else { try? store.pruneImages(); return }
            if bytes != nil { picturesArrived += 1; return }
            // Expired at the relay, or broken: it never will come.
            try? commit { s in for i in s.clips.indices where s.clips[i].image?.blob == image.blob { s.clips[i].imageGone = true } }
        } catch {
            if !Task.isCancelled && run == pictureRun { pictureMisses.insert(image.blob) }
            pictureLog.notice("picture \(image.blob.prefix(8), privacy: .public) not fetched: \(String(describing: error), privacy: .public)")
        }
    }
    func receive(_ row: EventRow, live: Bool, snapshot: Bool, deadline: Double = 0) async throws {
        guard snapshot || row.seq > state.cursor, let config = identity else { return }
        let e = row.envelope
        guard e.group == config.group else { throw ClipboardError.invalidEnvelope }
        let payload = try SyncCrypto.open(e, key: config.key)
        if let video = payload.video {
            // A recording downloads on its own; the Mac clipboard is left as it is.
            let wanted = e.kind == "copy" && e.origin != config.id && !state.pinsOnly && state.enabled
            try commit { s in
                s.clock = max(s.clock, e.clock)
                if wanted { s.insertVideo(id: e.clip, video: video, source: payload.name) }
                if !snapshot { s.cursor = max(s.cursor, row.seq) }
            }
            if wanted { resumeVideos() }
            return
        }
        if e.kind == "order" {
            // The group's pin order: kept and applied when newer than the one this Mac knows.
            guard let list = payload.order else { throw ClipboardError.invalidEnvelope }
            let incoming = PinOrder(clock: e.clock, origin: e.origin, list: list)
            try commit { s in
                s.clock = max(s.clock, e.clock)
                if s.enabled, s.order.map({ incoming.isNewer(than: $0) }) ?? true {
                    s.order = incoming
                    // A pin is being dragged here: its drop will be the later rearrangement, so it is put above this order
                    // instead of being pulled away. One that arrives after the drop goes by the group's clock.
                    if dragging { try recordOrder(&s, moved: true) } else { s.applyGroupOrder(list) }
                }
                if !snapshot { s.cursor = max(s.cursor, row.seq) }
            }
            flush() // A drag put above this order still has to go, even if it ends without a drop.
            return
        }
        if e.kind == "delete" {
            // Deleted on every device (from the website). Pins stay, and so does what is on the clipboard now.
            try commit { s in
                s.clock = max(s.clock, e.clock)
                if s.enabled { s.deleteEverywhere(clip: e.clip, text: payload.text, sha256: payload.sha256, madeAt: row.time) }
                if !snapshot { s.cursor = max(s.cursor, row.seq) }
            }
            try? store.pruneImages()
            return
        }
        let clipboardAtReceipt = clipboard.version
        // Observe the remote clock before awaiting bytes. Any local copy made during
        // that download must stay newer, even after the short local-copy guard expires.
        if payload.image != nil { try commit { $0.clock = max($0.clock, e.clock) } }
        let remoteCopy = e.kind == "copy" && e.origin != config.id && !state.pinsOnly
        var imageBytes: Data?
        let pin = PinVersion(clock: e.clock, pinned: e.kind == "pin", origin: e.origin)
        let needsPin = e.kind == "pin" && (state.pins[e.clip].map { pin.isNewer(than: $0) } ?? true)
        if let image = payload.image, remoteCopy || needsPin { imageBytes = try await downloadImage(image, config: config) }
        try Task.checkCancellation()
        guard identity?.group == config.group, state.enabled else { return }
        let fresh = live && (payload.image == nil || monotonicMS() <= deadline)
        let apply = remoteCopy && clipboard.version == clipboardAtReceipt && clipboard.version == observed && SyncPolicy.apply(live: fresh, available: clipboard.available, clock: e.clock, origin: e.origin, currentClock: state.clipboardClock, currentOrigin: state.clipboardOrigin, localAt: localAt, now: monotonicMS())
        try commit { s in
            s.clock = max(s.clock, e.clock)
            if e.kind != "copy" { try s.applyPin(e, payload: payload, local: e.origin == config.id, arrange: true, copiedAt: row.time ?? 0) }
            else if remoteCopy { try s.insert(id: e.clip, text: payload.text, source: payload.name, image: payload.image, copiedAt: row.time ?? 0) }
            if !snapshot { s.cursor = max(s.cursor, row.seq) }
        }
        let written = apply && (payload.image == nil ? clipboard.write(payload.text, sensitive: false) : imageBytes.map { clipboard.writeImage($0, mime: payload.image!.mime) } == true)
        if written {
            observed = clipboard.version
            try commit { $0.clipboardClock = e.clock; $0.clipboardOrigin = e.origin }
            status = "Ready to paste · from \(payload.name)"
        } else if remoteCopy { status = live ? "Received · saved to history" : "History caught up · current clipboard kept" }
        if payload.image != nil && (remoteCopy || needsPin) { try store.pruneImages() }
    }
    private func imageRequest(_ path: String, config: Identity, method: String) throws -> URLRequest {
        guard let url = URL(string: config.url + path) else { throw ClipboardError.invalidEnvelope }
        var request = URLRequest(url: url); request.httpMethod = method
        request.setValue("Bearer " + config.token, forHTTPHeaderField: "Authorization")
        request.setValue(config.id, forHTTPHeaderField: "X-Device"); request.setValue(config.group, forHTTPHeaderField: "X-Group")
        return request
    }
    private func downloadImage(_ image: ImageInfo, config: Identity) async throws -> Data? {
        if let local = try? store.imageData(image) { return local }
        status = "Receiving image…"
        let encrypted: Data?
        do { encrypted = try await imageDownloader.load(imageRequest("/v1/images/" + image.blob, config: config, method: "GET"), session: session, limit: image.size + 28) }
        catch ClipboardError.invalidEnvelope { return nil }
        guard let encrypted else { return nil }
        // Bytes that fail authentication or decoding never will. Treat them like an expired image so
        // the event still advances the cursor instead of replaying on every reconnect.
        let plain: Data
        do { plain = try SyncCrypto.openImage(encrypted, image: image, group: config.group, key: config.key); try ImageCodec.validate(plain, info: image) }
        catch { return nil }
        try store.saveImage(plain, info: image); return plain
    }
    private func uploadImage(_ envelope: Envelope, config: Identity) async throws {
        guard let blob = envelope.blob, envelope.kind != "unpin" else { return }
        let path = "/v1/images/" + blob
        let (_, head) = try await session.data(for: imageRequest(path, config: config, method: "HEAD"))
        guard let response = head as? HTTPURLResponse else { throw ClipboardError.invalidEnvelope }
        if response.statusCode == 200 { return }
        guard response.statusCode == 404 else { throw ClipboardError.relay(response.statusCode, "image_upload") }
        let file = try store.outgoingURL(group: config.group, blob: blob)
        if !FileManager.default.fileExists(atPath: file.path) {
            guard let image = try SyncCrypto.open(envelope, key: config.key).image else { throw ClipboardError.missingImage }
            try store.queueImage(image, config: config)
        }
        var request = try imageRequest(path, config: config, method: "PUT"); request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        status = "Sending image…"
        let (data, result) = try await session.upload(for: request, fromFile: file)
        if (result as? HTTPURLResponse)?.statusCode == 409 {
            // Another paired device may have uploaded the same original bytes with a new nonce.
            let (_, retry) = try await session.data(for: imageRequest(path, config: config, method: "HEAD"))
            if (retry as? HTTPURLResponse)?.statusCode == 200 { return }
        }
        guard let result = result as? HTTPURLResponse, (200..<300).contains(result.statusCode) else {
            let reason = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String ?? "image_upload"
            throw ClipboardError.relay((result as? HTTPURLResponse)?.statusCode ?? 500, reason)
        }
    }
    /// Starts a download for every recording still arriving; one at a time is enough.
    func resumeVideos() {
        guard !reader, videosAllowed(), configured, state.enabled, !suspended, let config = identity else { return }
        for clip in state.clips where clip.videoState == "ready" && clip.videoConfirmed == false {
            guard let video = clip.video, videoTasks["confirm-" + video.blob] == nil else { continue }
            videoTasks["confirm-" + video.blob] = Task { [weak self] in
                guard let self else { return }
                defer { videoTasks["confirm-" + video.blob] = nil }
                if (try? await confirmVideo(video, config: config)) != nil { markConfirmed(video.blob) }
            }
        }
        for clip in state.clips where clip.videoState == "receiving" {
            guard let video = clip.video, videoTasks[video.blob] == nil else { continue }
            videoTasks[video.blob] = Task { [weak self] in
                guard let self else { return }
                defer { videoTasks[video.blob] = nil }
                await receiveVideo(video, config: config)
            }
            return
        }
    }
    private func receiveVideo(_ video: VideoInfo, config: Identity) async {
        let partial = store.partialURL(video.blob)
        do {
            let outcome = try await videoDownloader.fetch(video, config: config, session: videoSession, partial: partial,
                request: { [config, weak self] index in
                    guard let self else { throw CancellationError() }
                    return try await self.videoPartRequest(video, index, config: config)
                },
                progress: { [weak self] percent in await self?.videoProgress(video.blob, percent) })
            guard identity?.group == config.group else { return }
            switch outcome {
            case .expired, .broken:
                try? FileManager.default.removeItem(at: partial)
                try commit { s in if let i = s.clips.firstIndex(where: { $0.video?.blob == video.blob }) { s.clips[i].videoState = outcome == .expired ? "expired" : "failed" } }
            case .saved:
                guard state.clips.contains(where: { $0.video?.blob == video.blob }) else { try? FileManager.default.removeItem(at: partial); try await confirmVideo(video, config: config); break }
                let name = try store.freeMovieName(video.name)
                try FileManager.default.moveItem(at: partial, to: store.movieURL(name))
                let still = await Task.detached(priority: .utility) { [store] in VideoStill.make(from: store.movieURL(name), to: store.stillURL(video.blob + ".png")) }.value
                try commit { s in
                    if let i = s.clips.firstIndex(where: { $0.video?.blob == video.blob }) {
                        s.clips[i].videoState = "ready"; s.clips[i].videoProgress = 100; s.clips[i].videoFile = name; s.clips[i].videoConfirmed = false
                        s.clips[i].videoStill = still ? video.blob + ".png" : nil
                    }
                }
                status = "Recording received · click it to copy"
                try await confirmVideo(video, config: config); markConfirmed(video.blob)
            }
            try? store.pruneImages()
        } catch {
            if Task.isCancelled { return }
            // Network or relay trouble: try again shortly; the partial file starts over.
            Task { [weak self] in try? await Task.sleep(for: .seconds(30)); self?.resumeVideos() }
            return
        }
        resumeVideos()
    }
    /// Asked again before every part: Wi-Fi may have gone, or sync been paused, since the last one.
    private func videoPartRequest(_ video: VideoInfo, _ index: Int, config: Identity) throws -> URLRequest {
        guard videosAllowed(), state.enabled, !suspended else { throw URLError(.dataNotAllowed) }
        var request = try Self.videoRequest("/v1/videos/\(video.blob)/\(index)", config: config, method: "GET")
        request.allowsExpensiveNetworkAccess = videosOnMobileData(); request.allowsConstrainedNetworkAccess = videosOnMobileData()
        return request
    }
    private func markConfirmed(_ blob: String) {
        guard let i = state.clips.firstIndex(where: { $0.video?.blob == blob }) else { return }
        try? commit { $0.clips[i].videoConfirmed = true }
    }
    private func videoProgress(_ blob: String, _ percent: Int) {
        guard let i = state.clips.firstIndex(where: { $0.video?.blob == blob }), state.clips[i].videoProgress != percent else { return }
        try? commit { $0.clips[i].videoProgress = percent }
    }
    /// Tells the relay this Mac saved and checked the recording, so it can let go once every device has it.
    private func confirmVideo(_ video: VideoInfo, config: Identity) async throws {
        var request = try Self.videoRequest("/v1/videos/\(video.blob)/received", config: config, method: "POST")
        request.httpBody = Data("{}".utf8); request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let (_, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) || http.statusCode == 404 else { throw ClipboardError.relay((response as? HTTPURLResponse)?.statusCode ?? 0, "video_received") }
    }
    nonisolated private static func videoRequest(_ path: String, config: Identity, method: String) throws -> URLRequest {
        guard let url = URL(string: config.url + path) else { throw ClipboardError.invalidEnvelope }
        var request = URLRequest(url: url); request.httpMethod = method
        request.setValue("Bearer " + config.token, forHTTPHeaderField: "Authorization")
        request.setValue(config.id, forHTTPHeaderField: "X-Device"); request.setValue(config.group, forHTTPHeaderField: "X-Group")
        return request
    }
    private func acknowledge() {
        guard !reader, let config = identity else { return }; let cursor = state.cursor
        Task { _ = try? await request("/v1/ack", config: config, body: ["cursor": cursor]) }
    }
    private func flush() {
        guard !reader, connected, state.enabled, configured, flushTask == nil, let config = identity else { return }
        let attempt = generation
        flushTask = Task { [weak self] in
            guard let self else { return }
            defer { if attempt == generation { flushTask = nil } }
            do {
                var sent = false, blocked = Set<String>()
                while let item = state.outbox.first(where: { !blocked.contains($0.envelope.id) }), attempt == generation, state.enabled {
                    try Task.checkCancellation()
                    do {
                    try await uploadImage(item.envelope, config: config)
                    _ = try await request("/v1/events", config: config, body: ["envelope": try object(item.envelope), "live": item.isFresh(process: process, now: monotonicMS())])
                    guard attempt == generation else { return }
                    try commit { $0.outbox.removeAll { $0.envelope.id == item.envelope.id } }; try store.pruneImages(); sent = true
                    } catch {
                        try Task.checkCancellation()
                        if case ClipboardError.relay(let code, _) = error, code == 401 || code == 403 { throw error }
                        // An order the relay refuses will never go (a relay without orders): drop it, the copies behind it still go.
                        if item.envelope.v == 4, case ClipboardError.relay(400, _) = error {
                            try commit { $0.outbox.removeAll { $0.envelope.id == item.envelope.id } }; continue
                        }
                        guard item.envelope.v == 2 else { throw error }
                        blocked.insert(item.envelope.id)
                        notice = "An image is waiting to sync. " + describe(error)
                    }
                }
                if !blocked.isEmpty {
                    status = "Connected · \(blocked.count) image changes queued"
                    if imageRetryTask == nil {
                        imageRetryTask = Task { [weak self] in
                            do { try await Task.sleep(for: .seconds(60)); try Task.checkCancellation(); self?.imageRetryTask = nil; self?.flush() } catch {}
                        }
                    }
                } else if sent { status = "Sent to your devices" }
            } catch { if !Task.isCancelled { failed(error, attempt: attempt) } }
        }
    }
}

/// A still frame from a recording, for its card.
enum VideoStill {
    static func make(from movie: URL, to still: URL) -> Bool {
        let generator = AVAssetImageGenerator(asset: AVURLAsset(url: movie))
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 720, height: 720)
        let semaphore = DispatchSemaphore(value: 0); var frame: CGImage?
        generator.generateCGImageAsynchronously(for: CMTime(seconds: 1, preferredTimescale: 600)) { image, _, _ in frame = image; semaphore.signal() }
        semaphore.wait()
        guard let frame, let destination = CGImageDestinationCreateWithURL(still as CFURL, "public.png" as CFString, 1, nil) else { return false }
        CGImageDestinationAddImage(destination, frame, nil)
        return CGImageDestinationFinalize(destination)
    }
}
