package com.ermao.library.features.reader.infrastructure

import android.content.Context
import android.util.Base64
import com.ermao.library.features.reader.application.ReaderStyleAssets
import com.ermao.library.shared.modules.reader.ReaderDocumentPresentation
import com.ermao.library.shared.modules.reader.ReaderPreferences
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.r2.shared.util.Url

internal class AndroidReaderStyleAssets(context: Context, namespace: String) : ReaderStyleAssets, com.ermao.library.shared.modules.reader.ReaderPreferenceFiles {
    private val root = File(context.applicationContext.filesDir, "reader-styles/$namespace")

    private fun file(id: String): File {
        require(id.isNotBlank() && id.all { it.isLetterOrDigit() || it == '_' || it == '-' })
        return File(root, id).also { require(it.canonicalFile.parentFile == root.canonicalFile) }
    }

    override fun hasOriginal(id: String) = file(id).isFile

    override fun readOriginal(id: String): ByteArray? =
        try { file(id).readBytes() } catch (_: FileNotFoundException) { null }

    override suspend fun read(id: String): ByteArray? = withContext(Dispatchers.IO) { readOriginal(id) }

    override suspend fun typeface(id: String): android.graphics.Typeface? = withContext(Dispatchers.IO) {
        if (id.isBlank()) null else file(id).takeIf { it.isFile }?.let { android.graphics.Typeface.Builder(it).build() }
    }

    override suspend fun save(bytes: ByteArray): String = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        check(storeOriginal(id, bytes))
        id
    }

    override fun storeOriginal(id: String, bytes: ByteArray): Boolean {
        val output = file(id)
        check(root.isDirectory || root.mkdirs())
        try { output.writeBytes(bytes) } catch (e: Exception) {
            output.delete()
            throw e
        }
        return true
    }

    override suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        val output = file(id)
        check(!output.exists() || output.delete())
    }
}

/** Readium accepts a font declaration at construction. Later imports can be used
 * on the current page without recreating the navigator. */
internal class AndroidReaderDocumentStyle(private val assets: ReaderStyleAssets?) {
    private var declared: Map<String, Url> = emptyMap()
    private val encoded = mutableMapOf<String, String>()

    private suspend fun data(id: String): String? {
        if (id.isEmpty()) return null
        return encoded[id] ?: assets?.read(id)?.let { bytes ->
            Base64.encodeToString(bytes, Base64.NO_WRAP).also { encoded[id] = it }
        }
    }

    suspend fun declarations(preferences: ReaderPreferences): Map<String, Url> = withContext(Dispatchers.IO) {
        val id = preferences.epub.personal.chineseFont
        val bytes = data(id) ?: return@withContext emptyMap()
        val url = Url("data:font/ttf;base64,$bytes") ?: return@withContext emptyMap()
        mapOf(id to url).also { declared = it }
    }

    suspend fun script(preferences: ReaderPreferences, systemDark: Boolean): String = withContext(Dispatchers.IO) {
        val personal = preferences.epub.personal
        val fonts = listOf(personal.chineseFont, personal.latinFont).filter { id -> personal.fonts.any { it.id == id } }
        encoded.keys.retainAll(fonts)
        val sources = fonts.filter { it !in declared || it == personal.latinFont }
            .mapNotNull { id -> data(id)?.let { id to it } }.toMap()
        ReaderDocumentPresentation.script(preferences, systemDark, sources, declared.keys)
    }
}
