package com.ermao.library.shared.modules.settingscenter

import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsCenterCatalogTest {
    private val personal = listOf(
        SettingsItemId.PROFILE,
        SettingsItemId.SECURITY,
        SettingsItemId.LANGUAGE,
        SettingsItemId.READING_NOTES,
        SettingsItemId.EMAIL_KINDLE,
        SettingsItemId.KINDLE_QUEUE,
    )
    private val device = listOf(SettingsItemId.DOWNLOADS, SettingsItemId.CURRENT_SERVER)
    private val about = listOf(SettingsItemId.ABOUT)

    @Test
    fun mobileCatalogUsesWebOrderAndOnlyExistingPhoneControls() {
        assertEquals(
            listOf(
                SettingsCatalogGroup(SettingsGroupId.USER_SETTINGS, personal),
                SettingsCatalogGroup(
                    SettingsGroupId.SYSTEM_SETTINGS,
                    listOf(SettingsItemId.USERS, SettingsItemId.OPDS, SettingsItemId.SMTP),
                ),
                SettingsCatalogGroup(SettingsGroupId.SYSTEM_MAINTENANCE, listOf(SettingsItemId.LOGS)),
                SettingsCatalogGroup(SettingsGroupId.DEVICE, device),
                SettingsCatalogGroup(SettingsGroupId.PRODUCT, about),
            ),
            SettingsCenterCatalog.groups,
        )
        val ids = SettingsCenterCatalog.entries.map(SettingsCatalogEntry::itemId)
        assertEquals(SettingsItemId.entries.size, ids.size)
        assertEquals(SettingsItemId.entries.toSet(), ids.toSet())
    }

    @Test
    fun regularMemberSeesPersonalAndDeviceItemsWithoutEmptySystemHeadings() {
        val groups = visibleSettingsGroups(isAdmin = false, canManageSystem = false)
        assertEquals(listOf(personal, device, about), groups.map(SettingsCatalogGroup::itemIds))
        assertEquals(personal + device + about, visibleSettingsItems(isAdmin = false, canManageSystem = false))
    }

    @Test
    fun adminWithoutSystemCapabilitySeesUsersOnlyInSystemSettings() {
        val groups = visibleSettingsGroups(isAdmin = true, canManageSystem = false)
        assertEquals(listOf(personal, listOf(SettingsItemId.USERS), device, about), groups.map(SettingsCatalogGroup::itemIds))
        assertEquals(SettingsGroupId.SYSTEM_SETTINGS, groups[1].id)
    }

    @Test
    fun systemManagerSeesBothServicesAndLogsButNotUsers() {
        val groups = visibleSettingsGroups(isAdmin = false, canManageSystem = true)
        assertEquals(
            listOf(personal, listOf(SettingsItemId.OPDS, SettingsItemId.SMTP), listOf(SettingsItemId.LOGS), device, about),
            groups.map(SettingsCatalogGroup::itemIds),
        )
        assertEquals(SettingsGroupId.SYSTEM_MAINTENANCE, groups[2].id)
    }

    @Test
    fun administratorWithSystemCapabilitySeesTheCompleteCatalog() {
        assertEquals(SettingsCenterCatalog.entries, visibleSettingsCatalog(isAdmin = true, canManageSystem = true))
        assertEquals(SettingsCenterCatalog.groups, visibleSettingsGroups(isAdmin = true, canManageSystem = true))
    }

    @Test
    fun managementRequirementsAreLimitedToTheirIntendedItems() {
        assertEquals(
            SettingsAccessRequirement.ADMIN,
            SettingsCenterCatalog.entries.first { it.itemId == SettingsItemId.USERS }.accessRequirement,
        )
        assertEquals(
            listOf(
                SettingsItemId.OPDS,
                SettingsItemId.SMTP,
                SettingsItemId.LOGS,
            ),
            SettingsCenterCatalog.entries
                .filter { it.accessRequirement == SettingsAccessRequirement.SYSTEM_MANAGER }
                .map(SettingsCatalogEntry::itemId),
        )
    }
}
