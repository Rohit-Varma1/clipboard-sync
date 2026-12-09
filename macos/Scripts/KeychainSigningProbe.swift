import Foundation
import Security

@main struct SigningProbe {
    static func main() {
        // Every operation is forced into the disposable fixture namespace.
        guard CommandLine.arguments.count == 3 else { exit(2) }
        let operation = CommandLine.arguments[1], account = CommandLine.arguments[2]
        guard UUID(uuidString: account) != nil else { exit(2) }
        let expected = Data("Disposable clipboard signing check".utf8)
        #if REVISION_TWO
        let revision = "B"
        #else
        let revision = "A"
        #endif
        switch operation {
        case "create":
            let (_, status) = VaultTransport.request("save", value: expected, fixture: account)
            guard status == errSecSuccess else { print("Create failed: \(status)"); exit(1) }
            print("Revision \(revision) created its isolated item")
        case "read", "denied":
            let (data, status) = VaultTransport.request("read", fixture: account)
            if operation == "denied" {
                guard status == errSecNotAvailable, data == nil else { print("Unexpected access result: \(status)"); exit(1) }
                print("Untrusted XPC peer denied without a prompt")
            } else {
                guard status == errSecSuccess, data == expected else { print("Read failed: \(status)"); exit(1) }
                print("Revision \(revision) read the isolated item without a prompt")
            }
        case "delete":
            let (_, status) = VaultTransport.request("clear", fixture: account)
            guard status == errSecSuccess || status == errSecItemNotFound else { print("Cleanup failed: \(status)"); exit(1) }
        default: exit(2)
        }
    }
}
