package com.ermao.library.features.updates

import com.ermao.library.BuildConfig
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.modules.auth.MobileRuntime
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.updates.AndroidPackageClient
import com.ermao.library.shared.modules.updates.AndroidPart
import com.ermao.library.shared.modules.updates.AndroidRelease
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

internal data class Offer(val release: AndroidRelease, val parts: List<AndroidPart>, val notes: String = "") {
    val bytes = parts.sumOf { release.artifact(it).size }
}

internal class AndroidPackageUpdates(
    private val runtime: MobileRuntime,
    private val factory: ApiClientFactory,
    val installer: AndroidPackageInstaller,
) {
    suspend fun latest(chinese: Boolean): Offer? = withClient { client, _ ->
        val release = client.release()
        if (release.code <= BuildConfig.VERSION_CODE) null else {
            Offer(release, plan(release, AndroidPart.Base), client.notes(release, chinese))
        }
    }

    suspend fun component(part: AndroidPart): Offer = withClient { client, _ ->
        val release = client.release(BuildConfig.VERSION_NAME)
        Offer(release, plan(release, part))
    }

    private fun plan(release: AndroidRelease, part: AndroidPart) =
        release.plan(part, installer.installed(), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    suspend fun install(offer: Offer, progress: (Long) -> Unit) = withClient { client, verify ->
        installer.install(client, offer.release, offer.parts, verify, progress)
    }

    private suspend fun <T> withClient(
        operation: suspend (AndroidPackageClient, () -> Unit) -> T,
    ): T = coroutineScope {
        val account = runtime.currentSession as? AppSession.Authenticated ?: error("Sign in required")
        val observation = runtime.observeSession {
            if (it != account) cancel("Server or account changed")
        }
        try {
            val client = AndroidPackageClient(factory.create(account.profile))
            try {
                val verify = {
                    ensureActive()
                    check(runtime.currentSession == account)
                }
                verify()
                operation(client, verify).also { verify() }
            } finally {
                client.close()
            }
        } finally {
            observation.cancel()
        }
    }
}
