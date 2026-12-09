import AppKit
// The same mark as the Mac app, edge to edge: iOS rounds the corners itself and wants no transparency.
let symbol = NSImage(systemSymbolName: "doc.on.clipboard", accessibilityDescription: nil)!
    .withSymbolConfiguration(NSImage.SymbolConfiguration(pointSize: 440, weight: .regular).applying(NSImage.SymbolConfiguration(paletteColors: [.white])))!
let context = CGContext(data: nil, width: 1024, height: 1024, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
NSGraphicsContext.current = NSGraphicsContext(cgContext: context, flipped: false)
NSGradient(colors: [NSColor(calibratedRed: 0.49, green: 0.39, blue: 0.79, alpha: 1), NSColor(calibratedRed: 0.19, green: 0.14, blue: 0.34, alpha: 1)])!.draw(in: NSRect(x: 0, y: 0, width: 1024, height: 1024), angle: -65)
symbol.draw(in: NSRect(x: 253, y: 222, width: 518, height: 580))
try NSBitmapImageRep(cgImage: context.makeImage()!).representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: CommandLine.arguments[1]))
