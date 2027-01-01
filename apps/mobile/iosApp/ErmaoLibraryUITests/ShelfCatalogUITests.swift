import XCTest

@MainActor
final class ShelfCatalogUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    func testShelfRootAndScopeRemainInShelvesTab() {
        let app = XCUIApplication()
        let isLive = ProcessInfo.processInfo.environment["ERMAO_UI_TEST_LIVE_SHELVES"] == "1"
        if !isLive {
            app.launchEnvironment["ERMAO_UI_TEST_CONTENT_FIXTURE"] = "1"
            app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        }
        app.launch()
        let shelves = app.buttons["tab-select-shelves"]
        XCTAssertTrue(shelves.waitForExistence(timeout: 15))
        shelves.tap()
        XCTAssertTrue(app.buttons["shelves.scope.all"].waitForExistence(timeout: 15))
        let initial = XCTAttachment(screenshot: app.screenshot())
        initial.name = isLive ? "shelves-live-root" : "shelves-fixture-root"; initial.lifetime = .keepAlways; add(initial)
        app.buttons["shelves.scope.collections"].tap()
        XCTAssertTrue(shelves.isSelected)
        let collection = XCTAttachment(screenshot: app.screenshot())
        collection.name = isLive ? "shelves-live-collections" : "shelves-fixture-collections"; collection.lifetime = .keepAlways; add(collection)
        app.buttons["shelves.scope.all"].tap()
    }

    func testCollectionPushSearchAndShelfBookNavigation() {
        let app = XCUIApplication()
        app.launchEnvironment["ERMAO_UI_TEST_CONTENT_FIXTURE"] = "1"
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        let tab = app.buttons["tab-select-shelves"]
        XCTAssertTrue(tab.waitForExistence(timeout: 10)); tab.tap()
        let plan = app.buttons["shelf.row.plan"]
        XCTAssertTrue(plan.waitForExistence(timeout: 10)); plan.tap()
        let member = app.buttons["shelf.row.to-read"]
        XCTAssertTrue(member.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["shelf.row.favorites"].exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "shelves-fixture-collection"; attachment.lifetime = .keepAlways; add(attachment)
        member.tap()
        let book = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Pride and Prejudice")).firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 10)); book.tap()
        XCTAssertTrue(app.scrollViews["work.detail.screen"].waitForExistence(timeout: 10))
        XCTAssertTrue(tab.isSelected)
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(book.waitForExistence(timeout: 10))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(member.waitForExistence(timeout: 10))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(plan.waitForExistence(timeout: 10))
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5)); search.tap(); search.typeText("not-a-shelf")
        XCTAssertTrue(app.staticTexts["No matching shelves"].waitForExistence(timeout: 5))
    }

    func testShelfFilterAppliesToBooksAndCanBeClearedAfterReturningFromDetail() {
        let app = openFixtureShelves()
        let shelf = app.buttons["shelf.row.to-read"]
        XCTAssertTrue(shelf.waitForExistence(timeout: 10))
        shelf.tap()
        let display = app.buttons["shelves.display"]
        XCTAssertTrue(display.waitForExistence(timeout: 5))
        display.tap()
        let list = app.buttons["books.mode.list"]
        XCTAssertTrue(list.waitForExistence(timeout: 5))
        list.tap()
        app.buttons["library.filter.action"].tap()
        let reading = app.buttons["books.status.READING"]
        XCTAssertTrue(reading.waitForExistence(timeout: 5))
        reading.tap()
        app.buttons["books.status.apply"].tap()
        XCTAssertTrue(list.waitForExistence(timeout: 5))
        app.buttons["panel.close"].firstMatch.tap()
        let book = app.buttons["work.pride-and-prejudice"]
        XCTAssertTrue(book.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["work.earthsea"].exists)
        book.tap()
        XCTAssertTrue(app.scrollViews["work.detail.screen"].waitForExistence(timeout: 10))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        let clear = app.buttons["books.status.remove"]
        XCTAssertTrue(clear.waitForExistence(timeout: 5))
        clear.tap()
        XCTAssertTrue(app.buttons["work.earthsea"].waitForExistence(timeout: 5))
    }

    func testAddBookFromEmptyShelfToolbar() {
        let app = openFixtureShelves()
        XCTAssertTrue(app.buttons["shelf.row.to-read"].waitForExistence(timeout: 10))
        app.buttons["shelves.create"].tap()
        let name = app.textFields["shelves.create.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Weekend")
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(name.value as? String, "Weekend")
        let submit = app.buttons["shelves.create.submit"]
        XCTAssertTrue(submit.isHittable)
        submit.tap()
        XCTAssertTrue(app.navigationBars["Weekend"].waitForExistence(timeout: 10))
        let addBook = app.buttons["shelves.addBook"]
        XCTAssertTrue(addBook.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["shelves.refresh"].exists)
        let toolbar = XCTAttachment(screenshot: app.screenshot())
        toolbar.name = "empty-shelf-toolbar"
        toolbar.lifetime = .keepAlways
        add(toolbar)
        addBook.tap()
        let book = app.buttons["work.pride-and-prejudice"]
        XCTAssertTrue(book.waitForExistence(timeout: 10))
        book.tap()
        XCTAssertTrue(app.buttons["panel.close"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(book.waitForExistence(timeout: 10))
        XCTAssertTrue(app.navigationBars["Weekend"].exists)
        XCTAssertFalse(app.scrollViews["work.detail.screen"].exists)
    }

    func testCollectionMemberSelectionKeepsDraftWhenClosingOnlyTheChild() {
        let app = openFixtureShelves()
        XCTAssertTrue(app.buttons["shelf.row.to-read"].waitForExistence(timeout: 10))
        app.buttons["shelves.create"].tap()
        let kind = app.buttons["shelves.create.collection"]
        XCTAssertTrue(kind.waitForExistence(timeout: 5))
        kind.tap()
        let name = app.textFields["shelves.create.name"]
        XCTAssertEqual(name.placeholderValue, "Required")
        XCTAssertEqual(name.label, "Name")
        let description = app.descendants(matching: .any)["shelves.create.description"]
        XCTAssertTrue(description.waitForExistence(timeout: 5))
        XCTAssertEqual(description.placeholderValue, "Optional")
        XCTAssertEqual(description.label, "Description")
        name.tap()
        name.typeText("Weekend")
        // XCTest switches input methods while typing and the sheet moves with the keyboard.
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        let choose = app.buttons["shelves.members.open"]
        choose.tap()
        let shelf = app.buttons["shelves.member.to-read"]
        XCTAssertTrue(shelf.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["shelves.member.plan"].exists)
        shelf.tap()
        app.buttons["shelves.member.reading"].tap()
        app.buttons["panel.close"].firstMatch.tap()
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        XCTAssertEqual(name.value as? String, "Weekend")
        choose.tap()
        XCTAssertTrue(shelf.waitForExistence(timeout: 5))
        XCTAssertTrue(shelf.isSelected)
        XCTAssertTrue(app.buttons["shelves.member.reading"].isSelected)
        app.buttons["panel.close"].firstMatch.tap()
        let submit = app.buttons["shelves.create.submit"]
        XCTAssertTrue(submit.waitForExistence(timeout: 5))
        submit.tap()
        XCTAssertTrue(app.navigationBars["Weekend"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["shelf.row.to-read"].exists)
        XCTAssertFalse(app.buttons["shelf.row.favorites"].exists)
    }

    private func openFixtureShelves() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["ERMAO_UI_TEST_CONTENT_FIXTURE"] = "1"
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        let tab = app.buttons["tab-select-shelves"]
        XCTAssertTrue(tab.waitForExistence(timeout: 10))
        tab.tap()
        return app
    }
}
