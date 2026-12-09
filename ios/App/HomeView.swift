import SwiftUI
import UniformTypeIdentifiers

enum Shelf: String, CaseIterable, Identifiable {
    case pinned = "Pinned", recent = "Recent", text = "Text", links = "Links", code = "Code", images = "Images", recordings = "Recordings"
    var id: String { rawValue }
    @MainActor func holds(_ clip: Clip) -> Bool {
        switch self {
        case .pinned: return clip.pinned
        case .recent: return !clip.pinned
        case .images: return clip.image != nil
        case .recordings: return clip.video != nil
        default:
            guard clip.image == nil, clip.video == nil else { return false }
            let kind = KindCache.of(clip)
            return self == .links ? kind.kind == .link : self == .code ? kind.kind == .code : kind.kind != .link && kind.kind != .code
        }
    }
}
/// What a clip is never changes, so it is worked out once.
@MainActor enum KindCache {
    private static var kinds: [String: ClipKind] = [:]
    static func of(_ clip: Clip) -> ClipKind {
        if let known = kinds[clip.id] { return known }
        if kinds.count > 1500 { kinds = [:] }
        let kind = ClipKind.of(clip.text); kinds[clip.id] = kind; return kind
    }
}

struct HomeView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var client: SyncClient
    @State private var shelf: Shelf = .pinned
    @State private var chosen = false
    @State private var search = ""
    @State private var settings = false
    @State private var arranging = false
    @State private var open: Clip?
    @State private var doomed: Clip?

    private var all: [Clip] {
        client.state.clips.filter { !model.hides($0) && !($0.video != nil && $0.videoState == "expired" && !$0.pinned) }
    }
    private var clips: [Clip] {
        let everything = all
        let wanted = search.trimmingCharacters(in: .whitespaces)
        // Searching from Pinned or Recent looks through everything, as on Android.
        let inShelf = !wanted.isEmpty && (shelf == .pinned || shelf == .recent) ? everything : everything.filter { shelf.holds($0) }
        let found = wanted.isEmpty ? inShelf : inShelf.filter { matches($0, wanted) }
        return shelf == .pinned && wanted.isEmpty ? StoreState.inPinOrder(found) : found.sorted { $0.time > $1.time }
    }
    private func matches(_ c: Clip, _ q: String) -> Bool {
        c.text.localizedCaseInsensitiveContains(q) || c.source.localizedCaseInsensitiveContains(q) || (c.label?.localizedCaseInsensitiveContains(q) ?? false)
            || c.image != nil && "image screenshot photo picture".contains(q.lowercased()) || c.video != nil && "video recording screen".contains(q.lowercased())
    }
    private var shelves: [Shelf] { Shelf.allCases.filter { s in s == .pinned || s == .recent || s == shelf || all.contains { s.holds($0) } } }

    var body: some View {
        NavigationStack {
            Group {
                if client.configured { history } else { PairView(model: model, client: client) }
            }
            .background(Ground())
            .navigationTitle(client.configured ? "Clipboard" : "")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                if client.configured {
                    ToolbarItem(placement: .principal) {
                        VStack(spacing: 1) {
                            Text("Clipboard").font(.headline).foregroundStyle(Look.text)
                            HStack(spacing: 5) {
                                Circle().fill(client.connected ? Color.green : Color.orange).frame(width: 6, height: 6)
                                Text(client.status).font(.caption2).foregroundStyle(Look.second).lineLimit(1)
                            }
                        }.accessibilityElement(children: .combine)
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { settings = true } label: { Image(systemName: "slider.horizontal.3") }.accessibilityLabel("Settings and devices")
                    }
                    if shelf == .pinned, search.isEmpty, clips.count > 1 {
                        ToolbarItem(placement: .topBarLeading) {
                            Button { arranging = true } label: { Image(systemName: "arrow.up.arrow.down") }.accessibilityLabel("Arrange pins")
                        }
                    } else if shelf != .pinned, model.unpinnedCount > 0 {
                        // As on Android: every unpinned clip on this iPhone goes, with Undo. The menu is the second look.
                        ToolbarItem(placement: .topBarLeading) {
                            Menu {
                                Button(role: .destructive) { model.clearUnpinned() } label: { Label("Clear unpinned · \(model.unpinnedCount)", systemImage: "trash") }
                            } label: { Image(systemName: "ellipsis.circle") }.accessibilityLabel("More")
                        }
                    }
                }
            }
        }
        .sheet(isPresented: $settings) { SettingsView(model: model, client: client) }
        .sheet(isPresented: $arranging) { ArrangeView(client: client) }
        .modifier(DeletePin(clip: $doomed) { model.delete($0) })
        .sheet(item: $open) { ClipView(model: model, client: client, clip: $0) }
        .alert("Clipboard", isPresented: Binding(get: { client.notice != nil }, set: { if !$0 { client.notice = nil } })) {
            Button("OK", role: .cancel) { client.notice = nil }
        } message: { Text(client.notice ?? "") }
        .onAppear { chooseShelf() }
        .onChange(of: client.connected) { _, _ in chooseShelf() }
        .onReceive(NotificationCenter.default.publisher(for: UIPasteboard.changedNotification)) { _ in if model.active { model.lookAtClipboard() } }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)) { _ in chosen = false }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)) { _ in chooseShelf() }
    }
    /// Opens on Pinned, or on Recent when nothing is pinned; Rohit's own choice stays until he leaves.
    private func chooseShelf() {
        guard !chosen, search.isEmpty else { return }
        shelf = client.state.clips.contains(where: \.pinned) ? .pinned : .recent
    }

    private var history: some View {
        VStack(spacing: 0) {
            if client.needsPairing {
                HStack { Text("This iPhone's pairing was reset. Your saved clips stay.").font(.footnote); Spacer(); Button("Pair again") { client.pairAgain() }.font(.footnote.weight(.semibold)) }
                    .padding(12).background(Look.card, in: RoundedRectangle(cornerRadius: 12)).padding(.horizontal, 16).padding(.bottom, 8)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(shelves) { s in
                        Button { withAnimation(.snappy(duration: 0.2)) { shelf = s; chosen = true } } label: {
                            Text(s.rawValue).font(.subheadline.weight(.semibold)).padding(.horizontal, 15).padding(.vertical, 8)
                                .foregroundStyle(shelf == s ? Look.onAccent : Look.text)
                                .background(shelf == s ? Look.accent : Look.card, in: Capsule())
                        }.buttonStyle(.plain).accessibilityAddTraits(shelf == s ? .isSelected : [])
                    }
                }.padding(.horizontal, 16)
            }.padding(.vertical, 8)
            list
        }
        .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search your clipboard")
        .safeAreaInset(edge: .bottom) { bottom }
    }
    private var list: some View {
        List {
            ForEach(clips) { clip in
                ClipCard(client: client, clip: clip, copy: { model.copy(clip) }, open: { open = clip })
                    .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
                    .listRowBackground(Color.clear).listRowSeparator(.hidden)
                    .swipeActions(edge: .leading, allowsFullSwipe: true) {
                        Button { client.pin(clip) } label: { Label(clip.pinned ? "Unpin" : "Pin", systemImage: clip.pinned ? "pin.slash" : "pin") }.tint(.indigo)
                    }
                    .swipeActions(edge: .trailing, allowsFullSwipe: !clip.pinned) {
                        if !clip.pinned { Button(role: .destructive) { model.delete(clip) } label: { Label("Delete", systemImage: "trash") } }
                        Button { open = clip } label: { Label("Open", systemImage: "pencil") }.tint(.gray)
                    }
                    .contextMenu {
                        Button { model.copy(clip) } label: { Label("Copy", systemImage: "doc.on.doc") }
                        Button { client.pin(clip) } label: { Label(clip.pinned ? "Unpin everywhere" : "Pin everywhere", systemImage: clip.pinned ? "pin.slash" : "pin") }
                        Button { open = clip } label: { Label("Open, edit or name", systemImage: "pencil") }
                        if let url = link(clip) { Link(destination: url) { Label("Open link", systemImage: "safari") } }
                        Button(role: .destructive) { if clip.pinned { doomed = clip } else { model.delete(clip) } } label: { Label(clip.pinned ? "Unpin and delete…" : "Delete", systemImage: "trash") }
                    }
            }
        }
        .id(shelf) // Each shelf opens at its top.
        .listStyle(.plain).scrollContentBackground(.hidden).environment(\.defaultMinListRowHeight, 10)
        .scrollDismissesKeyboard(.immediately)
        .refreshable { client.networkChanged(); try? await Task.sleep(for: .milliseconds(700)) }
        .overlay { if clips.isEmpty { empty } }
        .animation(.snappy(duration: 0.25), value: clips.map(\.id))
    }
    private func link(_ clip: Clip) -> URL? {
        guard KindCache.of(clip).kind == .link else { return nil }
        let s = clip.text.trimmingCharacters(in: .whitespacesAndNewlines)
        return URL(string: s.lowercased().hasPrefix("www.") ? "https://" + s : s)
    }
    private var empty: some View {
        VStack(spacing: 10) {
            Image(systemName: search.isEmpty ? (shelf == .pinned ? "pin" : "square.on.square") : "magnifyingglass").font(.system(size: 30, weight: .light)).foregroundStyle(Look.accent)
            Text(search.isEmpty ? (shelf == .pinned ? "Nothing pinned yet" : "Nothing here yet") : "No matching clips").font(.headline).foregroundStyle(Look.text)
            Text(search.isEmpty ? (shelf == .pinned ? "Pin a clip on any device and it shows here." : "Copies from your other devices land here each time you open Clipboard.") : "Try another word, name or device.")
                .font(.subheadline).foregroundStyle(Look.second).multilineTextAlignment(.center)
        }.padding(30)
    }
    private var bottom: some View {
        VStack(spacing: 8) {
            if let toast = model.toast {
                HStack(spacing: 12) {
                    Text(toast.text).font(.subheadline.weight(.medium)).foregroundStyle(Look.text)
                    if toast.undo { Button("Undo") { model.undoDelete() }.font(.subheadline.weight(.bold)) }
                }.padding(.horizontal, 18).padding(.vertical, 11)
                    .background(Color(red: 0.30, green: 0.24, blue: 0.58), in: Capsule()).overlay(Capsule().stroke(Look.line))
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 1) {
                    Text(model.freshCopy ? "You copied something" : "Copied something here?").font(.subheadline.weight(.semibold)).foregroundStyle(Look.text)
                    Text("Paste to save and send it").font(.caption).foregroundStyle(Look.second)
                }
                Spacer(minLength: 4)
                PasteButton(supportedContentTypes: [.png, .jpeg, .heic, .tiff, .plainText, .url]) { providers in Task { @MainActor in model.paste(providers) } }
                    .buttonBorderShape(.capsule).tint(model.freshCopy ? Look.accent : Color(red: 0.42, green: 0.37, blue: 0.72))
            }.padding(.leading, 18).padding(.trailing, 10).padding(.vertical, 9)
                .background(Color(red: 0.20, green: 0.17, blue: 0.40), in: RoundedRectangle(cornerRadius: 24))
                .overlay(RoundedRectangle(cornerRadius: 24).stroke(model.freshCopy ? Look.accent.opacity(0.7) : Look.line))
                .padding(.horizontal, 16)
        }.padding(.top, 26).padding(.bottom, 6).frame(maxWidth: .infinity)
            .background(alignment: .bottom) {
                // Cards fade out behind the bar instead of showing around it.
                LinearGradient(stops: [.init(color: Look.ground.opacity(0), location: 0), .init(color: Look.ground.opacity(0.96), location: 0.4), .init(color: Look.ground, location: 1)], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea().allowsHitTesting(false)
            }
            .animation(.snappy(duration: 0.25), value: model.toast)
    }
}

