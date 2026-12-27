@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.ermao.library.features.reader.infrastructure

import com.ermao.library.features.reader.application.ReaderSearchHit
import com.ermao.library.features.reader.application.ReaderSearchQuery
import com.ermao.library.shared.modules.reader.ReaderNavigationTargetReflowable
import com.ermao.library.shared.modules.reader.ReaderTocEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.SearchService
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.use

internal fun Publication.findText(
    query: ReaderSearchQuery,
    currentSpine: Int,
    currentChapter: ReaderTocEntry?,
    chapters: Collection<ReaderTocEntry>,
    indexOfHref: (String) -> Int?,
    sectionTitle: (Int) -> String,
): Flow<List<ReaderSearchHit>> = flow {
    val options = SearchService.Options(
        caseSensitive = query.caseSensitive, diacriticSensitive = query.exact, exact = query.exact,
        otherOptions = if (query.chapterOnly) mapOf("spine" to currentSpine.toString()) else emptyMap(),
    )
    val bySpine = chapters.groupBy { (it.target as? ReaderNavigationTargetReflowable)?.href?.let(indexOfHref) }
    checkNotNull(search(query.keyword.trim(), options)).use { iterator ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch = iterator.next().getOrElse { error(it.toString()) } ?: break
            val hits = mutableListOf<ReaderSearchHit>()
            for ((href, locators) in batch.locators.groupBy { it.href.toString() }) {
                val spine = indexOfHref(href) ?: continue
                val entries = bySpine[spine].orEmpty()
                val text = (iterator as? ReadiumSpineIterator)?.text
                val sections = entries.mapNotNull { entry ->
                    val target = entry.target as? ReaderNavigationTargetReflowable ?: return@mapNotNull null
                    text?.start(target.href.substringAfter('#', ""))?.let { it to entry }
                }.sortedBy { it.first }
                for (match in locators) {
                    val locator = text?.paragraph(match) ?: match
                    currentCoroutineContext().ensureActive()
                    val progress = locator.locations.progression ?: 0.0
                    val chapter = sections.lastOrNull { it.first <= progress }?.second ?: entries.firstOrNull()
                    if (query.chapterOnly && currentChapter != null && sections.isNotEmpty() && chapter != currentChapter) continue
                    val quote = locator.text.highlight ?: continue
                    val excerpt = locator.text
                    val location = if (query.chapterOnly) locator.locations.copy(totalProgression = null) else locator.locations
                    hits += ReaderSearchHit(
                        locator.copy(locations = location).toJSON().toString(),
                        chapter?.title ?: locator.title?.takeIf(String::isNotBlank) ?: sectionTitle(spine + 1),
                        chapter?.id ?: href, excerpt.before.orEmpty().takeLast(48), quote, excerpt.after.orEmpty().take(48),
                    )
                }
            }
            if (hits.isNotEmpty()) emit(hits)
        }
    }
}.flowOn(Dispatchers.Default)
