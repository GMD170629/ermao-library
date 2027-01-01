package com.ermao.library.shared.modules.library

import com.ermao.library.shared.modules.auth.domain.PrivateDataNamespace
import com.ermao.library.shared.modules.library.domain.BookDetail
import com.ermao.library.shared.modules.library.domain.BookDetailSummary
import com.ermao.library.shared.modules.library.domain.BookSummary
import com.ermao.library.shared.modules.library.infrastructure.BookDetailPayloadWire
import com.ermao.library.shared.modules.library.infrastructure.BookPayloadWire
import com.ermao.library.shared.modules.library.infrastructure.BookSummaryWire
import com.ermao.library.shared.modules.library.infrastructure.toBookDetailSummary
import com.ermao.library.shared.modules.library.infrastructure.toDomain
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode

typealias TagInput = com.ermao.library.shared.modules.library.domain.TagInput

fun summarizeManagedBookDownloads(
    resources: List<com.ermao.library.shared.modules.downloads.DownloadManagementResource>,
): BookDetailDownloadSummary =
    com.ermao.library.shared.modules.library.domain.managedBookDownloadSummary(resources)

/** Stable capability boundary; platform code does not import library infrastructure mappers directly. */
object LibraryContract {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    fun resourcePayload(payload: kotlinx.serialization.json.JsonObject): com.ermao.library.shared.modules.library.domain.Resource {
        val resource = payload["resource"] ?: throw IllegalArgumentException("Resource payload is missing")
        return json.decodeFromJsonElement(
            com.ermao.library.shared.modules.library.infrastructure.ResourceWire.serializer(), resource,
        ).toDomain()
    }

    fun bookPayload(payload: kotlinx.serialization.json.JsonObject): BookDetailSummary =
        json.decodeFromJsonElement(
            BookPayloadWire.serializer(), payload,
        ).toDomain()

    fun bookSummary(wire: BookSummaryWire): BookSummary = wire.toDomain()

    fun bookDetailSummary(wire: BookPayloadWire): BookDetailSummary = wire.toDomain()

    fun bookDetail(wire: BookDetailPayloadWire): BookDetail = wire.toDomain()
}

/** Swift-friendly construction boundary; invalid or mismatched contexts are rejected. */
fun createContentRequestContext(
    profileId: String,
    displayName: String,
    baseUrl: String,
    serverIdentity: String,
    acceptsInsecureTls: Boolean,
    userId: String,
    authorizationVersion: Long,
): ContentRequestContext {
    val parsed = ServerBaseUrl.parse(baseUrl)
    require(parsed is ServerBaseUrlParseResult.Valid) { "Invalid server base URL" }
    return ContentRequestContext(
        profile = ServerProfile(
            id = profileId,
            displayName = displayName,
            baseUrl = parsed.baseUrl,
            serverIdentity = serverIdentity,
            isActive = true,
            tlsMode = if (acceptsInsecureTls) TlsMode.InsecureSkipAllValidation else TlsMode.SystemTrust,
        ),
        namespace = PrivateDataNamespace(serverIdentity, userId, authorizationVersion),
    )
}

fun createLibraryFilters(
    readingStatus: ReadingStatus?,
    downloadedOnly: Boolean = false,
): LibraryFilters = LibraryFilters(
    readingStatus = readingStatus,
    downloadedOnly = downloadedOnly,
)

/** Swift-friendly server-node navigation boundary. */
fun resolveBookContentTarget(node: BookContentEntry): BookContentTarget? = bookContentTarget(node)

typealias BookContentSnapshot = com.ermao.library.shared.modules.library.application.BookContentSnapshot

typealias BookDetailActionScope = com.ermao.library.shared.modules.library.domain.BookDetailActionScope
typealias BookDetailObjectKind = com.ermao.library.shared.modules.library.domain.BookDetailObjectKind
typealias BookDetailDownloadState = com.ermao.library.shared.modules.library.domain.BookDetailDownloadState
typealias BookDetailDownloadSummary = com.ermao.library.shared.modules.library.domain.BookDetailDownloadSummary

fun summarizeBookDetailDownloads(states: List<BookDetailDownloadState>): BookDetailDownloadSummary =
    com.ermao.library.shared.modules.library.domain.bookDetailDownloadSummary(states)

