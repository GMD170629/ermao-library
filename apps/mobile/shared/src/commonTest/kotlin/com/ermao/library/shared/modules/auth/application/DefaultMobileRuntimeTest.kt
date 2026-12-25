package com.ermao.library.shared.modules.auth.application

import com.ermao.library.shared.core.network.ApiClient
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.core.network.AppErrorKind
import com.ermao.library.shared.core.network.InMemoryCookieVault
import com.ermao.library.shared.core.network.PersistentCookiesStorage
import com.ermao.library.shared.core.network.fnosCookieKey
import com.ermao.library.shared.modules.auth.FnosWebSession
import com.ermao.library.shared.modules.auth.MobileSignInRequest
import com.ermao.library.shared.modules.auth.isMobileInvitation
import com.ermao.library.shared.modules.auth.RuntimeOperationResult
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.auth.domain.EpochMillisClock
import com.ermao.library.shared.modules.auth.infrastructure.KtorAuthGateway
import com.ermao.library.shared.modules.servers.application.InMemoryServerProfileRepository
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerConnectionDraft
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode
import com.ermao.library.shared.modules.servers.infrastructure.KtorServerProbe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

class DefaultMobileRuntimeTest {
    @Test
    fun loginToNewServerSavesHostnameProfileOnlyAfterVerifiedAuthentication() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_COMPLETE),
            Response(200, SESSION),
            Response(200, SESSION),
        )
        val runtime = harness.runtime()

        val result = runtime.loginToServer(
            "https://Books.Example/library/",
            " reader ",
            "secret",
        )

        assertIs<RuntimeOperationResult.Success>(result)
        val saved = requireNotNull(harness.profiles.activeProfile())
        assertEquals("books.example", saved.displayName)
        assertEquals("https://books.example/library", saved.baseUrl.value)
        assertEquals("server-fixture", saved.serverIdentity)
        assertIs<AppSession.Authenticated>(runtime.currentSession)
        assertEquals(
            listOf(
                "/library/api/health",
                "/library/api/mobile/compatibility",
                "/library/api/auth/setup/status",
                "/library/api/auth/login",
                "/library/api/auth/me",
            ),
            harness.requestPaths,
        )
    }

    @Test
    fun loginToSavedAddressUsesTheCurrentCompatibleServerIdentity() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_COMPLETE),
            Response(200, SESSION),
            Response(200, SESSION),
        )
        harness.profiles.upsert(profile().copy(serverIdentity = "previous-server-identity"))
        val runtime = harness.runtime()

        val result = runtime.loginToServer(
            "https://books.example",
            "reader",
            "secret",
        )

        assertIs<RuntimeOperationResult.Success>(result)
        assertEquals("server-fixture", requireNotNull(harness.profiles.activeProfile()).serverIdentity)
        assertIs<AppSession.Authenticated>(runtime.currentSession)
        assertEquals(
            listOf(
                "/api/health",
                "/api/mobile/compatibility",
                "/api/auth/setup/status",
                "/api/auth/login",
                "/api/auth/me",
            ),
            harness.requestPaths,
        )
    }

    @Test
    fun startupAcceptsTheCurrentIdentityForASavedCompatibleAddress() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_COMPLETE),
            Response(200, SESSION),
        )
        harness.profiles.upsert(profile().copy(serverIdentity = "previous-server-identity"))
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Success>(runtime.start())

        assertEquals("server-fixture", requireNotNull(harness.profiles.activeProfile()).serverIdentity)
        assertIs<AppSession.Authenticated>(runtime.currentSession)
        Unit
    }

    @Test
    fun invalidCredentialsDoNotSaveANewServerProfile() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_COMPLETE),
            Response(401, UNAUTHORIZED),
        )
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Failure>(
            runtime.loginToServer("https://books.example", "reader", "wrong"),
        )

        assertTrue(harness.profiles.profiles().isEmpty())
        val failed = assertIs<AppSession.LoginFailed>(runtime.currentSession)
        assertEquals("INVALID_CREDENTIALS", failed.failureCode)
        assertEquals("https://books.example", failed.profile.baseUrl.value)
    }

    @Test
    fun setupRequiredServerIsSavedOnlyAfterSetupAndMeSucceed() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_REQUIRED),
            Response(201, SETUP_SESSION),
            Response(200, SESSION),
        )
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Success>(
            runtime.loginToServer("https://books.example", "admin", "long-secret"),
        )
        assertIs<AppSession.SetupRequired>(runtime.currentSession)
        assertTrue(harness.profiles.profiles().isEmpty())

        assertIs<RuntimeOperationResult.Success>(
            runtime.setupInitialAdmin("Admin", "admin", "long-secret", "en-US"),
        )
        assertEquals("books.example", requireNotNull(harness.profiles.activeProfile()).displayName)
        assertIs<AppSession.Authenticated>(runtime.currentSession)
        Unit
    }

    @Test
    fun failedPostSetupVerificationDoesNotSaveNewServer() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_REQUIRED),
            Response(201, SETUP_SESSION),
            Response(503, UNAVAILABLE),
        )
        val runtime = harness.runtime()

        runtime.loginToServer("https://books.example", "admin", "long-secret")
        assertIs<RuntimeOperationResult.Failure>(
            runtime.setupInitialAdmin("Admin", "admin", "long-secret", "en-US"),
        )

        assertTrue(harness.profiles.profiles().isEmpty())
        Unit
    }

    @Test
    fun connectRunsHealthCompatibilityAndSetupInOrder() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_REQUIRED),
        )
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Success>(
            runtime.connectServer(ServerConnectionDraft("Books", "https://books.example")),
        )
        assertIs<AppSession.SetupRequired>(runtime.currentSession)
        assertEquals(
            listOf("/api/health", "/api/mobile/compatibility", "/api/auth/setup/status"),
            harness.requestPaths,
        )
        val saved = requireNotNull(harness.profiles.activeProfile())
        assertEquals("server-fixture", saved.serverIdentity)
        assertTrue(saved.id != saved.serverIdentity)
    }

    @Test
    fun health503WithASuccessEnvelopeStillStopsTheGate() = runBlocking {
        val harness = RuntimeHarness(Response(503, HEALTHY))
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Failure>(
            runtime.connectServer(ServerConnectionDraft("Books", "https://books.example")),
        )
        assertIs<AppSession.ServerConnectionFailed>(runtime.currentSession)
        assertEquals(listOf("/api/health"), harness.requestPaths)
    }

    @Test
    fun loginRequiresMeAndDeferredRefreshKeepsTheVerifiedSession() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_COMPLETE),
            Response(401, UNAUTHORIZED),
            Response(200, SESSION),
            Response(200, SESSION, mapOf("X-Shuku-Session-Refresh" to "required")),
            Response(503, REFRESH_DEFERRED),
        )
        harness.profiles.upsert(profile())
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Failure>(runtime.start())
        assertIs<AppSession.SessionExpired>(runtime.currentSession)
        assertIs<RuntimeOperationResult.Success>(runtime.login("reader", "secret"))
        val authenticated = assertIs<AppSession.Authenticated>(runtime.currentSession)
        assertEquals("server-fixture", authenticated.identity.namespace.serverIdentity)
        assertEquals("user-1", authenticated.identity.namespace.userId)
        assertEquals(7, authenticated.identity.namespace.authorizationVersion)
        assertTrue(authenticated.authorization.allLibraryScopes)
        assertEquals(
            listOf(
                "/api/health",
                "/api/mobile/compatibility",
                "/api/auth/setup/status",
                "/api/auth/me",
                "/api/auth/login",
                "/api/auth/me",
                "/api/auth/session/refresh",
            ),
            harness.requestPaths,
        )
    }

    @Test
    fun serviceFailureDuringLoginIsRetryableAndNotInvalidCredentials() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_COMPLETE),
            Response(401, UNAUTHORIZED),
            Response(503, UNAVAILABLE),
        )
        harness.profiles.upsert(profile())
        val runtime = harness.runtime()
        runtime.start()

        runtime.login("reader", "secret")

        val failure = assertIs<AppSession.LoginFailed>(runtime.currentSession)
        assertEquals("UNAVAILABLE", failure.failureCode)
        assertEquals("reader", failure.account)
    }

    @Test
    fun invalidCredentialsRemainOnTheLoginGate() = runBlocking {
        val harness = authenticatedServerHarness(Response(401, UNAUTHORIZED))
        val runtime = harness.runtime()
        runtime.start()

        assertIs<RuntimeOperationResult.Failure>(runtime.login(" Reader ", "wrong"))

        val failure = assertIs<AppSession.LoginFailed>(runtime.currentSession)
        assertEquals("Reader", failure.account)
        assertEquals("INVALID_CREDENTIALS", failure.failureCode)
    }

    @Test
    fun disabledAccountHasADistinctStableState() = runBlocking {
        val harness = authenticatedServerHarness(Response(403, ACCOUNT_DISABLED))
        val runtime = harness.runtime()
        runtime.start()

        assertIs<RuntimeOperationResult.Failure>(runtime.login("reader", "secret"))

        val disabled = assertIs<AppSession.AccountDisabled>(runtime.currentSession)
        assertEquals("reader", disabled.account)
    }

    @Test
    fun nestedSetupRequiredDuringLoginReturnsToTheBlockingGate() = runBlocking {
        val harness = authenticatedServerHarness(Response(409, NESTED_SETUP_REQUIRED))
        val runtime = harness.runtime()
        runtime.start()

        assertIs<RuntimeOperationResult.Failure>(runtime.login("reader", "secret"))

        assertIs<AppSession.SetupRequired>(runtime.currentSession)
        Unit
    }

    @Test
    fun setupCreatesSessionThenRequiresMeAndWritesVerifiedSession() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_REQUIRED),
            Response(201, SETUP_SESSION),
            Response(200, SESSION),
        )
        val runtime = harness.runtime()
        runtime.connectServer(ServerConnectionDraft("Books", "https://books.example"))

        assertIs<RuntimeOperationResult.Success>(
            runtime.setupInitialAdmin("Reader", "reader", "long-secret", "zh-CN"),
        )

        val authenticated = assertIs<AppSession.Authenticated>(runtime.currentSession)
        val verifiedSession = requireNotNull(harness.verifiedSessions.load(authenticated.profile.id))
        assertEquals(harness.now, verifiedSession.lastValidatedAtEpochMillis)
        assertEquals(
            listOf(
                "/api/health",
                "/api/mobile/compatibility",
                "/api/auth/setup/status",
                "/api/auth/setup",
                "/api/auth/me",
            ),
            harness.requestPaths,
        )
    }

    @Test
    fun setupConflictRechecksStatusAndReplacesWithLogin() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_REQUIRED),
            Response(409, CONFLICT),
            Response(200, SETUP_COMPLETE),
        )
        val runtime = harness.runtime()
        runtime.connectServer(ServerConnectionDraft("Books", "https://books.example"))

        val result = assertIs<RuntimeOperationResult.Success>(
            runtime.setupInitialAdmin("Reader", "reader", "long-secret", "zh-CN"),
        )

        assertEquals("SETUP_ALREADY_COMPLETED", result.outcomeCode)
        assertIs<AppSession.SignedOut>(runtime.currentSession)
        Unit
    }

    @Test
    fun explicit401ClearsVerifiedSessionAndRequiresLogin() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, COMPATIBLE),
            Response(200, SETUP_COMPLETE),
            Response(200, SESSION),
            Response(401, UNAUTHORIZED),
        )
        harness.profiles.upsert(profile())
        val runtime = harness.runtime()
        assertIs<RuntimeOperationResult.Success>(runtime.start())

        assertIs<RuntimeOperationResult.Failure>(runtime.refreshCurrentSession())
        val expired = assertIs<AppSession.SessionExpired>(runtime.currentSession)
        assertEquals("/api/auth/avatar", expired.lastKnownIdentity?.avatarUrl)
        assertEquals(null, harness.verifiedSessions.load("server-fixture"))
        Unit
    }

    @Test
    fun unavailableSavedServerDoesNotExpireOrClearTheSession() = runBlocking {
        val harness = RuntimeHarness(Response(503, HEALTHY))
        harness.profiles.upsert(profile())
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Failure>(runtime.start())

        val unavailable = assertIs<AppSession.SignedOut>(runtime.currentSession)
        assertEquals("server-fixture", unavailable.profile.id)
        assertEquals(listOf("/api/health"), harness.requestPaths)
    }

    @Test
    fun loginDoesNotInferVersionsFromHttpErrorsOrMalformedResponses() = runBlocking {
        val html = "<html>NAS</html>"
        val spoof = """{"ok":false,"error":{"code":"CLIENT_UPDATE_REQUIRED","message":"invalid"}}"""
        val health = Response(200, HEALTHY)
        for (responses in listOf(
            listOf(Response(404, html)),
            listOf(Response(200, html)),
            listOf(Response(200, HEALTHY.replace("ermao-books", "nas"))),
            listOf(Response(503, html)),
            listOf(Response(403, html)),
            listOf(Response(429, html)),
            listOf(health, Response(404, html)),
            listOf(health, Response(200, html)),
            listOf(health, Response(200, spoof)),
            listOf(health, Response(200, COMPATIBLE.replace("server-fixture", ""))),
            listOf(health, Response(200, COMPATIBLE), Response(200, html)),
        )) {
            val harness = RuntimeHarness(*responses.toTypedArray())
            val runtime = harness.runtime()
            val result = runtime.loginToServer("https://books.example", "reader", "secret")
            assertEquals("CONNECTION_FAILED", assertIs<RuntimeOperationResult.Failure>(result).error.parameters["loginReason"])
            assertEquals("CONNECTION_FAILED", assertIs<AppSession.ServerConnectionFailed>(runtime.currentSession).reasonCode)
            assertEquals(responses.size, harness.requestPaths.size)
        }
    }

    @Test
    fun scannedLoginOnlyReportsVersionsFromSuccessfulCompatibilityChecks() = runBlocking {
        val request = access(endpoints = "\"https://books.example\"")
        val spoof = """{"ok":false,"error":{"code":"UNSUPPORTED_PROTOCOL_VERSION","message":"invalid"}}"""
        for ((body, expected) in listOf(
            "<html>NAS</html>" to "CONNECTION_FAILED",
            spoof to "CONNECTION_FAILED",
            INCOMPATIBLE_PROTOCOL to "UNSUPPORTED_PROTOCOL_VERSION",
        )) {
            val runtime = RuntimeHarness(Response(200, HEALTHY), Response(200, body)).runtime()
            val result = assertIs<RuntimeOperationResult.Failure>(runtime.signIn(request, null) {})
            assertEquals(expected, result.error.parameters["loginReason"])
        }
    }

    @Test
    fun missingFeatureIsNotAVersionMismatch() = runBlocking {
        val response = COMPATIBLE.replace("readerV5\":true", "readerV5\":false")
        val runtime = RuntimeHarness(Response(200, HEALTHY), Response(200, response)).runtime()
        runtime.loginToServer("https://books.example", "reader", "secret")
        assertEquals("FEATURE_UNAVAILABLE", assertIs<AppSession.ServerConnectionFailed>(runtime.currentSession).reasonCode)
    }

    @Test
    fun loginDistinguishesMinimumClientVersionFromPostLoginSessionFailure() = runBlocking {
        val newer = COMPATIBLE.replace("minimumSupportedClientVersion\":3", "minimumSupportedClientVersion\":4")
        val version = RuntimeHarness(Response(200, HEALTHY), Response(200, newer)).runtime()
        version.loginToServer("https://books.example", "reader", "secret")
        assertEquals("CLIENT_UPDATE_REQUIRED", assertIs<AppSession.IncompatibleServer>(version.currentSession).reasonCode)

        val session = RuntimeHarness(*ready(), Response(200, SESSION), Response(401, UNAUTHORIZED)).runtime()
        session.loginToServer("https://books.example", "reader", "secret")
        assertEquals("SESSION_CHECK_FAILED", assertIs<AppSession.LoginFailed>(session.currentSession).reasonCode)
    }

    @Test
    fun incompatibleProtocolStopsBeforeSetupAndLogin() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, HEALTHY),
            Response(200, INCOMPATIBLE_PROTOCOL),
        )
        val runtime = harness.runtime()

        assertIs<RuntimeOperationResult.Failure>(
            runtime.connectServer(ServerConnectionDraft("Books", "https://books.example")),
        )

        val incompatible = assertIs<AppSession.IncompatibleServer>(runtime.currentSession)
        assertEquals("UNSUPPORTED_PROTOCOL_VERSION", incompatible.reasonCode)
        assertEquals(
            listOf("/api/health", "/api/mobile/compatibility"),
            harness.requestPaths,
        )
    }

    @Test
    fun unsupportedSessionLocaleFailsAsProtocolViolationWithoutPersistingOfflineIdentity() = runBlocking {
        listOf(
            SESSION_WITH_UNSUPPORTED_USER_LOCALE,
            SESSION_WITH_UNSUPPORTED_PREFERENCE_LOCALE,
        ).forEach { session ->
            val harness = RuntimeHarness(
                Response(200, HEALTHY),
                Response(200, COMPATIBLE),
                Response(200, SETUP_COMPLETE),
                Response(200, session),
            )
            harness.profiles.upsert(profile())

            val failure = assertIs<RuntimeOperationResult.Failure>(harness.runtime().start())

            assertEquals(AppErrorKind.ProtocolViolation, failure.error.kind)
            assertEquals("UNSUPPORTED_LOCALE", failure.error.code)
            assertEquals(null, harness.verifiedSessions.load("server-fixture"))
        }
    }

    private suspend fun authenticatedServerHarness(loginResponse: Response): RuntimeHarness = RuntimeHarness(
        Response(200, HEALTHY),
        Response(200, COMPATIBLE),
        Response(200, SETUP_COMPLETE),
        Response(401, UNAUTHORIZED),
        loginResponse,
    ).also { harness -> harness.profiles.upsert(profile()) }

    private val gatewayUrl = requireNotNull(ServerBaseUrl.fnos("case-a")).value
    private fun access(
        endpoints: String = "\"http://192.168.1.20:3000/team\",\"$gatewayUrl\"",
        fnos: String = "",
        addressOnly: Boolean = false,
        pair: Boolean = true,
    ) = MobileSignInRequest(
        if (pair) """{"v":1,"kind":"ermao.pair","invitationId":"${"a".repeat(43)}","serverIdentity":"server-fixture","endpoints":[$endpoints]}""" else "",
        "Phone", fnos, addressOnly, preferLocal = true,
    )

    private fun enteredPhone(state: String) = Response(200, """{"ok":true,"data":{"state":"$state"}}""")
    private fun joinedPhone() = Response(200, """{"ok":true,"data":{"device":"Phone","code":"030201","applicationId":"${"b".repeat(43)}","pollIntervalMs":1,"remainingMs":300000}}""")
    private fun accountStatus(bound: Boolean) = Response(200, """{"ok":true,"data":{"bound":$bound,"supported":true,"subject":"${"c".repeat(64)}","username":"Home"}}""")
    private fun sessionIssued() = Response(200, """{"ok":true,"data":{"userId":"user-1"}}""")
    private fun accepted() = Response(200, """{"ok":true,"data":{"accepted":true}}""")
    private fun ready() = arrayOf(Response(200, HEALTHY), Response(200, COMPATIBLE), Response(200, SETUP_COMPLETE))

    @Test
    fun mobileGrantChoosesLanChecksCodeAndVerifiesReceiptBeforeKeepingBothAddresses() = runBlocking {
        val harness = RuntimeHarness(
            *ready(), joinedPhone(), enteredPhone("waiting"), Response(503, UNAVAILABLE),
            enteredPhone("approved"), sessionIssued(), Response(200, SESSION),
        )
        val runtime = harness.runtime()
        val codes = mutableListOf<String>()
        val result = runtime.signIn(access(), null) { codes += it }
        assertIs<RuntimeOperationResult.Success>(result)
        assertEquals(listOf("030201"), codes)
        val saved = requireNotNull(harness.profiles.activeProfile())
        assertEquals("http://192.168.1.20:3000/team", saved.baseUrl.value)
        assertEquals(listOf(gatewayUrl), saved.alternateUrls.map { it.value })
        assertEquals(1, harness.requestPaths.count { it.endsWith("/exchange") })
        assertEquals("/team/api/auth/me", harness.requestPaths.last())
        assertEquals("user-1", assertIs<AppSession.Authenticated>(runtime.currentSession).identity.userId)
        assertEquals(4, harness.clientsCreated)
    }

    @Test
    fun mobileGrantWebConsentIsRequiredAndCancellationDiscardsPhoneProof() = runBlocking {
        val harness = RuntimeHarness(*ready(), joinedPhone(), enteredPhone("rejected"))
        val runtime = harness.runtime()
        val result = runtime.signIn(access(), null) {}
        assertEquals("PAIR_REJECTED", assertIs<RuntimeOperationResult.Failure>(result).error.code)
        assertTrue(harness.requestPaths.none { it.endsWith("/exchange") || it.endsWith("/me") })
        assertEquals(null, harness.profiles.activeProfile())

        val cancelled = RuntimeHarness(*ready(), joinedPhone(), accepted())
        val waiting = CompletableDeferred<Unit>()
        val job = launch { cancelled.runtime().signIn(access(), null) { waiting.complete(Unit) } }
        waiting.await()
        job.cancelAndJoin()
        assertEquals("/team/api/auth/pair/cancel", cancelled.requestPaths.last())
        assertEquals(null, cancelled.profiles.activeProfile())
    }

    @Test
    fun mobileGrantLostExchangeChecksItsStatusAndMeWithoutDoubleConsumption() = runBlocking {
        val harness = RuntimeHarness(
            *ready(), joinedPhone(), enteredPhone("approved"), Response(503, UNAVAILABLE),
            enteredPhone("consumed"), Response(401, UNAUTHORIZED), accepted(),
        )
        val result = harness.runtime().signIn(access(), null) {}
        assertIs<RuntimeOperationResult.Failure>(result)
        assertEquals(1, harness.requestPaths.count { it.endsWith("/exchange") })
        assertEquals(
            listOf("/team/api/auth/pair/status", "/team/api/auth/me", "/team/api/auth/pair/cancel"),
            harness.requestPaths.takeLast(3),
        )
        assertEquals(null, harness.profiles.activeProfile())
    }

    @Test
    fun scannerKeepsReadingUntilItRecognizesACompleteInvitation() {
        assertEquals(false, isMobileInvitation("https://books.example.com"))
        assertEquals(false, isMobileInvitation("""{"kind":"ermao.pair"}"""))
        assertEquals(false, isMobileInvitation(access("\"https://name@server.example\"").invitation))
        assertTrue(isMobileInvitation(" " + access().invitation + "\n"))
    }

    @Test
    fun mobileGrantRejectsMalformedInvitationsAndWrongServerWithoutSendingGrantOrPassword() = runBlocking {
        val wrong = Response(200, COMPATIBLE.replace("server-fixture", "wrong-server"))
        val harness = RuntimeHarness(Response(200, HEALTHY), wrong)
        val runtime = harness.runtime()
        val bad = access("\"https://name@server.example\"")
        assertEquals("PAIR_INVALID", assertIs<RuntimeOperationResult.Failure>(runtime.signIn(bad, null) {}).error.code)
        assertTrue(harness.requestPaths.isEmpty())
        val result = runtime.signIn(access("\"https://books.example\""), null) {}
        assertEquals("PAIR_WRONG_SERVER", assertIs<RuntimeOperationResult.Failure>(result).error.code)
        assertEquals(listOf("/api/health", "/api/mobile/compatibility"), harness.requestPaths)
        val fillOnly = RuntimeHarness(*ready(), Response(200, HEALTHY), wrong)
        val manual = fillOnly.runtime()
        val ready = manual.signIn(access(addressOnly = true), null) {}
        val address = assertIs<RuntimeOperationResult.Success>(ready).parameters.getValue("baseUrl")
        assertEquals(null, fillOnly.profiles.activeProfile())
        assertEquals("PAIR_WRONG_SERVER", assertIs<RuntimeOperationResult.Failure>(
            manual.loginToServer(address, "reader", "fixture"),
        ).error.code)
        assertTrue(fillOnly.requestPaths.none { it.endsWith("/login") || it.endsWith("/join") })
    }

    @Test
    fun onlyExplicitGatewayChallengeRequestsFnosAuthentication() = runBlocking {
        val request = access(fnos = "case-a", pair = false)
        for ((response, expected) in listOf(
            Response(200, "<html>NAS</html>") to "FNOS_CONNECTION_FAILED",
            Response(302, "", mapOf("Location" to "/portal")) to "FNOS_CONNECTION_FAILED",
            Response(200, "invalid token") to "FNOS_LOGIN_REQUIRED",
            Response(502, "Bad gateway") to "FNOS_UPSTREAM_UNAVAILABLE",
        )) {
            val harness = RuntimeHarness(response)
            val result = harness.runtime().signIn(request, null) {}
            assertEquals(1, harness.requestPaths.size)
            assertEquals(expected, assertIs<RuntimeOperationResult.Failure>(result).error.parameters["loginReason"])
        }
        val mismatch = RuntimeHarness().runtime().signIn(request, FnosWebSession("https://other.example", "nas=ok")) {}
        assertEquals("FNOS_LOGIN_FAILED", assertIs<RuntimeOperationResult.Failure>(mismatch).error.parameters["loginReason"])
        val offline = RuntimeHarness(*ready(), Response(503, UNAVAILABLE)).runtime().signIn(request, null) {}
        assertEquals("CONNECTION_FAILED", assertIs<RuntimeOperationResult.Failure>(offline).error.parameters["loginReason"])
    }

    @Test
    fun scanUsesTheLastAttemptAndDoesNotCarryAnEarlierVersionOrWebChallenge() = runBlocking {
        val first = RuntimeHarness(Response(200, HEALTHY), Response(200, INCOMPATIBLE_PROTOCOL), Response(502, ""))
        val result = first.runtime().signIn(access(), null) {}
        assertEquals("FNOS_UPSTREAM_UNAVAILABLE", assertIs<RuntimeOperationResult.Failure>(result).error.parameters["loginReason"])
        val second = RuntimeHarness(Response(200, "invalid token"), Response(404, "missing"))
        val request = access(endpoints = "\"$gatewayUrl\",\"https://another.example\"")
        val retry = second.runtime().signIn(request, null) {}
        assertEquals("CONNECTION_FAILED", assertIs<RuntimeOperationResult.Failure>(retry).error.parameters["loginReason"])
    }

    @Test
    fun scanDistinguishesExpiredApprovalUnknownStateAndFailedSession() = runBlocking {
        val invalid = Response(409, """{"ok":false,"error":{"code":"PAIR_INVALID","message":"invalid"}}""")
        for ((responses, reason) in listOf(
            listOf(invalid) to "PAIR_EXPIRED",
            listOf(enteredPhone("unknown")) to "PAIR_FAILED",
            listOf(enteredPhone("rejected")) to "PAIR_REJECTED",
            listOf(enteredPhone("approved"), sessionIssued(), Response(401, UNAUTHORIZED)) to "PAIR_SESSION_FAILED",
        )) {
            val harness = RuntimeHarness(*ready(), joinedPhone(), *responses.toTypedArray(), accepted())
            val result = assertIs<RuntimeOperationResult.Failure>(harness.runtime().signIn(access(), null) {})
            assertEquals(reason, result.error.parameters["loginReason"])
            assertEquals(null, harness.profiles.activeProfile())
        }
    }

    @Test
    fun mobileGrantFnosNeedsCurrentWebSessionThenSeparateAccountProofAndExplicitBinding() = runBlocking {
        val harness = RuntimeHarness(
            Response(200, "invalid token\n"), *ready(), accountStatus(false),
            *ready(), joinedPhone(), enteredPhone("approved"), sessionIssued(), Response(200, SESSION), accepted(),
        )
        val runtime = harness.runtime()
        val request = access(fnos = "https://fnos.net/case-a", pair = false)
        val first = assertIs<RuntimeOperationResult.Failure>(runtime.signIn(request, null) {})
        assertEquals("FNOS_LOGIN_REQUIRED", first.error.code)
        assertEquals(gatewayUrl, first.error.parameters["baseUrl"])
        val mismatch = runtime.signIn(request, FnosWebSession("https://elsewhere.example", "nas=other")) {}
        assertEquals("FNOS_USER_CHANGED", assertIs<RuntimeOperationResult.Failure>(mismatch).error.code)
        val needBinding = runtime.signIn(request, FnosWebSession(gatewayUrl, "nas=ok; shuku_session=untrusted")) {}
        assertEquals("FNOS_BINDING_REQUIRED", assertIs<RuntimeOperationResult.Failure>(needBinding).error.code)
        assertEquals(null, harness.profiles.activeProfile())
        val signed = assertIs<RuntimeOperationResult.Success>(runtime.signIn(access(fnos = gatewayUrl), null) {})
        assertEquals("Home", signed.parameters["fnosUsername"])
        assertEquals("reader", signed.parameters["account"])
        assertTrue(harness.requestPaths.none { it.endsWith("/bind") })
        val subject = signed.parameters.getValue("fnosSubject")
        assertIs<RuntimeOperationResult.Failure>(runtime.bindFnos(subject, "other"))
        assertIs<RuntimeOperationResult.Success>(runtime.bindFnos(subject, "user-1"))
        assertEquals(ServerBaseUrl.FNOS_GATEWAY_PREFIX + "/api/auth/fnos/bind", harness.requestPaths.last())
        assertTrue(harness.requestPaths.all { it.startsWith(ServerBaseUrl.FNOS_GATEWAY_PREFIX + "/api/") })
        val profile = requireNotNull(harness.profiles.activeProfile())
        val key = fnosCookieKey(profile.id)
        assertEquals("nas", harness.cookieVault.load(key).single().name)
        runtime.forgetFnos(gatewayUrl)
        assertTrue(harness.cookieVault.load(key).isEmpty())
        assertIs<AppSession.Authenticated>(runtime.currentSession)
        Unit
    }

    @Test
    fun signedOutGatewayStartsAtTheChooserAndOnlyRenewsOnAnExplicitLogin() = runBlocking {
        val harness = RuntimeHarness(
            *ready(), accountStatus(true), sessionIssued(), Response(200, SESSION),
            Response(200, """{"ok":true,"data":{"loggedOut":true}}"""),
            Response(200, "invalid token\n"),
        )
        val runtime = harness.runtime()
        val request = access(fnos = "case-a", pair = false)
        val login = runtime.signIn(request, FnosWebSession(gatewayUrl, "nas=ok")) {}
        assertIs<RuntimeOperationResult.Success>(login)
        val profile = requireNotNull(harness.profiles.activeProfile())
        assertIs<RuntimeOperationResult.Success>(runtime.logout())
        runtime.close()
        val count = harness.requestPaths.size
        val restarted = harness.runtime()
        assertIs<RuntimeOperationResult.Success>(restarted.start())
        assertIs<AppSession.SignedOut>(restarted.currentSession)
        assertEquals(count, harness.requestPaths.size)
        assertEquals("nas", harness.cookieVault.load(fnosCookieKey(profile.id)).single().name)
        val retry = restarted.signIn(request, null) {}
        assertEquals("FNOS_LOGIN_REQUIRED", assertIs<RuntimeOperationResult.Failure>(retry).error.code)
        assertEquals(count + 1, harness.requestPaths.size)
    }

    @Test
    fun pairedLanRoutePreservesThePreviouslyVerifiedGatewayForNextSignIn() = runBlocking {
        val signedOut = Response(200, """{"ok":true,"data":{"loggedOut":true}}""")
        val harness = RuntimeHarness(
            *ready(), accountStatus(true), sessionIssued(), Response(200, SESSION), signedOut,
            *ready(), joinedPhone(), enteredPhone("approved"), sessionIssued(), Response(200, SESSION), signedOut,
            *ready(), Response(401, UNAUTHORIZED),
            *ready(), accountStatus(true), sessionIssued(), Response(200, SESSION),
        )
        val runtime = harness.runtime()
        val request = access(fnos = "case-a", pair = false)
        assertIs<RuntimeOperationResult.Success>(runtime.signIn(request, FnosWebSession(gatewayUrl, "nas=ok")) {})
        val first = requireNotNull(harness.profiles.activeProfile())
        assertIs<RuntimeOperationResult.Success>(runtime.logout())
        assertIs<RuntimeOperationResult.Success>(runtime.signIn(access(), null) {})
        assertIs<RuntimeOperationResult.Success>(runtime.logout())
        runtime.close()

        val restarted = harness.runtime()
        restarted.start()
        val summary = restarted.serverProfiles.single()
        assertEquals(first.id, summary.id)
        assertEquals("http://192.168.1.20:3000/team", summary.baseUrl)
        assertEquals(gatewayUrl, summary.fnosBaseUrl)
        val probe = PersistentCookiesStorage(summary.id, harness.cookieVault, first.baseUrl, probeOnly = true)
        assertEquals(listOf("nas"), probe.get(Url("$gatewayUrl/api/health")).map { it.name })
        assertTrue(probe.get(Url(summary.baseUrl + "/api/health")).isEmpty())
        assertIs<RuntimeOperationResult.Success>(restarted.signIn(access(fnos = requireNotNull(summary.fnosBaseUrl), pair = false), null) {})
        assertIs<AppSession.Authenticated>(restarted.currentSession)
        assertEquals(first.id, restarted.serverProfiles.single().id)
        assertEquals(gatewayUrl, restarted.serverProfiles.single().baseUrl)
    }

    @Test
    fun authenticatedGatewayStillReportsAStaleFnosLoginOnColdStart() = runBlocking {
        val harness = RuntimeHarness(
            *ready(), accountStatus(true), sessionIssued(), Response(200, SESSION),
            Response(200, "invalid token\n"),
        )
        val runtime = harness.runtime()
        val login = runtime.signIn(access(fnos = "case-a", pair = false), null) {}
        assertIs<RuntimeOperationResult.Success>(login)
        runtime.close()
        val restarted = harness.runtime()
        val refresh = assertIs<RuntimeOperationResult.Failure>(restarted.start())
        assertEquals("FNOS_LOGIN_REQUIRED", refresh.error.code)
        assertIs<AppSession.Authenticated>(restarted.currentSession)
        Unit
    }

    @Test
    fun explicitFnosLoginCanRelinkAfterReinstallWithoutInheritingOldRoutes() = runBlocking {
        val harness = RuntimeHarness(
            *ready(), accountStatus(false),
            *ready(), joinedPhone(), enteredPhone("approved"), sessionIssued(), Response(200, SESSION),
        )
        val gateway = requireNotNull(ServerBaseUrl.fnos("case-a"))
        val previous = profile().copy(
            id = "saved", serverIdentity = "removed-instance", baseUrl = gateway,
            alternateUrls = listOf(profile().baseUrl),
        )
        harness.profiles.upsert(previous)
        val runtime = harness.runtime()
        val start = runtime.signIn(access(fnos = gatewayUrl, pair = false), null) {}
        assertEquals("FNOS_BINDING_REQUIRED", assertIs<RuntimeOperationResult.Failure>(start).error.code)
        assertEquals(previous, harness.profiles.activeProfile())
        assertTrue(harness.requestPaths.none { it.endsWith("/login") || it.endsWith("/bind") })
        val confirmed = runtime.signIn(access(fnos = gatewayUrl), null) {}
        assertIs<RuntimeOperationResult.Success>(confirmed)
        assertEquals("Home", confirmed.parameters["fnosUsername"])
        val saved = requireNotNull(harness.profiles.activeProfile())
        assertEquals("saved", saved.id)
        assertEquals("server-fixture", saved.serverIdentity)
        assertEquals(listOf("http://192.168.1.20:3000/team"), saved.alternateUrls.map { it.value })
    }

    @Test
    fun mobileGrantBoundFnosIssuesAnIndependentSessionAndRejectsMismatchedUser() = runBlocking {
        for (valid in listOf(true, false)) {
            val harness = RuntimeHarness(
                *ready(), accountStatus(true), sessionIssued(),
                Response(200, if (valid) SESSION else SESSION.replace("user-1", "different")),
            )
            val runtime = harness.runtime()
            val result = runtime.signIn(access(fnos = "case-a", pair = false), null) {}
            if (valid) {
                assertIs<RuntimeOperationResult.Success>(result)
                assertEquals(gatewayUrl, harness.profiles.activeProfile()?.baseUrl?.value)
            } else {
                assertEquals("LOGIN_USER_CHANGED", assertIs<RuntimeOperationResult.Failure>(result).error.code)
                assertEquals(null, harness.profiles.activeProfile())
            }
            assertTrue(harness.requestPaths.takeLast(2).first().endsWith("/fnos/login"))
            assertTrue(harness.requestPaths.last().endsWith("/auth/me"))
        }
    }

    @Test
    fun mobileGrantRouteChangeRechecksServerUserAndKeepsProfileIdentity() = runBlocking {
        val harness = RuntimeHarness(
            *ready(), joinedPhone(), enteredPhone("approved"), sessionIssued(), Response(200, SESSION),
            *ready(), Response(401, UNAUTHORIZED), accountStatus(true), sessionIssued(), Response(200, SESSION),
            Response(200, HEALTHY), Response(200, COMPATIBLE.replace("server-fixture", "another")),
            Response(200, HEALTHY), Response(200, COMPATIBLE),
        )
        val runtime = harness.runtime()
        assertIs<RuntimeOperationResult.Success>(runtime.signIn(access(), null) {})
        val original = requireNotNull(harness.profiles.activeProfile())
        assertIs<RuntimeOperationResult.Success>(runtime.networkChanged(preferLocal = false))
        val remote = requireNotNull(harness.profiles.activeProfile())
        assertEquals(original.id, remote.id)
        assertEquals(gatewayUrl, remote.baseUrl.value)
        assertEquals(listOf(original.baseUrl), remote.alternateUrls)
        assertIs<RuntimeOperationResult.Success>(runtime.networkChanged(preferLocal = true))
        assertEquals(remote, harness.profiles.activeProfile())
        assertEquals(1, runtime.serverProfiles.size)
    }

    private class RuntimeHarness(vararg responses: Response) {
        val profiles = InMemoryServerProfileRepository()
        val verifiedSessions = InMemoryVerifiedSessionRepository()
        var now = 1_000L
        val requestPaths = mutableListOf<String>()
        private val remaining = ArrayDeque(responses.toList())
        private val json = Json { ignoreUnknownKeys = false; explicitNulls = false }

        fun runtime(): DefaultMobileRuntime = DefaultMobileRuntime(
            profileRepository = profiles,
            cookieVault = cookieVault,
            verifiedSessionRepository = verifiedSessions,
            serverProbe = KtorServerProbe(clientProvider = clientProvider),
            authGateway = KtorAuthGateway(ApiClientFactory(cookieVault), clientProvider, clientProvider),
            clock = EpochMillisClock { now },
        )

        val cookieVault = InMemoryCookieVault()
        var clientsCreated = 0
        private val clientProvider: (ServerProfile) -> ApiClient = { profile ->
                clientsCreated += 1
                val engine = MockEngine { request ->
                    requestPaths += request.url.encodedPath
                    val response = remaining.removeFirst()
                    val headers = buildList {
                        add(HttpHeaders.ContentType to listOf("application/json"))
                        response.headers.forEach { (key, value) -> add(key to listOf(value)) }
                    }
                    respond(response.body, HttpStatusCode.fromValue(response.status), headersOf(*headers.toTypedArray()))
                }
                ApiClient(profile, HttpClient(engine) { followRedirects = false }, json)
            }
    }

    private data class Response(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private companion object {
        val HEALTHY = """{"ok":true,"data":{"service":"ermao-books","status":"ok"}}"""
        val COMPATIBLE = """{"ok":true,"data":{"service":"ermao-books","serverIdentity":"server-fixture","serverVersion":"1.0","protocol":{"version":3,"minimumSupportedClientVersion":3},"readerSchemaVersion":5,"librarySchemaVersion":1,"capabilities":{"setup":true,"cookieSession":true,"readerV5":true,"mediaRange":true,"managedOfflineDownloads":true,"bookResourceAsset":true,"bookDetailManagement":false}}}"""
        val INCOMPATIBLE_PROTOCOL = """{"ok":true,"data":{"service":"ermao-books","serverIdentity":"server-fixture","serverVersion":"1.0","protocol":{"version":99,"minimumSupportedClientVersion":3},"readerSchemaVersion":5,"librarySchemaVersion":1,"capabilities":{"setup":true,"cookieSession":true,"readerV5":true,"mediaRange":true,"managedOfflineDownloads":true,"bookResourceAsset":true,"bookDetailManagement":false}}}"""
        val SETUP_REQUIRED = """{"ok":true,"data":{"initialized":false}}"""
        val SETUP_COMPLETE = """{"ok":true,"data":{"initialized":true}}"""
        val UNAUTHORIZED = """{"ok":false,"error":{"message":"UNAUTHORIZED","code":"UNAUTHORIZED"}}"""
        val UNAVAILABLE = """{"ok":false,"error":{"message":"busy","code":"UNAVAILABLE"}}"""
        val ACCOUNT_DISABLED = """{"ok":false,"error":{"message":"disabled","code":"ACCOUNT_DISABLED"}}"""
        val NESTED_SETUP_REQUIRED = """{"ok":false,"error":{"message":"setup required","details":{"code":"SETUP_REQUIRED"}}}"""
        val REFRESH_DEFERRED = """{"ok":false,"error":{"message":"SESSION_REFRESH_DEFERRED","code":"SESSION_REFRESH_DEFERRED"}}"""
        val SESSION = """{"ok":true,"data":{"user":{"id":"user-1","account":"reader","name":"Reader","role":"member","status":"active","canManageSystem":false,"canViewManualImports":false,"authzVersion":7,"avatarUrl":"/api/auth/avatar","avatarImageUrl":"/api/auth/avatar","locale":"zh-CN"},"authorization":{"isAdmin":false,"canManageSystem":false,"allLibraryScopes":true,"libraryIds":[],"canViewManualImports":false,"authzVersion":7},"preferences":{"locale":"zh-CN"}}}"""
        val SESSION_WITH_UNSUPPORTED_USER_LOCALE = """{"ok":true,"data":{"user":{"id":"user-1","account":"reader","name":"Reader","role":"member","status":"active","canManageSystem":false,"canViewManualImports":false,"authzVersion":7,"avatarUrl":"/api/auth/avatar","avatarImageUrl":"/api/auth/avatar","locale":"fr-FR"},"authorization":{"isAdmin":false,"canManageSystem":false,"allLibraryScopes":true,"libraryIds":[],"canViewManualImports":false,"authzVersion":7},"preferences":{"locale":"en-US"}}}"""
        val SESSION_WITH_UNSUPPORTED_PREFERENCE_LOCALE = """{"ok":true,"data":{"user":{"id":"user-1","account":"reader","name":"Reader","role":"member","status":"active","canManageSystem":false,"canViewManualImports":false,"authzVersion":7,"avatarUrl":"/api/auth/avatar","avatarImageUrl":"/api/auth/avatar","locale":"en-US"},"authorization":{"isAdmin":false,"canManageSystem":false,"allLibraryScopes":true,"libraryIds":[],"canViewManualImports":false,"authzVersion":7},"preferences":{"locale":"fr-FR"}}}"""
        val SETUP_SESSION = """{"ok":true,"data":{"initialized":true,"user":{"id":"user-1","account":"reader","name":"Reader","role":"admin","status":"active","canManageSystem":true,"canViewManualImports":true,"authzVersion":1,"avatarUrl":null,"avatarImageUrl":"/api/auth/avatar","locale":"zh-CN"},"authorization":{"isAdmin":true,"canManageSystem":true,"allLibraryScopes":true,"libraryIds":[],"canViewManualImports":true,"authzVersion":1},"preferences":{"locale":"zh-CN"}}}"""
        val CONFLICT = """{"ok":false,"error":{"message":"already initialized","code":"CONFLICT"}}"""

        fun profile(): ServerProfile {
            val baseUrl = (ServerBaseUrl.parse("https://books.example") as ServerBaseUrlParseResult.Valid).baseUrl
            return ServerProfile(
                id = "server-fixture",
                displayName = "Books",
                baseUrl = baseUrl,
                serverIdentity = "server-fixture",
                isActive = true,
                tlsMode = TlsMode.SystemTrust,
            )
        }
    }
}
