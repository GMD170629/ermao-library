package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.modules.reader.domain.ReaderPreferenceDelta
import com.ermao.library.shared.modules.reader.domain.ReaderDeviceSnapshot
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

class ReaderPreferenceLayersTest {
    private val remote = Json.decodeFromString<ReaderPreferenceDelta>(
        File(requireNotNull(System.getProperty("readerPreferenceFixturePath"))).readText(),
    )
    private val profile = ReaderPreferenceLayers(ReaderPreferences(), null, "novel", "phone")

    @Test
    fun deviceNamesMatchReaderClients() {
        val fixture = File(requireNotNull(System.getProperty("readerPreferenceFixturePath")))
            .resolveSibling("reader-device-names-v1.json")
        for (row in Json.decodeFromString<List<Map<String, String>>>(fixture.readText())) {
            val device = ReaderSourceDevice(row.getValue("id"), row.getValue("name"), 1)
            assertEquals(row["displayName"], device.displayName)
            assertEquals(row["kind"], device.kind)
        }
    }

    @Test
    fun deviceCopiesRespectSelectionAndOnlyDownloadMissingFiles() = runBlocking {
        val local = ReaderPreferences()
        val assets = mutableMapOf<String, ByteArray>()
        var copies = 0
        var saved: ReaderDeviceSnapshot? = null
        val port = object : ReaderPreferenceSyncPort {
            override suspend fun devices() = listOf(ReaderSourceDevice("self", "A", 1), ReaderSourceDevice("other", "B", 2))
            override suspend fun snapshot(id: String) = ReaderDeviceSnapshot("B", JsonObject(mapOf(
                "epub.fontSize" to JsonPrimitive(24), "epub.personal.paperImage" to JsonPrimitive("paper"),
                "epub.personal.paper" to JsonPrimitive("image"),
            )))
            override suspend fun publish(id: String, value: ReaderDeviceSnapshot): List<String> {
                saved = value
                return emptyList()
            }
            override suspend fun exchange(resourceId: String, patch: ReaderPreferenceDelta?) = null
            override suspend fun download(id: String): ByteArray { copies++; return byteArrayOf(1) }
            override suspend fun upload(id: String, bytes: ByteArray) = true
        }
        val storage = object : ReaderPreferenceFiles {
            override fun hasOriginal(id: String) = id in assets
            override fun readOriginal(id: String) = assets[id]
            override fun storeOriginal(id: String, bytes: ByteArray): Boolean { assets[id] = bytes; return true }
        }
        val fixed = ReaderDeviceSync(port, storage, "self", "Tablet", commonOnly = true)
        val unchanged = requireNotNull(fixed.load("other", local, listOf("theme")))
        assertEquals(local.epub.personal, unchanged.epub.personal)
        assertEquals(0, copies)
        val service = ReaderDeviceSync(port, storage, "self", "Tablet")
        assertEquals("other", service.sources()?.single()?.id)
        val text = requireNotNull(service.load("other", local, listOf("text")))
        assertEquals(24, text.epub.fontSize)
        assertEquals(local.epub.personal, text.epub.personal)
        assertEquals(0, copies)
        repeat(2) {
            val all = requireNotNull(service.load("other", local, ReaderPreferenceFields.deviceCategories.keys.toList()))
            assertEquals("paper", all.epub.personal.paperImage)
            val personal = all.epub.personal.copy(
                chineseFont = "selected",
                fonts = listOf(
                    com.ermao.library.shared.modules.reader.domain.ReaderLocalFont("selected", "A"),
                    com.ermao.library.shared.modules.reader.domain.ReaderLocalFont("unused", "B"),
                ),
            )
            assertTrue(service.upload(all.copy(epub = all.epub.copy(personal = personal))))
            assertEquals(1, (saved?.values?.get("epub.personal.fonts") as kotlinx.serialization.json.JsonArray).size)
        }
        assertEquals("Tablet", saved?.name)
        assertEquals(1, copies)
        assertEquals(JsonPrimitive(24), saved?.values?.get("epub.fontSize"))
    }

    @Test
    fun scopeFollowsBookAndTemporaryEditsEndOnClose() {
        profile.setSync(true, false)
        profile.independentGroup("width", true)
        profile.receive(remote, ReaderPreferenceDelta())
        val p = profile.effective
        assertEquals("book", profile.scope)
        assertEquals(22, p.epub.fontSize)
        assertEquals(1350, p.epub.pageWidth)
        assertEquals("my-font", p.epub.personal.chineseFont)
        assertEquals("next", p.epub.comfort.keys["d"])
        assertTrue(p.epub.comfort.showChapter)
        profile.select("session")
        profile.edit(p.copy(epub = p.epub.copy(fontSize = 26)))
        assertEquals(26, profile.effective.epub.fontSize)
        assertFalse(profile.dirty)
        fun reopen(id: String, screen: String) = ReaderPreferenceLayers(profile.defaults, profile.encode(), id, screen)
        assertEquals(22, reopen("novel", "phone").effective.epub.fontSize)
        assertEquals(20, reopen("another", "phone").effective.epub.fontSize)
        assertEquals(980, reopen("novel", "tablet").effective.epub.pageWidth)
        profile.reset("session")
        profile.reset("book")
        profile.reset("device")
        assertEquals(20, profile.effective.epub.fontSize)
        assertEquals(980, profile.effective.epub.pageWidth)
        assertEquals(JsonNull, profile.delta(remote).book?.get("epub.fontSize"))
    }

