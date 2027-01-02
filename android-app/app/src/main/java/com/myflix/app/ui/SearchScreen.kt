package com.myflix.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.myflix.app.R
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private sealed interface Results {
    data object Idle : Results
    data object Loading : Results
    data class Failed(val message: String) : Results
    /** [closest]: titles that fit by meaning, not by name. */
    data class Found(val videos: List<Video>, val closest: List<Video> = emptyList()) : Results
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(api: MyFlixApi, onOpen: (Video) -> Unit, onBack: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<Category?>(null) } // null: all
    var results by remember { mutableStateOf<Results>(Results.Idle) }
    var attempt by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }

    // Restarts on every keystroke, so a request goes out only after a pause in typing.
    LaunchedEffect(query.trim(), category, attempt) {
        val q = query.trim()
        if (q.toByteArray().size < 2) { // the API refuses anything shorter
            results = Results.Idle
            return@LaunchedEffect
        }
        results = Results.Loading
        delay(350)
        val found = try {
            api.search(q, category?.api)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            results = Results.Failed(friendly(e))
            return@LaunchedEffect
        }
        // Search by meaning is slower and covers all categories, so matches by name show first.
        val byMeaning = category == null && q.length >= 3
        if (found.isNotEmpty() || !byMeaning) results = Results.Found(found)
        if (byMeaning) {
            val names = found.map { it.path }.toSet()
            val closest = quietly { api.searchByMeaning(q) }.orEmpty().filter { it.path !in names }.take(12)
            results = Results.Found(found, closest)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconAction(R.drawable.ic_back, "Back", onBack) },
                title = {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Title or description") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (listOf(null) + Category.entries).forEach { c ->
                    FilterChip(category == c, onClick = { category = c }, label = { Text(c?.label ?: "All") })
                }
            }
            val modifier = Modifier.weight(1f)
            when (val r = results) {
                Results.Idle -> Message("Type a title, or describe what you feel like watching.", modifier)
                Results.Loading -> Loading(modifier)
                is Results.Failed -> Message(r.message, modifier) { attempt++ }
                is Results.Found ->
                    if (r.videos.isEmpty() && r.closest.isEmpty()) {
                        Message("No titles match \"${query.trim()}\".", modifier)
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(110.dp),
                            modifier = modifier,
                            contentPadding = PaddingValues(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            items(r.videos, key = { it.path }) { v -> VideoCard(api, v) { onOpen(v) } }
                            if (r.closest.isNotEmpty()) {
                                item(key = "closest", span = { GridItemSpan(maxLineSpan) }) {
                                    Text("Closest matches", style = MaterialTheme.typography.titleMedium)
                                }
                                items(r.closest, key = { it.path }) { v -> VideoCard(api, v) { onOpen(v) } }
                            }
                        }
                    }
            }
        }
    }
}
