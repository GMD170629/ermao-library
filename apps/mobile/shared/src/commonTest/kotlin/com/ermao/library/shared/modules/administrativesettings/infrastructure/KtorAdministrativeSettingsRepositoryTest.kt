package com.ermao.library.shared.modules.administrativesettings.infrastructure

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.modules.administrativesettings.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.readRemaining
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json

class KtorAdministrativeSettingsRepositoryTest {
    @Test
    fun userDraftDefaultsAndValidationMatchWeb() {
        val empty = ManagedUserDraft()
        assertEquals(ManagedLocale.ZhCn, empty.locale)
        assertEquals(ManagedUserRole.Member, empty.role)
        assertEquals(ManagedUserStatus.Active, empty.status)
        assertTrue(empty.libraryIds.isEmpty())
        assertTrue(!empty.canManageSystem && !empty.canViewManualImports)
        val valid = empty.copy(name = " Reader ", account = "reader", password = "1234567890")
        assertTrue(valid.isValid(creating = true))
        assertTrue(!valid.copy(name = " ").isValid(true))
        assertTrue(!valid.copy(name = "n".repeat(41)).isValid(true))
        assertTrue(!valid.copy(password = "12345").isValid(true))
        assertTrue(valid.copy(password = "123456").isValid(true))
        assertTrue(valid.copy(password = "p".repeat(128)).isValid(true))
        assertTrue(!valid.copy(password = "p".repeat(129)).isValid(true))
        assertTrue(valid.copy(password = "").isValid(false))
        assertTrue(isValidManagedUserDeletionConfirmation("reader", " READER "))
        assertTrue(!isValidManagedUserDeletionConfirmation("reader", "DELETE"))
    }

