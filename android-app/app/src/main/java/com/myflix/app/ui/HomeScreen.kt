package com.myflix.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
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
import kotlinx.coroutines.launch

/** What the API calls each category, and what the tab says. */
enum class Category(val api: String, val label: String) {
    Movies("Movies", "Movies"),
    Series("Series", "TV Shows"),
    Anime("Anime", "Anime"),
}

data class ContinueItem(val video: Video, val progress: Float)

data class Suggestion(val video: Video, val reason: String?)

data class SuggestionRow(val key: String, val title: String, val items: List<Suggestion>)

data class HomeState(
    val category: Category = Category.Movies,
    val videos: List<Video> = emptyList(),
    val total: Int? = null, // null until the first page arrives
    val loading: Boolean = false,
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

    init {
        loadMore()
        loadSuggestions()
    }

    fun select(category: Category) {
        if (category == _state.value.category) return
        pageJob?.cancel()
        _state.update {
            HomeState(category, continueWatching = it.continueWatching, suggestions = it.suggestions)
        }
        loadMore()
    }

    fun loadMore() {
        val now = _state.value
        if (now.loading || !now.hasMore) return
        _state.update { it.copy(loading = true, error = null) }
        pageJob = viewModelScope.launch {
            try {
                val page = api.library(now.category.api, offset = now.videos.size, limit = PAGE)
                val new = page.results.orEmpty()
                _state.update {
                    // distinct: a file added while scrolling shifts the pages by one
                    val all = (it.videos + new).distinctBy(Video::path)
                    it.copy(videos = all, total = if (new.isEmpty()) all.size else page.total, loading = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = friendly(e)) }
            }
        }
    }

    /** Called each time the screen shows, so it is current after watching something. */
    fun refreshHistory() {
        viewModelScope.launch {
            try {
                val items = api.history(profileId)
                    .filter { it.totalDuration > 0 && it.progressSeconds < it.totalDuration * FINISHED }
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
        viewModelScope.launch {
            val files = orNull { api.wholeLibrary() }.orEmpty().associateByFirst { MyFlixApi.titleKey(it.title) }
            if (files.isEmpty()) return@launch

            launch {
                val rows = orNull { api.recommendations(userId) }?.toRows(files).orEmpty()
                    .filter { it.key != "recent" } // the same as "Continue watching"
                _state.update { s -> s.copy(suggestions = merge(s.suggestions.filter { it.key == AI }, rows)) }
            }
            launch {
                repeat(AI_TRIES) {
                    val page = orNull { api.aiRecommendations(userId) } ?: return@launch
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

    /** Suggestions are an extra: when they fail, the rows just don't show. */
    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val PAGE = 36
        const val AI = "ai"
        const val AI_TRIES = 7
    }
}

private fun <K, V> List<V>.associateByFirst(key: (V) -> K): Map<K, V> = asReversed().associateBy(key)

/** Past this share of the running time a video counts as watched. */
const val FINISHED = 0.95

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    api: MyFlixApi,
    userId: Long,
    profile: Profile,
    onOpen: (Video) -> Unit,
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
                            DropdownMenuItem({ Text("Switch profile (${profile.name})") }, onSwitchProfile)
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
            when {
                state.videos.isEmpty() && error != null -> Message(error, onRetry = model::loadMore)
                state.videos.isEmpty() && state.total == null -> Loading()
                state.videos.isEmpty() && state.continueWatching.isEmpty() && state.suggestions.isEmpty() ->
                    Message("Nothing in ${state.category.label} yet.")
                else -> VideoGrid(api, state, onOpen, model::loadMore)
            }
        }
    }
}

@Composable
private fun VideoGrid(api: MyFlixApi, state: HomeState, onOpen: (Video) -> Unit, onLoadMore: () -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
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
        if (state.continueWatching.isNotEmpty() || state.suggestions.isNotEmpty()) {
            item(key = "all", span = { GridItemSpan(maxLineSpan) }) {
                Text("All ${state.category.label}", style = MaterialTheme.typography.titleMedium)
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

/** A titled row that scrolls sideways. */
@Composable
private fun Shelf(title: String, content: LazyListScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}
