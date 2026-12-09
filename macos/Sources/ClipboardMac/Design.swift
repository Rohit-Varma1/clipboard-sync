import SwiftUI
import AppKit

let clipboardAccent = Color(red: 0.70, green: 0.66, blue: 1.0)

struct PrimaryClipboardButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.system(size: 12, weight: .semibold))
            .foregroundStyle(Color(red: 0.12, green: 0.10, blue: 0.22))
            .padding(.vertical, 12).padding(.horizontal, 16)
            .background(clipboardAccent.opacity(configuration.isPressed ? 0.8 : 1), in: RoundedRectangle(cornerRadius: 12))
    }
}

struct GlassSurface: NSViewRepresentable {
    func makeNSView(context: Context) -> NSVisualEffectView {
        let view = NSVisualEffectView()
        view.material = .hudWindow; view.blendingMode = .behindWindow; view.state = .active
        view.appearance = NSAppearance(named: .darkAqua)
        return view
    }
    func updateNSView(_ view: NSVisualEffectView, context: Context) {}
}

struct PanelAction: View {
    var symbol: String
    var label: String
    var action: () -> Void
    @State private var hovered = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 12, weight: .medium))
                .foregroundStyle(hovered ? .white : .white.opacity(0.65))
                .frame(width: 30, height: 30)
                .background(.white.opacity(hovered ? 0.10 : 0.035), in: RoundedRectangle(cornerRadius: 10))
        }.buttonStyle(.plain).help(label).accessibilityLabel(label)
            .onHover { hovered = $0 }.animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: hovered)
    }
}

enum PinMove { case top, up, down }

