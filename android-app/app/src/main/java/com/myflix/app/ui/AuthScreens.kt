package com.myflix.app.ui

import android.util.Patterns
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.myflix.app.data.ApiException
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Profile
import com.myflix.app.data.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(api: MyFlixApi, expired: SessionState?) {
    var signingUp by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf(expired?.username.orEmpty()) }
    var password by remember { mutableStateOf("") } // not saved to disk
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val ready = !busy && email.isNotBlank() && password.isNotEmpty() && (!signingUp || name.isNotBlank())

    fun submit() {
        if (!ready) return
        // The server's own rules, checked here so the message is clear.
        if (signingUp && !Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()) {
            error = "Enter a valid email address."
            return
        }
        if (signingUp && password.length < 8) {
            error = "The password needs at least 8 characters."
            return
        }
        busy = true
        error = null
        scope.launch {
            try {
                // On success the session change swaps the screen.
                if (signingUp) api.signUp(name.trim(), email.trim(), password) else api.login(email.trim(), password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when ((e as? ApiException)?.status) {
                    401 -> "Wrong email or password."
                    409 -> "Couldn't create the account. This email may already have one."
                    else -> friendly(e)
                }
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "MyFlix",
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        if (expired != null && !signingUp && error == null) {
            Text("You were signed out. Sign in to carry on.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val field = Modifier.widthIn(max = 420.dp).fillMaxWidth()
        if (signingUp) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = field,
            )
        }
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = field,
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = field,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = { submit() }, enabled = ready, modifier = field) {
            Text(if (busy) "Please wait…" else if (signingUp) "Create account" else "Sign in")
        }
        TextButton(
            enabled = !busy,
            onClick = {
                signingUp = !signingUp
                error = null
            },
        ) { Text(if (signingUp) "I already have an account" else "New here? Sign up") }
    }
}

@Composable
fun ProfileScreen(api: MyFlixApi, userId: Long, onSelect: (Profile) -> Unit, onLogout: () -> Unit) {
    var profiles by remember { mutableStateOf<List<Profile>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Profile?>(null) }
    val scope = rememberCoroutineScope()

    /** Runs a change on the server, then loads the list again. */
    fun change(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                attempt++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = friendly(e)
            }
        }
    }

    LaunchedEffect(attempt) {
        error = null
        try {
            profiles = api.profiles(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendly(e)
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(if (managing) "Tap a profile to delete it" else "Who's watching?", style = MaterialTheme.typography.headlineMedium)
        val list = profiles
        when {
            error != null -> Message(error!!, Modifier.weight(1f)) { attempt++ }
            list == null -> Loading(Modifier.weight(1f))
            list.isEmpty() -> Message("No profiles yet. Add one to start.", Modifier.weight(1f))
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(120.dp),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(list, key = { it.id }) { p ->
                    Column(
                        Modifier.clickable { if (managing) deleting = p else onSelect(p) }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AsyncImage(
                            model = p.avatarUrl,
                            contentDescription = null,
                            modifier = Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)),
                        )
                        Text(p.name, Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { adding = true }) { Text("Add profile") }
            if (managing || !list.isNullOrEmpty()) {
                OutlinedButton(onClick = { managing = !managing }) { Text(if (managing) "Done" else "Manage profiles") }
            }
        }
        TextButton(onClick = onLogout) { Text("Log out") }
    }

    if (adding) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add profile") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        adding = false
                        change { api.createProfile(userId, name.trim()) }
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
        )
    }

    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${profile.name}?") },
            text = { Text("This profile's list and watch history go with it. This can't be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        change { api.deleteProfile(profile.id) }
                    },
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}
