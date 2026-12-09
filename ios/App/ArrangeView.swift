import SwiftUI

/// Pins in order, dragged by hand. A table from UIKit, because it says when a drag begins and ends: nothing that
/// arrives from another device redraws the list under a held pin, and the drop is always what counts.
struct ArrangeView: View {
    @ObservedObject var client: SyncClient
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            PinTable(client: client, pins: client.state.pinnedInOrder()).ignoresSafeArea(edges: .bottom)
                .background(Ground())
                .navigationTitle("Arrange pins").navigationBarTitleDisplayMode(.inline).toolbarBackground(.hidden, for: .navigationBar)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
                .safeAreaInset(edge: .top) { Text("Hold a pin and drag it. Every device follows.").font(.footnote).foregroundStyle(Look.second).padding(.bottom, 6) }
        }.preferredColorScheme(.dark)
    }
}
private struct PinTable: UIViewControllerRepresentable {
    @ObservedObject var client: SyncClient
    var pins: [Clip]
    func makeUIViewController(context: Context) -> PinTableController { PinTableController(client: client, pins: pins) }
    func updateUIViewController(_ controller: PinTableController, context: Context) { controller.show(pins) }
}
enum PinPlace {
    /// Where a pin dropped between its neighbours in the shown list belongs among the pins as they are now.
    static func index(of id: String, shown: [String], now: [String]) -> Int {
        let rest = now.filter { $0 != id }
        guard let at = shown.firstIndex(of: id) else { return 0 }
        if let before = shown[..<at].last(where: rest.contains), let i = rest.firstIndex(of: before) { return i + 1 }
        if let after = shown[(at + 1)...].first(where: rest.contains), let i = rest.firstIndex(of: after) { return i }
        return 0
    }
}
final class PinTableController: UITableViewController, UITableViewDragDelegate, UITableViewDropDelegate {
    private let client: SyncClient
    private var pins: [Clip], waiting: [Clip]?
    private var dragging = false { didSet { let held = dragging; client.mouseHeld = { held } } }
    init(client: SyncClient, pins: [Clip]) { self.client = client; self.pins = pins; super.init(style: .plain) }
    required init?(coder: NSCoder) { fatalError() }
    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.backgroundColor = .clear; tableView.separatorStyle = .none; tableView.rowHeight = UITableView.automaticDimension; tableView.estimatedRowHeight = 60
        tableView.register(UITableViewCell.self, forCellReuseIdentifier: "pin")
        tableView.dragInteractionEnabled = true; tableView.dragDelegate = self; tableView.dropDelegate = self; tableView.allowsSelection = false
    }
    func show(_ next: [Clip]) {
        if dragging { waiting = next; return }
        guard next != pins else { return }
        pins = next; tableView.reloadData()
    }
    override func tableView(_ t: UITableView, numberOfRowsInSection s: Int) -> Int { pins.count }
    override func tableView(_ t: UITableView, cellForRowAt path: IndexPath) -> UITableViewCell {
        let cell = t.dequeueReusableCell(withIdentifier: "pin", for: path), clip = pins[path.row], client = client
        cell.backgroundColor = .clear
        cell.contentConfiguration = UIHostingConfiguration {
            HStack(spacing: 12) {
                if let image = clip.image { Picture(url: client.imageURL(image), symbol: "photo", height: 40, pixels: 200, waiting: client.pictureWaiting(clip), arrived: client.picturesArrived).frame(width: 52) }
                VStack(alignment: .leading, spacing: 2) {
                    if let label = clip.label { Text(label).font(.subheadline.weight(.semibold)).foregroundStyle(Look.text).lineLimit(1) }
                    if !clip.text.isEmpty { Text(clip.text.prefix(200)).font(clip.label == nil ? .subheadline : .footnote).foregroundStyle(clip.label == nil ? Look.text : Look.second).lineLimit(1) }
                    else if clip.label == nil { Text(clip.video == nil ? "Picture" : "Recording").font(.subheadline).foregroundStyle(Look.text) }
                }
                Spacer(minLength: 0)
                Image(systemName: "line.3.horizontal").foregroundStyle(Look.second)
            }.padding(13).background(Color(red: 0.235, green: 0.21, blue: 0.40), in: RoundedRectangle(cornerRadius: 14)).overlay(RoundedRectangle(cornerRadius: 14).stroke(Look.line))
        }.margins(.vertical, 4).margins(.horizontal, 16)
        cell.accessibilityCustomActions = [
            UIAccessibilityCustomAction(name: "Move up") { [weak self] _ in self?.nudge(clip.id, -1) ?? false },
            UIAccessibilityCustomAction(name: "Move down") { [weak self] _ in self?.nudge(clip.id, 1) ?? false }]
        return cell
    }
    private func nudge(_ id: String, _ by: Int) -> Bool {
        let now = client.state.pinnedInOrder().map(\.id)
        guard let at = now.firstIndex(of: id), now.indices.contains(at + by) else { return false }
        client.movePin(id, to: at + by, share: true); return true
    }
    override func tableView(_ t: UITableView, canMoveRowAt path: IndexPath) -> Bool { true }
    /// UIKit calls this at the drop.
    override func tableView(_ t: UITableView, moveRowAt from: IndexPath, to: IndexPath) {
        let moved = pins.remove(at: from.row); pins.insert(moved, at: to.row)
        let place = PinPlace.index(of: moved.id, shown: pins.map(\.id), now: client.state.pinnedInOrder().map(\.id))
        waiting = nil
        client.movePin(moved.id, to: place, share: true)
    }
    func tableView(_ t: UITableView, itemsForBeginning session: UIDragSession, at path: IndexPath) -> [UIDragItem] {
        let item = UIDragItem(itemProvider: NSItemProvider()); item.localObject = pins[path.row].id; return [item]
    }
    func tableView(_ t: UITableView, dragSessionWillBegin session: UIDragSession) { dragging = true; UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
    func tableView(_ t: UITableView, dragSessionDidEnd session: UIDragSession) {
        dragging = false
        waiting = nil
        // After the drop's own animation: show the pins as they are now.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { [weak self] in guard let self else { return }; show(client.state.pinnedInOrder()) }
    }
    func tableView(_ t: UITableView, dragSessionIsRestrictedToDraggingApplication session: UIDragSession) -> Bool { true }
    func tableView(_ t: UITableView, dropSessionDidUpdate session: UIDropSession, withDestinationIndexPath path: IndexPath?) -> UITableViewDropProposal {
        session.localDragSession == nil ? UITableViewDropProposal(operation: .cancel) : UITableViewDropProposal(operation: .move, intent: .insertAtDestinationIndexPath)
    }
    func tableView(_ t: UITableView, performDropWith coordinator: UITableViewDropCoordinator) {}
}
