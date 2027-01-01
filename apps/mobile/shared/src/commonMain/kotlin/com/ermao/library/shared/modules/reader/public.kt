package com.ermao.library.shared.modules.reader

import com.ermao.library.shared.modules.servers.domain.ServerBaseUrl
import com.ermao.library.shared.modules.servers.domain.ServerBaseUrlParseResult
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.shared.modules.servers.domain.TlsMode

typealias ReaderAdmission = com.ermao.library.shared.modules.reader.application.ReaderAdmission
typealias ReaderLaunchCoordinator = com.ermao.library.shared.modules.reader.application.ReaderLaunchCoordinator
typealias ReaderLaunch = com.ermao.library.shared.modules.reader.application.ReaderLaunch
typealias ReaderLaunchStream = com.ermao.library.shared.modules.reader.application.ReaderLaunch.Stream
typealias ReaderLaunchLocal = com.ermao.library.shared.modules.reader.application.ReaderLaunch.Local
typealias ReaderLaunchDownload = com.ermao.library.shared.modules.reader.application.ReaderLaunch.Download
typealias ReaderLaunchUnavailable = com.ermao.library.shared.modules.reader.application.ReaderLaunch.Unavailable
typealias ReaderDeliveryMode = com.ermao.library.shared.modules.reader.domain.ReaderDeliveryMode

typealias Fb2PublicationDecoder = com.ermao.library.shared.modules.reader.infrastructure.Fb2PublicationDecoder
typealias MobiMarkupEnvelope = com.ermao.library.shared.modules.reader.infrastructure.MobiMarkupEnvelope
typealias Fb2XmlPolicy = com.ermao.library.shared.modules.reader.infrastructure.Fb2XmlPolicy
typealias Fb2ImageLink = com.ermao.library.shared.modules.reader.infrastructure.Fb2ImageLink
typealias Fb2PublicationDocument = com.ermao.library.shared.modules.reader.infrastructure.Fb2PublicationDocument
typealias Fb2NavigationEntry = com.ermao.library.shared.modules.reader.infrastructure.Fb2NavigationEntry

typealias ComicReaderLocation = com.ermao.library.shared.modules.reader.domain.ComicReaderLocation
typealias AudioReaderLocation = com.ermao.library.shared.modules.reader.domain.AudioReaderLocation
typealias LocalReaderSource = com.ermao.library.shared.modules.reader.domain.LocalReaderSource
typealias PdfReaderLocation = com.ermao.library.shared.modules.reader.domain.PdfReaderLocation
typealias ReaderCapabilities = com.ermao.library.shared.modules.reader.domain.ReaderCapabilities
typealias ReaderPanel = com.ermao.library.shared.modules.reader.domain.ReaderPanel
typealias ReaderControl = com.ermao.library.shared.modules.reader.domain.ReaderControl
typealias ReaderControlAvailability = com.ermao.library.shared.modules.reader.domain.ReaderControlAvailability
typealias ReaderSettingState = com.ermao.library.shared.modules.reader.domain.ReaderSettingState

fun resetReaderPreferences(): ReaderPreferences =
    com.ermao.library.shared.modules.reader.domain.resetReaderPreferences()

fun comicOrderedPages(pageCount: Int): List<Int> =
    com.ermao.library.shared.modules.reader.domain.comicOrderedPages(pageCount)

fun comicSpreadStarts(
    orderedPages: List<Int>,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): List<Int> = com.ermao.library.shared.modules.reader.domain.comicSpreadStarts(orderedPages, mode, pairing)

fun comicNormalizePage(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): Int = com.ermao.library.shared.modules.reader.domain.comicNormalizePage(orderedPages, page, mode, pairing)

fun comicSpreadPages(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): List<Int> = com.ermao.library.shared.modules.reader.domain.comicSpreadPages(orderedPages, page, mode, pairing)

fun comicVisualPages(
    orderedPages: List<Int>,
    page: Int,
    mode: ReaderComicSpreadMode,
    direction: ReaderComicDirection,
    pairing: ComicPairingPolicy = ComicPairingPolicy.PairedFromFirst,
): List<Int> = com.ermao.library.shared.modules.reader.domain.comicVisualPages(
    orderedPages,
    page,
    mode,
    direction,
    pairing,
)

fun comicNavigationPrevious(): ComicNavigationCommand =
    com.ermao.library.shared.modules.reader.domain.ComicNavigationCommand.Previous

fun comicNavigationNext(): ComicNavigationCommand =
    com.ermao.library.shared.modules.reader.domain.ComicNavigationCommand.Next

fun comicNavigationGoToIndex(pageIndex: Int): ComicNavigationCommand =
    com.ermao.library.shared.modules.reader.domain.ComicNavigationCommand.GoToIndex(pageIndex)

fun comicNavigationGoToProgress(progression: Double): ComicNavigationCommand =
    com.ermao.library.shared.modules.reader.domain.ComicNavigationCommand.GoToProgress(progression)

fun readerPlatformCapabilities(
    morphology: ReaderMorphology,
    volumeKeys: Boolean,
    pdfZoom: Boolean,
    pdfFit: Boolean,
    comic: ReaderComicCapabilities = ReaderComicCapabilities(),
    swipeToggle: Boolean = false,
): ReaderCapabilities {
    val reflowable = ReaderCapabilities.epub(supportsVolumeKeys = volumeKeys).copy(supportsSwipeToggle = swipeToggle)
    if (morphology == ReaderMorphology.Reflowable) return reflowable.copy(
        supportsNegativeLetterSpacing = true, supportsSmartOptimization = true,
    )
    val comicSurface = morphology == ReaderMorphology.Comic
    return reflowable.copy(
        supportsBookmarks = comicSurface || morphology == ReaderMorphology.Pdf,
        supportsFontSize = false, supportsFontFamily = false,
        supportsFontWeight = false, supportsLineHeight = false, supportsPositiveLetterSpacing = false,
        supportsPageMargins = false,
        supportsPageWidth = !comicSurface || comic.supportsPageWidth,
        supportsReadingMode = comicSurface && comic.supportsFlow,
        supportsSpreadMode = comicSurface && comic.supportsSpread,
        supportsParagraphLayout = false, supportsPublisherStyles = false,
        supportsPageTurnAnimation = comicSurface && comic.supportsAnimation,
        supportsReadingProgression = false, supportsWritingMode = false,
        supportsComicDirection = comicSurface && comic.supportsDirection,
        supportsComicCoverSingle = comicSurface && comic.supportsCoverSingle,
        supportsComicPageGap = comicSurface && comic.supportsPageGap,
        comic = if (comicSurface) comic else ReaderComicCapabilities(),
        supportsPdfFit = morphology == ReaderMorphology.Pdf && pdfFit,
        supportsPdfRotation = morphology == ReaderMorphology.Pdf,
        supportsPdfCropMargins = morphology == ReaderMorphology.Pdf,
        supportsPdfZoomPreference = morphology == ReaderMorphology.Pdf && pdfZoom,
    )
}
typealias ReaderError = com.ermao.library.shared.modules.reader.domain.ReaderError
typealias ComicArchivePassword = com.ermao.library.shared.modules.reader.domain.ComicArchivePassword
typealias ReaderErrorCode = com.ermao.library.shared.modules.reader.domain.ReaderErrorCode
typealias ReaderLocationRestoreException =
    com.ermao.library.shared.modules.reader.domain.ReaderLocationRestoreException
