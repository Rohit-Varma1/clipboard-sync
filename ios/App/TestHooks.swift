#if DEBUG
import SwiftUI

/// Simulator checks only; not in the build that is installed. Pairs with a relay on this Mac and leaves what the app
/// shows in a file the check reads.
@MainActor enum TestHooks {
    static func run(_ model: AppModel) async {
        let env = ProcessInfo.processInfo.environment
        guard let client = model.client else { return }
        if let code = env["CLIP_PAIR"], !client.configured { await client.join(code: code, name: "iPhone test", allowLocal: true) }
        if let text = env["CLIP_ADD"] { model.save(text: text) }
        if let text = env["CLIP_PIN"] { _ = client.add(text: text); if let c = client.state.clips.first(where: { $0.text == text }) { client.pin(c) } }
        guard let out = env["CLIP_REPORT"] else { return }
        while true {
            let pictures = client.state.clips.compactMap(\.image)
            let saved = pictures.filter { FileManager.default.fileExists(atPath: client.imageURL($0).path) }.count
            let lines = ["status=\(client.status)", "group=\(SharedPlace.group ?? "none")", "connected=\(client.connected)", "outbox=\(client.state.outbox.count)", "pictures=\(saved)/\(pictures.count)", "gone=\(client.state.clips.filter { $0.imageGone == true }.count)"]
                + client.state.pinnedInOrder().map { "pin=\($0.label ?? "")|\($0.text)" } + client.state.clips.filter { !$0.pinned }.map { "clip=\($0.source)|\($0.text)|\($0.image?.sha256.prefix(8) ?? "")" }
            try? lines.joined(separator: "\n").write(toFile: out, atomically: true, encoding: .utf8)
            try? await Task.sleep(for: .milliseconds(250))
        }
    }
}
#endif
