package com.ermao.library.shared.modules.reader.domain

object ReaderComfortPolicy {
    fun zone(x: Double, y: Double): Int = band(y) * 3 + band(x)

    private fun band(fraction: Double) = when {
        fraction < 0.33 -> 0
        fraction > 0.67 -> 2
        else -> 1
    }

    internal fun exchange(action: String): String = when (action) {
        "previous" -> "next"
        "next" -> "previous"
        else -> action
    }

    internal fun logical(action: String, rtl: Boolean): String {
        val side = when (action) {
            "back" -> ReaderPhysicalHorizontalSide.Left
            "forward" -> ReaderPhysicalHorizontalSide.Right
            else -> return action
        }
        val direction = if (rtl) ReaderReadingProgression.RightToLeft else ReaderReadingProgression.LeftToRight
        return when (ReaderNavigationPolicy.physicalHorizontalPageTurn(side, direction)) {
            ReaderPageTurnDirection.Previous -> "previous"
            ReaderPageTurnDirection.Next -> "next"
        }
    }

    fun preset(name: String, bookLayout: String, vertical: Boolean, rtl: Boolean): List<String> {
        val layout = when (name) {
            "standard", "reversed", "" -> if (bookLayout != "edges") bookLayout else if (vertical) "vertical" else "horizontal"
            else -> name
        }
        return ReaderPreferenceFields.tapLayouts.getValue(layout).map {
            val action = logical(it, rtl)
            if (name == "reversed") exchange(action) else action
        }
    }

    fun formatKey(format: ReaderMorphology) = when (format) {
        ReaderMorphology.Reflowable -> "reflowable"
        ReaderMorphology.Comic -> "comic"
        ReaderMorphology.Pdf -> "pdf"
    }

    fun bindings(
        preferences: ReaderPreferences, format: ReaderMorphology, scrolling: Boolean? = null,
        capabilities: ReaderCapabilities? = null,
    ): ReaderBindings {
        val comic = format == ReaderMorphology.Comic
        val comfort = preferences.epub.comfort
        return ReaderBindings(
            format, ReaderBindingProfile(preferences.interaction.tapZones.wireValue, comfort.zones, comfort.keys),
            comfort.profiles[formatKey(format)] ?: ReaderBindingProfile(),
            if (comic) preferences.comic.tapLayout.wireValue else "edges",
            comic && preferences.comic.verticalPaging && !(scrolling ?: ReaderAutoRead.scrolls(preferences, format)),
            when (format) {
                ReaderMorphology.Comic -> capabilities?.comic?.supportsDirection != false &&
                    preferences.comic.direction == ReaderComicDirection.RightToLeft
                ReaderMorphology.Reflowable -> capabilities?.supportsReadingProgression != false &&
                    preferences.epub.readingProgression == ReaderReadingProgression.RightToLeft
                ReaderMorphology.Pdf -> false
            },
        )
    }

    fun update(
        preferences: ReaderPreferences, format: ReaderMorphology, common: Boolean, profile: ReaderBindingProfile,
    ): ReaderPreferences {
        val old = preferences.epub.comfort
        val key = formatKey(format)
        val comfort = when {
            common -> old.copy(zones = profile.zones, keys = profile.keys)
            profile == ReaderBindingProfile() -> old.copy(profiles = old.profiles - key)
            else -> old.copy(profiles = old.profiles + (key to profile))
        }
        return preferences.copy(
            interaction = if (common) preferences.interaction.copy(
                tapZones = ReaderTapZones.entries.first { it.wireValue == profile.preset },
            ) else preferences.interaction,
            epub = preferences.epub.copy(comfort = comfort),
        )
    }

    fun key(name: String, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean): String {
        if (name.isEmpty()) return ""
        return listOfNotNull(
            "Ctrl".takeIf { ctrl }, "Alt".takeIf { alt }, "Shift".takeIf { shift }, "Meta".takeIf { meta },
            when { name == " " -> "Space"; name.length == 1 -> name.lowercase(); else -> name },
        ).joinToString("+")
    }

    fun screen(width: Double): String = when {
        width < 640 -> "phone"
        width < 1024 -> "tablet"
        else -> "desktop"
    }
}

/** A resolved view is never serialized. Editors write only the selected profile. */
class ReaderBindings(
    val format: ReaderMorphology,
    val shared: ReaderBindingProfile,
    val local: ReaderBindingProfile,
    private val bookLayout: String,
    private val vertical: Boolean,
    val rtl: Boolean,
) {
    fun profile(common: Boolean): ReaderBindingProfile = if (common) shared else local

    private fun supported(action: String) =
        if (format == ReaderMorphology.Comic && action == "search") "menu" else action

    private fun resolve(profile: ReaderBindingProfile, base: List<String>? = null): List<String> {
        val preset = if (profile.preset.isEmpty() && base != null) base
            else ReaderComfortPolicy.preset(profile.preset, bookLayout, vertical, rtl)
        return preset.mapIndexed { index, fallback -> profile.zones.getOrNull(index).orEmpty().ifEmpty { fallback } }
    }

    fun grid(common: Boolean): List<String> {
        val inherited = resolve(shared)
        return if (common) inherited else resolve(local, inherited).map(::supported)
    }

    fun keys(common: Boolean): Map<String, String> =
        if (common) shared.keys else (shared.keys + local.keys).mapValues { supported(it.value) }

    fun defaultKeys(enabled: Boolean): Map<String, String> {
        if (!enabled) return emptyMap()
        val defaults = if (format == ReaderMorphology.Comic) ReaderPreferenceFields.pageTurnKeys + ReaderPreferenceFields.comicPageTurnKeys
            else ReaderPreferenceFields.pageTurnKeys
        return defaults.mapValues { (_, action) -> ReaderComfortPolicy.logical(action, rtl) }
    }

    fun shortcuts(enabled: Boolean) = defaultKeys(enabled) + keys(false)

    fun fallbackKey(name: String, common: Boolean, enabled: Boolean): String? {
        if (!common) shared.keys[name]?.let { return supported(it) }
        return defaultKeys(enabled)[name]
    }

    fun swap(common: Boolean): ReaderBindingProfile {
        val profile = profile(common)
        val inherited = if (common) null else resolve(shared)
        val preset = resolve(profile.restoreZones(), inherited)
        val zones = grid(common).mapIndexed { index, action ->
            if (action == "previous" || action == "next") {
                ReaderComfortPolicy.exchange(action).takeUnless { it == preset[index] }.orEmpty()
            } else profile.zones.getOrNull(index).orEmpty()
        }
        return profile.copy(zones = zones.takeIf { row -> row.any(String::isNotEmpty) }.orEmpty())
    }

    fun guidedGrid() = ReaderComfortPolicy.preset(shared.preset, bookLayout, false, rtl)

    private fun actionAt(grid: List<String>, x: Double, y: Double): String =
        if (x in 0.0..1.0 && y in 0.0..1.0) grid[ReaderComfortPolicy.zone(x, y)] else "menu"

    fun tap(x: Double, y: Double): String = actionAt(grid(false), x, y)
    fun guidedTap(x: Double, y: Double): String = actionAt(guidedGrid(), x, y)
}
