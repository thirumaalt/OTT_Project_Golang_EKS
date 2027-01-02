package com.myflix.app.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImage
import com.myflix.app.R
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Video
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    api: MyFlixApi,
    profileId: Long,
    video: Video,
    onPlay: (fromStart: Boolean) -> Unit,
    onOpen: (Video) -> Unit,
    onBack: () -> Unit,
) {
    val meta = metadataOf(api, video.title)
    // Both are extras: when they fail, the page just shows without them.
    var resumeAt by remember { mutableStateOf<Int?>(null) }
    LifecycleResumeEffect(video.path) { // again after coming back from the player
        val job = lifecycleScope.launch {
            resumeAt = quietly { api.history(profileId) }?.firstOrNull { it.mediaPath == video.path }?.resumePoint
        }
        onPauseOrDispose { job.cancel() }
    }
    val similar by produceState(emptyList<Video>(), meta?.myflixId) {
        val id = meta?.myflixId ?: return@produceState
        value = quietly { api.similar(id) }.orEmpty().filter { it.path != video.path }
    }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    Scaffold(
        topBar = {
            TopAppBar(title = {}, navigationIcon = { IconAction(R.drawable.ic_back, "Back", onBack) })
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            AsyncImage(
                model = meta?.backdropUrl ?: meta?.posterUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    meta?.displayTitle ?: video.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                val facts = listOfNotNull(
                    meta?.year,
                    meta?.runtime?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
                    meta?.voteAverage?.takeIf { it > 0 }?.let { "★ " + String.format(Locale.US, "%.1f", it) },
                    meta?.genres?.take(3)?.joinToString { it.name }?.ifEmpty { null },
                )
                // Always there, so the buttons below don't move under your finger when it fills in.
                Text(facts.joinToString("  ·  "), color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val resume = resumeAt
                Button({ onPlay(false) }, Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_play), contentDescription = null)
                    Text(
                        if (resume == null) "Play" else "Resume from " + DateUtils.formatElapsedTime(resume.toLong()),
                        Modifier.padding(start = 8.dp),
                    )
                }
                MyListButton(api, profileId, video)
                if (resume != null) {
                    OutlinedButton({ onPlay(true) }, Modifier.fillMaxWidth()) { Text("Play from the start") }
                }
                meta?.overview?.takeIf { it.isNotBlank() }?.let { Text(it) }
                meta?.credits?.cast?.take(5)?.takeIf { it.isNotEmpty() }?.let { cast ->
                    Text("Starring: " + cast.joinToString { it.name }, color = secondary)
                }
                if (similar.isNotEmpty()) {
                    Shelf("More like this") {
                        items(similar, key = { it.path }) { v ->
                            VideoCard(api, v, Modifier.width(110.dp)) { onOpen(v) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MyListButton(api: MyFlixApi, profileId: Long, video: Video) {
    var inList by remember { mutableStateOf<Boolean?>(null) } // null until we know
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(attempt) {
        error = null
        try {
            inList = api.watchlist(profileId).any { it.mediaPath == video.path }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendly(e)
        }
    }

    fun toggle(current: Boolean) {
        busy = true
        error = null
        scope.launch {
            try {
                if (current) api.removeFromWatchlist(profileId, video.path) else api.addToWatchlist(profileId, video.path)
                inList = !current
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = friendly(e)
            } finally {
                busy = false
            }
        }
    }

    val known = inList
    OutlinedButton(
        onClick = { if (known == null) attempt++ else toggle(known) },
        enabled = !busy && (known != null || error != null),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            painterResource(if (known == true) R.drawable.ic_heart_filled else R.drawable.ic_heart),
            contentDescription = null,
        )
        Text(if (known == true) "Remove from My List" else "Add to My List", Modifier.padding(start = 8.dp))
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
