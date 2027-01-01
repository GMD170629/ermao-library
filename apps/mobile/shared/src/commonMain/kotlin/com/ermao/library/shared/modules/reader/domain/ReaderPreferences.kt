package com.ermao.library.shared.modules.reader.domain

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ReaderTheme(val wireValue: String) {
    @SerialName("day") Day("day"),
    @SerialName("warm") Warm("warm"),
    @SerialName("green") Green("green"),
    @SerialName("night") Night("night"),
    @SerialName("black") Black("black"),
}

@Serializable
enum class ReaderThemeMode(val wireValue: String) {
    @SerialName("manual") Manual("manual"),
    @SerialName("system") System("system"),
}

@Serializable
enum class ReaderProgressStyle(val wireValue: String) {
    @SerialName("auto") Auto("auto"),
    @SerialName("percent") Percent("percent"),
    @SerialName("position") Position("position"),
    @SerialName("remaining") Remaining("remaining"),
    @SerialName("hidden") Hidden("hidden"),
}

@Serializable
enum class ReaderTapZones(val wireValue: String) {
    @SerialName("standard") Standard("standard"),
    @SerialName("reversed") Reversed("reversed"), // V6: reverse the book's automatic layout.
    @SerialName("horizontal") Horizontal("horizontal"),
    @SerialName("vertical") Vertical("vertical"),
    @SerialName("left") Left("left"),
    @SerialName("right") Right("right"),
    @SerialName("grid") Grid("grid"),
    @SerialName("disabled") Disabled("disabled"),
}

@Serializable
enum class ReaderFontFamily(val wireValue: String) {
    @SerialName("pingfang") Pingfang("pingfang"),
    @SerialName("songti") Songti("songti"),
    @SerialName("kaiti") Kaiti("kaiti"),
}

@Serializable
enum class ReaderPageMargin(val wireValue: String) {
    @SerialName("narrow") Narrow("narrow"),
    @SerialName("standard") Standard("standard"),
    @SerialName("wide") Wide("wide"),
}

@Serializable
enum class ReaderSpreadMode(val wireValue: String) {
    @SerialName("auto") Auto("auto"),
    @SerialName("single") Single("single"),
    @SerialName("double") Double("double"),
}

@Serializable
enum class ReaderPageTurnAnimation(val wireValue: String) {
    @SerialName("slide") Slide("slide"),
    @SerialName("off") Off("off"),
}

@Serializable
enum class ReaderReadingMode(val wireValue: String) {
    @SerialName("paginated") Paged("paginated"),
    @SerialName("scrolled") ContinuousScroll("scrolled"),
}

@Serializable
enum class ReaderWritingMode(val wireValue: String) {
    @SerialName("horizontal") Horizontal("horizontal"),
    @SerialName("vertical") Vertical("vertical"),
}

@Serializable
enum class ReaderReadingProgression(val wireValue: String) {
    @SerialName("ltr") LeftToRight("ltr"),
    @SerialName("rtl") RightToLeft("rtl"),
}

@Serializable
enum class ReaderComicDirection(val wireValue: String) {
    @SerialName("ltr") LeftToRight("ltr"),
    @SerialName("rtl") RightToLeft("rtl"),
}

@Serializable
enum class ReaderComicWidePageMode(val wireValue: String) {
    @SerialName("whole") Whole("whole"),
    @SerialName("ltr") LeftFirst("ltr"),
    @SerialName("rtl") RightFirst("rtl"),
}

@Serializable
enum class ReaderComicTapLayout(val wireValue: String) {
    @SerialName("edges") Edges("edges"),
    @SerialName("left") Left("left"),
    @SerialName("right") Right("right"),
    @SerialName("grid") Grid("grid"),
}

@Serializable
enum class ReaderComicSpreadMode(val wireValue: String) {
    @SerialName("single") Single("single"),
    @SerialName("double") Double("double"),
}

@Serializable
enum class ReaderComicImageFit(val wireValue: String) {
    @SerialName("width") Width("width"),
    @SerialName("height") Height("height"),
    @SerialName("contain") Contain("contain"),
    @SerialName("original") Original("original"),
}

