import Foundation
import CryptoKit
import Darwin

/// What this device is called in messages. The iPhone app compiles these same files.
#if os(macOS)
let deviceWord = "Mac"
#else
let deviceWord = "iPhone"
#endif

enum ClipboardError: LocalizedError {
    case invalidInvitation, invalidEnvelope, tooLarge, imageTooLarge, missingImage, queueFull, relay(Int, String), keychain(OSStatus), changedClip, pairingCode, noShare
    var errorDescription: String? {
        switch self {
        case .invalidInvitation: return "Use a fresh pairing code from one of your devices."
        case .invalidEnvelope: return "A received item could not be verified."
        case .tooLarge: return "This text is too large to sync. It stays on this \(deviceWord)."
        case .imageTooLarge: return "Images up to 8 MB and 32 megapixels can sync. This image stays on the \(deviceWord) clipboard."
        case .missingImage: return "This image is no longer available. Copy it again from a device that still has it."
        case .queueFull: return "The sync queue is full. New copies stay on this \(deviceWord)."
        case .relay(let status, let reason):
            if status == 401 { return "Pairing is no longer authorized. Join again with a new code." }
            if reason == "invite_expired" || reason == "invite_used" { return "That code has expired or was used. Make a new one on your paired device." }
            if reason == "device_limit" { return "All 25 device slots are taken. Remove a device on the Pixel first." }
            if reason == "pin_limit" { return "The group's pin storage is full. This change remains queued." }
            return "The relay couldn't complete this step (\(status)). Try again."
        case .keychain: return "Keychain couldn't open the saved pairing. Your history is safe."
        case .pairingCode: return "A pairing code is private, so it isn't saved."
        case .noShare: return "This install can't hand things over. Copy it, open Clipboard and tap Paste."
        case .changedClip: return "A received item reused an existing identity with different content."
        }
    }
}

func newID() -> String { UUID().uuidString.lowercased() }
func monotonicMS() -> Double {
    var info = mach_timebase_info_data_t(); mach_timebase_info(&info)
    return Double(mach_continuous_time()) * Double(info.numer) / Double(info.denom) / 1_000_000
}
func wallMS() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

