import Foundation
import UniformTypeIdentifiers

extension NSItemProvider {
    /// The text an app hands over, whichever way it wraps it: some give a string, some coded data, some a text file.
    func clipText() async throws -> String? {
        let types = [UTType.utf8PlainText, .plainText, .text].map(\.identifier)
        var last: Error?
        if canLoadObject(ofClass: NSString.self) {
            do { if let s = try await object(NSString.self) { return s as String } } catch { last = error }
        }
        for type in types where hasItemConformingToTypeIdentifier(type) {
            do { if let s = try await item(type) { return s } } catch { last = error }
        }
        if let last { throw last }
        return nil
    }
    func clipURL() async throws -> URL? {
        guard hasItemConformingToTypeIdentifier(UTType.url.identifier) else { return nil }
        if let url = try? await object(NSURL.self) { return url as URL }
        return try await item(UTType.url.identifier).flatMap(URL.init(string:))
    }
    private func object<T: NSItemProviderReading>(_ type: T.Type) async throws -> T? {
        try await withCheckedThrowingContinuation { done in
            _ = loadObject(ofClass: type) { value, error in if let value = value as? T { done.resume(returning: value) } else if let error { done.resume(throwing: error) } else { done.resume(returning: nil) } }
        }
    }
    private func item(_ type: String) async throws -> String? {
        try await withCheckedThrowingContinuation { done in
            loadItem(forTypeIdentifier: type) { value, error in
                let text: String?
                switch value {
                case let s as String: text = s
                case let a as NSAttributedString: text = a.string
                case let d as Data:
                    text = (try? NSKeyedUnarchiver.unarchivedObject(ofClass: NSString.self, from: d)) as String? ?? String(data: d, encoding: .utf8) ?? String(data: d, encoding: .utf16)
                case let u as URL: text = u.isFileURL ? (try? String(contentsOf: u, encoding: .utf8)) : u.absoluteString
                default: text = nil
                }
                if let text { done.resume(returning: text) } else if let error { done.resume(throwing: error) } else { done.resume(returning: nil) }
            }
        }
    }
}
