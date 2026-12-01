package com.nuvio.app.features.tvmaze

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

/**
 * Corrects episode release dates using TVmaze.
 *
 * Metadata addons such as Cinemeta take episode dates from TMDB/TVDB, which list the linear
 * broadcast schedule and often keep the weekly placeholder dates entered before a season airs.
 * Shows that stream ahead of their broadcast (e.g. a Friday streaming drop for a Sunday
 * broadcast) end up displayed days late. TVmaze tracks the streaming schedule for web channels
 * and exposes exact timestamps, so its `airstamp` is preferred when it plausibly describes the
 * same episode.
 */
object TvMazeReleaseDateService {
    private val log = Logger.withTag("TvMazeReleaseDates")
    private val json = Json { ignoreUnknownKeys = true }

    private const val BASE_URL = "https://api.tvmaze.com"

    /** Lookups are cached per IMDb id for the session; failed or unknown shows cache as empty. */
    private val cache = mutableMapOf<String, Map<EpisodeKey, String>>()
    private val cacheMutex = Mutex()

    /**
     * Fetches TVmaze airstamps for [meta]'s series, keyed by season and episode. Returns an empty
     * map for movies, shows without an IMDb id and shows TVmaze does not know. Apply the result
     * with [mergeTvMazeReleaseDates] once the rest of the metadata enrichment has finished.
     */
    internal suspend fun fetchReleaseDates(
        meta: MetaDetails,
        fallbackItemId: String,
    ): Map<EpisodeKey, String> {
        if (!meta.isSeries() || meta.videos.isEmpty()) return emptyMap()
        val imdbId = resolveImdbId(meta, fallbackItemId) ?: return emptyMap()
        return fetchAirstamps(imdbId)
    }

    private suspend fun fetchAirstamps(imdbId: String): Map<EpisodeKey, String> {
        cacheMutex.withLock { cache[imdbId] }?.let { return it }

        val airstamps = runCatching {
            // The lookup endpoint redirects to /shows/{id} and drops any extra query parameters,
            // so the episode list needs a second request.
            val show = json.decodeFromString<TvMazeShow>(
                httpGetText("$BASE_URL/lookup/shows?imdb=$imdbId"),
            )
            val episodes = json.decodeFromString<List<TvMazeEpisode>>(
                httpGetText("$BASE_URL/shows/${show.id}/episodes"),
            )
            episodes.toAirstampMap()
        }.onFailure { error ->
            log.d { "No TVmaze schedule for $imdbId: ${error.message}" }
        }.getOrDefault(emptyMap())

        cacheMutex.withLock { cache[imdbId] = airstamps }
        return airstamps
    }

    private fun resolveImdbId(meta: MetaDetails, fallbackItemId: String): String? =
        sequenceOf(meta.imdbId, meta.id, fallbackItemId)
            .mapNotNull { candidate -> candidate?.trim()?.substringBefore(':') }
            .firstOrNull { ImdbIdRegex.matches(it) }

    private fun MetaDetails.isSeries(): Boolean =
        type.equals("series", ignoreCase = true) || type.equals("tv", ignoreCase = true)

    private val ImdbIdRegex = Regex("""^tt\d+$""")
}

internal data class EpisodeKey(val season: Int, val episode: Int)

/**
 * TVmaze and the addon may number a season differently (split or combined episodes, specials
 * counted as regular episodes). A matching pair should air within days of each other; anything
 * further apart is more likely a different episode, so the addon's date is kept.
 */
internal const val MaxReleaseDateCorrectionMs = 10L * 24 * 60 * 60 * 1000

internal fun mergeTvMazeReleaseDates(
    meta: MetaDetails,
    airstamps: Map<EpisodeKey, String>,
): MetaDetails {
    if (airstamps.isEmpty()) return meta

    var changed = false
    val videos = meta.videos.map { video ->
        // Prefer the IMDb numbering when the addon uses its own (e.g. absolute anime numbering).
        val season = video.imdbSeason ?: video.season
        val episode = video.imdbEpisode ?: video.episode
        if (season == null || episode == null || season < 1) return@map video

        val airstamp = airstamps[EpisodeKey(season, episode)] ?: return@map video
        val tvMazeEpochMs = parseEpisodeReleaseEpochMs(airstamp) ?: return@map video
        val addonEpochMs = parseEpisodeReleaseEpochMs(video.released)

        val plausible = addonEpochMs == null ||
            abs(tvMazeEpochMs - addonEpochMs) <= MaxReleaseDateCorrectionMs
        if (!plausible || video.released == airstamp) return@map video

        changed = true
        video.copy(released = airstamp)
    }
    return if (changed) meta.copy(videos = videos) else meta
}

internal fun List<TvMazeEpisode>.toAirstampMap(): Map<EpisodeKey, String> =
    mapNotNull { episode ->
        val season = episode.season ?: return@mapNotNull null
        val number = episode.number ?: return@mapNotNull null
        val airstamp = episode.airstamp?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        EpisodeKey(season, number) to airstamp
    }.toMap()

@Serializable
internal data class TvMazeShow(val id: Int)

@Serializable
internal data class TvMazeEpisode(
    val season: Int? = null,
    val number: Int? = null,
    val airstamp: String? = null,
)
