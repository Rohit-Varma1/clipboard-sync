import Foundation
import Security

final class KeychainVault: IdentityVault {
    func load() throws -> Identity? {
        let (data, status) = VaultTransport.request("read")
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data else { throw ClipboardError.keychain(status) }
        return try JSONDecoder().decode(Identity.self, from: data)
    }
    func save(_ identity: Identity) throws {
        let data = try JSONEncoder().encode(identity)
        let (_, status) = VaultTransport.request("save", value: data)
        guard status == errSecSuccess else { throw ClipboardError.keychain(status) }
    }
    func clear() throws {
        let (_, status) = VaultTransport.request("clear")
        guard status == errSecSuccess || status == errSecItemNotFound else { throw ClipboardError.keychain(status) }
    }
}
