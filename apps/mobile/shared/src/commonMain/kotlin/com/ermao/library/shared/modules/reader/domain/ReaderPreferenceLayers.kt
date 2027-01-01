package com.ermao.library.shared.modules.reader.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private typealias Patch = MutableMap<String, JsonElement>

@Serializable
private data class BookLayer(val values: Patch = mutableMapOf(), val changes: Patch = mutableMapOf())

@Serializable
private data class DeviceLayer(val values: Patch = mutableMapOf(), val independent: MutableSet<String> = mutableSetOf())

@Serializable
private data class PreferenceArchive(
    var enabled: Boolean = false,
    var files: Boolean = false,
    val transferred: MutableSet<String> = mutableSetOf(),
    val libraryIds: MutableMap<String, Set<String>> = mutableMapOf(),
    val changes: Patch = mutableMapOf(),
    val books: MutableMap<String, BookLayer> = mutableMapOf(),
    val screens: MutableMap<String, DeviceLayer> = mutableMapOf(),
)

@Serializable
data class ReaderPreferenceDelta(val defaults: JsonObject? = null, val book: JsonObject? = null)

private val codec = Json { encodeDefaults = true }
private val groups = ReaderPreferenceFields.groups
private val paths = groups.values.flatten().associateWith { it.split('.') }
private val library = groups.getValue("library")

private fun items(value: JsonElement?) = (value as? JsonArray).orEmpty().associateBy { it.jsonObject.getValue("id").jsonPrimitive.content }

// The normal V6 encoding omits extension objects when they have their default values.
private fun expanded(source: ReaderPreferences): JsonObject {
    val document = codec.encodeToJsonElement(source).jsonObject
    val epub = document.getValue("epub").jsonObject.toMutableMap()
    if ("personal" !in epub) epub["personal"] = codec.encodeToJsonElement(source.epub.personal)
    if ("design" !in epub) epub["design"] = codec.encodeToJsonElement(source.epub.design)
    if ("comfort" !in epub) epub["comfort"] = codec.encodeToJsonElement(source.epub.comfort)
    return JsonObject(document + ("epub" to JsonObject(epub)))
}

private fun fields(source: ReaderPreferences): Map<String, JsonElement> {
    val root: JsonElement = expanded(source)
    return paths.mapValues { (_, parts) ->
        parts.fold(root) { value, name -> value.jsonObject.getValue(name) }
    }
}

private fun applyLayers(base: ReaderPreferences, vararg layers: Map<String, JsonElement>): ReaderPreferences {
    if (layers.all { it.isEmpty() }) return base
    val patch = layers.fold(mutableMapOf<String, JsonElement>()) { acc, item -> acc.apply { putAll(item) } }
    fun update(root: JsonObject, prefix: String): JsonObject = JsonObject(root.mapValues { (name, value) ->
        val path = prefix + name
        when {
            path in paths -> patch[path]?.takeUnless { it == JsonNull } ?: value
            value is JsonObject -> update(value, "$path.")
            else -> value
        }
    })
    return codec.decodeFromJsonElement(update(expanded(base), ""))
}

