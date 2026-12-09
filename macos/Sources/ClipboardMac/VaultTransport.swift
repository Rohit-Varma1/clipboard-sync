import Foundation
import Security

// The bundled service is frozen across ordinary app builds. Both ends enforce
// a code-signing requirement before exchanging any Keychain data.
enum VaultTransport {
    static let service = "com.rohitvarma.clipboard.mac.vault"

    static func request(_ operation: String, value: Data? = nil, fixture: String? = nil) -> (Data?, Int32) {
        guard let signer = Bundle.main.object(forInfoDictionaryKey: "ClipboardSignerSHA1") as? String,
              let hash = Bundle.main.object(forInfoDictionaryKey: "ClipboardVaultCDHash") as? String,
              signer.range(of: "^[0-9A-Fa-f]{40}$", options: .regularExpression) != nil,
              hash.range(of: "^[0-9A-Fa-f]{40}$", options: .regularExpression) != nil else { return (nil, errSecCSReqFailed) }
        let connection = NSXPCConnection(serviceName: service)
        connection.remoteObjectInterface = NSXPCInterface(with: ClipboardVaultProtocol.self)
        connection.setCodeSigningRequirement("identifier \"\(service)\" and certificate leaf = H\"\(signer)\" and cdhash H\"\(hash)\"")
        connection.interruptionHandler = { [weak connection] in connection?.invalidate() }
        connection.resume()
        defer { connection.invalidate() }
        // XPC checks incoming messages. Do not send a pairing value until an
        // empty response has authenticated the peer on this same connection.
        guard call(connection, "hello", seconds: 5).1 == errSecSuccess else { return (nil, errSecNotAvailable) }
        return call(connection, operation, value: value, fixture: fixture, seconds: fixture == nil ? 180 : 5)
    }

    private static func call(_ connection: NSXPCConnection, _ operation: String, value: Data? = nil,
                             fixture: String? = nil, seconds: Double) -> (Data?, Int32) {
        let deadline = DispatchWorkItem { connection.invalidate() }
        DispatchQueue.global().asyncAfter(deadline: .now() + seconds, execute: deadline)
        defer { deadline.cancel() }
        var result: (Data?, Int32) = (nil, errSecNotAvailable)
        let proxy = connection.synchronousRemoteObjectProxyWithErrorHandler { _ in } as? ClipboardVaultProtocol
        proxy?.request(operation, value: value, fixture: fixture) { data, status in result = (data, status) }
        return result
    }
}
