import SwiftUI
import Network
import UIKit

@MainActor final class AppModel: ObservableObject {
    static let shared = AppModel()
    private(set) var client: SyncClient!
    private(set) var failure: String?
    /// Something was copied on this iPhone since the app last looked. iOS tells us that much without a permission.
    @Published var freshCopy = false
    @Published var toast: Toast?
    /// Deleted or cleared a moment ago and still undoable: hidden now, removed for good shortly. Each clip as it was
    /// when chosen (its time): copied again meanwhile, the same clip comes back fresher, so it shows and stays.
    @Published private(set) var leaving: [String: Int64] = [:]
    func hides(_ clip: Clip) -> Bool { leaving[clip.id] == clip.time }
    private var leaveTask: Task<Void, Never>?, toastTask: Task<Void, Never>?
    private var background = UIBackgroundTaskIdentifier.invalid
    private let monitor = NWPathMonitor()
    private var path: NWPath?
    private(set) var active = false
    private let defaults = UserDefaults.standard
    @Published var autoSave: Bool { didSet { defaults.set(autoSave, forKey: "autoSave") } }
    @Published var recordingsOnMobileData: Bool { didSet { defaults.set(recordingsOnMobileData, forKey: "recordingsMobile"); client?.resumeVideos() } }
    struct Toast: Equatable { var text: String; var undo = false; var id = UUID() }

    private init() {
        autoSave = defaults.bool(forKey: "autoSave"); recordingsOnMobileData = defaults.bool(forKey: "recordingsMobile")
        do {
            try SharedPlace.prepare()
            let store = try DiskStore(directory: SharedPlace.root)
            client = try SyncClient(store: store, vault: PhoneVault(), clipboard: PhoneClipboard())
            client.videosOnMobileData = { [weak self] in self?.recordingsOnMobileData ?? false }
            // After days closed, the copies show at once and their pictures follow.
            client.picturesLater = true
            client.videosAllowed = { [weak self] in
                guard let self else { return false }
                return recordingsOnMobileData || (path.map { !$0.isExpensive && !$0.isConstrained } ?? false)
            }
        } catch { failure = (error as? ClipboardError)?.errorDescription ?? "Clipboard couldn't open its saved history. (\(error.localizedDescription))" }
        monitor.pathUpdateHandler = { [weak self] path in
            Task { @MainActor in
                guard let self else { return }
                let before = self.path; self.path = path
                guard self.active, let before else { if self.active { self.client?.resumeVideos() }; return }
                if path.status == .satisfied, before.status != .satisfied || before.availableInterfaces.map(\.type) != path.availableInterfaces.map(\.type) { self.client?.networkChanged() }
                else if path.status == .satisfied { self.client?.resumeVideos() }
            }
        }
        monitor.start(queue: DispatchQueue(label: "clipboard.network"))
    }

    // MARK: opening and leaving
    func opened() {
        active = true
        guard client != nil else { return }
        endBackground()
        takeInbox(); client.expireHistory()
        client.suspend(false)
        lookAtClipboard()
    }
    func left() {
        active = false
        guard client != nil else { return }
        finishLeaving()
        guard background == .invalid else { return }
        background = UIApplication.shared.beginBackgroundTask(withName: "Send clips") { [weak self] in
            MainActor.assumeIsolated { self?.client.suspend(true); self?.endBackground() }
        }
        Task {
            // What was just copied or pinned here still goes out. iOS gives about half a minute.
            if client.hasWork { _ = await client.settle(seconds: 24) }
            if !active { client.suspend(true) }
            endBackground()
        }
    }
    private func endBackground() {
        guard background != .invalid else { return }
        UIApplication.shared.endBackgroundTask(background); background = .invalid
    }
    /// Takes in what the Share button saved.
    func takeInbox() {
        for item in Inbox.waiting() {
            var picture: CapturedImage?
            if let info = item.image {
                guard let bytes = Inbox.image(item), bytes.count == info.size else {
                    // A picture already in history isn't written twice; anything else unreadable can't be kept.
                    if client.state.clips.contains(where: { $0.id == item.clip }) || wallMS() - item.time > 60_000 { Inbox.remove(item) }
                    continue
                }
                picture = CapturedImage(bytes: bytes, info: info)
            }
            do { try client.adopt(clip: item.clip, text: item.text, image: picture, time: item.time, envelope: item.envelope, sent: item.sent); Inbox.remove(item) }
            catch { client.notice = "Something you shared couldn't be taken in yet. It stays saved." }
        }
    }

