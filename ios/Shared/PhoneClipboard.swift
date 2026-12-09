import UIKit
import UniformTypeIdentifiers

/// The iPhone's clipboard. iOS lets an app write it at will but reads only with Rohit's say, so nothing is ever read
/// by itself here, and nothing that arrives replaces it: `available` is false and only a tap copies.
@MainActor final class PhoneClipboard: ClipboardPort {
    var version: Int { UIPasteboard.general.changeCount }
    let available = false
    let accessNote: String? = nil
    func readText(requestAccess: Bool) -> String? { nil }
    func write(_ text: String, sensitive: Bool) -> Bool {
        set([[UTType.utf8PlainText.identifier: text]], expires: sensitive ? Date().addingTimeInterval(600) : nil)
    }
    func writeImage(_ data: Data, mime: String) -> Bool {
        set([[(mime == "image/png" ? UTType.png : UTType.jpeg).identifier: data]])
    }
    func writeFile(_ url: URL) -> Bool {
        guard let data = try? Data(contentsOf: url, options: .mappedIfSafe) else { return false }
        return set([[UTType.mpeg4Movie.identifier: data]])
    }
    /// Local only: the Mac gets these through Clipboard itself, so Apple's own clipboard sharing would double them.
    private func set(_ items: [[String: Any]], expires: Date? = nil) -> Bool {
        var options: [UIPasteboard.OptionsKey: Any] = [.localOnly: true]
        if let expires { options[.expirationDate] = expires }
        let before = UIPasteboard.general.changeCount
        UIPasteboard.general.setItems(items, options: options)
        return UIPasteboard.general.changeCount != before
    }
}