    @Test
    fun aResetOnAnotherDeviceRestoresInheritanceWithoutSendingTheOldOverride() {
        profile.setSync(true, false)
        assertEquals(remote.defaults?.keys, profile.delta(ReaderPreferenceDelta()).defaults?.keys)
        profile.receive(remote, ReaderPreferenceDelta())
        val reset = remote.copy(book = JsonObject(emptyMap()))
        profile.receive(reset, profile.delta(reset))
        assertEquals("global", profile.scope)
        assertEquals(20, profile.effective.epub.fontSize)
        assertEquals(null, profile.delta(reset).book)
    }

    @Test
    fun offlineEditsSurviveReopeningAndFilesAreOptIn() = runBlocking {
        profile.setSync(true, false)
        profile.select("book")
        profile.edit(profile.effective.copy(epub = profile.effective.epub.copy(fontSize = 24)))
        val current = ReaderPreferenceLayers(profile.defaults, profile.encode(), "novel", "phone")
        var online = false
        val originals = mutableMapOf<String, ByteArray>()
        val requests = mutableListOf<String>()
        var cloud = remote.copy(defaults = JsonObject(remote.defaults.orEmpty() + Json.decodeFromString<JsonObject>(
            """{"epub.personal.fonts":[{"id":"my-font","name":"Local font"}]}""",
        )))
        val sync = ReaderPreferenceSync(current, object : ReaderPreferenceSyncPort {
            override suspend fun exchange(resourceId: String, patch: ReaderPreferenceDelta?): ReaderPreferenceDelta? {
                if (!online) return null
                if (patch != null) cloud = cloud.copy(book = JsonObject(cloud.book.orEmpty() + patch.book.orEmpty()))
                return cloud
            }
            override suspend fun download(id: String): ByteArray {
                requests.add(id)
                return byteArrayOf(1)
            }
            override suspend fun upload(id: String, bytes: ByteArray): Boolean = error("Unexpected upload")
        }, object : ReaderPreferenceFiles {
            override fun hasOriginal(id: String) = id in originals
            override fun readOriginal(id: String): ByteArray? {
                requests.add("read:$id")
                return originals[id]
            }
            override fun storeOriginal(id: String, bytes: ByteArray): Boolean {
                originals[id] = bytes
                return true
            }
        }, "resource")

        assertFalse(sync.synchronize())
        assertTrue(current.dirty)
        assertEquals(24, current.effective.epub.fontSize)
        online = true
        assertTrue(sync.synchronize())
        assertEquals(JsonPrimitive(24), cloud.book?.get("epub.fontSize"))
        assertFalse(current.dirty)
        assertTrue(sync.synchronizeFiles())
        assertTrue(requests.isEmpty())
        current.setSync(true, true)
        assertTrue(sync.synchronizeFiles())
        assertTrue(sync.synchronizeFiles())
        assertEquals(1, sync.assetRevision)
        assertEquals(listOf("read:my-font", "my-font"), requests)
    }

    @Test
    fun initialSyncKeepsLocalImportsWithoutReversingSubsequentDeletions() {
        profile.edit(ReaderStyleLibrary.saveFont(profile.defaults, ReaderLocalFont("local", "Local")))
        profile.setSync(true, false)
        val cloud = ReaderPreferenceDelta(Json.decodeFromString<JsonObject>(
            """{"epub.personal.fonts":[{"id":"other","name":"Other"}]}""",
        ))
        val joined = profile.delta(cloud)
        profile.receive(joined, joined)
        assertEquals(listOf("other", "local"), profile.effective.epub.personal.fonts.map { it.id })
        val next = profile.delta(cloud)
        assertEquals(null, next.defaults)
        profile.receive(cloud, next)
        assertEquals(listOf("other"), profile.effective.epub.personal.fonts.map { it.id })
    }

    @Test
    fun rejectedBookEditCannotBePublishedByTheNextChange() {
        profile.setSync(true, false)
        profile.receive(remote, ReaderPreferenceDelta())
        profile.saved(profile.encode())
        profile.edit(profile.effective.copy(epub = profile.effective.epub.copy(fontSize = 29)))
        profile.discardFailedWrite()
        assertEquals(22, profile.effective.epub.fontSize)
        assertFalse(profile.dirty)
        assertEquals("book", profile.scope)
    }

    @Test
    fun promoteKeepsTheVisibleLayoutOnIndependentScreens() {
        profile.independentGroup("text", true)
        profile.select("book")
        profile.edit(profile.effective.copy(epub = profile.effective.epub.copy(fontSize = 25)))
        profile.promote()
        assertEquals(25, profile.effective.epub.fontSize)
        assertEquals(25, profile.defaults.epub.fontSize)
        assertEquals(listOf("text"), profile.independent)
        assertFalse(profile.hasBook)
    }

    @Test
    fun syncExcludesHardwareAndKeepsNewerEdits() {
        profile.setSync(true, false)
        val initial = profile.effective
        profile.edit(initial.copy(
            epub = initial.epub.copy(fontSize = 23),
            interaction = initial.interaction.copy(volumeKeyPageTurn = true),
        ))
        val sent = profile.delta(remote)
        assertEquals(setOf("epub.fontSize"), sent.defaults?.keys)
        profile.edit(profile.effective.copy(epub = profile.effective.epub.copy(fontSize = 24)))
        profile.receive(remote, sent)
        assertEquals(JsonPrimitive(24), profile.delta(remote).defaults?.get("epub.fontSize"))
        assertTrue(profile.defaults.interaction.volumeKeyPageTurn)
        profile.promote()
        assertEquals(22, profile.defaults.epub.fontSize)
        assertFalse(profile.hasBook)
        profile.reset("global")
        assertEquals(18, profile.defaults.epub.fontSize)
    }
}
