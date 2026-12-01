package com.nuvio.app.features.backup

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.sync.ProfileSettingsSync
import com.nuvio.app.core.sync.ProviderCredentialIds
import com.nuvio.app.core.sync.ProviderCredentialSync
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.CollectionSyncService
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.details.SeasonViewMode
import com.nuvio.app.features.details.SeasonViewModeStorage
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsSyncService
import com.nuvio.app.features.home.SyncHomeCatalogPayload
import com.nuvio.app.features.library.LibraryDisplaySettingsRepository
import com.nuvio.app.features.library.LibraryDisplaySettingsStorage
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.p2p.P2pCacheSize
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pTorrentProfile
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.EpisodeShuffleStorage
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.watched.WatchedClock
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.serialization.builtins.ListSerializer

/** What happened to one part of a backup during import. */
internal enum class BackupSection {
    Settings,
    Addons,
    Plugins,
    HomeLayout,
    Collections,
    DeviceSettings,
    Secrets,
    MediaServers,
    Library,
    WatchProgress,
    Watched,
}

internal sealed interface BackupSectionOutcome {
    val section: BackupSection

    data class Restored(override val section: BackupSection, val count: Int? = null) : BackupSectionOutcome
    data class Skipped(override val section: BackupSection, val reason: SkipReason) : BackupSectionOutcome
    data class Failed(override val section: BackupSection) : BackupSectionOutcome
}

internal enum class SkipReason {
    /** The library or watch history is tracked by Trakt, Simkl or MDBList on this device. */
    TrackedExternally,

    /** This profile uses the primary profile's addons. */
    UsesPrimaryProfileAddons,
}

internal sealed interface SettingsBackupImportResult {
    data class Imported(
        val outcomes: List<BackupSectionOutcome>,
        /** False when not signed in: changes were applied on this device only. */
        val syncedToAccount: Boolean,
    ) : SettingsBackupImportResult

    data object NotABackup : SettingsBackupImportResult
    data class WrongApp(val filePlatform: String) : SettingsBackupImportResult
    data class NewerFormat(val formatVersion: Int) : SettingsBackupImportResult
}

/**
 * Exports the active profile's settings, addons, plugins, layout and integrations to a JSON file,
 * and imports such a file back. Imported data goes through each feature's normal save path, so
 * everything that syncs through the Nuvio account is pushed and reaches other signed-in devices.
 */
internal object SettingsBackupService {
    private val log = Logger.withTag("SettingsBackup")

    /** "mobile" or "desktop": backups only import into the app that wrote them. */
    private const val platform: String = SETTINGS_BACKUP_PLATFORM

    fun suggestedFileName(): String = settingsBackupFileName(platform, CurrentDateProvider.todayIsoDate())

    suspend fun export(includeSecrets: Boolean): String {
        PluginRepository.initialize()
        val library = LibraryRepository.takeIf { it.isTrackedByNuvio() }?.exportBackupItems()
        val trackedWatchHistory = WatchProgressRepository.isTrackedByNuvio() && WatchedRepository.isTrackedByNuvio()
        val backup = SettingsBackupFile(
            platform = platform,
            appVersion = AppVersionConfig.VERSION_NAME,
            exportedAtEpochMs = WatchedClock.nowEpochMs(),
            includesSecrets = includeSecrets,
            settings = ProfileSettingsSync.exportBackupSettings(),
            addons = AddonRepository.exportBackupEntries(),
            plugins = exportPlugins(),
            homeCatalogs = settingsBackupJson.encodeToJsonElement(
                SyncHomeCatalogPayload.serializer(),
                HomeCatalogSettingsRepository.exportToSyncPayload(),
            ),
            collections = settingsBackupJson.parseToJsonElement(CollectionRepository.exportToJson()),
            deviceSettings = exportDeviceSettings(),
            library = library,
            watchProgress = WatchProgressRepository.exportBackupEntries().takeIf { trackedWatchHistory },
            watched = WatchedRepository.exportBackupItems().takeIf { trackedWatchHistory },
            secrets = if (includeSecrets) exportSecrets() else null,
        )
        return settingsBackupJson.encodeToString(SettingsBackupFile.serializer(), backup)
    }

