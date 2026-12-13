package com.ermao.library.features.administrativesettings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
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
    fun emailKindleTabsStayInTheSettingsTopBar() {
        compose.setContent {
            WarmPageTheme {
                EmailKindleSettingsScreen(
                    selectedTab = EmailKindleTab.Kindle,
                    state = AdministrativePageState(
                        phase = AdministrativePagePhase.Content,
                        snapshot = EmailKindleSnapshot(
                            kindle = KindleSettings("kindle@example.test", smtpConfigured = true, senderEmail = "sender@example.test"),
                            smtp = SmtpSettings(
                                host = "smtp.example.test",
                                port = 587,
                                encryption = SmtpEncryption.StartTls,
                                senderEmail = "sender@example.test",
                                username = "sender@example.test",
                                passwordConfigured = true,
                                senderName = "Library",
                                maximumAttachmentMegabytes = 20.0,
                            ),
                            canManageSmtp = true,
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

        compose.onNodeWithTag("administrative-page-EmailAndKindle").assertIsDisplayed()
        compose.onNodeWithTag("administrative-email-tabs").assertIsDisplayed()
        compose.onNodeWithText("Kindle").assertIsDisplayed()
        val sender = compose.onNodeWithText("sender@example.test").getUnclippedBoundsInRoot()
        val label = compose.onNodeWithText("Sender email").getUnclippedBoundsInRoot()
        val inline = sender.top < label.bottom && sender.bottom > label.top
        assertTrue(
            "A value must fit beside its label or move to the leading edge underneath it",
            if (inline) sender.height <= label.height else abs(sender.left.value - label.left.value) < 1f,
        )
        saveFixtureDisplay("settings-ui", "kindle")
        compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and hasText("SMTP"),
        ).performClick()
        compose.onNodeWithTag("administrative-email-tabs").assertIsDisplayed()
        saveFixtureDisplay("settings-ui", "smtp")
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
}
