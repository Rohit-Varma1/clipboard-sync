import SwiftUI
import AppKit
import CoreImage.CIFilterBuiltins
import ServiceManagement
import UniformTypeIdentifiers

private let accent = clipboardAccent

private struct PendingLimit: Identifiable {
    let id = UUID(); let message: String; let apply: () -> Void
}

/// Rearranging pins by dragging: as a dragged pin passes over another, it takes that pin's place; the drop shares the
/// new order. Only drags that started on one of our pins count.
private struct PinDrop: DropDelegate {
    let target: String
    let dragged: () -> String?
    let move: (String, String) -> Void
    let finish: () -> Void
    func validateDrop(info: DropInfo) -> Bool { dragged() != nil }
    func dropEntered(info: DropInfo) { if let id = dragged(), id != target { move(id, target) } }
    func dropUpdated(info: DropInfo) -> DropProposal? { DropProposal(operation: dragged() == nil ? .forbidden : .move) }
    func performDrop(info: DropInfo) -> Bool { finish(); return true }
}

struct PanelView: View {
    @ObservedObject var client: SyncClient
    var dismiss: () -> Void
    @State private var search = ""
    @State private var pinned = false
    @State private var settings = false
    @State private var preview: Clip?
    @State private var previewed: Clip?
    @State private var previewName = ""
    @State private var code = ""
    @State private var deviceName = "MacBook"
    @State private var invitation: String?
    @State private var inviting = false
    @State private var copiedInvite = false
    @State private var login = SMAppService.mainApp.status == .enabled
    @State private var pendingLimit: PendingLimit?
    @State private var dragged: String?
    @State private var dragStarted = Date.distantPast
    /// Clear unpinned, while its Undo is offered.
    @StateObject var pending = PendingClear()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// All clips newest first; the Pinned tab lists pins in their arranged order, the same on every device.
    private var clips: [Clip] {
        let shown = client.state.clips.filter { !pending.hides($0) && (!pinned || $0.pinned) && (search.isEmpty || $0.text.localizedCaseInsensitiveContains(search) || $0.source.localizedCaseInsensitiveContains(search) || ($0.label?.localizedCaseInsensitiveContains(search) ?? false) || $0.image != nil && "image screenshot photo".localizedCaseInsensitiveContains(search) || $0.video != nil && "video recording screen".localizedCaseInsensitiveContains(search)) }
        return pinned ? StoreState.inPinOrder(shown) : shown
    }
    /// Pins can be dragged into order on the Pinned tab while every pin is shown (no search).
    private var arranging: Bool { pinned && search.isEmpty && clips.count > 1 }
    /// The pin being dragged, if a drag of ours is under way (a drag that ended outside the window leaves no trace).
    private var draggedPin: String? { dragged.flatMap { Date().timeIntervalSince(dragStarted) < 60 ? $0 : nil } }
    private func movePin(_ id: String, onto target: String) {
        guard let to = clips.firstIndex(where: { $0.id == target }) else { return }
        client.mouseHeld = { NSEvent.pressedMouseButtons & 1 != 0 }
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.18)) { client.movePin(id, to: to) }
    }
    private func finishDrag() { if dragged != nil { dragged = nil; client.rearranged() } }
    private func arrange(_ clip: Clip, _ move: PinMove) {
        guard let from = clips.firstIndex(where: { $0.id == clip.id }) else { return }
        let to = move == .top ? 0 : move == .up ? max(0, from - 1) : min(clips.count - 1, from + 1)
        guard to != from else { return }
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.18)) { client.movePin(clip.id, to: to, share: true) }
    }
    private func drop(_ target: String) -> PinDrop {
        PinDrop(target: target, dragged: { draggedPin }, move: { movePin($0, onto: $1) }, finish: finishDrag)
    }
    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 11) {
                Image(systemName: "doc.on.clipboard").font(.system(size: 23, weight: .medium)).foregroundStyle(accent)
                    .frame(width: 44, height: 44)
                    .background(LinearGradient(colors: [accent.opacity(0.20), accent.opacity(0.06)], startPoint: .topLeading, endPoint: .bottomTrailing), in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(accent.opacity(0.14), lineWidth: 1))
                VStack(alignment: .leading, spacing: 4) {
                    Text("Clipboard").font(.system(size: 22, weight: .semibold, design: .rounded))
                    HStack(spacing: 5) {
                        Circle().fill(client.connected ? Color.green.opacity(0.85) : Color.secondary).frame(width: 5, height: 5)
                        Text(client.status).font(.system(size: 10)).foregroundStyle(.white.opacity(0.52)).lineLimit(1)
                    }
                }
                Spacer()
                HStack(spacing: 5) {
                    if client.configured {
                        PanelAction(symbol: client.state.enabled ? "pause" : "play.fill", label: client.state.enabled ? "Pause sync" : "Resume sync") { client.options(enabled: !client.state.enabled) }
                    }
                    PanelAction(symbol: "slider.horizontal.3", label: "Settings") { settings.toggle() }
                    PanelAction(symbol: "xmark", label: "Close panel", action: dismiss)
                }
            }.padding(.horizontal, 22).padding(.top, 23).padding(.bottom, 20)
            if client.needsPairing {
                noticeRow("This Mac's pairing was reset.", button: "Join again") { client.pairAgain() }
            }
            if let note = client.clipboardNote, client.configured {
                noticeRow(note, button: "Allow access") { client.requestClipboardAccess() }
            }
            if !client.configured { onboarding }
            else {
                HStack(spacing: 6) {
                    ForEach(client.peers.prefix(3)) { peer in
                        HStack(spacing: 5) {
                            Image(systemName: peer.id == client.identity?.id ? "laptopcomputer" : "iphone")
                            Text(peer.id == client.identity?.id ? "This Mac" : peer.name).lineLimit(1)
                        }.font(.system(size: 10, weight: .medium)).foregroundStyle(.white.opacity(0.57))
                            .padding(.horizontal, 9).padding(.vertical, 6)
                            .background(.white.opacity(0.035), in: Capsule())
                    }
                    if client.peers.count > 3 { Text("+\(client.peers.count - 3)").font(.caption).foregroundStyle(.secondary) }
                    Spacer(minLength: 0)
                    Button("Devices") { settings = true }.font(.system(size: 10, weight: .medium)).buttonStyle(.plain).foregroundStyle(accent)
                }.padding(.horizontal, 22).padding(.bottom, 17)
                HStack {
                    Image(systemName: "magnifyingglass").font(.system(size: 13)).foregroundStyle(.white.opacity(0.35))
                    TextField("Search your clipboard", text: $search).textFieldStyle(.plain)
                        .accessibilityLabel("Search clipboard")
                    if !search.isEmpty { Button { search = "" } label: { Image(systemName: "xmark.circle.fill") }.buttonStyle(.plain) }
                }.padding(12).background(.black.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(.white.opacity(0.06), lineWidth: 1)).padding(.horizontal, 22)
                HStack(spacing: 6) {
                    filter("All", selected: !pinned) { pinned = false; dragged = nil }
                    filter("Pinned", selected: pinned) { pinned = true; dragged = nil }
                    if !pinned, pending.unpinnedCount(client) > 0 { clearMenu }
                    Spacer()
                    Text((arranging ? "Drag to arrange · " : "") + "\(clips.count) \(clips.count == 1 ? "item" : "items")").font(.caption).foregroundStyle(.secondary)
                }.padding(.horizontal, 22).padding(.vertical, 13)
                if clips.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: pinned ? "pin" : "square.on.square").font(.system(size: 28, weight: .light)).foregroundStyle(accent.opacity(0.8))
                            .frame(width: 72, height: 72).background(accent.opacity(0.07), in: RoundedRectangle(cornerRadius: 23))
                        Text(search.isEmpty ? (pinned ? "Keep the good stuff" : "Your next copy starts here") : "No matching clips").font(.headline)
                        Text(search.isEmpty ? (pinned ? "Pin a clip to keep it across your devices." : "Copy text or an image on any paired device.\nIt will appear here, ready to paste.") : "Try another word or device name.")
                            .foregroundStyle(.secondary).font(.callout).multilineTextAlignment(.center)
                    }.frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    ScrollView {
                        LazyVStack(spacing: 10) {
                            ForEach(clips) { clip in
                                if arranging {
                                    clipRow(clip)
                                        .onDrag { dragged = clip.id; dragStarted = Date(); return NSItemProvider(object: clip.id as NSString) }
                                        .onDrop(of: [.text], delegate: drop(clip.id))
                                } else { clipRow(clip) }
                            }
                        }.padding(.horizontal, 22).padding(.bottom, 16)
                    }
                    // A drop between cards still ends the drag and shares the order.
                    .onDrop(of: [.text], delegate: drop(""))
                }
                if !pending.ids.isEmpty { undoRow }
                Divider().opacity(0.3)
                HStack(spacing: 6) {
                    Image(systemName: "lock.shield").foregroundStyle(accent.opacity(0.8))
                    Text(client.state.pinsOnly ? "Only pins sync" : "Encrypted across your devices")
                    Spacer()
                    Text(client.state.pinsOnly ? "Pin to share" : "Copy → paste anywhere")
                }.font(.system(size: 10)).foregroundStyle(.white.opacity(0.52)).padding(.horizontal, 22).padding(.vertical, 14)
            }
        }
        .background {
            ZStack(alignment: .topLeading) {
                GlassSurface()
                Color(red: 0.045, green: 0.045, blue: 0.065).opacity(0.75)
                LinearGradient(colors: [accent.opacity(0.105), .clear], startPoint: .top, endPoint: .bottom).frame(height: 280)
            }
        }
        .preferredColorScheme(.dark).tint(accent)
        .frame(minWidth: 420, minHeight: 500)
        .ignoresSafeArea(.container, edges: .top)
        .sheet(isPresented: $settings) { settingsView }
        // onDismiss runs however the sheet closes (Done, Return, Escape, a copy), so the name is always saved.
        .sheet(item: $preview, onDismiss: { if let clip = previewed { previewed = nil; client.rename(clip, to: previewName) } }) { clip in
            ClipPreview(client: client, clip: clip, close: { preview = nil }, copied: { preview = nil; dismiss() }, name: $previewName)
        }
        .alert("Clipboard", isPresented: Binding(get: { client.notice != nil }, set: { if !$0 { client.notice = nil } })) {
            Button("OK", role: .cancel) { client.notice = nil }
        } message: { Text(client.notice ?? "") }
    }
    private func filter(_ title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { Text(title).font(.system(size: 12, weight: .medium)).padding(.horizontal, 14).padding(.vertical, 6)
                .background(selected ? accent.opacity(0.18) : .clear, in: Capsule()).foregroundStyle(selected ? accent : .secondary) }.buttonStyle(.plain)
    }
    /// As on Android: every unpinned clip on this Mac, whatever the search; the menu is the second look and Undo the third.
    private var clearMenu: some View {
        Menu {
            Button(role: .destructive) { withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) { _ = pending.clear(client) } } label: {
                Label("Clear unpinned on this Mac · \(pending.unpinnedCount(client))", systemImage: "trash")
            }
        } label: { Image(systemName: "ellipsis").font(.system(size: 12, weight: .semibold)).frame(width: 26, height: 22) }
            .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().foregroundStyle(.secondary)
            .help("More").accessibilityLabel("More")
    }
    private var undoRow: some View {
        HStack(spacing: 12) {
            Image(systemName: "trash").foregroundStyle(accent.opacity(0.8))
            Text(pending.ids.count == 1 ? "1 clip cleared from this Mac" : "\(pending.ids.count) clips cleared from this Mac").font(.system(size: 12, weight: .medium))
            Spacer()
            Button("Undo") { withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) { pending.undo() } }
                .font(.system(size: 12, weight: .semibold)).buttonStyle(.plain).foregroundStyle(accent).keyboardShortcut("z", modifiers: .command)
        }.padding(.horizontal, 14).padding(.vertical, 10).background(accent.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(accent.opacity(0.18), lineWidth: 1))
            .padding(.horizontal, 22).padding(.bottom, 12)
            .transition(.move(edge: .bottom).combined(with: .opacity))
    }
    private func noticeRow(_ text: String, button: String, action: @escaping () -> Void) -> some View {
        HStack(spacing: 10) { Text(text).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true); Spacer(); Button(button, action: action).font(.caption) }
            .padding(12).background(accent.opacity(0.08), in: RoundedRectangle(cornerRadius: 10)).padding(.horizontal, 22).padding(.bottom, 13)
    }
    private var onboarding: some View {
        VStack(alignment: .leading, spacing: 18) {
            Spacer(minLength: 12)
            Image(systemName: "macbook.and.iphone").font(.system(size: 44, weight: .light)).foregroundStyle(accent)
            Text("One clipboard.\nAll your devices.").font(.system(size: 29, weight: .semibold, design: .rounded)).lineSpacing(3)
            Text("On a paired phone, open Clipboard → Device sync → Add a device. Paste its pairing code below.").foregroundStyle(.secondary).lineSpacing(3)
            VStack(alignment: .leading, spacing: 8) {
                TextField("This Mac's name", text: $deviceName).textFieldStyle(.roundedBorder).accessibilityLabel("Device name")
                SecureField("Paste pairing code", text: $code).textFieldStyle(.roundedBorder).accessibilityLabel("Pairing code")
                Button { Task { await client.join(code: code, name: deviceName); if client.configured { code = "" } } } label: {
                    HStack { if client.joining { ProgressView().controlSize(.small) }; Text(client.joining ? "Joining…" : "Join my devices").frame(maxWidth: .infinity) }
                }.buttonStyle(PrimaryClipboardButton()).opacity(code.isEmpty || client.joining ? 0.45 : 1).disabled(code.isEmpty || client.joining)
            }
            Text("Pair once. Text, images and pins travel with you.\nContent is encrypted before it leaves your Mac.").font(.caption).foregroundStyle(.tertiary).lineSpacing(3)
            Spacer()
        }.padding(.horizontal, 30).padding(.bottom, 26)
    }
    private func clipRow(_ clip: Clip) -> some View {
        ClipCard(clip: clip, imageURL: clip.image.map { client.imageURL($0) }, stillURL: client.stillURL(clip), videoLine: client.videoLine(clip), deviceName: client.name,
                 onCopy: { if client.copy(clip) { dismiss() } }, onPin: { client.pin(clip) },
                 onPreview: { previewed = clip; previewName = clip.label ?? ""; preview = clip }, onRemove: { client.remove(clip) },
                 arrange: arranging ? { arrange(clip, $0) } : nil)
    }
    private var settingsView: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(spacing: 12) {
                Image(systemName: "macbook.and.iphone").font(.system(size: 22)).foregroundStyle(accent)
                    .frame(width: 46, height: 46).background(accent.opacity(0.10), in: RoundedRectangle(cornerRadius: 14))
                VStack(alignment: .leading, spacing: 4) {
                    Text("Your circle").font(.system(size: 20, weight: .semibold, design: .rounded))
                    Text("Pair once. Stay connected.").font(.caption).foregroundStyle(.secondary)
                }
                Spacer(); Button("Done") { settings = false; invitation = nil }.keyboardShortcut(.cancelAction)
            }
            if client.configured {
                VStack(alignment: .leading, spacing: 12) {
                    Toggle("Sync with my devices", isOn: Binding(get: { client.state.enabled }, set: { client.options(enabled: $0) }))
                    Picker("Send and receive", selection: Binding(get: { client.state.pinsOnly }, set: { client.options(pinsOnly: $0) })) {
                        Text("All copies + pins").tag(false); Text("Pins only").tag(true)
                    }.pickerStyle(.segmented).labelsHidden()
                    Text(client.state.pinsOnly ? "Copies stay local. Pin an item to share it with the group." : "New text copies are ready to paste on your other devices. Pins stay in shared history.")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }.padding(15).background(.white.opacity(0.035), in: RoundedRectangle(cornerRadius: 14))
                VStack(alignment: .leading, spacing: 10) {
                    Text("DEVICES · \(client.peers.count) OF 10").font(.system(size: 9, weight: .semibold)).tracking(1.1).foregroundStyle(.secondary)
                    ForEach(client.peers) { peer in
                        HStack(spacing: 10) {
                            Image(systemName: peer.id == client.identity?.id ? "laptopcomputer" : "iphone").font(.system(size: 14)).foregroundStyle(accent)
                                .frame(width: 30, height: 30).background(accent.opacity(0.055), in: RoundedRectangle(cornerRadius: 9))
                            Text(peer.name).font(.system(size: 12, weight: .medium))
                            Spacer()
                            Text(peer.id == client.identity?.id ? "This Mac" : "Paired").font(.system(size: 10)).foregroundStyle(.secondary)
                        }
                    }
                }
                if let invitation {
                    HStack(spacing: 15) {
                        if let image = qr(invitation) { Image(nsImage: image).interpolation(.none).resizable().frame(width: 132, height: 132).padding(8).background(.white, in: RoundedRectangle(cornerRadius: 10)) }
                        VStack(alignment: .leading, spacing: 10) {
                            Text("Scan on your new device").font(.headline)
                            Text("Single use · expires in 10 minutes\nKeep this code private.").font(.caption).foregroundStyle(.secondary)
                            Button(copiedInvite ? "Copied" : "Copy pairing code") { client.copyInvitation(invitation); copiedInvite = true }
                            Button("Close code") { self.invitation = nil }
                        }
                    }
                } else {
                    Button { inviting = true; Task { invitation = await client.invite(); inviting = false; copiedInvite = false } } label: {
                        Label(inviting ? "Making code…" : "Add a device", systemImage: "plus").frame(maxWidth: .infinity)
                    }.controlSize(.large).disabled(inviting || client.peers.count >= 25)
                }
                Divider()
            }
            VStack(alignment: .leading, spacing: 10) {
                Text("HISTORY ON THIS MAC").font(.system(size: 9, weight: .semibold)).tracking(1.1).foregroundStyle(.secondary)
                Picker("Keep unpinned clips", selection: Binding(get: { client.state.keepDays ?? 0 }, set: chooseKeep)) {
                    ForEach(HistoryLimits.keepDays, id: \.days) { (limit: (days: Int, label: String)) in Text(limit.label).tag(limit.days) }
                }
                Picker("Image storage", selection: Binding(get: { client.state.imageMB ?? HistoryLimits.defaultImageMB }, set: chooseImages)) {
                    ForEach(HistoryLimits.imageMB, id: \.mb) { (limit: (mb: Int, label: String)) in Text(limit.label).tag(limit.mb) }
                }
                Text("Pinned clips are always kept. Up to 500 recent clips; older images leave first when storage is full.")
                    .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }.padding(15).background(.white.opacity(0.035), in: RoundedRectangle(cornerRadius: 14))
            Toggle("Open at login", isOn: $login).onChange(of: login) { _, enabled in
                do { if enabled { try SMAppService.mainApp.register() } else { try SMAppService.mainApp.unregister() } }
                catch { client.notice = "Couldn't change Open at login. Check Login Items in System Settings."; login = SMAppService.mainApp.status == .enabled }
            }
            Text("Text sync · up to 24 KB per item. Images · up to 8 MB.\nMarked-sensitive and temporary copies are skipped.").font(.caption).foregroundStyle(.secondary).lineSpacing(4)
            HStack { Text("Clipboard for Mac · \(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")").font(.caption).foregroundStyle(.secondary); Spacer(); Button("Quit Clipboard") { quitClipboard() } }
        }.padding(24).frame(width: 450).preferredColorScheme(.dark).tint(accent)
        .alert("Delete older clips?", isPresented: Binding(get: { pendingLimit != nil }, set: { if !$0 { pendingLimit = nil } }), presenting: pendingLimit) { limit in
            Button("Delete", role: .destructive) { limit.apply(); pendingLimit = nil }
            Button("Cancel", role: .cancel) { pendingLimit = nil }
        } message: { Text($0.message) }
    }
    private func chooseKeep(_ days: Int) {
        let current = client.state.keepDays ?? 0
        guard days != current else { return }
        guard HistoryLimits.shorter(current, days) else { client.history(keepDays: days); return }
        let label = HistoryLimits.keepDays.first { $0.days == days }?.label.lowercased() ?? ""
        pendingLimit = PendingLimit(message: "Unpinned clips older than \(label) will be deleted from this Mac. Pinned clips stay.") { client.history(keepDays: days) }
    }
    private func chooseImages(_ mb: Int) {
        let current = client.state.imageMB ?? HistoryLimits.defaultImageMB
        guard mb != current else { return }
        guard mb < current else { client.history(imageMB: mb); return }
        let label = HistoryLimits.imageMB.first { $0.mb == mb }?.label ?? ""
        pendingLimit = PendingLimit(message: "The oldest unpinned images beyond \(label) will be deleted from this Mac. Pinned images stay.") { client.history(imageMB: mb) }
    }
    private func qr(_ text: String) -> NSImage? {
        let filter = CIFilter.qrCodeGenerator(); filter.message = Data(text.utf8); filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 4, y: 4)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return NSImage(cgImage: cg, size: NSSize(width: output.extent.width, height: output.extent.height))
    }
}
