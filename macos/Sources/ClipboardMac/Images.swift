import Foundation
import ImageIO
import UniformTypeIdentifiers

struct CapturedImage {
    var bytes: Data; var info: ImageInfo
}
enum ImageCodec {
    static func capture(_ raw: Data) throws -> CapturedImage {
        guard raw.count <= 128 * 1024 * 1024, let source = CGImageSourceCreateWithData(raw as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = props[kCGImagePropertyPixelWidth] as? Int, let height = props[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0, width <= 16384, height <= 16384, width * height <= 32_000_000 else { throw ClipboardError.imageTooLarge }
        let type = CGImageSourceGetType(source) as String?
        var bytes = raw, mime = type == UTType.jpeg.identifier ? "image/jpeg" : "image/png"
        if type != UTType.png.identifier && type != UTType.jpeg.identifier {
            guard let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { throw ClipboardError.invalidEnvelope }
            let data = NSMutableData()
            guard let destination = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil) else { throw ClipboardError.invalidEnvelope }
            CGImageDestinationAddImage(destination, image, nil)
            guard CGImageDestinationFinalize(destination) else { throw ClipboardError.invalidEnvelope }
            bytes = data as Data; mime = "image/png"
        }
        guard !bytes.isEmpty, bytes.count <= SyncCrypto.maxImage else { throw ClipboardError.imageTooLarge }
        return CapturedImage(bytes: bytes, info: ImageInfo(blob: newID(), mime: mime, size: bytes.count, sha256: SyncCrypto.sha256(bytes), width: width, height: height))
    }
    static func validate(_ bytes: Data, info: ImageInfo) throws {
        try info.validate()
        guard bytes.count == info.size, SyncCrypto.sha256(bytes) == info.sha256,
              let source = CGImageSourceCreateWithData(bytes as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              props[kCGImagePropertyPixelWidth] as? Int == info.width, props[kCGImagePropertyPixelHeight] as? Int == info.height,
              CGImageSourceGetType(source) as String? == (info.mime == "image/png" ? UTType.png.identifier : UTType.jpeg.identifier)
        else { throw ClipboardError.invalidEnvelope }
    }
    /// PNG and JPEG that can sync stay as they are; anything else, or anything too big, becomes a JPEG that can.
    static func fitting(_ source: CGImageSource, bytes: Int, original: () throws -> Data, maxPixels: Int) throws -> Data {
        let type = CGImageSourceGetType(source) as String?, props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any]
        let width = props?[kCGImagePropertyPixelWidth] as? Int ?? 0, height = props?[kCGImagePropertyPixelHeight] as? Int ?? 0
        if [UTType.png.identifier, UTType.jpeg.identifier].contains(type ?? ""), bytes <= SyncCrypto.maxImage,
           width > 0, height > 0, width <= 16384, height <= 16384, width * height <= 32_000_000 { return try original() }
        return try jpeg(source, maxPixels: maxPixels)
    }
    /// A JPEG at most `maxPixels` on its long side, upright, small enough to sync.
    static func jpeg(_ source: CGImageSource, maxPixels: Int) throws -> Data {
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: maxPixels] as CFDictionary) else { throw ClipboardError.invalidEnvelope }
        for quality in [0.92, 0.8, 0.6] {
            let data = NSMutableData()
            guard let destination = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { throw ClipboardError.invalidEnvelope }
            CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
            if CGImageDestinationFinalize(destination), data.length <= SyncCrypto.maxImage { return data as Data }
        }
        throw ClipboardError.imageTooLarge
    }
    static func thumbnail(_ url: URL, maxPixels: Int) -> CGImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: maxPixels] as CFDictionary)
    }
}