/// Deleting a pin takes it off every device, so it says so and waits for a yes.
struct DeletePin: ViewModifier {
    @Binding var clip: Clip?
    var delete: (Clip) -> Void
    func body(content: Content) -> some View {
        content.alert("Unpin on every device?", isPresented: Binding(get: { clip != nil }, set: { if !$0 { clip = nil } }), presenting: clip) { pin in
            Button("Unpin and delete", role: .destructive) { clip = nil; delete(pin) }
            Button("Cancel", role: .cancel) { clip = nil }
        } message: { _ in Text("It is unpinned on all your devices and deleted from this iPhone. The others keep it in Recent.") }
    }
}

struct ClipCard: View {
    @ObservedObject var client: SyncClient
    var clip: Clip
    var copy: () -> Void
    var open: () -> Void
    private var kind: ClipKind { clip.image == nil && clip.video == nil ? KindCache.of(clip) : ClipKind() }
    var body: some View {
        Button(action: clip.video != nil && !clip.videoReady ? open : copy) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 5) {
                    if let label = clip.label { Text(label).font(.subheadline.weight(.semibold)).foregroundStyle(Look.text).lineLimit(2) }
                    content
                    HStack(spacing: 5) {
                        Image(systemName: deviceSymbol(clip.source, mine: clip.source == client.name)).font(.caption2)
                        Text(clip.source).lineLimit(1)
                        Text("·")
                        TimelineView(.periodic(from: .now, by: 30)) { Text(clipAge(clip.time, now: $0.date)) }
                    }.font(.caption).foregroundStyle(Look.second)
                }
                Spacer(minLength: 0)
                Button(action: { client.pin(clip) }) {
                    Image(systemName: clip.pinned ? "pin.fill" : "pin").font(.subheadline).foregroundStyle(clip.pinned ? Look.accent : Look.second)
                        .frame(width: 38, height: 38).contentShape(Rectangle())
                }.buttonStyle(.plain).padding(.top, -7).padding(.trailing, -9).accessibilityLabel(clip.pinned ? "Unpin" : "Pin")
            }
            .padding(.horizontal, 14).padding(.vertical, 11).frame(maxWidth: .infinity, alignment: .leading)
            .background(Look.card, in: RoundedRectangle(cornerRadius: 16))
            .overlay(alignment: .leading) { if clip.pinned { Rectangle().fill(Look.accent).frame(width: 5) } }
            .clipShape(RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(Look.line))
            .contentShape(RoundedRectangle(cornerRadius: 16))
        }.buttonStyle(CardPress()).accessibilityHint("Copies this clip").accessibilityAction(named: "Open, edit or name", open).testID("clip-" + clip.id)
    }
    @ViewBuilder private var content: some View {
        if clip.video != nil {
            Picture(url: client.stillURL(clip), symbol: clip.videoState == "receiving" ? "arrow.down.circle" : "film", height: 130)
                .overlay { if clip.videoReady { Image(systemName: "play.fill").foregroundStyle(.white).padding(13).background(.black.opacity(0.55), in: Circle()) } }
            Text(client.videoLine(clip)).font(.caption).foregroundStyle(Look.second)
        } else if let image = clip.image {
            Picture(url: client.imageURL(image), symbol: "photo", height: 130, waiting: client.pictureWaiting(clip), arrived: client.picturesArrived)
        } else {
            switch kind.kind {
            case .link:
                Text(kind.host).font(.subheadline.weight(.semibold)).foregroundStyle(Look.accent).lineLimit(1)
                Text(clip.text).font(.footnote).foregroundStyle(Look.second).lineLimit(clip.label == nil ? 2 : 1)
            case .code:
                Text(clip.text).font(.system(.footnote, design: .monospaced)).foregroundStyle(Look.text).lineLimit(clip.label == nil ? 4 : 2)
                    .padding(9).frame(maxWidth: .infinity, alignment: .leading).background(.black.opacity(0.22), in: RoundedRectangle(cornerRadius: 9))
            case .color:
                HStack(spacing: 10) {
                    RoundedRectangle(cornerRadius: 8).fill(Color(red: kind.rgba[0], green: kind.rgba[1], blue: kind.rgba[2], opacity: kind.rgba[3])).frame(width: 30, height: 30).overlay(RoundedRectangle(cornerRadius: 8).stroke(.white.opacity(0.4)))
                    Text(clip.text).font(.body).foregroundStyle(Look.text)
                }
            case .number: Text(clip.text).font(.title3.weight(.semibold).monospacedDigit()).foregroundStyle(Look.text)
            case .text: Text(clip.text.prefix(1200)).font(clip.label == nil ? .body : .footnote).foregroundStyle(clip.label == nil ? Look.text : Look.second).lineLimit(clip.label == nil ? 4 : 2)
            }
        }
    }
}
private struct CardPress: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.scaleEffect(configuration.isPressed ? 0.98 : 1).animation(.snappy(duration: 0.15), value: configuration.isPressed)
    }
}

