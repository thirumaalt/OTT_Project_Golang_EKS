package com.myflix.app.data

import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

class ApiException(val status: Int, body: String) : IOException("HTTP $status: $body")

/** Talks to the API gateway. Every path here is one the website already uses. */
class MyFlixApi(baseUrl: String, private val session: Session) {

    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true // treat null as the default value
    }

    /** Also used by the video player, so streams carry the token in a header and not in the URL. */
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // The default of 5 would let a screen full of poster lookups hold up everything else.
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
        .addInterceptor(AuthInterceptor())
        .build()

    // ── Login and profiles ──────────────────────────────────────────────────

    suspend fun login(username: String, password: String) {
        val res = requestToken(username, password)
        // Same person after the session ran out: go straight back to their profile.
        val profile = session.expired?.takeIf { it.userId == res.userId }?.profile
        session.update(SessionState(res.token, res.userId, res.username, profile))
    }

    /** Creates the account and its first profile, then logs in. */
    suspend fun signUp(name: String, email: String, password: String) {
        // Like the website, the email doubles as the username.
        send("api/auth/register", json.encodeToString(RegisterRequest(email, email, password)).toRequestBody(JSON))
        val res = requestToken(email, password)
        val profile = try {
            createProfile(res.userId, name, res.token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // the account works; the profile screen can add one
        }
        session.update(SessionState(res.token, res.userId, res.username, profile))
    }

    private suspend fun requestToken(username: String, password: String): LoginResponse =
        post("api/auth/login", LoginRequest(username, password))

    suspend fun profiles(userId: Long): List<Profile> =
        get("api/user/profiles", "userId" to userId.toString())

    suspend fun deleteProfile(id: Long) {
        call(Request.Builder().url(url("api/user/profiles/$id")).delete().build())
    }

    /** Pass [token] only while signing up, before there is a session. */
    suspend fun createProfile(userId: Long, name: String, token: String? = null): Profile {
        val avatar = "https://ui-avatars.com/api/".toHttpUrl().newBuilder()
            .addQueryParameter("name", name)
            .addQueryParameter("background", "random")
            .build().toString()
        val request = Request.Builder().url(url("api/user/profiles"))
            .post(json.encodeToString(NewProfile(userId, name, avatar)).toRequestBody(JSON))
        if (token != null) request.header("Authorization", "Bearer $token")
        return json.decodeFromString(call(request.build()))
    }

    // ── Browse and search ───────────────────────────────────────────────────

    suspend fun library(category: String, sort: String, offset: Int, limit: Int): VideoPage = get(
        "api/media/library",
        "category" to category,
        "sort" to sort,
        "limit" to limit.toString(),
        "offset" to offset.toString(),
    )

    suspend fun search(query: String, category: String? = null): List<Video> {
        val filter = if (category == null) emptyArray() else arrayOf("category" to category)
        return get<VideoPage>("api/media/search", "q" to query, "limit" to "50", *filter).results.orEmpty()
    }

    /** Titles that fit a description, such as "space survival". Uses the website's cut-off. */
    suspend fun searchByMeaning(query: String): List<Video> {
        val hits = get<List<SemanticHit>?>("api/search/semantic", "q" to query, "limit" to "20").orEmpty()
        return filesFor(hits.filter { it.score >= 0.5 }.map { it.title })
    }

    private suspend fun filesFor(titles: List<String>): List<Video> {
        val files = libraryByTitle()
        return titles.mapNotNull { files[titleKey(it)] }.distinctBy { it.path }
    }

    /** Matches titles from other services to files. The first file wins, as on the website. */
    suspend fun libraryByTitle(): Map<String, Video> =
        wholeLibrary().asReversed().associateBy { titleKey(it.title) }

    /** The next [wholeLibrary] asks the server again. */
    fun forgetLibrary() {
        libraryCache = null
    }

    @Volatile private var libraryCache: List<Video>? = null

    /** Every file in all categories. Kept until [forgetLibrary]. */
    suspend fun wholeLibrary(): List<Video> {
        libraryCache?.let { return it }
        val all = mutableListOf<Video>()
        do {
            val page = get<VideoPage>("api/media/library", "limit" to "500", "offset" to all.size.toString())
            val batch = page.results.orEmpty()
            all += batch
        } while (batch.isNotEmpty() && all.size < page.total)
        if (all.isNotEmpty()) libraryCache = all
        return all
    }

    private val metadataCache = ConcurrentHashMap<String, Metadata>()

    /** Poster, description and cast. Returns null when TMDB does not know the title. */
    suspend fun metadata(title: String): Metadata? {
        val key = lookupTitle(title)
        if (key.isEmpty()) return null
        metadataCache[key]?.let { return it }
        return try {
            val url = base.newBuilder().addPathSegments("api/metadata/title").addPathSegment(key).build()
            val envelope = json.decodeFromString<MetadataEnvelope>(call(Request.Builder().url(url).build()))
            json.decodeFromString<MetadataResults>(envelope.data).results.firstOrNull()
                ?.also { metadataCache[key] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // a missing poster must never break a screen
        }
    }

    // ── Watch history ───────────────────────────────────────────────────────

    /** Makes a read wait for a save in progress, so a screen never shows the old position. */
    private val historyLock = Mutex()

    suspend fun history(profileId: Long): List<HistoryEntry> = historyLock.withLock {
        get("api/user/history", "profileId" to profileId.toString())
    }

    suspend fun saveProgress(entry: SaveHistory) {
        historyLock.withLock { send("api/user/history", json.encodeToString(entry).toRequestBody(JSON)) }
    }

    /** Feeds the recommendations, like the website does on play. */
    suspend fun recordPlay(userId: Long, contentId: Long) {
        send(
            "api/watchhistory/record", ByteArray(0).toRequestBody(),
            "userId" to userId.toString(), "contentId" to contentId.toString(),
        )
    }

    // ── My List ─────────────────────────────────────────────────────────────

    // user-service keeps the list per profile, not per user.
    suspend fun watchlist(profileId: Long): List<WatchlistEntry> =
        get("api/user/watchlist", "profileId" to profileId.toString())

    suspend fun addToWatchlist(profileId: Long, mediaPath: String) {
        send("api/user/watchlist", json.encodeToString(WatchlistEntry(profileId, mediaPath)).toRequestBody(JSON))
    }

    suspend fun removeFromWatchlist(profileId: Long, mediaPath: String) {
        val url = url("api/user/watchlist", "profileId" to profileId.toString(), "mediaPath" to mediaPath)
        call(Request.Builder().url(url).delete().build())
    }

    // ── Recommendations ─────────────────────────────────────────────────────

    suspend fun recommendations(userId: Long): RecommendationPage =
        get("api/recommendation/home", "userId" to userId.toString())

    /** More like this one. [contentId] is [Metadata.myflixId]. */
    suspend fun similar(contentId: Long): List<Video> =
        filesFor(get<List<RecommendedTitle>?>("api/recommendation/similar/$contentId").orEmpty().map { it.title })

    /** The rows picked by the AI model. The first answer can take a while, see [RecommendationPage.pending]. */
    suspend fun aiRecommendations(userId: Long): RecommendationPage =
        get("api/recommendation/ai/home", "userId" to userId.toString())

    // ── Playback ────────────────────────────────────────────────────────────

    /** HLS when the video has been transcoded, otherwise the original file. */
    fun streamUrl(video: Video): String {
        val hls = video.hlsUrl
        return if (hls != null) {
            base.newBuilder().addPathSegments(hls.trimStart('/')).build().toString()
        } else {
            url("api/media/stream", "path" to video.path).toString()
        }
    }

    // ── Plumbing ────────────────────────────────────────────────────────────

    private fun url(path: String, vararg query: Pair<String, String>): HttpUrl =
        base.newBuilder().addPathSegments(path).apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()

    private suspend inline fun <reified T> get(path: String, vararg query: Pair<String, String>): T =
        json.decodeFromString(call(Request.Builder().url(url(path, *query)).build()))

    private suspend inline fun <reified B, reified T> post(path: String, body: B): T =
        json.decodeFromString(send(path, json.encodeToString(body).toRequestBody(JSON)))

    private suspend fun send(path: String, body: RequestBody, vararg query: Pair<String, String>): String =
        call(Request.Builder().url(url(path, *query)).post(body).build())

    /** Leaving a screen cancels its coroutine, and that drops the request at once. */
    private suspend fun call(request: Request): String = suspendCancellableCoroutine { waiting ->
        val call = http.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        val text = it.body.string()
                        if (!it.isSuccessful) throw ApiException(it.code, text.take(200))
                        text
                    }
                }
                waiting.resumeWith(result)
            }
        })
    }

    private inner class AuthInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val token = session.state.value?.token
            // Never send the token to another server.
            if (token == null || request.url.host != base.host) return chain.proceed(request)

            val res = chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build())
            // Tokens last 24 hours. When ours is refused, go back to the login screen,
            // unless someone has already logged in again meanwhile.
            if (res.code == 401 && session.state.value?.token == token) session.expire()
            return res
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private val YEAR_AT_END = Regex("""\s*[(\[]?\d{4}[)\]]?\s*$""")
        private val EXTENSION = Regex("""\.[^/.]+$""")

        /** "Movies/Casablanca (1943).mp4" -> "Casablanca", the same clean-up the website does. */
        fun titleFromPath(path: String): String =
            lookupTitle(path.substringAfterLast('/').replace(EXTENSION, ""))

        private val YEAR_IN_BRACKETS = Regex("""[(\[]\s*(19|20)\d{2}\s*[)\]]""")
        private val YEAR_LAST = Regex("""[\s._-]+(19|20)\d{2}\s*$""")
        private val NOT_ALPHANUMERIC = Regex("[^a-z0-9]+")

        /** "Casablanca (1943)" and "casablanca.1943" -> "casablanca", to match titles to files. */
        fun titleKey(title: String): String {
            val s = title.lowercase(Locale.ROOT).replace(YEAR_IN_BRACKETS, " ")
            val noYear = s.replace(YEAR_LAST, "").replace(NOT_ALPHANUMERIC, "")
            return noYear.ifEmpty { s.replace(NOT_ALPHANUMERIC, "") }
        }

        /** Drops a trailing year, but keeps titles that are only a year, such as "1917". */
        fun lookupTitle(title: String): String =
            title.replace(YEAR_AT_END, "").trim().ifEmpty { title.trim() }
    }
}
