package com.myflix.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.myflix.app.R
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(api: MyFlixApi, profileId: Long, video: Video, onPlay: () -> Unit, onBack: () -> Unit) {
    val meta = metadataOf(api, video.title)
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
                if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), color = secondary)
                Button(onPlay, Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_play), contentDescription = null)
                    Text("Play", Modifier.padding(start = 8.dp))
                }
                MyListButton(api, profileId, video)
                meta?.overview?.takeIf { it.isNotBlank() }?.let { Text(it) }
                meta?.credits?.cast?.take(5)?.takeIf { it.isNotEmpty() }?.let { cast ->
                    Text("Starring: " + cast.joinToString { it.name }, color = secondary)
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
