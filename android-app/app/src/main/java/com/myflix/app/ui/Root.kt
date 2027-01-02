package com.myflix.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.myflix.app.MyFlixApp
import com.myflix.app.data.Profile
import com.myflix.app.data.SessionState
import com.myflix.app.data.Video
import kotlinx.serialization.Serializable

@Composable
fun MyFlixTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Color(0xFFE50914),
        onPrimary = Color.White,
        background = Color(0xFF141414),
        onBackground = Color.White,
        surface = Color(0xFF141414),
        onSurface = Color.White,
        surfaceVariant = Color(0xFF2A2A2A),
        onSurfaceVariant = Color(0xFFB3B3B3),
    )
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = colors.background, content = content)
    }
}

// Not private: the navigation library has to reach these classes.
@Serializable internal object HomeRoute
@Serializable internal object MyListRoute
@Serializable internal object SearchRoute
@Serializable internal data class DetailRoute(val title: String, val path: String, val hlsUrl: String?)
@Serializable internal data class PlayerRoute(val title: String, val path: String, val hlsUrl: String?)

/** Login, then profile, then the app. Logging out or an expired token lands back on login. */
@Composable
fun MyFlixRoot(app: MyFlixApp) {
    val session by app.session.state.collectAsStateWithLifecycle()
    val current = session
    val profile = current?.profile
    when {
        current == null -> LoginScreen(app.api)
        profile == null -> ProfileScreen(
            api = app.api,
            userId = current.userId,
            onSelect = { app.session.update(current.copy(profile = it)) },
            onLogout = { app.session.update(null) },
        )
        // key: switching profile starts again with fresh screens
        else -> key(profile.id) { Main(app, current, profile) }
    }
}

@Composable
private fun Main(app: MyFlixApp, session: SessionState, profile: Profile) {
    val nav = rememberNavController()
    val openDetail = { v: Video -> nav.navigate(DetailRoute(v.title, v.path, v.hlsUrl)) }

    NavHost(nav, startDestination = HomeRoute) {
        composable<HomeRoute> {
            HomeScreen(
                api = app.api,
                userId = session.userId,
                profile = profile,
                onOpen = openDetail,
                onMyList = { nav.navigate(MyListRoute) },
                onSearch = { nav.navigate(SearchRoute) },
                onSwitchProfile = { app.session.update(session.copy(profile = null)) },
                onLogout = { app.session.update(null) },
            )
        }
        composable<MyListRoute> {
            MyListScreen(app.api, profile.id, onOpen = openDetail, onBack = { nav.back() })
        }
        composable<SearchRoute> {
            SearchScreen(app.api, onOpen = openDetail, onBack = { nav.back() })
        }
        composable<DetailRoute> { entry ->
            val r = entry.toRoute<DetailRoute>()
            DetailScreen(
                api = app.api,
                profileId = profile.id,
                video = Video(title = r.title, path = r.path, hlsUrl = r.hlsUrl),
                onPlay = { nav.navigate(PlayerRoute(r.title, r.path, r.hlsUrl)) },
                onBack = { nav.back() },
            )
        }
        composable<PlayerRoute> { entry ->
            val r = entry.toRoute<PlayerRoute>()
            PlayerScreen(
                app = app,
                userId = session.userId,
                profileId = profile.id,
                video = Video(title = r.title, path = r.path, hlsUrl = r.hlsUrl),
                onBack = { nav.back() },
            )
        }
    }
}

/** A double tap on Back must not pop the home screen and leave the app blank. */
private fun NavHostController.back() {
    if (previousBackStackEntry != null) popBackStack()
}
