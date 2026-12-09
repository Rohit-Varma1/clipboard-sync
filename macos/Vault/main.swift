import Foundation
import Security

final class VaultService: NSObject, ClipboardVaultProtocol {
    private static let queue = DispatchQueue(label: "com.rohitvarma.clipboard.vault.storage")

    func request(_ operation: String, value: Data?, fixture: String?, reply: @escaping (Data?, Int32) -> Void) {
        // Authenticate the service's signed response before the client sends a
        // pairing value. This message never queries the Keychain.
        if operation == "hello" { reply(nil, errSecSuccess); return }
        // Fixtures have their own service and UUID account. They cannot name or
        // read another Keychain item and never permit a security prompt.
        guard fixture == nil || UUID(uuidString: fixture!) != nil,
              ["read", "save", "clear"].contains(operation),
              (value?.count ?? 0) <= 65_536 else { reply(nil, errSecParam); return }
        Self.queue.async {
            // File-based Keychains require this legacy, process-local switch;
            // kSecUseAuthenticationUIFail alone did not suppress their UI.
            // All operations share this serial queue, so fixtures cannot affect
            // an overlapping real request. No system-wide setting is changed.
            guard SecKeychainSetUserInteractionAllowed(fixture == nil) == errSecSuccess else { reply(nil, errSecNotAvailable); return }
            defer { SecKeychainSetUserInteractionAllowed(true) }
            var base: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                kSecAttrService as String: fixture == nil ? "com.rohitvarma.clipboard.mac" : "com.rohitvarma.clipboard.signing-check",
                kSecAttrAccount as String: fixture ?? "pairing-v1"]
            switch operation {
            case "read":
                base[kSecReturnData as String] = true; base[kSecMatchLimit as String] = kSecMatchLimitOne
                var result: CFTypeRef?
                let status = SecItemCopyMatching(base as CFDictionary, &result)
                let data = result as? Data
                guard (data?.count ?? 0) <= 65_536 else { reply(nil, errSecDecode); return }
                reply(status == errSecSuccess ? data : nil, status)
            case "save":
                guard let value, !value.isEmpty else { reply(nil, errSecParam); return }
                var status = SecItemUpdate(base as CFDictionary, [kSecValueData as String: value] as CFDictionary)
                if status == errSecItemNotFound {
                    base[kSecValueData as String] = value
                    base[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
                    base[kSecAttrSynchronizable as String] = false
                    if fixture != nil { base[kSecAttrLabel as String] = "Disposable Clipboard signing check" }
                    status = SecItemAdd(base as CFDictionary, nil)
                }
                reply(nil, status)
            default:
                reply(nil, SecItemDelete(base as CFDictionary))
            }
        }
    }
}

final class VaultDelegate: NSObject, NSXPCListenerDelegate {
    func listener(_ listener: NSXPCListener, shouldAcceptNewConnection connection: NSXPCConnection) -> Bool {
        guard connection.effectiveUserIdentifier == getuid(),
              let signer = Bundle.main.object(forInfoDictionaryKey: "ClipboardSignerSHA1") as? String,
              signer.range(of: "^[0-9A-Fa-f]{40}$", options: .regularExpression) != nil else { return false }
        connection.setCodeSigningRequirement("identifier \"com.rohitvarma.clipboard.mac\" and certificate leaf = H\"\(signer)\"")
        connection.exportedInterface = NSXPCInterface(with: ClipboardVaultProtocol.self)
        connection.exportedObject = VaultService()
        connection.resume()
        return true
    }
}

let delegate = VaultDelegate()
let listener = NSXPCListener.service()
listener.delegate = delegate
listener.resume()
