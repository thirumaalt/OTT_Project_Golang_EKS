# MyFlix for Android

Sign-up, profiles, browse, search, My List, recommendations and video playback, using the same API as the website.
Kotlin, Jetpack Compose and Media3 (ExoPlayer). Runs on Android 7.0 (API 24) and newer.

## Run it

1. In a current Android Studio (it must support Android Gradle Plugin 9.5), choose **Open** and pick this folder.
2. Let the sync finish. Android Studio downloads the SDK it needs.
3. Turn on USB debugging on your phone, connect it, and press **Run**.

From a terminal, with the Android SDK installed:

```bash
./gradlew installDebug        # build and install on the connected phone
./gradlew testDebugUnitTest   # tests, no phone needed
```

## Server address

The app talks to `https://api.myflixt.com`, set as `myflix.apiUrl` in `gradle.properties`.
For a local cluster (plain http works in debug builds only):

```bash
./gradlew installDebug -Pmyflix.apiUrl=http://<node-ip>:31911
```

## Where things are

| File | What it does |
| --- | --- |
| `data/MyFlixApi.kt` | Every API call, and the login token |
| `data/Session.kt` | Who is logged in, kept across restarts |
| `ui/Root.kt` | Which screen shows when |
| `ui/HomeScreen.kt` | Movies / TV Shows / Anime, Continue watching and recommendations |
| `ui/MyListScreen.kt` | The saved titles of the profile |
| `ui/SearchScreen.kt`, `ui/DetailScreen.kt` | Search, and the page for one title |
| `ui/PlayerScreen.kt` | Playback, resume, quality, subtitles, and saving the position |
| `ui/PictureInPicture.kt` | The small floating window |
| `src/test` | API tests, and a walk through the screens against a fake server |

## Good to know

- The token goes in the `Authorization` header for video too, so it does not end up in URLs or logs.
- Tokens last 24 hours, so the app asks you to log in again each day.
- Transcoded titles play as HLS. Others play the original file, which depends on the phone's codecs.