struct Peer: Codable, Equatable, Identifiable { var id: String; var name: String; var cursor: Int64 = 0 }
struct Identity: Codable {
    var url: String; var group: String; var key: String
    var id: String; var token: String; var name: String; var pending = true
}
struct Invitation: Codable {
    var v: Int; var url: String; var group: String; var key: String
    var invite: String; var secret: String; var expires: Int64
    /// Text that is (or carries) a pairing code: a secret, never saved as a clip or sent.
    /// With its prefix or bare (the part after #, which pairs just as well); expired ones still carry the group's key.
    static func isCode(_ text: String) -> Bool {
        if text.range(of: "clipboard://pair", options: .caseInsensitive) != nil { return true }
        var word = ""
        func bare(_ s: String) -> Bool {
            guard s.utf8.count >= 150, let data = SyncCrypto.decode(s), let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return false }
            return object["key"] is String && object["secret"] is String && object["invite"] is String
        }
        for c in text.unicodeScalars {
            // "=" ends a word: codes are unpadded, and the website's link form puts one before the code (#pair=CODE).
            if c.isASCII, CharacterSet.alphanumerics.contains(c) || "-_+/".unicodeScalars.contains(c) { word.unicodeScalars.append(c) }
            else { if bare(word) { return true }; word = "" }
        }
        return bare(word)
    }
    static func parse(_ input: String, allowLocal: Bool = false) throws -> Invitation {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.utf8.count < 10_000 else { throw ClipboardError.invalidInvitation }
        let raw = value.firstIndex(of: "#").map { String(value[value.index(after: $0)...]) } ?? value
        guard let data = SyncCrypto.decode(raw), let invite = try? JSONDecoder().decode(Invitation.self, from: data),
              invite.v == 1, invite.expires > wallMS(), UUID(uuidString: invite.group) != nil,
              UUID(uuidString: invite.invite) != nil, SyncCrypto.decode(invite.key)?.count == 32,
              SyncCrypto.decode(invite.secret)?.count == 32,
              let components = URLComponents(string: invite.url), components.user == nil, components.password == nil,
              components.query == nil, components.fragment == nil, let host = components.host,
              components.path.isEmpty || components.path == "/",
              components.scheme == "https" || (allowLocal && components.scheme == "http" && host == "127.0.0.1")
        else { throw ClipboardError.invalidInvitation }
        return invite
    }
}
struct ImageInfo: Codable, Equatable {
    var blob: String; var mime: String; var size: Int; var sha256: String; var width: Int; var height: Int
    func validate() throws {
        guard UUID(uuidString: blob) != nil, ["image/png", "image/jpeg"].contains(mime), size > 0, size <= SyncCrypto.maxImage,
              width > 0, height > 0, width <= 16384, height <= 16384, width * height <= 32_000_000,
              sha256.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil else { throw ClipboardError.invalidEnvelope }
    }
    var fileName: String { sha256 + (mime == "image/png" ? ".png" : ".jpeg") }
}
/// A screen recording sent from a phone. It travels in encrypted parts of `SyncCrypto.videoPart` bytes.
struct VideoInfo: Codable, Equatable {
    var blob: String; var name: String; var mime: String; var size: Int; var sha256: String; var parts: Int
    var duration: Int; var width: Int; var height: Int
    func validate() throws {
        guard UUID(uuidString: blob) != nil, mime == "video/mp4", size > 0, parts >= 1, parts <= 256,
              parts == (size + SyncCrypto.videoPart - 1) / SyncCrypto.videoPart, duration >= 0, duration <= 86_400_000,
              width >= 0, height >= 0, width <= 16384, height <= 16384,
              name.range(of: "^[A-Za-z0-9_.-]{1,80}\\.mp4$", options: .regularExpression) != nil,
              sha256.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil else { throw ClipboardError.invalidEnvelope }
    }
}
/// `label` is a pin's name: absent leaves every device's name as it is, "" removes it. `order` is only in a
/// version-4 envelope: the group's shared pins, top first, by clip id. `sha256` is only in a version-5 deletion of a
/// picture (sent by the website): which picture goes.
struct Payload: Codable, Equatable { var text: String; var name: String; var image: ImageInfo? = nil; var label: String? = nil; var video: VideoInfo? = nil; var order: [String]? = nil; var sha256: String? = nil }
struct Envelope: Codable, Equatable {
    var v = 1; var group: String; var id: String; var origin: String
    var clip: String; var kind: String; var clock: Int64
    var nonce = ""; var data = ""
    var blob: String? = nil
    var aad: Data { Data(("\(v)|\(group)|\(id)|\(origin)|\(clip)|\(kind)|\(clock)" + (v == 2 || v == 3 ? "|" + (blob ?? "") : "")).utf8) }
}
enum SyncCrypto {
    static let maxText = 24 * 1024
    static let maxImage = 8 * 1024 * 1024
    static let videoPart = 8 * 1024 * 1024
    /// The most shared pins one order names; the relay keeps at most this many pins.
    static let maxOrder = 500
    static func sha256(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
    private static func validate(_ payload: Payload, _ envelope: Envelope) throws {
        guard payload.text.utf8.count <= maxText else { throw ClipboardError.tooLarge }
        // Version 4 is the group's pin order: a list of shared pins, nothing else.
        if envelope.v == 4 {
            guard envelope.kind == "order", envelope.blob == nil, payload.image == nil, payload.video == nil, payload.text.isEmpty,
                  let order = payload.order, order.count <= maxOrder, order.allSatisfy({ UUID(uuidString: $0) != nil }) else { throw ClipboardError.invalidEnvelope }
            return
        }
        guard envelope.kind != "order", payload.order == nil else { throw ClipboardError.invalidEnvelope }
        // Version 5 deletes a clip on every device: its text, or a picture's checksum, and nothing else.
        if envelope.v == 5 {
            guard envelope.kind == "delete", envelope.blob == nil, payload.image == nil, payload.video == nil, payload.label == nil,
                  payload.sha256.map({ $0.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil }) ?? true else { throw ClipboardError.invalidEnvelope }
            return
        }
        guard envelope.kind != "delete", payload.sha256 == nil else { throw ClipboardError.invalidEnvelope }
        if envelope.v == 3 {
            guard let video = payload.video, video.blob == envelope.blob, payload.text.isEmpty, payload.image == nil, envelope.kind == "copy" else { throw ClipboardError.invalidEnvelope }
            try video.validate(); return
        }
        guard payload.video == nil else { throw ClipboardError.invalidEnvelope }
        if envelope.v == 2 {
            guard let image = payload.image, image.blob == envelope.blob, payload.text.isEmpty else { throw ClipboardError.invalidEnvelope }
            try image.validate()
        } else if payload.image != nil || envelope.blob != nil { throw ClipboardError.invalidEnvelope }
    }
    static func encode(_ data: Data) -> String { data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "") }
    static func decode(_ text: String) -> Data? {
        let value = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return Data(base64Encoded: value + String(repeating: "=", count: (4 - value.count % 4) % 4))
    }
    static func token() -> String { SymmetricKey(size: .bits256).withUnsafeBytes { encode(Data($0)) } }
    static func seal(_ payload: Payload, header: Envelope, key: String, nonce: Data? = nil) throws -> Envelope {
        guard let key = decode(key), key.count == 32 else { throw ClipboardError.invalidEnvelope }
        try validate(payload, header)
        let data = try JSONEncoder().encode(payload)
        guard payload.text.utf8.count <= maxText, data.count <= maxText + 1024 else { throw ClipboardError.tooLarge }
        let iv = try nonce.map { try AES.GCM.Nonce(data: $0) } ?? AES.GCM.Nonce()
        let box = try AES.GCM.seal(data, using: SymmetricKey(data: key), nonce: iv, authenticating: header.aad)
        var result = header; result.nonce = iv.withUnsafeBytes { encode(Data($0)) }
        result.data = encode(box.ciphertext + box.tag); return result
    }
    static func open(_ envelope: Envelope, key: String) throws -> Payload {
        guard [1, 2, 3, 4, 5].contains(envelope.v), ["copy", "pin", "unpin", "order", "delete"].contains(envelope.kind), envelope.clock > 0, envelope.clock <= 1_000_000_000_000,
              [envelope.group, envelope.id, envelope.origin, envelope.clip].allSatisfy({ UUID(uuidString: $0) != nil }),
              let key = decode(key), key.count == 32, let iv = decode(envelope.nonce), iv.count == 12,
              let data = decode(envelope.data), data.count >= 16, data.count <= maxText + 1040
        else { throw ClipboardError.invalidEnvelope }
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: iv), ciphertext: data.dropLast(16), tag: data.suffix(16))
        let plain = try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: envelope.aad)
        let payload = try JSONDecoder().decode(Payload.self, from: plain)
        try validate(payload, envelope)
        return payload
    }
    static func sealImage(_ plain: Data, image: ImageInfo, group: String, key: String, nonce: Data? = nil) throws -> Data {
        try image.validate()
        guard plain.count == image.size, sha256(plain) == image.sha256, let key = decode(key), key.count == 32 else { throw ClipboardError.invalidEnvelope }
        let iv = try nonce.map { try AES.GCM.Nonce(data: $0) } ?? AES.GCM.Nonce()
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: iv, authenticating: Data("clipboard-image-v1|\(group)|\(image.blob)".utf8))
        return iv.withUnsafeBytes { Data($0) } + box.ciphertext + box.tag
    }
    /// One part of a recording; throws when it was altered or belongs to another place or recording.
    static func openPart(_ sealed: Data, index: Int, video: VideoInfo, group: String, key: String) throws -> Data {
        guard sealed.count >= 29, sealed.count <= videoPart + 28, index >= 0, index < video.parts, let key = decode(key), key.count == 32 else { throw ClipboardError.invalidEnvelope }
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: sealed.prefix(12)), ciphertext: sealed.dropFirst(12).dropLast(16), tag: sealed.suffix(16))
        return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: Data("clipboard-video-v1|\(group)|\(video.blob)|\(index)|\(video.parts)".utf8))
    }
    static func openImage(_ encrypted: Data, image: ImageInfo, group: String, key: String) throws -> Data {
        try image.validate()
        guard encrypted.count == image.size + 28, let key = decode(key), key.count == 32 else { throw ClipboardError.invalidEnvelope }
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: encrypted.prefix(12)), ciphertext: encrypted.dropFirst(12).dropLast(16), tag: encrypted.suffix(16))
        let plain = try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: Data("clipboard-image-v1|\(group)|\(image.blob)".utf8))
        guard sha256(plain) == image.sha256 else { throw ClipboardError.invalidEnvelope }; return plain
    }
}
/// The group's newest pin order: shared pins top first, by clip id. The later clock wins; a tie goes to the larger
/// device id, so every device settles on the same one.
struct PinOrder: Codable, Equatable {
    var clock: Int64; var origin: String; var list: [String]
    func isNewer(than old: PinOrder) -> Bool { clock > old.clock || (clock == old.clock && origin > old.origin) }
}
struct PinVersion: Codable {
    var clock: Int64; var pinned: Bool; var origin: String
    /// Whether this version carried a name. Older saved versions decode as unnamed.
    var named: Bool? = nil
    func isNewer(than old: PinVersion) -> Bool {
        clock > old.clock || (clock == old.clock && ((pinned && !old.pinned) || (pinned == old.pinned && origin > old.origin)))
    }
}
enum SyncPolicy {
    static func live(sentAt: Int64, anchor: Int64, sessionStart: Double, now: Double) -> Bool {
        guard sentAt > 0, anchor > 0, now >= sessionStart else { return false }
        let age = now - sessionStart - Double(sentAt - anchor)
        return age >= 0 && age <= 10_000
    }
    static func apply(live: Bool, available: Bool, clock: Int64, origin: String, currentClock: Int64, currentOrigin: String, localAt: Double, now: Double) -> Bool {
        live && available && (localAt == 0 || now - localAt >= 1500) && (clock > currentClock || (clock == currentClock && origin > currentOrigin))
    }
}