@Serializable
enum class ReaderComicImageVariant(val wireValue: String) {
    @SerialName("original") Original("original"),
    @SerialName("data-saver") DataSaver("data-saver"),
}

@Serializable
enum class ReaderPdfFit(val wireValue: String) {
    @SerialName("width") Width("width"),
    @SerialName("page") Page("page"),
}

@Serializable
enum class ReaderPdfFlow(val wireValue: String) {
    @SerialName("paged") Paged("paged"),
    @SerialName("continuous") Continuous("continuous"),
}

@Serializable
enum class ReaderPdfPaper(val wireValue: String) {
    @SerialName("auto") Auto("auto"),
    @SerialName("original") Original("original"),
    @SerialName("warm") Warm("warm"),
    @SerialName("dark") Dark("dark"),
}

@Serializable
enum class ReaderPdfCropMargins(val wireValue: String) {
    @SerialName("off") Off("off"),
    @SerialName("auto") Auto("auto"),
    @SerialName("manual") Manual("manual"),
}

enum class ReaderMorphology { Reflowable, Comic, Pdf }

@Serializable
enum class ReaderTextAlignment(val wireValue: String) {
    @SerialName("publisher") PublisherDefault("publisher"),
    @SerialName("left") Start("left"),
    @SerialName("center") Center("center"),
    @SerialName("right") Right("right"),
    @SerialName("justify") Justify("justify"),
}

@Serializable
data class ReaderAppearancePreferences(
    val theme: ReaderTheme = ReaderTheme.Warm,
    val themeMode: ReaderThemeMode = ReaderThemeMode.Manual,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val eInk: Boolean = false,
) {
    fun resolvedTheme(systemDark: Boolean): ReaderTheme = when (themeMode) {
        ReaderThemeMode.Manual -> theme
        ReaderThemeMode.System -> if (systemDark) ReaderTheme.Night else ReaderTheme.Day
    }
}

@Serializable
data class ReaderDisplayPreferences(
    val progressStyle: ReaderProgressStyle = ReaderProgressStyle.Auto,
    val showClock: Boolean = false,
)

@Serializable
data class ReaderInteractionPreferences(
    val tapZones: ReaderTapZones = ReaderTapZones.Standard,
    val swipePageTurn: Boolean = true,
    val keyboardPageTurn: Boolean = true,
    val volumeKeyPageTurn: Boolean = false,
    val keepScreenAwake: Boolean = false,
)

@Serializable
data class ReaderTypographyPreferences(
    val paragraphIndent: Double = 2.0,
    val paragraphSpacing: Double = 0.0,
    val textAlign: ReaderTextAlignment = ReaderTextAlignment.PublisherDefault,
    val preservePublisherStyles: Boolean = false,
) {
    init {
        require(paragraphIndent.isFinite() && paragraphIndent in 0.0..4.0)
        require(paragraphSpacing.isFinite() && paragraphSpacing in 0.0..1.5)
    }
}

@Serializable
data class ReaderOptimizationPreferences(
    val enabled: Boolean = true,
    val deduplicateIndent: Boolean = true,
    val indentUnindented: Boolean = true,
)

@Serializable
enum class ReaderIllustrationFilter(val wireValue: String) {
    @SerialName("original") Original("original"),
    @SerialName("darken") Darken("darken"),
    @SerialName("invert") Invert("invert"),
}

@Serializable
data class ReaderTextDesign(
    val wordSpacing: Double = 0.0,
    val hyphens: Boolean = false,
    val ligatures: Boolean = true,
    val headingScale: Double = 1.2,
    val ruby: Boolean = true,
    val customMargins: Boolean = false,
    val marginTop: Int = 16,
    val marginBottom: Int = 16,
    val marginLeft: Int = 16,
    val marginRight: Int = 16,
    val columnGap: Int = 0,
    val optimalLineLength: Int = 0,
    val imageFilter: ReaderIllustrationFilter = ReaderIllustrationFilter.Original,
) {
    init {
        require(wordSpacing.isFinite() && wordSpacing >= 0)
        require(headingScale.isFinite() && headingScale >= 0)
        require(listOf(marginTop, marginRight, marginBottom, marginLeft, columnGap, optimalLineLength).all { it >= 0 })
    }
}

