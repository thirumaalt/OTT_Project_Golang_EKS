package com.myflix.app

import com.myflix.app.data.ApiException
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Profile
import com.myflix.app.data.SaveHistory
import com.myflix.app.data.Session
import com.myflix.app.data.SessionState
import com.myflix.app.data.Video
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/** The replies below copy what the Go services send. */
class MyFlixApiTest {
    private val server = MockWebServer()
    private val session = object : Session {
        override val state = MutableStateFlow<SessionState?>(null)
        override var expired: SessionState? = null
        override fun update(new: SessionState?) { expired = null; state.value = new }
        override fun expire() { expired = state.value; state.value = null }
    }
    private lateinit var api: MyFlixApi

    @Before fun start() {
        server.start()
        api = MyFlixApi(server.url("/").toString().trimEnd('/'), session)
    }

    @After fun stop() = server.close()

    private fun reply(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun loggedIn() = session.update(SessionState("tok", 7, "me@example.com"))

    @Test fun `login stores the session and later calls send the token`() = runBlocking {
        reply("""{"token":"abc","userId":7,"username":"me@example.com","profile":null}""")
        reply("""[{"id":1,"userId":7,"name":"Me","avatarUrl":""}]""")
        api.login("me@example.com", "password1")
        assertEquals("Me", api.profiles(7).single().name)

        val login = server.takeRequest()
        assertEquals("/api/auth/login", login.target)
        assertEquals("""{"username":"me@example.com","password":"password1"}""", login.body?.utf8())
        assertNull(login.headers["Authorization"])
        val profiles = server.takeRequest()
        assertEquals("/api/user/profiles?userId=7", profiles.target)
        assertEquals("Bearer abc", profiles.headers["Authorization"])
    }

    @Test fun `a wrong password is a 401 and stays logged out`() {
        reply("""{"error":"invalid credentials"}""", 401)
        val e = assertThrows(ApiException::class.java) { runBlocking { api.login("a", "b") } }
        assertEquals(401, e.status)
        assertNull(session.state.value)
    }

    @Test fun `an expired token logs out`() {
        loggedIn()
        reply("""{"error":"invalid token"}""", 401)
        assertThrows(ApiException::class.java) { runBlocking { api.history(1) } }
        assertNull(session.state.value)
    }

    @Test fun `signing in again after that goes back to the same profile`() = runBlocking {
        session.update(SessionState("old", 7, "me@example.com", Profile(3, "Thiru")))
        reply("""{"error":"invalid token"}""", 401)
        assertThrows(ApiException::class.java) { runBlocking { api.history(3) } }
        reply("""{"token":"new","userId":7,"username":"me@example.com"}""")
        api.login("me@example.com", "password1")
        assertEquals("new", session.state.value!!.token)
        assertEquals(3L, session.state.value!!.profile!!.id)

        // Somebody else must not get that profile.
        session.expire()
        reply("""{"token":"x","userId":8,"username":"you@example.com"}""")
        api.login("you@example.com", "password1")
        assertNull(session.state.value!!.profile)
    }

    @Test fun `signing up makes the account, logs in and adds a profile`() = runBlocking {
        reply("""{"userId":9,"username":"new@example.com","email":"new@example.com"}""", 201)
        reply("""{"token":"abc","userId":9,"username":"new@example.com"}""")
        reply("""{"id":4,"userId":9,"name":"New","avatarUrl":""}""", 201)
        api.signUp("New", "new@example.com", "password1")

        assertEquals(
            """{"username":"new@example.com","email":"new@example.com","password":"password1"}""",
            server.takeRequest().body?.utf8(),
        )
        server.takeRequest()
        assertEquals("Bearer abc", server.takeRequest().headers["Authorization"])
        assertEquals("New", session.state.value!!.profile!!.name)
    }

    @Test fun `search by meaning drops weak hits and titles without a file`() = runBlocking {
        loggedIn()
        reply("""[{"id":1,"title":"Up","score":0.7},{"id":2,"title":"No file","score":0.6},{"id":3,"title":"Heat","score":0.4}]""")
        reply("""{"total":2,"results":[{"title":"Up","path":"Movies/Up (2009).mp4"},{"title":"Heat","path":"Movies/Heat.mp4"}]}""")
        assertEquals(listOf("Up"), api.searchByMeaning("balloons").map { it.title })
    }

    @Test fun `library reads a page, and null results mean empty`() = runBlocking {
        loggedIn()
        reply("""{"code":200,"status":"success","total":1,"results":[{"id":"Movies_A.mp4","title":"A","category":"Movies","path":"Movies/A.mp4","hls_url":"/api/media/hls/Movies_A.mp4/master.m3u8","size":1,"modified_time":1.0}]}""")
        reply("""{"code":200,"total":0,"results":null}""")
        val page = api.library("Movies", "date_desc", 0, 36)
        assertEquals("/api/media/hls/Movies_A.mp4/master.m3u8", page.results!!.single().hlsUrl)
        assertEquals(emptyList<Video>(), api.search("zz"))
        assertEquals("/api/media/library?category=Movies&sort=date_desc&limit=36&offset=0", server.takeRequest().target)
    }

    @Test fun `metadata unwraps the JSON string, once per title`() = runBlocking {
        loggedIn()
        reply("""{"data":"{\"results\":[{\"myflix_id\":5,\"name\":\"Dark\",\"first_air_date\":\"2017-12-01\",\"poster_path\":null,\"genres\":[{\"id\":1,\"name\":\"Drama\"}],\"runtime\":null}]}"}""")
        val m = api.metadata("Dark (2017)")!!
        assertEquals("Dark", m.displayTitle)
        assertEquals("2017", m.year)
        assertEquals(5L, m.myflixId)
        api.metadata("Dark")
        assertEquals(1, server.requestCount)
        assertEquals("/api/metadata/title/Dark", server.takeRequest().target)
    }

    @Test fun `progress is sent as whole seconds`() = runBlocking {
        loggedIn()
        reply("""{"id":1}""", 201)
        api.saveProgress(SaveHistory(1, "Movies/A.mp4", 61, 5400))
        assertEquals(
            """{"profileId":1,"mediaPath":"Movies/A.mp4","progressSeconds":61,"totalDuration":5400}""",
            server.takeRequest().body?.utf8(),
        )
    }

    @Test fun `stream links are encoded and hold no token`() {
        loggedIn()
        val base = server.url("/").toString()
        assertEquals(
            base + "api/media/hls/Movies_A%20B%20(1943).mp4/master.m3u8",
            api.streamUrl(Video(title = "A B", path = "x", hlsUrl = "/api/media/hls/Movies_A B (1943).mp4/master.m3u8")),
        )
        assertEquals(
            "Movies/A & B.mp4",
            server.url(api.streamUrl(Video(title = "A", path = "Movies/A & B.mp4")).removePrefix(base.trimEnd('/')))
                .queryParameter("path"),
        )
    }

    @Test fun `the token never goes to another host`() {
        loggedIn()
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse(body = "ok"))
            val url = other.url("/").newBuilder().host("127.0.0.1").build()
            api.http.newCall(Request.Builder().url(url).build()).execute().close()
            assertNull(other.takeRequest().headers["Authorization"])
        }
    }

    @Test fun `the watchlist goes by profile`() = runBlocking {
        loggedIn()
        reply("""[{"id":1,"profileId":3,"mediaPath":"Movies/A & B.mp4"}]""")
        reply("""{"id":2,"profileId":3,"mediaPath":"x"}""", 201)
        server.enqueue(MockResponse.Builder().code(204).build())
        assertEquals("Movies/A & B.mp4", api.watchlist(3).single().mediaPath)
        api.addToWatchlist(3, "Movies/A & B.mp4")
        api.removeFromWatchlist(3, "Movies/A & B.mp4")

        assertEquals("/api/user/watchlist?profileId=3", server.takeRequest().target)
        assertEquals("""{"profileId":3,"mediaPath":"Movies/A & B.mp4"}""", server.takeRequest().body?.utf8())
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("3", delete.url.queryParameter("profileId"))
        assertEquals("Movies/A & B.mp4", delete.url.queryParameter("mediaPath"))
    }

    @Test fun `title keys match the website's`() {
        assertEquals("casablanca", MyFlixApi.titleKey("Casablanca (1943)"))
        assertEquals("casablanca", MyFlixApi.titleKey("casablanca.1943"))
        assertEquals("1917", MyFlixApi.titleKey("1917"))
        assertEquals("spidermannowayhome", MyFlixApi.titleKey("Spider-Man: No Way Home"))
    }

    @Test fun `titles lose the extension and the year`() {
        assertEquals("Casablanca", MyFlixApi.titleFromPath("Movies/Casablanca (1943).mp4"))
        assertEquals("1917", MyFlixApi.titleFromPath("Movies/1917.mkv"))
    }
}