    suspend fun import(text: String): SettingsBackupImportResult {
        val backup = when (val parsed = parseSettingsBackup(text, platform)) {
            is SettingsBackupParseResult.Valid -> parsed.backup
            SettingsBackupParseResult.NotABackup -> return SettingsBackupImportResult.NotABackup
            is SettingsBackupParseResult.WrongApp -> return SettingsBackupImportResult.WrongApp(parsed.filePlatform)
            is SettingsBackupParseResult.NewerFormat -> return SettingsBackupImportResult.NewerFormat(parsed.formatVersion)
        }
        val outcomes = mutableListOf<BackupSectionOutcome>()
        suspend fun section(section: BackupSection, block: suspend () -> BackupSectionOutcome) {
            outcomes += runCatching { block() }.getOrElse { error ->
                log.e(error) { "Importing $section failed" }
                BackupSectionOutcome.Failed(section)
            }
        }

        // Settings first: they include the library / watch-history source preferences that decide
        // below whether Nuvio's own library and history are restored.
        backup.settings?.let { settings ->
            section(BackupSection.Settings) {
                if (ProfileSettingsSync.importBackupSettings(settings)) {
                    BackupSectionOutcome.Restored(BackupSection.Settings)
                } else {
                    BackupSectionOutcome.Failed(BackupSection.Settings)
                }
            }
        }
        backup.secrets?.let { secrets ->
            section(BackupSection.Secrets) {
                importCredentials(secrets.credentials)
                BackupSectionOutcome.Restored(BackupSection.Secrets, secrets.credentials.size)
            }
            if (secrets.mediaServers.isNotEmpty()) {
                section(BackupSection.MediaServers) {
                    BackupSectionOutcome.Restored(
                        BackupSection.MediaServers,
                        ServerRepository.importBackupServers(secrets.mediaServers),
                    )
                }
            }
        }
        backup.addons?.let { addons ->
            section(BackupSection.Addons) {
                if (AddonRepository.replaceFromBackup(addons)) {
                    BackupSectionOutcome.Restored(BackupSection.Addons, addons.size)
                } else {
                    BackupSectionOutcome.Skipped(BackupSection.Addons, SkipReason.UsesPrimaryProfileAddons)
                }
            }
        }
        backup.plugins?.let { plugins ->
            section(BackupSection.Plugins) {
                importPlugins(plugins)
                BackupSectionOutcome.Restored(BackupSection.Plugins, plugins.repositories.size)
            }
        }
        backup.homeCatalogs?.let { homeCatalogs ->
            section(BackupSection.HomeLayout) {
                val payload = settingsBackupJson.decodeFromJsonElement(SyncHomeCatalogPayload.serializer(), homeCatalogs)
                HomeCatalogSettingsRepository.applyFromRemote(payload)
                HomeCatalogSettingsSyncService.triggerPush()
                BackupSectionOutcome.Restored(BackupSection.HomeLayout)
            }
        }
        backup.collections?.let { collectionsJson ->
            section(BackupSection.Collections) {
                val collections = settingsBackupJson.decodeFromJsonElement(
                    ListSerializer(Collection.serializer()),
                    collectionsJson,
                )
                CollectionRepository.applyFromRemote(collections, collectionsJson)
                CollectionSyncService.triggerPush()
                BackupSectionOutcome.Restored(BackupSection.Collections, collections.size)
            }
        }
        backup.deviceSettings?.let { deviceSettings ->
            section(BackupSection.DeviceSettings) {
                importDeviceSettings(deviceSettings)
                BackupSectionOutcome.Restored(BackupSection.DeviceSettings)
            }
        }
        backup.library?.let { items ->
            section(BackupSection.Library) {
                if (LibraryRepository.isTrackedByNuvio()) {
                    BackupSectionOutcome.Restored(BackupSection.Library, LibraryRepository.importBackupItems(items))
                } else {
                    BackupSectionOutcome.Skipped(BackupSection.Library, SkipReason.TrackedExternally)
                }
            }
        }
        backup.watchProgress?.let { entries ->
            section(BackupSection.WatchProgress) {
                if (WatchProgressRepository.isTrackedByNuvio()) {
                    BackupSectionOutcome.Restored(
                        BackupSection.WatchProgress,
                        WatchProgressRepository.importBackupEntries(entries),
                    )
                } else {
                    BackupSectionOutcome.Skipped(BackupSection.WatchProgress, SkipReason.TrackedExternally)
                }
            }
        }
        backup.watched?.let { items ->
            section(BackupSection.Watched) {
                if (WatchedRepository.isTrackedByNuvio()) {
                    BackupSectionOutcome.Restored(BackupSection.Watched, WatchedRepository.importBackupItems(items))
                } else {
                    BackupSectionOutcome.Skipped(BackupSection.Watched, SkipReason.TrackedExternally)
                }
            }
        }

        val authState = AuthRepository.state.value
        return SettingsBackupImportResult.Imported(
            outcomes = outcomes,
            syncedToAccount = authState is AuthState.Authenticated && !authState.isAnonymous,
        )
    }

