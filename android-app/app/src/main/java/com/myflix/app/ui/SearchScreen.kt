package com.myflix.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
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
    data class Found(val videos: List<Video>) : Results
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(api: MyFlixApi, onOpen: (Video) -> Unit, onBack: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<Results>(Results.Idle) }
    var attempt by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }

    // Restarts on every keystroke, so a request goes out only after a pause in typing.
    LaunchedEffect(query.trim(), attempt) {
        val q = query.trim()
        if (q.toByteArray().size < 2) { // the API refuses anything shorter
            results = Results.Idle
            return@LaunchedEffect
        }
        results = Results.Loading
        delay(350)
        results = try {
            Results.Found(api.search(q))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Results.Failed(friendly(e))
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
                        placeholder = { Text("Search titles") },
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
        val modifier = Modifier.padding(padding)
        when (val r = results) {
            Results.Idle -> Message("Type at least 2 letters of a title.", modifier)
            Results.Loading -> Loading(modifier)
            is Results.Failed -> Message(r.message, modifier) { attempt++ }
            is Results.Found ->
                if (r.videos.isEmpty()) {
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
                    }
                }
        }
    }
}
