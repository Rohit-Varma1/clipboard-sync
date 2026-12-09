import Foundation

/// Where the app and its keyboard and Share button keep what they share: the app group's folder. Sideloading tools
/// rename the group (SideStore adds the team id), so the real name is looked up instead of assumed. Without a group
/// (inside LiveContainer, which can't give one) the app still works on its own.
enum SharedPlace {
    static let base = "group.com.rohitvarma.clipboard"
    /// The group this build was really signed with.
    static let group: String? = candidates().first { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) != nil }
    static let root: URL = {
        if let group, let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) {
            return url.appendingPathComponent("Clipboard", isDirectory: true)
        }
        return FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Clipboard", isDirectory: true)
    }()
    static var state: URL { root.appendingPathComponent("clipboard-state.json") }
    static var inbox: URL { root.appendingPathComponent("inbox", isDirectory: true) }

    private static func candidates() -> [String] {
        var list: [String] = []
        // What the build was signed with comes first: containerURL can answer for a group that isn't ours.
        if let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"), let data = try? Data(contentsOf: url) {
            list += groups(inProfile: data)
        }
        list += Bundle.main.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] ?? []
        if list.isEmpty { list = [base] }
        return list.filter(isOurs)
    }
    /// Only Clipboard's own group, as named or with a sideloader's suffix. A group shared with other apps would let
    /// them read the history and the pairing, so without our own the app keeps everything to itself.
    static func isOurs(_ group: String) -> Bool { group == base || group.hasPrefix(base + ".") }
    /// The app groups named in a provisioning profile (a signed plist: the readable part sits inside it as XML).
    static func groups(inProfile data: Data) -> [String] {
        guard let start = data.range(of: Data("<?xml".utf8)), let end = data.range(of: Data("</plist>".utf8), in: start.lowerBound..<data.endIndex),
              let plist = try? PropertyListSerialization.propertyList(from: data[start.lowerBound..<end.upperBound], format: nil) as? [String: Any],
              let entitlements = plist["Entitlements"] as? [String: Any] else { return [] }
        return (entitlements["com.apple.security.application-groups"] as? [String] ?? []).filter { !$0.contains("*") }
    }
    static func prepare() throws {
        try FileManager.default.createDirectory(at: inbox, withIntermediateDirectories: true)
        var url = root; var values = URLResourceValues(); values.isExcludedFromBackup = true
        try url.setResourceValues(values)
    }
    /// The saved history as the app last wrote it, without changing anything.
    static func readState() -> StoreState? {
        guard let data = try? Data(contentsOf: state) else { return nil }
        return try? JSONDecoder().decode(StoreState.self, from: data)
    }
}
