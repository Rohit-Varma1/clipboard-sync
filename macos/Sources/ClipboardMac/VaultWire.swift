import Foundation

@objc(ClipboardVaultProtocol) protocol ClipboardVaultProtocol {
    func request(_ operation: String, value: Data?, fixture: String?, reply: @escaping (Data?, Int32) -> Void)
}
