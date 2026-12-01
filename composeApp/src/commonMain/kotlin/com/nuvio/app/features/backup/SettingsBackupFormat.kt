package com.nuvio.app.features.backup

import com.nuvio.app.features.addons.AddonBackupEntry
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.servers.SyncedServer
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal const val SETTINGS_BACKUP_FORMAT = "nuvio-settings-backup"
internal const val SETTINGS_BACKUP_FORMAT_VERSION = 1

/** This app's identity in backup files; a backup only imports into the app that wrote it. */
internal const val SETTINGS_BACKUP_PLATFORM = "mobile"

/**
 * A Nuvio settings backup file. Every section is optional so older or partial files still import;
 * sections absent from a file are left unchanged on import.
 */
@Serializable
internal data class SettingsBackupFile(
    val format: String = SETTINGS_BACKUP_FORMAT,
    @SerialName("format_version") val formatVersion: Int = SETTINGS_BACKUP_FORMAT_VERSION,
    /** The app that wrote the file ("mobile" or "desktop"); files only import into the same app. */
    val platform: String,
    @SerialName("app_version") val appVersion: String = "",
    @SerialName("exported_at_epoch_ms") val exportedAtEpochMs: Long = 0L,
    @SerialName("includes_secrets") val includesSecrets: Boolean = false,
    /** Synced profile settings (theme, player, metadata, tracking, layout...), without credentials. */
    val settings: JsonObject? = null,
    val addons: List<AddonBackupEntry>? = null,
    val plugins: PluginsBackup? = null,
    @SerialName("home_catalogs") val homeCatalogs: JsonElement? = null,
    val collections: JsonElement? = null,
    @SerialName("device_settings") val deviceSettings: DeviceSettingsBackup? = null,
    /** Present only when the library is kept by Nuvio (not Trakt, Simkl or MDBList). */
    val library: List<LibraryItem>? = null,
    /** Present only when watch history is kept by Nuvio sync. */
    @SerialName("watch_progress") val watchProgress: List<WatchProgressEntry>? = null,
    /** Present only when watch history is kept by Nuvio sync. */
    val watched: List<WatchedItem>? = null,
    /** API keys and media-server sign-ins; present only when the user chose to include them. */
    val secrets: SecretsBackup? = null,
)

@Serializable
internal data class PluginsBackup(
    val enabled: Boolean = true,
    @SerialName("group_streams_by_repository") val groupStreamsByRepository: Boolean = false,
    val repositories: List<String> = emptyList(),
    /** Scraper id -> enabled. */
    val scrapers: Map<String, Boolean> = emptyMap(),
)

/** Settings that are stored only on the device (not synced through the account). */
@Serializable
internal data class DeviceSettingsBackup(
    @SerialName("library_display") val libraryDisplay: String? = null,
    @SerialName("episode_shuffle") val episodeShuffle: String? = null,
    @SerialName("season_view_mode") val seasonViewMode: String? = null,
    val p2p: P2pBackup? = null,
    /** Desktop only. */
    @SerialName("discord_rich_presence") val discordRichPresence: Boolean? = null,
    /** Desktop only, when the renderer is not controlled by a launch option. */
    @SerialName("use_opengl_renderer") val useOpenGlRenderer: Boolean? = null,
)

@Serializable
internal data class P2pBackup(
    val enabled: Boolean,
    @SerialName("enable_upload") val enableUpload: Boolean,
    @SerialName("hide_torrent_stats") val hideTorrentStats: Boolean,
    @SerialName("torrent_profile") val torrentProfile: String,
    @SerialName("cache_size") val cacheSize: String,
)

@Serializable
internal data class SecretsBackup(
    /** Provider id (e.g. "tmdb", "debrid:torbox") -> key. Blank values are omitted. */
    val credentials: Map<String, String> = emptyMap(),
    @SerialName("media_servers") val mediaServers: List<SyncedServer> = emptyList(),
)

internal val settingsBackupJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    prettyPrint = true
}

internal sealed interface SettingsBackupParseResult {
    data class Valid(val backup: SettingsBackupFile) : SettingsBackupParseResult
    data object NotABackup : SettingsBackupParseResult
    data class WrongApp(val filePlatform: String) : SettingsBackupParseResult
    data class NewerFormat(val formatVersion: Int) : SettingsBackupParseResult
}

/** Validates a backup file's text for import into the app identified by [platform]. */
internal fun parseSettingsBackup(text: String, platform: String): SettingsBackupParseResult {
    val backup = runCatching {
        settingsBackupJson.decodeFromString(SettingsBackupFile.serializer(), text)
    }.getOrNull() ?: return SettingsBackupParseResult.NotABackup
    return when {
        backup.format != SETTINGS_BACKUP_FORMAT -> SettingsBackupParseResult.NotABackup
        backup.formatVersion > SETTINGS_BACKUP_FORMAT_VERSION ->
            SettingsBackupParseResult.NewerFormat(backup.formatVersion)
        !backup.platform.equals(platform, ignoreCase = true) ->
            SettingsBackupParseResult.WrongApp(backup.platform)
        else -> SettingsBackupParseResult.Valid(backup)
    }
}

/** Suggested file name, e.g. "nuvio-mobile-settings-2026-12-01.json". */
internal fun settingsBackupFileName(platform: String, isoDate: String): String =
    "nuvio-$platform-settings-$isoDate.json"
