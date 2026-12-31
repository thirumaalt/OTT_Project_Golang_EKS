package com.myflix.app

import android.app.Application
import androidx.annotation.VisibleForTesting
import com.myflix.app.data.MyFlixApi
import com.myflix.app.data.Session
import com.myflix.app.data.StoredSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds the objects that live as long as the app does. */
class MyFlixApp : Application() {
    lateinit var session: Session
        private set
    lateinit var api: MyFlixApi
        private set

    /** For work that must finish after a screen closes, such as saving the watch position. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        session = StoredSession(this)
        useServer(BuildConfig.API_URL)
    }

    /** Separate so that tests can point the app at a fake server. */
    @VisibleForTesting
    fun useServer(url: String) {
        api = MyFlixApi(url, session)
    }
}
