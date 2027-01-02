package com.myflix.app.ui

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.media3.common.Player
import androidx.media3.common.VideoSize

/** The small floating window that keeps the video going over other apps. Android 8 and newer. */
class PictureInPicture(private val activity: ComponentActivity?, private val player: Player) {
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true

    var active by mutableStateOf(false)
        internal set

    fun enter() {
        if (!supported || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            activity?.enterPictureInPictureMode(params(auto = true))
        } catch (_: IllegalStateException) {
            // The phone refuses it at times, for example on the lock screen. The video just pauses.
        }
    }

    /** From Android 12 on, the system opens the window by itself when you leave the app. */
    internal fun update(auto: Boolean) {
        if (supported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activity?.setPictureInPictureParams(params(auto))
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun params(auto: Boolean): PictureInPictureParams {
        val size = player.videoSize
        val ratio = if (size.width > 0 && size.height > 0) size.width.toFloat() / size.height else 16f / 9
        val builder = PictureInPictureParams.Builder()
            // Android rejects shapes outside about 1:2.39 to 2.39:1.
            .setAspectRatio(Rational((ratio.coerceIn(0.42f, 2.38f) * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(auto)
        return builder.build()
    }
}

@Composable
fun rememberPictureInPicture(player: Player): PictureInPicture {
    val activity = LocalActivity.current as? ComponentActivity
    val pip = remember(activity, player) { PictureInPicture(activity, player) }

    DisposableEffect(pip) {
        if (activity == null || !pip.supported) return@DisposableEffect onDispose { }
        val modeChanged = Consumer<PictureInPictureModeChangedInfo> { pip.active = it.isInPictureInPictureMode }
        val leaving = Runnable {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && player.isPlaying) pip.enter()
        }
        val playing = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = pip.update(auto = isPlaying)
            override fun onVideoSizeChanged(videoSize: VideoSize) = pip.update(auto = player.isPlaying)
        }
        activity.addOnPictureInPictureModeChangedListener(modeChanged)
        activity.addOnUserLeaveHintListener(leaving)
        player.addListener(playing)
        onDispose {
            activity.removeOnPictureInPictureModeChangedListener(modeChanged)
            activity.removeOnUserLeaveHintListener(leaving)
            player.removeListener(playing)
            pip.update(auto = false) // other screens must not shrink into a window
        }
    }
    return pip
}
