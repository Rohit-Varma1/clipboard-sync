import SwiftUI
import VisionKit

struct PairView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var client: SyncClient
    @State private var name = UIDevice.current.name
    @State private var code = ""
    @State private var scanning = false
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Image(systemName: "iphone.and.arrow.right.inward").font(.system(size: 42, weight: .light)).foregroundStyle(Look.accent).padding(.top, 30)
                Text("One clipboard.\nAll your devices.").font(.system(.largeTitle, design: .rounded, weight: .semibold)).foregroundStyle(Look.text)
                Text("On the Pixel, open Clipboard → Across your devices → Add a device. Scan the code it shows, or paste it here.").foregroundStyle(Look.second)
                if client.identity?.pending == true { Text("Pairing didn't finish last time. Use a fresh code.").font(.footnote).foregroundStyle(.orange) }
                TextField("This iPhone's name", text: $name).padding(14).background(Look.card, in: RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).stroke(Look.line)).accessibilityLabel("Device name")
                Button { scanning = true } label: { Label("Scan the code", systemImage: "qrcode.viewfinder").frame(maxWidth: .infinity) }.buttonStyle(Solid())
                    .disabled(client.joining || !DataScannerViewController.isSupported)
                SecureField("Or paste the pairing code", text: $code).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .padding(14).background(Look.card, in: RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).stroke(Look.line)).accessibilityLabel("Pairing code")
                Button { join(code) } label: {
                    HStack { if client.joining { ProgressView() }; Text(client.joining ? "Joining…" : "Join my devices") }.frame(maxWidth: .infinity)
                }.buttonStyle(Solid()).disabled(code.isEmpty || client.joining)
                Text("Pair once. Everything is encrypted before it leaves this iPhone.").font(.footnote).foregroundStyle(Look.second)
            }.padding(24)
        }
        .sheet(isPresented: $scanning) { Scanner { found in scanning = false; join(found) }.ignoresSafeArea() }
    }
    private func join(_ value: String) { Task { await client.join(code: value, name: name); if client.configured { code = ""; model.markSeen() } } }
}
private struct Scanner: UIViewControllerRepresentable {
    var found: (String) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(found) }
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], isHighlightingEnabled: true)
        scanner.delegate = context.coordinator; return scanner
    }
    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) { if !scanner.isScanning { try? scanner.startScanning() } }
    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) { scanner.stopScanning() }
    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        private let found: (String) -> Void; private var done = false
        init(_ found: @escaping (String) -> Void) { self.found = found }
        func dataScanner(_ scanner: DataScannerViewController, didAdd items: [RecognizedItem], allItems: [RecognizedItem]) {
            for case .barcode(let code) in items { if !done, let text = code.payloadStringValue, text.hasPrefix("clipboard://pair#") { done = true; found(text) } }
        }
    }
}
