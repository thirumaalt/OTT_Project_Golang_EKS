package com.myflix.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LoginRequest(val username: String, val password: String)

@Serializable
data class RegisterRequest(val username: String, val email: String, val password: String)

@Serializable
data class LoginResponse(val token: String, val userId: Long, val username: String)

@Serializable
data class Profile(val id: Long, val name: String, val avatarUrl: String = "")

@Serializable
data class NewProfile(val userId: Long, val name: String, val avatarUrl: String)

/** One video file, as media-library-service lists it. */
@Serializable
data class Video(
    val id: String = "",
    val title: String,
    val path: String,
    /** Set only when the file has been transcoded, for example /api/media/hls/<id>/master.m3u8 */
    @SerialName("hls_url") val hlsUrl: String? = null,
)

/** Go sends `null`, not `[]`, when nothing matches. */
@Serializable
data class VideoPage(val total: Int = 0, val results: List<Video>? = null)

@Serializable
data class HistoryEntry(
    val mediaPath: String,
    val progressSeconds: Int = 0,
    val totalDuration: Int = 0,
) {
    /** Where to carry on, or null when it was barely started or already finished. */
    val resumePoint: Int?
        get() = progressSeconds.takeIf { it > 10 && it < totalDuration * FINISHED }

    companion object {
        /** Past this share of the running time a video counts as watched. */
        const val FINISHED = 0.95
    }
}

/** user-service stores whole seconds and rejects decimals. */
@Serializable
data class SaveHistory(
    val profileId: Long,
    val mediaPath: String,
    val progressSeconds: Int,
    val totalDuration: Int,
)

/** One title on the profile's My List. */
@Serializable
data class WatchlistEntry(val profileId: Long, val mediaPath: String)

@Serializable
data class RecommendationPage(
    val rows: List<RecommendationRow>? = null,
    /** The AI answer is still being written: ask again later. */
    val pending: Boolean = false,
)

@Serializable
data class RecommendationRow(val key: String, val title: String, val items: List<RecommendedTitle>? = null)

/** A title the service suggests. It names no file, so the app looks one up in the library. */
@Serializable
data class RecommendedTitle(val title: String, val reason: String? = null)

/** A search-by-meaning hit. Weak hits come back too, so check the score. */
@Serializable
data class SemanticHit(val title: String, val score: Double = 0.0)

/** metadata-service wraps the TMDB JSON as a string inside `data`. */
@Serializable
data class MetadataEnvelope(val data: String = "")

@Serializable
data class MetadataResults(val results: List<Metadata> = emptyList())

@Serializable
data class Metadata(
    @SerialName("myflix_id") val myflixId: Long? = null,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    val runtime: Int? = null,
    val genres: List<Genre> = emptyList(),
    val credits: Credits? = null,
) {
    /** Movies use title and release_date, TV shows use name and first_air_date. */
    val displayTitle: String? get() = title ?: name
    val year: String? get() = (releaseDate ?: firstAirDate)?.take(4)?.ifBlank { null }
    val posterUrl: String? get() = posterPath?.let { "https://image.tmdb.org/t/p/w342$it" }
    val backdropUrl: String? get() = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }
}

@Serializable
data class Genre(val name: String)

@Serializable
data class Credits(val cast: List<Person> = emptyList())

@Serializable
data class Person(val name: String)
