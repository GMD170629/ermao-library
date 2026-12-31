package com.ermao.library.features.updates

import com.ermao.library.BuildConfig
import com.ermao.library.shared.core.network.ApiClientFactory
import com.ermao.library.shared.modules.auth.MobileRuntime
import com.ermao.library.shared.modules.auth.domain.AppSession
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.updates.AndroidPackageClient
import com.ermao.library.shared.modules.updates.AndroidPart
import com.ermao.library.shared.modules.updates.AndroidRelease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

@Serializable
internal data class Offer(val release: AndroidRelease, val parts: List<AndroidPart>, val notes: String = "") {
    val bytes get() = parts.sumOf { release.artifact(it).size }
}

internal class AndroidPackageUpdates(
    private val runtime: MobileRuntime,
    private val factory: ApiClientFactory,
    val installer: AndroidPackageInstaller,
) {
    suspend fun latest(chinese: Boolean): Offer? = withClient { client, _ ->
        val release = client.release()
        if (release.code <= BuildConfig.VERSION_CODE) null else {
            val notes = try {
                client.notes(release, chinese)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A missing release note must not prevent a verified download.
                ""
            }
            Offer(release, plan(release, AndroidPart.Base), notes)
        }
    }

    suspend fun component(part: AndroidPart): Offer = withClient { client, _ ->
        val release = client.release(BuildConfig.VERSION_NAME)
        Offer(release, plan(release, part))
    }

    private fun plan(release: AndroidRelease, part: AndroidPart) =
        release.plan(part, installer.installed(), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    suspend fun install(offer: Offer, progress: (Long) -> Unit) = withClient { client, verify ->
        installer.installComponent(client, offer, verify, progress)
    }

    suspend fun stage(
        profile: ServerProfile, offer: Offer, files: UpdateFiles,
        verify: () -> Unit, progress: (Long, Long) -> Unit,
    ) {
        installer.validatePlan(offer)
        val client = AndroidPackageClient(factory.create(profile))
        try {
            files.stage(client, offer, installer.installedFiles(), verify, progress)
            verify()
            installer.validateUpdate(offer, files)
        } finally {
            client.close()
        }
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
