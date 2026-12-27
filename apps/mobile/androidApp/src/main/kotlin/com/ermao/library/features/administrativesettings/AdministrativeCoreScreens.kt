package com.ermao.library.features.administrativesettings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import com.ermao.library.ui.components.LocalWarmPageSheetTitle
import com.ermao.library.ui.components.SettingsTextField
import com.ermao.library.ui.components.WarmSettingsChoice
import com.ermao.library.ui.components.WarmSettingsChoiceSheet
import com.ermao.library.ui.components.WarmSettingsIcons
import com.ermao.library.ui.components.WarmSettingsInlineMessage
import com.ermao.library.ui.components.WarmSettingsNavigationRow
import com.ermao.library.ui.components.WarmSettingsValueRow
import com.ermao.library.ui.theme.WarmPageThemeValues

@Composable
fun ManagementIndexScreen(
    state: AdministrativePageState<ManagementSnapshot>,
    locale: AdministrativeLocale,
    capabilities: Set<AdministrativeCapability>,
    onNavigate: (AdministrativeSettingsRoute) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AdministrativePage(AdministrativeCopy.Management, locale, onBack, modifier) {
        PageStateContent(state, locale, onRetry) { snapshot ->
            val mobileEntries = snapshot.entries.filterNot { it.route.isRetiredMobileRoute() }
            ManagementGroup(AdministrativeCopy.Library, mobileEntries.filter { it.route.group() == ManagementGroup.Library }, locale, capabilities, onNavigate)
            ManagementGroup(AdministrativeCopy.SystemSettings, mobileEntries.filter { it.route.group() == ManagementGroup.SystemSettings }, locale, capabilities, onNavigate)
            ManagementGroup(AdministrativeCopy.SystemMaintenance, mobileEntries.filter { it.route.group() == ManagementGroup.SystemMaintenance }, locale, capabilities, onNavigate)
        }
    }
}

@Composable
private fun ManagementGroup(
    title: AdministrativeCopy,
    entries: List<ManagementEntry>,
    locale: AdministrativeLocale,
    capabilities: Set<AdministrativeCapability>,
    onNavigate: (AdministrativeSettingsRoute) -> Unit,
) {
    if (entries.isEmpty()) return
    AdministrativeSection(title, locale)
    entries.forEach { entry ->
        val allowed = capabilities.contains(entry.route.requiredCapability())
        if (allowed) {
            AdministrativeNavigationRow(
                title = entry.route.title().text(locale),
                summary = entry.status,
                onClick = { onNavigate(entry.route) },
                leading = entry.route.icon(),
                attention = entry.attention,
            )
        }
    }
}

private enum class ManagementGroup { Library, SystemSettings, SystemMaintenance }

private fun AdministrativeSettingsRoute.group(): ManagementGroup = when (this) {
    AdministrativeSettingsRoute.LibrarySources,
    is AdministrativeSettingsRoute.LibrarySourceEdit,
    is AdministrativeSettingsRoute.ServerDirectory,
    AdministrativeSettingsRoute.ImportTasks,
    is AdministrativeSettingsRoute.ImportTaskDetail,
    AdministrativeSettingsRoute.ImportScanJobs,
    is AdministrativeSettingsRoute.ImportScanJob,
    AdministrativeSettingsRoute.ImportPreferences,
    AdministrativeSettingsRoute.OrganizeQueue,
    AdministrativeSettingsRoute.OrganizeCandidates,
    AdministrativeSettingsRoute.OrganizeRuns,
    AdministrativeSettingsRoute.RecognitionPolicy,
    AdministrativeSettingsRoute.LibraryOperations,
    is AdministrativeSettingsRoute.CategoryGovernance,
    AdministrativeSettingsRoute.MetadataProviders,
    is AdministrativeSettingsRoute.MetadataProviderEdit,
    -> ManagementGroup.Library
    is AdministrativeSettingsRoute.EmailKindle,
    AdministrativeSettingsRoute.KindleQueue,
    AdministrativeSettingsRoute.Users,
    is AdministrativeSettingsRoute.UserEdit,
    AdministrativeSettingsRoute.Opds,
    -> ManagementGroup.SystemSettings
    AdministrativeSettingsRoute.Root,
    AdministrativeSettingsRoute.DetailOrder,
    AdministrativeSettingsRoute.Logs,
    -> ManagementGroup.SystemMaintenance
}

