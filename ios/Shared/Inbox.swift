import Foundation

/// Something saved by the Share button while the app was closed. The app takes it into history when it next opens;
/// the Share button sends it to the other devices straight away when it can.
struct InboxItem: Codable {
    var clip: String; var text: String; var image: ImageInfo?; var time: Int64
    var envelope: Envelope?; var sent = false
}
enum Inbox {
    static func add(_ item: InboxItem, image: Data?) throws {
        try SharedPlace.prepare()
        if let image { try image.write(to: file(item.clip, "bin"), options: .atomic) }
        try write(item)
    }
    /// Only while the item is still waiting: the app may have taken it in meanwhile.
    static func markSent(_ item: InboxItem) {
        guard FileManager.default.fileExists(atPath: file(item.clip, "json").path) else { return }
        var done = item; done.sent = true; try? write(done)
    }
    static func waiting() -> [InboxItem] {
        let names = (try? FileManager.default.contentsOfDirectory(at: SharedPlace.inbox, includingPropertiesForKeys: nil)) ?? []
        return names.filter { $0.pathExtension == "json" }
            .compactMap { try? JSONDecoder().decode(InboxItem.self, from: Data(contentsOf: $0)) }.sorted { $0.time < $1.time }
    }
    static func image(_ item: InboxItem) -> Data? { try? Data(contentsOf: file(item.clip, "bin")) }
    static func remove(_ item: InboxItem) {
        for kind in ["json", "bin"] { try? FileManager.default.removeItem(at: file(item.clip, kind)) }
    }
    private static func write(_ item: InboxItem) throws { try JSONEncoder().encode(item).write(to: file(item.clip, "json"), options: .atomic) }
    private static func file(_ clip: String, _ kind: String) -> URL { SharedPlace.inbox.appendingPathComponent(clip + "." + kind) }
}

/// Saves something to the inbox and sends it to the paired devices by itself, without the app.
enum DirectSender {
    enum Outcome { case sent, waiting, savedOnly }
    private final class NoRedirect: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
    }
    static func save(text: String, image raw: Data? = nil, vault: IdentityVault = ReadingVault(), handsOver: Bool = SharedPlace.group != nil) async throws -> Outcome {
        guard !Invitation.isCode(text) else { throw ClipboardError.pairingCode }
        // Without the app's shared folder this would land where the app can never read it.
        guard handsOver else { throw ClipboardError.noShare }
        let state = SharedPlace.readState(), identity = try? vault.load()
        let captured = try raw.map { try ImageCodec.capture($0) }
        let known = state?.clips.first { clip in
            if let captured { return clip.image?.sha256 == captured.info.sha256 }
            return clip.image == nil && clip.video == nil && clip.text == text
        }
        let info = captured.map { known?.image ?? $0.info }
        let pending = Inbox.waiting()
        let clip = known?.id ?? pending.first { captured == nil ? ($0.image == nil && $0.text == text) : $0.image?.sha256 == captured?.info.sha256 }?.clip ?? newID()
        var item = InboxItem(clip: clip, text: captured == nil ? text : "", image: info, time: wallMS(), envelope: nil)
        let shares = state.map { $0.enabled && !$0.pinsOnly } ?? false
        if shares, let identity, !identity.pending, text.utf8.count <= SyncCrypto.maxText {
            let clock = max(state?.clock ?? 0, pending.compactMap { $0.envelope?.clock }.max() ?? 0) + 1
            let header = Envelope(v: info == nil ? 1 : 2, group: identity.group, id: newID(), origin: identity.id, clip: clip, kind: "copy", clock: clock, blob: info?.blob)
            item.envelope = try? SyncCrypto.seal(Payload(text: item.text, name: identity.name, image: info), header: header, key: identity.key)
        }
        // Saved before anything is sent, so nothing is lost if the send fails or iOS stops us.
        try Inbox.add(item, image: captured?.bytes)
        guard let envelope = item.envelope, let identity else { return .savedOnly }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20; config.timeoutIntervalForResource = 30; config.httpShouldSetCookies = false; config.urlCache = nil
        let session = URLSession(configuration: config, delegate: NoRedirect(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        do {
            if let info, let captured {
                var head = try request("/v1/images/" + info.blob, identity, "HEAD"); head.timeoutInterval = 15
                let (_, response) = try await session.data(for: head)
                if (response as? HTTPURLResponse)?.statusCode != 200 {
                    let sealed = try SyncCrypto.sealImage(captured.bytes, image: info, group: identity.group, key: identity.key)
                    var put = try request("/v1/images/" + info.blob, identity, "PUT"); put.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                    let (_, answer) = try await session.upload(for: put, from: sealed)
                    guard let http = answer as? HTTPURLResponse, (200..<300).contains(http.statusCode) || http.statusCode == 409 else { return .waiting }
                }
            }
            var post = try request("/v1/events", identity, "POST"); post.setValue("application/json", forHTTPHeaderField: "Content-Type")
            let object = try JSONSerialization.jsonObject(with: JSONEncoder().encode(envelope))
            post.httpBody = try JSONSerialization.data(withJSONObject: ["envelope": object, "live": true], options: [.sortedKeys])
            let (_, answer) = try await session.data(for: post)
            guard let http = answer as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { return .waiting }
            Inbox.markSent(item)
            return .sent
        } catch { return .waiting }
    }
    private static func request(_ path: String, _ identity: Identity, _ method: String) throws -> URLRequest {
        guard let url = URL(string: identity.url + path) else { throw ClipboardError.invalidEnvelope }
        var request = URLRequest(url: url); request.httpMethod = method
        request.setValue("Bearer " + identity.token, forHTTPHeaderField: "Authorization")
        request.setValue(identity.id, forHTTPHeaderField: "X-Device"); request.setValue(identity.group, forHTTPHeaderField: "X-Group")
        return request
    }
}
