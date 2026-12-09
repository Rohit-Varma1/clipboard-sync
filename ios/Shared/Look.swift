import SwiftUI

/// Colours and pieces the app and its keyboard share: a medium-dark indigo ground, clearly separate cards, bright text.
enum Look {
    static let accent = Color(red: 0.78, green: 0.73, blue: 1.0)
    static let onAccent = Color(red: 0.13, green: 0.10, blue: 0.28)
    static let ground = Color(red: 0.145, green: 0.125, blue: 0.31)
    static let text = Color.white
    static let second = Color(red: 0.90, green: 0.90, blue: 0.99).opacity(0.80)
    static let card = Color.white.opacity(0.095)
    static let line = Color.white.opacity(0.14)
}
struct Ground: View {
    var body: some View {
        MeshGradient(width: 3, height: 3, points: [[0, 0], [0.5, 0], [1, 0], [0, 0.45], [0.55, 0.4], [1, 0.5], [0, 1], [0.5, 1], [1, 1]],
                     colors: [Color(red: 0.24, green: 0.16, blue: 0.46), Color(red: 0.21, green: 0.15, blue: 0.45), Color(red: 0.31, green: 0.14, blue: 0.38),
                              Color(red: 0.15, green: 0.14, blue: 0.36), Color(red: 0.16, green: 0.13, blue: 0.34), Color(red: 0.20, green: 0.13, blue: 0.36),
                              Color(red: 0.10, green: 0.15, blue: 0.33), Color(red: 0.13, green: 0.13, blue: 0.32), Color(red: 0.12, green: 0.13, blue: 0.34)])
            .ignoresSafeArea()
    }
}
func clipAge(_ time: Int64, now: Date = .now) -> String {
    let seconds = max(0, Int(now.timeIntervalSince1970 - Double(time) / 1000))
    if seconds < 60 { return "now" }
    if seconds < 3600 { return "\(seconds / 60)m" }
    if seconds < 86400 { return "\(seconds / 3600)h" }
    return "\(seconds / 86400)d"
}
func deviceSymbol(_ name: String, mine: Bool) -> String {
    let n = name.lowercased()
    if n.contains("mac") { return "laptopcomputer" }
    if n.contains("windows") || n.contains("laptop") || n.hasPrefix("wx-") || n.contains("pc") { return "pc" }
    if mine || n.contains("iphone") { return "iphone" }
    return "smartphone"
}