typealias ReaderSafetyFacade = com.ermao.library.shared.modules.reader.domain.ReaderSafetyFacade
typealias ReaderSafetyErrorCode = com.ermao.library.shared.modules.reader.domain.ReaderSafetyErrorCode
typealias ReaderSafetyPolicy = com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy
typealias ReaderSafetyAction = com.ermao.library.shared.modules.reader.domain.ReaderSafetyAction
typealias ReaderSafetyRuleId = com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId
typealias ReaderSafetyBudgetName = com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName
typealias ReaderSafetyFailure = com.ermao.library.shared.modules.reader.domain.ReaderSafetyFailure
typealias ReaderSafetyException = com.ermao.library.shared.modules.reader.domain.ReaderSafetyException
typealias ReaderSafetyImplementationFailure =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyImplementationFailure
typealias ReaderSafetyImplementationException =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyImplementationException
typealias ReaderSanitizedMarkup = com.ermao.library.shared.modules.reader.domain.ReaderSanitizedMarkup
typealias ReaderSafetyMarkupResult = com.ermao.library.shared.modules.reader.domain.ReaderSafetyMarkupResult
typealias ReaderSafetyMarkupAccepted =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyMarkupResult.Accepted
typealias ReaderSafetyMarkupRejected =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyMarkupResult.Rejected

/** Applies the generated XML preparation contract to a reading-order resource in memory. */
fun readerSafetyPrepareXmlMarkup(
    markup: String,
    sourceByteCount: Long = -1L,
): ReaderSafetyMarkupResult = ReaderSafetyFacade().prepareXmlMarkup(markup, sourceByteCount)

/** Applies the generated XML preparation contract to an EPUB/FB2 control document in memory. */
fun readerSafetyPrepareXmlControlDocument(
    markup: String,
    sourceByteCount: Long = -1L,
): ReaderSafetyMarkupResult = ReaderSafetyFacade().prepareXmlControlDocument(markup, sourceByteCount)

/** Returns package document references extracted from a safely prepared EPUB container.xml. */
fun readerSafetyContainerRootFilePaths(
    markup: String,
    sourceByteCount: Long = -1L,
): List<String> = ReaderSafetyFacade().requireContainerRootFilePaths(markup, sourceByteCount)

data class ReaderSafetyDecisionProjection(
    val ruleId: String?,
    val action: String,
    val scope: String,
    val classification: String?,
    val errorCode: String?,
)

fun readerSafetyPolicyVersion(): Int =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.policyVersion

fun readerSafetyPolicyDigest(): String =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.policyDigest

fun readerSafetyRuleAction(ruleId: String): String =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.rule(
        requireNotNull(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.entries
            .firstOrNull { it.wireValue == ruleId }) { "Unknown Reader safety rule: $ruleId" },
    ).action.name

fun readerSafetyRuleActionOrNull(ruleId: String): String? =
    runCatching { readerSafetyRuleAction(ruleId) }.getOrNull()

fun readerSafetyRuleErrorCode(ruleId: String): String? =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.rule(
        requireNotNull(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.entries
            .firstOrNull { it.wireValue == ruleId }) { "Unknown Reader safety rule: $ruleId" },
    ).errorCode?.name

fun readerSafetyEvaluateDecision(
    format: String,
    resourceRole: String,
    facts: List<String>,
    enforcementAvailable: Boolean,
    canIsolate: Boolean,
): ReaderSafetyDecisionProjection {
    val decision = com.ermao.library.shared.modules.reader.domain.evaluateReaderSafety(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyDecisionContext(
            format = com.ermao.library.shared.modules.reader.domain.ReaderSafetyFormat.valueOf(format),
            resourceRole = com.ermao.library.shared.modules.reader.domain.ReaderSafetyResourceRole.valueOf(resourceRole),
            facts = facts,
            enforcementAvailable = enforcementAvailable,
            canIsolate = canIsolate,
        ),
    ).first()
    return ReaderSafetyDecisionProjection(
        ruleId = decision.ruleId?.wireValue,
        action = decision.action.name,
        scope = decision.scope,
        classification = decision.classification,
        errorCode = decision.errorCode?.name,
    )
}

/**
 * Evaluates one generated rule using its contract-owned trigger. Platform adapters use this
 * when they have detected a concrete fact but must not duplicate the generated trigger string.
 */
fun readerSafetyEvaluateRuleDecision(
    format: String,
    resourceRole: String,
    ruleId: String,
    enforcementAvailable: Boolean,
    canIsolate: Boolean,
): ReaderSafetyDecisionProjection {
    val generatedRule = com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.rule(
        requireNotNull(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.entries
            .firstOrNull { it.wireValue == ruleId }) { "Unknown Reader safety rule: $ruleId" },
    )
    val decision = com.ermao.library.shared.modules.reader.domain.evaluateReaderSafety(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyDecisionContext(
            format = com.ermao.library.shared.modules.reader.domain.ReaderSafetyFormat.valueOf(format),
            resourceRole = com.ermao.library.shared.modules.reader.domain.ReaderSafetyResourceRole.valueOf(resourceRole),
            facts = listOf(generatedRule.trigger),
            enforcementAvailable = enforcementAvailable,
            canIsolate = canIsolate,
        ),
    ).first { it.ruleId == generatedRule.id }
    return ReaderSafetyDecisionProjection(
        ruleId = decision.ruleId?.wireValue,
        action = decision.action.name,
        scope = decision.scope,
        classification = decision.classification,
        errorCode = decision.errorCode?.name,
    )
}

/** Returns whether an authored user-navigation URL may be handed to the host browser. */
fun readerAllowsAuthoredUserNavigation(value: String): Boolean =
    ReaderSafetyFacade().allowsAuthoredUserNavigation(value)

/** Stable generated rule target for platform XML preparation capability failures. */
fun readerSafetyPrepareXmlRuleId(): String =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.REFLOWABLE_PREPARE_XML.wireValue

fun readerSafetyOriginalMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.ORIGINAL_MAX_BYTES,
    )

fun readerSafetyOriginalMaxBytesFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMMON_ORIGINAL_MAX_BYTES)

fun readerSafetyBinaryResourceMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.BINARY_RESOURCE_MAX_BYTES,
    )

fun readerSafetyBinaryResourceFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMMON_BINARY_RESOURCE_MAX_BYTES,
    )

fun readerSafetyReflowableMarkupMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.REFLOWABLE_MARKUP_MAX_BYTES,
    )

fun readerSafetyXmlControlDocumentMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.XML_CONTROL_DOCUMENT_MAX_BYTES,
    )

fun readerSafetyReflowableMarkupMaxBytesFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.REFLOWABLE_MARKUP_MAX_BYTES,
    )

fun readerSafetyDrmFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMMON_DRM_REJECTED)

fun readerSafetyEpubArchiveEntryMaxCount(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.ARCHIVE_ENTRY_MAX_COUNT,
    )

fun readerSafetyEpubArchiveExpandedMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.ARCHIVE_EXPANDED_MAX_BYTES,
    )

fun readerSafetyEpubArchiveEntryMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.ARCHIVE_ENTRY_MAX_BYTES,
    )

fun readerSafetyEpubArchiveCompressionRatioMax(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.ARCHIVE_COMPRESSION_RATIO_MAX,
    )

fun readerSafetyEpubArchiveFatalFindings(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.reflowableProfile.archiveFatalFindings

fun readerSafetyEpubArchiveIntegrityFindings(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.reflowableProfile.archiveIntegrityFindings

fun readerSafetyEpubArchiveStructureFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.EPUB_ARCHIVE_STRUCTURE)

fun readerSafetyEpubArchiveIntegrityFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.EPUB_RESOURCE_INTEGRITY)

fun readerSafetyOptionalResourceFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.REFLOWABLE_OPTIONAL_RESOURCE_FAILURE,
    )

fun readerSafetyEpubArchiveEntryCountFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.EPUB_ARCHIVE_ENTRY_MAX_COUNT)

fun readerSafetyEpubArchiveExpandedBytesFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.EPUB_ARCHIVE_EXPANDED_MAX_BYTES)

fun readerSafetyEpubArchiveEntryBytesFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.EPUB_ARCHIVE_ENTRY_MAX_BYTES)

