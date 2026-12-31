package com.ermao.library.features.reader.application

import com.ermao.library.features.reader.infrastructure.PdfPageLayout
import com.ermao.library.features.reader.infrastructure.PdfSpeechRun
import com.ermao.library.shared.modules.reader.ReaderOpaqueLocator
import com.ermao.library.shared.modules.reader.ReaderSyncNamespace
import com.ermao.library.shared.modules.tts.TtsPlaybackState
import com.ermao.library.shared.modules.tts.TtsResume
import com.ermao.library.shared.modules.tts.TtsSession
import com.ermao.library.shared.modules.tts.TtsSessionController
import com.ermao.library.shared.modules.tts.TtsStart
import com.ermao.library.features.reader.infrastructure.pdfSpeechChunks
import com.ermao.library.features.reader.infrastructure.pdfTextEdition
import com.ermao.library.shared.modules.downloads.DownloadDescriptor
import com.ermao.library.shared.modules.downloads.DownloadIdentity
import com.ermao.library.shared.modules.downloads.DownloadNamespace
import com.ermao.library.shared.modules.downloads.DownloadReaderType
import com.ermao.library.shared.modules.downloads.DownloadSource
import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReaderFormat
import com.ermao.library.features.reader.infrastructure.localPdfVoice
import org.readium.navigator.media.tts.android.AndroidTtsEngine
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.util.Language
import com.ermao.library.shared.modules.reader.ReaderMarks
import com.ermao.library.shared.modules.reader.ReaderNavigationPolicy
import com.ermao.library.shared.modules.reader.ReaderNoteStorage
import com.ermao.library.shared.modules.reader.ReaderNotebook
import com.ermao.library.shared.modules.reader.ReaderPdfBox
import com.ermao.library.shared.modules.reader.ReaderPdfCropMargins
import com.ermao.library.shared.modules.reader.ReaderPdfGlyph
import com.ermao.library.shared.modules.reader.ReaderPdfPoint
import com.ermao.library.shared.modules.reader.ReaderPdfPreferences
import com.ermao.library.shared.modules.reader.ReaderPdfTextPage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.yield
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

class ReaderPdfTextToolsTest {
    private val edition = ReaderMarks.edition("pdf", 1200, 40)
    private val storage = object : ReaderNoteStorage {
        var raw: String? = null
        var appearance: String? = null
        override fun read(resourceId: String) = raw
        override fun readMarkStyle() = appearance
        override fun save(resourceId: String, payload: String, markStyle: String?): Boolean {
            raw = payload
            if (markStyle != null) appearance = markStyle
            return true
        }
        override fun all() = listOfNotNull(raw)
    }
    private val first = ReaderPdfBox(.30, .42, .45, .45)
    private val last = ReaderPdfBox(.35, .48, .48, .51)
    private val point = ReaderPdfPoint(.38, .43)
    private var jumped = -1
    private fun text(page: Int) = ReaderPdfTextPage(page, listOf(
        ReaderPdfGlyph("Café", first), ReaderPdfGlyph("\n", null), ReaderPdfGlyph("第二行", last),
    ))

    private fun CoroutineScope.tools(
        version: String = edition, read: suspend (Int) -> ReaderPdfTextPage = { text(it) },
    ) = ReaderPdfTextTools(
        ReaderNotebook(storage, null, "resource", "book", "Title"), false, version, null,
        3, { 1 }, { "Page ${it + 1}" }, read, { index, _ -> jumped = index; true }, {},
    ).also { it.bind(this) }

    @Test
    fun onlyAnExactDownloadedOriginalCanProjectPortableNotes() {
        val source = LocalReaderSource("resource", "Title", ReaderFormat.Pdf, "book", "pdf")
        val metadata = DownloadDescriptor(
            DownloadIdentity(DownloadNamespace("server", "account", 1), "book", "resource", "pdf"),
            "Book", null, null, "Document", "pdf", DownloadReaderType.Pdf,
            DownloadSource("/api/assets/pdf", "application/pdf", 1200, 40),
        )
        assertEquals(edition, source.pdfTextEdition(metadata, 1200))
        assertNull(source.pdfTextEdition(null, 1200))
        assertNull(source.pdfTextEdition(metadata, 1201))
        assertNull(source.copy(assetId = "new").pdfTextEdition(metadata, 1200))
        assertNull(source.copy(resourceId = "other").pdfTextEdition(metadata, 1200))
        assertNull(source.pdfTextEdition(metadata.copy(source = metadata.source.copy(sourceModifiedAtMillis = null)), 1200))
        val epoch = metadata.copy(source = metadata.source.copy(sourceModifiedAtMillis = 0))
        assertEquals(ReaderMarks.edition("pdf", 1200, 0), source.pdfTextEdition(epoch, 1200))
    }

