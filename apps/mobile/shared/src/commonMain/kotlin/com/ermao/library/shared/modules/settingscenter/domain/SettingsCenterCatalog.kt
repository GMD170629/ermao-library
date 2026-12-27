package com.ermao.library.shared.modules.settingscenter.domain

/** Stable groups used to render the settings center on every mobile platform. */
enum class SettingsGroupId(val wireValue: String) {
    USER_SETTINGS("user"),
    SYSTEM_SETTINGS("system"),
    SYSTEM_MAINTENANCE("maintenance"),
    DEVICE("device"),
    PRODUCT("product"),
}

/** Stable identifiers for settings-center destinations. Platforms map these IDs to native UI. */
enum class SettingsItemId(val wireValue: String) {
    PROFILE("profile"),
    SECURITY("security"),
    READING_NOTES("readingNotes"),
    DOWNLOADS("downloads"),
    EMAIL_KINDLE("emailKindle"),
    KINDLE_QUEUE("kindleQueue"),
    USERS("users"),
    OPDS("opds"),
    SMTP("smtp"),
    LOGS("logs"),
    LANGUAGE("language"),
    CURRENT_SERVER("currentServer"),
    ABOUT("about"),
}

/** Authorization boundary for a settings-center item. */
enum class SettingsAccessRequirement {
    AUTHENTICATED,
    ADMIN,
    SYSTEM_MANAGER,
}

data class SettingsCatalogEntry(
    val itemId: SettingsItemId,
    val groupId: SettingsGroupId,
    val accessRequirement: SettingsAccessRequirement,
)

data class SettingsCatalogGroup(
    val id: SettingsGroupId,
    val itemIds: List<SettingsItemId>,
)

/**
 * The single source of truth for settings-center group and item ordering.
 *
 * This catalog intentionally contains no presentation concerns such as labels, icons, or routes.
 * Native platforms map the stable IDs to their own resources and navigation destinations.
 */
object SettingsCenterCatalog {
    val groups: List<SettingsCatalogGroup> = listOf(
        SettingsCatalogGroup(
            id = SettingsGroupId.USER_SETTINGS,
            itemIds = listOf(
                SettingsItemId.PROFILE,
                SettingsItemId.SECURITY,
                SettingsItemId.LANGUAGE,
                SettingsItemId.READING_NOTES,
                SettingsItemId.EMAIL_KINDLE,
                SettingsItemId.KINDLE_QUEUE,
            ),
        ),
        SettingsCatalogGroup(
            id = SettingsGroupId.SYSTEM_SETTINGS,
            itemIds = listOf(SettingsItemId.USERS, SettingsItemId.OPDS, SettingsItemId.SMTP),
        ),
        SettingsCatalogGroup(
            id = SettingsGroupId.SYSTEM_MAINTENANCE,
            itemIds = listOf(SettingsItemId.LOGS),
        ),
        SettingsCatalogGroup(
            id = SettingsGroupId.DEVICE,
            itemIds = listOf(SettingsItemId.DOWNLOADS, SettingsItemId.CURRENT_SERVER),
        ),
        SettingsCatalogGroup(
            id = SettingsGroupId.PRODUCT,
            itemIds = listOf(SettingsItemId.ABOUT),
        ),
    )

    val entries: List<SettingsCatalogEntry> = groups.flatMap { group ->
        group.itemIds.map { itemId ->
            SettingsCatalogEntry(
                itemId = itemId,
                groupId = group.id,
                accessRequirement = accessRequirementFor(itemId),
            )
        }
    }

    private fun accessRequirementFor(itemId: SettingsItemId): SettingsAccessRequirement = when (itemId) {
        SettingsItemId.USERS -> SettingsAccessRequirement.ADMIN
        SettingsItemId.OPDS,
        SettingsItemId.SMTP,
        SettingsItemId.LOGS,
        -> SettingsAccessRequirement.SYSTEM_MANAGER
        else -> SettingsAccessRequirement.AUTHENTICATED
    }
}

/** Returns the catalog entries available to the current actor, preserving canonical order. */
fun visibleSettingsCatalog(
    isAdmin: Boolean,
    canManageSystem: Boolean,
): List<SettingsCatalogEntry> = SettingsCenterCatalog.entries.filter { entry ->
    when (entry.accessRequirement) {
        SettingsAccessRequirement.AUTHENTICATED -> true
        SettingsAccessRequirement.ADMIN -> isAdmin
        SettingsAccessRequirement.SYSTEM_MANAGER -> canManageSystem
    }
}

/** Returns only stable item IDs for platforms that maintain their own presentation model. */
fun visibleSettingsItems(
    isAdmin: Boolean,
    canManageSystem: Boolean,
): List<SettingsItemId> = visibleSettingsCatalog(isAdmin, canManageSystem).map(SettingsCatalogEntry::itemId)

/** Both native lists omit headings that have no visible rows. */
fun visibleSettingsGroups(isAdmin: Boolean, canManageSystem: Boolean): List<SettingsCatalogGroup> =
    visibleSettingsCatalog(isAdmin, canManageSystem)
        .groupBy(SettingsCatalogEntry::groupId, SettingsCatalogEntry::itemId)
        .map { (id, items) -> SettingsCatalogGroup(id, items) }