@Serializable
data class ReaderBindingProfile(
    // Empty preset inherits common bindings. Empty cells inherit the underlying layout.
    val preset: String = "",
    val zones: List<String> = emptyList(),
    val keys: Map<String, String> = emptyMap(),
) {
    init {
        require(preset.isEmpty() || ReaderTapZones.entries.any { it.wireValue == preset })
        require(zones.isEmpty() || zones.size == 9)
        require(zones.all { it.isEmpty() || action(it) } && keys.values.all(::action))
    }

    private fun action(name: String) = ReaderPreferenceFields.actions.any { it.value == name }

    fun withZone(index: Int, action: String): ReaderBindingProfile {
        val updated = List(9) { if (it == index) action else zones.getOrNull(it).orEmpty() }
        return copy(zones = updated.takeIf { row -> row.any(String::isNotEmpty) }.orEmpty())
    }

    fun withKey(key: String, action: String): ReaderBindingProfile =
        copy(keys = if (action.isEmpty()) keys - key else keys + (key to action))

    fun withPreset(value: String): ReaderBindingProfile = copy(preset = value)
    fun restoreZones(): ReaderBindingProfile = copy(zones = emptyList())
}

@Serializable
data class ReaderComfort(
    val showTitle: Boolean = false,
    val showChapter: Boolean = false,
    val edgeLight: Boolean = false,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val turnSeconds: Int = 15,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val scrollSpeed: Int = 32,
    val zones: List<String> = emptyList(),
    val keys: Map<String, String> = emptyMap(),
    val profiles: Map<String, ReaderBindingProfile> = emptyMap(),
) {
    init {
        require(turnSeconds in 1..120 && scrollSpeed in 1..150)
        ReaderBindingProfile(zones = zones, keys = keys)
    }
}

