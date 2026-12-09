import Foundation
import Combine

/// Clear unpinned on this Mac, as on Android and the iPhone: every unpinned clip is hidden at once and removed for good
/// after a moment unless undone. The clips are chosen at the click, across all history whatever the search; what arrives
/// or is pinned meanwhile stays (`SyncClient.removeUnpinned` looks again). Nothing is sent: other devices keep theirs.
@MainActor final class PendingClear: ObservableObject {
    /// Hidden now, removed when the moment ends: each clip as it was when chosen (its time). Copied again meanwhile, the
    /// same clip comes back fresher, so it shows again and stays.
    @Published private(set) var chosen: [String: Int64] = [:]
    var ids: Set<String> { Set(chosen.keys) }
    private var task: Task<Void, Never>?
    let seconds: Double
    init(seconds: Double = 8) { self.seconds = seconds }
    /// The unpinned clips a clear would take now.
    func unpinnedCount(_ client: SyncClient) -> Int { client.state.clips.filter { !$0.pinned && !hides($0) }.count }
    /// Starts a clear and returns how many clips it takes. One still waiting is finished first.
    @discardableResult func clear(_ client: SyncClient) -> Int {
        finish(client)
        let picked = Dictionary(client.state.clips.filter { !$0.pinned }.map { ($0.id, $0.time) }, uniquingKeysWith: { a, _ in a })
        guard !picked.isEmpty else { return 0 }
        chosen = picked
        let wait = seconds
        task = Task { [weak self, weak client] in
            do { try await Task.sleep(for: .seconds(wait)) } catch { return }
            guard let self, let client else { return }
            self.finish(client)
        }
        return picked.count
    }
    func hides(_ clip: Clip) -> Bool { chosen[clip.id] == clip.time }
    func undo() { task?.cancel(); task = nil; chosen = [:] }
    /// Removes the chosen clips now (the moment ended, or another clear began).
    func finish(_ client: SyncClient) {
        task?.cancel(); task = nil
        guard !chosen.isEmpty else { return }
        let picked = chosen; chosen = [:]
        client.removeUnpinned(picked)
    }
}
