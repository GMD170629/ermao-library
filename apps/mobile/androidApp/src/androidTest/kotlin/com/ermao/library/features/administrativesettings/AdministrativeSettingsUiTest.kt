package com.ermao.library.features.administrativesettings

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ermao.library.ui.theme.WarmPageTheme
import com.ermao.library.visual.saveFixtureDisplay
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdministrativeSettingsUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun userCreationIncludesLibraryAndManualImportGrantsInTheSaveCommand() {
        var command: AdministrativeCommand? = null
        compose.setContent {
            WarmPageTheme {
                UserEditScreen(
                    state = AdministrativePageState(AdministrativePagePhase.Content,
                        UserEditorSnapshot(null, false, false, emptySet(), listOf(AccessSource("library-1", "Library one", "/library/one", null, false))),
                        null, false),
                    locale = AdministrativeLocale.EnUs, onCommand = { command = it }, onRetry = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText("Name").performTextInput("Reader")
        compose.onNodeWithText("Account (1–16 characters)").performTextInput("读者 A")
        compose.onNodeWithText("Initial password").performTextInput("1234567890")
        compose.onNodeWithText(AdministrativeCopy.ManualImports.text(AdministrativeLocale.EnUs)).performScrollTo().performClick()
        compose.onNodeWithText("Library one").performScrollTo().performClick()
        compose.onNodeWithTag("administrative-save-SaveUser").performClick()
        compose.runOnIdle {
            val saved = command as AdministrativeCommand.SaveUser
            assertTrue(saved.draft.canViewManualImports)
            assertTrue(saved.draft.sourceIds == setOf("library-1"))
            assertTrue(saved.draft.locale == AdministrativeLocale.ZhCn)
        }
    }

    @Test
    fun opdsCopyUsesTheSavedCatalogAddress() {
        val catalog = "https://books.example/base/opds/v1.2/catalog"
        var copied: String? = null
        compose.setContent {
            WarmPageTheme {
                OpdsScreen(
                    state = AdministrativePageState(
                        phase = AdministrativePagePhase.Content,
                        snapshot = OpdsSnapshot(true, true, "https://books.example/base", catalog),
                        failure = null,
                        mutationInFlight = false,
                    ),
                    locale = AdministrativeLocale.EnUs,
                    onCopy = { copied = it },
                    onCommand = {}, onRetry = {}, onBack = {},
                )
            }
        }
        compose.onNodeWithText(catalog).assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy catalog URL").performClick()
        org.junit.Assert.assertEquals(catalog, copied)
        compose.onNodeWithContentDescription("View catalog URL").performClick()
        compose.onNodeWithText(catalog).assertIsDisplayed()
    }

    @Test
    fun personalKindleFormShowsSenderWithoutOfferingSystemSettings() {
        var command: AdministrativeCommand? = null
        compose.setContent {
            WarmPageTheme {
                KindleSettingsScreen(
                    state = AdministrativePageState(
                        phase = AdministrativePagePhase.Content,
                        snapshot = KindleSettings("kindle@example.test", smtpConfigured = true, senderEmail = "sender@example.test"),
                        failure = null,
                        mutationInFlight = false,
                    ),
                    locale = AdministrativeLocale.EnUs,
                    onCommand = { command = it },
                    onRetry = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Send to Kindle").assertIsDisplayed()
        compose.onNodeWithTag("administrative-email-tabs").assertDoesNotExist()
        compose.onNodeWithText("SMTP host").assertDoesNotExist()
        compose.onNodeWithText("Kindle email address").assertIsDisplayed()
        val sender = compose.onNodeWithText("sender@example.test").getUnclippedBoundsInRoot()
        val label = compose.onNodeWithText("Sender email").getUnclippedBoundsInRoot()
        val inline = sender.top < label.bottom && sender.bottom > label.top
        assertTrue(
            "A value must fit beside its label or move to the leading edge underneath it",
            if (inline) sender.height <= label.height else abs(sender.left.value - label.left.value) < 1f,
        )
        saveFixtureDisplay("settings-ui", "kindle")
        compose.onNodeWithText("kindle@example.test").performTextReplacement("new@example.test")
        compose.onNodeWithTag("administrative-save-SaveKindle").performClick()
        compose.runOnIdle {
            val saved = command as AdministrativeCommand.SaveKindle
            assertTrue(saved.settings.recipient == "new@example.test")
            assertTrue(saved.ownerRoute.tab == EmailKindleTab.Kindle)
        }
    }

    @Test
    fun outgoingMailKeepsTestAndSaveOnTheSystemRoute() {
        val commands = mutableListOf<AdministrativeCommand>()
        compose.setContent {
            WarmPageTheme {
                SmtpSettingsScreen(
                    state = AdministrativePageState(
                        phase = AdministrativePagePhase.Content,
                        snapshot = SmtpSettings(
                            host = "smtp.example.test",
                            port = 587,
                            encryption = SmtpEncryption.StartTls,
                            senderEmail = "sender@example.test",
                            username = "sender@example.test",
                            passwordConfigured = true,
                            senderName = "Library",
                            maximumAttachmentMegabytes = 20.0,
                        ),
                        failure = null,
                        mutationInFlight = false,
                    ),
                    locale = AdministrativeLocale.EnUs,
                    onCommand = { commands.add(it) },
                    onRetry = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Outgoing mail (SMTP)").assertIsDisplayed()
        compose.onNodeWithText("Me").assertDoesNotExist()
        compose.onNodeWithTag("administrative-email-tabs").assertDoesNotExist()
        compose.onNodeWithText("Kindle email address").assertDoesNotExist()
        compose.onNodeWithText("SMTP host").assertIsDisplayed()
        saveFixtureDisplay("settings-ui", "smtp")
        compose.onNodeWithText("smtp.example.test").performTextReplacement("mail.example.test")
        compose.onNodeWithText("587").performTextReplacement("465")
        val encryption = compose.onNodeWithTag("administrative-choice-Encryption")
        encryption.performScrollTo().performClick()
        compose.onNodeWithTag("settings-choice-Encryption-1").assertIsSelected()
        saveFixtureDisplay("settings-ui", "smtp-encryption")
        compose.onNode(hasTestTag("settings-action-close") and hasAnyAncestor(hasTestTag("settings-choice-sheet")))
            .performClick()
        compose.onNodeWithTag("settings-choice-sheet").assertDoesNotExist()
        encryption.performScrollTo().performClick()
        compose.onNodeWithTag("settings-choice-Encryption-1").assertIsSelected()
        compose.onNodeWithTag("settings-choice-Encryption-2").performClick()
        compose.onNodeWithText("mail.example.test").assertExists()
        compose.onNodeWithText("465").assertExists()
        compose.onNodeWithTag("settings-choice-sheet").assertDoesNotExist()
        compose.runOnIdle { assertTrue(commands.isEmpty()) }
        compose.onNodeWithText("Send test email").performScrollTo().performClick()
        compose.onNodeWithTag("administrative-save-SaveSmtp").performClick()
        compose.runOnIdle {
            assertTrue(commands.size == 2)
            assertTrue((commands.first() as AdministrativeCommand.TestSmtp).settings.host == "mail.example.test")
            val saved = (commands.last() as AdministrativeCommand.SaveSmtp).settings
            assertTrue(saved.host == "mail.example.test")
            assertTrue(saved.port == 465 && saved.encryption == SmtpEncryption.Tls)
            assertTrue(commands.all { it.ownerRoute == AdministrativeSettingsRoute.EmailKindle(EmailKindleTab.Smtp) })
        }
    }

    @Test
    fun smtpFormStaysInPlaceAfterFlingingToEitherEnd() {
        var dismissals = 0
        compose.setContent {
            WarmPageTheme {
                SmtpSettingsScreen(
                    state = AdministrativePageState(
                        AdministrativePagePhase.Content,
                        SmtpSettings("", 587, SmtpEncryption.StartTls, "", "", false, "", null),
                        null, false,
                    ),
                    locale = AdministrativeLocale.ZhCn,
                    onCommand = { error("Scrolling must not submit the form") },
                    onRetry = {},
                    onBack = { dismissals++ },
                )
            }
        }
        val body = compose.onNodeWithTag("settings-page-scroll")
        val title = compose.onNodeWithText("发件服务（SMTP）")
        val save = compose.onNodeWithTag("administrative-save-SaveSmtp")
        val titleTop = title.getUnclippedBoundsInRoot().top
        val saveTop = save.getUnclippedBoundsInRoot().top

        // Keep the clock bounded so a sheet endlessly settling between anchors fails promptly.
        fun assertSettled() {
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle { assertTrue("Scrolling the form closed the sheet", dismissals == 0) }
            repeat(6) {
                compose.mainClock.advanceTimeBy(64)
                val top = title.getUnclippedBoundsInRoot().top
                assertTrue("SMTP title moved from $titleTop to $top", abs((top - titleTop).value) < 1f)
                assertTrue(abs((save.getUnclippedBoundsInRoot().top - saveTop).value) < 1f)
            }
        }

        compose.mainClock.autoAdvance = false
        try {
            body.performTouchInput { swipeUp(startY = bottom * 0.84f, endY = bottom * 0.18f, durationMillis = 350) }
            assertSettled()
            compose.onNodeWithText("发送测试邮件").assertIsDisplayed()
            body.performTouchInput { swipeDown(startY = bottom * 0.16f, endY = bottom * 0.82f, durationMillis = 350) }
            assertSettled()
            compose.onNodeWithText("SMTP 主机").assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        body.performTouchInput { swipeDown() }
        compose.runOnIdle { assertTrue("A fresh pull from the top should dismiss once", dismissals == 1) }
    }

    @Test
    fun unconfiguredPersonalAndSystemMailKeepSeparateChineseForms() {
        val showSender = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            WarmPageTheme {
                if (showSender.value) {
                    SmtpSettingsScreen(
                        state = AdministrativePageState(
                            AdministrativePagePhase.Content,
                            SmtpSettings("", 587, SmtpEncryption.StartTls, "", "", false, "", null),
                            null,
                            false,
                        ),
                        locale = AdministrativeLocale.ZhCn,
                        onCommand = { error("Unexpected SMTP command") },
                        onRetry = {},
                        onBack = {},
                    )
                } else {
                    KindleSettingsScreen(
                        state = AdministrativePageState(
                            AdministrativePagePhase.Content,
                            KindleSettings("", smtpConfigured = false, senderEmail = ""),
                            null,
                            false,
                        ),
                        locale = AdministrativeLocale.ZhCn,
                        onCommand = { error("Unexpected Kindle command") },
                        onRetry = {},
                        onBack = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Kindle 推送").assertIsDisplayed()
        compose.onNodeWithText("Kindle 收件邮箱").assertIsDisplayed()
        compose.onNodeWithTag("administrative-save-SaveKindle").assertIsNotEnabled()
        compose.onNodeWithText("SMTP 主机").assertDoesNotExist()
        saveFixtureDisplay("settings-ui", "kindle-zh")
        compose.runOnIdle { showSender.value = true }
        compose.onNodeWithText("发件服务（SMTP）").assertIsDisplayed()
        compose.onNodeWithText("Kindle 推送").assertDoesNotExist()
        compose.onNodeWithText("SMTP 主机").assertIsDisplayed()
        compose.onNodeWithTag("administrative-save-SaveSmtp").assertIsNotEnabled()
        compose.onNodeWithText("Kindle 收件邮箱").assertDoesNotExist()
        saveFixtureDisplay("settings-ui", "smtp-zh")
        compose.onNodeWithText("发送测试邮件").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun queueFilterUsesSettingsTabsAndPreservesAllRunningFailedSemantics() {
        compose.setContent {
            WarmPageTheme {
                KindleQueueScreen(
                    state = AdministrativePageState(
                        phase = AdministrativePagePhase.Content,
                        snapshot = KindleQueueSnapshot(
                            tasks = listOf(
                                KindleTask(
                                    id = "queued-1",
                                    title = "A queued book",
                                    maskedRecipient = "k***@example.test",
                                    status = QueueStatus.Queued,
                                    createdAtLabel = "Today",
                                ),
                                KindleTask(
                                    id = "running-1",
                                    title = "A running book",
                                    maskedRecipient = "r***@example.test",
                                    status = QueueStatus.Running,
                                    createdAtLabel = "Today",
                                ),
                                KindleTask(
                                    id = "failed-1",
                                    title = "A failed book",
                                    maskedRecipient = "f***@example.test",
                                    status = QueueStatus.Failed,
                                    createdAtLabel = "Yesterday",
                                ),
                                KindleTask(
                                    id = "completed-1",
                                    title = "A completed book",
                                    maskedRecipient = "c***@example.test",
                                    status = QueueStatus.Completed,
                                    createdAtLabel = "Yesterday",
                                ),
                            ),
                        ),
                        failure = null,
                        mutationInFlight = false,
                    ),
                    locale = AdministrativeLocale.EnUs,
                    onCommand = {},
                    onRetry = {},
                    onBack = {},
                )
            }
        }

        compose.onNodeWithTag("administrative-kindle-queue-filters").assertIsDisplayed()
        val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val tabs = compose.onAllNodes(tabRole, useUnmergedTree = true)
        tabs.assertCountEquals(3)
        val bounds = (0 until 3).map { tabs[it].getUnclippedBoundsInRoot() }
        val firstWidth = bounds.first().right - bounds.first().left
        assertTrue("queue tabs must remain at least 48dp high", bounds.all { it.bottom - it.top >= 48.dp })
        assertTrue(
            "queue tabs must share one width",
            bounds.drop(1).all { abs((it.right - it.left).value - firstWidth.value) <= 1f },
        )
        tabs[0].assertIsSelected()
        compose.onNodeWithText("A queued book").assertIsDisplayed()
        compose.onNodeWithText("A running book").assertIsDisplayed()
        compose.onNodeWithText("A failed book").assertIsDisplayed()
        compose.onNodeWithText("A completed book").assertIsDisplayed()

        tabs[1].performClick().assertIsSelected()
        compose.onNodeWithText("A queued book").assertIsDisplayed()
        compose.onNodeWithText("A running book").assertIsDisplayed()
        compose.onNodeWithText("A failed book").assertDoesNotExist()
        compose.onNodeWithText("A completed book").assertDoesNotExist()

        tabs[2].performClick().assertIsSelected()
        compose.onNodeWithText("A queued book").assertDoesNotExist()
        compose.onNodeWithText("A running book").assertDoesNotExist()
        compose.onNodeWithText("A failed book").assertIsDisplayed()
        compose.onNodeWithText("A completed book").assertDoesNotExist()

        tabs[0].performClick().assertIsSelected()
        compose.onNodeWithText("A completed book").assertIsDisplayed()
    }

    @Test
    fun importTaskFilterUsesSharedTabsAndPreservesStatusGrouping() {
        compose.setContent {
            WarmPageTheme {
                ImportTasksScreen(
                    state = AdministrativePageState(
                        phase = AdministrativePagePhase.Content,
                        snapshot = ImportTasksSnapshot(
                            queueHealthy = true,
                            runningCount = 2,
                            tasks = listOf(
                                ImportTask("queued-1", "queued.epub", "/queued.epub", createdAtLabel = "Today", status = QueueStatus.Queued),
                                ImportTask("running-1", "running.epub", "/running.epub", createdAtLabel = "Today", status = QueueStatus.Running),
                                ImportTask("failed-1", "failed.epub", "/failed.epub", createdAtLabel = "Yesterday", status = QueueStatus.Failed),
                                ImportTask("completed-1", "completed.epub", "/completed.epub", createdAtLabel = "Yesterday", status = QueueStatus.Completed),
                            ),
                        ),
                        failure = null,
                        mutationInFlight = false,
                    ),
                    locale = AdministrativeLocale.EnUs,
                    onNavigate = {},
                    onCommand = {},
                    onRetry = {},
                    onBack = {},
                )
            }
        }

        val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val tabs = compose.onAllNodes(tabRole, useUnmergedTree = true)
        tabs.assertCountEquals(3)
        compose.onNodeWithText("queued.epub").assertIsDisplayed()
        compose.onNodeWithText("running.epub").assertIsDisplayed()
        compose.onNodeWithText("failed.epub").assertIsDisplayed()
        compose.onNodeWithText("completed.epub").assertIsDisplayed()

        tabs[1].performClick().assertIsSelected()
        compose.onNodeWithText("queued.epub").assertIsDisplayed()
        compose.onNodeWithText("running.epub").assertIsDisplayed()
        compose.onNodeWithText("failed.epub").assertDoesNotExist()
        compose.onNodeWithText("completed.epub").assertDoesNotExist()

        tabs[2].performClick().assertIsSelected()
        compose.onNodeWithText("queued.epub").assertDoesNotExist()
        compose.onNodeWithText("running.epub").assertDoesNotExist()
        compose.onNodeWithText("failed.epub").assertIsDisplayed()
        compose.onNodeWithText("completed.epub").assertDoesNotExist()
    }

    @Test
    fun editingUserKeepsParentPositionAndCancellingDiscardKeepsDraft() {
        val locale = AdministrativeLocale.EnUs
        val users = (1..24).map { AdministrativeUser("$it", "Reader $it", "reader$it", UserRole.Member, true, locale) }
        val routes = mutableStateListOf<AdministrativeSettingsRoute>(AdministrativeSettingsRoute.Users)
        val loaded = mutableListOf<AdministrativeSettingsRoute>()
        val context = AdministrativeSettingsContext("profile", "server", "admin", locale,
            setOf(AdministrativeCapability.ManageUsers))
        val viewModel = AdministrativeSettingsViewModel(
            repository = object : AdministrativeSettingsRepository {
                override suspend fun load(
                    context: AdministrativeSettingsContext, route: AdministrativeSettingsRoute,
                ): AdministrativeResult<AdministrativePageSnapshot> {
                    loaded += route
                    return AdministrativeResult.Content(when (route) {
                        AdministrativeSettingsRoute.Users -> UsersSnapshot(users, 1, 1, users.size)
                        is AdministrativeSettingsRoute.UserEdit ->
                            UserEditorSnapshot(users.last(), false, false, emptySet())
                        else -> error("Unexpected route $route")
                    })
                }

                override suspend fun execute(
                    context: AdministrativeSettingsContext, command: AdministrativeCommand,
                ): AdministrativeResult<AdministrativeCommandReceipt> = error("Discard must not submit $command")
            },
            context = context,
            sideEffects = AdministrativeSettingsSideEffects { error("Unexpected reauthentication") },
        )
        val actions = object : AdministrativeSettingsSystemActions {
            override fun saveExport(file: AdministrativeExportFile) = error("Unexpected export")
            override fun copyText(text: String) = error("Unexpected copy")
            override fun shareText(text: String) = error("Unexpected share")
        }
        compose.setContent {
            WarmPageTheme {
                AdministrativeSettingsDestination(
                    routes.toList(), viewModel, locale, context.capabilities, actions,
                    onNavigate = { routes.add(it) }, onReplace = { error("Unexpected replacement") },
                    onBack = { routes.removeAt(routes.lastIndex) },
                )
            }
        }
        val last = compose.onNodeWithTag("administrative-user-24")
        last.performScrollTo().assertIsDisplayed()
        val initialTop = last.getUnclippedBoundsInRoot().top
        saveFixtureDisplay("settings-ui", "users-list")
        last.performClick()
        val editing = hasAnyAncestor(hasTestTag("administrative-page-EditUser"))
        compose.onNode(editing and hasText("Reader 24")).performTextReplacement("Reader draft")
        compose.onNode(editing and hasTestTag("settings-action-close")).performClick()
        compose.onNodeWithText(AdministrativeCopy.Cancel.text(locale)).performClick()
        compose.onNodeWithText("Reader draft").assertExists()
        saveFixtureDisplay("settings-ui", "user-draft")
        compose.onNode(editing and hasTestTag("settings-action-close")).performClick()
        compose.onNodeWithText(AdministrativeCopy.DiscardChanges.text(locale)).performClick()
        compose.onNodeWithTag("administrative-page-EditUser").assertDoesNotExist()
        last.assertIsDisplayed()
        assertTrue(abs((last.getUnclippedBoundsInRoot().top - initialTop).value) < 1f)
        compose.runOnIdle {
            assertTrue(routes.single() == AdministrativeSettingsRoute.Users)
            assertTrue(loaded == listOf(AdministrativeSettingsRoute.Users, AdministrativeSettingsRoute.UserEdit("24")))
        }
    }
}