/** Account -> screen -> book -> session. Only sparse overrides and pending edits are archived. */
class ReaderPreferenceLayers(
    initial: ReaderPreferences,
    saved: String?,
    private val bookId: String,
    var screen: String,
) {
    var defaults: ReaderPreferences = initial
        private set
    private var archive = saved?.let {
        runCatching {
            codec.decodeFromString<PreferenceArchive>(it).also { state ->
                // Older independent controls also owned the screen-awake preference.
                for (device in state.screens.values) {
                    if ("controls" in device.independent && "interaction.keepScreenAwake" in device.values &&
                        "epub.comfort.profiles" !in device.values
                    ) device.independent.add("screen")
                }
                applyLayers(initial, state.screens[screen]?.values.orEmpty(), state.books[bookId]?.values.orEmpty())
            }
        }.getOrNull()
    } ?: PreferenceArchive()
    private val temporary: Patch = mutableMapOf()
    private val book get() = archive.books.getOrPut(bookId) { BookLayer() }
    private val device get() = archive.screens.getOrPut(screen) { DeviceLayer() }
    val effective get() = applyLayers(defaults, device.values, book.values, temporary)
    val enabled get() = archive.enabled
    val files get() = archive.files
    val hasBook get() = book.values.isNotEmpty()
    val independent get() = device.independent.toList()
    val dirty get() = archive.changes.isNotEmpty() || book.changes.isNotEmpty()
    var scope: String = if (hasBook) "book" else "global"
        private set

    // Failed writes must not leak a rejected edit into a later save or upload.
    private var savedDefaults = defaults
    private var savedArchive = encode()
    private var savedTemporary: Map<String, JsonElement> = emptyMap()
    private var savedScope = scope

    fun saved(encoded: String) {
        savedDefaults = defaults
        savedArchive = encoded
        savedTemporary = temporary.toMap()
        savedScope = scope
    }

    fun discardFailedWrite() {
        defaults = savedDefaults
        archive = codec.decodeFromString<PreferenceArchive>(savedArchive)
        temporary.clear()
        temporary.putAll(savedTemporary)
        scope = savedScope
    }

    fun select(value: String) {
        require(ReaderPreferenceFields.scopes.any { it.value == value })
        scope = value
        savedScope = value
    }

    fun encode(): String = codec.encodeToString(
        archive.copy(
            books = archive.books.filterValues { it.values.isNotEmpty() || it.changes.isNotEmpty() }.toMutableMap(),
            screens = archive.screens.filterValues { it.values.isNotEmpty() || it.independent.isNotEmpty() }.toMutableMap(),
        ),
    )

    private fun clearOverride(path: String) {
        if (book.values.remove(path) != null && enabled) book.changes[path] = JsonNull
    }

    fun edit(next: ReaderPreferences) {
        val before = fields(effective)
        val after = fields(next)
        val changed = after.filter { (path, value) -> before[path] != value }.keys.toMutableSet()
        if ("epub.personal.paperImage" in changed) changed += "epub.personal.paper"
        if ("epub.personal.paper" in changed && next.epub.personal.paper == "image") changed += "epub.personal.paperImage"
        val global = mutableMapOf<String, JsonElement>()
        for (path in changed) {
            val value = after.getValue(path)
            if (path !in library) {
                if (scope == "session") {
                    temporary[path] = value
                    continue
                }
                temporary.remove(path)
                if (scope == "book") {
                    book.values[path] = value
                    if (enabled) book.changes[path] = value
                    continue
                }
                clearOverride(path)
                if (scope == "device" || device.independent.any { path in groups[it].orEmpty() }) {
                    device.values[path] = value
                    continue
                }
                device.values.remove(path)
            }
            global[path] = value
        }
        // Keep local controls and speech out of every portable field set.
        defaults = applyLayers(next, fields(defaults), global)
        if (enabled) archive.changes.putAll(global)
    }

    fun independentGroup(group: String, enabled: Boolean) {
        require(group in groups && group != "library")
        if (enabled) {
            device.independent.add(group)
            val inherited = fields(applyLayers(defaults, device.values))
            for (key in groups.getValue(group)) device.values[key] = inherited.getValue(key)
        } else {
            device.independent.remove(group)
            for (key in groups.getValue(group)) device.values.remove(key)
        }
    }

    fun promote() {
        val current = fields(effective)
        defaults = applyLayers(defaults, current)
        // Retain the screen's independent groups without reverting what the reader just promoted.
        for (path in device.values.keys.toList()) device.values[path] = current.getValue(path)
        if (enabled) archive.changes.putAll(current)
        reset("book")
        reset("session")
        scope = "global"
    }

    fun reset(target: String) {
        when (target) {
            "session" -> temporary.clear()
            "book" -> book.values.keys.toList().forEach(::clearOverride)
            "device" -> archive.screens.remove(screen)
            "global" -> {
                val restored = fields(ReaderStyleLibrary.reset(defaults))
                defaults = applyLayers(defaults, restored)
                if (enabled) archive.changes.putAll(restored)
            }
        }
        if (target == scope) scope = if (hasBook) "book" else "global"
    }

    fun setSync(enabled: Boolean, files: Boolean) {
        archive.enabled = enabled
        archive.files = enabled && files
        if (!enabled) {
            archive.changes.clear()
            archive.books.values.forEach { it.changes.clear() }
        }
    }

    internal fun delta(remote: ReaderPreferenceDelta): ReaderPreferenceDelta {
        fun snapshot(values: Map<String, JsonElement>) = values.takeIf { it.isNotEmpty() }?.let { JsonObject(it.toMap()) }
        val local = fields(defaults)
        val changes = archive.changes.toMutableMap()
        // Keep imports from both devices when they meet, without restoring a deleted item.
        if (remote.defaults != null) for (path in library) {
            val known = archive.libraryIds[path].orEmpty()
            val here = items(local[path])
            val there = items(remote.defaults[path])
            val edited = path in changes
            val base = if (edited) here else there
            val extra = (if (edited) there else here).filterKeys { it !in base && it !in known }
            if (extra.isNotEmpty()) {
                val merged = JsonArray(base.values + extra.values)
                changes[path] = merged
                if (edited) archive.changes[path] = merged
            }
        }
        return ReaderPreferenceDelta(
            snapshot(if (remote.defaults == null) local else changes),
            snapshot(if (remote.book == null) book.values + book.changes else book.changes),
        )
    }

    internal fun receive(remote: ReaderPreferenceDelta, sent: ReaderPreferenceDelta) {
        val firstBook = !hasBook
        fun pending(changes: Patch, patch: JsonObject?) = changes.filter { (key, value) -> patch?.get(key) != value }
        val global = pending(archive.changes, sent.defaults)
        val local = pending(book.changes, sent.book)
        val updated = remote.defaults?.let {
            applyLayers(defaults, fields(ReaderStyleLibrary.reset(defaults)), it, global)
        } ?: defaults
        val overrides = remote.book?.let { (it + local).filterValues { value -> value != JsonNull } }
        applyLayers(updated, device.values, overrides ?: book.values, temporary)
        defaults = updated
        if (remote.defaults != null) for (path in library) {
            archive.libraryIds[path] = items(remote.defaults[path]).keys.toSet()
        }
        archive.changes.keys.retainAll(global.keys)
        book.changes.keys.retainAll(local.keys)
        if (overrides != null) {
            book.values.clear()
            book.values.putAll(overrides)
        }
        if (firstBook && hasBook && scope == "global") scope = "book"
        if (!firstBook && !hasBook && scope == "book") scope = "global"
    }

    fun references(id: String): Boolean {
        val image = JsonPrimitive(id)
        return id in assets() || archive.books.values.any { it.values["epub.personal.paperImage"] == image } ||
            archive.screens.values.any { it.values["epub.personal.paperImage"] == image } ||
            temporary["epub.personal.paperImage"] == image
    }

    internal fun assets(): Set<String> {
        val personal = defaults.epub.personal
        return buildSet {
            personal.fonts.forEach { add(it.id) }
            personal.themes.forEach { add(it.backgroundId) }
            add(personal.paperImage)
            (book.values["epub.personal.paperImage"] as? JsonPrimitive)?.content?.let { add(it) }
            remove("")
        }
    }

    internal fun transferred(id: String) = id in archive.transferred
    internal fun markTransferred(id: String) { archive.transferred.add(id) }
}