    // MARK: this iPhone's clipboard
    private var seen: Int { get { defaults.object(forKey: "seenClipboard") as? Int ?? -1 } set { defaults.set(newValue, forKey: "seenClipboard") } }
    func lookAtClipboard() {
        let board = UIPasteboard.general
        guard client?.configured == true, board.changeCount != seen, board.hasStrings || board.hasImages || board.hasURLs else { freshCopy = false; return }
        if autoSave {
            // Rohit chose this: iOS asks once each time, or never after "Paste from Other Apps: Allow".
            savePasteboard()
        } else { freshCopy = true }
    }
    private func savePasteboard() {
        let board = UIPasteboard.general
        defer { markSeen() }
        guard !board.contains(pasteboardTypes: ["org.nspasteboard.ConcealedType"]) else { return }
        if board.hasImages, !board.hasStrings {
            for type in ["public.png", "public.jpeg", "public.heic", "public.tiff"] { if let data = board.data(forPasteboardType: type) { add(picture: data); return } }
            if let data = board.image?.pngData() { add(picture: data) }
        } else if let text = board.string ?? board.url?.absoluteString, keepable(text) { save(text: text) }
    }
    /// A pairing code is a secret and never becomes a clip.
    private func keepable(_ text: String) -> Bool { !Invitation.isCode(text) }
    func markSeen() { seen = UIPasteboard.general.changeCount; freshCopy = false }
    /// The system Paste button handed these over.
    func paste(_ providers: [NSItemProvider]) {
        markSeen()
        for provider in providers {
            if let type = provider.registeredTypeIdentifiers.first(where: { ["public.png", "public.jpeg", "public.heic", "public.heif", "public.tiff"].contains($0) }) {
                provider.loadDataRepresentation(forTypeIdentifier: type) { data, _ in
                    Task { @MainActor in
                        guard let data else { self.client.notice = "That picture couldn't be read."; return }
                        self.add(picture: data)
                    }
                }
            } else {
                Task {
                    let text = try? await provider.clipText()
                    let found = if let text { Optional(text) } else { (try? await provider.clipURL())?.absoluteString }
                    guard let found else { client.notice = "That couldn't be read as text."; return }
                    if keepable(found) { save(text: found) }
                }
            }
        }
    }
    /// PNG and JPEG that fit stay as they are; an iPhone photo (HEIC) or a bigger one becomes a JPEG that syncs.
    private func add(picture raw: Data) {
        Task {
            let data = await Task.detached(priority: .userInitiated) { () -> Data in
                guard let source = CGImageSourceCreateWithData(raw as CFData, nil) else { return raw }
                return (try? ImageCodec.fitting(source, bytes: raw.count, original: { raw }, maxPixels: 4000)) ?? raw
            }.value
            // Said only once it is really in history; a failure shows its own message.
            guard await client.add(image: data) else { return }
            say(client.state.enabled && !client.state.pinsOnly ? "Saved · on its way to your devices" : "Saved on this iPhone")
        }
    }
    func save(text: String) {
        guard client.add(text: text) else { return }
        let big = text.utf8.count > SyncCrypto.maxText
        say(big ? "Saved on this iPhone · too long to sync" : client.state.enabled && !client.state.pinsOnly ? "Saved · on its way to your devices" : "Saved on this iPhone")
    }
    func copy(_ clip: Clip) {
        // Caught up a moment ago: the clip is here, its picture still on the way.
        if client.pictureWaiting(clip) { client.retryPicture(clip); say("Picture still arriving · try again in a moment"); return }
        guard client.copy(clip) else { return }
        markSeen(); UIImpactFeedbackGenerator(style: .light).impactOccurred()
        say("Copied · ready to paste")
    }
    func copyText(_ text: String) -> Bool {
        guard client.copyText(text) else { return false }
        markSeen(); UIImpactFeedbackGenerator(style: .light).impactOccurred(); say("Copied · ready to paste"); return true
    }

    // MARK: deleting, with a moment to undo
    /// A pin is everyone's, so deleting one asks first (see `DeletePin`); this is called after the yes.
    func delete(_ clip: Clip) {
        finishLeaving()
        if clip.pinned { client.pin(clip) }
        guard let now = client.state.clips.first(where: { $0.id == clip.id }) else { return }
        leave([now.id: now.time], clip.pinned ? "Unpinned and deleted" : "Deleted", undo: !clip.pinned, seconds: 5)
    }
    /// The unpinned clips on this iPhone, as Android's Clear unpinned counts them: what the lists show, not one just going.
    var unpinnedCount: Int { client?.state.clips.filter { !$0.pinned && !hides($0) }.count ?? 0 }
    /// Android's "Clear unpinned": every unpinned clip leaves this iPhone, with a moment to undo. Pins stay, and
    /// nothing is sent: the other devices keep theirs. What arrives or is pinned meanwhile stays too.
    func clearUnpinned() {
        finishLeaving()
        let ids = Dictionary(client.state.clips.filter { !$0.pinned }.map { ($0.id, $0.time) }, uniquingKeysWith: { a, _ in a })
        guard !ids.isEmpty else { say("No unpinned clips to clear"); return }
        leave(ids, ids.count == 1 ? "1 clip cleared" : "\(ids.count) clips cleared", undo: true, seconds: 8)
    }
    private func leave(_ ids: [String: Int64], _ text: String, undo: Bool, seconds: Double) {
        leaving = ids
        say(text, undo: undo, seconds: seconds)
        leaveTask = Task { do { try await Task.sleep(for: .seconds(seconds)) } catch { return }; finishLeaving() }
    }
    func undoDelete() { leaveTask?.cancel(); leaving = [:]; toast = nil }
    func finishLeaving() {
        leaveTask?.cancel(); leaveTask = nil
        guard !leaving.isEmpty else { return }
        let ids = leaving; leaving = [:]
        // Pinned again meanwhile from another device, or copied again: it stays.
        client.removeUnpinned(ids)
    }
    func say(_ text: String, undo: Bool = false, seconds: Double = 2) {
        let next = Toast(text: text, undo: undo); toast = next
        UIAccessibility.post(notification: .announcement, argument: text)
        toastTask?.cancel()
        toastTask = Task { do { try await Task.sleep(for: .seconds(seconds)) } catch { return }; if toast == next { toast = nil } }
    }
}