fun readerSafetyEpubArchiveCompressionRatioFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.EPUB_ARCHIVE_COMPRESSION_RATIO)

fun readerSafetyFb2TextMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.FB2_TEXT_MAX_BYTES,
    )

fun readerSafetyFb2MaxDepth(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.FB2_MAX_DEPTH,
    )

fun readerSafetyFb2MaxNodes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.FB2_MAX_NODES,
    )

fun readerSafetyFb2TextMaxCharacters(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.FB2_TEXT_MAX_CHARACTERS,
    )

/**
 * Bounds the source buffer used by platform FB2 adapters before they materialize the XML text.
 * The budget and rejection outcome remain owned by the generated FB2 structure rule.
 */
fun readerSafetyFb2TextBudgetFailure(sourceByteCount: Long): ReaderSafetyFailure? {
    require(sourceByteCount >= 0L) { "FB2 source byte count must be non-negative" }
    return if (sourceByteCount > readerSafetyFb2TextMaxBytes()) {
        readerSafetyFb2StructureFailure()
    } else {
        null
    }
}

fun readerSafetyFb2DecodedImageMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.FB2_DECODED_IMAGE_MAX_BYTES,
    )

fun readerSafetyFb2EncodedImageMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.FB2_ENCODED_IMAGE_MAX_BYTES,
    )

fun readerSafetyFb2DecodedImagesTotalMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.FB2_DECODED_IMAGES_TOTAL_MAX_BYTES,
    )

fun readerSafetyComicPageMaxCount(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.COMIC_PAGE_MAX_COUNT,
    )

fun readerSafetyComicPageMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.COMIC_PAGE_MAX_BYTES,
    )

fun readerSafetyComicManifestMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.COMIC_MANIFEST_MAX_BYTES,
    )

fun readerSafetyComicExpandedMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.COMIC_EXPANDED_MAX_BYTES,
    )

fun readerSafetyComicCompressionRatioMax(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.COMIC_COMPRESSION_RATIO_MAX,
    )

fun readerSafetyComicArchiveStructureFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE,
    )

fun readerSafetyComicArchiveFatalFindings(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.comicProfile.archiveFatalFindings

fun readerSafetyComicArchiveIntegrityFindings(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.comicProfile.archiveIntegrityFindings

fun readerSafetyComicPageCountFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMIC_PAGE_MAX_COUNT,
    )

fun readerSafetyComicArchiveBudgetFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMIC_ARCHIVE_BUDGET,
    )

fun readerSafetyComicPageBytesFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMIC_PAGE_MAX_BYTES,
    )

fun readerSafetyComicPageDecodeFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMIC_PAGE_DECODE_FAILURE,
    )

/** Maps archive-core detector outcomes to the generated policy owner. */
fun readerSafetyComicArchiveDetectorFailure(stableCode: String): ReaderSafetyFailure? =
    when (stableCode.trim().uppercase()) {
        "ARCHIVE_PATH_INVALID",
        "ARCHIVE_ENTRY_TYPE_INVALID",
        -> readerSafetyComicArchiveStructureFailure()
        "ARCHIVE_PATH_DUPLICATE",
        "ARCHIVE_HEADER_INVALID",
        "ARCHIVE_DATA_INVALID",
        "ARCHIVE_DATA_TRUNCATED",
        -> readerSafetyFailure(
            com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMIC_RESOURCE_INTEGRITY,
        )
        // Unsupported decryption is a capability result, not a root escape.
        "ARCHIVE_ENCRYPTED" -> readerSafetyFailure(
            com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.COMIC_PAGE_MIME,
        )
        "ARCHIVE_PAGE_COUNT_EXCEEDED",
        "ARCHIVE_ENTRY_LIMIT_EXCEEDED",
        -> readerSafetyComicPageCountFailure()
        "ARCHIVE_PAGE_LIMIT_EXCEEDED" -> readerSafetyComicPageBytesFailure()
        "ARCHIVE_EXPANDED_LIMIT_EXCEEDED",
        "ARCHIVE_COMPRESSION_RATIO_EXCEEDED",
        -> readerSafetyComicArchiveBudgetFailure()
        else -> null
    }

fun readerSafetyPdfPageMaxCount(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.PDF_PAGE_MAX_COUNT,
    )

fun readerSafetyPdfRenderMaxPixels(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.PDF_RENDER_MAX_PIXELS,
    )

fun readerSafetyPdfCanvasMaxDimension(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.PDF_CANVAS_MAX_DIMENSION,
    )

fun readerSafetyTxtMemoryMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.TXT_MEMORY_MAX_BYTES,
    )

fun readerSafetyTxtChunkMaxCharacters(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.TXT_CHUNK_MAX_CHARACTERS,
    )

fun readerSafetyAudioMetadataMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.AUDIO_METADATA_MAX_BYTES,
    )

fun readerSafetyAudioArtworkMaxBytes(): Long =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.budget(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyBudgetName.AUDIO_ARTWORK_MAX_BYTES,
    )

fun readerSafetyAudioContainerMimeForExtension(extension: String): String? =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.audioProfile.containerMimeTypes[
        extension.trim().lowercase()
    ]

fun readerSafetyFormatAcceptsMime(format: String, mime: String): Boolean =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.formatPolicy(format)
        ?.acceptedMimeTypes
        ?.contains(mime.trim().lowercase().substringBefore(';')) == true

fun readerSafetyComicPageMimeType(extension: String): String? =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.comicPageMimeType(extension)

