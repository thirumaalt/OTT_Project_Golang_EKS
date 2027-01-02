package com.myflix.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.myflix.app.R
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Profile
import com.myflix.app.data.RecommendationPage
import com.myflix.app.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/** What the API calls each category, and what the tab says. */
enum class Category(val api: String, val label: String) {
    Movies("Movies", "Movies"),
    Series("Series", "TV Shows"),
    Anime("Anime", "Anime"),
}

enum class Sort(val api: String, val label: String) {
    Newest("date_desc", "Newest"),
    Oldest("date_asc", "Oldest"),
    AtoZ("title_asc", "A–Z"),
    ZtoA("title_desc", "Z–A"),
}

data class ContinueItem(val video: Video, val progress: Float)

data class Suggestion(val video: Video, val reason: String?)

data class SuggestionRow(val key: String, val title: String, val items: List<Suggestion>)

data class HomeState(
    val category: Category = Category.Movies,
    val sort: Sort = Sort.Newest,
    /** The big title on top, picked at random. */
    val featured: Video? = null,
    val videos: List<Video> = emptyList(),
    val total: Int? = null, // null until the first page arrives
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
    val continueWatching: List<ContinueItem> = emptyList(),
    val suggestions: List<SuggestionRow> = emptyList(),
) {
    val hasMore: Boolean get() = total == null || videos.size < total
}

