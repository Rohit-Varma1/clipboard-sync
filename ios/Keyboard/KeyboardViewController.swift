import SwiftUI
import UIKit

/// Types a saved clip at the cursor in any app. It reads the app's history and, with Full Access, fetches what is new
/// from the paired devices into memory only: the app's own saved state is never written from here.
final class KeyboardViewController: UIInputViewController {
    private let feed = KeyboardFeed()
    override func viewDidLoad() {
        super.viewDidLoad()
        feed.type = { [weak self] in self?.textDocumentProxy.insertText($0) }
        feed.erase = { [weak self] in self?.textDocumentProxy.deleteBackward() }
        feed.next = { [weak self] in self?.advanceToNextInputMode() }
        let host = UIHostingController(rootView: KeyboardView(feed: feed))
        host.view.backgroundColor = .clear; host.view.translatesAutoresizingMaskIntoConstraints = false
        addChild(host); view.addSubview(host.view); host.didMove(toParent: self)
        let height = view.heightAnchor.constraint(equalToConstant: 300); height.priority = UILayoutPriority(999)
        NSLayoutConstraint.activate([host.view.topAnchor.constraint(equalTo: view.topAnchor), host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
                                     host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor), host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor), height])
    }
    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        feed.needsGlobe = needsInputModeSwitchKey; feed.open(fullAccess: hasFullAccess)
    }
    override func viewWillDisappear(_ animated: Bool) { super.viewWillDisappear(animated); feed.close() }
}

@MainActor final class KeyboardFeed: ObservableObject {
    @Published private(set) var clips: [Clip] = []
    @Published private(set) var note = ""
    @Published var pinned = true
    @Published var needsGlobe = true
    var type: (String) -> Void = { _ in }, erase: () -> Void = {}, next: () -> Void = {}
    private var client: SyncClient?, task: Task<Void, Never>?, folder: URL?
    private(set) var fullAccess = false
    private static let store = SharedPlace.root

    func open(fullAccess: Bool) {
        close(); self.fullAccess = fullAccess
        guard SharedPlace.group != nil else { note = "This install has no keyboard access. Use the app."; return }
        guard let state = SharedPlace.readState() else {
            note = fullAccess ? "Open Clipboard once to pair this iPhone." : "Turn on Allow Full Access for Clipboard in Settings → Keyboards."; return
        }
        show(state); pinned = state.clips.contains(where: \.pinned)
        guard fullAccess else { note = "As of when you last opened Clipboard"; return }
        guard state.enabled, (try? ReadingVault().load()) ?? nil != nil else { note = state.enabled ? "Open Clipboard once to pair this iPhone." : "Sync is paused"; return }
        note = "Checking for new clips…"
        do {
            // A throwaway copy of what the app knows; what is fetched lands only here.
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent("feed-" + newID()); self.folder = folder
            let store = try DiskStore(directory: folder)
            try store.update { $0 = state; $0.outbox = [] }
            let client = try SyncClient(store: store, vault: ReadingVault(), clipboard: Nothing(), reader: true); self.client = client
            client.connect()
            task = Task { [weak self] in
                let end = monotonicMS() + 8000
                while monotonicMS() < end, !client.connected { do { try await Task.sleep(for: .milliseconds(80)) } catch { return } }
                guard let self, !Task.isCancelled else { return }
                show(client.state); note = client.connected ? "Up to date" : "Couldn't reach your devices"
                // Once is enough; staying connected would hold the app's place at the relay.
                client.stop(); self.client = nil; clearFolder()
            }
        } catch { note = "As of when you last opened Clipboard" }
    }
    func close() { task?.cancel(); task = nil; client?.stop(); client = nil; clearFolder() }
    private func clearFolder() { if let folder { try? FileManager.default.removeItem(at: folder) }; folder = nil }
    private func show(_ state: StoreState) {
        let usable = state.clips.filter { $0.video == nil }
        clips = StoreState.inPinOrder(usable.filter(\.pinned)) + usable.filter { !$0.pinned }.sorted { $0.time > $1.time }
    }
    var shown: [Clip] { clips.filter { $0.pinned == pinned } }
    func choose(_ clip: Clip) {
        guard let image = clip.image else { type(clip.text); UIDevice.current.playInputClick(); return }
        // Keyboards can only type text. A picture goes on the clipboard, for a normal Paste.
        guard fullAccess else { note = "Pictures need Allow Full Access"; return }
        let file = Self.store.appendingPathComponent("images").appendingPathComponent(image.fileName)
        guard let data = try? Data(contentsOf: file) else { note = "Open Clipboard once to fetch this picture"; return }
        note = PhoneClipboard().writeImage(data, mime: image.mime) ? "Picture copied · hold in the text box and Paste" : "That picture couldn't be copied"
    }
    func picture(_ image: ImageInfo) -> URL { Self.store.appendingPathComponent("images").appendingPathComponent(image.fileName) }
    private final class Nothing: ClipboardPort {
        let version = 0, available = false, accessNote: String? = nil
        func readText(requestAccess: Bool) -> String? { nil }
        func write(_ text: String, sensitive: Bool) -> Bool { false }
    }
}

