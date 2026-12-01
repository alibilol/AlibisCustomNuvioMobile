package com.nuvio.app.features.backup

import com.nuvio.app.features.addons.AddonBackupEntry
import com.nuvio.app.features.library.LibraryItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsBackupFormatTest {
    private fun encode(backup: SettingsBackupFile): String =
        settingsBackupJson.encodeToString(SettingsBackupFile.serializer(), backup)

    @Test
    fun roundTripKeepsSections() {
        val backup = SettingsBackupFile(
            platform = "mobile",
            appVersion = "1.0.0",
            addons = listOf(
                AddonBackupEntry(url = "https://v3-cinemeta.strem.io/manifest.json", enabled = true),
                AddonBackupEntry(url = "https://example.com/manifest.json", name = "Mine", enabled = false),
            ),
            plugins = PluginsBackup(repositories = listOf("https://repo.example/manifest.json"), scrapers = mapOf("a" to false)),
            library = listOf(LibraryItem(id = "tt11041332", type = "series", name = "Yellowjackets", savedAtEpochMs = 5L)),
        )

        val parsed = assertIs<SettingsBackupParseResult.Valid>(parseSettingsBackup(encode(backup), "mobile")).backup

        assertEquals(backup.addons, parsed.addons)
        assertEquals(backup.plugins, parsed.plugins)
        assertEquals(backup.library, parsed.library)
        assertNull(parsed.secrets)
        assertFalse(parsed.includesSecrets)
    }

    @Test
    fun absentSectionsStayAbsent() {
        val text = encode(SettingsBackupFile(platform = "mobile"))

        assertFalse(text.contains("\"library\""), "unset sections are not written")
        assertFalse(text.contains("\"secrets\""))
        val parsed = assertIs<SettingsBackupParseResult.Valid>(parseSettingsBackup(text, "mobile")).backup
        assertNull(parsed.library)
        assertNull(parsed.watchProgress)
        assertNull(parsed.addons)
    }

    @Test
    fun backupFromTheOtherAppIsRejected() {
        val text = encode(SettingsBackupFile(platform = "desktop"))

        val result = assertIs<SettingsBackupParseResult.WrongApp>(parseSettingsBackup(text, "mobile"))
        assertEquals("desktop", result.filePlatform)
    }

    @Test
    fun newerFormatIsRejected() {
        val text = encode(SettingsBackupFile(platform = "mobile", formatVersion = SETTINGS_BACKUP_FORMAT_VERSION + 1))

        assertIs<SettingsBackupParseResult.NewerFormat>(parseSettingsBackup(text, "mobile"))
    }

    @Test
    fun otherFilesAreNotBackups() {
        assertIs<SettingsBackupParseResult.NotABackup>(parseSettingsBackup("not json", "mobile"))
        assertIs<SettingsBackupParseResult.NotABackup>(parseSettingsBackup("{\"hello\":1}", "mobile"))
        assertIs<SettingsBackupParseResult.NotABackup>(
            parseSettingsBackup("{\"format\":\"something-else\",\"platform\":\"mobile\"}", "mobile"),
        )
    }

    @Test
    fun unknownFieldsFromNewerMinorVersionsAreIgnored() {
        val text = """{"format":"$SETTINGS_BACKUP_FORMAT","format_version":1,"platform":"mobile","future_field":true}"""

        assertIs<SettingsBackupParseResult.Valid>(parseSettingsBackup(text, "mobile"))
    }

    @Test
    fun secretsAreWrittenOnlyWhenPresent() {
        val text = encode(
            SettingsBackupFile(
                platform = "mobile",
                includesSecrets = true,
                secrets = SecretsBackup(credentials = mapOf("tmdb" to "key")),
            ),
        )

        val parsed = assertIs<SettingsBackupParseResult.Valid>(parseSettingsBackup(text, "mobile")).backup
        assertTrue(parsed.includesSecrets)
        assertEquals(mapOf("tmdb" to "key"), parsed.secrets?.credentials)
    }

    @Test
    fun fileNameIncludesAppAndDate() {
        assertEquals("nuvio-mobile-settings-2026-12-01.json", settingsBackupFileName("mobile", "2026-12-01"))
    }
}
