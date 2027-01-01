package com.ermao.library.shared.modules.reader.domain

import kotlinx.serialization.Serializable

private val assetId = Regex("[a-zA-Z0-9_-]+")
private val paperStyles = setOf("none", "paper", "linen", "grid", "lines", "dots", "mist", "dusk", "aurora")
private val rgb = Regex("#[0-9a-fA-F]{6}")

@Serializable
data class ReaderLocalFont(val id: String, val name: String) {
    init { require(id.matches(assetId) && name.isNotBlank()) }
}

@Serializable
data class ReaderCustomTheme(
    val id: String,
    val name: String,
    val base: ReaderTheme,
    val background: String,
    val color: String,
    val link: String,
    val texture: String,
    val backgroundId: String,
    val panel: String = "",
    val panelText: String = "",
    val accent: String = "",
) {
    init {
        require(id.matches(assetId) && name.isNotBlank())
        require(listOf(background, color, link).all { it.matches(rgb) })
        require(listOf(panel, panelText, accent).all { it.isEmpty() || it.matches(rgb) })
        require(texture in paperStyles)
        require(backgroundId.isEmpty() || backgroundId.matches(assetId))
    }
}

/** Preferences store references only. A missing file never clears its selection. */
@Serializable
data class ReaderPersonalization(
    val chineseFont: String = "",
    val latinFont: String = "",
    val fonts: List<ReaderLocalFont> = emptyList(),
    val themes: List<ReaderCustomTheme> = emptyList(),
    val day: String = "day",
    val night: String = "night",
    val paper: String = "theme",
    val paperImage: String = "",
) {
    init {
        require(paper == "theme" || paper in paperStyles || (paper == "image" && paperImage.isNotEmpty()))
        require(listOf(chineseFont, latinFont, day, night, paperImage).all { it.isEmpty() || it.matches(assetId) })
        require(fonts.distinctBy { it.id }.size == fonts.size && themes.distinctBy { it.id }.size == themes.size)
    }
}

object ReaderStyleLibrary {
    fun reset(preferences: ReaderPreferences): ReaderPreferences {
        val library = preferences.epub.personal
        return withPersonal(resetReaderPreferences(), ReaderPersonalization(fonts = library.fonts, themes = library.themes))
    }

    /** Reset shared controls and the active reader, keeping other formats and the asset library. */
    fun resetForReader(preferences: ReaderPreferences, morphology: ReaderMorphology): ReaderPreferences {
        val defaults = reset(preferences)
        val timing = preferences.epub.comfort
        val retained = timing.profiles - ReaderComfortPolicy.formatKey(morphology)
        val text = morphology == ReaderMorphology.Reflowable
        val epub = if (text) defaults.epub else preferences.epub
        val comfort = if (text) defaults.epub.comfort else ReaderComfort(turnSeconds = timing.turnSeconds, scrollSpeed = timing.scrollSpeed)
        return defaults.copy(
            epub = epub.copy(comfort = comfort.copy(profiles = retained)),
            comic = if (morphology == ReaderMorphology.Comic) defaults.comic else preferences.comic,
            pdf = if (morphology == ReaderMorphology.Pdf) defaults.pdf else preferences.pdf,
            speech = if (morphology == ReaderMorphology.Comic) preferences.speech else defaults.speech,
        )
    }

    /** Layout units are the platform's logical pixels. Zero follows the navigator. */
    fun lineMeasure(available: Double, fontSize: Int, characters: Int, doubleColumn: Boolean, gap: Int): Double {
        if (characters <= 0) return available
        val column = characters.toDouble() * fontSize
        return minOf(available, if (doubleColumn) column * 2 + gap else column)
    }

    private fun dark(theme: ReaderTheme) = theme == ReaderTheme.Night || theme == ReaderTheme.Black

