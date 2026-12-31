package com.myflix.app.ui

import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.myflix.app.MyFlixApp
import com.myflix.app.R
import com.myflix.app.data.SaveHistory
import com.myflix.app.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(app: MyFlixApp, userId: Long, profileId: Long, video: Video, onBack: () -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }

    val player = remember {
        ExoPlayer.Builder(context)
            // The API's client adds the login token to every playlist, segment and file request.
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(app.api.http)))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
    }

    fun saveProgress() {
        val position = (player.currentPosition / 1000).toInt()
        val duration = player.duration
        if (position <= 5 || duration == C.TIME_UNSET) return
        val entry = SaveHistory(profileId, video.path, position, (duration / 1000).toInt())
        // The app's scope, because this screen may be closing.
        app.scope.launch {
            try {
                app.api.saveProgress(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The next save in 10 seconds will catch up.
            }
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error = when (e.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    -> "Lost the connection to MyFlix."
                    else -> "Can't play this video (${e.errorCodeName})."
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) saveProgress()
            }
        }
        player.addListener(listener)
        onDispose {
            saveProgress()
            player.removeListener(listener)
            player.release()
        }
    }

    // Find the stream and the resume point, then start.
    LaunchedEffect(player) {
        val resumeAt = try {
            app.api.history(profileId).firstOrNull { it.mediaPath == video.path }
                ?.takeIf { it.progressSeconds > 10 && it.progressSeconds < it.totalDuration * FINISHED }
                ?.progressSeconds ?: 0
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0
        }
        // "Continue watching" knows only the file, so check whether it has an HLS version.
        val source = if (video.hlsUrl != null) video else try {
            app.api.search(video.title).firstOrNull { it.path == video.path } ?: video
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            video
        }
        val item = MediaItem.Builder()
            .setUri(app.api.streamUrl(source))
            .apply { if (source.hlsUrl != null) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        player.setMediaItem(item, resumeAt * 1000L)
        player.prepare()
        player.play()

        // Tell the recommendations, like the website does.
        app.scope.launch {
            try {
                app.api.metadata(video.title)?.myflixId?.let { app.api.recordPlay(userId, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Never block playback on this.
            }
        }
        while (true) {
            delay(10_000)
            if (player.isPlaying) saveProgress()
        }
    }

    // Leaving the app pauses the video.
    LifecycleStartEffect(player) { onStopOrDispose { player.pause() } }

    FullScreenLandscape()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    this.player = player
                    keepScreenOn = true
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { controlsVisible = it == View.VISIBLE },
                    )
                }
            },
            onRelease = { it.player = null },
        )
        error?.let { text ->
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Message(text) {
                    error = null
                    player.prepare() // carries on from the same position
                    player.play()
                }
            }
        }
        if (controlsVisible || error != null) {
            Box(Modifier.align(Alignment.TopStart).safeDrawingPadding()) {
                IconAction(R.drawable.ic_back, "Back", onBack)
            }
        }
    }
}

/** Landscape with the system bars hidden, for as long as the player is on screen. */
@Composable
private fun FullScreenLandscape() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        val before = activity.requestedOrientation
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = before
        }
    }
}
