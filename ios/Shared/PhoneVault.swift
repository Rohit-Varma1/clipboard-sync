import Foundation
import Security

/// The pairing, in the iPhone's Keychain. It is shared with the keyboard and Share button through the app group;
/// where there is no group it stays the app's own.
final class PhoneVault: IdentityVault {
    private let service = "com.rohitvarma.clipboard.pairing"
    private func query(shared: Bool) -> [String: Any] {
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: "pairing", kSecUseDataProtectionKeychain as String: true]
        if shared, let group = SharedPlace.group { q[kSecAttrAccessGroup as String] = group }
        return q
    }
    private var attempts: [Bool] { SharedPlace.group == nil ? [false] : [true, false] }
    func load() throws -> Identity? {
        var last = errSecItemNotFound
        for shared in attempts {
            var q = query(shared: shared); q[kSecReturnData as String] = true; q[kSecMatchLimit as String] = kSecMatchLimitOne
            var found: CFTypeRef?
            let status = SecItemCopyMatching(q as CFDictionary, &found)
            if status == errSecSuccess, let data = found as? Data { return try JSONDecoder().decode(Identity.self, from: data) }
            if status != errSecItemNotFound && status != errSecMissingEntitlement { last = status }
        }
        if last == errSecItemNotFound { return nil }
        throw ClipboardError.keychain(last)
    }
    func save(_ identity: Identity) throws {
        let data = try JSONEncoder().encode(identity)
        var last = errSecMissingEntitlement
        for shared in attempts {
            let q = query(shared: shared)
            last = SecItemUpdate(q as CFDictionary, [kSecValueData as String: data] as CFDictionary)
            if last == errSecItemNotFound {
                var add = q; add[kSecValueData as String] = data
                add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
                last = SecItemAdd(add as CFDictionary, nil)
            }
            if last == errSecSuccess { return }
        }
        throw ClipboardError.keychain(last)
    }
    func clear() throws {
        for shared in attempts {
            let status = SecItemDelete(query(shared: shared) as CFDictionary)
            guard [errSecSuccess, errSecItemNotFound, errSecMissingEntitlement].contains(status) else { throw ClipboardError.keychain(status) }
        }
    }
}
/// Reads the pairing and never changes it (the keyboard and the Share button).
final class ReadingVault: IdentityVault {
    private let real = PhoneVault()
    func load() throws -> Identity? { try real.load().flatMap { $0.pending ? nil : $0 } }
    func save(_ identity: Identity) throws {}
    func clear() throws {}
}