struct ClipCard: View {
    var clip: Clip
    var imageURL: URL? = nil
    var stillURL: URL? = nil
    var videoLine: String = ""
    var deviceName: String
    var onCopy: () -> Void
    var onPin: () -> Void
    var onPreview: () -> Void
    var onRemove: () -> Void
    /// Set on the Pinned tab, where pins can be put in order: by dragging the card, or from its menu.
    var arrange: ((PinMove) -> Void)? = nil
    @State private var hovered = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private var link: URL? {
        guard clip.image == nil, !clip.text.contains("\n"), let url = URL(string: clip.text), ["https", "http"].contains(url.scheme ?? ""), url.host != nil else { return nil }
        return url
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 11) {
                Image(systemName: kindSymbol)
                    .font(.system(size: 12, weight: .medium)).foregroundStyle(clipboardAccent.opacity(0.8))
                    .frame(width: 27, height: 27).background(clipboardAccent.opacity(0.075), in: RoundedRectangle(cornerRadius: 8))
                    .help(arrange != nil ? "Drag to rearrange your pins on every device" : "")
                Button(action: onCopy) { preview }
                .buttonStyle(.plain).help("Copy this clip").accessibilityLabel(copyLabel)
                Button(action: onPin) {
                    Image(systemName: clip.pinned ? "pin.fill" : "pin").font(.system(size: 12))
                        .foregroundStyle(clip.pinned ? clipboardAccent : .white.opacity(hovered ? 0.65 : 0.35))
                        .frame(width: 24, height: 27)
                }.buttonStyle(.plain).help(clip.pinned ? "Unpin across devices" : "Pin across devices")
                    .accessibilityLabel(clip.pinned ? "Unpin clip" : "Pin clip")
            }
            HStack(spacing: 5) {
                Image(systemName: clip.source == deviceName ? "laptopcomputer" : "iphone").font(.system(size: 9))
                Text(clip.source).font(.system(size: 10, weight: .medium)).lineLimit(1)
                Text("·").foregroundStyle(.white.opacity(0.2))
                TimelineView(.periodic(from: .now, by: 60)) { context in
                    Text(age(now: context.date)).font(.system(size: 10)).lineLimit(1)
                }
                Spacer(minLength: 4)
                Button(action: onPreview) { Image(systemName: "arrow.up.left.and.arrow.down.right").font(.system(size: 10)).frame(width: 22, height: 22) }
                    .help("Preview, edit or name").accessibilityLabel("Preview, edit or name clip")
                Button(action: onCopy) {
                    HStack(spacing: 4) { Image(systemName: "doc.on.doc"); Text("Copy") }.font(.system(size: 10, weight: .medium))
                        .padding(.horizontal, 8).padding(.vertical, 5)
                        .background(.white.opacity(hovered ? 0.075 : 0.025), in: Capsule())
                }.help("Copy this clip").accessibilityLabel("Copy clip")
            }.foregroundStyle(.white.opacity(0.54)).buttonStyle(.plain)
        }.padding(14)
            .background(.white.opacity(hovered ? 0.065 : 0.035), in: RoundedRectangle(cornerRadius: 15))
            .overlay(RoundedRectangle(cornerRadius: 15).stroke(clip.pinned ? clipboardAccent.opacity(0.25) : .white.opacity(hovered ? 0.105 : 0.055), lineWidth: 1))
            .onHover { hovered = $0 }.animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: hovered)
            .contextMenu {
                Button("Copy", action: onCopy)
                Button(clip.pinned ? "Unpin across devices" : "Pin across devices", action: onPin)
                Button(clip.label == nil ? "Preview, edit or name…" : "Preview, edit or rename…", action: onPreview)
                if !clip.pinned { Button("Remove from Mac history", role: .destructive, action: onRemove) }
                if let arrange {
                    Divider()
                    Button("Move to top") { arrange(.top) }
                    Button("Move up") { arrange(.up) }
                    Button("Move down") { arrange(.down) }
                }
            }
            .accessibilityActions {
                if let arrange {
                    Button("Move pin up") { arrange(.up) }
                    Button("Move pin down") { arrange(.down) }
                }
            }
    }
    // The card's parts, each its own property: as one expression the compiler gave up on it ("unable to type-check
    // this expression in reasonable time", Xcode 27.2, 2026-12-03).
    private var kindSymbol: String {
        if arrange != nil && hovered { return "line.3.horizontal" }
        if clip.video != nil { return "play.rectangle" }
        if clip.image != nil { return "photo" }
        return link == nil ? "text.alignleft" : "link"
    }
    private var copyLabel: String {
        if let label = clip.label { return "Copy: " + label }
        if clip.video != nil { return "Copy screen recording from " + clip.source }
        return clip.image == nil ? "Copy: " + String(clip.text.prefix(80)) : "Copy image from " + clip.source
    }
    private var preview: some View {
        VStack(alignment: .leading, spacing: 5) {
            if let label = clip.label { Text(label).font(.system(size: 13, weight: .semibold)).lineLimit(1).foregroundStyle(.white) }
            if let link { Text(link.host ?? "Link").font(.system(size: 10, weight: .medium)).foregroundStyle(clipboardAccent) }
            if clip.video != nil { recording }
            else if let image = clip.image, let url = imageURL { picture(image, url) }
            else { words }
        }.padding(.top, 3).contentShape(Rectangle())
    }
    @ViewBuilder private var recording: some View {
        ZStack {
            if let stillURL { ImageThumbnail(url: stillURL, maxPixels: 640) }
            else { Image(systemName: clip.videoState == "receiving" ? "arrow.down.circle" : "film").font(.system(size: 26)).foregroundStyle(.white.opacity(0.35)) }
            if clip.videoReady { Image(systemName: "play.fill").font(.system(size: 16)).foregroundStyle(.white).frame(width: 40, height: 40).background(.black.opacity(0.55), in: Circle()) }
        }.frame(maxWidth: .infinity).frame(height: 144)
            .background(.black.opacity(0.15), in: RoundedRectangle(cornerRadius: 9)).clipShape(RoundedRectangle(cornerRadius: 9))
        Text(videoLine).font(.system(size: 10)).foregroundStyle(.white.opacity(0.55))
    }
    @ViewBuilder private func picture(_ image: ImageInfo, _ url: URL) -> some View {
        ImageThumbnail(url: url, maxPixels: 640).frame(maxWidth: .infinity).frame(height: 144)
            .background(.black.opacity(0.15), in: RoundedRectangle(cornerRadius: 9)).clipShape(RoundedRectangle(cornerRadius: 9))
        Text("\(image.width) × \(image.height)  ·  \(ByteCountFormatter.string(fromByteCount: Int64(image.size), countStyle: .file))")
            .font(.system(size: 10)).foregroundStyle(.white.opacity(0.48))
    }
    private var words: some View {
        Text(clip.text).font(.system(size: clip.label == nil ? 13 : 12)).lineSpacing(3).lineLimit(clip.label == nil ? 4 : 2).foregroundStyle(.white.opacity(clip.label == nil ? 0.9 : 0.6))
            .frame(maxWidth: .infinity, alignment: .leading)
    }
    private func age(now: Date) -> String {
        let seconds = max(0, Int(now.timeIntervalSince1970 - Double(clip.time) / 1000))
        if seconds < 60 { return "Just now" }
        if seconds < 3600 { return "\(seconds / 60)m ago" }
        if seconds < 86400 { return "\(seconds / 3600)h ago" }
        return "\(seconds / 86400)d ago"
    }
}

@MainActor private enum ThumbnailCache {
    static let images: NSCache<NSString, NSImage> = { let cache = NSCache<NSString, NSImage>(); cache.totalCostLimit = 16 * 1024 * 1024; return cache }()
}
struct ImageThumbnail: View {
    var url: URL
    var maxPixels: Int
    @State private var image: NSImage?
    @State private var loading = true
    var body: some View {
        Group {
            if let image { Image(nsImage: image).resizable().scaledToFit() }
            else if loading { ProgressView().controlSize(.small) }
            else { VStack(spacing: 8) { Image(systemName: "photo").font(.title2); Text("Image unavailable").font(.caption) }.foregroundStyle(.secondary) }
        }
        .task(id: url.path + String(maxPixels)) {
            loading = true
            let key = (url.path + String(maxPixels)) as NSString
            if let cached = ThumbnailCache.images.object(forKey: key) { image = cached; loading = false; return }
            let picture = await Task.detached(priority: .utility) { ImageCodec.thumbnail(url, maxPixels: maxPixels) }.value
            guard !Task.isCancelled else { return }
            if let picture {
                let result = NSImage(cgImage: picture, size: .zero)
                ThumbnailCache.images.setObject(result, forKey: key, cost: picture.width * picture.height * 4); image = result
            }
            loading = false
        }
        .onDisappear { image = nil }
    }
}
