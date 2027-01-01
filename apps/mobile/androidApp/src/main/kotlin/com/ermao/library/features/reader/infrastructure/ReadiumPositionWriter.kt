package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable
import com.ermao.library.features.reader.application.flattenTableOfContents
import com.ermao.library.shared.modules.reader.ReaderNavigationEntry
import com.ermao.library.shared.modules.reader.ReaderNavigationIndex
import com.ermao.library.shared.modules.reader.createReaderProgressPresentationUpdate
import com.ermao.library.shared.modules.reader.ReaderProgressPresentationUpdate
import com.ermao.library.shared.modules.reader.ReaderPositionReport
import com.ermao.library.shared.modules.reader.ReaderPositionPresentation
import com.ermao.library.shared.modules.reader.ReaderChapterPresentation
import com.ermao.library.shared.modules.reader.ReaderPositionLocalState
import com.ermao.library.shared.modules.reader.ReaderPositionSyncingStore
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readium.r2.shared.publication.Locator

/** One serialized v5 writer shared by the viewport and the background speech session. */
internal class ReadiumPositionWriter(
    private val source: LocalReaderSource,
    val progressStore: ReaderPositionSyncingStore,
    private val deviceIdentity: AndroidReaderDeviceIdentity,
    private val locatorMapper: ReadiumLocatorMapper,
    private val nowEpochMillis: () -> Long,
    private val presentationNamespaceKey: String?,
    private val publishProgressUpdate: (ReaderProgressPresentationUpdate) -> Unit,
) {
    private val saveMutex = Mutex()
    private var lastPersistedReport: ReaderPositionReport? = null
    private var pendingSave: ReaderPositionLocalState? = null
    var publicationPositionIndex = ReadiumPublicationPositionIndex.Empty
    var chapters: ReadiumChapterIndex? = null
    var speechLocator: Locator? = null
        private set

    fun returnToPage() {
        speechLocator = null
    }

    fun restored(report: ReaderPositionReport) {
        pendingSave = null
        lastPersistedReport = report
    }

    suspend fun spoken(locator: Locator) {
        speechLocator = locator
        persist(locator)
    }

    suspend fun persist(
        locator: Locator,
        report: ReaderPositionReport = positionReport(locator),
    ) {
        saveMutex.withLock {
            if (speechLocator != null && speechLocator != locator) return@withLock
            if (report == lastPersistedReport) {
                pendingSave = null
                return@withLock
            }
            pendingSave = ReaderPositionLocalState(
                resourceId = source.resourceId,
                clientId = deviceIdentity.stableDeviceId(),
                capturedAtEpochMillis = nowEpochMillis(),
                position = report,
            )
            savePending()
        }
    }

    // A lifecycle flush can wait for or retry a local save. Network retries
    // remain owned by the durable v5 store.
    suspend fun flush() = saveMutex.withLock { savePending() }

    private suspend fun savePending() {
        val state = pendingSave ?: return
        try {
            progressStore.save(state)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.getLogger("MobileReader").log(
                Level.WARNING,
                "reader_progress_save_failed platform=android format=epub stage=local_persist",
                error,
            )
            return
        }
        if (pendingSave !== state) return
        pendingSave = null
        lastPersistedReport = state.position
        val namespace = presentationNamespaceKey ?: return
        val bookId = source.bookId ?: return
        publishProgressUpdate(
            createReaderProgressPresentationUpdate(
                namespaceKey = namespace,
                bookId = bookId,
                resourceId = source.resourceId,
                position = state.position,
                capturedAtEpochMillis = state.capturedAtEpochMillis,
            ),
        )
    }

    fun positionReport(locator: Locator): ReaderPositionReport {
        val href = locator.href.toString()
        val resourceProgression = locator.locations.progression ?: 0.0
        // The SDK Locator remains opaque.  The display projection is derived
        // from the publication position/navigation index and never copies the
        // Locator's own totalProgression value.
        val totalProgression = (
            publicationPositionIndex.totalProgression(locator)
                ?: resourceProgression
            ).coerceIn(0.0, 1.0)
        val chapter = chapters?.current(locator)?.let { entry ->
            ReaderChapterPresentation(
                href = (entry.target as? ReaderNavigationTargetReflowable)?.href,
                title = entry.title,
                index = entry.index,
                navigationKey = entry.id,
            )
        }
        return ReaderPositionReport(
            locator = locatorMapper.opaqueLocator(locator),
            presentation = ReaderPositionPresentation(
                displayPercent = totalProgression * 100.0,
                totalProgression = totalProgression,
                currentHref = href,
                chapter = chapter,
                page = null,
                playback = null,
            ),
        )
    }

}

/** Keep the authored tree for display and use the shared selection rules on
 * just the current resource instead of rebuilding the tree on every scroll. */
internal class ReadiumChapterIndex(val entries: List<ReaderTocEntry>) {
    val byId: Map<String, ReaderTocEntry>
    var selectedAnchor: String? = null
    val navigation: ReaderNavigationIndex

    init {
        val nodes = flattenTableOfContents(entries)
        byId = nodes.associate { it.entry.id to it.entry }
        navigation = ReaderNavigationIndex(nodes.mapNotNull { node ->
            val target = node.entry.target as? ReaderNavigationTargetReflowable ?: return@mapNotNull null
            ReaderNavigationEntry(node.entry.id, target.href, node.depth)
        })
    }

    fun current(locator: Locator): ReaderTocEntry? {
        val href = locator.href.toString()
        val key = navigation.currentId(
            currentHref = href,
            fragments = locator.locations.fragments.toSet(),
            cssSelector = locator.locations["cssSelector"] as? String,
        ) ?: selectedAnchor?.takeIf { id ->
            (byId[id]?.target as? ReaderNavigationTargetReflowable)?.href?.substringBefore('#') == href.substringBefore('#')
        } ?: return null
        return byId[key]
    }
}
