import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Share → Clipboard: saves what was shared and sends it to the paired devices, then closes itself.
final class ShareViewController: UIViewController {
    private let model = ShareModel()
    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
        let host = UIHostingController(rootView: ShareView(model: model, close: { [weak self] in self?.finish() }))
        host.view.backgroundColor = .clear; host.view.frame = view.bounds; host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addChild(host); view.addSubview(host.view); host.didMove(toParent: self)
        let items = (extensionContext?.inputItems as? [NSExtensionItem]) ?? []
        Task { if await model.take(items) { try? await Task.sleep(for: .milliseconds(1100)); finish() } }
    }
    private var finished = false
    private func finish() { guard !finished else { return }; finished = true; extensionContext?.completeRequest(returningItems: nil) }
}
@MainActor final class ShareModel: ObservableObject {
    @Published var title = "Saving…"
    @Published var detail = ""
    @Published var busy = true
    @Published var good = true
    /// True when everything was taken and the sheet can close by itself.
    func take(_ items: [NSExtensionItem]) async -> Bool {
        var saved = 0, sent = 0, waiting = 0, problem: String?
        let many = items.reduce(0) { $0 + ($1.attachments?.count ?? 0) }
        for provider in items.flatMap({ $0.attachments ?? [] }) {
            do {
                let outcome: DirectSender.Outcome
                if let type = [UTType.png, .jpeg, .heic, .heif, .tiff, .image].first(where: { provider.hasItemConformingToTypeIdentifier($0.identifier) }) {
                    // From a file: a shared photo can be bigger than the memory an extension gets.
                    outcome = try await DirectSender.save(text: "", image: Self.picture(provider, type.identifier))
                } else if let url = try await provider.clipURL() {
                    guard !url.isFileURL else { problem = "Files can't be saved, only text, links and pictures."; continue }
                    outcome = try await DirectSender.save(text: url.absoluteString)
                } else if let text = try await provider.clipText() {
                    guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !Invitation.isCode(text) else { problem = "There's nothing to save."; continue }
                    outcome = try await DirectSender.save(text: text)
                } else { if many == 1 { problem = "Clipboard takes text, links and pictures." }; continue }
                saved += 1
                switch outcome { case .sent: sent += 1; case .waiting: waiting += 1; case .savedOnly: break }
            } catch {
                NSLog("Clipboard share failed: \(error) types \(provider.registeredTypeIdentifiers)")
                problem = (error as? LocalizedError)?.errorDescription ?? "That couldn't be read."
            }
        }
        busy = false
        guard saved > 0 else { good = false; title = "Not saved"; detail = problem ?? "Clipboard takes text, links and pictures."; return false }
        title = sent == saved ? "Sent to your devices" : "Saved"
        detail = problem ?? (waiting > 0 ? "It goes out when you next open Clipboard." : sent == saved ? "" : "Kept on this iPhone.")
        return problem == nil
    }
    private static func picture(_ provider: NSItemProvider, _ type: String) async throws -> Data {
        try await withCheckedThrowingContinuation { done in
            provider.loadFileRepresentation(forTypeIdentifier: type) { url, error in
                guard let url else { done.resume(throwing: error ?? ClipboardError.missingImage); return }
                done.resume(with: Result { try ShareModel.fitting(url) })
            }
        }
    }
    /// PNG and JPEG go as they are. Anything else (an iPhone photo is HEIC) becomes a JPEG here, decoded small enough
    /// for an extension's memory.
    nonisolated static func fitting(_ url: URL) throws -> Data {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { throw ClipboardError.missingImage }
        let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? Int.max
        return try ImageCodec.fitting(source, bytes: size, original: { try Data(contentsOf: url) }, maxPixels: 3000)
    }
}
struct ShareView: View {
    @ObservedObject var model: ShareModel
    var close: () -> Void
    var body: some View {
        VStack {
            Spacer()
            HStack(spacing: 14) {
                if model.busy { ProgressView().tint(Look.accent) } else { Image(systemName: model.good ? "checkmark.circle.fill" : "exclamationmark.circle.fill").font(.title2).foregroundStyle(model.good ? Look.accent : .orange) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.title).font(.headline).foregroundStyle(Look.text)
                    if !model.detail.isEmpty { Text(model.detail).font(.subheadline).foregroundStyle(Look.second) }
                }
                Spacer()
                Button(model.busy ? "Hide" : "Done", action: close).font(.body.weight(.semibold)).tint(Look.accent)
            }.padding(18).background(Look.ground, in: RoundedRectangle(cornerRadius: 24)).overlay(RoundedRectangle(cornerRadius: 24).stroke(Look.line)).padding(14)
        }.environment(\.colorScheme, .dark)
    }
}