internal fun AdministrativeSettingsRoute.title(): AdministrativeCopy = when (this) {
    AdministrativeSettingsRoute.Root -> AdministrativeCopy.Management
    is AdministrativeSettingsRoute.EmailKindle -> when (tab) {
        EmailKindleTab.Kindle -> AdministrativeCopy.SendToKindle
        EmailKindleTab.Smtp -> AdministrativeCopy.OutgoingMail
    }
    AdministrativeSettingsRoute.KindleQueue -> AdministrativeCopy.KindleQueue
    AdministrativeSettingsRoute.Users,
    is AdministrativeSettingsRoute.UserEdit,
    -> AdministrativeCopy.UsersAndPermissions
    AdministrativeSettingsRoute.LibrarySources,
    is AdministrativeSettingsRoute.LibrarySourceEdit,
    is AdministrativeSettingsRoute.ServerDirectory,
    -> AdministrativeCopy.LibrarySources
    AdministrativeSettingsRoute.ImportTasks -> AdministrativeCopy.ImportTasks
    is AdministrativeSettingsRoute.ImportTaskDetail -> AdministrativeCopy.ImportTaskDetail
    AdministrativeSettingsRoute.ImportScanJobs,
    is AdministrativeSettingsRoute.ImportScanJob,
    -> AdministrativeCopy.ScanJobs
    AdministrativeSettingsRoute.ImportPreferences -> AdministrativeCopy.ImportPreferences
    AdministrativeSettingsRoute.OrganizeQueue,
    AdministrativeSettingsRoute.OrganizeCandidates,
    AdministrativeSettingsRoute.OrganizeRuns,
    -> AdministrativeCopy.SmartOrganization
    AdministrativeSettingsRoute.RecognitionPolicy -> AdministrativeCopy.RecognitionPolicy
    AdministrativeSettingsRoute.LibraryOperations -> AdministrativeCopy.OperationHistory
    is AdministrativeSettingsRoute.CategoryGovernance -> AdministrativeCopy.CategoryGovernance
    AdministrativeSettingsRoute.MetadataProviders,
    is AdministrativeSettingsRoute.MetadataProviderEdit,
    -> AdministrativeCopy.MetadataProviders
    AdministrativeSettingsRoute.Opds -> AdministrativeCopy.Opds
    AdministrativeSettingsRoute.DetailOrder -> AdministrativeCopy.WorkDetailOrder
    AdministrativeSettingsRoute.Logs -> AdministrativeCopy.SystemLogs
}

private fun AdministrativeSettingsRoute.icon(): ImageVector = when (this) {
    AdministrativeSettingsRoute.Users,
    is AdministrativeSettingsRoute.UserEdit,
    -> WarmSettingsIcons.Users
    is AdministrativeSettingsRoute.EmailKindle -> when (tab) {
        EmailKindleTab.Kindle -> WarmSettingsIcons.EmailAndKindle
        EmailKindleTab.Smtp -> WarmSettingsIcons.Smtp
    }
    AdministrativeSettingsRoute.KindleQueue -> WarmSettingsIcons.KindleQueue
    AdministrativeSettingsRoute.Opds -> WarmSettingsIcons.Opds
    AdministrativeSettingsRoute.Logs -> WarmSettingsIcons.Logs
    AdministrativeSettingsRoute.Root -> WarmSettingsIcons.Administration
    else -> WarmSettingsIcons.Server
}

@Composable
fun KindleSettingsScreen(
    state: AdministrativePageState<KindleSettings>,
    locale: AdministrativeLocale,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val initial = state.snapshot
    var recipient by remember(initial?.recipient) { mutableStateOf(initial?.recipient.orEmpty()) }
    val changed = initial != null && recipient.trim() != initial.recipient.trim()
    AdministrativePage(
        title = AdministrativeCopy.SendToKindle,
        locale = locale,
        onBack = onBack,
        modifier = modifier,
        toolbarActions = {
            AdministrativeSaveAction(
                label = AdministrativeCopy.SaveKindle,
                locale = locale,
                enabled = !state.mutationInFlight && recipient.isNotBlank() && changed,
                working = state.mutationInFlight,
                onClick = {
                    initial?.let { onCommand(AdministrativeCommand.SaveKindle(it.copy(recipient = recipient.trim()))) }
                },
            )
        },
    ) {
        PageStateContent(state, locale, onRetry) { current ->
            KindleSettingsForm(
                initial = current,
                recipient = recipient,
                onRecipientChanged = { recipient = it },
                locale = locale,
            )
        }
    }
}

@Composable
fun SmtpSettingsScreen(
    state: AdministrativePageState<SmtpSettings>,
    locale: AdministrativeLocale,
    onCommand: (AdministrativeCommand) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val initial = state.snapshot
    var form by remember(initial) { mutableStateOf(SmtpFormState.from(initial)) }
    AdministrativePage(
        title = AdministrativeCopy.OutgoingMail,
        locale = locale,
        onBack = onBack,
        modifier = modifier,
        toolbarActions = {
            AdministrativeSaveAction(
                label = AdministrativeCopy.SaveSmtp,
                locale = locale,
                enabled = !state.mutationInFlight && initial != null && form.isValid && form.hasChangesFrom(initial),
                working = state.mutationInFlight,
                onClick = { if (form.isValid) onCommand(AdministrativeCommand.SaveSmtp(form.toDraft())) },
            )
        },
    ) {
        PageStateContent(state, locale, onRetry) { current ->
            SmtpSettingsForm(
                initial = current,
                form = form,
                onFormChanged = { form = it },
                locale = locale,
                saving = state.mutationInFlight,
                onCommand = onCommand,
            )
        }
    }
}