    @Test
    fun quickChangesApplyToTheNextPdfNoteWithoutCreatingAnEmptyComment() = runBlocking {
        val reader = tools()
        try {
            reader.select(1, point, point)
            val selection = withTimeout(2_000) { reader.panel.first { it is PdfTextPanel.Selection } } as PdfTextPanel.Selection
            reader.dismiss()
            val mark = reader.startAnnotation(selection.value, writing = false)
            val id = requireNotNull(mark.id)
            assertEquals(ReaderExcerptAction.Mark, mark.action)
            reader.restyle(id, color = "blue")
            reader.restyle(id, style = "wavy")
            val draft = reader.startAnnotation(selection.value, writing = true)
            assertNull(draft.id)
            assertEquals(ReaderExcerptAction.Write, draft.action)
            assertEquals(selection.value.copy(color = "blue", style = "wavy"), draft.value)
            assertEquals(id, reader.notes.value.book.notes.single().id)
            assertEquals(selection.value.anchor, reader.lookup(id)?.anchor)
        } finally { reader.release() }
    }

    @Test
    fun rotatedCropSelectionStaysOnTheRightPageAndVersion() = runBlocking {
        val reader = tools()
        val id = ReaderMarks.newId()
        try {
            for (angle in listOf(0, 90, 180, 270)) {
                val page = PdfPageLayout(600.0, 800.0, 390, 844,
                    ReaderPdfPreferences(cropMargins = ReaderPdfCropMargins.Auto, rotation = angle, zoom = 1.8),
                    ReaderPdfBox(.12, .1, .93, .94), ReaderPdfPoint(.4, .45))
                fun pick(p: ReaderPdfPoint) = page.screenAt(p).let { page.sourceAt(it.x, it.y) }
                reader.select(1, pick(point), pick(ReaderPdfPoint(.4, .49)))
                val selection = withTimeout(2_000) { reader.panel.first { it is PdfTextPanel.Selection } } as PdfTextPanel.Selection
                assertEquals("Café\n第二行", selection.value.quote)
                assertEquals(listOf(first, last), reader.marks(1).first().boxes)
                assertTrue(reader.marks(0).isEmpty())
                reader.dismiss()
                if (angle == 270) assertTrue(reader.save(id, selection.value))
            }
            withTimeout(2_000) { while (reader.marks(1).isEmpty()) delay(1) }
            assertTrue(reader.editAt(1, point))
            assertEquals(id, reader.request.value?.id)
            assertTrue(reader.save(id, reader.lookup(id)!!.copy(body = "edited")))
        } finally { reader.release() }
        val reopened = tools()
        try {
            val saved = reopened.lookup(id)!!
            assertEquals("edited", saved.body)
            assertTrue(reopened.previewNote(saved))
            assertEquals(1, jumped)
            assertTrue(ReaderMarks.export(reopened.notes.value.book.notes, "Title", true).contains("edited"))
        } finally { reopened.release() }
        val replacement = tools(ReaderMarks.edition("pdf", 1200, 41))
        try {
            assertFalse(replacement.previewNote(replacement.lookup(id)!!))
            assertTrue(replacement.marks(1).isEmpty())
            assertTrue(replacement.remove(listOf(id)))
            assertNull(replacement.lookup(id))
        } finally { replacement.release() }
    }

    @Test
    fun changedQuoteWithOldLocatorCannotProjectJumpOrSpeak() = runBlocking {
        val reader = tools()
        val id = ReaderMarks.newId()
        try {
            reader.select(1, point, point)
            val original = withTimeout(2_000) { reader.panel.first { it is PdfTextPanel.Selection } } as PdfTextPanel.Selection
            reader.dismiss()
            assertTrue(reader.save(id, original.value))
            withTimeout(2_000) { while (reader.marks(1).isEmpty()) delay(1) }
            assertTrue(reader.previewNote(original.value))
            val edited = original.value.copy(quote = "Changed quote")
            assertTrue(reader.save(id, edited))
            assertFalse(reader.editAt(1, point))
            withTimeout(2_000) { while (reader.marks(1).isNotEmpty()) delay(1) }
            jumped = -1
            assertFalse(reader.previewNote(edited))
            assertFalse(reader.editAt(1, point))
            assertEquals(-1, jumped)
            assertEquals(edited, reader.lookup(id))
            val (_, run) = speech()
            assertFalse(run.read(reader, 1, 3, edited, { _, _, _ -> error("Stale quote") }, { error("Unexpected OCR") }))
            reader.search(ReaderSearchQuery("Café", chapterOnly = true), true)
            val page = withTimeout(2_000) { reader.search.first { it.phase == ReaderSearchPhase.Complete } }
            reader.search.value = page.copy(hits = listOf(page.hits.single().copy(quote = edited.quote)))
            assertFalse(reader.previewResult(0))
            assertEquals(-1, jumped)
        } finally { reader.release() }
    }

