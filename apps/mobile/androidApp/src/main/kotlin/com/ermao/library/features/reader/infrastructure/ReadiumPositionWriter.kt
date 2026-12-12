package com.ermao.library.features.reader.infrastructure

import com.ermao.library.shared.modules.reader.LocalReaderSource
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable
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
    var lastPersistedReport: ReaderPositionReport? = null
    var publicationPositionIndex = ReadiumPublicationPositionIndex.Empty
    var tableOfContents: List<ReaderTocEntry> = emptyList()
    var speechLocator: Locator? = null
        private set

    fun returnToPage() {
        speechLocator = null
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
            if (report == lastPersistedReport) return@withLock
            val capturedAt = nowEpochMillis()
            val state = ReaderPositionLocalState(
                resourceId = source.resourceId,
                clientId = deviceIdentity.stableDeviceId(),
                capturedAtEpochMillis = capturedAt,
                position = report,
            )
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
                return@withLock
            }
            lastPersistedReport = report
            val namespace = presentationNamespaceKey ?: return@withLock
            val bookId = source.bookId ?: return@withLock
            publishProgressUpdate(
                createReaderProgressPresentationUpdate(
                    namespaceKey = namespace,
                    bookId = bookId,
                    resourceId = source.resourceId,
                    position = report,
                    capturedAtEpochMillis = capturedAt,
                ),
            )
        }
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
        val chapter = currentReadiumChapter(tableOfContents, locator)?.let { entry ->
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
