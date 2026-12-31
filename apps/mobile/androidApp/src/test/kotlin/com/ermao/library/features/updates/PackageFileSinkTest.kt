package com.ermao.library.features.updates

import com.ermao.library.shared.modules.updates.AndroidArtifact
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails
import kotlin.test.assertEquals

class PackageFileSinkTest {
    @Test
    fun onlyExactLengthAndDigestAreAccepted() = runBlocking {
        val artifact = AndroidArtifact(3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val file = File.createTempFile("package", ".apk")
        try {
            for (invalid in listOf("xyz", "a", "abcd")) {
                val sink = PackageFileSink(file, artifact)
                assertFails {
                    sink.write(invalid.encodeToByteArray())
                    sink.commit(3)
                }
                sink.abort()
            }
            val valid = PackageFileSink(file, artifact)
            valid.write("a".encodeToByteArray())
            valid.write("bc".encodeToByteArray())
            assertEquals(artifact.sha256, valid.commit(3))
            assertContentEquals("abc".encodeToByteArray(), file.readBytes())
        } finally {
            file.delete()
        }
    }
}
