import AppKit
import SwiftUI
import Network

private final class ClipboardPanel: NSPanel {
    override func cancelOperation(_ sender: Any?) { orderOut(sender) }
}
@MainActor func quitClipboard() {
    // Our settings/preview sheets have no unsaved document to protect. AppKit
    // otherwise ignores Quit while a SwiftUI sheet is presented.
    NSApp.windows.forEach { $0.preventsApplicationTerminationWhenModal = false }
    NSApp.terminate(nil)
}

@MainActor final class AppDelegate: NSObject, NSApplicationDelegate {
    private var statusItem: NSStatusItem!
    private var window: ClipboardPanel!
    private var client: SyncClient!
    private var clipboard: MacClipboard!
    private var timer: Timer?
    private var network: NWPathMonitor?
    private var observations: [(NotificationCenter, NSObjectProtocol)] = []
    private var sleepReasons: Set<String> = []
    private var previousNetwork: NWPath.Status?

    func applicationDidFinishLaunching(_ notification: Notification) {
        do {
            let mainMenu = NSMenu(), appMenu = NSMenu(), editMenu = NSMenu(title: "Edit")
            let appItem = mainMenu.addItem(withTitle: "Clipboard", action: nil, keyEquivalent: ""); appItem.submenu = appMenu
            let quitItem = appMenu.addItem(withTitle: "Quit Clipboard", action: #selector(quit), keyEquivalent: "q"); quitItem.target = self
            let editItem = mainMenu.addItem(withTitle: "Edit", action: nil, keyEquivalent: ""); editItem.submenu = editMenu
            editMenu.addItem(withTitle: "Cut", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
            editMenu.addItem(withTitle: "Copy", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
            editMenu.addItem(withTitle: "Paste", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
            editMenu.addItem(withTitle: "Select All", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
            NSApp.mainMenu = mainMenu
            let directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true).appendingPathComponent("com.rohitvarma.clipboard.mac", isDirectory: true)
            clipboard = MacClipboard()
            client = try SyncClient(store: DiskStore(directory: directory), vault: KeychainVault(), clipboard: clipboard)
            window = ClipboardPanel(contentRect: NSRect(x: 0, y: 0, width: 480, height: 660), styleMask: [.titled, .closable, .resizable, .fullSizeContentView], backing: .buffered, defer: false)
            window.title = "Clipboard"; window.titleVisibility = .hidden; window.titlebarAppearsTransparent = true
            window.isOpaque = false; window.backgroundColor = .clear; window.hasShadow = true
            window.isMovableByWindowBackground = true; window.isReleasedWhenClosed = false
            window.level = .floating; window.collectionBehavior = [.moveToActiveSpace, .fullScreenAuxiliary]
            window.minSize = NSSize(width: 440, height: 540)
            window.standardWindowButton(.zoomButton)?.isHidden = true
            window.standardWindowButton(.miniaturizeButton)?.isHidden = true
            window.standardWindowButton(.closeButton)?.isHidden = true
            window.contentView = NSHostingView(rootView: PanelView(client: client) { [weak self] in self?.window.orderOut(nil) })
            statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
            if let button = statusItem.button {
                button.image = NSImage(systemSymbolName: "doc.on.clipboard", accessibilityDescription: "Clipboard")
                button.target = self; button.action = #selector(togglePanel)
                button.sendAction(on: [.leftMouseUp, .rightMouseUp]); button.toolTip = "Clipboard · your devices, one clipboard"
            }
            timer = Timer(timeInterval: 0.55, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.client.pollClipboard() } }
            timer?.tolerance = 0.2; RunLoop.main.add(timer!, forMode: .common)
            observeRest()
            let monitor = NWPathMonitor(); network = monitor
            monitor.pathUpdateHandler = { [weak self] path in
                DispatchQueue.main.async {
                    guard let self else { return }
                    let changed = self.previousNetwork != nil && self.previousNetwork != path.status; self.previousNetwork = path.status
                    if changed { self.client.networkChanged() }
                }
            }
            monitor.start(queue: DispatchQueue(label: "clipboard.network"))
            let args = CommandLine.arguments
            if !client.configured, let index = args.firstIndex(of: "--pairing-file"), index + 1 < args.count {
                // Explicit local setup entry point. The secret lives in a protected
                // file rather than argv, logs, shell history, or the system clipboard.
                let file = URL(fileURLWithPath: args[index + 1])
                let data = try Data(contentsOf: file)
                guard data.count < 10_000, let code = String(data: data, encoding: .utf8) else { throw ClipboardError.invalidInvitation }
                Task { await client.join(code: code, name: "MacBook") }
            } else { client.connect() }
            if !client.configured || !args.contains("--background") { showPanel() }
        } catch {
            let alert = NSAlert(); alert.messageText = "Clipboard couldn't open safely"
            alert.informativeText = "Your existing history has been left intact. Close Clipboard and try again. If macOS asked for Keychain access, allow this app to read its saved pairing."
            alert.addButton(withTitle: "Close"); alert.runModal(); NSApp.terminate(nil)
        }
    }
    @objc private func togglePanel() {
        if NSApp.currentEvent?.type == .rightMouseUp {
            let menu = NSMenu()
            menu.addItem(withTitle: "Open Clipboard", action: #selector(openPanel), keyEquivalent: "")
            if client.configured { menu.addItem(withTitle: client.state.enabled ? "Pause sync" : "Resume sync", action: #selector(toggleSync), keyEquivalent: "") }
            menu.addItem(.separator()); menu.addItem(withTitle: "Quit Clipboard", action: #selector(quit), keyEquivalent: "q")
            menu.items.forEach { $0.target = self }
            if let button = statusItem.button { menu.popUp(positioning: nil, at: NSPoint(x: 0, y: button.bounds.minY), in: button) }
        } else if window.isVisible && window.isKeyWindow { window.orderOut(nil) }
        else { showPanel() }
    }
    @objc private func openPanel() { showPanel() }
    @objc private func toggleSync() { client.options(enabled: !client.state.enabled) }
    @objc private func quit() { quitClipboard() }
    private func showPanel() {
        client.expireHistory()
        if let barWindow = statusItem?.button?.window, let screen = barWindow.screen {
            let safe = screen.visibleFrame
            window.setFrameTopLeftPoint(NSPoint(x: max(safe.minX + 12, min(barWindow.frame.midX - window.frame.width / 2, safe.maxX - window.frame.width - 12)), y: safe.maxY - 8))
        } else { window.center() }
        NSApp.activate(ignoringOtherApps: true); window.makeKeyAndOrderFront(nil)
    }
    private func observe(_ center: NotificationCenter, _ name: Notification.Name, reason: String, sleeping: Bool) {
        let token = center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                if sleeping { self.sleepReasons.insert(reason) } else { self.sleepReasons.remove(reason) }
                let resting = !self.sleepReasons.isEmpty
                if self.clipboard.resting != resting { self.clipboard.resting = resting; self.client.suspend(resting) }
            }
        }
        observations.append((center, token))
    }
    private func observeRest() {
        let workspace = NSWorkspace.shared.notificationCenter
        observe(workspace, NSWorkspace.willSleepNotification, reason: "sleep", sleeping: true)
        observe(workspace, NSWorkspace.didWakeNotification, reason: "sleep", sleeping: false)
        observe(workspace, NSWorkspace.screensDidSleepNotification, reason: "screen", sleeping: true)
        observe(workspace, NSWorkspace.screensDidWakeNotification, reason: "screen", sleeping: false)
        observe(workspace, NSWorkspace.sessionDidResignActiveNotification, reason: "session", sleeping: true)
        observe(workspace, NSWorkspace.sessionDidBecomeActiveNotification, reason: "session", sleeping: false)
        let distributed = DistributedNotificationCenter.default()
        observe(distributed, Notification.Name("com.apple.screenIsLocked"), reason: "lock", sleeping: true)
        observe(distributed, Notification.Name("com.apple.screenIsUnlocked"), reason: "lock", sleeping: false)
    }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool { showPanel(); return true }
    func applicationWillTerminate(_ notification: Notification) {
        timer?.invalidate(); network?.cancel(); client?.stop()
        observations.forEach { $0.0.removeObserver($0.1) }
    }
}

@main enum ClipboardApplication {
    @MainActor static func main() {
        let app = NSApplication.shared; let delegate = AppDelegate()
        app.setActivationPolicy(.accessory); app.delegate = delegate
        withExtendedLifetime(delegate) { app.run() }
    }
}
