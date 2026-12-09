import Foundation

// A small standalone runner keeps these checks usable with Apple's Command Line
// Tools; the full Xcode-only XCTest runtime isn't required to build this app.
enum Checks {
    static var failures: [String] = []
    static func fail(_ file: StaticString, _ line: UInt) { failures.append("\(file):\(line)") }
}
func expectEqual<T: Equatable>(_ actual: @autoclosure () throws -> T, _ expected: @autoclosure () throws -> T, _ note: String = "", file: StaticString = #fileID, line: UInt = #line) {
    do { if try actual() != expected() { Checks.fail(file, line) } } catch { Checks.fail(file, line) }
}
func expectTrue(_ value: @autoclosure () throws -> Bool, file: StaticString = #fileID, line: UInt = #line) { expectEqual(try value(), true, file: file, line: line) }
func expectFalse(_ value: @autoclosure () throws -> Bool, file: StaticString = #fileID, line: UInt = #line) { expectEqual(try value(), false, file: file, line: line) }
func expectThrows<T>(_ value: @autoclosure () throws -> T, file: StaticString = #fileID, line: UInt = #line) {
    do { _ = try value(); Checks.fail(file, line) } catch {}
}
@main enum CheckRunner {
    @MainActor static func main() async {
        do {
            let protocolChecks = ProtocolTests()
            try protocolChecks.testNodeAESGCMFixtureMatchesAndroidWireFormat()
            try protocolChecks.testRoutingIsAuthenticatedAndUnicodeSurvives()
            try protocolChecks.testInvitationRejectsExpiredCredentialsAndUnsafeURLs()
            protocolChecks.testDelayedEventsAndNewLocalCopiesNeverReplaceCurrentClipboard()
            try protocolChecks.testSnapshotCannotResurrectNewerUnpinAndPinnedItemsSurviveRetention()
            try protocolChecks.testDiskTransactionsRollBackAndRestartPreservesPendingChanges()
            try protocolChecks.testRecordingPartsMatchAndroidAndStayInPlace()
            let clients = ClientTests()
            try await clients.testScreenshotCaptureRecopyPinsAndPause()
            try await clients.testNamingPinsKeepsOriginalAndSurvivesRestart()
            try await clients.testNamesTravelWithSharedPins()
            try await clients.testOnlyNewCopiesAreQueuedAndAppWritesDoNotLoop()
            try await clients.testPinsOnlyAndPauseDoNotUploadOrdinaryCopies()
            try await clients.testOversizedCopyStaysLocalWithoutStallingQueue()
            try await clients.testUnreadableImageAdvancesCursorAndLaterTextStillSyncs()
            try await clients.testRecordingStopsWhenNoLongerAllowed()
            try await clients.testRecordingArrivesWholeAndCopiesAsAFile()
            try await clients.testPinOrderTravelsAndTheMacsOwnPinsStayPut()
            try protocolChecks.testPinOrderIsOnlyAnOrder()
            try protocolChecks.testWebsiteEnvelopesOpenAndDeletionIsOnlyVersionFive()
            try await clients.testWebsiteDeletionsApply()
            try await clients.testADraggedPinNeverSnapsBack()
            let catchUp = CatchUpTests()
            try await catchUp.testCatchingUpInBatchesEndsTheSameAsOneByOne()
            try await catchUp.testABadEventInABatchStopsWhereOneByOneStops()
            try await catchUp.testClearUnpinnedKeepsPinsAndNewArrivals()
            try await catchUp.testAnOversizedPictureIsRefused()
            try await catchUp.testTheNewestPictureSurvivesAFullPictureAllowance()
            try await catchUp.testATapRetriesAPictureWhileOthersDownload()
            try await catchUp.testAFailedPictureOnTheMacStopsWithTheSameClock()
            try await ClearTests().testClearUnpinnedWithUndo()
            try await ClearTests().testCopyingAClearedClipAgainKeepsIt()
            try await ClearTests().testTheSameClipArrivingAgainDuringUndoStays()
            let images = ImageTests()
            try images.testIndependentNodeImageFixtureAndAuthenticatedMetadata()
            try images.testImageFilesAndEncryptedOutboxSurviveHistoryRemoval()
            try images.testImagesRespectPinAndLocalStorageRetention()
            try images.testHistoryLimitsRemoveOldClipsAndShrinkImageBudget()
        } catch { Checks.fail(#fileID, #line) }
        guard Checks.failures.isEmpty else { print("FAILED checks at " + Checks.failures.joined(separator: ", ")); exit(1) }
        print("PASS: 31 Mac protocol, image, persistence, privacy and sync policy checks")
    }
}
