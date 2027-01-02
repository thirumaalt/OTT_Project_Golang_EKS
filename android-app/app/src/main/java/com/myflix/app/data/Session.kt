package com.myflix.app.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SessionState(
    val token: String,
    val userId: Long,
    val username: String,
    val profile: Profile? = null,
)

/** Who is logged in. The whole UI follows [state]: null means "show the login screen". */
interface Session {
    val state: StateFlow<SessionState?>

    /** Set when the server ended the session, so the login screen can say so and fill in the email. */
    val expired: SessionState?

    /** Logs in, changes the profile, or logs out with null. */
    fun update(new: SessionState?)

    /** The server refused the token: back to login, but remember who it was. */
    fun expire()
}

/** Keeps the session in the app's private storage, so it survives a restart. */
class StoredSession(context: Context) : Session {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val flow = MutableStateFlow(load())
    override val state: StateFlow<SessionState?> = flow

    override var expired: SessionState? = null
        private set

    override fun update(new: SessionState?) {
        expired = null
        store(new)
    }

    override fun expire() {
        expired = flow.value?.copy(token = "")
        store(null)
    }

    private fun store(new: SessionState?) {
        flow.value = new
        prefs.edit {
            if (new == null) remove(KEY) else putString(KEY, Json.encodeToString(new))
        }
    }

    private fun load(): SessionState? =
        prefs.getString(KEY, null)?.let { runCatching { Json.decodeFromString<SessionState>(it) }.getOrNull() }

    private companion object {
        const val KEY = "state"
    }
}
