import XCTest

/// Drives the finished app on the simulator against the mock PS4 (android/mockserver) on the same Mac, the way a person
/// would: typing on the keyboard, tapping, leaving the app and coming back. `ios/test.sh` starts the mock and checks
/// afterwards that the value really changed in its memory. This is NOT a PS4 test.
final class SmokeTests: XCTestCase {
    private let app = XCUIApplication()
    private let environment = ProcessInfo.processInfo.environment
    private let coins = "result-0x000500120"

    override func setUp() {
        continueAfterFailure = false
        app.launch()
    }

    override func tearDown() {
        let failed = (testRun?.totalFailureCount ?? 0) > 0 // hasSucceeded is only set after the test has ended
        shot(failed ? "\(name)_FAILED" : "\(name)_end")
        if failed { print("UI tree:\n\(app.debugDescription)") }
    }

    func testFindAndWriteAValueThenLeaveAndReturn() {
        connect()
        shot("ios_02_connected")

        // The running game was picked automatically: search the 5000 coins of the demo game.
        showTab("SCANNER")
        type("5000", into: "scanValue")
        for key in ["-", ".", "5"] { XCTAssertTrue(app.keys[key].exists, "a value cannot be typed without \(key)") }
        shot("ios_12_value_keyboard")
        tap("firstScan")
        waitFor(text: "Scan 1: ")
        hideKeyboard()
        shot("ios_03_scan")
        tap(coins)

        type("99999", into: "newValue")
        tap("write")
        waitFor(id: "confirm")
        shot("ios_04_confirm")
        tap("confirm")
        waitFor(text: "Write verified")
        shot("ios_05_written")

        // Leave the app for a while: it must still be alive and connected afterwards.
        XCUIDevice.shared.press(.home)
        sleep(8)
        app.activate()
        waitFor(text: "127.0.0.1 · eboot.bin")
        shot("ios_06_returned")
        showTab("CONNECT")
        waitFor(text: "Connected")

        // The link to a server on the same Mac, for the record.
        openTool("DIAGNOSTICS")
        tap("pingTest")
        waitFor(id: "pingResult")
        print("Latency test: \(element("pingResult").label)")
        shot("ios_10_diagnostics")
    }

    /// The watchpoint waits for a hit that never comes here; leaving the app must release the game.
    func testLeavingTheAppReleasesTheDebugger() {
        connect()
        openTool("WATCH")
        type("500120", into: "wpAddress")
        tap("wpStart")
        tap("confirm")
        waitFor(id: "wpStop")
        shot("ios_07_watching")
        XCUIDevice.shared.press(.home)
        sleep(8)
        app.activate()
        waitFor(text: "Game resumed")
        sleep(3) // until then iOS may still show its own picture of the app from before
        shot("ios_08_released")
    }

    /// Saving a file goes through the system's own dialog.
    func testExportOpensTheFilesDialog() {
        connect()
        showTab("ADDRESSES")
        tap("addManual")
        type("500120", into: "watchAddress")
        // The keyboard makes the page shorter; the toolbar and the tabs stay where they are.
        shot("ios_09_keyboard")
        XCTAssertTrue(element("tabCount").isHittable && element("newTab").isHittable, "the keyboard moved the toolbar away")
        let keyboard = app.keyboards.firstMatch.frame.minY
        XCTAssertLessThanOrEqual(element("watchAddress").frame.maxY, keyboard, "the text field is under the keyboard")
        tap("watchAdd")
        waitFor(text: "5000")
        hideKeyboard()
        app.buttons["Export"].firstMatch.tap()
        let save = app.buttons["Save"].firstMatch
        XCTAssertTrue(save.waitForExistence(timeout: 30), "no system dialog")
        shot("ios_11_files_dialog")
        save.tap()
        waitFor(text: "Address list exported")
    }

    // MARK: - Steps

    private func connect() {
        showTab("CONNECT") // the tabs of the previous test are still there
        waitFor(id: "connect")
        shot("ios_01_start")
        type("127.0.0.1", into: "host")
        type(environment["MOCK_PORT"] ?? "7440", into: "port")
        tap("connect")
        waitFor(text: "granted")
        waitFor(text: "127.0.0.1 · eboot.bin")
    }

    /// Switches to an open tab through the page that shows all of them: in the strip it may be out of sight.
    private func showTab(_ tool: String) {
        tap("tabCount")
        tap("overviewCard-\(tool)")
    }

    /// Opens a tool from the page behind "+". Tools below the screen do not exist until the page is scrolled to them.
    private func openTool(_ tool: String) {
        tap("newTab")
        waitFor(id: "toolLauncher")
        let card = element("tool-\(tool)")
        for _ in 0..<6 where !(card.exists && card.isHittable) { app.swipeUp(velocity: .slow) }
        card.tap()
    }

    private func element(_ id: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: id).firstMatch
    }

    private func waitFor(id: String, timeout: TimeInterval = 40) {
        XCTAssertTrue(element(id).waitForExistence(timeout: timeout), "\(id) did not appear")
    }

    private func waitFor(text: String, timeout: TimeInterval = 40) {
        let match = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ OR value CONTAINS %@", text, text)).firstMatch
        XCTAssertTrue(match.waitForExistence(timeout: timeout), "\"\(text)\" did not appear")
    }

    /// Taps an element, scrolling down to it when it is below the screen or under the keyboard.
    private func tap(_ id: String) {
        waitFor(id: id)
        let target = element(id)
        if !target.isHittable { hideKeyboard() }
        for _ in 0..<6 where !target.isHittable { app.swipeUp(velocity: .slow) }
        target.tap()
    }

    private func type(_ text: String, into id: String) {
        tap(id)
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), "no keyboard for \(id)")
        app.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 12) + text)
    }

    /// A tap on the empty part of the toolbar, as a person would do: the number pad has no key for it.
    private func hideKeyboard() {
        guard app.keyboards.firstMatch.exists else { return }
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.08)).tap()
        _ = app.keyboards.firstMatch.waitForNonExistence(timeout: 5)
    }

    private func shot(_ name: String) {
        guard let folder = environment["SCREENSHOTS"] else { return }
        let file = name.filter { $0.isLetter || $0.isNumber || $0 == "_" } + ".png"
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: folder).appendingPathComponent(file))
    }
}
