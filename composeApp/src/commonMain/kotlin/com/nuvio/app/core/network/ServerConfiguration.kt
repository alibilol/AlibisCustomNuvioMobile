package com.nuvio.app.core.network

import com.nuvio.app.core.build.AppFeaturePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ServerCapabilities(
    val emailPasswordAuth: Boolean,
    val tvLogin: Boolean,
    val watchParty: Boolean = false,
)

data class ServerConfiguration(
    val backendUrl: String,
    val publishableKey: String,
    val capabilities: ServerCapabilities,
    val isCustom: Boolean,
    val discoveryUrl: String? = null,
    val fallbackBackendUrl: String? = null,
) {
    val isSecure: Boolean
        get() = backendUrl.startsWith("https://", ignoreCase = true)

    val isPublicHost: Boolean
        get() = isPublicServerHost(backendUrl)
}

object ServerConfigurationRepository {
    /** True when this build is locked to one server (see [lockedConfiguration]): no server menu. */
    val isLocked: Boolean = lockedConfiguration() != null

    private val _active = MutableStateFlow(loadActiveConfiguration())
    val active: StateFlow<ServerConfiguration> = _active.asStateFlow()

    fun saveCustom(configuration: ServerConfiguration): Boolean {
        if (isLocked) return false
        if (!AppFeaturePolicy.customServerConnectionsEnabled) return false
        if (!ServerConfigurationStorage.saveCustom(configuration)) return false
        _active.value = configuration
        return true
    }

    fun useOfficial(): Boolean {
        if (isLocked) return false
        if (!ServerConfigurationStorage.useOfficial()) return false
        _active.value = officialConfiguration()
        return true
    }

    private fun loadActiveConfiguration(): ServerConfiguration {
        lockedConfiguration()?.let { return it }
        if (!AppFeaturePolicy.customServerConnectionsEnabled) return officialConfiguration()
        return ServerConfigurationStorage.loadCustom() ?: officialConfiguration()
    }
}

internal fun officialConfiguration() = ServerConfiguration(
    backendUrl = SupabaseConfig.URL.trim().trimEnd('/'),
    publishableKey = SupabaseConfig.ANON_KEY.trim(),
    capabilities = ServerCapabilities(
        emailPasswordAuth = true,
        tvLogin = true,
        watchParty = true,
    ),
    isCustom = false,
    fallbackBackendUrl = SupabaseConfig.FALLBACK_URL.trim().trimEnd('/').takeIf { it.isNotBlank() },
)

/**
 * The server a personal build is locked to, set at build time with NUVIO_LOCKED_SERVER_URL and
 * NUVIO_LOCKED_SERVER_KEY. Null (not locked) when either is blank.
 */
internal fun lockedConfiguration(): ServerConfiguration? {
    val url = SupabaseConfig.LOCKED_SERVER_URL.trim().trimEnd('/')
    val key = SupabaseConfig.LOCKED_SERVER_KEY.trim()
    if (url.isBlank() || key.isBlank()) return null
    return ServerConfiguration(
        backendUrl = url,
        publishableKey = key,
        capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = false),
        isCustom = true,
        discoveryUrl = "$url/.well-known/nuvio",
    )
}

/** Custom servers accept a plain username: "alibi" signs in as "alibi@<server host>". */
val ServerConfiguration.acceptsUsernames: Boolean
    get() = isCustom

fun ServerConfiguration.loginEmailFor(input: String): String {
    val login = input.trim()
    if (!acceptsUsernames || login.isEmpty() || '@' in login) return login
    val host = runCatching { io.ktor.http.Url(backendUrl).host.lowercase() }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: return login
    return "${login.lowercase()}@$host"
}

internal fun isPublicServerHost(url: String): Boolean {
    val host = runCatching { io.ktor.http.Url(url).host.lowercase() }.getOrNull() ?: return true
    if (host == "localhost" || host.endsWith(".local") || host == "::1") return false
    if (host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.")) return false
    val parts = host.split('.')
    if (parts.size == 4) {
        val first = parts[0].toIntOrNull()
        val second = parts[1].toIntOrNull()
        if (first == 172 && second != null && second in 16..31) return false
        if (first == 169 && second == 254) return false
    }
    return true
}
