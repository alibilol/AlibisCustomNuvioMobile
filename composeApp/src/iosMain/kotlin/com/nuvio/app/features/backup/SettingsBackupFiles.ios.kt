package com.nuvio.app.features.backup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState

// iOS document pickers are not implemented yet; the settings screen explains this when used.

@Composable
internal actual fun rememberSettingsBackupExporter(
    onResult: (Result<Boolean>) -> Unit,
): (fileName: String, content: String) -> Unit {
    val latestResult = rememberUpdatedState(onResult)
    return { _, _ -> latestResult.value(Result.failure(UnsupportedOperationException())) }
}

@Composable
internal actual fun rememberSettingsBackupImporter(
    onResult: (Result<String?>) -> Unit,
): () -> Unit {
    val latestResult = rememberUpdatedState(onResult)
    return { latestResult.value(Result.failure(UnsupportedOperationException())) }
}
