package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderPreferencesTest {
    @Test
    fun firstTapEditInheritsTheBooksLayoutAndMergesOtherPendingCells() {
        val defaults = ReaderPreferences()
        val comic = ReaderMorphology.Comic
        val original = defaults.copy(comic = defaults.comic.copy(tapLayout = ReaderComicTapLayout.Left))
        val base = ReaderComfortPolicy.bindings(original, comic)
        fun editing(index: Int, value: String) =
            ReaderComfortPolicy.update(original, comic, false, base.local.withZone(index, value))
        val first = editing(0, "appearance")
        val other = editing(1, "none")
        val merged = mergeReaderPreferenceChanges(original, first, other)
        val saved = ReaderPreferencesJson.decode(ReaderPreferencesJson.encode(merged))
        val resolved = ReaderComfortPolicy.bindings(saved, comic)
        assertEquals(listOf("appearance", "none") + base.grid(false).drop(2), resolved.grid(false))
        assertEquals("next", resolved.tap(0.1, 0.5))
        assertEquals("next", resolved.guidedTap(0.1, 0.1))
        assertEquals(listOf("appearance", "none") + List(7) { "" }, resolved.local.zones)
        assertEquals("previous", ReaderComfortPolicy.bindings(saved, ReaderMorphology.Pdf).tap(0.1, 0.1))
        val cleared = ReaderComfortPolicy.update(saved, comic, false, resolved.local.withZone(0, ""))
        assertEquals("next", ReaderComfortPolicy.bindings(cleared, comic).tap(0.1, 0.1))
        assertTrue(ReaderComfortPolicy.update(saved, comic, false, resolved.local.restoreZones()).epub.comfort.profiles.isEmpty())
    }

    @Test
    fun legacyZonesAndReversedLayoutRemainIndependentOfFormatOverrides() {
        val raw = """{"schemaVersion":6,"interaction":{"tapZones":"reversed","keyboardPageTurn":false},
            "epub":{"comfort":{"zones":["none","menu","search","next","menu","previous","contents","auto","bookmark"],
            "keys":{"PageUp":"search","wheelDown":"next"}}}}"""
        val saved = ReaderPreferencesJson.decode(raw)
        val text = ReaderComfortPolicy.bindings(saved, ReaderMorphology.Reflowable)
        assertEquals(saved.epub.comfort.zones, text.grid(false))
        val comic = ReaderComfortPolicy.bindings(saved, ReaderMorphology.Comic)
        assertEquals("menu", comic.tap(0.9, 0.1))
        assertEquals("menu", comic.shortcuts(false)["PageUp"])
        assertEquals("next", comic.shortcuts(false)["wheelDown"])
        assertFalse("PageDown" in comic.shortcuts(false))
        assertEquals("next", comic.shortcuts(true)["PageDown"])
        assertEquals("first", comic.shortcuts(true)["Home"])
        assertEquals("last", comic.shortcuts(true)["End"])
        assertFalse("End" in comic.shortcuts(false))
        assertEquals("menu", comic.fallbackKey("PageUp", common = false, enabled = false))
        val swapped = ReaderComfortPolicy.update(saved, ReaderMorphology.Comic, false, comic.swap(false))
        val result = ReaderComfortPolicy.bindings(swapped, ReaderMorphology.Comic)
        assertEquals(listOf("none", "menu", "menu", "previous", "menu", "next", "contents", "auto", "bookmark"), result.grid(false))
        assertEquals(text.grid(false), ReaderComfortPolicy.bindings(swapped, ReaderMorphology.Reflowable).grid(false))
        val preset = ReaderComfortPolicy.update(saved, ReaderMorphology.Comic, true, comic.shared.restoreZones())
        assertEquals("next", ReaderComfortPolicy.bindings(preset, ReaderMorphology.Comic).tap(0.1, 0.5))
        assertEquals(swapped.epub.comfort.profiles, ReaderStyleLibrary.resetForReader(swapped, ReaderMorphology.Pdf).epub.comfort.profiles)
    }

    @Test
    fun autoReadTemporarilyProjectsOnlyTheActiveLayout() {
        val defaults = ReaderPreferences()
        for (format in ReaderMorphology.entries) {
            val saved = ReaderAutoRead.timing(defaults, format, 17, 42)
            val automatic = ReaderAutoRead.render(saved, format, true)
            assertFalse(ReaderAutoRead.scrolls(saved, format))
            assertTrue(ReaderAutoRead.scrolls(automatic, format))
            assertEquals(saved, ReaderAutoRead.render(automatic, format, false))
            assertEquals(saved, ReaderPreferencesJson.decode(ReaderPreferencesJson.encode(saved)))
        }
        val vertical = defaults.copy(epub = defaults.epub.copy(writingMode = ReaderWritingMode.Vertical))
        assertEquals(ReaderReadingMode.ContinuousScroll,
            ReaderAutoRead.render(vertical, ReaderMorphology.Reflowable, false).epub.flow)
        assertEquals(ReaderReadingMode.Paged, vertical.epub.flow)
    }

    @Test
    fun selectingAPresetKeepsCustomMarginsAndFitClearsPdfMagnification() {
        val defaults = ReaderPreferences()
        fun row(id: String) = ReaderSettingsCatalog.settings.single { it.id == id }
        val separate = row("marginTop").change(row("pageMargin").change(defaults, "custom"), "37")
        val uniform = row("pageMargin").change(separate, row("pageMargin").value(defaults))
        assertFalse(row("marginTop").inPanel(uniform))
        assertEquals(separate, row("pageMargin").change(uniform, "custom"))
        val zoomed = defaults.copy(pdf = defaults.pdf.copy(zoom = 2.0))
        for (fit in row("pdfFit").options) assertEquals(1.0, row("pdfFit").change(zoomed, fit.value).pdf.zoom)
    }

    @Test
    fun controlsThatPreviouslyOwnedWakeLockKeepTheDeviceOverride() {
        val archived = """{"screens":{"phone":{"values":{"interaction.keepScreenAwake":true},"independent":["controls"]}}}"""
        val layers = ReaderPreferenceLayers(ReaderPreferences(), archived, "book", "phone")
        assertTrue("screen" in layers.independent)
        layers.independentGroup("controls", false)
        assertTrue(layers.effective.interaction.keepScreenAwake)
        layers.independentGroup("screen", false)
        assertEquals(ReaderPreferences().interaction.keepScreenAwake, layers.effective.interaction.keepScreenAwake)
    }

    @Test
    fun comicDoubleTapIsOptInAndKeepsLegacyGuideSelections() {
        val setting = ReaderSettingsCatalog.settings.single { it.id == "comicDoubleTap" }
        assertEquals(listOf(ReaderMorphology.Comic), setting.formats)
        assertEquals(ComicDoubleTapAction.entries.map { it.wireValue }, setting.options.map { it.value })
        assertEquals(ComicDoubleTapAction.Off, ComicDoubleTapAction.fromStored(null, false))
        assertEquals(ComicDoubleTapAction.Guide, ComicDoubleTapAction.fromStored(null, true))
        assertEquals(ComicDoubleTapAction.Off, ComicDoubleTapAction.fromStored("invalid", true))
        for (action in ComicDoubleTapAction.entries) {
            assertEquals(action, ComicDoubleTapAction.fromStored(action.wireValue, true))
        }
    }

    @Test
    fun sharedActionsAndResetsRespectReaderScope() {
        for (id in listOf("brightness", "showTitle", "showChapter", "inputBindings", "autoRead")) {
            val row = ReaderSettingsCatalog.settings.single { it.id == id }
            assertEquals(ReaderMorphology.entries.toSet(), row.formats.toSet())
            assertEquals(null, row.control)
            assertFalse("textLayout" in row.availabilityRules)
        }
        assertEquals(setOf("theme", "controls", "status", "screen"), ReaderPreferenceFields.commonDeviceCategories.keys)
        val start = ReaderPreferences()
        val edited = start.copy(
            epub = start.epub.copy(fontSize = 26, comfort = start.epub.comfort.copy(
                turnSeconds = 19, scrollSpeed = 47, showTitle = true, keys = mapOf("j" to "contents"),
            )),
            pdf = start.pdf.copy(rotation = 90), comic = start.comic.copy(zoom = 1.5),
        )
        val saved = ReaderPreferencesJson.decode(ReaderPreferencesJson.encode(edited))
        assertEquals(edited, saved)
        val pdf = ReaderStyleLibrary.resetForReader(saved, ReaderMorphology.Pdf)
        assertEquals(start.pdf, pdf.pdf)
        assertEquals(edited.comic, pdf.comic)
        assertEquals(26, pdf.epub.fontSize)
        assertEquals(19, pdf.epub.comfort.turnSeconds)
        assertFalse(pdf.epub.comfort.showTitle)
        assertTrue(pdf.epub.comfort.keys.isEmpty())
        val text = ReaderStyleLibrary.resetForReader(saved, ReaderMorphology.Reflowable)
        assertEquals(start.epub, text.epub)
        assertEquals(edited.pdf, text.pdf)
        assertEquals(edited.comic, text.comic)
    }

    @Test
    fun readerSheetsKeepQuickControlsAndDirectActionsOnTheParent() {
        val rows = ReaderSettingsCatalog.androidSettings
        assertEquals(listOf("brightness", "fontSize", "theme"), rows.filter { it.section == "top" }.map { it.id })
        assertEquals(listOf("inputBindings", "comicDoubleTap", "swipePageTurn", "volumeKeyPageTurn"),
            rows.filter { it.sheet == "turning" }.map { it.id })
        assertEquals(listOf("autoRead"), rows.filter { it.section == "automatic" && it.inPanel(ReaderPreferences()) }.map { it.id })
        for (id in listOf("epubAnimation", "comicAnimation", "textWritingMode", "textReadingProgression")) {
            assertEquals("layout", rows.single { it.id == id }.sheet)
        }
        for (id in listOf("fontSize", "lineHeight", "paragraphIndent", "paragraphSpacing")) {
            val control = rows.single { it.id == id }
            assertTrue(control.step > 0 && control.options.isNotEmpty())
        }
        assertEquals("", rows.single { it.id == "eInk" }.sheet)
        val advanced = ReaderSettingsCatalog.androidSections.filter { it.advanced }.map { it.id }
        assertEquals(setOf("advanced"), rows.filter { it.section in advanced }.map { it.sheet }.toSet())
        val androidOnly = rows.filter { it.id in setOf("eInk", "comicFlashOnTurn") }
        assertEquals(2, androidOnly.size)
        assertEquals(ReaderSettingsCatalog.settings, rows - androidOnly.toSet())
    }

    @Test
    fun pdfAutomaticReadingDoesNotAlterComicSpeedsOrDiscardConcurrentViewEdits() {
        val base = ReaderPreferencesJson.decode("""{"schemaVersion":6}""")
        val changed = base.copy(pdf = base.pdf.copy(turnSeconds = 23, scrollSpeed = 67))
        val result = mergeReaderPreferenceChanges(base, changed, base.copy(pdf = base.pdf.copy(rotation = 90)))
        assertEquals(23, result.pdf.turnSeconds)
        assertEquals(67, result.pdf.scrollSpeed)
        assertEquals(90, result.pdf.rotation)
        assertEquals(base.comic, result.comic)
        assertEquals(result, ReaderPreferencesJson.decode(ReaderPreferencesJson.encode(result)))
    }

    @Test
    fun comicLayoutsArePerOrientationWhileOverridesArePerBookAndPairingIsPerVolume() {
        val defaults = ReaderPreferences()
        val first = ComicBookPreferences("first", "rtl", true)
        val second = ComicBookPreferences("second", "ltr", true)
        val offline = ComicBookPreferences("first", null, false)
        val declared = first.rememberDeclaration(null)
        assertTrue(offline.followsDeviceDirection(null))
        assertFalse(first.followsDeviceDirection(null))
        assertFalse(offline.followsDeviceDirection(declared))
        offline.startAtLine(0.42)
        val resumed = offline.read(defaults, declared, false)
        assertEquals(ReaderReadingMode.ContinuousScroll, resumed.comic.flow)
        val paged = offline.update(defaults, declared, false, resumed.copy(comic = resumed.comic.copy(flow = ReaderReadingMode.Paged)))
        assertEquals(ReaderReadingMode.Paged, offline.read(defaults, paged, true).comic.flow)
        offline.startAtLine(0.0)
        val initial = first.read(defaults, declared, false)
        assertEquals(ReaderComicDirection.RightToLeft, initial.comic.direction)
        assertEquals(initial, offline.read(defaults, declared, false))
        val edited = initial.copy(comic = initial.comic.copy(
            spreadMode = ReaderComicSpreadMode.Double,
            imageFit = ReaderComicImageFit.Contain,
            widePageMode = ReaderComicWidePageMode.RightFirst,
            trimMargins = true,
        ))
        val landscape = first.update(defaults, declared, true, edited)
        assertEquals(edited, first.read(defaults, landscape, true))
        val portrait = first.read(defaults, landscape, false)
        assertEquals(defaults.comic.spreadMode, portrait.comic.spreadMode)
        assertEquals(defaults.comic.imageFit, portrait.comic.imageFit)
        assertTrue(portrait.comic.trimMargins)
        assertEquals(ReaderComicDirection.LeftToRight, second.read(defaults, landscape, true).comic.direction)
        val manual = first.update(defaults, landscape, false, portrait.copy(
            comic = portrait.comic.copy(direction = ReaderComicDirection.LeftToRight),
        ))
        val corrected = first.toggleSingle(manual, 14)
        val unmarked = ComicBookPreferences("other", null, true)
        assertTrue(unmarked.followsDeviceDirection(landscape))
        assertFalse(unmarked.followsDeviceDirection(corrected))
        assertEquals(listOf(14), first.singlePages(corrected))
        assertEquals(emptyList(), second.singlePages(corrected))
        assertEquals(emptyList(), first.singlePages(first.toggleSingle(corrected, 14)))
        assertEquals(ReaderComicDirection.LeftToRight, offline.read(defaults, corrected, true).comic.direction)
        val reset = first.resetRecord(corrected)
        assertEquals(initial, offline.read(defaults, reset, true))
        assertEquals(emptyList(), first.singlePages(reset))
        assertEquals(defaults, first.devicePreferences(defaults, edited))
        assertEquals(defaults, offline.read(defaults, ComicBookPreferences("first", null, true).rememberDeclaration(reset), true))
    }

    @Test
    fun speechIsOptionalSharedAndMergedWithoutLosingOtherEdits() {
        val sections = ReaderSettingsCatalog.androidSections.map { it.id }
        val index = sections.indexOf("layout")
        val expected = listOf("layout", "turning", "interface", "screen", "automatic", "speech", "optimization")
        assertEquals(expected, sections.subList(index, index + expected.size))
        assertEquals(sections, ReaderSettingsCatalog.sections.map { it.id })
        assertEquals(ReaderSettingsCatalog.androidSettings.filter { it.section == "speech" },
            ReaderSettingsCatalog.settings.filter { it.section == "speech" })
        val settings = ReaderSettingsCatalog.androidSettings.filter { it.section == "speech" }
        assertEquals(listOf("speechSpeed", "speechVoice"), settings.map { it.id })
        assertTrue(settings.all { it.formats == listOf(ReaderMorphology.Reflowable, ReaderMorphology.Pdf) })
        val base = ReaderPreferencesJson.decode("""{"schemaVersion":6}""")
        assertFalse("speech" in ReaderPreferencesJson.encode(base))
        val voice = ReaderSpeechVoice("zh", "zh-Hant")
        val changed = mergeReaderPreferenceChanges(
            base, settings.first().change(base, "1.25"), base.copy(speech = base.speech.copy(voice = voice)),
        )
        assertEquals(ReaderSpeechPreferences(1.25, voice), changed.speech)
        assertEquals(changed, ReaderPreferencesJson.decode(ReaderPreferencesJson.encode(changed)))
        assertEquals(base, ReaderStyleLibrary.resetForReader(changed, ReaderMorphology.Pdf))
    }

    @Test
    fun androidEInkIsAnOptionalOverlayOnTheExistingV6Record() {
        val setting = ReaderSettingsCatalog.androidSettings.single { it.id == "eInk" }
        assertFalse(ReaderSettingsCatalog.settings.any { it.id == setting.id })
        val defaults = ReaderPreferences()
        val original = defaults.copy(appearance = defaults.appearance.copy(theme = ReaderTheme.Black))
        val oldRecord = ReaderPreferencesJson.encode(original)
        assertFalse(oldRecord.contains("eInk"))
        assertFalse(ReaderPreferencesJson.decode(oldRecord).appearance.eInk)
        val enabled = setting.change(original, "true")
        assertEquals(setOf(ReaderControl.Theme), changedReaderControls(original, enabled))
        val reopened = ReaderPreferencesJson.decode(ReaderPreferencesJson.encode(enabled))
        assertTrue(reopened.appearance.eInk)
        assertEquals(original, setting.change(reopened, "false"))
        val resized = original.copy(epub = original.epub.copy(fontSize = 22))
        assertEquals(setting.change(resized, "true"), mergeReaderPreferenceChanges(original, enabled, resized))
        assertEquals(setting.change(resized, "true"), mergeReaderPreferenceChanges(original, resized, enabled))
        assertEquals(defaults, ReaderStyleLibrary.resetForReader(enabled, ReaderMorphology.Reflowable))
    }

    @Test
    fun systemAppearanceDoesNotReplaceManualBlack() {
        val manual = ReaderPreferences().appearance.copy(theme = ReaderTheme.Black)
        val system = manual.copy(themeMode = ReaderThemeMode.System)
        assertEquals(ReaderTheme.Night, system.resolvedTheme(systemDark = true))
        assertEquals(ReaderTheme.Day, system.resolvedTheme(systemDark = false))
        assertEquals(ReaderTheme.Black, system.copy(themeMode = ReaderThemeMode.Manual).resolvedTheme(false))
    }

    @Test
    fun readingModeSurvivesReopeningV6PreferencesInBothDirections() {
        val setting = ReaderSettingsCatalog.settings.single { it.id == "textFlow" }
        var current = ReaderPreferences()
        for (value in listOf("scrolled", "paginated")) {
            val edited = setting.change(current, value)
            current = ReaderPreferencesJson.decode(ReaderPreferencesJson.encode(edited))
            assertEquals(value, setting.value(current))
            assertEquals(ReaderReadingMode.Paged, current.comic.flow)
        }
    }

    @Test
    fun queuedChangesKeepLatestValuesFromOtherControls() {
        val base = ReaderPreferences()
        val first = base.copy(epub = base.epub.copy(fontSize = 24))
        val second = base.copy(epub = base.epub.copy(lineHeight = 2.2))
        val merged = mergeReaderPreferenceChanges(base, second, first)
        assertEquals(24, merged.epub.fontSize)
        assertEquals(2.2, merged.epub.lineHeight)
        val last = base.copy(epub = base.epub.copy(fontSize = 30))
        assertEquals(30, mergeReaderPreferenceChanges(base, last, merged).epub.fontSize)
    }

    @Test
    fun controlsDistinguishUnsupportedInapplicableAndContextualLimits() {
        val preferences = ReaderPreferences()
        val reflow = readerPlatformCapabilities(
            ReaderMorphology.Reflowable,
            volumeKeys = false,
            pdfZoom = false,
            pdfFit = false,
        )
        fun state(control: ReaderControl, current: ReaderPreferences = preferences, ready: Boolean = true) =
            ReaderSettingsCatalog.resolveReaderControl(
                control,
                ReaderMorphology.Reflowable,
                reflow,
                current,
                ready,
            )
        assertEquals(ReaderControlAvailability.Available, state(ReaderControl.FontFamily))
        assertEquals(ReaderControlAvailability.NotImplemented, state(ReaderControl.VolumeKeys))
        assertEquals(ReaderControlAvailability.Available, state(ReaderControl.NegativeLetterSpacing))
        assertEquals(ReaderControlAvailability.Available, state(ReaderControl.DeduplicateIndent))
        assertEquals(ReaderControlAvailability.NotImplemented, ReaderSettingsCatalog.resolveReaderControl(
            ReaderControl.NegativeLetterSpacing, ReaderMorphology.Reflowable,
            reflow.copy(supportsNegativeLetterSpacing = false), preferences, true,
        ))
        assertEquals(ReaderControlAvailability.NotApplicable, state(ReaderControl.PdfFit))
        assertEquals(ReaderControlAvailability.TemporarilyUnavailable, state(ReaderControl.FontSize, ready = false))
        val scrolling = preferences.copy(epub = preferences.epub.copy(flow = ReaderReadingMode.ContinuousScroll))
        assertEquals(ReaderControlAvailability.TemporarilyUnavailable, state(ReaderControl.Spread, scrolling))
        assertEquals(ReaderControlAvailability.TemporarilyUnavailable, ReaderSettingsCatalog.resolveReaderControl(
            ReaderControl.ParagraphIndent, ReaderMorphology.Reflowable, reflow, preferences, true,
            setOf(ReaderControl.ParagraphIndent),
        ))
    }

    @Test
    fun settingStateOwnsAvailabilityReasonAndWebPrecedence() {
        val preferences = ReaderPreferences()
        val capabilities = readerPlatformCapabilities(
            ReaderMorphology.Reflowable,
            volumeKeys = false,
            pdfZoom = false,
            pdfFit = false,
        )
        val volumeKeys = ReaderSettingsCatalog.settings.first { it.id == "volumeKeyPageTurn" }
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.TemporarilyUnavailable, "engineNotReady"),
            ReaderSettingsCatalog.resolveReaderSetting(
                volumeKeys,
                ReaderMorphology.Reflowable,
                capabilities,
                preferences,
                ready = false,
            ),
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.TemporarilyUnavailable, "publicationConstraint"),
            ReaderSettingsCatalog.resolveReaderSetting(
                volumeKeys,
                ReaderMorphology.Reflowable,
                capabilities,
                preferences,
                ready = true,
                nativeUnavailable = setOf(ReaderControl.VolumeKeys),
            ),
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.NotImplemented, "notImplemented"),
            ReaderSettingsCatalog.resolveReaderSetting(
                volumeKeys,
                ReaderMorphology.Reflowable,
                capabilities,
                preferences,
                ready = true,
            ),
        )

        val vertical = preferences.copy(epub = preferences.epub.copy(writingMode = ReaderWritingMode.Vertical))
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.TemporarilyUnavailable, "verticalWritingMode"),
            ReaderSettingsCatalog.resolveReaderSetting(
                ReaderSettingsCatalog.settings.first { it.id == "textFlow" },
                ReaderMorphology.Reflowable,
                capabilities,
                vertical,
                ready = true,
            ),
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.TemporarilyUnavailable, "narrowViewport"),
            ReaderSettingsCatalog.resolveReaderSetting(
                ReaderSettingsCatalog.settings.first { it.id == "textPageWidth" },
                ReaderMorphology.Reflowable,
                capabilities,
                preferences,
                ready = true,
                wideViewport = false,
            ),
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.NotApplicable),
            ReaderSettingsCatalog.resolveReaderSetting(
                ReaderSettingsCatalog.settings.first { it.id == "comicSpread" },
                ReaderMorphology.Reflowable,
                capabilities,
                preferences,
                ready = false,
            ),
        )

        val pdfCapabilities = readerPlatformCapabilities(
            ReaderMorphology.Pdf,
            volumeKeys = false,
            pdfZoom = true,
            pdfFit = false,
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.NotImplemented, "zoomUnavailable"),
            ReaderSettingsCatalog.resolveReaderSetting(
                ReaderSettingsCatalog.settings.first { it.id == "pdfZoom" },
                ReaderMorphology.Pdf,
                pdfCapabilities,
                preferences,
                ready = true,
                canZoom = false,
            ),
        )
    }

    @Test
    fun swipeCapabilityStatesRemainDistinctForAndroidPresentation() {
        val preferences = ReaderPreferences()
        val swipe = ReaderSettingsCatalog.settings.first { it.id == "swipePageTurn" }
        val fixedCapabilities = ReaderCapabilities.epub(supportsVolumeKeys = true)

        val imported = preferences.copy(interaction = preferences.interaction.copy(swipePageTurn = false))
        assertTrue(fixedCapabilities.canApplyPreferences(preferences, imported, ReaderMorphology.Reflowable, true, emptySet()))
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.NotImplemented, "fixedTextSwipe"),
            ReaderSettingsCatalog.resolveReaderSetting(
                swipe,
                ReaderMorphology.Reflowable,
                fixedCapabilities,
                preferences,
                ready = true,
            ),
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.Available),
            ReaderSettingsCatalog.resolveReaderSetting(
                swipe,
                ReaderMorphology.Reflowable,
                fixedCapabilities.copy(supportsSwipeToggle = true),
                preferences,
                ready = true,
            ),
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.TemporarilyUnavailable, "engineNotReady"),
            ReaderSettingsCatalog.resolveReaderSetting(
                swipe,
                ReaderMorphology.Reflowable,
                fixedCapabilities,
                preferences,
                ready = false,
            ),
        )
        assertEquals(
            ReaderSettingState(ReaderControlAvailability.TemporarilyUnavailable, "publicationConstraint"),
            ReaderSettingsCatalog.resolveReaderSetting(
                swipe,
                ReaderMorphology.Reflowable,
                fixedCapabilities,
                preferences,
                ready = true,
                nativeUnavailable = setOf(ReaderControl.Swipe),
            ),
        )
    }

    @Test
    fun readerResetIsScopedAndFullLibraryResetPreservesImportedAssets() {
        val defaults = resetReaderPreferences()
        assertEquals(ReaderPreferences(), defaults)
        val changed = ReaderPreferences(epub = ReaderEpubPreferences(fontSize = 24), comic = ReaderComicPreferences(pageGap = 16), pdf = ReaderPdfPreferences(rotation = 90))
        assertEquals(changed.copy(epub = defaults.epub), ReaderStyleLibrary.resetForReader(changed, ReaderMorphology.Reflowable))
        assertEquals(changed.copy(comic = defaults.comic), ReaderStyleLibrary.resetForReader(changed, ReaderMorphology.Comic))
        assertEquals(changed.copy(pdf = defaults.pdf), ReaderStyleLibrary.resetForReader(changed, ReaderMorphology.Pdf))
        assertEquals(defaults, ReaderStyleLibrary.reset(changed))
        val font = ReaderLocalFont("test", "Local font")
        val theme = ReaderCustomTheme("paper", "Paper", ReaderTheme.Day, "#fffaf5", "#332211", "#002244", "paper", "image")
        val imported = ReaderStyleLibrary.selectFont(
            ReaderStyleLibrary.saveFont(ReaderStyleLibrary.saveTheme(changed, theme), font), font.id, latin = false,
        )
        val library = defaults.epub.personal.copy(fonts = listOf(font), themes = listOf(theme))
        assertEquals(defaults.copy(epub = defaults.epub.copy(personal = library)), ReaderStyleLibrary.reset(imported))
    }

    @Test
    fun defaultsMatchReaderContract() {
        val preferences = ReaderPreferences()

        assertEquals(6, preferences.schemaVersion)
        assertEquals(ReaderTheme.Warm, preferences.appearance.theme)
        assertEquals(ReaderThemeMode.Manual, preferences.appearance.themeMode)
        assertEquals(18, preferences.epub.fontSize)
        assertEquals(1.9, preferences.epub.lineHeight)
        assertEquals(ReaderFontFamily.Pingfang, preferences.epub.fontFamily)
        assertEquals(ReaderSpreadMode.Single, preferences.epub.spreadMode)
        assertEquals(ReaderReadingMode.Paged, preferences.epub.flow)
        assertEquals(ReaderReadingProgression.LeftToRight, preferences.epub.readingProgression)
        assertEquals(ReaderWritingMode.Horizontal, preferences.epub.writingMode)
        assertEquals(ReaderComicDirection.LeftToRight, preferences.comic.direction)
        assertEquals(ReaderReadingMode.Paged, preferences.comic.flow)
        assertEquals(ReaderComicSpreadMode.Single, preferences.comic.spreadMode)
        assertEquals(ReaderComicImageVariant.Original, preferences.comic.imageVariant)
        assertEquals(1.0, preferences.pdf.zoom)
        assertEquals(ReaderPdfFit.Page, preferences.pdf.fit)
        assertEquals(ReaderPdfFlow.Paged, preferences.pdf.flow)
        assertEquals(0, preferences.pdf.rotation)
        assertEquals(ReaderPdfCropMargins.Off, preferences.pdf.cropMargins)
        assertTrue(preferences.interaction.swipePageTurn)
        assertFalse(preferences.interaction.keepScreenAwake)
    }

    @Test
    fun nativeEpubCapabilitiesDisableOnlyUnsupportedWebControls() {
        val ios = ReaderCapabilities.epub(supportsVolumeKeys = false)
        val android = ReaderCapabilities.epub(supportsVolumeKeys = true)

        assertTrue(ios.supportsReadingMode)
        assertTrue(ios.supportsReadingProgression)
        assertTrue(ios.supportsWritingMode)
        assertTrue(ios.supportsSpreadMode)
        assertTrue(ios.supportsParagraphLayout)
        assertFalse(ios.supportsNegativeLetterSpacing)
        assertTrue(ios.supportsPageTurnAnimation)
        assertFalse(ios.supportsSwipeToggle)
        assertFalse(ios.supportsAnnotations)
        assertFalse(ios.supportsVolumeKeyPageTurn)
        assertTrue(android.supportsVolumeKeyPageTurn)
    }

    @Test
    fun catalogPreservesCustomValuesAndExposesEveryMorphology() {
        val preferences = ReaderPreferences(epub = ReaderEpubPreferences(lineHeight = 1.85, letterSpacing = 0.03))
        val line = ReaderSettingsCatalog.settings.first { it.id == "lineHeight" }
        assertEquals("1.85", line.value(preferences))
        assertEquals(listOf("1.6", "1.9", "2.2"), line.options.map { it.value })
        assertEquals(0.03, line.change(preferences, "2.2").epub.letterSpacing)
        assertEquals(listOf("auto", "single", "double"), ReaderSettingsCatalog.settings.first { it.id == "textSpread" }.options.map { it.value })
        ReaderMorphology.entries.forEach { format ->
            assertTrue(ReaderSettingsCatalog.settings.any { format in it.formats && it.section.endsWith("Appearance") })
        }
    }

    @Test
    fun codecAcceptsOnlyCurrentSchemaAndRejectsUnknownFields() {
        val codec = ReaderPreferencesJson
        assertEquals(ReaderPreferences(), codec.decode(codec.encode(ReaderPreferences())))
        assertEquals(null, codec.canonicalizeOrNull("{}"))
        assertEquals(null, codec.canonicalizeOrNull("{\"schemaVersion\":99}"))
        assertEquals(null, codec.canonicalizeOrNull("{\"schemaVersion\":6,\"unexpectedField\":true}"))
        assertEquals(null, codec.canonicalizeOrNull("{\"schemaVersion\":6,\"epub\":{\"fontSize\":999}}"))
    }

    @Test
    fun textLayoutSerializesAndParticipatesInMergingAndChangedControls() {
        val codec = ReaderPreferencesJson
        val base = ReaderPreferences()
        val changed = base.copy(epub = base.epub.copy(
            readingProgression = ReaderReadingProgression.RightToLeft,
            writingMode = ReaderWritingMode.Vertical,
        ))
        assertEquals(changed, codec.decode(codec.encode(changed)))
        assertEquals(
            setOf(ReaderControl.ReadingProgression, ReaderControl.WritingMode),
            changedReaderControls(base, changed),
        )
        val concurrent = base.copy(epub = base.epub.copy(fontSize = 24))
        val merged = mergeReaderPreferenceChanges(base, changed, concurrent)
        assertEquals(ReaderReadingProgression.RightToLeft, merged.epub.readingProgression)
        assertEquals(ReaderWritingMode.Vertical, merged.epub.writingMode)
        assertEquals(24, merged.epub.fontSize)
    }

}