@Serializable
data class ReaderSourceDevice(val id: String, val name: String, val updated: Long) {
    // Older clients appended the installation ID suffix. Match only this device's suffix.
    private val label: String get() = name.trim().removeSuffix(" · ${id.takeLast(6)}")

    val displayName: String get() = when (val model = label.removeSuffix(" · Phone").removeSuffix(" · Tablet")) {
        "Win32", "Win64" -> "Windows"
        "MacIntel", "MacPPC" -> "Mac"
        "Linux x86_64", "Linux i686", "Linux armv8l", "Linux aarch64" -> "Linux"
        else -> model
    }

    val kind: String get() = when {
        label.endsWith(" · Tablet") || label.contains("iPad") -> "tablet"
        label.endsWith(" · Phone") || label.contains("iPhone") -> "phone"
        label == "Linux armv8l" || label == "Linux aarch64" -> "unknown"
        displayName.substringBefore(" · ") in listOf("Windows", "Mac", "Linux", "ChromeOS") -> "desktop"
        else -> "unknown"
    }
}

@Serializable
data class ReaderDeviceSnapshot(val name: String, val values: JsonObject)

internal fun deviceSnapshot(name: String, value: ReaderPreferences): ReaderDeviceSnapshot {
    val personal = value.epub.personal
    val active = personal.copy(
        fonts = personal.fonts.filter { it.id == personal.chineseFont || it.id == personal.latinFont },
        themes = personal.themes.filter { it.id == personal.day || it.id == personal.night },
        paperImage = if (personal.paper == "image") personal.paperImage else "",
    )
    val portable = value.copy(epub = value.epub.copy(personal = active))
    return ReaderDeviceSnapshot(name, JsonObject(fields(portable)))
}

internal fun ReaderDeviceSnapshot.copySelected(
    base: ReaderPreferences, selected: List<String>, commonOnly: Boolean = false,
): Pair<ReaderPreferences, Set<String>> {
    val categories = if (commonOnly) ReaderPreferenceFields.commonDeviceCategories else ReaderPreferenceFields.deviceCategories
    val allowed = selected.flatMap { categories.getValue(it) }.toSet()
    val patch = values.filterKeys { it in allowed }.toMutableMap()
    val files = mutableSetOf<String>()
    (patch["epub.personal.paperImage"] as? JsonPrimitive)?.content?.let(files::add)
    val local = fields(base)
    for (key in library) {
        val incoming = items(patch[key] ?: continue)
        for ((id, item) in incoming) {
            files += if (key == "epub.personal.fonts") id else item.jsonObject.getValue("backgroundId").jsonPrimitive.content
        }
        patch[key] = JsonArray((items(local[key]) + incoming).values.toList())
    }
    files.remove("")
    return applyLayers(base, patch) to files
}
