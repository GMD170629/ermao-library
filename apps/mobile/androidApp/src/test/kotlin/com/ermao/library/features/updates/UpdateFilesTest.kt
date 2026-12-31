package com.ermao.library.features.updates

import com.ermao.library.shared.modules.updates.MobilePiece
import com.ermao.library.shared.modules.updates.MobilePlan
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import org.junit.Test

class UpdateFilesTest {
    private val expected = "cabNEWabc"
    private val sha = MessageDigest.getInstance("SHA-256").digest(expected.encodeToByteArray()).toHexString()
    private val plan = MobilePlan("d".repeat(64), sha, 9, listOf(
        MobilePiece(2, 3), MobilePiece(-1, 3), MobilePiece(0, 3),
    ))

    @Test
    fun interruptedLiteralBytesResumeBeforeReassemblingInTargetOrder() = runBlocking {
        val folder = createTempDirectory().toFile()
        try {
            val installed = File(folder, "installed.apk").apply { writeText("abcab") }
            val payload = File(folder, "new.part")
            val apk = File(folder, "new.apk")
            UpdatePayloadSink(payload, 0, 3).apply {
                write("N".encodeToByteArray())
                pause()
            }
            assertEquals(1L, payload.length())
            assertFails { UpdatePayloadSink(payload, 2, 3) }
            UpdatePayloadSink(payload, 1, 3).apply {
                write("EW".encodeToByteArray())
                commit(3)
            }
            assemblePackage(installed, payload, plan, apk)
            assertEquals(expected, apk.readText())
            assertEquals(sha, apk.packageDigest())
            assertFalse(payload.exists())
            assertEquals("abcab", installed.readText())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun damagedSourceOrPayloadCannotBecomeAnInstallCandidate() = runBlocking {
        val folder = createTempDirectory().toFile()
        try {
            val installed = File(folder, "old.apk").apply { writeText("abcab") }
            val apk = File(folder, "new.apk")
            val payload = File(folder, "new.part")
            for ((source, body) in listOf("abcab" to "NEX", "abcba" to "NEW", "ab" to "NEW", "abcab" to "NE")) {
                installed.writeText(source)
                payload.writeText(body)
                assertFails { assemblePackage(installed, payload, plan, apk) }
                assertFalse(apk.exists())
                assertFalse(File(folder, "new.apk.assembling").exists())
            }
        } finally {
            folder.deleteRecursively()
        }
    }
}
