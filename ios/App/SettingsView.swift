import SwiftUI
import CoreImage.CIFilterBuiltins

struct SettingsView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var client: SyncClient
    @State private var invitation: String?
    @State private var inviting = false
    @State private var copied = false
    @State private var pending: (message: String, apply: () -> Void)?
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            Form {
                Group {
                Section {
                    Toggle("Sync with my devices", isOn: Binding(get: { client.state.enabled }, set: { client.options(enabled: $0) }))
                    Picker("Send and receive", selection: Binding(get: { client.state.pinsOnly }, set: { client.options(pinsOnly: $0) })) { Text("All copies and pins").tag(false); Text("Pins only").tag(true) }
                } header: { Text("Sync").foregroundStyle(Look.second) } footer: { Text(client.state.pinsOnly ? "Copies stay on each device. Pins are shared." : "Copies and pins from your devices arrive whenever Clipboard is open, and everything missed catches up.").foregroundStyle(Look.second) }
                Section("Devices · \(client.peers.count)") {
                    ForEach(client.peers) { peer in
                        HStack { Label(peer.name, systemImage: deviceSymbol(peer.name, mine: peer.id == client.identity?.id)); Spacer(); if peer.id == client.identity?.id { Text("This iPhone").foregroundStyle(Look.second) } }
                    }
                    if let invitation {
                        VStack(spacing: 12) {
                            if let image = qr(invitation) { Image(uiImage: image).interpolation(.none).resizable().scaledToFit().frame(maxWidth: 220).padding(10).background(.white, in: RoundedRectangle(cornerRadius: 12)) }
                            Text("Scan it on the new device. It works once, for 10 minutes. Keep it private.").font(.footnote).foregroundStyle(Look.second).multilineTextAlignment(.center)
                            HStack { Button(copied ? "Copied" : "Copy code") { client.copyInvitation(invitation); model.markSeen(); copied = true }; Spacer(); Button("Close") { self.invitation = nil } }.buttonStyle(.borderless)
                        }.frame(maxWidth: .infinity).padding(.vertical, 6)
                    } else {
                        Button { inviting = true; Task { invitation = await client.invite(); inviting = false; copied = false } } label: { Label(inviting ? "Making a code…" : "Add a device", systemImage: "plus") }.disabled(inviting)
                    }
                }
                Section {
                    Toggle("Save what I copied when I open Clipboard", isOn: $model.autoSave)
                } header: { Text("Copying on this iPhone").foregroundStyle(Look.second) } footer: { Text("iOS asks before an app reads the clipboard. To stop the question: Settings → Apps → Clipboard → Paste from Other Apps → Allow.").foregroundStyle(Look.second) }
                Section("Without opening Clipboard") {
                    NavigationLink("Clipboard keyboard") { Guide(title: "Clipboard keyboard", steps: ["Open Settings → General → Keyboard → Keyboards → Add New Keyboard, and choose Clipboard.", "Tap Clipboard in that list and turn on Allow Full Access. It lets the keyboard fetch new clips from your devices; what you type is never read or sent.", "In any app, hold the globe key and choose Clipboard. Tap a clip and it is typed at the cursor."]) }
                    NavigationLink("Share button") { Guide(title: "Share button", steps: ["Select text, or open a photo or page, and tap Share.", "Choose Clipboard. If it isn't in the row of apps, tap More and add it.", "It is saved here and sent to your devices straight away."]) }
                    NavigationLink("Back Tap: send what I copied") { Guide(title: "Back Tap", steps: ["Open Shortcuts and tap +. Add the action Get Clipboard.", "Add the action Send to my devices (under Clipboard) and give it the Clipboard from step 1. Name it Send copy.", "Open Settings → Accessibility → Touch → Back Tap → Double Tap, and choose Send copy.", "Now copy something anywhere and double-tap the back of the iPhone. The first time, allow it."]) }
                }
                Section {
                    Toggle("Recordings on mobile data", isOn: $model.recordingsOnMobileData)
                    Picker("Keep unpinned clips", selection: Binding(get: { client.state.keepDays ?? 0 }, set: keep)) { ForEach(HistoryLimits.keepDays, id: \.days) { Text($0.label).tag($0.days) } }
                    Picker("Picture storage", selection: Binding(get: { client.state.imageMB ?? HistoryLimits.defaultImageMB }, set: pictures)) { ForEach(HistoryLimits.imageMB, id: \.mb) { Text($0.label).tag($0.mb) } }
                } header: { Text("Storage").foregroundStyle(Look.second) } footer: { Text("Pins are always kept, and up to 500 recent clips. Recordings leave after 3 days unless pinned. Text over 24 KB and pictures over 8 MB don't sync.").foregroundStyle(Look.second) }
                Section { LabeledContent("Version", value: (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "") + (SharedPlace.group == nil ? " · no keyboard or Share in this install" : "")) }
                }.listRowBackground(Look.card).foregroundStyle(Look.text)
            }
            .scrollContentBackground(.hidden).background(Ground())
            .navigationTitle("Settings").navigationBarTitleDisplayMode(.inline).toolbarBackground(.hidden, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .alert("Delete older clips?", isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } })) {
                Button("Delete", role: .destructive) { pending?.apply(); pending = nil }
                Button("Cancel", role: .cancel) { pending = nil }
            } message: { Text(pending?.message ?? "") }
            .alert("Clipboard", isPresented: Binding(get: { client.notice != nil }, set: { if !$0 { client.notice = nil } })) { Button("OK", role: .cancel) { client.notice = nil } } message: { Text(client.notice ?? "") }
        }.preferredColorScheme(.dark)
    }
    private func keep(_ days: Int) {
        let now = client.state.keepDays ?? 0; guard days != now else { return }
        guard HistoryLimits.shorter(now, days) else { client.history(keepDays: days); return }
        let label = HistoryLimits.keepDays.first { $0.days == days }?.label.lowercased() ?? ""
        pending = ("Unpinned clips older than \(label) will be deleted from this iPhone. Pins stay.", { client.history(keepDays: days) })
    }
    private func pictures(_ mb: Int) {
        let now = client.state.imageMB ?? HistoryLimits.defaultImageMB; guard mb != now else { return }
        guard mb < now else { client.history(imageMB: mb); return }
        pending = ("The oldest unpinned pictures beyond \(mb) MB will be deleted from this iPhone. Pinned pictures stay.", { client.history(imageMB: mb) })
    }
    private func qr(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator(); filter.message = Data(text.utf8); filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 5, y: 5)), let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}
private struct Guide: View {
    var title: String; var steps: [String]
    var body: some View {
        List { ForEach(Array(steps.enumerated()), id: \.offset) { i, step in HStack(alignment: .firstTextBaseline, spacing: 12) { Text("\(i + 1)").font(.headline).foregroundStyle(Look.accent); Text(step) } }.listRowBackground(Look.card) }
            .scrollContentBackground(.hidden).background(Ground()).navigationTitle(title).navigationBarTitleDisplayMode(.inline)
    }
}