fun readerSafetyAllowedComicPageMimeTypes(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.comicProfile.allowedPageMimeTypes

fun readerSafetyFb2EmbeddedImageExtension(mediaType: String): String? =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.fb2EmbeddedImageExtension(mediaType)

fun readerSafetyReadingOrderMarkupMimeTypes(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.reflowableProfile.readingOrderMarkupMimeTypes

fun readerSafetyAllowedFontObfuscationAlgorithms(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.reflowableProfile.allowedFontObfuscationAlgorithms

fun readerSafetyPdfBlockedActions(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.pdfProfile.blockedActions

fun readerSafetyPdfRequireFinitePageGeometry(): Boolean =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.pdfProfile.requireFinitePageGeometry

fun readerSafetyPdfRequireIdentityContentEncoding(): Boolean =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.pdfProfile.requireIdentityContentEncoding

fun readerSafetyPdfRequireStrongRevision(): Boolean =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.pdfProfile.requireStrongRevision

fun readerSafetyPdfAllowWholeResponseFallback(): Boolean =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.pdfProfile.allowWholeResponseFallback

fun readerSafetyComicSinglePageDecodeFailureAction(): String =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.comicProfile.singlePageDecodeFailureAction.name

fun readerSafetyComicManifestRevisionRequired(): Boolean =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.comicProfile.manifestRevisionRequired

fun readerSafetyAudioCodecDecision(): String =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.audioProfile.codecDecision

fun readerSafetyAudioBlockedRedirectSchemes(): List<String> =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.audioProfile.blockedRedirectSchemes

fun readerSafetyAudioRequireFiniteNonNegativeDuration(): Boolean =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.audioProfile.requireFiniteNonNegativeDuration

fun readerSafetyRequiredReadingOrderMarkupFailure(): ReaderSafetyFailure =
    readerSafetyFailure(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.REFLOWABLE_REQUIRED_READING_ORDER_MARKUP,
    )

fun readerSafetyComicPageExtensionForMimeType(mediaType: String): String? =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.comicProfile.pageMimeTypesByExtension
        .entries.firstOrNull { (_, mimeType) -> mimeType == mediaType.trim().lowercase() }
        ?.key

fun readerSafetyFb2StructureFailure(): ReaderSafetyFailure =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyFacade().failureFor(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.FB2_STRUCTURE_BUDGET,
    )

fun readerSafetyPdfPageGeometryFailure(): ReaderSafetyFailure =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyFacade().failureFor(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.PDF_PAGE_GEOMETRY,
    )

fun readerSafetyPdfRenderBudgetFailure(): ReaderSafetyFailure =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyFacade().failureFor(
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.PDF_RENDER_BUDGET,
    )

fun readerSafetyPdfRangeProtocolFailure(): ReaderSafetyFailure =
    readerSafetyFailure(com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.PDF_RANGE_PROTOCOL)

fun readerSafetyPlatformAlgorithmUnsupported(ruleId: String): ReaderSafetyImplementationFailure =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyFacade().platformFailureFor(
        requireNotNull(
            com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.entries.firstOrNull { rule ->
                rule.wireValue == ruleId
            },
        ) { "Unknown Reader safety rule: $ruleId" },
    )

fun readerSafetyEngineAlgorithmUnsupported(ruleId: String): ReaderSafetyImplementationFailure =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyFacade().engineFailureFor(
        requireNotNull(
            com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId.entries.firstOrNull { rule ->
                rule.wireValue == ruleId
            },
        ) { "Unknown Reader safety rule: $ruleId" },
    )

private fun readerSafetyFailure(
    ruleId: com.ermao.library.shared.modules.reader.domain.ReaderSafetyRuleId,
): ReaderSafetyFailure =
    com.ermao.library.shared.modules.reader.domain.ReaderSafetyFacade().failureFor(ruleId)

fun readerSafetySanitizedElementSelectors(): List<String> =
    (com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.reflowableProfile.sanitizedElements +
        com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy.reflowableProfile.svgSanitizedElements)
        .distinct()

fun readerErrorCodeForFailure(failureCode: String, recoverable: Boolean): ReaderErrorCode =
    com.ermao.library.shared.modules.reader.domain.readerErrorCodeForFailure(failureCode, recoverable)
typealias ReaderFormat = com.ermao.library.shared.modules.reader.domain.ReaderFormat
typealias ReaderSourceFormat = com.ermao.library.shared.modules.reader.domain.ReaderSourceFormat
typealias ReaderEngineCapability = com.ermao.library.shared.modules.reader.domain.ReaderEngineCapability
typealias ReaderEngineCapabilityRegistry = com.ermao.library.shared.modules.reader.domain.ReaderEngineCapabilityRegistry
typealias NormalizedTxtResource = com.ermao.library.shared.modules.reader.domain.NormalizedTxtResource
fun renderTxtXhtml(title: String, bodyText: String): String =
    com.ermao.library.shared.modules.reader.domain.renderTxtXhtml(title, bodyText)
typealias ReaderLocation = com.ermao.library.shared.modules.reader.domain.ReaderLocation
typealias ReaderSpeechPreferences = com.ermao.library.shared.modules.reader.domain.ReaderSpeechPreferences
typealias ReaderSpeechVoice = com.ermao.library.shared.modules.reader.domain.ReaderSpeechVoice
typealias ReaderPreferences = com.ermao.library.shared.modules.reader.domain.ReaderPreferences
typealias ReaderAppearancePreferences = com.ermao.library.shared.modules.reader.domain.ReaderAppearancePreferences
typealias ReaderDisplayPreferences = com.ermao.library.shared.modules.reader.domain.ReaderDisplayPreferences
typealias ReaderInteractionPreferences = com.ermao.library.shared.modules.reader.domain.ReaderInteractionPreferences
typealias ReaderEpubPreferences = com.ermao.library.shared.modules.reader.domain.ReaderEpubPreferences
typealias ReaderWritingMode = com.ermao.library.shared.modules.reader.domain.ReaderWritingMode
typealias ReaderReadingProgression = com.ermao.library.shared.modules.reader.domain.ReaderReadingProgression
typealias ReaderPageTurnDirection = com.ermao.library.shared.modules.reader.domain.ReaderPageTurnDirection
typealias ReaderPhysicalHorizontalSide = com.ermao.library.shared.modules.reader.domain.ReaderPhysicalHorizontalSide
typealias ReaderNavigationPolicy = com.ermao.library.shared.modules.reader.domain.ReaderNavigationPolicy
typealias ReaderToolbarAction = com.ermao.library.shared.modules.reader.domain.ReaderToolbarAction
typealias ComicImageTreatment = com.ermao.library.shared.modules.reader.domain.ComicImageTreatment
typealias ReaderComicTapLayout = com.ermao.library.shared.modules.reader.domain.ReaderComicTapLayout
typealias ComicPageDelivery = com.ermao.library.shared.modules.reader.application.ComicPageDelivery
typealias ComicEdgePan = com.ermao.library.shared.modules.reader.domain.ComicEdgePan
typealias ComicTurnClock = com.ermao.library.shared.modules.reader.domain.ComicTurnClock
typealias ComicScrollPosition = com.ermao.library.shared.modules.reader.domain.ComicScrollPosition
typealias ComicDoubleTapAction = com.ermao.library.shared.modules.reader.domain.ComicDoubleTapAction
typealias ComicArchiveOrder = com.ermao.library.shared.modules.reader.domain.ComicArchiveOrder
typealias ComicGuidedPage = com.ermao.library.shared.modules.reader.domain.ComicGuidedPage
typealias ComicPageRegion = com.ermao.library.shared.modules.reader.domain.ComicPageRegion
typealias ComicTextLanguages = com.ermao.library.shared.modules.reader.domain.ComicTextLanguages
typealias ComicTextBrowser = com.ermao.library.shared.modules.reader.infrastructure.ComicTextBrowser
typealias ComicBookPreferences = com.ermao.library.shared.modules.reader.infrastructure.ComicBookPreferences
typealias ReaderComicWidePageMode = com.ermao.library.shared.modules.reader.domain.ReaderComicWidePageMode
typealias ReaderComicPreferences = com.ermao.library.shared.modules.reader.domain.ReaderComicPreferences
typealias ReaderComicCapabilities = com.ermao.library.shared.modules.reader.domain.ReaderComicCapabilities
typealias ReaderComicDirection = com.ermao.library.shared.modules.reader.domain.ReaderComicDirection
typealias ReaderComicSpreadMode = com.ermao.library.shared.modules.reader.domain.ReaderComicSpreadMode
typealias ReaderComicImageFit = com.ermao.library.shared.modules.reader.domain.ReaderComicImageFit
typealias ReaderComicImageVariant = com.ermao.library.shared.modules.reader.domain.ReaderComicImageVariant
typealias ComicPairingPolicy = com.ermao.library.shared.modules.reader.domain.ComicPairingPolicy
typealias ComicViewport = com.ermao.library.shared.modules.reader.domain.ComicViewport
typealias ComicPresentationPlan = com.ermao.library.shared.modules.reader.domain.ComicPresentationPlan
typealias ComicPresentationInput = com.ermao.library.shared.modules.reader.domain.ComicPresentationInput
typealias ComicNavigationCommand = com.ermao.library.shared.modules.reader.domain.ComicNavigationCommand
typealias ComicNavigationResult = com.ermao.library.shared.modules.reader.domain.ComicNavigationResult
typealias ComicReaderRuntime = com.ermao.library.shared.modules.reader.domain.ComicReaderRuntime
typealias ReaderPdfPreferences = com.ermao.library.shared.modules.reader.domain.ReaderPdfPreferences
typealias ReaderPdfFit = com.ermao.library.shared.modules.reader.domain.ReaderPdfFit
typealias ReaderPdfFlow = com.ermao.library.shared.modules.reader.domain.ReaderPdfFlow
typealias ReaderPdfPaper = com.ermao.library.shared.modules.reader.domain.ReaderPdfPaper
typealias ReaderPdfCropMargins = com.ermao.library.shared.modules.reader.domain.ReaderPdfCropMargins
typealias ReaderMorphology = com.ermao.library.shared.modules.reader.domain.ReaderMorphology
typealias ReaderTextDesign = com.ermao.library.shared.modules.reader.domain.ReaderTextDesign
typealias ReaderIllustrationFilter = com.ermao.library.shared.modules.reader.domain.ReaderIllustrationFilter
typealias ReaderBindingProfile = com.ermao.library.shared.modules.reader.domain.ReaderBindingProfile
typealias ReaderBindings = com.ermao.library.shared.modules.reader.domain.ReaderBindings
typealias ReaderAutoRead = com.ermao.library.shared.modules.reader.domain.ReaderAutoRead
typealias ReaderComfortPolicy = com.ermao.library.shared.modules.reader.domain.ReaderComfortPolicy
typealias ReaderSettingOption = com.ermao.library.shared.modules.reader.domain.ReaderSettingOption
typealias ReaderComfort = com.ermao.library.shared.modules.reader.domain.ReaderComfort
typealias ReaderPreferenceLayers = com.ermao.library.shared.modules.reader.domain.ReaderPreferenceLayers
typealias ReaderSourceDevice = com.ermao.library.shared.modules.reader.domain.ReaderSourceDevice
typealias ReaderDeviceSync = com.ermao.library.shared.modules.reader.application.ReaderDeviceSync
typealias ReaderPreferenceFields = com.ermao.library.shared.modules.reader.domain.ReaderPreferenceFields
typealias ReaderPreferenceFiles = com.ermao.library.shared.modules.reader.application.ReaderPreferenceFiles
typealias ReaderPreferenceSync = com.ermao.library.shared.modules.reader.application.ReaderPreferenceSync
typealias ReaderPreferenceSyncPort = com.ermao.library.shared.modules.reader.application.ReaderPreferenceSyncPort
typealias ReaderPersonalization = com.ermao.library.shared.modules.reader.domain.ReaderPersonalization
typealias ReaderLocalFont = com.ermao.library.shared.modules.reader.domain.ReaderLocalFont
typealias ReaderCustomTheme = com.ermao.library.shared.modules.reader.domain.ReaderCustomTheme
typealias ReaderStyleLibrary = com.ermao.library.shared.modules.reader.domain.ReaderStyleLibrary
typealias ReaderTypographyPreferences = com.ermao.library.shared.modules.reader.domain.ReaderTypographyPreferences
typealias ReaderOptimizationPreferences = com.ermao.library.shared.modules.reader.domain.ReaderOptimizationPreferences
typealias ReaderFontFamily = com.ermao.library.shared.modules.reader.domain.ReaderFontFamily
typealias ReaderPageMargin = com.ermao.library.shared.modules.reader.domain.ReaderPageMargin
typealias ReaderSpreadMode = com.ermao.library.shared.modules.reader.domain.ReaderSpreadMode
typealias ReaderPageTurnAnimation = com.ermao.library.shared.modules.reader.domain.ReaderPageTurnAnimation
typealias ReaderProgressStyle = com.ermao.library.shared.modules.reader.domain.ReaderProgressStyle
typealias ReaderTapZones = com.ermao.library.shared.modules.reader.domain.ReaderTapZones
typealias ReaderThemeMode = com.ermao.library.shared.modules.reader.domain.ReaderThemeMode
typealias ReaderProgressPresentationUpdate = com.ermao.library.shared.modules.reader.domain.ReaderProgressPresentationUpdate
typealias ReaderOpaqueLocator = com.ermao.library.shared.modules.reader.domain.ReaderOpaqueLocator
typealias ReaderPositionReport = com.ermao.library.shared.modules.reader.domain.ReaderPositionReport
typealias ReaderPositionPresentation = com.ermao.library.shared.modules.reader.domain.ReaderPositionPresentation
typealias ReaderChapterPresentation = com.ermao.library.shared.modules.reader.domain.ReaderChapterPresentation
typealias ReaderPagePresentation = com.ermao.library.shared.modules.reader.domain.ReaderPagePresentation
typealias ReaderPlaybackPresentation = com.ermao.library.shared.modules.reader.domain.ReaderPlaybackPresentation
typealias ReaderProgressSnapshotV5 = com.ermao.library.shared.modules.reader.domain.ReaderProgressSnapshotV5
typealias ReaderProgressMutationV5 = com.ermao.library.shared.modules.reader.domain.ReaderProgressMutationV5
typealias ReaderPositionLocalState = com.ermao.library.shared.modules.reader.domain.ReaderPositionLocalState
typealias ReaderPositionPresentationSnapshot =
    com.ermao.library.shared.modules.reader.domain.ReaderPositionPresentationSnapshot
typealias ReaderPendingAccess = com.ermao.library.shared.modules.reader.application.ReaderPendingAccess
typealias ReaderPendingSlot = com.ermao.library.shared.modules.reader.application.ReaderPendingSlot
typealias ReaderPositionCacheUpdate = com.ermao.library.shared.modules.reader.application.ReaderPositionCacheUpdate
typealias ReaderPositionPresentationQuery =
    com.ermao.library.shared.modules.reader.application.ReaderPositionPresentationQuery
typealias ReaderChapterUnit = com.ermao.library.shared.modules.reader.domain.ReaderChapterUnit
typealias ReaderChapterState = com.ermao.library.shared.modules.reader.domain.ReaderChapterState
typealias ReaderLocalProgressIdentity = com.ermao.library.shared.modules.reader.domain.ReaderLocalProgressIdentity
typealias ReaderProgressSyncTarget = com.ermao.library.shared.modules.reader.domain.ReaderProgressSyncTarget
typealias ReaderSyncNamespace = com.ermao.library.shared.modules.reader.domain.ReaderSyncNamespace
typealias ReaderReadingMode = com.ermao.library.shared.modules.reader.domain.ReaderReadingMode
typealias ReaderSession = com.ermao.library.shared.modules.reader.domain.ReaderSession
typealias ReaderSessionPhase = com.ermao.library.shared.modules.reader.domain.ReaderSessionPhase
typealias ReaderSource = com.ermao.library.shared.modules.reader.domain.ReaderSource
typealias ReaderTextAlignment = com.ermao.library.shared.modules.reader.domain.ReaderTextAlignment
typealias ReaderTheme = com.ermao.library.shared.modules.reader.domain.ReaderTheme

typealias ReflowReaderLocation = com.ermao.library.shared.modules.reader.domain.ReflowReaderLocation
typealias ReaderClock = com.ermao.library.shared.modules.reader.application.ReaderClock
typealias ReaderCommandResult = com.ermao.library.shared.modules.reader.application.ReaderCommandResult
typealias ReaderCommandCompleted =
    com.ermao.library.shared.modules.reader.application.ReaderCommandResult.Completed
typealias ReaderCommandRejected =
    com.ermao.library.shared.modules.reader.application.ReaderCommandResult.Rejected
typealias ReaderDeviceIdentity = com.ermao.library.shared.modules.reader.application.ReaderDeviceIdentity
typealias ReaderEnginePort = com.ermao.library.shared.modules.reader.application.ReaderEnginePort
typealias ReaderOpenRequest = com.ermao.library.shared.modules.reader.application.ReaderOpenRequest
typealias ReaderQuoteCards = com.ermao.library.shared.modules.reader.domain.ReaderQuoteCards
typealias ReaderMarks = com.ermao.library.shared.modules.reader.domain.ReaderMarks
typealias ReaderTextAnchor = com.ermao.library.shared.modules.reader.domain.ReaderTextAnchor
typealias ReaderNote = com.ermao.library.shared.modules.reader.domain.ReaderNote
typealias ReaderLibraryNote = com.ermao.library.shared.modules.reader.domain.ReaderLibraryNote
typealias ReaderAnnotation = com.ermao.library.shared.modules.reader.domain.ReaderAnnotation
typealias ReaderNotebookState = com.ermao.library.shared.modules.reader.domain.ReaderNotebookState
typealias ReaderNoteEntry = com.ermao.library.shared.modules.reader.domain.ReaderNoteEntry
typealias ReaderNoteChange = com.ermao.library.shared.modules.reader.domain.ReaderNoteChange
typealias ReaderNotebook = com.ermao.library.shared.modules.reader.application.ReaderNotebook
typealias ReaderNoteSyncPort = com.ermao.library.shared.modules.reader.application.ReaderNoteSyncPort
typealias ReaderNoteStorage = com.ermao.library.shared.modules.reader.application.ReaderNoteStorage
typealias ReaderNoteShelf = com.ermao.library.shared.modules.reader.application.ReaderNoteShelf
typealias ReaderNoteLibrary = com.ermao.library.shared.modules.reader.application.ReaderNoteLibrary
typealias ReaderBookmarkSyncPort = com.ermao.library.shared.modules.reader.application.ReaderBookmarkSyncPort
typealias ReaderBookmarkSyncResponse = com.ermao.library.shared.modules.reader.application.ReaderBookmarkSyncResponse
typealias ReaderBookmark = com.ermao.library.shared.modules.reader.domain.ReaderBookmark
typealias ReaderBookmarkSnapshot = com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSnapshot
typealias ReaderBookmarkStore = com.ermao.library.shared.modules.reader.application.ReaderBookmarkStore
typealias ReaderBookmarkObserver = com.ermao.library.shared.modules.reader.application.ReaderBookmarkObserver
typealias ReaderBookmarkSession = com.ermao.library.shared.modules.reader.application.ReaderBookmarkSession
typealias ReaderBookmarkSyncTarget = com.ermao.library.shared.modules.reader.domain.ReaderBookmarkSyncTarget
typealias ReaderPositionUpload = com.ermao.library.shared.modules.reader.application.ReaderPositionUpload
typealias ReaderPositionWriteResponse =
    com.ermao.library.shared.modules.reader.application.ReaderPositionWriteResponse
typealias ReaderPositionPushResult =
    com.ermao.library.shared.modules.reader.application.ReaderPositionPushResult
typealias ReaderPositionSyncPort = com.ermao.library.shared.modules.reader.application.ReaderPositionSyncPort
typealias ReaderPositionQueryPort = com.ermao.library.shared.modules.reader.application.ReaderPositionQueryPort
typealias ReaderPositionQueryResult =
    com.ermao.library.shared.modules.reader.application.ReaderPositionQueryResult
typealias ReaderPositionServerPort =
    com.ermao.library.shared.modules.reader.application.ReaderPositionServerPort
typealias ReaderPositionDurableState =
    com.ermao.library.shared.modules.reader.application.ReaderPositionDurableState
typealias ReaderPositionSyncStateStore =
    com.ermao.library.shared.modules.reader.application.ReaderPositionSyncStateStore
typealias ReaderPositionSyncingStore =
    com.ermao.library.shared.modules.reader.application.ReaderPositionSyncingStore
typealias ReaderPositionSyncCoordinator =
    com.ermao.library.shared.modules.reader.application.ReaderPositionSyncCoordinator
typealias LocalFirstReaderPositionStore =
    com.ermao.library.shared.modules.reader.application.LocalFirstReaderPositionStore
typealias ReaderPositionSyncRuntime =
    com.ermao.library.shared.modules.reader.application.ReaderPositionSyncRuntime
typealias ReaderRemotePositionNoticeV5 =
    com.ermao.library.shared.modules.reader.application.ReaderRemotePositionNoticeV5
typealias ReaderPositionReportJson =
    com.ermao.library.shared.modules.reader.infrastructure.ReaderPositionReportJson
typealias ReaderBootstrapRequest = com.ermao.library.shared.modules.reader.application.ReaderBootstrapRequest
typealias ReaderBootstrap = com.ermao.library.shared.modules.reader.application.ReaderBootstrap
typealias ReaderNavigationUnit = com.ermao.library.shared.modules.reader.application.ReaderNavigationUnit
typealias ReaderBootstrapResult = com.ermao.library.shared.modules.reader.application.ReaderBootstrapResult
typealias ReaderBootstrapContent =
    com.ermao.library.shared.modules.reader.application.ReaderBootstrapResult.Content
typealias ReaderBootstrapFailure =
    com.ermao.library.shared.modules.reader.application.ReaderBootstrapResult.Failure
typealias ReaderBootstrapGateway = com.ermao.library.shared.modules.reader.application.ReaderBootstrapGateway
typealias ComicVolume = com.ermao.library.shared.modules.reader.application.ComicVolume
typealias ComicVolumeOpening = com.ermao.library.shared.modules.reader.application.ComicVolumeOpening
typealias ComicVolumeNavigation = com.ermao.library.shared.modules.reader.application.ComicVolumeNavigation
typealias ReaderBootstrapResource =
    com.ermao.library.shared.modules.reader.application.ReaderBootstrapResource
typealias ReaderBootstrapBook =
    com.ermao.library.shared.modules.reader.application.ReaderBootstrapBook
typealias ReaderBootstrapAsset =
    com.ermao.library.shared.modules.reader.application.ReaderBootstrapAsset
typealias ReaderComicPage = com.ermao.library.shared.modules.reader.application.ReaderComicPage
typealias ImageBookChapter = com.ermao.library.shared.modules.reader.domain.ImageBookChapter
typealias ComicPageIndex = com.ermao.library.shared.modules.reader.domain.ComicPageIndex
typealias ComicPageReference = com.ermao.library.shared.modules.reader.domain.ComicPageReference
typealias ReaderPdfPage = com.ermao.library.shared.modules.reader.application.ReaderPdfPage
typealias ReaderPdfBox = com.ermao.library.shared.modules.reader.domain.ReaderPdfBox
typealias ReaderPdfPoint = com.ermao.library.shared.modules.reader.domain.ReaderPdfPoint
typealias ReaderPdfGlyph = com.ermao.library.shared.modules.reader.domain.ReaderPdfGlyph
typealias ReaderPdfPassage = com.ermao.library.shared.modules.reader.domain.ReaderPdfPassage
typealias ReaderPdfTextPage = com.ermao.library.shared.modules.reader.domain.ReaderPdfTextPage
typealias ReaderPdfStrip = com.ermao.library.shared.modules.reader.domain.ReaderPdfStrip
typealias ReaderPdfStripAnchor = com.ermao.library.shared.modules.reader.domain.ReaderPdfStripAnchor
typealias ReaderPdfRaster = com.ermao.library.shared.modules.reader.domain.ReaderPdfRaster

fun pdfSpeechSentences(text: String): List<String> =
    com.ermao.library.shared.modules.reader.domain.pdfSpeechSentences(text)

fun pdfTextAnchor(edition: String, pageIndex: Int, passage: ReaderPdfPassage): ReaderTextAnchor =
    com.ermao.library.shared.modules.reader.domain.pdfTextAnchor(edition, pageIndex, passage)

fun pdfTextBoxes(anchor: ReaderTextAnchor, edition: String, pageCount: Int, expectedQuote: String): List<ReaderPdfBox> =
    com.ermao.library.shared.modules.reader.domain.pdfTextBoxes(anchor, edition, pageCount, expectedQuote)

fun effectivePdfPaper(paper: ReaderPdfPaper, theme: ReaderTheme): ReaderPdfPaper =
    com.ermao.library.shared.modules.reader.domain.effectivePdfPaper(paper, theme)

fun applyPdfPaperArgb(pixels: IntArray, paper: ReaderPdfPaper, preserveColors: Boolean) =
    com.ermao.library.shared.modules.reader.domain.applyPdfPaperArgb(pixels, paper, preserveColors)

fun pdfStripRasterSize(pageWidth: Double, pageHeight: Double, scale: Double, active: Boolean): ReaderPdfRaster? =
    com.ermao.library.shared.modules.reader.domain.pdfStripRasterSize(pageWidth, pageHeight, scale, active)

fun pdfRasterSize(pageWidth: Double, pageHeight: Double, scale: Double): ReaderPdfRaster? =
    com.ermao.library.shared.modules.reader.domain.pdfRasterSize(pageWidth, pageHeight, scale)

fun pdfPhysicalPages(entries: List<ReaderPdfPage>, pageCount: Int): List<ReaderPdfPage> =
    com.ermao.library.shared.modules.reader.application.pdfPhysicalPages(entries, pageCount)

fun pdfTableOfContents(entries: List<ReaderPdfPage>, pageCount: Int): List<ReaderPdfPage> =
    com.ermao.library.shared.modules.reader.application.pdfTableOfContents(entries, pageCount)

fun pdfPageAtProgress(progress: Double, pageCount: Int): Int =
    com.ermao.library.shared.modules.reader.domain.pdfPageAtProgress(progress, pageCount)

fun pdfLocatorPage(locatorHref: String?, locatorPage: Int?, pageCount: Int): Int? =
    com.ermao.library.shared.modules.reader.domain.pdfLocatorPage(locatorHref, locatorPage, pageCount)

fun pdfBookmarkId(pageIndex: Int): String =
    com.ermao.library.shared.modules.reader.domain.pdfBookmarkId(pageIndex)

fun pdfLocalEdition(
    bookId: String?,
    resourceId: String,
    assetId: String?,
    byteCount: Long,
    modifiedAtMillis: Long?,
): String = com.ermao.library.shared.modules.reader.domain.pdfLocalEdition(
    bookId, resourceId, assetId, byteCount, modifiedAtMillis,
)

fun detectPdfCropBox(pixels: ByteArray, width: Int, height: Int): ReaderPdfBox? =
    com.ermao.library.shared.modules.reader.domain.detectPdfCropBox(pixels, width, height)

fun pdfCropBox(preferences: ReaderPdfPreferences, detected: ReaderPdfBox?): ReaderPdfBox =
    com.ermao.library.shared.modules.reader.domain.pdfCropBox(preferences, detected)

fun pdfDoubleTapPreferences(
    preferences: ReaderPdfPreferences,
    previous: ReaderPdfPreferences?,
    contentWidth: Double,
    contentHeight: Double,
    viewportWidth: Double,
    viewportHeight: Double,
): ReaderPdfPreferences = com.ermao.library.shared.modules.reader.domain.pdfDoubleTapPreferences(
    preferences, previous, contentWidth, contentHeight, viewportWidth, viewportHeight,
)

fun pdfPageScale(
    pageWidth: Double,
    pageHeight: Double,
    viewportWidth: Double,
    viewportHeight: Double,
    preferences: ReaderPdfPreferences,
    box: ReaderPdfBox,
): Double = com.ermao.library.shared.modules.reader.domain.pdfPageScale(
    pageWidth, pageHeight, viewportWidth, viewportHeight, preferences, box,
)
typealias ReaderPublicationBootstrapResult =
    com.ermao.library.shared.modules.reader.application.ReaderPublicationBootstrapResult
typealias PdfRangeServerPort = com.ermao.library.shared.modules.reader.application.PdfRangeServerPort
typealias ReaderPdfTextPort = com.ermao.library.shared.modules.reader.application.ReaderPdfTextPort
typealias PdfRangeProbeResult = com.ermao.library.shared.modules.reader.application.PdfRangeProbeResult
typealias PdfRangeReadResult = com.ermao.library.shared.modules.reader.application.PdfRangeReadResult
typealias PdfRangeDrainResult = com.ermao.library.shared.modules.reader.application.PdfRangeDrainResult
typealias BootstrapReaderPublication =
    com.ermao.library.shared.modules.reader.application.BootstrapReaderPublication
typealias ReaderPublicationBootstrapContent =
    com.ermao.library.shared.modules.reader.application.ReaderPublicationBootstrapResult.Content
typealias ReaderPublicationBootstrapFailure =
    com.ermao.library.shared.modules.reader.application.ReaderPublicationBootstrapResult.Failure
typealias RemoteByteRangeReaderSource =
    com.ermao.library.shared.modules.reader.domain.RemoteByteRangeReaderSource
typealias RemoteComicReaderSource =
    com.ermao.library.shared.modules.reader.domain.RemoteComicReaderSource
typealias RemoteComicPage = com.ermao.library.shared.modules.reader.domain.RemoteComicPage
typealias ReaderComicAccess = com.ermao.library.shared.modules.reader.application.ReaderComicAccess
typealias ComicPageServerPort = com.ermao.library.shared.modules.reader.application.ComicPageServerPort
typealias ComicPageReadResult = com.ermao.library.shared.modules.reader.application.ComicPageReadResult
typealias ReaderTocEntry = com.ermao.library.shared.modules.reader.application.ReaderTocEntry
typealias ReaderNavigationTarget = com.ermao.library.shared.modules.reader.application.ReaderNavigationTarget

fun matchesReaderNavigationHref(currentHref: String, expectedHref: String, fragments: Set<String>, cssSelector: String?): Boolean =
    com.ermao.library.shared.modules.reader.domain.matchesReaderNavigationHref(currentHref, expectedHref, fragments, cssSelector)
typealias ReaderNavigationResult = com.ermao.library.shared.modules.reader.application.ReaderNavigationResult
typealias ReaderNavigationTargetReflowable =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationTarget.Reflowable
typealias ReaderNavigationTargetChapter =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationTarget.Chapter
typealias ReaderNavigationTargetPdf =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationTarget.Pdf
typealias ReaderNavigationTargetComic =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationTarget.Comic
typealias ReaderNavigationTargetVolumeEdge =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationTarget.VolumeEdge
typealias ReaderNavigationTargetInvalid =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationTarget.Invalid
typealias ReaderNavigationCompleted =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationResult.Completed
typealias ReaderNavigationRejected =
    com.ermao.library.shared.modules.reader.application.ReaderNavigationResult.Rejected
typealias ReaderPositionJson =
    com.ermao.library.shared.modules.reader.infrastructure.ReaderPositionJson
typealias ReaderPositionSyncStateJson =
    com.ermao.library.shared.modules.reader.infrastructure.ReaderPositionSyncStateJson
typealias ReaderDocumentPresentation = com.ermao.library.shared.modules.reader.infrastructure.ReaderDocumentPresentation
typealias ReaderPreferencesJson =
    com.ermao.library.shared.modules.reader.infrastructure.ReaderPreferencesJson

fun createReaderPositionJson(): ReaderPositionJson = ReaderPositionJson()

fun createReaderPositionSyncStateJson(): ReaderPositionSyncStateJson = ReaderPositionSyncStateJson()

fun createReaderPositionReportJson(): ReaderPositionReportJson = ReaderPositionReportJson()

fun createReaderBookmarkSession(
    store: ReaderBookmarkStore,
    port: ReaderBookmarkSyncPort?,
    target: ReaderBookmarkSyncTarget?,
    resolveComicPage: ((ReaderPositionReport) -> ComicPageReference?)?,
    observer: ReaderBookmarkObserver,
): ReaderBookmarkSession = ReaderBookmarkSession(
    store, port, target, resolveComicPage, observer::bookmarksChanged, observer::bookmarkStorageFailed,
)

fun createReaderPdfBookmarkSession(
    store: ReaderBookmarkStore,
    port: ReaderBookmarkSyncPort?,
    target: ReaderBookmarkSyncTarget?,
    resolvePdfPage: (ReaderPositionReport) -> Int?,
    observer: ReaderBookmarkObserver,
): ReaderBookmarkSession = ReaderBookmarkSession(
    store, port, target, null, observer::bookmarksChanged, observer::bookmarkStorageFailed, resolvePdfPage,
)

fun createReaderPositionSyncRuntime(
    stateStore: ReaderPositionSyncStateStore,
    target: ReaderProgressSyncTarget,
    server: ReaderPositionServerPort,
): ReaderPositionSyncRuntime = ReaderPositionSyncRuntime(stateStore, target, server)

@Throws(IllegalArgumentException::class)
fun createReaderOpaqueLocator(payloadJson: String): ReaderOpaqueLocator =
    ReaderOpaqueLocator.parse(payloadJson)

@Throws(IllegalArgumentException::class)
fun createReaderPositionReport(
    locatorJson: String,
    presentation: ReaderPositionPresentation,
): ReaderPositionReport = ReaderPositionReport(
    locator = ReaderOpaqueLocator.parse(locatorJson),
    presentation = presentation,
)

fun createReaderSyncNamespace(
    serverIdentity: String,
    userId: String,
    authorizationVersion: Long,
): ReaderSyncNamespace = ReaderSyncNamespace(serverIdentity, userId, authorizationVersion)

fun createReaderLocalProgressIdentity(
    namespace: ReaderSyncNamespace,
    clientId: String,
    bookId: String,
    resourceId: String,
): ReaderLocalProgressIdentity = ReaderLocalProgressIdentity(
    namespace,
    clientId,
    bookId,
    resourceId,
)

fun createReaderProgressPresentationUpdate(
    namespaceKey: String,
    bookId: String,
    resourceId: String,
    position: ReaderPositionReport,
    capturedAtEpochMillis: Long,
): ReaderProgressPresentationUpdate = ReaderProgressPresentationUpdate(
    namespaceKey = namespaceKey,
    bookId = bookId,
    resourceId = resourceId,
    position = position,
    capturedAtEpochMillis = capturedAtEpochMillis,
)

/** Rehydrates a validated native snapshot without exposing ServerBaseUrl construction to Swift. */
fun createReaderServerProfile(
    id: String,
    displayName: String,
    baseUrl: String,
    serverIdentity: String,
    isActive: Boolean,
    acceptsInsecureTls: Boolean,
): ServerProfile {
    val parsed = ServerBaseUrl.parse(baseUrl)
    val validatedBaseUrl = (parsed as? ServerBaseUrlParseResult.Valid)?.baseUrl
        ?: throw IllegalArgumentException("Reader server base URL is invalid")
    return ServerProfile(
        id = id,
        displayName = displayName,
        baseUrl = validatedBaseUrl,
        serverIdentity = serverIdentity,
        isActive = isActive,
        tlsMode = if (acceptsInsecureTls) TlsMode.InsecureSkipAllValidation else TlsMode.SystemTrust,
    )
}

fun resolveReaderChapterStates(
    units: List<ReaderChapterUnit>,
    currentSortOrder: Int?,
    progressPercent: Double,
): List<ReaderChapterState> = com.ermao.library.shared.modules.reader.domain.resolveReaderChapterStates(
    units,
    currentSortOrder,
    progressPercent,
)

fun resolveReaderChapterStatesFromPresentation(
    units: List<ReaderChapterUnit>,
    presentation: ReaderPositionPresentation,
): List<ReaderChapterState> =
    com.ermao.library.shared.modules.reader.domain.resolveReaderChapterStatesFromPresentation(
        units,
        presentation,
    )

fun resolveReflowableTotalProgressionFromNavigation(
    orderedResourceHrefs: List<String>,
    resourceHref: String?,
    resourceProgression: Double?,
    totalProgression: Double?,
): Double? = com.ermao.library.shared.modules.reader.domain.resolveReflowableTotalProgressionFromNavigation(
    orderedResourceHrefs,
    resourceHref,
    resourceProgression,
    totalProgression,
)

fun readingUnitLaunchTarget(readerType: String, href: String?, pageNumber: Int?, navigationKey: String? = null): ReaderNavigationTarget =
    com.ermao.library.shared.modules.reader.application.readingUnitLaunchTarget(readerType, href, pageNumber, navigationKey)

typealias ReaderJourney = com.ermao.library.shared.modules.reader.domain.ReaderJourney
typealias ReaderJump = com.ermao.library.shared.modules.reader.domain.ReaderJump
typealias ReaderVisitState = com.ermao.library.shared.modules.reader.domain.ReaderVisitState
typealias ReaderOutline = com.ermao.library.shared.modules.reader.domain.ReaderOutline
typealias ReaderOutlineEntry = com.ermao.library.shared.modules.reader.domain.ReaderOutlineEntry
typealias ReaderNavigationIndex = com.ermao.library.shared.modules.reader.domain.ReaderNavigationIndex
typealias ReaderNavigationEntry = com.ermao.library.shared.modules.reader.domain.ReaderNavigationEntry

fun resolveCurrentReaderNavigationEntryId(
    entries: List<ReaderNavigationEntry>,
    currentHref: String?,
    fragments: Set<String>,
    cssSelector: String?,
): String? = com.ermao.library.shared.modules.reader.domain.resolveCurrentReaderNavigationEntryId(
    entries, currentHref, fragments, cssSelector,
)

fun encodeReaderLaunchTarget(target: ReaderNavigationTarget): String =
    com.ermao.library.shared.modules.reader.application.encodeReaderLaunchTarget(target)

fun decodeReaderLaunchTarget(payload: String?): ReaderNavigationTarget? =
    com.ermao.library.shared.modules.reader.application.decodeReaderLaunchTarget(payload)

fun mergeReaderPreferenceChanges(base: ReaderPreferences, requested: ReaderPreferences, current: ReaderPreferences): ReaderPreferences =
    com.ermao.library.shared.modules.reader.domain.mergeReaderPreferenceChanges(base, requested, current)

fun changedReaderControls(before: ReaderPreferences, after: ReaderPreferences): Set<ReaderControl> =
    com.ermao.library.shared.modules.reader.domain.changedReaderControls(before, after)

typealias ReaderPdfAccess = com.ermao.library.shared.modules.reader.application.ReaderPdfAccess

typealias PdfRangeMemory = com.ermao.library.shared.modules.reader.application.PdfRangeMemory

typealias PdfRangeLoader = com.ermao.library.shared.modules.reader.application.PdfRangeLoader
typealias PdfRangeFailure = com.ermao.library.shared.modules.reader.application.PdfRangeFailure

typealias ReaderFormatSupport = com.ermao.library.shared.modules.reader.domain.ReaderFormatSupport

typealias TxtPublicationEmptyException = com.ermao.library.shared.modules.reader.domain.TxtPublicationEmptyException

typealias ReaderSettingDefinition = com.ermao.library.shared.modules.reader.domain.ReaderSettingDefinition
typealias ReaderSettingSection = com.ermao.library.shared.modules.reader.domain.ReaderSettingSection
typealias ReaderSettingsCatalog = com.ermao.library.shared.modules.reader.domain.ReaderSettingsCatalog

typealias ReaderVolume = com.ermao.library.shared.modules.reader.application.ReaderVolume
typealias ReaderVolumeList = com.ermao.library.shared.modules.reader.application.ReaderVolumeList
typealias ReaderVolumeChapter = com.ermao.library.shared.modules.reader.application.ReaderVolumeChapter
typealias ReaderVolumeChapters = com.ermao.library.shared.modules.reader.application.ReaderVolumeChapters
typealias ReaderVolumeSwipe = com.ermao.library.shared.modules.reader.application.ReaderVolumeSwipe
typealias ReaderVolumeDirectory = com.ermao.library.shared.modules.reader.application.ReaderVolumeDirectory
