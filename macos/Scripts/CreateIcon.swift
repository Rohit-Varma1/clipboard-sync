import AppKit

let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
let symbol = NSImage(systemSymbolName: "doc.on.clipboard", accessibilityDescription: nil)!
    .withSymbolConfiguration(NSImage.SymbolConfiguration(pointSize: 440, weight: .regular)
        .applying(NSImage.SymbolConfiguration(paletteColors: [.white])))!

for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let pixels = size * scale
        let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: pixels, pixelsHigh: pixels,
                                      bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                      colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
        let context = NSGraphicsContext(bitmapImageRep: bitmap)!
        NSGraphicsContext.saveGraphicsState(); NSGraphicsContext.current = context
        context.cgContext.scaleBy(x: CGFloat(pixels) / 1024, y: CGFloat(pixels) / 1024)
        let shape = NSBezierPath(roundedRect: NSRect(x: 62, y: 62, width: 900, height: 900), xRadius: 204, yRadius: 204)
        NSGraphicsContext.saveGraphicsState()
        let shadow = NSShadow(); shadow.shadowColor = NSColor.black.withAlphaComponent(0.24)
        shadow.shadowBlurRadius = 32; shadow.shadowOffset = NSSize(width: 0, height: -9); shadow.set()
        NSColor(calibratedRed: 0.23, green: 0.15, blue: 0.43, alpha: 1).setFill(); shape.fill()
        NSGraphicsContext.restoreGraphicsState()
        let gradient = NSGradient(colors: [NSColor(calibratedRed: 0.49, green: 0.39, blue: 0.79, alpha: 1), NSColor(calibratedRed: 0.19, green: 0.14, blue: 0.34, alpha: 1)])!
        gradient.draw(in: shape, angle: -65)
        NSColor.white.withAlphaComponent(0.22).setStroke(); shape.lineWidth = 2; shape.stroke()
        NSGraphicsContext.saveGraphicsState()
        let glyphShadow = NSShadow(); glyphShadow.shadowColor = NSColor.black.withAlphaComponent(0.15)
        glyphShadow.shadowBlurRadius = 22; glyphShadow.shadowOffset = NSSize(width: 0, height: -10); glyphShadow.set()
        symbol.draw(in: NSRect(x: 253, y: 224, width: 518, height: 580))
        NSGraphicsContext.restoreGraphicsState()
        NSGraphicsContext.restoreGraphicsState()
        let suffix = scale == 2 ? "@2x" : ""
        try bitmap.representation(using: .png, properties: [:])!.write(to: directory.appendingPathComponent("icon_\(size)x\(size)\(suffix).png"))
    }
}
