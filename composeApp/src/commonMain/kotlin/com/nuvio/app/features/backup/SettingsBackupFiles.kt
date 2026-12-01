package com.nuvio.app.features.backup

import androidx.compose.runtime.Composable

/**
 * Returns a function that asks the user where to save a backup file and writes [content] there.
 * [onResult] receives true when saved, false when the user cancelled, or a failure.
 */
@Composable
internal expect fun rememberSettingsBackupExporter(
    onResult: (Result<Boolean>) -> Unit,
): (fileName: String, content: String) -> Unit

/**
 * Returns a function that asks the user to pick a backup file and reads it.
 * [onResult] receives the file's text, null when the user cancelled, or a failure.
 */
@Composable
internal expect fun rememberSettingsBackupImporter(
    onResult: (Result<String?>) -> Unit,
): () -> Unit

/** Backups are small JSON files; anything far larger is not a Nuvio backup. */
internal const val MAX_SETTINGS_BACKUP_BYTES = 50 * 1024 * 1024
