package com.myflix.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.myflix.app.R
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Video
import kotlinx.coroutines.CancellationException

/** Loads each time it shows, so a title removed on its own page is gone when you come back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyListScreen(api: MyFlixApi, profileId: Long, onOpen: (Video) -> Unit, onBack: () -> Unit) {
    var videos by remember { mutableStateOf<List<Video>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        error = null
        try {
            videos = api.watchlist(profileId)
                .distinctBy { it.mediaPath }
                // The list holds only file paths; the player looks up the HLS version.
                .map { Video(title = MyFlixApi.titleFromPath(it.mediaPath), path = it.mediaPath) }
                .asReversed() // newest first
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendly(e)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("My List") },
                navigationIcon = { IconAction(R.drawable.ic_back, "Back", onBack) },
            )
        },
    ) { padding ->
        val modifier = Modifier.padding(padding)
        val list = videos
        val failed = error
        when {
            failed != null -> Message(failed, modifier) { attempt++ }
            list == null -> Loading(modifier)
            list.isEmpty() -> Message("Your list is empty. Open a title and tap Add to My List.", modifier)
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(110.dp),
                modifier = modifier,
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(list, key = { it.path }) { v -> VideoCard(api, v) { onOpen(v) } }
            }
        }
    }
}
