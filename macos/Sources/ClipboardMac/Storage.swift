import Foundation

struct Clip: Codable, Identifiable, Equatable {
    var id: String; var text: String; var time: Int64; var source: String
    var localPinned = false; var sharedPinned = false
    var image: ImageInfo? = nil
    /// The clip's name, shown above its text. A shared pin's name follows it to every device, like Android's.
    var label: String? = nil
    /// A screen recording from a phone: how far it got ("receiving", "ready", "expired", "failed"), and once
    /// here, its file in ~/Movies/Clipboard and a still frame for the card.
    var video: VideoInfo? = nil
    var videoState: String? = nil
    var videoProgress: Int? = nil
    var videoFile: String? = nil
    var videoStill: String? = nil
    /// False while the relay hasn't heard that this Mac saved it; retried on every connection until it has.
    var videoConfirmed: Bool? = nil
    /// Place among the pins, lowest first; a new pin starts at the top. Unset (pins saved before ordering) counts as
    /// 0, so those keep their newest-first order. Shared pins follow the group's order; this Mac's own stay put.
    var pinRank: Int64? = nil
    /// The picture can't be had any more (expired at the relay, or it arrived broken): it isn't asked for again.
    var imageGone: Bool? = nil
    /// When it was last copied: the relay's time for a copy that came through it, this device's for its own. What a
    /// deletion is judged by (a copy made after it stays); never the order shown. Unset on clips saved before deletions.
    var copiedAt: Int64? = nil
    var pinned: Bool { localPinned || sharedPinned }
    var videoReady: Bool { video != nil && videoState == "ready" && videoFile != nil }
}
struct Queued: Codable {
    var envelope: Envelope; var created: Double; var process: String
    func isFresh(process current: String, now: Double) -> Bool { process == current && now >= created && now - created <= 10_000 }
}
/// This Mac's history choices. Pins are never affected and the 500-clip cap still applies.
enum HistoryLimits {
    static let keepDays: [(days: Int, label: String)] = [(0, "Forever"), (365, "1 year"), (90, "3 months"), (30, "1 month"), (7, "1 week"), (1, "1 day")]
    static let imageMB: [(mb: Int, label: String)] = [(128, "128 MB"), (256, "256 MB"), (512, "512 MB"), (1024, "1 GB")]
    static let defaultImageMB = 256
    /// Whether moving to `next` days can delete clips the current setting keeps.
    static func shorter(_ current: Int, _ next: Int) -> Bool { next != 0 && (current == 0 || next < current) }
}
struct StoreState: Codable {
    var clips: [Clip] = []; var outbox: [Queued] = []; var pins: [String: PinVersion] = [:]
    var cursor: Int64 = 0; var clock: Int64 = 0; var clipboardClock: Int64 = 0; var clipboardOrigin = ""
    var enabled = false; var pinsOnly = false
    /// Set once every pin has been fetched again after names began to sync.
    var namesResynced: Bool? = nil
    /// The group's newest pin order this Mac knows; nil before the first.
    var order: PinOrder? = nil
    /// Unset means the defaults: no age limit and a 256 MiB image budget.
    var keepDays: Int? = nil; var imageMB: Int? = nil
    mutating func trim(now: Int64 = wallMS()) {
        clips.sort { $0.time > $1.time }
        // The image byte budget only evicts images; otherwise text leaves through age or the item cap.
        let days = keepDays ?? 0, budget = (imageMB ?? HistoryLimits.defaultImageMB) * 1024 * 1024
        let cutoff = days > 0 ? now - Int64(days) * 86_400_000 : Int64.min
        var ordinary = 0, imageBytes = 0
        let recordingCutoff = now - Self.keepRecordingsMS
        clips.removeAll { item in
            if item.pinned { return false }
            // A recording stays three days unless pinned, like on the phones that receive one.
            if item.video != nil && item.time < recordingCutoff { return true }
            let size = item.image?.size ?? 0
            guard item.time >= cutoff, ordinary < 500, imageBytes + size <= budget else { return true }
            ordinary += 1; imageBytes += size; return false
        }
    }
    static let keepRecordingsMS: Int64 = 3 * 86_400_000
    /// `time`: when it counts as copied (a catch-up gives each clip its own); now when nil. Set before trimming, so the
    /// limits judge it by its real place.
    mutating func insertVideo(id: String, video: VideoInfo, source: String, time: Int64? = nil) {
        guard !clips.contains(where: { $0.video?.blob == video.blob }) else { return }
        clips.append(Clip(id: id, text: "", time: time ?? wallMS(), source: source, video: video, videoState: "receiving", videoProgress: 0)); trim()
    }
    /// `copiedAt`: the relay's time of the event it came in (0 when the relay gave none); nil for a copy made here, now.
    mutating func insert(id: String, text: String, source: String, image: ImageInfo? = nil, time: Int64? = nil, copiedAt: Int64? = nil) throws {
        let moment = copiedAt ?? wallMS()
        if let i = clips.firstIndex(where: { $0.id == id }) {
            guard clips[i].text == text, clips[i].image?.sha256 == image?.sha256 else { throw ClipboardError.changedClip }
            clips[i].source = source; clips[i].time = time ?? wallMS(); clips[i].image = image
            clips[i].copiedAt = max(clips[i].copiedAt ?? 0, moment)
        } else { var clip = Clip(id: id, text: text, time: time ?? wallMS(), source: source, image: image); clip.copiedAt = moment; clips.append(clip) }
        trim()
    }
    /// Pins in their arranged order, top first.
    func pinnedInOrder() -> [Clip] { Self.inPinOrder(clips.filter(\.pinned)) }
    static func inPinOrder(_ pins: [Clip]) -> [Clip] {
        pins.sorted { a, b in
            let ra = a.pinRank ?? 0, rb = b.pinRank ?? 0
            return ra != rb ? ra < rb : a.time > b.time
        }
    }
    /// This Mac's shared pins, top first, by clip id: the order it would share with the group.
    func sharedOrder() -> [String] { pinnedInOrder().filter(\.sharedPinned).map(\.id) }
    /// Whether `mine` lists its pins in the order `group` names them; a pin the group lacks counts as a difference.
    static func sameOrder(_ mine: [String], _ group: [String]) -> Bool {
        let have = Set(mine); var named: [String] = []
        for id in group where have.contains(id) && !named.contains(id) { named.append(id) }
        return named == mine
    }
    private mutating func rank(_ order: [Clip]) {
        for (place, pin) in order.enumerated() { if let i = clips.firstIndex(where: { $0.id == pin.id }) { clips[i].pinRank = Int64(place) } }
    }
    /// Moves a pin to `index` among the pins, counted from the top.
    mutating func movePin(id: String, to index: Int) {
        var pins = pinnedInOrder()
        guard let from = pins.firstIndex(where: { $0.id == id }) else { return }
        let moved = pins.remove(at: from); pins.insert(moved, at: max(0, min(index, pins.count)))
        rank(pins)
    }
    /// Puts the shared pins this Mac has into the group's `order`. They swap among the places shared pins already hold,
    /// so a pin of this Mac's own stays where it is. Shared pins the order doesn't name yet come first, newest pin first
    /// by the group's clock (ties by device id), the same on every device. True when one moved.
    @discardableResult mutating func applyGroupOrder(_ order: [String]) -> Bool {
        var place: [String: Int] = [:]
        for (i, id) in order.enumerated() where place[id] == nil { place[id] = i }
        let pins = pinnedInOrder()
        let slots = pins.indices.filter { pins[$0].sharedPinned }
        let shared = slots.map { pins[$0] }
        let unnamed = shared.filter { place[$0.id] == nil }.sorted { a, b in
            let x = self.pins[a.id], y = self.pins[b.id]
            if (x?.clock ?? 0) != (y?.clock ?? 0) { return (x?.clock ?? 0) > (y?.clock ?? 0) }
            return (x?.origin ?? "") > (y?.origin ?? "")
        }
        let moving = unnamed + shared.filter { place[$0.id] != nil }.sorted { place[$0.id]! < place[$1.id]! }
        var next = pins
        for (k, slot) in slots.enumerated() { next[slot] = moving[k] }
        let moved = zip(next, pins).contains { $0.id != $1.id }
        if moved || next.enumerated().contains(where: { $1.pinRank != Int64($0) }) { rank(next) }
        return moved
    }
    /// The rank that puts a pin above every other pin.
    func topRank(excluding id: String) -> Int64 { (clips.filter { $0.pinned && $0.id != id }.map { $0.pinRank ?? 0 }.min() ?? 1) - 1 }
    /// Pins or unpins a clip on this Mac only; a clip that has just become pinned goes to the top.
    mutating func setLocalPinned(_ id: String, _ value: Bool) {
        guard let i = clips.firstIndex(where: { $0.id == id }) else { return }
        let was = clips[i].pinned; clips[i].localPinned = value
        if !was && clips[i].pinned { clips[i].pinRank = topRank(excluding: id) }
    }
    /// `arrange`: a pin from the group takes its place in the group's order (a pin made here stays on top).
    mutating func applyPin(_ e: Envelope, payload: Payload, local: Bool, arrange: Bool = false, time: Int64? = nil, copiedAt: Int64? = nil) throws {
        let version = PinVersion(clock: e.clock, pinned: e.kind == "pin", origin: e.origin, named: payload.label != nil)
        if let old = pins[e.clip], !version.isNewer(than: old) {
            // The same version, saved before names synced: take only the name it carries.
            if old.named == nil, old.clock == version.clock, old.pinned == version.pinned, old.origin == version.origin {
                if let label = payload.label.map(Self.cleanLabel), let i = clips.firstIndex(where: { $0.id == e.clip }) { clips[i].label = label.isEmpty ? nil : label }
                pins[e.clip] = version
            }
            return
        }
        if !clips.contains(where: { $0.id == e.clip }) && !version.pinned { pins[e.clip] = version; return }
        if let existing = clips.first(where: { $0.id == e.clip }) {
            guard existing.text == payload.text, existing.image?.sha256 == payload.image?.sha256 else { throw ClipboardError.changedClip }
        } else { try insert(id: e.clip, text: payload.text, source: payload.name, image: payload.image, time: time, copiedAt: copiedAt) }
        if let i = clips.firstIndex(where: { $0.id == e.clip }) {
            let was = clips[i].pinned
            if local { clips[i].localPinned = false }
            if let label = payload.label.map(Self.cleanLabel) { clips[i].label = label.isEmpty ? nil : label }
            clips[i].sharedPinned = version.pinned
            if !was && clips[i].pinned { clips[i].pinRank = topRank(excluding: e.clip) }
        }
        pins[e.clip] = version; trim()
        if arrange, version.pinned, let order { applyGroupOrder(order.list) }
    }
    /// A clip deleted on every device (from the website): that clip, and any unpinned clip here with the same text or the
    /// same picture. Pins and recordings always stay, and so does a clip copied after the deletion was made (`madeAt`,
    /// the relay's time), even a second after: a late catch-up never takes a fresh copy. True when one left.
    @discardableResult mutating func deleteEverywhere(clip: String, text: String, sha256: String?, madeAt: Int64? = nil) -> Bool {
        let before = clips.count
        clips.removeAll { c in
            guard !c.pinned, c.video == nil else { return false }
            if let madeAt, madeAt > 0, (c.copiedAt ?? c.time) > madeAt { return false }
            return c.id == clip || (!text.isEmpty && c.image == nil && c.text == text) || (sha256 != nil && c.image?.sha256 == sha256)
        }
        return clips.count != before
    }
    /// A name as saved: trimmed and at most 60 characters.
    static func cleanLabel(_ typed: String) -> String {
        String(typed.trimmingCharacters(in: .whitespacesAndNewlines).prefix(60)).trimmingCharacters(in: .whitespacesAndNewlines)
    }
    mutating func detach() {
        clips = clips.map { clip in var c = clip; c.localPinned = c.pinned; c.sharedPinned = false; c.id = newID(); return c }
        outbox = []; pins = [:]; order = nil; cursor = 0; clock = 0; clipboardClock = 0; clipboardOrigin = ""; enabled = false
    }
}
final class DiskStore {
    private(set) var state: StoreState
    let file: URL
    /// Where received recordings are saved, visible in Finder; files here that history no longer names are
    /// removed only if this app wrote them (they are listed in history until then).
    let movies: URL
    private static func defaultMovies(_ directory: URL) -> URL {
        #if os(macOS)
        return FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Movies").appendingPathComponent("Clipboard")
        #else
        return directory.appendingPathComponent("recordings")
        #endif
    }
    init(directory: URL, movies: URL? = nil) throws {
        self.movies = movies ?? Self.defaultMovies(directory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        var directory = directory; var values = URLResourceValues(); values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        file = directory.appendingPathComponent("clipboard-state.json")
        for name in ["images", "image-outbox", "video-stills", "video-partial"] { try FileManager.default.createDirectory(at: directory.appendingPathComponent(name), withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700]) }
        state = FileManager.default.fileExists(atPath: file.path) ? try JSONDecoder().decode(StoreState.self, from: Data(contentsOf: file)) : StoreState()
        for clip in state.clips { try clip.image?.validate() }
    }
    func update(_ change: (inout StoreState) throws -> Void) throws {
        var next = state; try change(&next)
        try JSONEncoder().encode(next).write(to: file, options: [.atomic])
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
        // A recording that left history takes its saved file with it.
        let kept = Set(next.clips.compactMap(\.videoFile))
        for gone in state.clips.compactMap(\.videoFile) where !kept.contains(gone) { try? FileManager.default.removeItem(at: movies.appendingPathComponent(gone)) }
        state = next
    }
    func stillURL(_ name: String) -> URL { file.deletingLastPathComponent().appendingPathComponent("video-stills").appendingPathComponent(name) }
    func partialURL(_ blob: String) -> URL { file.deletingLastPathComponent().appendingPathComponent("video-partial").appendingPathComponent(blob + ".part") }
    func movieURL(_ name: String) -> URL { movies.appendingPathComponent(name) }
    /// A free name in ~/Movies/Clipboard: the recording's own, or "name 2.mp4" when one is taken.
    func freeMovieName(_ name: String) throws -> String {
        try FileManager.default.createDirectory(at: movies, withIntermediateDirectories: true)
        let stem = (name as NSString).deletingPathExtension
        var candidate = name, n = 2
        while FileManager.default.fileExists(atPath: movies.appendingPathComponent(candidate).path) { candidate = "\(stem) \(n).mp4"; n += 1 }
        return candidate
    }
    func imageURL(_ image: ImageInfo) -> URL { file.deletingLastPathComponent().appendingPathComponent("images").appendingPathComponent(image.fileName) }
    func imageData(_ image: ImageInfo) throws -> Data {
        try image.validate(); let url = imageURL(image)
        guard let bytes = try? Data(contentsOf: url), bytes.count == image.size, SyncCrypto.sha256(bytes) == image.sha256 else { throw ClipboardError.missingImage }
        return bytes
    }
    func saveImage(_ bytes: Data, info: ImageInfo) throws {
        try ImageCodec.validate(bytes, info: info)
        try privateWrite(bytes, to: imageURL(info))
    }
    func outgoingURL(group: String, blob: String) throws -> URL {
        guard UUID(uuidString: group) != nil, UUID(uuidString: blob) != nil else { throw ClipboardError.invalidEnvelope }
        return file.deletingLastPathComponent().appendingPathComponent("image-outbox").appendingPathComponent(group + "-" + blob + ".bin")
    }
    func queueImage(_ image: ImageInfo, config: Identity) throws {
        let url = try outgoingURL(group: config.group, blob: image.blob)
        if FileManager.default.fileExists(atPath: url.path) { return }
        let files = try FileManager.default.contentsOfDirectory(at: url.deletingLastPathComponent(), includingPropertiesForKeys: [.fileSizeKey])
        let total = try files.reduce(0) { try $0 + ($1.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0) }
        guard total + image.size + 28 <= 128 * 1024 * 1024 else { throw ClipboardError.queueFull }
        try privateWrite(SyncCrypto.sealImage(imageData(image), image: image, group: config.group, key: config.key), to: url)
    }
    func pruneImages() throws {
        let root = file.deletingLastPathComponent()
        let images = Set(state.clips.compactMap { $0.image?.fileName })
        let queued = Set(state.outbox.compactMap { entry in entry.envelope.blob.map { entry.envelope.group + "-" + $0 + ".bin" } })
        let stills = Set(state.clips.compactMap(\.videoStill))
        let partial = Set(state.clips.filter { $0.videoState == "receiving" }.compactMap { $0.video.map { $0.blob + ".part" } })
        for (directory, keep) in [("images", images), ("image-outbox", queued), ("video-stills", stills), ("video-partial", partial)] {
            for url in try FileManager.default.contentsOfDirectory(at: root.appendingPathComponent(directory), includingPropertiesForKeys: nil) where !keep.contains(url.lastPathComponent) {
                try FileManager.default.removeItem(at: url)
            }
        }
    }
    private func privateWrite(_ bytes: Data, to url: URL) throws {
        try bytes.write(to: url, options: .atomic)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
    }
}
protocol IdentityVault { func load() throws -> Identity?; func save(_ identity: Identity) throws; func clear() throws }