private data class SmtpFormState(
    val host: String,
    val port: String,
    val encryption: SmtpEncryption,
    val senderEmail: String,
    val username: String,
    val password: String,
    val senderName: String,
    val maximumAttachment: String,
) {
    val validAttachment: Boolean get() = maximumAttachment.isBlank() || maximumAttachment.toDoubleOrNull()?.let {
        com.ermao.library.shared.modules.administrativesettings.isValidAdministrativeAttachmentMegabytes(it)
    } == true
    val isValid: Boolean get() = host.isNotBlank() && senderEmail.isNotBlank() &&
        (port.toIntOrNull() ?: 0) in 1..65535 && validAttachment

    fun toDraft(): SmtpSettingsDraft = SmtpSettingsDraft(
        host = host.trim(),
        port = port.toIntOrNull() ?: 0,
        encryption = encryption,
        senderEmail = senderEmail.trim(),
        username = username.trim(),
        newPassword = password.ifBlank { null },
        senderName = senderName.trim(),
        maximumAttachmentMegabytes = maximumAttachment.takeIf { it.isNotBlank() }?.toDoubleOrNull() ?: 50.0,
    )

    fun hasChangesFrom(initial: SmtpSettings): Boolean =
        host.trim() != initial.host.trim() ||
            (port.toIntOrNull() ?: 0) != initial.port ||
            encryption != initial.encryption ||
            senderEmail.trim() != initial.senderEmail.trim() ||
            username.trim() != initial.username.trim() ||
            password.isNotBlank() ||
            senderName.trim() != initial.senderName.trim() ||
            (maximumAttachment.toDoubleOrNull() ?: 50.0) != initial.maximumAttachmentMegabytes

    companion object {
        fun from(initial: SmtpSettings?): SmtpFormState = SmtpFormState(
            host = initial?.host.orEmpty(),
            port = initial?.port?.toString().orEmpty(),
            encryption = initial?.encryption ?: SmtpEncryption.StartTls,
            senderEmail = initial?.senderEmail.orEmpty(),
            username = initial?.username.orEmpty(),
            password = "",
            senderName = initial?.senderName.orEmpty(),
            maximumAttachment = (initial?.maximumAttachmentMegabytes ?: 50.0).toString(),
        )
    }
}

@Composable
private fun ColumnScope.KindleSettingsForm(
    initial: KindleSettings,
    recipient: String,
    onRecipientChanged: (String) -> Unit,
    locale: AdministrativeLocale,
) {
    AdministrativeSection(AdministrativeCopy.KindleRecipient, locale)
    AdministrativeTextField(recipient, onRecipientChanged, AdministrativeCopy.Email, locale)
    AdministrativeValueRow(AdministrativeCopy.Smtp.text(locale),
        if (initial.smtpConfigured) AdministrativeCopy.Enabled.text(locale) else AdministrativeCopy.Disabled.text(locale),
        icon = WarmSettingsIcons.Server)
    WarmSettingsValueRow(
        AdministrativeCopy.SenderEmail.text(locale),
        initial.senderEmail.trim().takeIf(String::isNotEmpty) ?: AdministrativeCopy.NotConfigured.text(locale),
        icon = WarmSettingsIcons.Smtp,
    )
}