class HomeViewModel(
    private val api: MyFlixApi,
    private val userId: Long,
    private val profileId: Long,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state
    private var pageJob: Job? = null
    private var suggestionJob: Job? = null

    init {
        loadMore()
        loadSuggestions()
    }

    fun select(category: Category) {
        if (category != _state.value.category) startOver(category, _state.value.sort)
    }

    fun sort(sort: Sort) {
        if (sort != _state.value.sort) startOver(_state.value.category, sort)
    }

    private fun startOver(category: Category, sort: Sort) {
        pageJob?.cancel()
        _state.update {
            HomeState(category, sort, continueWatching = it.continueWatching, suggestions = it.suggestions)
        }
        loadMore()
    }

    /** Pull to refresh: the old titles stay on screen until the new ones are here. */
    fun refresh() {
        pageJob?.cancel()
        _state.update { it.copy(refreshing = true) }
        api.forgetLibrary()
        refreshHistory()
        loadSuggestions()
        loadPage(first = true)
    }

    fun loadMore() {
        val now = _state.value
        if (now.loading || !now.hasMore) return
        loadPage(first = false)
    }

    private fun loadPage(first: Boolean) {
        val now = _state.updateAndGet { it.copy(loading = true, error = null) }
        val before = if (first) emptyList() else now.videos
        pageJob = viewModelScope.launch {
            try {
                val page = api.library(now.category.api, now.sort.api, offset = before.size, limit = PAGE)
                val new = page.results.orEmpty()
                _state.update {
                    // distinct: a file added while scrolling shifts the pages by one
                    val all = (before + new).distinctBy(Video::path)
                    it.copy(
                        videos = all,
                        total = if (new.isEmpty()) all.size else page.total,
                        featured = if (before.isEmpty()) all.randomOrNull() else it.featured,
                        loading = false,
                        refreshing = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, refreshing = false, error = friendly(e)) }
            }
        }
    }

    /** Called each time the screen shows, so it is current after watching something. */
    fun refreshHistory() {
        viewModelScope.launch {
            try {
                val items = api.history(profileId)
                    .filter { it.resumePoint != null }
                    .take(20)
                    .map {
                        ContinueItem(
                            // No HLS link in the history; the player looks it up.
                            Video(title = MyFlixApi.titleFromPath(it.mediaPath), path = it.mediaPath),
                            it.progressSeconds.toFloat() / it.totalDuration,
                        )
                    }
                _state.update { it.copy(continueWatching = items) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The row is an extra: leave it as it was.
            }
        }
    }

    /** The website's rule: normal rows at once, and the AI row in front of them when it is ready. */
    private fun loadSuggestions() {
        suggestionJob?.cancel()
        suggestionJob = viewModelScope.launch {
            val files = quietly { api.libraryByTitle() }.orEmpty()
            if (files.isEmpty()) return@launch

            launch {
                val rows = quietly { api.recommendations(userId) }?.toRows(files).orEmpty()
                    .filter { it.key != "recent" } // the same as "Continue watching"
                _state.update { s -> s.copy(suggestions = merge(s.suggestions.filter { it.key == AI }, rows)) }
            }
            launch {
                repeat(AI_TRIES) {
                    val page = quietly { api.aiRecommendations(userId) } ?: return@launch
                    val rows = page.toRows(files).filter { it.key == AI }
                    _state.update { s -> s.copy(suggestions = merge(rows, s.suggestions.filter { it.key != AI })) }
                    if (!page.pending) return@launch
                    delay(10_000)
                }
            }
        }
    }

    private fun merge(ai: List<SuggestionRow>, rest: List<SuggestionRow>) =
        ai + if (ai.isEmpty()) rest else rest.filter { it.key != "because" }

    /** Keeps only titles we have a file for. */
    private fun RecommendationPage.toRows(files: Map<String, Video>): List<SuggestionRow> =
        rows.orEmpty().distinctBy { it.key }.map { row ->
            val items = row.items.orEmpty()
                .mapNotNull { t -> files[MyFlixApi.titleKey(t.title)]?.let { Suggestion(it, t.reason?.ifBlank { null }) } }
                .distinctBy { it.video.path }
            SuggestionRow(row.key, row.title, items)
        }.filter { it.items.isNotEmpty() }

    private companion object {
        const val PAGE = 36
        const val AI = "ai"
        const val AI_TRIES = 7
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    api: MyFlixApi,
    userId: Long,
    profile: Profile,
    onOpen: (Video) -> Unit,
    onPlay: (Video) -> Unit,
    onMyList: () -> Unit,
    onSearch: () -> Unit,
    onSwitchProfile: () -> Unit,
    onLogout: () -> Unit,
) {
    val model = viewModel(key = "home-${profile.id}") { HomeViewModel(api, userId, profile.id) }
    val state by model.state.collectAsStateWithLifecycle()

    LifecycleResumeEffect(model) {
        model.refreshHistory()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("MyFlix", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                },
                actions = {
                    IconAction(R.drawable.ic_heart, "My List", onMyList)
                    IconAction(R.drawable.ic_search, "Search", onSearch)
                    Box {
                        var open by remember { mutableStateOf(false) }
                        IconAction(R.drawable.ic_person, "Account") { open = true }
                        DropdownMenu(open, onDismissRequest = { open = false }) {
                            DropdownMenuItem({ Text("Profiles (${profile.name})") }, onSwitchProfile)
                            DropdownMenuItem({ Text("Log out") }, onLogout)
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = state.category.ordinal) {
                Category.entries.forEach { c ->
                    Tab(c == state.category, onClick = { model.select(c) }, text = { Text(c.label) })
                }
            }
            val error = state.error
            PullToRefreshBox(state.refreshing, onRefresh = model::refresh, Modifier.fillMaxSize()) {
                when {
                    state.videos.isEmpty() && error != null -> Message(error, onRetry = model::loadMore)
                    state.videos.isEmpty() && state.total == null -> Loading()
                    state.videos.isEmpty() && state.continueWatching.isEmpty() && state.suggestions.isEmpty() ->
                        Message("Nothing in ${state.category.label} yet.")
                    else -> VideoGrid(api, state, onOpen, onPlay, model::sort, model::loadMore)
                }
            }
        }
    }
}

@Composable
private fun VideoGrid(
    api: MyFlixApi,
    state: HomeState,
    onOpen: (Video) -> Unit,
    onPlay: (Video) -> Unit,
    onSort: (Sort) -> Unit,
    onLoadMore: () -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (state.error != null && !state.hasMore) {
            item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
                Text(state.error, color = MaterialTheme.colorScheme.error)
            }
        }
        state.featured?.let { video ->
            item(key = "featured", span = { GridItemSpan(maxLineSpan) }) {
                Featured(api, video, onOpen = { onOpen(video) }, onPlay = { onPlay(video) })
            }
        }
        if (state.continueWatching.isNotEmpty()) {
            item(key = "continue", span = { GridItemSpan(maxLineSpan) }) {
                Shelf("Continue watching") {
                    items(state.continueWatching, key = { it.video.path }) { item ->
                        VideoCard(api, item.video, Modifier.width(110.dp), item.progress) { onOpen(item.video) }
                    }
                }
            }
        }
        state.suggestions.forEach { row ->
            item(key = "row-${row.key}", span = { GridItemSpan(maxLineSpan) }) {
                Shelf(row.title) {
                    items(row.items, key = { it.video.path }) { item ->
                        Column(Modifier.width(if (item.reason == null) 110.dp else 150.dp)) {
                            VideoCard(api, item.video) { onOpen(item.video) }
                            item.reason?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (state.videos.isNotEmpty()) {
            item(key = "all", span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "All ${state.category.label}",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Box {
                        var open by remember { mutableStateOf(false) }
                        TextButton(onClick = { open = true }) { Text("Sort: ${state.sort.label}") }
                        DropdownMenu(open, onDismissRequest = { open = false }) {
                            Sort.entries.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text(s.label) },
                                    onClick = {
                                        open = false
                                        onSort(s)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        items(state.videos, key = { it.path }) { video ->
            VideoCard(api, video) { onOpen(video) }
        }
        if (state.hasMore) {
            item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                val error = state.error
                if (error != null) {
                    Message(error, onRetry = onLoadMore)
                } else {
                    // Reaching this item means the end of the list is on screen.
                    LaunchedEffect(state.videos.size) { onLoadMore() }
                    Box(Modifier.padding(24.dp)) { Text("Loading more…") }
                }
            }
        }
    }
}

@Composable
private fun Featured(api: MyFlixApi, video: Video, onOpen: () -> Unit, onPlay: () -> Unit) {
    val meta = metadataOf(api, video.title)
    Box(
        Modifier.fillMaxWidth().aspectRatio(16f / 10f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onOpen),
    ) {
        AsyncImage(
            model = meta?.backdropUrl ?: meta?.posterUrl,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                video.title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Button(onPlay) {
                Icon(painterResource(R.drawable.ic_play), contentDescription = null)
                Text("Play", Modifier.padding(start = 4.dp))
            }
        }
    }
}

/** A titled row that scrolls sideways. */
@Composable
fun Shelf(title: String, content: LazyListScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}