fun resolveBookDetailActionScope(
    isBookRoot: Boolean,
    bookId: String,
    selectedResourceId: String?,
    continueResourceId: String?,
): BookDetailActionScope? = com.ermao.library.shared.modules.library.domain.bookDetailActionScope(
    isBookRoot, bookId, selectedResourceId, continueResourceId,
)

suspend fun loadBookContentPage(
    repository: ContentRepository,
    context: ContentRequestContext,
    bookId: String,
    target: BookContentTarget,
    sort: BookContentSort,
    page: Int,
): ContentResult<BookContentSnapshot> = com.ermao.library.shared.modules.library.application.loadBookContent(
    repository, context, bookId, target, sort, page,
)

/** Canonical URL for displayed cover bytes and their cache identity. */
fun smallCoverRequestPath(apiPath: String): String =
    com.ermao.library.shared.modules.library.domain.smallCoverRequestPath(apiPath)

typealias BookDetailIdentitySource = com.ermao.library.shared.modules.library.domain.BookDetailIdentitySource

fun resolveBookDetailIdentitySource(isBookRoot: Boolean, hasSelectedResource: Boolean): BookDetailIdentitySource =
    com.ermao.library.shared.modules.library.domain.bookDetailIdentitySource(isBookRoot, hasSelectedResource)

fun hasVersionedCover(apiPath: String): Boolean =
    com.ermao.library.shared.modules.library.domain.hasVersionedCover(apiPath)

fun bookCoverRequestPath(bookId: String?): String? =
    com.ermao.library.shared.modules.library.infrastructure.bookCoverRequestPath(bookId)

/**
 * A possible paragraph boundary for a title and subtitle, in UTF-16 units.
 * Renderers decide whether both parts fit. Zero leaves the original wrapping intact.
 */
fun bookSubtitleBreakOffset(title: String): Int {
    if ('\n' in title || '\r' in title) return 0
    val colon = title.indexOfAny(charArrayOf('：', ':'))
    if (colon <= 0 || title.substring(0, colon).isBlank()) return 0
    var offset = colon + 1
    while (offset < title.length && title[offset].isWhitespace()) offset++
    if (offset == title.length || (title[colon] == ':' && offset == colon + 1)) return 0
    return offset
}

/** The featured book keeps its place in history, but needs only one slot in the Home preview. */
fun isAdditionalRecentBook(bookId: String, continueBookId: String?): Boolean = bookId != continueBookId

/** Only format a title that exactly repeats the work, optionally followed by its author. */
fun readingResourceTitle(resourceTitle: String, bookTitle: String, bookAuthor: String): String {
    val candidate = resourceTitle.trim()
    if (candidate.isBlank() || bookTitle.isBlank()) return resourceTitle
    val author = bookAuthor.trim()
    val suffix = " - $author"
    val title = bookTitle.normalizedTitle()
    if (candidate.normalizedTitle() == title) return bookTitle
    if (author.isNotEmpty() && candidate.endsWith(suffix, ignoreCase = true) &&
        candidate.dropLast(suffix.length).normalizedTitle() == title
    ) return bookTitle
    return resourceTitle
}

// A subtitle separator in the catalog may have become an underscore in the filename.
private fun String.normalizedTitle(): String =
    lowercase().filterNot(Char::isWhitespace).replace('：', ':').replace('_', ':')

/** Prefer a reading position over a volume label without repeating the displayed book name. */
fun selectContinuePositionLabel(
    bookTitle: String,
    positionLabel: String?,
    resourceTitle: String?,
    bookAuthor: String = "",
): String? {
    return sequenceOf(positionLabel, resourceTitle).firstNotNullOfOrNull { label ->
        label?.deduplicatedAgainst(bookTitle.trim(), bookAuthor)
    }
}

private fun String.deduplicatedAgainst(bookTitle: String, bookAuthor: String): String? {
    val candidate = trim().takeIf(String::isNotEmpty) ?: return null
    if (bookTitle.isEmpty()) return candidate
    if (readingResourceTitle(candidate, bookTitle, bookAuthor) == bookTitle) return null
    if (!candidate.startsWith(bookTitle, ignoreCase = true)) return candidate
    val suffix = candidate.drop(bookTitle.length)
    val label = suffix.trimStart { it.isWhitespace() || it in ContinueLabelSeparators }
    return if (label == suffix) candidate else label.takeIf(String::isNotEmpty)
}

private val ContinueLabelSeparators: Set<Char> = setOf('-', '–', '—', '·', ':', '：', '/', '|')
