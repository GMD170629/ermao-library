package com.ermao.library.shared.core.network

import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl

import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.Url
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

interface CookieVault {
    suspend fun load(profileId: String): List<PersistedCookie>

    suspend fun mutate(
        profileId: String,
        transform: (List<PersistedCookie>) -> List<PersistedCookie>,
    ): List<PersistedCookie>

    suspend fun clear(profileId: String)
}

/**
 * Coordinates profile cookie mutations across independently composed vault instances.
 *
 * Mobile capability factories intentionally create short-lived clients. Every cookie write
 * must therefore reload and mutate the latest persisted aggregate while holding this shared
 * profile lock; an instance-local mutex cannot prevent a stale aggregate from another client
 * overwriting a refreshed session or locale cookie.
 */
internal object CookieMutationCoordinator {
    private val registryMutex = Mutex()
    private val profileMutexes = mutableMapOf<String, Mutex>()

    suspend fun <T> withProfileLock(
        profileId: String,
        operation: suspend () -> T,
    ): T {
        val profileMutex = registryMutex.withLock {
            profileMutexes.getOrPut(profileId, ::Mutex)
        }
        return profileMutex.withLock { operation() }
    }
}

@Serializable
data class PersistedCookie(
    val name: String,
    val value: String,
    val encoding: String,
    val receivedAtMillis: Long,
    val effectiveExpiresAtMillis: Long?,
    val requestScheme: String,
    val requestHost: String,
    val domain: String?,
    val path: String?,
    val secure: Boolean,
    val httpOnly: Boolean,
    val extensions: Map<String, String?>,
    val deployment: String? = null,
)

internal class PersistentCookiesStorage(
    private val profileId: String,
    private val vault: CookieVault,
    private val deployment: ServerBaseUrl? = null,
    private val probeOnly: Boolean = false,
    private val nowMillis: () -> Long = { currentEpochMillis() },
) : CookiesStorage {
    private val mutex = Mutex()
    private val delegate = AcceptAllCookiesStorage()
    private var loaded = false
    private var persistedCookies: List<PersistedCookie> = emptyList()

    override suspend fun get(requestUrl: Url): List<Cookie> = mutex.withLock {
        if (!appliesTo(requestUrl)) return@withLock emptyList()
        if (!probeOnly) ensureLoaded()
        val own = if (probeOnly) emptyList() else delegate.get(requestUrl)
        if (deployment?.isFnosGateway != true) return@withLock own
        val nas = vault.load(fnosCookieKey(profileId)).filter {
            it.deployment == deployment.value && !it.isExpired(nowMillis())
        }.map { it.toKtorCookie() }
        own + nas
    }

    private fun appliesTo(url: Url): Boolean = deployment == null ||
        url.toString().startsWith(deployment.value + "/")

    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) {
        if (!appliesTo(requestUrl)) return
        mutex.withLock {
            if (deployment?.isFnosGateway == true && !cookie.name.startsWith("shuku_")) {
                val persisted = cookie.toPersisted(requestUrl, nowMillis())
                vault.mutate(fnosCookieKey(profileId)) { previous ->
                    (previous.filterNot { it.deployment == deployment.value && it.name == cookie.name } + persisted)
                        .filterNot { it.isExpired(nowMillis()) }
                }
                return@withLock
            }
            if (probeOnly) return@withLock
            ensureLoaded()
            delegate.addCookie(requestUrl, cookie)
            val persisted = cookie.toPersisted(requestUrl, nowMillis())
            persistedCookies = vault.mutate(profileId) { latestCookies ->
                latestCookies
                    .filterNot { it.sameIdentityAs(persisted) }
                    .let { existing -> if (persisted.isExpired(nowMillis())) existing else existing + persisted }
                    .filterNot { it.isExpired(nowMillis()) }
            }
        }
    }

    override fun close() {
        delegate.close()
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        val now = nowMillis()
        persistedCookies = vault.mutate(profileId) { latestCookies ->
            latestCookies.filterNot { it.isExpired(now) }
        }
        persistedCookies.filter { it.deployment == deployment?.value }.forEach { persisted ->
            val sourceUrl = persisted.sourceUrl()
            delegate.addCookie(sourceUrl, persisted.toKtorCookie())
        }
        loaded = true
    }

    private fun PersistedCookie.sourceUrl(): Url {
        val cookiePath = path?.takeIf { it.startsWith('/') } ?: "/"
        return Url("$requestScheme://$requestHost$cookiePath")
    }

    private fun Cookie.toPersisted(requestUrl: Url, receivedAtMillis: Long): PersistedCookie = PersistedCookie(
        name = name,
        value = value,
        encoding = encoding.name,
        receivedAtMillis = receivedAtMillis,
        effectiveExpiresAtMillis = maxAge
            ?.let { receivedAtMillis + it.toLong() * 1_000L }
            ?: expires?.timestamp,
        requestScheme = requestUrl.protocol.name,
        requestHost = requestUrl.host,
        domain = domain,
        path = path,
        secure = secure,
        httpOnly = httpOnly,
        extensions = extensions,
        deployment = deployment?.value,
    )

    private fun PersistedCookie.toKtorCookie(): Cookie = Cookie(
        name = name,
        value = value,
        encoding = CookieEncoding.entries.firstOrNull { it.name == encoding } ?: CookieEncoding.URI_ENCODING,
        expires = effectiveExpiresAtMillis?.let(::GMTDate),
        domain = domain,
        path = path,
        secure = secure,
        httpOnly = httpOnly,
        extensions = extensions,
    )

    private fun PersistedCookie.sameIdentityAs(other: PersistedCookie): Boolean =
        name == other.name &&
            deployment == other.deployment &&
            domain.orEmpty().lowercase() == other.domain.orEmpty().lowercase() &&
            (domain != null || requestHost.equals(other.requestHost, ignoreCase = true)) &&
            path.orEmpty() == other.path.orEmpty()

    private fun PersistedCookie.isExpired(now: Long): Boolean =
        effectiveExpiresAtMillis?.let { it <= now } == true
}

internal expect fun currentEpochMillis(): Long