    @Test
    fun searchReadsOnlyTheRequestedPagesAndHonorsCancellation() = runBlocking {
        val calls = mutableListOf<Int>()
        val suspended = CompletableDeferred<Unit>()
        val reader = tools { page ->
            calls += page
            if (page == 2) {
                suspended.complete(Unit)
                awaitCancellation()
            }
            text(page)
        }
        try {
            assertTrue(calls.isEmpty())
            val query = ReaderSearchQuery("cafe", chapterOnly = true)
            reader.search(query, true)
            val page = withTimeout(2_000) { reader.search.first { it.phase != ReaderSearchPhase.Searching } }
            assertEquals("Café", page.hits.single().quote)
            assertEquals(listOf(1), calls)
            assertTrue(reader.previewResult(0))
            assertEquals(1, jumped)
            reader.search(query.copy(chapterOnly = false), true)
            withTimeout(2_000) { suspended.await() }
            reader.cancelSearch()
            assertEquals(ReaderSearchPhase.Cancelled, reader.search.value.phase)
            assertEquals(listOf(1, 0, 1, 2), calls)
            assertEquals(2, reader.search.value.hits.size)
            reader.search(query.copy(exact = true), true)
            assertTrue(withTimeout(2_000) { reader.search.first { it.phase == ReaderSearchPhase.Complete } }.hits.isEmpty())
        } finally { reader.release() }
    }

    @Test
    fun emptyAndFailedTextLayersNeverTriggerAutomaticRecognition() = runBlocking {
        val expected = listOf(PdfTextProblem.Blank, PdfTextProblem.Unavailable, PdfTextProblem.Changed, PdfTextProblem.TooLong)
        val failures = listOf("", "NETWORK_UNAVAILABLE", "ASSET_VERSION_CHANGED", "PDF_TEXT_PAGE_TOO_LONG")
        expected.forEachIndexed { index, reason ->
            val reader = tools { page ->
                if (index > 0) error(failures[index])
                ReaderPdfTextPage(page, listOf(ReaderPdfGlyph("  ", null)))
            }
            try {
                reader.select(1, point, point)
                val state = withTimeout(2_000) { reader.panel.first { it is PdfTextPanel.Missing } }
                assertEquals(PdfTextPanel.Missing(1, reason), state)
                reader.search(ReaderSearchQuery("book", chapterOnly = true), true)
                val result = withTimeout(2_000) { reader.search.first { it.phase != ReaderSearchPhase.Searching } }
                assertEquals(if (index == 0) ReaderSearchPhase.NoText else ReaderSearchPhase.Failed, result.phase)
                assertEquals(state, reader.panel.value)
                reader.recognize(1)
                assertEquals(PdfTextPanel.Scan(1), reader.panel.value)
            } finally { reader.release() }
        }
    }

    @Test
    fun searchStopsPagingAtTheSharedHitLimit() = runBlocking {
        var pages = 0
        val limit = ReaderNavigationPolicy.PDF_TEXT_MAX_HITS
        val reader = tools { page ->
            pages++
            ReaderPdfTextPage(page, List(limit) { ReaderPdfGlyph("X", first) })
        }
        try {
            reader.search(ReaderSearchQuery("X"), true)
            val page = withTimeout(2_000) { reader.search.first { it.phase != ReaderSearchPhase.Searching } }
            assertEquals(ReaderSearchPhase.Limit, page.phase)
            assertEquals(limit, page.hits.size)
            assertEquals(1, pages)
        } finally { reader.release() }
    }

    @OptIn(ExperimentalReadiumApi::class)
    @Test
    fun pdfSpeechNeverChoosesANetworkVoiceEvenWhenThePreferredLanguageIsMissing() {
        fun voice(id: String, language: String, network: Boolean) =
            AndroidTtsEngine.Voice(AndroidTtsEngine.Voice.Id(id), Language(language), AndroidTtsEngine.Voice.Quality.Normal, network)
        val remote = voice("cloud", "zh-CN", true)
        val english = voice("local", "en-US", false)
        val chinese = voice("local-zh", "zh-Hans-CN", false)
        assertNull(listOf(remote).localPdfVoice("zh"))
        assertEquals(english, listOf(remote, english).localPdfVoice("zh"))
        assertEquals(chinese, listOf(remote, english, chinese).localPdfVoice("zh"))
    }

