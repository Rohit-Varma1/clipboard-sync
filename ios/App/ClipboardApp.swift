import SwiftUI
import AppIntents

@main struct ClipboardApp: App {
    @Environment(\.scenePhase) private var phase
    @StateObject private var model = AppModel.shared
    var body: some Scene {
        WindowGroup {
            Group {
                if let failure = model.failure { ContentUnavailableView("Clipboard can't open", systemImage: "exclamationmark.triangle", description: Text(failure)) }
                else if let client = model.client { HomeView(model: model, client: client) }
            }
            .preferredColorScheme(.dark).tint(Look.accent)
            #if DEBUG
            .task { await TestHooks.run(model) }
            #endif
        }
        .onChange(of: phase, initial: true) { _, now in
            if now == .active { model.opened() } else if now == .background { model.left() }
        }
    }
}

/// For the Shortcuts app: "Get Clipboard" → "Send to my devices", started by Back Tap, the Action button or Control
/// Centre, sends a copy made on this iPhone without opening Clipboard.
struct SendToDevices: AppIntent {
    static let title: LocalizedStringResource = "Send to my devices"
    static let description = IntentDescription("Saves text in Clipboard and sends it to your paired devices.")
    @Parameter(title: "Text") var text: String
    static var parameterSummary: some ParameterSummary { Summary("Send \(\.$text) to my devices") }
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let model = AppModel.shared
        guard let client = model.client else { return .result(dialog: "Clipboard couldn't open its saved history.") }
        guard !Invitation.isCode(text) else { return .result(dialog: "A pairing code isn't saved.") }
        guard client.add(text: text) else { return .result(dialog: "There's no text to send.") }
        model.markSeen()
        guard client.configured else { return .result(dialog: "Saved. Pair this iPhone in Clipboard to send it.") }
        guard client.state.enabled, !client.state.pinsOnly else { return .result(dialog: "Saved on this iPhone.") }
        guard text.utf8.count <= SyncCrypto.maxText else { return .result(dialog: "Saved on this iPhone. It's too long to sync.") }
        if !model.active { client.suspend(false) }
        let sent = await client.settle(seconds: 15)
        if !model.active { client.suspend(true) }
        return .result(dialog: sent ? "Sent to your devices." : "Saved. It goes when you next open Clipboard.")
    }
}
struct ClipboardShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: SendToDevices(), phrases: ["Send to my devices with \(.applicationName)"], shortTitle: "Send to my devices", systemImageName: "paperplane")
    }
}
