package com.myflix.app.ui

import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.myflix.app.MyFlixApp
import com.myflix.app.R
import com.myflix.app.data.SaveHistory
import com.myflix.app.data.Video
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Playback starts anyway when the resume point or the HLS link takes longer than this. */
private const val LOOKUP_MS = 5_000L

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    app: MyFlixApp,
    userId: Long,
    profileId: Long,
    video: Video,
    fromStart: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var error by remember { mutableStateOf<String?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }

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
            quietly { app.api.saveProgress(entry) } // the next save in 10 seconds catches up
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

            override fun onTracksChanged(new: Tracks) {
                tracks = new
            }

            override fun onPlaybackStateChanged(state: Int) {
                // The small window has no room for the previous screen, so it stays on the last frame.
                if (state == Player.STATE_ENDED && activity?.isInPictureInPictureMode != true) onBack()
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

    /** Pausing saves the position, so the previous screen can offer to resume. */
    fun leave() {
        player.pause()
        onBack()
    }
    BackHandler { leave() }

    // Find the stream and the resume point, then start.
    LaunchedEffect(player) {
        val resumeAt = if (fromStart) 0 else withTimeoutOrNull(LOOKUP_MS) { quietly { app.api.history(profileId) } }
            ?.firstOrNull { it.mediaPath == video.path }?.resumePoint ?: 0
        // "Continue watching" knows only the file, so check whether it has an HLS version.
        val source = if (video.hlsUrl != null) video else
            withTimeoutOrNull(LOOKUP_MS) { quietly { app.api.search(video.title) } }?.firstOrNull { it.path == video.path } ?: video
        val item = MediaItem.Builder()
            .setUri(app.api.streamUrl(source))
            .apply { if (source.hlsUrl != null) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        player.setMediaItem(item, resumeAt * 1000L)
        player.prepare()
        player.play()

        // Tell the recommendations, like the website does.
        app.scope.launch {
            quietly { app.api.metadata(video.title)?.myflixId?.let { app.api.recordPlay(userId, it) } }
        }
        while (true) {
            delay(10_000)
            if (player.isPlaying) saveProgress()
        }
    }

    // Leaving the app pauses the video, unless it goes on in the small window.
    LifecycleStartEffect(player) { onStopOrDispose { player.pause() } }

    FullScreenLandscape()
    val pip = rememberPictureInPicture(player)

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
                    setShowSubtitleButton(true) // greyed out when the video has no subtitles
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { controlsVisible = it == View.VISIBLE },
                    )
                }
            },
            update = { it.useController = !pip.active },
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
        if ((controlsVisible || error != null) && !pip.active) {
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth().safeDrawingPadding(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(R.drawable.ic_back, "Back") { leave() }
                Text(video.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                QualityMenu(player, tracks)
                if (pip.supported) IconAction(R.drawable.ic_pip, "Small window", pip::enter)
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

/** Auto, or one fixed height. Only transcoded videos have more than one. */
@Composable
private fun QualityMenu(player: Player, tracks: Tracks) {
    val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO } ?: return
    val heights = (0 until group.length)
        .filter { group.isTrackSupported(it) }
        .associateBy { group.getTrackFormat(it).height }
        .filterKeys { it > 0 }
    if (heights.size < 2) return

    var open by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Int?>(null) } // null: auto

    fun choose(height: Int?) {
        open = false
        chosen = height
        val parameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        heights[height]?.let { parameters.addOverride(TrackSelectionOverride(group.mediaTrackGroup, it)) }
        player.trackSelectionParameters = parameters.build()
    }

    Box {
        TextButton(onClick = { open = true }) { Text("Quality: " + (chosen?.let { "${it}p" } ?: "Auto")) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem({ Text("Auto") }, onClick = { choose(null) })
            heights.keys.sortedDescending().forEach { h ->
                DropdownMenuItem({ Text("${h}p") }, onClick = { choose(h) })
            }
        }
    }
}
