import SwiftUI
import AVKit

/// One clip: read it, name it, edit or select part of it, share it. The saved original never changes; copying edited
/// text makes a new clip. The name is saved however the sheet closes.
struct ClipView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var client: SyncClient
    var clip: Clip
    @State private var name = ""
    @State private var draft = ""
    @State private var selection: TextSelection?
    @State private var removed = false
    @State private var doomed: Clip?
    @Environment(\.dismiss) private var dismiss
    private var now: Clip { client.state.clips.first { $0.id == clip.id } ?? clip }
    var body: some View {
        NavigationStack {
            VStack(spacing: 12) {
                TextField(clip.label == nil ? "Name this clip (pins it)" : "Name", text: $name).submitLabel(.done)
                    .padding(13).background(Look.card, in: RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).stroke(Look.line))
                    .onChange(of: name) { _, typed in if typed.count > 60 { name = String(typed.prefix(60)) } }.accessibilityLabel("Clip name")
                if clip.video != nil {
                    if now.videoReady, let url = client.movieURL(now) {
                        VideoPlayer(player: AVPlayer(url: url)).clipShape(RoundedRectangle(cornerRadius: 12))
                    } else { Picture(url: client.stillURL(now), symbol: "film", height: nil) }
                    Text(now.videoReady ? client.videoLine(now) + " · kept 3 days unless pinned" : client.videoNote(now)).font(.footnote).foregroundStyle(Look.second)
                    if !now.videoReady, now.videoState == "receiving" { Text("Recordings download on Wi-Fi while Clipboard is open.").font(.footnote).foregroundStyle(Look.second) }
                } else if let image = clip.image {
                    Picture(url: client.imageURL(image), symbol: "photo", height: nil, pixels: 2000, waiting: client.pictureWaiting(now), arrived: client.picturesArrived)
                    Text("\(image.width) × \(image.height) · original quality").font(.footnote).foregroundStyle(Look.second)
                } else {
                    TextEditor(text: $draft, selection: $selection).font(KindCache.of(clip).kind == .code ? .system(.body, design: .monospaced) : .body)
                        .scrollContentBackground(.hidden).padding(8).autocorrectionDisabled()
                        .background(Look.card, in: RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).stroke(Look.line))
                        .accessibilityLabel("Clip text")
                }
                HStack(spacing: 10) {
                    if clip.image == nil, clip.video == nil, let part = selected {
                        Button { if model.copyText(part) { dismiss() } } label: { Text("Copy selection").frame(maxWidth: .infinity) }.buttonStyle(Solid())
                    } else {
                        Button { clip.image == nil && clip.video == nil && draft != clip.text ? (model.copyText(draft) ? dismiss() : ()) : { model.copy(now); dismiss() }() } label: {
                            Label(clip.image == nil && clip.video == nil && draft != clip.text ? "Copy edited" : "Copy", systemImage: "doc.on.doc").frame(maxWidth: .infinity)
                        }.buttonStyle(Solid()).disabled(clip.video != nil && !now.videoReady)
                    }
                    share
                    Button { client.pin(now) } label: { Image(systemName: now.pinned ? "pin.fill" : "pin") }.buttonStyle(Soft()).accessibilityLabel(now.pinned ? "Unpin" : "Pin")
                    Button(role: .destructive) { if now.pinned { doomed = now } else { drop(now) } } label: { Image(systemName: "trash") }.buttonStyle(Soft()).accessibilityLabel("Delete")
                }
            }
            .padding(16).background(Ground())
            .navigationTitle("From \(clip.source)").navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .preferredColorScheme(.dark)
        .modifier(DeletePin(clip: $doomed) { drop($0) })
        .onAppear { draft = clip.text; name = clip.label ?? "" }
        .onDisappear { if !removed, name != (clip.label ?? "") { client.rename(clip, to: name) } }
    }
    private func drop(_ clip: Clip) { removed = true; model.delete(clip); dismiss() }
    @ViewBuilder private var share: some View {
        if clip.video != nil { if now.videoReady, let url = client.movieURL(now) { ShareLink(item: url) { Image(systemName: "square.and.arrow.up") }.buttonStyle(Soft()) } }
        else if let image = clip.image { ShareLink(item: client.imageURL(image)) { Image(systemName: "square.and.arrow.up") }.buttonStyle(Soft()) }
        else { ShareLink(item: draft) { Image(systemName: "square.and.arrow.up") }.buttonStyle(Soft()) }
    }
    private var selected: String? {
        guard case .selection(let range) = selection?.indices, !range.isEmpty, range.lowerBound >= draft.startIndex, range.upperBound <= draft.endIndex else { return nil }
        return String(draft[range])
    }
}
struct Solid: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.body.weight(.semibold)).foregroundStyle(Look.onAccent).padding(.vertical, 13).padding(.horizontal, 14)
            .background(Look.accent.opacity(configuration.isPressed ? 0.8 : enabled ? 1 : 0.45), in: RoundedRectangle(cornerRadius: 14))
    }
}
struct Soft: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.body.weight(.semibold)).foregroundStyle(Look.text).frame(minWidth: 22, minHeight: 22).padding(13)
            .background(Color.white.opacity(configuration.isPressed ? 0.2 : 0.12), in: RoundedRectangle(cornerRadius: 14))
    }
}
