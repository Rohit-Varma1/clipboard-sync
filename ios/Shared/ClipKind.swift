import Foundation

/// What a text clip is: a link, code, a colour, a number or plain text. The same rules as Android's ClipKind.java.
struct ClipKind: Equatable {
    enum Kind { case text, link, code, color, number }
    var kind: Kind = .text
    var host = ""
    /// Red, green, blue, alpha from 0 to 1.
    var rgba: [Double] = []

    private static func matches(_ pattern: String, _ s: String) -> [String]? {
        guard let re = try? NSRegularExpression(pattern: pattern), let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) else { return nil }
        return (0..<m.numberOfRanges).map { Range(m.range(at: $0), in: s).map { String(s[$0]) } ?? "" }
    }
    private static let commands = ["$ ", "./", "~/", "#!", "adb ", "git ", "npm ", "npx ", "cd ", "sudo ", "curl ", "ssh ", "brew ", "pip ", "python ", "python3 ", "java ", "kubectl ", "docker ", "wrangler "]
    private static let signals = ["{", "}", ";\n", "=>", "();", "</", "/>", "=\"", "$(", "&&", "\\\n", "[ERROR]", "import ", "def ", "fun ", "const ", "return "]

    static func of(_ value: String) -> ClipKind {
        let s = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty, s.utf16.count <= 4000 else { return ClipKind() }
        let single = !s.contains("\n")
        if single {
            if let m = matches("(?i)^(?:https?://|www\\.)([a-z0-9.-]+\\.[a-z]{2,})(?::\\d+)?(?:[/?#]\\S*)?$", s) {
                let host = m[1].lowercased()
                return ClipKind(kind: .link, host: host.hasPrefix("www.") ? String(host.dropFirst(4)) : host)
            }
            if let color = color(s) { return ClipKind(kind: .color, rgba: color) }
            if matches("^\\d[\\d -]{2,12}\\d$", s) != nil, (4...10).contains(s.filter(\.isNumber).count) { return ClipKind(kind: .number) }
        }
        return ClipKind(kind: looksLikeCode(s, single) ? .code : .text)
    }
    private static func color(_ s: String) -> [Double]? {
        if let m = matches("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$", s) {
            var h = m[1]; if h.count == 3 { h = h.map { "\($0)\($0)" }.joined() }
            guard let v = UInt64(h, radix: 16) else { return nil }
            let part = { (shift: UInt64) in Double((v >> shift) & 0xFF) / 255 }
            return [part(16), part(8), part(0), h.count == 8 ? part(24) : 1]
        }
        if let m = matches("(?i)^rgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*(?:,\\s*(0|1|0?\\.\\d+)\\s*)?\\)$", s) {
            let c = m[1...3].compactMap(Double.init); guard c.count == 3, c.allSatisfy({ $0 <= 255 }) else { return nil }
            return c.map { $0 / 255 } + [Double(m[4]) ?? 1]
        }
        return nil
    }
    private static func looksLikeCode(_ s: String, _ single: Bool) -> Bool {
        let lower = s.lowercased()
        if commands.contains(where: lower.hasPrefix) { return true }
        if matches("^(?:PS )?[A-Za-z]:\\\\[^\\n>]*>", s) != nil { return true }
        if single && s.hasPrefix("/") && s.count > 3 && !s.contains("  ") && s.split(separator: " ").count <= 6 { return true }
        if single {
            return matches("^(?:(?:const|let|var|val|final|readonly|private|public)\\s+)?[A-Za-z_$][\\w$.]*\\s*=\\s*[A-Za-z_$][\\w$.]*\\(.*$", s) != nil
                || matches("^[A-Za-z_$][\\w$.]*\\(.*\\);$", s) != nil || matches("^<[A-Za-z][\\w-]*(?:\\s[^<>]*)?/?>.*$", s) != nil
        }
        var count = signals.filter(s.contains).count
        if matches("(?m)^\\s*/[\\w.@-]+/[\\w./@:-]+$", s) != nil { count += 1 }
        return count >= 2
    }
}
