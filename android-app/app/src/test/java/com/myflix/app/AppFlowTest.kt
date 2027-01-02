package com.myflix.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.myflix.app.data.Profile
import com.myflix.app.data.SessionState
import com.myflix.app.ui.MyFlixRoot
import com.myflix.app.ui.MyFlixTheme
import java.util.concurrent.ConcurrentLinkedQueue
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Walks through the real screens against a fake server: login, profile, browse, search, play. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class AppFlowTest {
    @get:Rule val ui = createComposeRule()

    private val server = MockWebServer()
    @Volatile private var profileDeleted = false
    @Volatile private var inMyList = false
    private val seen = ConcurrentLinkedQueue<RecordedRequest>()
    private val app: MyFlixApp get() = ApplicationProvider.getApplicationContext()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                val body = when (request.url.encodedPath) {
                    "/api/auth/login" -> """{"token":"tok","userId":7,"username":"me@example.com","profile":null}"""
                    "/api/auth/register" -> return MockResponse(code = 201, body = """{"userId":7}""")
                    "/api/user/profiles" ->
                        if (request.method == "POST") """{"id":3,"userId":7,"name":"Thiru","avatarUrl":""}"""
                        else if (profileDeleted) "[]"
                        else """[{"id":3,"userId":7,"name":"Thiru","avatarUrl":""}]"""
                    "/api/user/profiles/3" -> { profileDeleted = true; "" }
                    "/api/search/semantic" -> """[{"id":6,"title":"Heat","score":0.8}]"""
                    "/api/recommendation/similar/5" -> """[{"id":6,"title":"Heat","score":1}]"""
                    "/api/user/history" ->
                        """[{"id":1,"profileId":3,"mediaPath":"Movies/Heat (1995).mp4","progressSeconds":600,"totalDuration":6000}]"""
                    "/api/user/watchlist" -> {
                        if (request.method != "GET") inMyList = request.method == "POST"
                        if (inMyList) """[{"id":1,"profileId":3,"mediaPath":"Movies/Up (2009).mp4"}]""" else "[]"
                    }
                    // Repeated and unknown titles must not break the row.
                    "/api/recommendation/home" ->
                        """{"userId":7,"rows":[{"key":"because","title":"Because you watched Heat","items":[{"id":5,"title":"Up","score":1},{"id":6,"title":"Up","score":1},{"id":9,"title":"No file","score":1}]},{"key":"trending","title":"Trending","items":null}]}"""
                    "/api/recommendation/ai/home" ->
                        """{"userId":7,"source":"llm","pending":false,"rows":[{"key":"ai","title":"Picked for you","items":[{"id":5,"title":"Up","score":1,"reason":"Warm and funny."}]}]}"""
                    "/api/media/library" ->
                        """{"code":200,"total":2,"results":[{"title":"Up","path":"Movies/Up (2009).mp4","hls_url":"/api/media/hls/Movies_Up (2009).mp4/master.m3u8"},{"title":"Heat","path":"Movies/Heat (1995).mp4"}]}"""
                    "/api/media/search" ->
                        """{"code":200,"total":1,"results":[{"id":"Movies_Up (2009).mp4","title":"Up","category":"Movies","path":"Movies/Up (2009).mp4","hls_url":"/api/media/hls/Movies_Up (2009).mp4/master.m3u8","size":1,"modified_time":1.0}]}"""
                    "/api/metadata/title/Up" ->
                        """{"data":"{\"results\":[{\"myflix_id\":5,\"title\":\"Up\",\"overview\":\"A house with balloons.\",\"release_date\":\"2009-05-28\",\"runtime\":96}]}"}"""
                    else -> return MockResponse(code = 404)
                }
                return MockResponse(body = body)
            }
        }
        server.start()
    }

    @After fun stop() = server.close()

    @Test fun `login to playback`() {
        app.session.update(null)
        app.useServer(server.url("/").toString())
        ui.setContent { MyFlixTheme { MyFlixRoot(app) } }

        ui.onNode(hasSetTextAction() and hasText("Email")).performTextInput("me@example.com")
        ui.onNode(hasSetTextAction() and hasText("Password")).performTextInput("password1")
        ui.onNodeWithText("Sign in").performClick()

        ui.waitUntilAtLeastOneExists(hasText("Thiru"), WAIT)
        ui.onNodeWithText("Thiru").performClick()

        ui.waitUntilAtLeastOneExists(hasText("Heat"), WAIT) // continue watching
        ui.waitUntilAtLeastOneExists(hasText("Up"), WAIT)

        ui.onNodeWithContentDescription("Search").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Title or description"), WAIT)
        ui.onNode(hasSetTextAction()).performTextInput("up")
        ui.waitUntilAtLeastOneExists(hasText("Up"), WAIT)
        ui.waitUntilAtLeastOneExists(hasText("Up") and hasClickAction() and !hasSetTextAction(), WAIT)
        ui.onNode(hasText("Up") and hasClickAction() and !hasSetTextAction()).performClick()

        ui.waitUntilAtLeastOneExists(hasText("A house with balloons."), WAIT)
        ui.onNodeWithText("Play").performClick()

        ui.waitUntil("the player asks for the stream", WAIT) { stream() != null }
        assertTrue(stream()!!.headers["Authorization"] == "Bearer tok")
        assertTrue(stream()!!.url.queryParameter("token") == null)
    }

    private fun open(profile: Profile? = Profile(3, "Thiru")) {
        app.session.update(SessionState("tok", 7, "me@example.com", profile))
        app.useServer(server.url("/").toString())
        ui.setContent { MyFlixTheme { MyFlixRoot(app) } }
    }

    @Test fun `sign up checks the password, then lands on home`() {
        app.session.update(null)
        app.useServer(server.url("/").toString())
        ui.setContent { MyFlixTheme { MyFlixRoot(app) } }

        ui.onNodeWithText("New here? Sign up").performClick()
        ui.onNode(hasSetTextAction() and hasText("Name")).performTextInput("Thiru")
        ui.onNode(hasSetTextAction() and hasText("Email")).performTextInput("me@example.com")
        ui.onNode(hasSetTextAction() and hasText("Password")).performTextInput("short")
        ui.onNodeWithText("Create account").performClick()
        ui.onNodeWithText("The password needs at least 8 characters.").assertExists()
        ui.onNode(hasSetTextAction() and hasText("Password")).performTextInput("enough")
        ui.onNodeWithText("Create account").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Continue watching"), WAIT)
    }

    @Test fun `an ended session says so and keeps the email`() {
        open()
        ui.waitUntilAtLeastOneExists(hasText("Continue watching"), WAIT)
        app.session.expire()
        ui.waitUntilAtLeastOneExists(hasText("You were signed out", substring = true), WAIT)
        ui.onNodeWithText("me@example.com").assertExists()
    }

    @Test fun `delete a profile`() {
        open(profile = null)
        ui.waitUntilAtLeastOneExists(hasText("Thiru"), WAIT)
        ui.onNodeWithText("Manage profiles").performClick()
        ui.onNodeWithText("Thiru").performClick()
        ui.onNodeWithText("Delete").performClick()
        ui.waitUntilAtLeastOneExists(hasText("No profiles yet", substring = true), WAIT)
        assertTrue(seen.any { it.method == "DELETE" && it.url.encodedPath == "/api/user/profiles/3" })
    }

    @Test fun `sort, search by meaning, similar titles and resume`() {
        open()
        ui.waitUntilAtLeastOneExists(hasText("Picked for you"), WAIT)
        ui.onNode(hasScrollToKeyAction() and hasAnyDescendant(hasText("Picked for you")))
            .performScrollToKey("all")
        ui.onNodeWithText("Sort: Newest").performClick()
        ui.onNodeWithText("A–Z").performClick()
        ui.waitUntil("the list is asked for by title", WAIT) {
            seen.any { it.url.queryParameter("sort") == "title_asc" }
        }

        ui.onNodeWithContentDescription("Search").performClick()
        ui.waitUntilAtLeastOneExists(hasSetTextAction(), WAIT)
        ui.onNode(hasSetTextAction()).performTextInput("bank robbers")
        ui.waitUntilAtLeastOneExists(hasText("Closest matches"), WAIT)
        ui.onNode(hasText("Up") and hasClickAction()).performClick()

        ui.waitUntilAtLeastOneExists(hasText("More like this"), WAIT)
        ui.onNode(hasText("Heat") and hasClickAction()).performScrollTo().performClick()
        ui.waitUntilAtLeastOneExists(hasText("Resume from 10:00"), WAIT)
        ui.onNodeWithText("Play from the start").assertExists()
    }

    @Test fun `recommendations and My List`() {
        open()

        // The AI row takes the place of "Because you watched".
        ui.waitUntilAtLeastOneExists(hasText("Picked for you"), WAIT)
        ui.waitUntilDoesNotExist(hasText("Because you watched Heat"), WAIT)
        ui.onNodeWithText("Warm and funny.").assertExists()
        ui.onNodeWithText("Trending").assertDoesNotExist()

        ui.onAllNodes(hasText("Up") and hasClickAction()).onFirst().performClick()
        ui.waitUntilAtLeastOneExists(hasText("A house with balloons."), WAIT)
        ui.waitUntilExactlyOneExists(hasText("Add to My List") and isEnabled(), WAIT)
        ui.onNodeWithText("Add to My List").performClick()
        ui.waitUntilExactlyOneExists(hasText("Remove from My List") and isEnabled(), WAIT)
        ui.onNodeWithContentDescription("Back").performClick()

        ui.waitUntilExactlyOneExists(hasContentDescription("My List"), WAIT)
        ui.onNodeWithContentDescription("My List").performClick()
        ui.waitUntilExactlyOneExists(hasText("My List"), WAIT)
        ui.waitUntilExactlyOneExists(hasText("Up"), WAIT)
        ui.onNodeWithText("Up").performClick()
        ui.waitUntilExactlyOneExists(hasText("Remove from My List") and isEnabled(), WAIT)
        ui.onNodeWithText("Remove from My List").performClick()
        ui.waitUntilExactlyOneExists(hasText("Add to My List") and isEnabled(), WAIT)
        ui.onNodeWithContentDescription("Back").performClick()
        ui.waitUntilExactlyOneExists(hasText("Your list is empty", substring = true), WAIT)
    }

    private fun stream() = seen.firstOrNull { it.url.encodedPath.startsWith("/api/media/hls/") }

    private companion object {
        const val WAIT = 10_000L
    }
}
