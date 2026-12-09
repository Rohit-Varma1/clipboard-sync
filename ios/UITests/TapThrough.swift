import XCTest

/// Taps through the app the way Rohit does, on a simulator the relay check has already paired and filled.
final class TapThrough: XCTestCase {
    let app = XCUIApplication()
    override func setUp() { continueAfterFailure = true; app.launch(); XCTAssertTrue(app.staticTexts["Clipboard"].firstMatch.waitForExistence(timeout: 15)) }
    private func shot(_ name: String) { let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot()); a.name = name; a.lifetime = .keepAlways; add(a) }
    private func text(_ s: String) -> XCUIElement { app.staticTexts[s].firstMatch }
    private func toast(_ s: String) -> Bool { text(s).waitForExistence(timeout: 4) }
    private func card(_ s: String) -> XCUIElement { app.cells.containing(NSPredicate(format: "label CONTAINS %@", s)).firstMatch }
    private func cell(_ s: String) -> XCUIElement { app.cells.containing(.any, identifier: nil).matching(NSPredicate(format: "label CONTAINS %@", s)).firstMatch }

    func test1OpensOnPinnedAndCopies() {
        XCTAssertTrue(app.buttons["Pinned"].isSelected)
        shot("1 pinned")
        let name = find("Name 21"); XCTAssertTrue(name.exists && name.isHittable); name.tap()
        XCTAssertTrue(toast("Copied · ready to paste")); shot("1 copied")
        app.buttons["Recent"].tap(); XCTAssertTrue(text("monday 10").waitForExistence(timeout: 5)); shot("1 recent")
        for s in ["Text", "Links", "Code", "Images"] where app.buttons[s].exists {
            if s == "Code" { app.buttons["Links"].swipeLeft(); sleep(1) }
            app.buttons[s].tap(); sleep(1); shot("1 " + s)
        }
    }
    func test2SearchFromPinnedFindsEverything() {
        let field = app.searchFields.firstMatch; XCTAssertTrue(field.waitForExistence(timeout: 5)); field.tap(); field.typeText("monday 3")
        XCTAssertTrue(text("monday 3").waitForExistence(timeout: 5)); shot("2 search")
        field.typeText("zzz"); XCTAssertTrue(text("No matching clips").waitForExistence(timeout: 5)); shot("2 none")
    }
    /// Rows below the fold don't exist for the test until scrolled to.
    private func find(_ s: String) -> XCUIElement {
        for _ in 0..<8 where !(text(s).exists && text(s).frame.minY > 230 && text(s).frame.maxY < 690) {
            let up = !text(s).exists || text(s).frame.maxY >= 690
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.65 : 0.45)).press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.45 : 0.65)))
        }
        return text(s)
    }
    /// Copies `s` again on this iPhone with the app's Paste button: the same clip comes back, fresher.
    /// Scrolls the list to its top, where a fresh copy lands (switching shelves doesn't always).
    private func toTop() {
        for _ in 0..<5 { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4)).press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.85))) }
        sleep(1)
    }
    /// The id of the clip card showing `s` (simulator builds label each card with its clip's id).
    private func clipID(_ s: String) -> String {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'clip-'")).containing(NSPredicate(format: "label == %@", s)).firstMatch.identifier
    }
    /// Returns when the paste was made, so a test can be sure it came before the Undo moment ended.
    @discardableResult private func pasteAgain(_ s: String) -> Date {
        UIPasteboard.general.string = s
        let paste = app.buttons["Paste"].firstMatch; XCTAssertTrue(paste.waitForExistence(timeout: 4))
        paste.tap(); return Date() // tap() returns once the touch was delivered
    }
    func test3DeleteUndoDelete() {
        app.buttons["Recent"].tap()
        find("monday 9").swipeLeft(velocity: .slow)
        app.buttons["Delete"].firstMatch.tap(); XCTAssertTrue(app.buttons["Undo"].waitForExistence(timeout: 3)); shot("3 undo"); app.buttons["Undo"].tap()
        XCTAssertTrue(text("monday 9").waitForExistence(timeout: 4))
        find("monday 7").swipeLeft(velocity: .slow); app.buttons["Delete"].firstMatch.tap()
        sleep(7); XCTAssertFalse(text("monday 7").exists); XCTAssertTrue(text("monday 9").exists || find("monday 5").exists)
        // Copied again while its Undo shows: it comes back at once and stays after the moment and a relaunch.
        // It must show again before the 5 s are up: a copy made after them would be a new clip and prove nothing.
        // Done on the top clip, from the top of the list, where the fresh copy lands and can be seen.
        toTop()
        let again = text("after a pause"); XCTAssertTrue(again.waitForExistence(timeout: 4))
        let original = clipID("after a pause"); XCTAssertTrue(original.hasPrefix("clip-"))
        again.swipeLeft(velocity: .slow); let delete = app.buttons["Delete"].firstMatch; XCTAssertTrue(delete.waitForExistence(timeout: 3))
        let deleted = Date(); delete.tap() // timed from before the tap: the app's 5 s start inside it
        XCTAssertTrue(app.buttons["Undo"].waitForExistence(timeout: 3)); XCTAssertFalse(text("after a pause").exists)
        // The copy must be made before the 5 s are up (after them it would be a new clip and prove nothing); with the old
        // code it then stayed hidden and was deleted.
        let pasted = pasteAgain("after a pause"); XCTAssertLessThan(pasted.timeIntervalSince(deleted), 4.5)
        XCTAssertTrue(text("after a pause").waitForExistence(timeout: 4)); shot("3 copied again")
        XCTAssertEqual(clipID("after a pause"), original) // the same clip, not a new one
        sleep(7); XCTAssertTrue(text("after a pause").exists)
        app.terminate(); app.launch(); XCTAssertTrue(app.buttons["Recent"].waitForExistence(timeout: 10)); app.buttons["Recent"].tap()
        XCTAssertTrue(text("after a pause").waitForExistence(timeout: 5)); shot("3 kept after relaunch")
        // The very clip that was deleted, not a new one made after its moment ended.
        XCTAssertTrue(app.buttons[original].exists); XCTAssertEqual(clipID("after a pause"), original)
    }
    /// Cancel keeps the pin; only the yes takes it off.
    func test3bDeletingAPinAsksFirst() {
        app.buttons["Pinned"].tap(); let pin = text("pinned offline"); XCTAssertTrue(pin.waitForExistence(timeout: 5)); pin.press(forDuration: 1.2)
        app.buttons["Open, edit or name"].tap(); XCTAssertTrue(app.buttons["Delete"].waitForExistence(timeout: 5)); app.buttons["Delete"].tap()
        XCTAssertTrue(app.alerts["Unpin on every device?"].waitForExistence(timeout: 4)); shot("3b asks"); app.alerts.buttons["Cancel"].tap()
        app.navigationBars.buttons["Done"].firstMatch.tap(); sleep(1); XCTAssertTrue(text("pinned offline").exists)
        text("pinned offline").press(forDuration: 1.2); app.buttons["Unpin and delete…"].tap()
        XCTAssertTrue(app.alerts.buttons["Unpin and delete"].waitForExistence(timeout: 4)); app.alerts.buttons["Unpin and delete"].tap()
        sleep(7); XCTAssertFalse(text("pinned offline").exists)
    }
    func test4PinNameAndUnpin() {
        app.buttons["Recent"].tap()
        let row = find("monday 6"); XCTAssertTrue(row.exists); row.press(forDuration: 1.2)
        app.buttons["Open, edit or name"].tap()
        let name = app.textFields["Clip name"]; XCTAssertTrue(name.waitForExistence(timeout: 5)); name.tap(); name.typeText("Named here"); shot("4 clip")
        app.navigationBars.buttons["Done"].firstMatch.tap()
        app.buttons["Pinned"].tap(); XCTAssertTrue(text("Named here").waitForExistence(timeout: 5)); shot("4 pinned with name")
    }
    func test5ArrangeAndStay() {
        app.buttons["Pinned"].tap(); app.buttons["Arrange pins"].tap()
        let table = app.tables.firstMatch; XCTAssertTrue(table.waitForExistence(timeout: 5)); shot("5 arrange")
        let from = table.cells.element(boundBy: 4), to = table.cells.element(boundBy: 1)
        let moved = from.staticTexts.firstMatch.label
        from.press(forDuration: 1.0, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.6); sleep(2); shot("5 moved")
        XCTAssertNotEqual(table.cells.element(boundBy: 4).staticTexts.firstMatch.label, moved)
        app.navigationBars.buttons["Done"].firstMatch.tap(); sleep(1); shot("5 after")
    }
    func test6SettingsAndGuides() {
        app.buttons["Settings and devices"].tap(); XCTAssertTrue(text("This iPhone").waitForExistence(timeout: 5)); shot("6 settings")
        app.swipeUp(); shot("6 settings lower")
        app.buttons["Clipboard keyboard"].tap(); sleep(1); shot("6 keyboard guide")
    }
    func test7Paste() {
        XCUIDevice.shared.press(.home); sleep(1)
        UIPasteboard.general.string = "copied outside"
        app.activate(); XCTAssertTrue(text("You copied something").waitForExistence(timeout: 5)); shot("7 fresh copy")
        let paste = app.buttons["Paste"].firstMatch; XCTAssertTrue(paste.waitForExistence(timeout: 5)); paste.tap()
        XCTAssertTrue(toast("Saved · on its way to your devices")); shot("7 pasted")
        app.buttons["Recent"].tap(); XCTAssertTrue(text("copied outside").waitForExistence(timeout: 5))
    }
    func test8Landscape() {
        XCUIDevice.shared.orientation = .landscapeLeft; sleep(1); shot("8 landscape"); XCUIDevice.shared.orientation = .portrait
    }
    func test9aShareButtonSends() {
        app.buttons["Recent"].tap()
        let row = find("monday 5"); XCTAssertTrue(row.exists); row.press(forDuration: 1.2); app.buttons["Open, edit or name"].tap()
        let editor = app.textViews["Clip text"]; XCTAssertTrue(editor.waitForExistence(timeout: 5)); editor.tap(); editor.typeText(" shared by button")
        app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'share'")).firstMatch.tap(); sleep(3); shot("9a sheet")
        let mine = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Clipboard' AND (elementType == 9 OR elementType == 75)")).firstMatch
        XCTAssertTrue(mine.waitForExistence(timeout: 6)); mine.tap()
        XCTAssertTrue(app.staticTexts["Sent to your devices"].waitForExistence(timeout: 8) || XCUIApplication(bundleIdentifier: "com.rohitvarma.clipboard.share").staticTexts["Sent to your devices"].exists); shot("9a sent"); sleep(3); shot("9a after")
    }
    func test9aaTurnTheKeyboardOn() {
        let settings = XCUIApplication(bundleIdentifier: "com.apple.Preferences"); settings.launch(); sleep(1)
        func go(_ label: String) -> Bool {
            let e = settings.descendants(matching: .any).matching(NSPredicate(format: "(elementType == 9 OR elementType == 75) AND label BEGINSWITH %@", label)).firstMatch
            for _ in 0..<8 { if e.exists && e.isHittable { e.tap(); sleep(2); return true }; settings.swipeUp(velocity: .slow) }
            print("MISSING \(label)\n" + settings.debugDescription.prefix(6000)); return false
        }
        XCTAssertTrue(go("General")); XCTAssertTrue(go("Keyboard")); XCTAssertTrue(go("Keyboards")); shot("9a2 keyboards")
        if !settings.staticTexts["Clipboard"].exists { XCTAssertTrue(go("Add New Keyboard")); shot("9a2 add")
            let cell = settings.cells.matching(NSPredicate(format: "label CONTAINS 'Clipboard'")).firstMatch
            for _ in 0..<25 { if cell.exists && cell.isHittable { break }; settings.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7)).press(forDuration: 0.05, thenDragTo: settings.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))) }
            print("CELLS \(settings.cells.allElementsBoundByIndex.map(\.label))")
            XCTAssertTrue(cell.exists); cell.tap(); sleep(2); shot("9a2 added") }
        XCTAssertTrue(go("Clipboard")); shot("9a2 page")
        let toggle = settings.switches["Allow Full Access"].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 4))
        if (toggle.value as? String) != "1" {
            let knob = toggle.switches.firstMatch; knob.exists ? knob.tap() : toggle.tap()
            if settings.alerts.buttons["Allow"].waitForExistence(timeout: 4) { settings.alerts.buttons["Allow"].tap() }
        }
        sleep(1); shot("9a2 on"); settings.terminate()
    }
    /// In Safari, with Clipboard closed: a pin made on another device meanwhile is there, and a tap types it.
    func test9bKeyboardTypesAClip() {
        app.terminate(); var tries = 0
        let safari = XCUIApplication(bundleIdentifier: "com.apple.mobilesafari"); safari.launch(); sleep(3)
        for b in ["Continue", "Not Now", "OK"] where safari.buttons[b].exists { safari.buttons[b].tap(); sleep(1) }
        let bar = safari.textFields.firstMatch; XCTAssertTrue(bar.waitForExistence(timeout: 5)); bar.tap(); sleep(2)
        while safari.buttons["Continue"].exists && safari.buttons["Continue"].isHittable { safari.buttons.matching(identifier: "Continue").element(boundBy: safari.buttons.matching(identifier: "Continue").count - 1).tap(); sleep(1); if !bar.exists { break }; tries += 1; if tries > 3 { break } }
        bar.tap(); sleep(1)
        let globe = safari.coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.95))
        globe.press(forDuration: 1.2); sleep(1); shot("9b menu")
        let choice = safari.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Clipboard'")).firstMatch
        let choiceShown = choice.waitForExistence(timeout: 3)
        if choiceShown { choice.tap() } else { globe.tap() }
        sleep(1); shot("9b opening"); sleep(4); shot("9b ours")
        let mine = safari.staticTexts["Typed from keyboard"].firstMatch
        if !bar.isHittable || !choiceShown { print("KB \(safari.debugDescription.suffix(3000))") }
        if mine.exists { mine.tap() } else { safari.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.72)).tap() }
        sleep(1); shot("9b typed")
        XCTAssertEqual(bar.value as? String, "kbd-fetched-text")
        safari.coordinate(withNormalizedOffset: CGVector(dx: 0.91, dy: 0.883)).tap(); sleep(1); shot("9b erased")
        XCTAssertEqual(bar.value as? String, "kbd-fetched-tex")
    }
    func test9cSharePhoto() {
        let photos = XCUIApplication(bundleIdentifier: "com.apple.mobileslideshow"); photos.launch(); sleep(3); shot("9c photos")
        for b in ["Continue", "Not Now", "OK"] where photos.buttons[b].exists { photos.buttons[b].tap(); sleep(1) }
        let pics = photos.images.matching(NSPredicate(format: "label CONTAINS 'Photo'")); shot("9c grid")
        XCTAssertGreaterThan(pics.count, 0); pics.element(boundBy: max(0, pics.count - 1)).tap(); sleep(2)
        photos.buttons["Share"].firstMatch.tap(); sleep(3); shot("9c sheet")
        let mine = photos.descendants(matching: .any).matching(NSPredicate(format: "label == 'Clipboard'")).firstMatch
        XCTAssertTrue(mine.waitForExistence(timeout: 6)); mine.tap(); sleep(3); shot("9c sent"); sleep(3)
    }
    func test9dShareLinkFromSafari() {
        let safari = XCUIApplication(bundleIdentifier: "com.apple.mobilesafari"); safari.launch(); sleep(2)
        for b in ["Continue", "Not Now", "OK"] where safari.buttons[b].exists { safari.buttons[b].tap(); sleep(1) }
        safari.open(URL(string: "https://example.com/")!); sleep(5); shot("9d page")
        if !safari.buttons["Share"].exists, safari.buttons["MoreMenuButton"].exists { safari.buttons["MoreMenuButton"].tap(); sleep(1) }
        safari.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Share'")).firstMatch.tap(); sleep(3); shot("9d sheet")
        let mine = safari.descendants(matching: .any).matching(NSPredicate(format: "label == 'Clipboard'")).firstMatch
        XCTAssertTrue(mine.waitForExistence(timeout: 6)); mine.tap(); sleep(4); shot("9d sent")
    }
    /// Android's Clear unpinned: Undo brings everything back; left alone, Recent empties, pins stay, and it lasts.
    func test9eClearUnpinnedUndoThenClear() {
        // Earlier tests leave other copies on top, so it checks Recent isn't empty rather than for one copy.
        app.buttons["Recent"].tap(); sleep(1); XCTAssertFalse(text("Nothing here yet").exists)
        let top = app.cells.firstMatch.staticTexts.firstMatch.label; XCTAssertFalse(top.isEmpty)
        app.buttons["More"].tap()
        let clear = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Clear unpinned'")).firstMatch
        XCTAssertTrue(clear.waitForExistence(timeout: 4)); let count = clear.label; shot("9e menu"); clear.tap()
        XCTAssertTrue(app.buttons["Undo"].waitForExistence(timeout: 3)); XCTAssertTrue(text("Nothing here yet").exists)
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label ENDSWITH 'clips cleared'")).firstMatch.exists); shot("9e cleared with undo")
        // Undo brings every clip back: the top one is there again and the menu counts the same number.
        app.buttons["Undo"].tap(); XCTAssertTrue(text(top).waitForExistence(timeout: 4)); shot("9e undone")
        XCTAssertTrue(find("copied outside").exists) // the clip to copy again is among those cleared
        let original = clipID("copied outside"); XCTAssertTrue(original.hasPrefix("clip-"))
        app.buttons["More"].tap(); XCTAssertTrue(clear.waitForExistence(timeout: 4)); XCTAssertEqual(clear.label, count)
        let cleared = Date(); clear.tap() // timed from before the tap: the app's 8 s start inside it
        // One of the cleared clips copied again during the moment comes back at once (before the 8 s are up, or it
        // would be a new clip) and stays; the rest go.
        XCTAssertTrue(text("Nothing here yet").waitForExistence(timeout: 2))
        let pasted = pasteAgain("copied outside"); XCTAssertLessThan(pasted.timeIntervalSince(cleared), 7.5)
        XCTAssertTrue(text("copied outside").waitForExistence(timeout: 4)); shot("9e copied again")
        sleep(10)
        XCTAssertTrue(text("copied outside").exists); XCTAssertEqual(app.cells.count, 1); shot("9e gone")
        app.buttons["Pinned"].tap(); XCTAssertTrue(text("Name 21").waitForExistence(timeout: 5)); shot("9e pins stay")
        app.terminate(); app.launch(); XCTAssertTrue(app.buttons["Recent"].waitForExistence(timeout: 10)); app.buttons["Recent"].tap(); sleep(1)
        XCTAssertTrue(text("copied outside").waitForExistence(timeout: 4)); XCTAssertEqual(app.cells.count, 1); XCTAssertFalse(text("monday 10").exists); shot("9e after relaunch")
        XCTAssertEqual(clipID("copied outside"), original) // the very clip that was cleared, not a new one
    }
}