    @Test
    fun userCreationAndEditingSubmitAllPermissionsInOneRequest() = runBlocking {
        val harness = Harness(Response(201, USER_PAYLOAD), Response(200, USER_PAYLOAD), Response(200, USER_PAYLOAD))
        val draft = ManagedUserDraft(name = " Reader ", account = " reader ", password = "1234567890",
            canManageSystem = true, canViewManualImports = true, libraryIds = listOf("folder-1"))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.createUser(context(), draft.forCreation()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.updateUser(context(), "user-1", draft.forUpdate()))
        for (request in harness.requests) {
            assertTrue(request.body.contains("\"name\":\"Reader\""))
            assertTrue(request.body.contains("\"canManageSystem\":true"))
            assertTrue(request.body.contains("\"canViewManualImports\":true"))
            assertTrue(request.body.contains("\"libraryIds\":[\"folder-1\"]"))
            assertTrue(request.body.contains("\"locale\":\"zh-CN\""))
        }
        assertTrue(!harness.requests[1].body.contains("password"))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.updateUser(context(), "user-1", draft.copy(role = ManagedUserRole.Admin).forUpdate()))
        val adminBody = harness.requests.last().body
        assertTrue(adminBody.contains("\"canManageSystem\":false"))
        assertTrue(adminBody.contains("\"canViewManualImports\":false"))
        assertTrue(adminBody.contains("\"libraryIds\":[]"))
    }

    @Test
    fun statusPatchDoesNotResubmitStaleUserFieldsAndDeletionForwardsInput() = runBlocking {
        val harness = Harness(Response(200, USER_PAYLOAD), Response(200, DELETED_USER))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.setUserStatus(context(), "user-1", ManagedUserStatus.Disabled))
        assertEquals(HttpMethod.Patch, harness.requests[0].method)
        assertEquals("""{"status":"disabled"}""", harness.requests[0].body)
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.deleteUser(context(), "user-1", " READER "))
        assertEquals("""{"confirmation":" READER "}""", harness.requests[1].body)
    }

    @Test
    fun userMutationsRejectFalseSuccessFlagsAndMismatchedDeletionIdentity() = runBlocking {
        for (body in listOf(DELETED_USER.replace("true", "false"), DELETED_USER.replace("user-1", "user-2"))) {
            val harness = Harness(Response(200, body))
            assertEquals(AdministrativeSettingsErrorKind.Protocol,
                assertIs<AdministrativeSettingsFailure>(harness.repository.deleteUser(context(), "user-1", "reader")).error.kind)
        }
        for (field in listOf("passwordChanged", "sessionsRevoked")) {
            val body = PASSWORD_CHANGED.replace("\"$field\":true", "\"$field\":false")
            val harness = Harness(Response(200, body))
            assertEquals(AdministrativeSettingsErrorKind.Protocol,
                assertIs<AdministrativeSettingsFailure>(harness.repository.resetUserPassword(context(), "user-1", "1234567890")).error.kind)
        }
    }


    @Test
    fun userAdministrationPreservesServerAuthorizationAndConflictErrors() = runBlocking {
        val cases = listOf(403 to "FORBIDDEN", 401 to "UNAUTHORIZED", 409 to "ACCOUNT_IN_USE",
            400 to "CANNOT_CHANGE_SELF_ADMIN", 400 to "LAST_ADMIN_REQUIRED", 400 to "CANNOT_DELETE_SELF",
            400 to "DELETE_CONFIRMATION_MISMATCH", 400 to "INVALID_FOLDER_ACCESS")
        for ((status, code) in cases) {
            val harness = Harness(Response(status, """{"ok":false,"error":{"code":"$code","message":"Rejected"}}"""))
            val result = harness.repository.deleteUser(context(), "user-1", "reader")
            val failure = assertIs<AdministrativeSettingsFailure>(result)
            assertEquals(code, failure.error.code)
            if (status == 403) assertEquals(AdministrativeSettingsErrorKind.Forbidden, failure.error.kind)
            if (status == 401) assertEquals(AdministrativeSettingsErrorKind.Unauthorized, failure.error.kind)
            assertEquals(1, harness.requests.size)
        }
    }

    @Test
    fun messagingAndUserOperationsUseRealContracts() = runBlocking {
        val harness = Harness(
            Response(200, KINDLE_SETTINGS),
            Response(200, KINDLE_SETTINGS_UPDATED),
            Response(200, EMAIL_SETTINGS),
            Response(200, SMTP_TEST),
            Response(200, USERS),
            Response(201, USER_PAYLOAD),
            Response(200, PASSWORD_CHANGED),
            Response(200, DELETED_USER),
        )

        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadKindleSettings(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.updateKindleEmail(context(), "reader@kindle.com"))
        val email = assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadEmailSettings(context())).value
        assertEquals(SmtpSecurity.StartTls, assertIs<EmailSettings>(email).smtp.security)
        val smtpUpdate = SmtpSettingsUpdate(
            host = "smtp.example.com",
            port = 587,
            security = SmtpSecurity.StartTls,
            username = "reader",
            password = "secret-value",
            fromEmail = "sender@example.com",
            fromName = "Library",
            maximumAttachmentMegabytes = 25.0,
            clearPassword = false,
        )
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.testSmtp(context(), smtpUpdate))
        assertEquals(1, assertIs<AdministrativeSettingsContent<*>>(harness.repository.listUsers(context())).value.let { assertIs<List<*>>(it).size })
        assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.createUser(
                context(),
                CreateManagedUser(
                    "Reader",
                    "reader",
                    "new-password",
                    ManagedUserRole.Member,
                    canManageSystem = true,
                    canViewManualImports = true,
                    libraryIds = listOf("folder-1"),
                    locale = ManagedLocale.EnUs,
                ),
            ),
        )
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.resetUserPassword(context(), "user-1", "next-password"))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.deleteUser(context(), "user-1", "reader"))

        assertEquals(
            listOf(
                HttpMethod.Get to "/base/api/kindle-settings",
                HttpMethod.Put to "/base/api/kindle-settings",
                HttpMethod.Get to "/base/api/email-settings",
                HttpMethod.Post to "/base/api/email-settings/smtp-test",
                HttpMethod.Get to "/base/api/admin/users",
                HttpMethod.Post to "/base/api/admin/users",
                HttpMethod.Put to "/base/api/admin/users/user-1/password",
                HttpMethod.Delete to "/base/api/admin/users/user-1",
            ),
            harness.requests.map { it.method to it.path },
        )
        assertEquals("""{"email":"reader@kindle.com"}""", harness.requests[1].body)
        assertTrue(harness.requests[3].body.contains("\"clearSmtpPassword\":false"))
        assertTrue(harness.requests[5].body.contains("\"libraryIds\":[\"folder-1\"]"))
        assertEquals("""{"password":"next-password"}""", harness.requests[6].body)
        assertEquals("""{"confirmation":"reader"}""", harness.requests[7].body)
    }

    @Test
    fun kindleTaskUsesBookResourceAssetContract() = runBlocking {
        val harness = Harness(Response(201, KINDLE_TASK_PAYLOAD))

        val result = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.createKindleTask(context(), "asset-1", "book-1"),
        ).value
        val task = assertIs<KindleTask>(result)

        assertEquals("book-1", task.bookId)
        assertEquals("resource-1", task.resourceId)
        assertEquals("asset-1", task.assetId)
        assertEquals(HttpMethod.Post, harness.requests.single().method)
        assertEquals("/base/api/kindle-send-tasks", harness.requests.single().path)
        assertEquals("""{"assetId":"asset-1","bookId":"book-1"}""", harness.requests.single().body)
    }

    @Test
    fun removedImportAndOperationSurfacesAreExplicitlyUnavailable() = runBlocking {
        val harness = Harness()

        val unavailableResults = listOf(
            harness.repository.listImportTasks(context(), ImportTaskFilter()),
            harness.repository.listImportTaskLogs(context(), "task-1"),
            harness.repository.retryImportTask(context(), "task-1"),
            harness.repository.deleteImportTask(context(), "task-1"),
            harness.repository.clearCompletedImportTasks(context()),
            harness.repository.clearImportQueue(context()),
            harness.repository.rescanImportFolders(context()),
            harness.repository.scanDirectory(context(), "/books"),
            harness.repository.listImportScanJobs(context(), null),
            harness.repository.loadImportScanJob(context(), "scan-1"),
            harness.repository.cancelImportScanJob(context(), "scan-1"),
            harness.repository.listLibraryOperations(context()),
        )

        unavailableResults.forEach { result ->
            val failure = assertIs<AdministrativeSettingsFailure>(result)
            assertEquals(AdministrativeSettingsErrorKind.Unavailable, failure.error.kind)
        }
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun importTaskListUsesTheCanonicalLibraryScopedWebContract() = runBlocking {
        val harness = Harness(Response(200, IMPORT_TASK_PAGE))

        val page = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.listImportTasks(
                context(),
                ImportTaskFilter(
                    state = ImportTaskState.Failed,
                    page = 2,
                    pageSize = 50,
                    libraryId = "folder-1",
                ),
            ),
        ).value

        val parsed = assertIs<ImportTaskPage>(page)
        assertEquals(1, parsed.tasks.size)
        assertEquals(1, parsed.failed)
        assertEquals(HttpMethod.Get, harness.requests.single().method)
        assertEquals("/base/api/libraries/folder-1/import-tasks", harness.requests.single().path)
        assertEquals(
            mapOf("page" to "2", "pageSize" to "50", "state" to "FAILED"),
            harness.requests.single().query,
        )
    }

    @Test
    fun importTaskListWithoutLibraryScopeRemainsExplicitlyUnavailable() = runBlocking {
        val harness = Harness()

        val failure = assertIs<AdministrativeSettingsFailure>(
            harness.repository.listImportTasks(context(), ImportTaskFilter(page = 1, pageSize = 50)),
        )

        assertEquals(AdministrativeSettingsErrorKind.Unavailable, failure.error.kind)
        assertEquals("IMPORT_TASK_LIST_UNAVAILABLE", failure.error.code)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun nativeSystemOperationsDoNotExposeOrUseWebPages() = runBlocking {
        val harness = Harness(
            Response(200, LIBRARIES),
            Response(200, DIRECTORY),
            Response(200, ORGANIZE_POLICY),
            Response(200, OPDS),
            Response(201, BACKUP_PAYLOAD),
            Response(200, HEALTH_RUN),
            Response(200, EVENTS),
            Response(200, LOG_SETTINGS),
        )

        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadLibraries(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadDirectory(context(), "/books"))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadOrganizePolicy(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadOpdsSettings(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.createBackup(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.startHealthRun(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.listManagementEvents(context(), ManagementEventFilter()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadLogSettings(context()))

        val paths = harness.requests.map(CapturedRequest::path)
        assertEquals(
            listOf(
                "/base/api/libraries",
                "/base/api/libraries/tree",
                "/base/api/organize/policy",
                "/base/api/system-settings/opds",
                "/base/api/backups",
                "/base/api/system/health/runs",
                "/base/api/management/events",
                "/base/api/system/log-settings",
            ),
            paths,
        )
        assertTrue(paths.all { "/settings" !in it || "/system-settings" in it })
        assertEquals("/books", harness.requests[1].query["path"])
    }

    @Test
    fun approvedReadSurfacesUseTheRealDetailAndHistoryEndpoints() = runBlocking {
        val harness = Harness(
            Response(200, IMPORT_TASK_DETAIL),
            Response(200, PENDING_ORGANIZE),
            Response(200, ORGANIZE_RUNS),
            Response(200, PROVIDER_PAYLOAD),
            Response(200, BACKUP_PAYLOAD),
        )

        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadImportTask(context(), "task-1"))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadPendingOrganizeJobs(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.listOrganizeRuns(context()))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadMetadataProvider(context(), "provider-1"))
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.loadBackup(context(), "backup-1"))

        assertEquals(
            listOf(
                "/base/api/library-import-tasks/task-1",
                "/base/api/organize/pending",
                "/base/api/organize/runs",
                "/base/api/metadata/providers/provider-1",
                "/base/api/backups/backup-1",
            ),
            harness.requests.map(CapturedRequest::path),
        )
        assertTrue(harness.requests.first().query.isEmpty())
    }

    @Test
    fun organizeListParsesTheBookProjectionWithoutDetailOnlyFields() = runBlocking {
        val harness = Harness(Response(200, ORGANIZE_JOBS))

        val page = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.listOrganizeJobs(context(), OrganizeJobFilter()),
        ).value
        val jobs = assertIs<OrganizeJobPage>(page).jobs

        assertEquals("book-1", jobs.single().book.id)
        assertEquals(null, jobs.single().resourceId)
        assertEquals(HttpMethod.Get, harness.requests.single().method)
        assertEquals("/base/api/organize/jobs", harness.requests.single().path)
    }

    @Test
    fun updateAndDeleteBodiesMatchTheWebContracts() = runBlocking {
        val harness = Harness(
            Response(200, LIBRARY_PAYLOAD),
            Response(200, BACKUP_DELETED),
        )

        assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.updateLibrary(
                context(),
                "folder-1",
                LibraryDraft(
                    rootPath = "/books",
                    name = "Books",
                    organizationMode = LibraryOrganizationMode.Volumes,
                    enabled = true,
                    ignorePatterns = "*.tmp",
                    ignoreHidden = true,
                    minimumFileSizeBytes = 10240,
                    description = null,
                ),
            ),
        )
        assertIs<AdministrativeSettingsContent<*>>(harness.repository.deleteBackup(context(), "backup-1"))

        assertEquals(HttpMethod.Patch, harness.requests[0].method)
        assertEquals("/base/api/libraries/folder-1", harness.requests[0].path)
        assertTrue(harness.requests[0].body.contains("\"organizationMode\":\"VOLUMES\""))
        assertEquals("", harness.requests[1].body)
    }

    @Test
    fun libraryScanSettingsUseDedicatedTypedReadAndUpdateContracts() = runBlocking {
        val harness = Harness(
            Response(200, LIBRARY_SCAN_SETTINGS),
            Response(200, LIBRARY_SCAN_SETTINGS_UPDATED),
        )

        val loaded = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.loadLibraryScanSettings(context()),
        ).value
        assertEquals(LibraryScanSettings(watchEnabled = true, intervalMinutes = 1440), loaded)

        val updated = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.updateLibraryScanSettings(
                context(),
                LibraryScanSettings(watchEnabled = false, intervalMinutes = 0),
            ),
        ).value
        assertEquals(LibraryScanSettings(watchEnabled = false, intervalMinutes = 0), updated)

        assertEquals(
            listOf(
                HttpMethod.Get to "/base/api/system-settings/library-scan",
                HttpMethod.Put to "/base/api/system-settings/library-scan",
            ),
            harness.requests.map { it.method to it.path },
        )
        assertEquals("""{"watchEnabled":false,"intervalMinutes":0}""", harness.requests[1].body)
    }

    @Test
    fun libraryScanSettingsToggleUsesDailyIntervalAndPreservesWatcher() {
        for (watchEnabled in listOf(false, true)) {
            val defaults = LibraryScanSettings(watchEnabled = watchEnabled)
            assertEquals(1440, defaults.intervalMinutes)
            assertTrue(defaults.periodicScanEnabled)
            val disabled = defaults.withPeriodicScanEnabled(false)
            assertEquals(LibraryScanSettings(watchEnabled, 0), disabled)
            assertTrue(!disabled.periodicScanEnabled)
            assertEquals(defaults, disabled.withPeriodicScanEnabled(true))
        }
    }

    @Test
    fun libraryScanSettingsCanReenableTheDailySchedule() = runBlocking {
        val harness = Harness(Response(200, LIBRARY_SCAN_SETTINGS))
        val settings = LibraryScanSettings(watchEnabled = true, intervalMinutes = 0)
            .withPeriodicScanEnabled(true)
        val updated = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.updateLibraryScanSettings(context(), settings),
        ).value
        assertEquals(settings, updated)
        assertEquals("""{"watchEnabled":true,"intervalMinutes":1440}""", harness.requests.single().body)
    }

    @Test
    fun libraryScanSettingsRejectVariableIntervalsBeforeNetwork() = runBlocking {
        val harness = Harness()

        for (minutes in listOf(-1, 5, 30, 60, 180, 1439, 1441)) {
            val failure = assertIs<AdministrativeSettingsFailure>(
                harness.repository.updateLibraryScanSettings(
                    context(), LibraryScanSettings(watchEnabled = true, intervalMinutes = minutes),
                ),
            )
            assertEquals(AdministrativeSettingsErrorKind.Validation, failure.error.kind)
            assertEquals("INVALID_INTERVAL", failure.error.code)
            assertEquals(listOf(AdministrativeSettingsFieldViolation("intervalMinutes", "INVALID_FIELD")), failure.error.fieldViolations)
        }
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun libraryScopesAcceptServerScanSettingsButKeepStrictTypes() = runBlocking {
        val valid = LIBRARIES.replace("[]", "[$LIBRARY_OBJECT]")
        val success = Harness(Response(200, valid))
        assertIs<AdministrativeSettingsContent<*>>(success.repository.loadLibraries(context()))
        for ((change, code) in listOf(
            valid.replace("\"allowEmptyLibraryCleanup\":true", "\"allowEmptyLibraryCleanup\":\"true\"") to
                "INVALID_allowEmptyLibraryCleanup",
            valid.replace("\"filenameTemplate\":null", "\"filenameTemplate\":4") to "INVALID_filenameTemplate",
            valid.replace("\"filenameTemplate\":null", "\"unknown\":null") to "UNEXPECTED_unknown",
        )) {
            val harness = Harness(Response(200, change))
            val failure = assertIs<AdministrativeSettingsFailure>(harness.repository.loadLibraries(context()))
            assertEquals(AdministrativeSettingsErrorKind.Protocol, failure.error.kind)
            assertEquals(code, failure.error.code)
        }
    }

    @Test
    fun malformedLibraryScanSettingsAreProtocolFailures() = runBlocking {
        for (interval in listOf("\"1440\"", "30", "1441")) {
            val harness = Harness(
                Response(200, """{"ok":true,"data":{"watchEnabled":true,"intervalMinutes":$interval}}"""),
            )
            val failure = assertIs<AdministrativeSettingsFailure>(
                harness.repository.loadLibraryScanSettings(context()),
            )
            assertEquals(AdministrativeSettingsErrorKind.Protocol, failure.error.kind)
            assertEquals("INVALID_intervalMinutes", failure.error.code)
        }
    }

    @Test
    fun localizedMessagesNeverEscapeTypedFailures() = runBlocking {
        val harness = Harness(Response(409, """{"ok":false,"error":{"message":"健康检查运行期间无法操作","code":"HEALTH_RUN_ACTIVE"}}"""))

        val failure = assertIs<AdministrativeSettingsFailure>(harness.repository.loadKindleSettings(context()))

        assertEquals(AdministrativeSettingsErrorKind.Conflict, failure.error.kind)
        assertEquals("HEALTH_RUN_ACTIVE", failure.error.code)
        assertEquals(false, failure.toString().contains("健康检查"))
    }

    @Test
    fun administrativeHttpFailuresHaveStableTypedMappings() = runBlocking {
        val cases = listOf(
            400 to AdministrativeSettingsErrorKind.Validation,
            401 to AdministrativeSettingsErrorKind.Unauthorized,
            409 to AdministrativeSettingsErrorKind.Conflict,
            413 to AdministrativeSettingsErrorKind.Validation,
            422 to AdministrativeSettingsErrorKind.Validation,
            503 to AdministrativeSettingsErrorKind.Server,
        )

        cases.forEach { (status, expectedKind) ->
            val harness = Harness(
                Response(status, """{"ok":false,"error":{"message":"不可作为程序分支","code":"CASE_$status"}}"""),
            )

            val failure = assertIs<AdministrativeSettingsFailure>(
                harness.repository.loadKindleSettings(context()),
            )

            assertEquals(expectedKind, failure.error.kind)
            assertEquals("CASE_$status", failure.error.code)
            assertEquals(false, failure.toString().contains("不可作为程序分支"))
        }
    }

    @Test
    fun malformedSuccessIsAProtocolFailure() = runBlocking {
        val harness = Harness(Response(200, """{"ok":true,"data":{"kindle":{"email":42}}}"""))

        val failure = assertIs<AdministrativeSettingsFailure>(harness.repository.loadKindleSettings(context()))

        assertEquals(AdministrativeSettingsErrorKind.Protocol, failure.error.kind)
        assertEquals("INVALID_email", failure.error.code)
    }

    @Test
    fun missingRequiredNullableWireFieldIsAProtocolFailure() = runBlocking {
        val harness = Harness(
            Response(
                200,
                """{"ok":true,"data":{"task":{"id":"task-1","kind":"IMPORT_ASSET","libraryId":"folder-1","libraryName":null,"resourceId":null,"resourceTitle":null,"sourceNodeId":null,"sourceName":null,"sourceRelativePath":null,"bookTitle":null,"role":null,"state":"SUCCEEDED","errorSummary":null,"createdAt":null,"startedAt":null,"finishedAt":null}}}""",
            ),
        )

        val failure = assertIs<AdministrativeSettingsFailure>(
            harness.repository.loadImportTask(context(), "task-1"),
        )

        assertEquals(AdministrativeSettingsErrorKind.Protocol, failure.error.kind)
        assertEquals("INVALID_createdAt", failure.error.code)
    }

    @Test
    fun invalidInputStopsBeforeNetwork() = runBlocking {
        val harness = Harness()

        val result = harness.repository.updateLogRetention(context(), 0)

        assertEquals("INVALID_LOG_RETENTION_DAYS", assertIs<AdministrativeSettingsFailure>(result).error.code)
        assertEquals(emptyList(), harness.requests)
    }

    @Test
    fun backupDownloadUsesAuthenticatedBinaryTransportWithABoundedPayload() = runBlocking {
        val harness = Harness(
            Response(
                200,
                "zip-content",
                "application/zip",
                "attachment; filename*=UTF-8''backup%20one.zip",
            ),
        )

        val download = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.downloadBackup(context(), "backup-1", 1024),
        ).value
        val archive = assertIs<BackupDownload>(download)

        assertContentEquals("zip-content".encodeToByteArray(), archive.bytes)
        assertEquals("backup one.zip", archive.fileName)
        assertEquals("application/zip", archive.contentType)
        assertEquals(HttpMethod.Get, harness.requests.single().method)
        assertEquals("/base/api/backups/backup-1/download", harness.requests.single().path)
    }

    @Test
    fun backupRestoreRequiresAndSendsTheWebCompatibleConfirmationBody() = runBlocking {
        val harness = Harness(Response(200, BACKUP_RESTORED))

        assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.restoreBackup(context(), "backup-1", BackupRestoreConfirmation.Restore),
        )

        assertEquals(HttpMethod.Post, harness.requests.single().method)
        assertEquals("/base/api/backups/backup-1/restore", harness.requests.single().path)
        assertEquals("""{"confirm":true,"confirmText":"RESTORE"}""", harness.requests.single().body)
    }

    @Test
    fun backupDownloadRejectsAnOversizedStreamWithoutTrustingContentLength() = runBlocking {
        val harness = Harness(Response(200, "zip-content", "application/zip"))

        val failure = assertIs<AdministrativeSettingsFailure>(
            harness.repository.downloadBackup(context(), "backup-1", 3),
        )

        assertEquals(AdministrativeSettingsErrorKind.Validation, failure.error.kind)
        assertEquals("BINARY_TOO_LARGE", failure.error.code)
    }

    @Test
    fun importPreferencesUsePutAndPreserveTheSupportedHalfSecondValue() = runBlocking {
        val harness = Harness(Response(200, IMPORT_PREFERENCES), Response(200, IMPORT_PREFERENCES))

        val loaded = assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.loadImportPreferences(context()),
        ).value
        assertEquals(listOf(".epub"), assertIs<ImportPreferences>(loaded).allowedExtensions)
        assertIs<AdministrativeSettingsContent<*>>(
            harness.repository.updateImportPreferences(
                context(),
                ImportPreferences(listOf(".epub"), "*.tmp"),
            ),
        )

        assertEquals(HttpMethod.Put, harness.requests.last().method)
        assertEquals("/base/api/system-settings", harness.requests.last().path)
        assertEquals(
            """{"settings":{"import.allowedExtensions":[".epub"],"import.ignorePatterns":"*.tmp"}}""",
            harness.requests.last().body,
        )
    }

    @Test
    fun cancellationPropagates() = runBlocking {
        val repository = KtorAdministrativeSettingsRepository { profile ->
            ApiClient(profile, HttpClient(MockEngine { throw CancellationException("cancelled") }), strictJson)
        }

        assertFailsWith<CancellationException> { repository.loadOpdsSettings(context()) }
        Unit
    }

    @Test
    fun invalidationRejectsAnOlderInFlightResponse() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = KtorAdministrativeSettingsRepository { profile ->
            ApiClient(
                profile,
                HttpClient(MockEngine {
                    entered.complete(Unit)
                    release.await()
                    respond(KINDLE_SETTINGS, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }),
                strictJson,
            )
        }
        val pending = async { repository.loadKindleSettings(context()) }
        entered.await()

        repository.invalidatePendingResponses()
        release.complete(Unit)

        val failure = assertIs<AdministrativeSettingsFailure>(pending.await())
        assertEquals(AdministrativeSettingsErrorKind.Stale, failure.error.kind)
        assertEquals("STALE_RESPONSE", failure.error.code)
    }

    @Test
    fun userDetailAndPermissionUpdatesAcceptCurrentAvatarMetadata() = runBlocking {
        val harness = Harness(Response(200, USER_PAYLOAD), Response(200, USER_PAYLOAD))
        val current = assertIs<AdministrativeSettingsContent<ManagedUser>>(harness.repository.loadUser(context(), "user-1")).value
        val updated = assertIs<AdministrativeSettingsContent<ManagedUser>>(harness.repository.updateUser(
            context(), current.id,
            UpdateManagedUser(current.name, current.account, current.role, current.status,
                current.canManageSystem, current.canViewManualImports, current.libraryIds, current.locale),
        )).value
        assertEquals(current, updated)
        assertEquals(HttpMethod.Patch, harness.requests.last().method)
        assertTrue(harness.requests.last().body.contains("\"libraryIds\":[\"folder-1\"]"))
    }

    @Test
    fun userAvatarMetadataIsValidatedWithoutChangingTheStoredAvatar() {
        val user = Json.parseToJsonElement(USER).toManagedUser()
        assertEquals(null, user.avatarUrl)
        val custom = USER.replace("\"avatarUrl\":null", "\"avatarUrl\":\"https://books.example/avatar.png\"")
            .replace("/api/auth/avatar", "https://books.example/avatar.png")
        assertEquals("https://books.example/avatar.png", Json.parseToJsonElement(custom).toManagedUser().avatarUrl)
        val malformed = USER.replace("\"avatarImageUrl\":\"/api/auth/avatar\"", "\"avatarImageUrl\":42")
        assertEquals("INVALID_avatarImageUrl", assertFailsWith<AdministrativeSettingsWireException> {
            Json.parseToJsonElement(malformed).toManagedUser()
        }.stableCode)
    }

    @Test
    fun logExportReadsEveryPageAndPreservesFilters() = runBlocking {
        fun page(number: Int, ids: IntRange): String {
            val events = ids.joinToString(",") { id ->
                """{"id":"event-$id","level":"error","source":"auth","actorType":"user","actorId":null,"action":"login","message":"Failed login","metadata":{},"createdAt":"2026-09-09T00:00:00Z"}"""
            }
            return EVENTS.replace("\"events\":[]", "\"events\":[$events]")
                .replace("\"page\":1", "\"page\":$number")
                .replace("\"pageSize\":20", "\"pageSize\":100")
                .replace("\"total\":0", "\"total\":101")
                .replace("\"totalPages\":1", "\"totalPages\":2")
        }
        val harness = Harness(Response(200, page(1, 1..100)), Response(200, page(2, 101..101)))
        val exported = assertIs<AdministrativeSettingsContent<List<ManagementEvent>>>(harness.repository.loadAllManagementEventsForExport(
            context(), ManagementEventFilter(level = "error", source = "auth", search = " reader "),
        )).value
        assertEquals((1..101).map { "event-$it" }, exported.map { it.id })
        assertEquals(listOf("1", "2"), harness.requests.map { it.query["page"] })
        harness.requests.forEach { request ->
            assertEquals("100", request.query["pageSize"])
            assertEquals("error", request.query["level"])
            assertEquals("auth", request.query["source"])
            assertEquals("reader", request.query["search"])
            assertEquals(null, request.query["targetType"])
        }
    }

    @Test
    fun opdsSaveReturnsTheServerCatalogAndPreservesDeploymentPaths() = runBlocking {
        val enabled = OPDS.replace("false", "true")
            .replace("\"publicBaseUrl\":null", "\"publicBaseUrl\":\"https://books.example/base\"")
            .replace("\"catalogUrl\":null", "\"catalogUrl\":\"https://books.example/base/opds/v1.2/catalog\"")
        val disabled = enabled.replace("\"enabled\":true", "\"enabled\":false")
            .replace("\"catalogUrl\":\"https://books.example/base/opds/v1.2/catalog\"", "\"catalogUrl\":null")
        val harness = Harness(Response(200, enabled), Response(200, enabled), Response(200, disabled))
        val saved = assertIs<AdministrativeSettingsContent<OpdsSettings>>(
            harness.repository.updateOpdsSettings(context(), true, "https://books.example/base"),
        ).value
        assertEquals("https://books.example/base/opds/v1.2/catalog", saved.catalogUrl)
        assertEquals(saved, assertIs<AdministrativeSettingsContent<OpdsSettings>>(harness.repository.loadOpdsSettings(context())).value)
        assertEquals(null, assertIs<AdministrativeSettingsContent<OpdsSettings>>(
            harness.repository.updateOpdsSettings(context(), false, "https://books.example/base"),
        ).value.catalogUrl)
        assertTrue(harness.requests.first().body.contains("https://books.example/base"))
    }

    private fun context(): AdministrativeSettingsContext = createAdministrativeSettingsContext(
        profileId = "profile-1",
        displayName = "Books",
        baseUrl = "https://books.example/base",
        serverIdentity = "server-fixture",
        acceptsInsecureTls = false,
    )

    private inner class Harness(vararg responses: Response) {
        val requests = mutableListOf<CapturedRequest>()
        private val pending = ArrayDeque(responses.toList())
        val repository = KtorAdministrativeSettingsRepository { profile ->
            ApiClient(
                profile,
                HttpClient(MockEngine { request ->
                    requests += CapturedRequest(
                        request.method,
                        request.url.encodedPath,
                        request.url.parameters.entries().associate { (key, values) -> key to values.first() },
                        request.body.readText(),
                    )
                    val response = pending.removeFirst()
                    val headers = response.contentDisposition?.let {
                        headersOf(
                            HttpHeaders.ContentType to listOf(response.contentType),
                            HttpHeaders.ContentDisposition to listOf(it),
                        )
                    } ?: headersOf(HttpHeaders.ContentType, response.contentType)
                    respond(
                        response.body,
                        HttpStatusCode.fromValue(response.statusCode),
                        headers,
                    )
                }),
                Json { explicitNulls = false },
            )
        }
    }

    private suspend fun OutgoingContent.readText(): String = when (this) {
        is OutgoingContent.ByteArrayContent -> bytes().decodeToString()
        is OutgoingContent.ReadChannelContent -> readFrom().readRemaining().readByteArray().decodeToString()
        is OutgoingContent.WriteChannelContent -> coroutineScope {
            val channel = ByteChannel()
            launch {
                try {
                    writeTo(channel)
                } finally {
                    channel.close()
                }
            }
            channel.readRemaining().readByteArray().decodeToString()
        }
        else -> ""
    }

    private data class CapturedRequest(
        val method: HttpMethod,
        val path: String,
        val query: Map<String, String>,
        val body: String,
    )

    private data class Response(
        val statusCode: Int,
        val body: String,
        val contentType: String = "application/json",
        val contentDisposition: String? = null,
    )

    private companion object {
        val strictJson = Json { explicitNulls = false }
        const val KINDLE_SETTINGS = """{"ok":true,"data":{"kindle":{"email":"reader@kindle.com"},"smtp":{"configured":true,"fromEmail":"sender@example.com"}}}"""
        const val KINDLE_SETTINGS_UPDATED = KINDLE_SETTINGS
        const val EMAIL_SETTINGS = """{"ok":true,"data":{"smtp":{"host":"smtp.example.com","port":587,"security":"starttls","username":"reader","fromEmail":"sender@example.com","fromName":"Library","maxAttachmentMb":25,"passwordConfigured":true},"kindle":{"email":"reader@kindle.com"}}}"""
        const val SMTP_TEST = """{"ok":true,"data":{"connected":true,"message":"ok"}}"""
        const val USER = """{"id":"user-1","account":"reader","name":"Reader","role":"member","status":"active","canManageSystem":true,"canViewManualImports":true,"authzVersion":7,"avatarUrl":null,"avatarImageUrl":"/api/auth/avatar","locale":"en-US","libraryIds":["folder-1"],"authorization":{"isAdmin":false,"canManageSystem":true,"allLibraryScopes":false,"libraryIds":["folder-1"],"canViewManualImports":true,"authzVersion":7},"createdAt":"2026-08-12T00:00:00Z","updatedAt":"2026-08-12T00:00:00Z"}"""
        const val USERS = """{"ok":true,"data":{"users":[$USER]}}"""
        const val USER_PAYLOAD = """{"ok":true,"data":{"user":$USER}}"""
        const val PASSWORD_CHANGED = """{"ok":true,"data":{"passwordChanged":true,"sessionsRevoked":true}}"""
        const val DELETED_USER = """{"ok":true,"data":{"deleted":true,"userId":"user-1"}}"""
        const val LIBRARIES = """{"ok":true,"data":{"libraries":[],"lastUploadTargetPath":null,"lastDownloadTargetPath":null}}"""
        const val LIBRARY_OBJECT = """{"id":"folder-1","name":"Books","rootPath":"/books","organizationMode":"VOLUMES","enabled":true,"ignorePatterns":"*.tmp","ignoreHidden":true,"allowEmptyLibraryCleanup":true,"filenameTemplate":null,"minFileSizeBytes":10240,"description":null,"createdAt":"2026-08-12T00:00:00Z","updatedAt":"2026-08-12T00:00:00Z"}"""
        const val LIBRARY_PAYLOAD = """{"ok":true,"data":{"library":$LIBRARY_OBJECT}}"""
        const val DIRECTORY = """{"ok":true,"data":{"node":{"name":"books","path":"/books","readable":true,"error":null,"children":[]}}}"""
        const val IMPORT_TASK_DETAIL = """{"ok":true,"data":{"task":{"id":"task-1","kind":"IMPORT_ASSET","libraryId":"folder-1","libraryName":"Books","resourceId":"resource-1","resourceTitle":"Book","sourceNodeId":"node-1","sourceName":"book.epub","sourceRelativePath":"book.epub","bookTitle":"Book","role":"PRIMARY","state":"SUCCEEDED","errorSummary":null,"createdAt":"2026-08-12T00:00:00Z","startedAt":"2026-08-12T00:00:01Z","finishedAt":"2026-08-12T00:00:02Z"}}}"""
        const val IMPORT_TASK_PAGE = """{"ok":true,"data":{"tasks":[{"id":"task-1","kind":"IMPORT_ASSET","libraryId":"folder-1","libraryName":"Books","resourceId":"resource-1","resourceTitle":"Book","sourceNodeId":"node-1","sourceName":"book.epub","sourceRelativePath":"book.epub","bookTitle":"Book","role":"PRIMARY","state":"FAILED","errorSummary":"parse failed","createdAt":"2026-08-12T00:00:00Z","startedAt":"2026-08-12T00:00:01Z","finishedAt":"2026-08-12T00:00:02Z"}],"page":2,"pageSize":50,"total":51,"totalPages":2,"queued":3,"running":1,"completed":47,"failed":1}}"""
        const val ORGANIZE_POLICY = """{"ok":true,"data":{"policy":{"id":"default","enabled":false,"scheduleMode":"MANUAL","intervalMinutes":60,"autoRunOnNew":false,"autoRunOnNewSince":null,"rules":{"unrecognized":true,"missingMetadata":true},"writeMetadataToFiles":false,"preferLocalMetadata":true,"localMetadataPriority":["SIDECAR_OPF","EMBEDDED","PATH"],"lastScheduledAt":null,"nextRunAt":null,"updatedAt":"2026-08-12T00:00:00Z"}}}"""
        const val PENDING_ORGANIZE = """{"ok":true,"data":{"jobs":[],"books":[],"total":0}}"""
        const val ORGANIZE_JOBS = """{"ok":true,"data":{"jobs":[{"id":"job-1","trigger":"SCHEDULE","statusCategory":"WAITING","issueCodes":[],"reasonCodes":["MISSING_METADATA"],"metadataSources":[],"createdAt":"2026-08-12T00:00:00Z","updatedAt":"2026-08-12T00:01:00Z","book":{"id":"book-1","title":"Book","author":"Author"}}],"page":1,"pageSize":20,"total":1,"totalPages":1,"statusCounts":{"SUCCESS":0,"FAILED":0,"RECOGNIZING":0,"WAITING":1},"providerNames":{}}}"""
        const val ORGANIZE_RUNS = """{"ok":true,"data":{"runs":[{"id":"run-1","trigger":"MANUAL","scope":{"bookIds":[],"rules":{"unrecognized":true,"missingMetadata":true}},"status":"COMPLETED","queuedCount":1,"completedCount":1,"reviewCount":0,"failedCount":0,"startedAt":"2026-08-12T00:00:00Z","finishedAt":"2026-08-12T00:01:00Z","createdAt":"2026-08-12T00:00:00Z","updatedAt":"2026-08-12T00:01:00Z"}]}}"""
        const val PROVIDER_PAYLOAD = """{"ok":true,"data":{"provider":{"id":"provider-1","sourceId":null,"name":"Provider","version":"1","description":"Metadata provider","mode":"REMOTE","fields":["title"],"capabilities":["search"],"automaticRateLimit":null,"configFields":[],"config":{},"configuredSecrets":{},"enabled":true,"priority":1,"lastTestAt":null,"lastTestStatus":null,"lastError":null}}}"""
        const val OPDS = """{"ok":true,"data":{"enabled":false,"configured":false,"publicBaseUrl":null,"catalogUrl":null}}"""
        const val BACKUP_PAYLOAD = """{"ok":true,"data":{"backup":{"id":"backup-1","kind":"full","name":"backup.zip","filename":"backup.zip","sizeBytes":42,"createdAt":"2026-08-12T00:00:00Z","counts":{"works":1}}}}"""
        const val BACKUP_RESTORED = """{"ok":true,"data":{"id":"backup-1","restored":true,"restoredAt":"2026-08-12T00:00:00Z","counts":{"works":1},"restoredCounts":{"works":1},"actualCounts":{"works":1}}}"""
        const val BACKUP_DELETED = """{"ok":true,"data":{"deleted":true,"id":"backup-1"}}"""
        const val IMPORT_PREFERENCES = """{"ok":true,"data":{"settings":{"import.allowedExtensions":[".epub"],"import.ignorePatterns":"*.tmp"}}}"""
        const val LIBRARY_SCAN_SETTINGS = """{"ok":true,"data":{"watchEnabled":true,"intervalMinutes":1440}}"""
        const val LIBRARY_SCAN_SETTINGS_UPDATED = """{"ok":true,"data":{"watchEnabled":false,"intervalMinutes":0}}"""
        const val HEALTH_RUN = """{"ok":true,"data":{"run":{"runId":"run-1","status":"completed","version":2,"startedAt":1,"finishedAt":2,"groups":[],"items":[],"summary":{"total":0,"completed":0,"ok":0,"warning":0,"error":0,"skipped":0}}}}"""
        const val EVENTS = """{"ok":true,"data":{"events":[],"page":1,"pageSize":20,"total":0,"totalPages":1,"storage":{"sizeBytes":0,"retentionDays":3,"minimumLevel":"error"},"facets":{"sources":[],"levels":[]}}}"""
        const val LOG_SETTINGS = """{"ok":true,"data":{"storage":{"sizeBytes":0,"retentionDays":3,"minimumLevel":"error"},"minDays":1,"maxDays":365}}"""
        const val KINDLE_TASK_PAYLOAD = """{"ok":true,"data":{"task":{"id":"task-1","userId":"user-1","bookId":"book-1","resourceId":"resource-1","assetId":"asset-1","bookTitle":"Book","resourceTitle":"EPUB","fileName":"book.epub","format":"EPUB","mimeType":"application/epub+zip","sizeBytes":42,"senderEmail":"sender@example.com","recipientEmail":"reader@kindle.com","subject":"Book","smtpHost":"smtp.example.com","smtpPort":587,"smtpSecurity":"starttls","smtpUsername":"reader","messageId":null,"status":"queued","attemptCount":0,"nextAttemptAt":null,"errorMessage":null,"startedAt":null,"sentAt":null,"createdAt":"2026-08-12T00:00:00Z","updatedAt":"2026-08-12T00:00:00Z","canCancel":true,"canRetry":false,"canDelete":false}}}"""
    }
}