    private fun exportPlugins(): PluginsBackup {
        val state = PluginRepository.uiState.value
        return PluginsBackup(
            enabled = state.pluginsEnabled,
            groupStreamsByRepository = state.groupStreamsByRepository,
            repositories = state.repositories.map { it.manifestUrl },
            scrapers = state.scrapers.associate { it.id to it.enabled },
        )
    }

    private suspend fun importPlugins(backup: PluginsBackup) {
        PluginRepository.initialize()
        val current = PluginRepository.uiState.value.repositories.map { it.manifestUrl }
        current.filterNot(backup.repositories::contains).forEach(PluginRepository::removeRepository)
        backup.repositories.filterNot(current::contains).forEach { url ->
            PluginRepository.addRepository(url)
        }
        PluginRepository.setPluginsEnabled(backup.enabled)
        PluginRepository.setGroupStreamsByRepository(backup.groupStreamsByRepository)
        PluginRepository.uiState.value.scrapers.forEach { scraper ->
            val enabled = backup.scrapers[scraper.id] ?: return@forEach
            if (enabled != scraper.enabled) PluginRepository.toggleScraper(scraper.id, enabled)
        }
    }

    private fun exportDeviceSettings(): DeviceSettingsBackup {
        P2pSettingsRepository.ensureLoaded()
        val p2p = P2pSettingsRepository.uiState.value
        return DeviceSettingsBackup(
            libraryDisplay = LibraryDisplaySettingsStorage.loadPayload()?.takeIf { it.isNotBlank() },
            episodeShuffle = EpisodeShuffleStorage.load(ProfileRepository.activeProfileId)?.takeIf { it.isNotBlank() },
            seasonViewMode = SeasonViewModeStorage.load()?.let(SeasonViewMode::persist),
            p2p = P2pBackup(
                enabled = p2p.p2pEnabled,
                enableUpload = p2p.enableUpload,
                hideTorrentStats = p2p.hideTorrentStats,
                torrentProfile = p2p.torrentProfile.name,
                cacheSize = p2p.cacheSize.name,
            ),
        )
    }

    private fun importDeviceSettings(backup: DeviceSettingsBackup) {
        backup.libraryDisplay?.let { payload ->
            LibraryDisplaySettingsStorage.savePayload(payload)
            LibraryDisplaySettingsRepository.onProfileChanged()
        }
        backup.episodeShuffle?.let { payload ->
            EpisodeShuffleStorage.save(ProfileRepository.activeProfileId, payload)
            EpisodeShuffleRepository.onProfileChanged()
        }
        backup.seasonViewMode?.let(SeasonViewMode::parse)?.let(SeasonViewModeStorage::save)
        backup.p2p?.let { p2p ->
            P2pSettingsRepository.ensureLoaded()
            P2pSettingsRepository.setP2pEnabled(p2p.enabled)
            P2pSettingsRepository.setEnableUpload(p2p.enableUpload)
            P2pSettingsRepository.setHideTorrentStats(p2p.hideTorrentStats)
            P2pTorrentProfile.entries.firstOrNull { it.name == p2p.torrentProfile }
                ?.let(P2pSettingsRepository::setTorrentProfile)
            P2pCacheSize.entries.firstOrNull { it.name == p2p.cacheSize }
                ?.let(P2pSettingsRepository::setCacheSize)
        }
    }

    private fun exportSecrets(): SecretsBackup {
        PlayerSettingsRepository.ensureLoaded()
        val snapshot = ProviderCredentialSync.buildSnapshot(
            profileId = ProfileRepository.activeProfileId,
            debrid = DebridSettingsRepository.snapshot(),
            tmdb = TmdbSettingsRepository.snapshot(),
            mdbList = MdbListSettingsRepository.snapshot(),
            player = PlayerSettingsRepository.uiState.value,
        )
        return SecretsBackup(
            credentials = snapshot.values
                .filter { it.value.isNotBlank() }
                .associate { it.provider to it.value },
            mediaServers = ServerRepository.exportBackupServers(),
        )
    }

    /** Restores keys through the normal setters, which sync them to the account. */
    private fun importCredentials(credentials: Map<String, String>) {
        credentials.forEach { (provider, value) ->
            when {
                provider.startsWith("debrid:") ->
                    DebridSettingsRepository.setProviderApiKey(provider.substringAfter("debrid:"), value)
                provider == ProviderCredentialIds.TMDB -> TmdbSettingsRepository.setApiKey(value)
                provider == ProviderCredentialIds.MDBLIST -> MdbListSettingsRepository.setApiKey(value)
                provider == ProviderCredentialIds.ANIMESKIP -> PlayerSettingsRepository.setAnimeSkipClientId(value)
                provider == ProviderCredentialIds.INTRODB -> PlayerSettingsRepository.setIntroDbApiKey(value)
            }
        }
    }
}