@Serializable
data class ReaderEpubPreferences(
    val readingProgression: ReaderReadingProgression = ReaderReadingProgression.LeftToRight,
    val writingMode: ReaderWritingMode = ReaderWritingMode.Horizontal,
    val fontSize: Int = 18,
    val lineHeight: Double = 1.9,
    val pageWidth: Int = 1350,
    val fontFamily: ReaderFontFamily = ReaderFontFamily.Pingfang,
    val fontWeight: Int = 400,
    val letterSpacing: Double = 0.0,
    val pageMargin: ReaderPageMargin = ReaderPageMargin.Standard,
    val spreadMode: ReaderSpreadMode = ReaderSpreadMode.Single,
    val pageTurnAnimation: ReaderPageTurnAnimation = ReaderPageTurnAnimation.Slide,
    val flow: ReaderReadingMode = ReaderReadingMode.Paged,
    val typography: ReaderTypographyPreferences = ReaderTypographyPreferences(),
    val optimization: ReaderOptimizationPreferences = ReaderOptimizationPreferences(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val design: ReaderTextDesign = ReaderTextDesign(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val personal: ReaderPersonalization = ReaderPersonalization(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val comfort: ReaderComfort = ReaderComfort(),
) {
    init {
        require(fontSize in 14..30)
        require(lineHeight.isFinite() && lineHeight in 1.4..2.4)
        require(pageWidth in 600..1350)
        require(fontWeight in setOf(400, 500, 700))
        require(letterSpacing.isFinite() && letterSpacing in -0.02..0.08)
    }
}

@Serializable
data class ReaderComicPreferences(
    val direction: ReaderComicDirection = ReaderComicDirection.LeftToRight,
    val spreadMode: ReaderComicSpreadMode = ReaderComicSpreadMode.Single,
    val pageTurnAnimation: ReaderPageTurnAnimation = ReaderPageTurnAnimation.Slide,
    val imageFit: ReaderComicImageFit = ReaderComicImageFit.Width,
    val imageVariant: ReaderComicImageVariant = ReaderComicImageVariant.Original,
    val zoom: Double = 1.0,
    val pageWidth: Int = 1350,
    val flow: ReaderReadingMode = ReaderReadingMode.Paged,
    val coverSingle: Boolean = false,
    val pageGap: Int = 0,
    val widePageMode: ReaderComicWidePageMode = ReaderComicWidePageMode.Whole,
    val trimMargins: Boolean = false,
    val verticalPaging: Boolean = false,
    val stripInset: Int = 0,
    val stripGap: Int = 0,
    val tapLayout: ReaderComicTapLayout = ReaderComicTapLayout.Edges,
    val turnSeconds: Int = 8,
    val scrollSpeed: Int = 36,
    val brightness: Int = 100,
    val contrast: Int = 100,
    val whiteBalance: Boolean = false,
    val sharpen: Boolean = false,
    val descreen: Boolean = false,
    val skipRead: Boolean = false,
    val skipDuplicates: Boolean = false,
    val flashOnTurn: Boolean = false,
) {
    init {
        require(zoom.isFinite() && zoom in 0.6..2.4)
        require(pageWidth in 600..1350)
        require(pageGap in setOf(0, 8, 16, 24))
        require(stripInset in 0..64)
        require(stripGap in 0..80)
        require(turnSeconds in 1..120)
        require(scrollSpeed in 5..300)
        require(brightness in 10..180)
        require(contrast in 20..220)
    }
}

@Serializable
data class ReaderPdfPreferences(
    val zoom: Double = 1.0,
    val pageWidth: Int = 1350,
    val fit: ReaderPdfFit = ReaderPdfFit.Page,
    val flow: ReaderPdfFlow = ReaderPdfFlow.Paged,
    val rotation: Int = 0,
    val cropMargins: ReaderPdfCropMargins = ReaderPdfCropMargins.Off,
    val cropLeft: Int = 5,
    val cropTop: Int = 5,
    val cropRight: Int = 5,
    val cropBottom: Int = 5,
    val lockHorizontal: Boolean = false,
    val paper: ReaderPdfPaper = ReaderPdfPaper.Auto,
    val preserveColors: Boolean = true,
    val turnSeconds: Int = 8,
    val scrollSpeed: Int = 36,
) {
    init {
        require(zoom.isFinite() && zoom in 0.6..5.0)
        require(pageWidth in 600..1350)
        require(rotation in setOf(0, 90, 180, 270))
        require(turnSeconds in 1..120)
        require(scrollSpeed in 5..300)
        require(cropLeft in 0..40 && cropTop in 0..40 && cropRight in 0..40 && cropBottom in 0..40)
    }
}

@Serializable
data class ReaderSpeechVoice(
    val id: String,
    val language: String,
) {
    init { require(id.isNotBlank() && language.isNotBlank()) }
}

@Serializable
data class ReaderSpeechPreferences(
    val speed: Double = 1.0,
    val voice: ReaderSpeechVoice? = null,
) {
    init { require(speed.isFinite() && speed > 0) }
}

@Serializable
data class ReaderPreferences(
    val schemaVersion: Int = SCHEMA_VERSION,
    val appearance: ReaderAppearancePreferences = ReaderAppearancePreferences(),
    val display: ReaderDisplayPreferences = ReaderDisplayPreferences(),
    val interaction: ReaderInteractionPreferences = ReaderInteractionPreferences(),
    val epub: ReaderEpubPreferences = ReaderEpubPreferences(),
    val comic: ReaderComicPreferences = ReaderComicPreferences(),
    val pdf: ReaderPdfPreferences = ReaderPdfPreferences(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val speech: ReaderSpeechPreferences = ReaderSpeechPreferences(),
) {
    init {
        require(schemaVersion == SCHEMA_VERSION) { "Unsupported reader preferences schema" }
    }

    companion object {
        const val SCHEMA_VERSION = 6
    }
}

/**
 * Renderer capabilities specific to fixed-layout comics.
 *
 * These flags describe actual native behavior, not merely whether a setting
 * exists in the shared settings catalog.  Defaults are false so a platform
 * cannot advertise a control before its renderer applies it.
 */
data class ReaderComicCapabilities(
    val supportsFlow: Boolean = false,
    val supportsSpread: Boolean = false,
    val supportsDirection: Boolean = false,
    val supportsCoverSingle: Boolean = false,
    val supportsPageGap: Boolean = false,
    val supportsZoom: Boolean = false,
    val supportsFit: Boolean = false,
    val supportsQuality: Boolean = false,
    val supportsAnimation: Boolean = false,
    val supportsPageWidth: Boolean = false,
)

/** Runtime availability for the complete Web Reader control surface on native EPUB. */
data class ReaderCapabilities(
    val canGoPrevious: Boolean,
    val canGoNext: Boolean,
    val hasTableOfContents: Boolean,
    val supportsBookmarks: Boolean,
    val supportsAnnotations: Boolean,
    val supportsTheme: Boolean,
    val supportsSystemTheme: Boolean,
    val supportsFontSize: Boolean,
    val supportsFontFamily: Boolean,
    val supportsFontWeight: Boolean,
    val supportsLineHeight: Boolean,
    val supportsPositiveLetterSpacing: Boolean,
    val supportsNegativeLetterSpacing: Boolean,
    val supportsPageMargins: Boolean,
    val supportsPageWidth: Boolean,
    val supportsReadingMode: Boolean,
    val supportsSpreadMode: Boolean,
    val supportsParagraphLayout: Boolean,
    val supportsProgressStyles: Boolean,
    val supportsClock: Boolean,
    val supportsKeepAwake: Boolean,
    val supportsSwipeToggle: Boolean,
    val supportsPageTurnAnimation: Boolean,
    val supportsSmartOptimization: Boolean,
    val supportsVolumeKeyPageTurn: Boolean,
    val supportsComicDirection: Boolean = false,
    val supportsComicCoverSingle: Boolean = false,
    val supportsComicPageGap: Boolean = false,
    val supportsPdfZoomPreference: Boolean = false,
    val supportsPdfFit: Boolean = false,
    val supportsPdfRotation: Boolean = false,
    val supportsPdfCropMargins: Boolean = false,
    val supportsPublisherStyles: Boolean = false,
    val supportsReadingProgression: Boolean = false,
    val supportsWritingMode: Boolean = false,
    val comic: ReaderComicCapabilities = ReaderComicCapabilities(),
) {
    fun canApplyPreferences(
        previous: ReaderPreferences, updated: ReaderPreferences, format: ReaderMorphology,
        ready: Boolean, unavailable: Set<ReaderControl>,
    ): Boolean {
        if (updated == ReaderStyleLibrary.resetForReader(previous, format)) return true
        val layout = if (format == ReaderMorphology.Comic) updated else previous
        return changedReaderControls(previous, updated).all { control ->
            // Text renders with swipe enabled. A device import may still update the stored comic/PDF value.
            if (control == ReaderControl.Swipe && format == ReaderMorphology.Reflowable && !supportsSwipeToggle) return@all true
            ReaderSettingsCatalog.resolveReaderControl(control, format, this, layout, ready, unavailable) ==
                ReaderControlAvailability.Available
        }
    }

    companion object {
        fun epub(supportsVolumeKeys: Boolean, supportsCustomFonts: Boolean = true) = ReaderCapabilities(
            canGoPrevious = true,
            canGoNext = true,
            hasTableOfContents = true,
            supportsBookmarks = true,
            supportsAnnotations = false,
            supportsTheme = true,
            supportsSystemTheme = true,
            supportsFontSize = true,
            supportsFontFamily = supportsCustomFonts,
            supportsFontWeight = true,
            supportsLineHeight = true,
            supportsPositiveLetterSpacing = true,
            supportsNegativeLetterSpacing = false,
            supportsPageMargins = true,
            supportsPageWidth = true,
            supportsReadingMode = true,
            supportsReadingProgression = true,
            supportsWritingMode = true,
            supportsSpreadMode = true,
            supportsParagraphLayout = true,
            supportsProgressStyles = true,
            supportsClock = true,
            supportsKeepAwake = true,
            supportsSwipeToggle = false,
            supportsPageTurnAnimation = true,
            supportsSmartOptimization = false,
            supportsVolumeKeyPageTurn = supportsVolumeKeys,
            supportsPublisherStyles = true,
        )

        val Epub: ReaderCapabilities = epub(supportsVolumeKeys = false)
    }
}
