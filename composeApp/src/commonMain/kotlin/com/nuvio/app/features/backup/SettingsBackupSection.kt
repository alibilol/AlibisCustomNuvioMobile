package com.nuvio.app.features.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSection
import com.nuvio.app.features.settings.SettingsSwitchRow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.settingsBackupContent(isTablet: Boolean) {
    item {
        SettingsBackupSection(isTablet = isTablet)
    }
}

private sealed interface BackupStatus {
    data object Idle : BackupStatus
    data object Working : BackupStatus
    data class Message(val text: StringResource) : BackupStatus
}

@Composable
private fun SettingsBackupSection(isTablet: Boolean) {
    val scope = rememberCoroutineScope()
    var includeSecrets by rememberSaveable { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf<BackupStatus>(BackupStatus.Idle) }
    var importStatus by remember { mutableStateOf<BackupStatus>(BackupStatus.Idle) }
    var pendingImport by remember { mutableStateOf<String?>(null) }
    var importResult by remember { mutableStateOf<SettingsBackupImportResult?>(null) }

    val exporter = rememberSettingsBackupExporter { result ->
        exportStatus = result.fold(
            onSuccess = { saved -> if (saved) BackupStatus.Message(Res.string.settings_backup_export_done) else BackupStatus.Idle },
            onFailure = { error -> BackupStatus.Message(error.unsupportedOr(Res.string.settings_backup_export_failed)) },
        )
    }
    val importer = rememberSettingsBackupImporter { result ->
        result.fold(
            onSuccess = { text ->
                importStatus = BackupStatus.Idle
                pendingImport = text
            },
            onFailure = { error ->
                importStatus = BackupStatus.Message(error.unsupportedOr(Res.string.settings_backup_read_failed))
            },
        )
    }

    SettingsSection(
        title = stringResource(Res.string.settings_backup_section),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_backup_include_secrets),
                description = stringResource(Res.string.settings_backup_include_secrets_description),
                checked = includeSecrets,
                isTablet = isTablet,
                onCheckedChange = { includeSecrets = it },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = stringResource(Res.string.settings_backup_export),
                description = exportStatus.description(Res.string.settings_backup_export_description),
                enabled = exportStatus != BackupStatus.Working,
                isTablet = isTablet,
                onClick = {
                    exportStatus = BackupStatus.Working
                    scope.launch {
                        val content = runCatching { SettingsBackupService.export(includeSecrets) }
                        content.fold(
                            onSuccess = { exporter(SettingsBackupService.suggestedFileName(), it) },
                            onFailure = { exportStatus = BackupStatus.Message(Res.string.settings_backup_export_failed) },
                        )
                    }
                },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = stringResource(Res.string.settings_backup_import),
                description = importStatus.description(Res.string.settings_backup_import_description),
                enabled = importStatus != BackupStatus.Working,
                isTablet = isTablet,
                onClick = importer,
            )
        }
    }

    pendingImport?.let { text ->
        ConfirmImportDialog(
            onConfirm = {
                pendingImport = null
                importStatus = BackupStatus.Working
                scope.launch {
                    importResult = SettingsBackupService.import(text)
                    importStatus = BackupStatus.Idle
                }
            },
            onDismiss = { pendingImport = null },
        )
    }
    importResult?.let { result ->
        ImportResultDialog(result = result, onDismiss = { importResult = null })
    }
}

@Composable
private fun BackupStatus.description(default: StringResource): String = when (this) {
    BackupStatus.Idle -> stringResource(default)
    BackupStatus.Working -> stringResource(Res.string.settings_backup_working)
    is BackupStatus.Message -> stringResource(text)
}

private fun Throwable.unsupportedOr(fallback: StringResource): StringResource =
    if (this is UnsupportedOperationException) Res.string.settings_backup_unsupported else fallback

@Composable
private fun ConfirmImportDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_backup_confirm_title),
    ) {
        Text(
            text = stringResource(Res.string.settings_backup_confirm_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.nuvio.colors.textMuted,
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.settings_backup_confirm_import),
                onClick = onConfirm,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun ImportResultDialog(result: SettingsBackupImportResult, onDismiss: () -> Unit) {
    val title = if (result is SettingsBackupImportResult.Imported) {
        Res.string.settings_backup_result_title
    } else {
        Res.string.settings_backup_error_title
    }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(title)) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
            when (result) {
                is SettingsBackupImportResult.Imported -> {
                    result.outcomes.forEach { outcome -> ResultLine(outcome.text()) }
                    if (!result.syncedToAccount) {
                        ResultLine(stringResource(Res.string.settings_backup_result_not_signed_in))
                    }
                }
                SettingsBackupImportResult.NotABackup ->
                    ResultLine(stringResource(Res.string.settings_backup_error_not_backup))
                is SettingsBackupImportResult.WrongApp ->
                    ResultLine(stringResource(Res.string.settings_backup_error_wrong_app, result.filePlatform.appLabel()))
                is SettingsBackupImportResult.NewerFormat ->
                    ResultLine(stringResource(Res.string.settings_backup_error_newer))
            }
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.settings_backup_result_close),
                onClick = onDismiss,
                style = DialogButtonStyle.Primary,
            )
        }
    }
}

@Composable
private fun ResultLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.nuvio.colors.textMuted,
    )
}

@Composable
private fun BackupSectionOutcome.text(): String {
    val name = stringResource(section.label())
    return when (this) {
        is BackupSectionOutcome.Restored -> count?.let {
            stringResource(Res.string.settings_backup_outcome_restored_count, name, it)
        } ?: stringResource(Res.string.settings_backup_outcome_restored, name)
        is BackupSectionOutcome.Skipped -> when (reason) {
            SkipReason.TrackedExternally -> stringResource(Res.string.settings_backup_outcome_skipped_external, name)
            SkipReason.UsesPrimaryProfileAddons ->
                stringResource(Res.string.settings_backup_outcome_skipped_primary_addons, name)
        }
        is BackupSectionOutcome.Failed -> stringResource(Res.string.settings_backup_outcome_failed, name)
    }
}

private fun BackupSection.label(): StringResource = when (this) {
    BackupSection.Settings -> Res.string.settings_backup_section_settings
    BackupSection.Addons -> Res.string.settings_backup_section_addons
    BackupSection.Plugins -> Res.string.settings_backup_section_plugins
    BackupSection.HomeLayout -> Res.string.settings_backup_section_home_layout
    BackupSection.Collections -> Res.string.settings_backup_section_collections
    BackupSection.DeviceSettings -> Res.string.settings_backup_section_device_settings
    BackupSection.Secrets -> Res.string.settings_backup_section_secrets
    BackupSection.MediaServers -> Res.string.settings_backup_section_media_servers
    BackupSection.Library -> Res.string.settings_backup_section_library
    BackupSection.WatchProgress -> Res.string.settings_backup_section_watch_progress
    BackupSection.Watched -> Res.string.settings_backup_section_watched
}

private fun String.appLabel(): String = when (lowercase()) {
    "mobile" -> "Mobile"
    "desktop" -> "Desktop"
    else -> this
}
