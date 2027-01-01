package com.ermao.library.features.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.ermao.library.R
import com.ermao.library.bootstrap.SetupFieldError
import com.ermao.library.bootstrap.SetupFormState
import com.ermao.library.features.servers.PrimaryActionButton
import com.ermao.library.shared.modules.servers.domain.ServerProfile
import com.ermao.library.ui.theme.WarmPageThemeValues
import com.ermao.library.ui.components.WarmPageToolbarIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    profile: ServerProfile,
    form: SetupFormState,
    isSubmitting: Boolean,
    operationErrorCode: String?,
    onNameChanged: (String) -> Unit,
    onAccountChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onConfirmationChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onSwitchServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = WarmPageThemeValues
    var passwordVisible by remember { mutableStateOf(false) }
    Scaffold(
        modifier = modifier,
        containerColor = theme.colors.canvas,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.setup_title)) },
                navigationIcon = {
                    WarmPageToolbarIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.navigate_back), onSwitchServer, enabled = !isSubmitting)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = theme.spacing.three, vertical = theme.spacing.three),
            verticalArrangement = Arrangement.spacedBy(theme.spacing.two),
        ) {
            Text(stringResource(R.string.setup_heading), style = theme.typography.display)
            ServerIdentity(profile.displayName, profile.baseUrl.value)
            SetupTextField(
                value = form.name,
                onValueChange = onNameChanged,
                label = stringResource(R.string.setup_name_label),
                error = form.nameError?.setupErrorText(),
                enabled = !isSubmitting,
                contentType = ContentType.PersonFullName,
            )
            SetupTextField(
                value = form.account,
                onValueChange = onAccountChanged,
                label = stringResource(R.string.setup_account_label),
                error = form.accountError?.setupErrorText(),
                enabled = !isSubmitting,
                contentType = ContentType.Username,
                keyboardType = KeyboardType.Text,
            )
            PasswordField(
                value = form.password,
                onValueChange = onPasswordChanged,
                label = stringResource(R.string.setup_password_label),
                placeholder = stringResource(R.string.setup_password_placeholder),
                error = form.passwordError?.setupErrorText(),
                enabled = !isSubmitting,
                visible = passwordVisible,
                onToggleVisibility = { passwordVisible = !passwordVisible },
            )
            PasswordField(
                value = form.passwordConfirmation,
                onValueChange = onConfirmationChanged,
                label = stringResource(R.string.setup_password_confirmation_label),
                error = form.confirmationError?.setupErrorText(),
                enabled = !isSubmitting,
                visible = passwordVisible,
                onToggleVisibility = { passwordVisible = !passwordVisible },
                onDone = onSubmit,
            )
            if (operationErrorCode != null) {
                Text(
                    stringResource(R.string.setup_failed_message),
                    color = MaterialTheme.colorScheme.error,
                    style = theme.typography.callout,
                )
            }
            PrimaryActionButton(
                label = stringResource(if (isSubmitting) R.string.setup_in_progress else R.string.setup_action),
                onClick = onSubmit,
                enabled = !isSubmitting,
                loading = isSubmitting,
                modifier = Modifier.fillMaxWidth().testTag("setup-submit"),
            )
        }
    }
}

@Composable
private fun ServerIdentity(name: String, url: String) {
    val theme = WarmPageThemeValues
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.spacing.one)) {
        Icon(Icons.Outlined.Dns, null, tint = theme.colors.textSecondary)
        Column {
            Text(name, style = theme.typography.headline)
            Text(url.removePrefix("https://").removePrefix("http://"), color = theme.colors.textSecondary)
        }
    }
}

@Composable
private fun SetupTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    error: String?,
    enabled: Boolean,
    contentType: ContentType,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth().semantics { this.contentType = contentType },
        enabled = enabled,
        label = { Text(label) },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Next),
    )
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    error: String?,
    enabled: Boolean,
    visible: Boolean,
    onToggleVisibility: () -> Unit,
    placeholder: String? = null,
    onDone: (() -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
        enabled = enabled,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = onToggleVisibility) {
                Icon(
                    if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    stringResource(if (visible) R.string.login_hide_password else R.string.login_show_password),
                )
            }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
    )
}

@Composable
private fun SetupFieldError.setupErrorText(): String = stringResource(
    when (this) {
        SetupFieldError.Required -> R.string.setup_error_required
        SetupFieldError.InvalidAccount -> R.string.setup_error_account
        SetupFieldError.PasswordTooShort -> R.string.setup_error_password_length
        SetupFieldError.PasswordMismatch -> R.string.setup_error_password_mismatch
        SetupFieldError.Rejected -> R.string.setup_error_rejected
    },
)
