import SwiftUI

/// Preview of one clip: name it, and read, edit or select its text. The saved original never changes;
/// copying edited text adds it as a new clip. The panel saves `name` when the sheet closes, however it closes.
struct ClipPreview: View {
    @ObservedObject var client: SyncClient
    var clip: Clip
    var close: () -> Void
    var copied: () -> Void
    @Binding var name: String
    @State private var draft = ""
    @State private var selection: TextSelection?
    @State private var hint: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Clip preview").font(.title3.weight(.semibold))
                    Text("From \(clip.source)").font(.caption).foregroundStyle(.secondary)
                }
                Spacer(); Button("Done", action: close).keyboardShortcut(.cancelAction)
            }
            TextField(clip.label == nil ? "Name this clip · pins it" : "Name", text: $name)
                .textFieldStyle(.plain).font(.system(size: 13, weight: .medium))
                .padding(.horizontal, 12).padding(.vertical, 9)
                .background(.white.opacity(0.04), in: RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(.white.opacity(0.07), lineWidth: 1))
                .onChange(of: name) { _, typed in if typed.count > 60 { name = String(typed.prefix(60)) } }
                .onSubmit(close)
                .accessibilityLabel("Clip name")
            if clip.video != nil {
                ZStack {
                    if let still = client.stillURL(clip) { ImageThumbnail(url: still, maxPixels: 1600) }
                    else { Image(systemName: "film").font(.system(size: 34)).foregroundStyle(.secondary) }
                }.frame(maxWidth: .infinity, maxHeight: .infinity).background(.black.opacity(0.16), in: RoundedRectangle(cornerRadius: 12))
                Text(client.videoLine(clip) + (clip.videoReady ? "  ·  Saved in Movies/Clipboard for 3 days, or for good if pinned" : "")).font(.caption).foregroundStyle(.secondary)
                HStack(spacing: 8) {
                    Button { if client.copy(clip) { copied() } } label: {
                        Label("Copy recording", systemImage: "doc.on.doc").frame(maxWidth: .infinity)
                    }.buttonStyle(PrimaryClipboardButton()).disabled(!clip.videoReady)
                    Button { if let url = client.movieURL(clip) { NSWorkspace.shared.activateFileViewerSelecting([url]) } } label: {
                        Text("Show in Finder").frame(maxWidth: .infinity).font(.system(size: 12, weight: .semibold))
                            .padding(.vertical, 12).background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 12))
                    }.buttonStyle(.plain).disabled(!clip.videoReady)
                }
            } else if let image = clip.image {
                ImageThumbnail(url: client.imageURL(image), maxPixels: 1600).frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(.black.opacity(0.16), in: RoundedRectangle(cornerRadius: 12))
                Text("\(image.width) × \(image.height)  ·  Original quality").font(.caption).foregroundStyle(.secondary)
                Button { if client.copy(clip) { copied() } } label: {
                    Label("Copy image", systemImage: "doc.on.doc").frame(maxWidth: .infinity)
                }.buttonStyle(PrimaryClipboardButton())
            } else {
                TextEditor(text: $draft, selection: $selection)
                    .font(.system(size: 13)).scrollContentBackground(.hidden).padding(8)
                    .background(.white.opacity(0.04), in: RoundedRectangle(cornerRadius: 10))
                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(.white.opacity(0.07), lineWidth: 1))
                    .accessibilityLabel("Clip text")
                Text(hint ?? "Edit or select text. Your original stays saved.").font(.caption).foregroundStyle(.secondary)
                HStack(spacing: 8) {
                    Button { if client.copyText(draft) { copied() } } label: {
                        Label("Copy all", systemImage: "doc.on.doc").frame(maxWidth: .infinity)
                    }.buttonStyle(PrimaryClipboardButton())
                    Button {
                        guard let part = selectedText() else { hint = "Select some text first."; return }
                        if client.copyText(part) { copied() }
                    } label: {
                        Text("Copy selection").frame(maxWidth: .infinity).font(.system(size: 12, weight: .semibold))
                            .padding(.vertical, 12).background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 12))
                    }.buttonStyle(.plain)
                }
            }
        }
        .padding(24).frame(width: 470, height: 460).preferredColorScheme(.dark).tint(clipboardAccent)
        .onAppear { draft = clip.text }
    }

    private func selectedText() -> String? {
        guard case .selection(let range) = selection?.indices, !range.isEmpty,
              range.lowerBound >= draft.startIndex, range.upperBound <= draft.endIndex else { return nil }
        return String(draft[range])
    }
}
