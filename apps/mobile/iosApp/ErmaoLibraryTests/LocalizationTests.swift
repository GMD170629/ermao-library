import Foundation
import XCTest
import ErmaoShared
@testable import ErmaoLibrary

final class LocalizationTests: XCTestCase {
    func testCurrentManagementMenusHideRecognitionAndKeepStandaloneCoverActions() {
        for kind in ManagementObject.entries {
            for canManage in [false, true] {
                let actions = PublicKt.managementMenuItems(
                    kind: kind, canManage: canManage,
                    kindleSendAvailable: true, hasRepresentativeResource: true
                ).map { $0.action.name }
                XCTAssertFalse(actions.contains("Recognize"))
                XCTAssertEqual(actions.contains("UploadCover"), canManage && kind == .resource)
                XCTAssertEqual(actions.contains("Regenerate"), canManage)
            }
        }
    }

    func testNativeManagementPresentationFollowsSharedState() {
        for phase in ManagementPhase.entries {
            let native = nativeManagementPresentation(for: phase.presentation)
            XCTAssertEqual(native.presentsSheet, phase.presentation == .sheet)
        }
        for phase in [ManagementPhase.menu, .loading, .loadfailed, .executing, .closed] {
            XCTAssertEqual(nativeManagementPresentation(for: phase.presentation), .none)
        }
        XCTAssertEqual(nativeManagementPresentation(for: ManagementPhase.editing.presentation), .sheet)
        XCTAssertEqual(nativeManagementPresentation(for: ManagementPhase.deleteconfirmation.presentation), .deleteConfirmation)
    }

    func testNativeManagementMenuStatusBelongsOnlyToTheInvokedTargetAndAction() {
        let target = NativeManagementTarget.book("book-1", "Book")
        let execution = NativeManagementMenuExecution(
            key: NativeManagementActionKey(target: target, action: .regenerate),
            status: .running
        )

        XCTAssertEqual(
            nativeManagementMenuItemStatus(execution: execution, target: target, action: .regenerate),
            .running
        )
        XCTAssertEqual(
            nativeManagementMenuItemStatus(
                execution: NativeManagementMenuExecution(key: execution.key, status: .failed),
                target: target,
                action: .regenerate
            ),
            .failed
        )
        XCTAssertEqual(
            nativeManagementMenuItemStatus(execution: execution, target: target, action: .rescan),
            .idle
        )
        XCTAssertEqual(
            nativeManagementMenuItemStatus(
                execution: execution,
                target: .book("book-2", "Other"),
                action: .regenerate
            ),
            .idle
        )
    }

    func testNativeManagementTagInputMatchesWebParsingAndDeduplication() {
        XCTAssertEqual(
            nativeManagementTagValues("历史, 科幻；新品\n漫画"),
            ["历史", "科幻", "新品", "漫画"]
        )
        XCTAssertEqual(
            nativeManagementTagValues("Sci-Fi； sci fi；ＳＣＩ－ＦＩ"),
            ["Sci-Fi"]
        )
        XCTAssertEqual(
            nativeManagementStoredTagValues("带,逗号的标签\n第二个"),
            ["带,逗号的标签", "第二个"]
        )
        XCTAssertEqual(
            nativeManagementMergedTagValues(current: ["青春文学"], input: "历史，新品"),
            ["青春文学", "历史", "新品"]
        )
    }

    func testCompatibilityCopyReflectsTheActualFailure() {
        XCTAssertEqual(
            ServerCompatibilityCopy.resolve(reasonCode: "CLIENT_UPDATE_REQUIRED"),
            ServerCompatibilityCopy(
                titleKey: "server.compatibility.appUpdate.title",
                messageKey: "server.compatibility.appUpdate.message"
            )
        )
        XCTAssertEqual(
            ServerCompatibilityCopy.resolve(reasonCode: "UNSUPPORTED_READER_SCHEMA"),
            ServerCompatibilityCopy(
                titleKey: "server.compatibility.serverUpdate.title",
                messageKey: "server.compatibility.serverUpdate.message"
            )
        )
        XCTAssertEqual(
            ServerCompatibilityCopy.resolve(reasonCode: "UNEXPECTED_SERVICE"),
            ServerCompatibilityCopy(
                titleKey: "server.compatibility.invalidResponse.title",
                messageKey: "server.compatibility.invalidResponse.message"
            )
        )
    }

