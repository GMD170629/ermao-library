package com.ermao.library.shared.modules.updates

import com.ermao.library.shared.modules.downloads.DownloadByteSinkSession
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val TOKEN = "https://ghcr.io/token?service=ghcr.io&scope=repository%3Agmd170629%2Fermao-library-updates%3Apull"
private const val BLOBS = "https://ghcr.io/v2/gmd170629/ermao-library-updates/blobs/sha256:"

// Only for the reissued 1.10.0 client paired with pre-migration servers.
// The installer checks this digest against the signed base before calling us.
internal suspend fun downloadPinnedComponent(
    artifact: MobileArtifact,
    begin: suspend () -> DownloadByteSinkSession,
    progress: (Long) -> Unit,
) {
    val client = HttpClient {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 60_000
            requestTimeoutMillis = 1_800_000
        }
    }
    try {
        val token = client.prepareGet(TOKEN).execute { response ->
            check(response.status.value == 200)
            val channel = response.bodyAsChannel()
            val buffer = ByteArray(16385)
            var length = 0
            while (true) {
                val n = channel.readAvailable(buffer, length, buffer.size - length)
                if (n < 0) break
                length += n
                check(length < buffer.size)
            }
            Json.parseToJsonElement(buffer.decodeToString(0, length)).jsonObject
                .getValue("token").jsonPrimitive.content
        }
        suspend fun read(url: String, bearer: String?): String? =
            client.prepareGet(url) {
                if (bearer != null) header("Authorization", "Bearer " + bearer)
                header("Accept-Encoding", "identity")
            }.execute { response ->
                if (bearer != null && response.status.value in listOf(301, 302, 303, 307, 308)) {
                    return@execute checkNotNull(response.headers["Location"])
                }
                check(response.status.value == 200)
                val channel = response.bodyAsChannel()
                val sink = begin()
                var done = false
                try {
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = channel.readAvailable(buffer, 0, buffer.size)
                        if (n < 0) break
                        total += n
                        check(total <= artifact.size)
                        sink.write(buffer.copyOf(n))
                        progress(total)
                    }
                    check(total == artifact.size)
                    sink.commit(total)
                    done = true
                } finally {
                    if (!done) sink.abort()
                }
                null
            }
        val location = read(BLOBS + artifact.sha256, token) ?: return
        val cdn = Url(location)
        check(cdn.protocol == URLProtocol.HTTPS && cdn.host == "pkg-containers.githubusercontent.com" &&
            cdn.port == 443 && cdn.user == null && cdn.password == null)
        read(location, null)
    } finally {
        client.close()
    }
}
