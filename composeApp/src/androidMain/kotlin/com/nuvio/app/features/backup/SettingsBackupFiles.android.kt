package com.nuvio.app.features.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val BACKUP_MIME_TYPE = "application/json"

@Composable
internal actual fun rememberSettingsBackupExporter(
    onResult: (Result<Boolean>) -> Unit,
): (fileName: String, content: String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    // Holds the export until the user has picked a location.
    val pendingContent = remember { arrayOfNulls<String>(1) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BACKUP_MIME_TYPE),
    ) { uri ->
        val content = pendingContent[0]
        pendingContent[0] = null
        if (uri == null || content == null) {
            latestResult.value(Result.success(false))
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                        output.write(content.encodeToByteArray())
                    }
                    true
                }
            }
            latestResult.value(result)
        }
    }
    return { fileName, content ->
        pendingContent[0] = content
        launcher.launch(fileName)
    }
}

@Composable
internal actual fun rememberSettingsBackupImporter(
    onResult: (Result<String?>) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            latestResult.value(Result.success(null))
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= MAX_SETTINGS_BACKUP_BYTES) { "Backup file is too large" }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray().decodeToString()
                    }
                }
            }
            latestResult.value(result)
        }
    }
    // Some file managers label .json files as text or octet-stream, so accept those too.
    return { launcher.launch(arrayOf(BACKUP_MIME_TYPE, "text/plain", "application/octet-stream")) }
}
