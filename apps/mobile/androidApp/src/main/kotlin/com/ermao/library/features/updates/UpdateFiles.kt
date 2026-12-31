package com.ermao.library.features.updates

import com.ermao.library.shared.modules.downloads.DownloadByteSinkSession
import com.ermao.library.shared.modules.updates.AndroidPackageClient
import com.ermao.library.shared.modules.updates.AndroidPart
import com.ermao.library.shared.modules.updates.MobileArtifact
import com.ermao.library.shared.modules.updates.MobilePlan
import com.ermao.library.shared.modules.updates.MobileTransfer
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun File.packageDigest(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    inputStream().use { input ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHexString()
}

internal suspend fun File.matches(expected: MobileArtifact): Boolean =
    isFile && length() == expected.size && packageDigest() == expected.sha256

/** The plan ID binds a partial file to the target and the exact ordering of literal bytes. */
internal class UpdatePayloadSink(
    file: File, resumeFrom: Long, private val total: Long,
) : DownloadByteSinkSession {
    private var received = resumeFrom
    private val output = FileOutputStream(file.also {
        require(resumeFrom == 0L || it.length() == resumeFrom)
    }, resumeFrom > 0)

    override suspend fun write(bytes: ByteArray) {
        require(bytes.size <= total - received)
        output.write(bytes)
        received += bytes.size
    }

    override suspend fun commit(expectedTotalBytes: Long): String {
        output.close()
        check(received == total && total == expectedTotalBytes)
        return "payload"
    }

    // The authenticated transfer checks Content-Range before opening the sink. A
    // partial file is never installed and will be checked again after reconstruction.
    override suspend fun abort() = output.close()
}

internal suspend fun assemblePackage(
    source: File?, payload: File, plan: MobilePlan, target: File,
) {
    val scratch = File(target.parentFile, "${target.name}.assembling")
    try {
        require(payload.length() == plan.downloadSize)
        val buffer = ByteArray(64 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")
        source?.let { RandomAccessFile(it, "r") }.use { installed ->
            RandomAccessFile(payload, "r").use { downloaded ->
                scratch.outputStream().use { output ->
                    for (piece in plan.pieces) {
                        val input = if (piece.offset == -1L) downloaded else {
                            checkNotNull(installed).apply { seek(piece.offset) }
                        }
                        var left = piece.size
                        while (left > 0L) {
                            currentCoroutineContext().ensureActive()
                            val n = minOf(left, buffer.size.toLong()).toInt()
                            input.readFully(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                            left -= n
                        }
                    }
                    output.fd.sync()
                }
            }
        }
        if (scratch.length() != plan.size || digest.digest().toHexString() != plan.sha256) {
            check(payload.delete())
            error("Package digest mismatch")
        }
        check(scratch.renameTo(target))
        check(payload.delete())
    } finally {
        if (scratch.exists()) scratch.delete()
    }
}

internal class UpdateFiles(private val directory: File) {
    fun apk(part: AndroidPart) = File(directory, "${part.key}.apk")

    private data class Pending(
        val part: AndroidPart, val source: File?, val transfer: MobileTransfer, val payload: File,
    )

    suspend fun stage(
        client: AndroidPackageClient, offer: Offer, installed: Map<AndroidPart, File>,
        checkAccount: () -> Unit, progress: (Long, Long) -> Unit,
    ) {
        check(directory.isDirectory || directory.mkdirs())
        val pending = offer.parts.mapNotNull { part ->
            checkAccount()
            val target = apk(part)
            if (target.matches(offer.release.artifact(part))) return@mapNotNull null
            if (target.exists()) check(target.delete())
            val source = installed[part]?.takeIf { it.isFile }
            val transfer = client.transfer(offer.release, part, source?.packageDigest(), source?.length() ?: 0)
            val payload = File(directory, "${part.key}-${transfer.plan.id}.part")
            if (payload.exists() && (!transfer.resumable || payload.length() > transfer.plan.downloadSize)) {
                check(payload.delete())
            }
            Pending(part, source, transfer, payload)
        }
        val total = pending.sumOf { it.transfer.plan.downloadSize }
        var completed = 0L
        for ((part, source, transfer, payload) in pending) {
            checkAccount()
            val size = transfer.plan.downloadSize
            val offset = payload.length()
            progress(completed + offset, total)
            if (offset < size) {
                client.download(transfer, offset, { UpdatePayloadSink(payload, offset, size) }) {
                    progress(completed + it, total)
                }
            } else if (size == 0L && !payload.exists()) check(payload.createNewFile())
            checkAccount()
            if (size == transfer.plan.size) {
                if (!payload.matches(offer.release.artifact(part))) {
                    check(payload.delete())
                    error("Package digest mismatch")
                }
                check(payload.renameTo(apk(part)))
            } else {
                assemblePackage(source, payload, transfer.plan, apk(part))
            }
            completed += size
        }
    }
}
