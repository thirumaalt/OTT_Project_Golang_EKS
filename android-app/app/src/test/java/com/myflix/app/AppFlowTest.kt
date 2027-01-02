package com.myflix.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
    @Volatile private var inMyList = false
    private val seen = ConcurrentLinkedQueue<RecordedRequest>()
    private val app: MyFlixApp get() = ApplicationProvider.getApplicationContext()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                val body = when (request.url.encodedPath) {
                    "/api/auth/login" -> """{"token":"tok","userId":7,"username":"me@example.com","profile":null}"""
                    "/api/user/profiles" -> """[{"id":3,"userId":7,"name":"Thiru","avatarUrl":""}]"""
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
                    "/api/media/library", "/api/media/search" ->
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
        ui.waitUntilAtLeastOneExists(hasText("Search titles"), WAIT)
        ui.onNode(hasSetTextAction()).performTextInput("up")
        ui.waitUntilAtLeastOneExists(hasText("Up"), WAIT)
        ui.onNodeWithText("Up").performClick()

        ui.waitUntilAtLeastOneExists(hasText("A house with balloons."), WAIT)
        ui.onNodeWithText("Play").performClick()

        ui.waitUntil("the player asks for the stream", WAIT) { stream() != null }
        assertTrue(stream()!!.headers["Authorization"] == "Bearer tok")
        assertTrue(stream()!!.url.queryParameter("token") == null)
    }

    @Test fun `recommendations and My List`() {
        app.session.update(SessionState("tok", 7, "me@example.com", Profile(3, "Thiru")))
        app.useServer(server.url("/").toString())
        ui.setContent { MyFlixTheme { MyFlixRoot(app) } }

        // The AI row takes the place of "Because you watched".
        ui.waitUntilAtLeastOneExists(hasText("Picked for you"), WAIT)
        ui.waitUntilDoesNotExist(hasText("Because you watched Heat"), WAIT)
        ui.onNodeWithText("Warm and funny.").assertExists()
        ui.onNodeWithText("Trending").assertDoesNotExist()

        ui.onAllNodesWithText("Up").onFirst().performClick()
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