    private fun speech(): Pair<TtsSessionController, PdfSpeechRun> {
        val core = TtsSessionController()
        core.open(TtsSession("session", ReaderSyncNamespace("host", "reader", 1), "book", "pdf"),
            ReaderOpaqueLocator.parse("""{"href":"publication.pdf","type":"application/pdf","locations":{"position":2}}"""))
        val token = (core.play().effects.single() as TtsStart).token
        core.engineStarted(token)
        return core to PdfSpeechRun(token)
    }

    @Test
    fun pausedSelectionRestartsOnlyTheInterruptedSentenceAndNeverReadsTheNextPage() = runBlocking {
        val calls = mutableListOf<Int>()
        val tools = tools { page ->
            calls += page
            ReaderPdfTextPage(page, listOf(ReaderPdfGlyph("甲。乙。丙。", first)))
        }
        try {
            withTimeout(2_000) {
                tools.select(1, point, point)
                val selected = (tools.panel.first { it is PdfTextPanel.Selection } as PdfTextPanel.Selection).value
                tools.dismiss()
                val (core, run) = speech()
                val outputs = Channel<Pair<String, CompletableDeferred<String?>>>(Channel.UNLIMITED)
                val reading = async {
                    run.read(tools, 1, 3, selected, { page, quote, boxes ->
                        assertEquals(1, page)
                        assertEquals(listOf(first), boxes)
                        assertNull(run.sentence(quote, 100) { chunk, done -> outputs.trySend(chunk to done) })
                    }, { error("Unexpected scan") })
                }
                val initial = outputs.receive()
                assertEquals("甲。", initial.first)
                initial.second.complete(null)
                val interrupted = outputs.receive()
                assertEquals("乙。", interrupted.first)
                val old = core.pause().effects.single().token
                run.pause()
                yield()
                assertTrue(outputs.tryReceive().isFailure)
                assertEquals(TtsPlaybackState.Paused, core.snapshot().playbackState)
                val next = core.play().effects.single() as TtsResume
                assertTrue(next.pausedToken === old)
                core.engineStarted(next.token)
                run.resume(next.token)
                assertFalse(interrupted.second.complete("TTS_ENGINE"))
                assertEquals(TtsPlaybackState.Playing, core.engineCompleted(old).state.playbackState)
                val replay = outputs.receive()
                assertEquals("乙。", replay.first)
                replay.second.complete(null)
                val last = outputs.receive()
                assertEquals("丙。", last.first)
                last.second.complete(null)
                assertTrue(reading.await())
                assertEquals(TtsPlaybackState.Completed, core.engineCompleted(next.token).state.playbackState)
                assertEquals(listOf(1), calls)
            }
        } finally { tools.release() }
    }

    @Test
    fun pauseDuringPageLoadingDelaysEmptyPagePromptUntilResumeAndNeverScansAutomatically() = runBlocking {
        val requested = CompletableDeferred<Unit>()
        val loaded = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        val tools = tools { page ->
            calls += page
            if (page == 0) text(page) else {
                requested.complete(Unit)
                loaded.await()
                ReaderPdfTextPage(page, emptyList())
            }
        }
        try {
            withTimeout(2_000) {
                val (core, run) = speech()
                val spoken = mutableListOf<String>()
                val reading = async {
                    run.read(tools, 0, 3, null, { _, quote, _ -> spoken += quote }, { assertEquals(1, it) })
                }
                requested.await()
                core.pause()
                run.pause()
                loaded.complete(Unit)
                yield()
                assertNull(tools.panel.value)
                val next = core.play().effects.single() as TtsResume
                core.engineStarted(next.token)
                run.resume(next.token)
                assertFalse(reading.await())
                assertEquals(PdfTextPanel.Missing(1, PdfTextProblem.Blank), tools.panel.value)
                assertEquals(listOf(0, 1), calls)
                assertEquals(listOf("Café", "第二行"), spoken)
            }
        } finally { tools.release() }
    }

    @Test
    fun leavingDuringPauseDropsTheCurrentUtteranceAndRejectsLateCompletion() = runBlocking {
        val (core, run) = speech()
        val done = CompletableDeferred<CompletableDeferred<String?>>()
        val reading = async { run.sentence("停在此句。", 10) { _, result -> done.complete(result) } }
        val old = withTimeout(2_000) { done.await() }
        core.pause()
        run.pause()
        core.stop()
        reading.cancelAndJoin()
        assertFalse(old.complete(null))
        assertTrue(reading.isCancelled)
        assertEquals(TtsPlaybackState.Stopped, core.snapshot().playbackState)
    }

    @Test
    fun systemSpeechLengthLimitPreservesSupplementaryCharacters() {
        assertEquals(listOf("ab", "🚉c", "d"), pdfSpeechChunks("ab🚉cd", 3).toList())
    }
}