@Composable
private fun ColumnScope.SmtpSettingsForm(
    initial: SmtpSettings,
    form: SmtpFormState,
    onFormChanged: (SmtpFormState) -> Unit,
    locale: AdministrativeLocale,
    saving: Boolean,
    onCommand: (AdministrativeCommand) -> Unit,
) {
    AdministrativeSection(AdministrativeCopy.SmtpConnection, locale)
    AdministrativeTextField(form.host, { onFormChanged(form.copy(host = it)) }, AdministrativeCopy.SmtpHost, locale)
    AdministrativeTextField(
        form.port,
        { onFormChanged(form.copy(port = it.filter(Char::isDigit))) },
        AdministrativeCopy.Port,
        locale,
    )
    EnumChoiceRow(
        AdministrativeCopy.Encryption,
        SmtpEncryption.entries,
        form.encryption,
        { onFormChanged(form.copy(encryption = it)) },
        locale, parent = AdministrativeCopy.Smtp.text(locale),
    ) {
        when (it) {
            SmtpEncryption.None -> if (locale == AdministrativeLocale.ZhCn) "无" else "None"
            SmtpEncryption.StartTls -> "STARTTLS"
            SmtpEncryption.Tls -> "TLS"
        }
    }
    AdministrativeSection(AdministrativeCopy.SmtpSenderIdentity, locale)
    AdministrativeTextField(form.senderEmail, { onFormChanged(form.copy(senderEmail = it)) }, AdministrativeCopy.SenderEmail, locale)
    AdministrativeTextField(form.username, { onFormChanged(form.copy(username = it)) }, AdministrativeCopy.Username, locale)
    AdministrativeTextField(form.senderName, { onFormChanged(form.copy(senderName = it)) }, AdministrativeCopy.DisplayName, locale)
    AdministrativeTextField(
        value = form.password,
        onValueChange = { onFormChanged(form.copy(password = it)) },
        label = AdministrativeCopy.Password,
        locale = locale,
        placeholder = if (initial.passwordConfigured) AdministrativeCopy.PasswordUnchanged.text(locale) else null,
        password = true,
    )
    AdministrativeSection(AdministrativeCopy.SmtpDeliveryLimits, locale)
    AdministrativeTextField(
        form.maximumAttachment,
        { onFormChanged(form.copy(maximumAttachment = it.filter { character -> character.isDigit() || character == '.' })) },
        AdministrativeCopy.MaximumAttachment,
        locale,
    )
    WarmSettingsInlineMessage(AdministrativeCopy.AttachmentHint.text(locale))
    if (!form.validAttachment) {
        WarmSettingsInlineMessage(AdministrativeCopy.AttachmentInvalid.text(locale), color = MaterialTheme.colorScheme.error)
    }
    initial.lastTest?.let {
        AdministrativeValueRow(
            label = if (it.successful) AdministrativeCopy.SmtpTestSucceeded.text(locale) else AdministrativeCopy.OperationFailed.text(locale),
            value = it.latencyMilliseconds?.let { latency -> "$latency ms" } ?: it.code.orEmpty(),
        )
    }
    OutlinedButton(
        onClick = { onCommand(AdministrativeCommand.TestSmtp(form.toDraft())) },
        enabled = !saving && form.isValid,
        modifier = Modifier.fillMaxWidth().padding(horizontal = WarmPageThemeValues.components.settings.horizontalInset)
            .heightIn(min = WarmPageThemeValues.components.controls.minimumTouchTarget),
    ) {
        Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text(AdministrativeCopy.SendTestEmail.text(locale))
    }
}

@Composable
internal fun AdministrativeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: AdministrativeCopy,
    locale: AdministrativeLocale,
    password: Boolean = false,
    supporting: String? = null,
    placeholder: String? = null,
    textAlign: TextAlign = TextAlign.Start,
    enabled: Boolean = true,
    inset: Boolean = true,
) {
    val theme = WarmPageThemeValues
    SettingsTextField(
        value = value,
        onValueChange = onValueChange,
        label = label.text(locale),
        supportingText = supporting,
        password = password,
        placeholder = placeholder,
        textAlign = textAlign,
        enabled = enabled,
        showPasswordContentDescription = if (locale == AdministrativeLocale.ZhCn) "显示密码" else "Show password",
        hidePasswordContentDescription = if (locale == AdministrativeLocale.ZhCn) "隐藏密码" else "Hide password",
        modifier = Modifier.fillMaxWidth().padding(
            horizontal = if (inset) theme.components.settings.horizontalInset else theme.spacing.none,
            vertical = theme.components.settings.verticalInset,
        ),
    )
}

@Composable
internal fun <T> EnumChoiceRow(
    label: AdministrativeCopy,
    values: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    locale: AdministrativeLocale,
    enabled: Boolean = true,
    parent: String? = LocalWarmPageSheetTitle.current,
    valueText: (T) -> String,
) {
    val title = label.text(locale)
    val icon = when (label) {
        AdministrativeCopy.Encryption -> WarmSettingsIcons.Security
        AdministrativeCopy.InterfaceLanguage -> WarmSettingsIcons.Language
        AdministrativeCopy.Role -> WarmSettingsIcons.Administration
        AdministrativeCopy.AccountStatus -> WarmSettingsIcons.Account
        else -> WarmSettingsIcons.Users
    }
    var choosing by remember(label) { mutableStateOf(false) }
    WarmSettingsNavigationRow(
        title = title, status = valueText(selected), icon = icon, enabled = enabled,
        onClick = { choosing = true },
        modifier = Modifier.testTag("administrative-choice-${label.name}"),
    )
    AdministrativeDivider(afterIcon = true)
    if (choosing) WarmSettingsChoiceSheet(
        title = title,
        options = values.mapIndexed { index, item ->
            WarmSettingsChoice("${label.name}-$index", item, valueText(item), enabled = enabled, icon = icon)
        },
        selected = selected, onSelect = onSelect,
        onDismissRequest = { choosing = false },
        parentLabel = parent,
    )
}