    func testRequiredStringsExistInEnglishAndSimplifiedChinese() throws {
        var keys = [
            "reader.error.PUBLICATION_UNAVAILABLE",
            "reader.error.UNAUTHORIZED",
            "reader.error.FORBIDDEN",
            "reader.error.PUBLICATION_RESPONSE_INVALID",
            "reader.error.SERVER_UNAVAILABLE",
            "reader.error.REQUEST_TIMEOUT",
            "reader.error.TLS_FAILURE",
            "reader.error.RATE_LIMITED",
            "reader.error.PUBLICATION_TXT_NUL_CHARACTER",
            "reader.error.PUBLICATION_TXT_ENCODING_UNSUPPORTED",
            "reader.error.PUBLICATION_TXT_EMPTY",
            "reader.download.preparing",
            "reader.download.failed",
            "reader.download.transferring",
            "reader.download.queued",
            "reader.download.paused",
            "reader.download.cancel",
            "reader.error.PUBLICATION_TOO_LARGE",
            "server.empty.title",
            "server.add.action",
            "server.tls.risk.title",
            "server.tls.ignore.action",
            "server.incompatible.title",
            "server.compatibility.appUpdate.title",
            "server.compatibility.appUpdate.message",
            "server.compatibility.serverUpdate.title",
            "server.compatibility.serverUpdate.message",
            "server.compatibility.invalidResponse.title",
            "server.compatibility.invalidResponse.message",
            "setup.required.title",
            "setup.submit.action",
            "setup.confirmPassword.mismatch",
            "setup.field.invalid",
            "auth.login.action",
            "mobile_address",
            "mobile_invalid_address",
            "mobile_scan",
            "mobile_fnos",
            "mobile_account",
            "mobile_manage_servers",
            "mobile_brand",
            "mobile_show_password",
            "mobile_hide_password",
            "auth.credentials.storageFailed.title",
            "auth.credentials.storageFailed.message",
            "auth.invalidCredentials",
            "auth.accountDisabled.message",
            "common.operationFailed.title",
            "common.operationFailed",
            "common.requestFailed",
            "session.unavailable.title",
            "server.saved.section",
            "server.edit.action",
            "server.delete.confirm.title",
            "server.delete.current.action",
            "server.delete.current.confirm.title",
            "server.switch.sheet.title",
            "server.tls.accept.action",
            "server.tls.restore.action",
            "me.server.manage",
            "me.logout.confirm.title",
            "settings.user.section",
            "settings.system.section",
            "settings.maintenance.section",
            "settings.device.section",
            "settings.emailKindle.title",
            "settings.profile.title",
            "settings.profile.subtitle",
            "settings.avatar.choose.action",
            "settings.avatar.error.tooLarge",
            "settings.security.title",
            "settings.security.subtitle",
            "settings.security.account.tab",
            "settings.field.optional",
            "settings.security.account.unchanged",
            "settings.security.password.tab",
            "settings.security.currentPassword.maximum",
            "settings.security.newPassword.maximum",
            "settings.security.changePassword.action",
            "settings.security.purgeFailed",
            "settings.profile.name.maximum",
            "settings.error.currentPassword.title",
            "settings.error.currentPassword.message",
            "settings.error.accountInUse.title",
            "settings.error.accountInUse.message",
            "settings.error.newPasswordMustDiffer.title",
            "settings.error.newPasswordMustDiffer.message",
            "settings.error.referenceCode",
            "settings.error.server",
            "settings.language.title",
            "settings.language.zhCN",
            "settings.language.enUS",
            "settings.server.current",
            "settings.about.title",
            "settings.about.serverVersion",
            "settings.about.serverVersion.retry.hint",
            "settings.status.configured",
            "settings.administration.libraryImport",
            "settings.administration.smartOrganization",
            "tab.home",
            "tab.library",
            "tab.shelves",
            "tab.me",
            "work.listening.progress",
            "home.recentReading.title",
            "home.recentAdded.title",
            "library.search.works",
            "library.scope.works",
            "library.scope.series",
            "library.results.works.format",
            "library.empty.works.title",
            "library.book.accessibility.progress",
            "library.filter.title",
            "library.pagination.error",
            "facet.series.title",
            "facet.series.book.accessibility.format",
            "content.inaccessible.title",
            "work.detail.title",
            "reader.handoff.error.message",
            "work.reader.accessibility.hint",
            "reader.close",
            "reader.loading.publication",
            "reader.opening",
            "reader.toc",
            "reader.settings",
            "reader.progress",
            "reader.appearance",
            "reader.bookmark.quick",
            "reader.bookmark.add.current",
            "reader.bookmark.remove.current",
            "reader.bookmarks",
            "reader.bookmarks.pending",
            "reader.theme.day",
            "reader.theme.warm",
            "reader.theme.green",
            "reader.theme.night",
            "reader.theme.black",
            "reader.catalog.option.READER_FONT_FAMILY_OPTIONS.pingfang",
            "reader.catalog.option.READER_FONT_FAMILY_OPTIONS.songti",
            "reader.catalog.option.READER_FONT_FAMILY_OPTIONS.kaiti",
            "reader.catalog.option.READER_PAGE_MARGIN_OPTIONS.narrow",
            "reader.catalog.option.READER_PAGE_MARGIN_OPTIONS.standard",
            "reader.catalog.option.READER_PAGE_MARGIN_OPTIONS.wide",
            "reader.catalog.option.READER_PROGRESS_STYLE_OPTIONS.auto",
            "reader.catalog.option.READER_PROGRESS_STYLE_OPTIONS.percent",
            "reader.catalog.option.READER_PROGRESS_STYLE_OPTIONS.position",
            "reader.catalog.option.READER_PROGRESS_STYLE_OPTIONS.remaining",
            "reader.catalog.option.READER_PROGRESS_STYLE_OPTIONS.hidden",
            "reader.catalog.inputBindings",
            "reader.input.swap",
            "reader.input.restore_cell",
            "reader.catalog.option.READER_TEXT_SPREAD_MODE_OPTIONS.auto",
            "reader.catalog.option.READER_TEXT_SPREAD_MODE_OPTIONS.single",
            "reader.catalog.option.READER_TEXT_SPREAD_MODE_OPTIONS.double",
            "reader.catalog.option.READER_TEXT_ALIGN_OPTIONS.publisher",
            "reader.catalog.option.READER_TEXT_ALIGN_OPTIONS.left",
            "reader.catalog.option.READER_TEXT_ALIGN_OPTIONS.justify",
            "reader.catalog.reset",
            "reader.restore.warning.message",
            "reader.resume.prompt.format",
            "reader.resume.return",
            "reader.resume.returnFailed",
            "work.chapter.current",
            "work.chapter.read",
            "work.downloadManagement.title",
            "work.downloadManagement.empty",
            "work.downloadManagement.select",
            "work.downloadManagement.done",
            "work.downloadManagement.actions",
            "work.downloadManagement.clearSelection",
            "work.downloadManagement.selectedCount",
            "work.downloadManagement.selectAll",
            "work.downloadManagement.feedback.accepted",
            "work.downloadManagement.feedback.completed",
            "work.downloadManagement.feedback.failed",
            "work.downloadManagement.feedback.skipped",
            "work.downloadManagement.folder.collapse",
            "work.downloadManagement.folder.expand",
            "work.downloadManagement.load.error",
            "work.downloadManagement.more",
            "work.downloadManagement.open",
            "work.downloadManagement.pause",
            "work.downloadManagement.pause.count",
            "work.downloadManagement.remove",
            "work.downloadManagement.remove.count",
            "work.downloadManagement.remove.confirm.action",
            "work.downloadManagement.remove.confirm.message",
            "work.downloadManagement.remove.confirm.title",
            "work.downloadManagement.resume",
            "work.downloadManagement.resume.count",
            "work.downloadManagement.retry",
            "work.downloadManagement.retry.count",
            "work.downloadManagement.download",
            "work.downloadManagement.download.count",
            "work.downloadManagement.selection.all",
            "work.downloadManagement.selection.mixed",
            "work.downloadManagement.selection.none",
            "work.downloadManagement.status.completed",
            "work.downloadManagement.status.downloading",
            "work.downloadManagement.status.failedRetryable",
            "work.downloadManagement.status.failedTerminal",
            "work.downloadManagement.status.invalidLocal",
            "work.downloadManagement.status.notDownloaded",
            "work.downloadManagement.status.paused",
            "work.downloadManagement.status.queued",
            "work.downloadManagement.status.unavailable",
            "work.downloadManagement.volumeCount",
            "reader.save.failure.message",
            "reader.error.CORRUPT_FILE",
            "reader.error.PUBLICATION_DRM_UNSUPPORTED",
            "reader.error.PERSISTENCE_FAILED",
            "reader.error.PDF_RANGE_UNSUPPORTED",
            "reader.error.PDF_RANGE_INVALID",
            "reader.error.PDF_RESOURCE_CHANGED",
            "reader.error.PDF_CACHE_IO",
            "reader.error.PDF_INVALID",
            "reader.error.PDF_PAGE_LOAD_FAILED",
            "reader.error.PDF_RENDER_FAILED",
            "reader.pdf.page.description",
            "nativeManagement.appliedFields",
            "nativeManagement.skippedFields",
            "nativeManagement.coverResult.applied",
            "nativeManagement.coverResult.notSelected",
            "nativeManagement.coverResult.failed",
            "nativeManagement.notice.refreshFailed",
            "nativeManagement.readingStatus",
            "nativeManagement.failure.General",
            "nativeManagement.current %@",
            "nativeManagement.candidate %@",
            "nativeManagement.sourceCount %lld",
        ]
        keys += ManagementField.entries.map { "nativeManagement.field.\($0.wireName)" }
        keys += ManagementSaveStage.entries.map { "nativeManagement.failure.\($0.name)" }
        keys += ["saved", "queued", "alreadyQueued", "deleted", "metadataPartial"].map { "nativeManagement.notice.\($0)" }
        for kind in ManagementObject.entries {
            for completed in [false, true] {
                keys += ManagementAction.entries.map { managementActionKey($0.name, kind: kind, completed: completed) }
            }
        }

        for locale in ["en", "zh-Hans"] {
            let localizationPath = try XCTUnwrap(
                Bundle.main.path(forResource: locale, ofType: "lproj"),
                "Missing \(locale) localization bundle"
            )
            let bundle = try XCTUnwrap(Bundle(path: localizationPath))
            for key in keys {
                let localized = bundle.localizedString(forKey: key, value: nil, table: nil)
                XCTAssertNotEqual(localized, key, "Missing \(key) in \(locale)")
                XCTAssertFalse(localized.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
    }

    func testDynamicReaderOptionLabelsUseLocalizedRuntimeKeys() throws {
        let expectations = [
            (locale: "en", key: "reader.theme.warm", value: "Warm"),
            (locale: "en", key: "reader.catalog.option.READER_FONT_FAMILY_OPTIONS.pingfang", value: "PingFang"),
            (locale: "en", key: "reader.catalog.option.READER_PAGE_MARGIN_OPTIONS.standard", value: "Standard"),
            (locale: "zh-Hans", key: "reader.theme.warm", value: "暖色"),
            (locale: "zh-Hans", key: "reader.catalog.option.READER_FONT_FAMILY_OPTIONS.pingfang", value: "苹方"),
            (locale: "zh-Hans", key: "reader.catalog.option.READER_PAGE_MARGIN_OPTIONS.standard", value: "标准"),
        ]

        for expectation in expectations {
            let localizationPath = try XCTUnwrap(
                Bundle.main.path(forResource: expectation.locale, ofType: "lproj")
            )
            let bundle = try XCTUnwrap(Bundle(path: localizationPath))
            XCTAssertEqual(
                localizedAppString(expectation.key, bundle: bundle),
                expectation.value
            )
        }
    }

    func testEveryReaderCatalogRuntimeKeyResolvesForTheActiveAppLocale() {
        var labels: [(key: String, chinese: String, english: String)] = []
        labels += ReaderSettingsCatalog.shared.sections
            .filter { !$0.chinese.isEmpty || !$0.english.isEmpty }
            .map { ($0.key, $0.chinese, $0.english) }
        labels += ReaderSettingsCatalog.shared.settings.map { ($0.key, $0.chinese, $0.english) }
        labels += ReaderSettingsCatalog.shared.settings.flatMap { setting in
            setting.options.map { ($0.key, $0.chinese, $0.english) }
        }

        labels += ReaderPreferenceFields.shared.presets.map { ($0.key, $0.chinese, $0.english) }
        labels += ReaderSettingsCatalog.shared.availabilityReasons.values
            .filter { ReaderPreferenceFields.shared.explainUnavailable.contains($0.id) }
            .map { ($0.key, $0.chinese, $0.english) }

        for label in labels {
            let chinese = localizedAppString(
                label.key,
                locale: Locale(identifier: "zh-Hans-CN")
            )
            XCTAssertEqual(chinese, label.chinese, "Unresolved Simplified Chinese key: \(label.key)")
            XCTAssertNotEqual(chinese, label.key)

            let english = localizedAppString(
                label.key,
                locale: Locale(identifier: "en-US")
            )
            XCTAssertEqual(english, label.english, "Unresolved English key: \(label.key)")
            XCTAssertNotEqual(english, label.key)
        }
    }
    func testAppDoesNotShipUnavailableSettingOrPlaceholderCopy() {
        let removed = ReaderSettingsCatalog.shared.availabilityReasons.values
            .filter { !ReaderPreferenceFields.shared.explainUnavailable.contains($0.id) }.map(\.key) + [
            "reader.tapZones.reversed", "reader.pdf.zoom.fit", "reader.catalog.quickFontSize",
            "reader.catalog.unavailable", "reader.settings.swipeFixed", "reader.settings.negativeSpacingRetained",
            "reader.settings.contextUnavailable", "reader.pdf.fit.unavailable", "reader.handoff.unavailable.title",
            "reader.handoff.localUnavailable.message", "reader.handoff.streamUnavailable.message",
            "work.reader.unavailable.message", "work.action.edit.unavailable", "work.action.setCover.unavailable",
            "work.action.download.unavailable", "work.action.readingStatus.unavailable", "work.action.shelf.unavailable",
        ]
        for locale in [Locale(identifier: "zh-Hans-CN"), Locale(identifier: "en-US")] {
            for key in removed {
                XCTAssertEqual(localizedAppString(key, locale: locale), key, "Obsolete copy still ships: \(key)")
            }
        }
    }

    func testOperationFeedbackResolvesRuntimeKeysInTheActiveAppLanguage() {
        let notices = ["saved", "queued", "alreadyQueued", "deleted", "metadataPartial", "refreshFailed"]
        for notice in notices {
            let key = "nativeManagement.notice.\(notice)"
            for identifier in ["zh-CN", "en-US"] {
                let message = localizedAppString(key, locale: Locale(identifier: identifier))
                XCTAssertNotEqual(message, key)
                XCTAssertFalse(message.contains("%@"))
                XCTAssertFalse(message.isEmpty)
            }
        }
        XCTAssertEqual(localizedAppString("nativeManagement.notice.saved", locale: Locale(identifier: "zh-CN")), "已保存")
        XCTAssertEqual(localizedAppString("nativeManagement.notice.saved", locale: Locale(identifier: "en-US")), "Saved")
    }

}