@MainActor private enum PictureCache {
    static let images: NSCache<NSString, UIImage> = { let c = NSCache<NSString, UIImage>(); c.totalCostLimit = 40 << 20; return c }()
}
struct Picture: View {
    var url: URL?
    var symbol: String
    var height: CGFloat?
    var pixels = 900
    /// Still on its way (a catch-up shows the clip first): a spinner rather than "unavailable", and it looks again as
    /// pictures arrive.
    var waiting = false
    var arrived = 0
    @State private var image: UIImage?
    @State private var tried = false
    var body: some View {
        ZStack {
            Color.black.opacity(0.20)
            if let image { Image(uiImage: image).resizable().scaledToFit() }
            else if tried && !waiting { VStack(spacing: 5) { Image(systemName: symbol).font(.title2); if symbol == "photo" { Text("Picture unavailable").font(.caption) } }.foregroundStyle(Look.second) }
            else { ProgressView() }
        }
        .frame(maxWidth: .infinity).frame(height: height).clipShape(RoundedRectangle(cornerRadius: 10))
        .task(id: Attempt(url: url, again: waiting ? arrived : -1)) {
            guard let url else { image = nil; tried = true; return }
            let key = (url.path + "\(pixels)") as NSString
            if let cached = PictureCache.images.object(forKey: key) { image = cached; return }
            let side = pixels
            let made = await Task.detached(priority: .utility) { ImageCodec.thumbnail(url, maxPixels: side) }.value
            guard !Task.isCancelled else { return }
            if let made { let ui = UIImage(cgImage: made); PictureCache.images.setObject(ui, forKey: key, cost: made.width * made.height * 4); image = ui }
            tried = true
        }
    }
    private struct Attempt: Equatable { var url: URL?; var again: Int }
}

extension View {
    /// Lets the simulator checks tell one clip from another with the same text. Not in the build that is installed.
    @ViewBuilder func testID(_ id: String) -> some View {
        #if DEBUG
        accessibilityIdentifier(id)
        #else
        self
        #endif
    }
}