struct KeyboardView: View {
    @ObservedObject var feed: KeyboardFeed
    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                tab("Pinned", true); tab("Recent", false)
                Text(feed.note).font(.caption2).foregroundStyle(Look.second).lineLimit(2).minimumScaleFactor(0.8).frame(maxWidth: .infinity, alignment: .trailing)
            }.padding(.horizontal, 12).padding(.top, 10)
            ScrollViewReader { scroll in
            ScrollView {
                LazyVStack(spacing: 7) {
                    ForEach(feed.shown) { clip in
                        Button { feed.choose(clip) } label: { row(clip) }.buttonStyle(.plain)
                    }
                    if feed.shown.isEmpty { Text(feed.pinned ? "Nothing pinned yet" : "Nothing recent").font(.footnote).foregroundStyle(Look.second).padding(.top, 40) }
                }.padding(.horizontal, 10).padding(.top, 2).id("top")
            }
                .onChange(of: feed.shown.first?.id) { _, _ in scroll.scrollTo("top", anchor: .top) }
            }
            HStack(spacing: 7) {
                if feed.needsGlobe { key(Image(systemName: "globe"), "Next keyboard", feed.next) }
                key(Text("space").frame(maxWidth: .infinity), "Space") { feed.type(" ") }
                key(Image(systemName: "return"), "Return") { feed.type("\n") }
                Image(systemName: "delete.left").font(.body).foregroundStyle(Look.text).frame(width: 52, height: 40).background(Look.card, in: RoundedRectangle(cornerRadius: 9))
                    .contentShape(Rectangle()).modifier(Repeating(action: feed.erase)).accessibilityLabel("Delete").accessibilityAddTraits(.isButton)
            }.padding(.horizontal, 10).padding(.bottom, 6)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Look.ground).environment(\.colorScheme, .dark)
    }
    private func tab(_ title: String, _ value: Bool) -> some View {
        Button { feed.pinned = value } label: {
            Text(title).font(.footnote.weight(.semibold)).padding(.horizontal, 13).padding(.vertical, 7).fixedSize()
                .foregroundStyle(feed.pinned == value ? Look.onAccent : Look.text).background(feed.pinned == value ? Look.accent : Look.card, in: Capsule())
        }.buttonStyle(.plain)
    }
    private func key(_ label: some View, _ name: String, _ action: @escaping () -> Void) -> some View {
        Button { action(); UIDevice.current.playInputClick() } label: { label.font(.body).foregroundStyle(Look.text).frame(minWidth: 52, minHeight: 40).background(Look.card, in: RoundedRectangle(cornerRadius: 9)) }
            .buttonStyle(.plain).accessibilityLabel(name)
    }
    private func row(_ clip: Clip) -> some View {
        HStack(spacing: 10) {
            if let image = clip.image { SmallPicture(url: feed.picture(image)) }
            VStack(alignment: .leading, spacing: 2) {
                if let label = clip.label { Text(label).font(.footnote.weight(.semibold)).foregroundStyle(Look.text).lineLimit(1) }
                if clip.image == nil { Text(clip.text.prefix(300)).font(clip.label == nil ? .subheadline : .caption).foregroundStyle(clip.label == nil ? Look.text : Look.second).lineLimit(clip.label == nil ? 2 : 1) }
                else if clip.label == nil { Text("Picture").font(.subheadline).foregroundStyle(Look.text) }
                Text("\(clip.source) · \(clipAge(clip.time))").font(.caption2).foregroundStyle(Look.second)
            }
            Spacer(minLength: 0)
        }.padding(.horizontal, 12).padding(.vertical, 8).frame(maxWidth: .infinity, alignment: .leading)
            .background(Look.card, in: RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).stroke(Look.line)).contentShape(Rectangle())
    }
}
private struct Repeating: ViewModifier {
    var action: () -> Void
    @State private var task: Task<Void, Never>?
    func body(content: Content) -> some View {
        content.gesture(DragGesture(minimumDistance: 0).onChanged { _ in
            guard task == nil else { return }
            action(); UIDevice.current.playInputClick()
            task = Task { do { try await Task.sleep(for: .milliseconds(450)); while true { action(); try await Task.sleep(for: .milliseconds(90)) } } catch {} }
        }.onEnded { _ in task?.cancel(); task = nil }).onDisappear { task?.cancel(); task = nil }
    }
}
private struct SmallPicture: View {
    var url: URL
    @State private var image: UIImage?
    var body: some View {
        ZStack { Color.black.opacity(0.2); if let image { Image(uiImage: image).resizable().scaledToFill() } else { Image(systemName: "photo").foregroundStyle(Look.second) } }
            .frame(width: 56, height: 40).clipShape(RoundedRectangle(cornerRadius: 7))
            // Small decodes only: a keyboard gets little memory.
            .task(id: url) { let made = await Task.detached { ImageCodec.thumbnail(url, maxPixels: 170) }.value; image = made.map { UIImage(cgImage: $0) } }
    }
}
