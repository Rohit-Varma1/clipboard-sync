// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "ClipboardMac",
    platforms: [.macOS(.v15)],
    products: [.executable(name: "ClipboardMac", targets: ["ClipboardMac"])],
    targets: [
        .executableTarget(name: "ClipboardMac")
    ],
    swiftLanguageModes: [.v5]
)