    fun remembered(personal: ReaderPersonalization, dark: Boolean): ReaderTheme {
        val id = if (dark) personal.night else personal.day
        return personal.themes.find { it.id == id }?.base ?: ReaderTheme.entries.find { it.wireValue == id }
            ?: if (dark) ReaderTheme.Night else ReaderTheme.Day
    }

    fun theme(preferences: ReaderPreferences, systemDark: Boolean): ReaderTheme =
        if (preferences.appearance.themeMode == ReaderThemeMode.System) remembered(preferences.epub.personal, systemDark)
        else preferences.appearance.theme

    fun active(personal: ReaderPersonalization, theme: ReaderTheme): ReaderCustomTheme? {
        val id = if (dark(theme)) personal.night else personal.day
        return personal.themes.find { it.id == id && it.base == theme }
    }

    fun texture(personal: ReaderPersonalization, theme: ReaderCustomTheme?): String =
        if (personal.paper == "theme") theme?.texture ?: "none" else personal.paper

    fun paperImage(personal: ReaderPersonalization, theme: ReaderCustomTheme?): String = when (personal.paper) {
        "theme" -> theme?.backgroundId.orEmpty()
        "image" -> personal.paperImage
        else -> ""
    }

    fun withPaper(preferences: ReaderPreferences, paper: String, image: String): ReaderPreferences =
        withPersonal(preferences, preferences.epub.personal.copy(paper = paper, paperImage = image))

    private fun withPersonal(p: ReaderPreferences, personal: ReaderPersonalization) =
        p.copy(epub = p.epub.copy(personal = personal))

    fun selectTheme(preferences: ReaderPreferences, id: String): ReaderPreferences {
        val personal = preferences.epub.personal
        val theme = personal.themes.find { it.id == id }?.base ?: ReaderTheme.entries.firstOrNull { it.wireValue == id }
            ?: return preferences
        return withPersonal(preferences, if (dark(theme)) personal.copy(night = id) else personal.copy(day = id))
            .copy(appearance = preferences.appearance.copy(themeMode = ReaderThemeMode.Manual, theme = theme))
    }

    fun saveTheme(preferences: ReaderPreferences, theme: ReaderCustomTheme): ReaderPreferences {
        val personal = preferences.epub.personal
        val themes = personal.themes.filterNot { it.id == theme.id } + theme
        val updated = personal.copy(
            themes = themes,
            day = if (personal.day == theme.id && dark(theme.base)) "day" else personal.day,
            night = if (personal.night == theme.id && !dark(theme.base)) "night" else personal.night,
        )
        return selectTheme(withPersonal(preferences, updated), theme.id)
    }

    fun deleteTheme(preferences: ReaderPreferences, id: String): ReaderPreferences {
        val personal = preferences.epub.personal
        val theme = personal.themes.find { it.id == id } ?: return preferences
        return withPersonal(preferences, personal.copy(
            themes = personal.themes.filterNot { it.id == id },
            day = if (personal.day == id) theme.base.wireValue else personal.day,
            night = if (personal.night == id) theme.base.wireValue else personal.night,
        ))
    }

    fun saveFont(preferences: ReaderPreferences, font: ReaderLocalFont): ReaderPreferences {
        val personal = preferences.epub.personal
        return withPersonal(preferences, personal.copy(fonts = personal.fonts.filterNot { it.id == font.id } + font))
    }

    fun selectFont(preferences: ReaderPreferences, id: String, latin: Boolean): ReaderPreferences {
        val personal = preferences.epub.personal
        return withPersonal(preferences, if (latin) personal.copy(latinFont = id) else personal.copy(chineseFont = id))
    }

    fun deleteFont(preferences: ReaderPreferences, id: String): ReaderPreferences {
        val personal = preferences.epub.personal
        return withPersonal(preferences, personal.copy(
            fonts = personal.fonts.filterNot { it.id == id },
            chineseFont = personal.chineseFont.takeUnless { it == id }.orEmpty(),
            latinFont = personal.latinFont.takeUnless { it == id }.orEmpty(),
        ))
    }
}
