package com.ermao.library.features.me.platform

import android.util.AtomicFile
import com.ermao.library.features.me.application.AvatarCache
import com.ermao.library.features.me.application.CachedAvatar
import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AndroidAvatarCache(directory: File, val namespace: PrivateDataNamespace) : AvatarCache {
    val sessionKey = UUID.randomUUID().toString()
    private val file = AtomicFile(File(directory, "avatar-${key(namespace)}"))
    @Volatile private var active = true

    override suspend fun read(): CachedAvatar? = withContext(io) {
        if (!active) return@withContext null
        val value = try {
            DataInputStream(file.openRead().buffered()).use { input ->
                CachedAvatar(input.readUTF(), input.readUTF().ifEmpty { null }, input.readBytes())
            }
        } catch (_: IOException) {
            return@withContext null
        }
        if (validImage(value.bytes)) value else {
            file.delete()
            null
        }
    }

    override suspend fun replace(value: CachedAvatar?): Boolean = withContext(io) {
        if (!active) return@withContext false
        if (value == null) {
            file.delete()
            return@withContext true
        }
        if (!validImage(value.bytes)) return@withContext false
        currentCoroutineContext().ensureActive()
        try {
            val stream = file.startWrite()
            try {
                val output = DataOutputStream(stream.buffered())
                output.writeUTF(value.url)
                output.writeUTF(value.etag.orEmpty())
                output.write(value.bytes)
                output.flush()
                currentCoroutineContext().ensureActive()
                file.finishWrite(stream)
            } catch (error: Exception) {
                file.failWrite(stream)
                throw error
            }
        } catch (_: IOException) {
            // A valid response can still be shown if the cache cannot be written.
            file.delete()
        }
        active
    }

    fun invalidate() {
        active = false
        CoroutineScope(io).launch { file.delete() }
    }

    private fun validImage(bytes: ByteArray): Boolean {
        val preview = try {
            decodeBoundedAvatarPreview(bytes)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return false
        preview.recycle()
        return true
    }

    private companion object {
        val io = Dispatchers.IO.limitedParallelism(1)

        fun key(namespace: PrivateDataNamespace): String {
            val identity = with(namespace) { "$serverIdentity\u0000$userId\u0000$authorizationVersion" }
            return MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }
}
