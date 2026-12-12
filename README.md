# Hoard Grab

Android app for saving videos, photos, GIFs and audio to the phone gallery. Downloads, queue management, search and playback run on Android. No desktop service is required.

## What it does

- **Share → Hoard Grab** starts one new download immediately by default. Share multiple links to choose what to save. The app recognizes X, Instagram, YouTube, TikTok, Reddit, Facebook, Pinterest, Bluesky, Vimeo, Twitch and SoundCloud, including common short links. Other HTTP(S) links can be selected manually. Actual availability depends on the extractor and the public content.
- **Descargar** accepts a pasted list, merges repeated links and offers to reopen previously saved posts. *Vista previa* asks the extractor for the title, author, duration and thumbnail when available. Choose individual entries when the extractor returns a list. A direct download is still possible when preview metadata is unavailable.
- **Formato** overrides the default for one batch. Choose the original automatic selection, a 1080p or 720p target, or M4A audio. Automatic mode prefers H.264 and AAC. A video link with a YouTube playlist parameter targets the individual video.
- Files go to `Movies/Hoard Grab`, `Pictures/Hoard Grab` or `Music/Hoard Grab` according to media type.
- **GIFs from X** are saved as real GIFs that loop. X serves them as silent clips that Android cannot read as they come (the gallery shows a broken 0-second video); the app repairs the clip and converts it.
- **Photo posts on X** are saved as photos at their original size, all of them when there are several. No sign-in needed.
- **Instagram photo posts**, single or carousel, are saved as photos. When the post has a song, the app also saves a video of the photos over that song, with the same excerpt the post plays. A carousel that mixes videos and photos saves both. This needs the Instagram session.
- **Accounts**: sign in to X and Instagram inside the app (username and password; Google sign-in does not work inside an embedded browser). The session is used for private accounts, sensitive content and rate limits. Public posts work without signing in.
- **Cola** keeps pending and failed downloads on the device. Tap an entry to move it next, remove it, cancel the current download or retry an error. Pausing lets the current item finish. After a restart, tap *Reanudar* to restart interrupted items from the beginning.
- **Biblioteca** plays videos, audio, images and animated GIFs. Search by title, file, author, site, collection or URL. Combine favorites with type, site, collection and date filters. Swipe right to toggle a favorite. The menu also opens an external player, shares the file, opens the post, copies its URL, removes the entry or deletes the file after confirmation. The history retains 300 recent unfiled items plus favorites and collections.
- **Ajustes** controls quick sharing, global and per-site formats, light/dark/system appearance, a platform filename prefix and subfolders by author, site or month. Optional Wi-Fi, battery and free-space checks apply before each download. Resume manually after a condition clears. Optional duplicate detection compares the SHA-256 of newly saved files against accessible files with a recorded hash in the library.
- **yt-dlp updates itself** every 24 h before a download, and retries once after updating when a download fails. *Actualizar yt-dlp* forces it.
- Readable errors in Spanish (nothing to save in the post, needs sign-in, deleted post, rate limit, no connection).

## Share sources with Links Hoard

Tap *Compartir enlaces* in the library (filters apply). Select the posts, then use *Copiar* to paste the list into the Links Hoard inbox or *Compartir* to send it as plain text. Each source appears once, including posts saved as multiple files. The individual file menu still shares the media itself.

## Faustus and MCP

Install the app and pair the device for USB debugging. On the computer, use Python 3.10+ and run `python -m pip install -r mcp/requirements.txt`. Add `python` with the absolute path to `mcp/server.py` as its argument to the MCP client (stdio). Put Android platform-tools on PATH or set `ANDROID_HOME`. Set `ANDROID_SERIAL` when more than one device is connected.

- With Magellan running in Hoard Hub, use <code>grab_discover</code> with a query, optional domain and limit (1–30). Review the public pages and pass only selected URLs to the preparation tool. Discovery runs on the computer without ADB or downloads. Outside the standard sibling layout, set <code>MAGELLAN_EXE</code> to the absolute path of the Magellan binary.
- `grab_prepare` takes a list of HTTP(S) addresses in `urls` and opens the app for review. The user starts the download on the phone. A successful response confirms delivery to Android.
- `grab_sources` reads unique source URLs from the paired device, newest first. It defaults to 30 entries. Use `limit` and `offset` to page through results until `next_offset` is null. Pass the returned `import_links` object directly to the Links Hoard `import_links` tool when it is present. Importing is a separate action.
- `grab_queue` reports pending and failed counts, pause state and activity. The pending count includes the active job.
- Android clients can send plain text via `ACTION_SEND` and `Intent.EXTRA_TEXT`. The read-only history query at `content://com.luissalet.hoardgrab.sources/history` is restricted to the app and ADB shell. It exposes source URLs only. No account session or media files are transferred.

## Install on the phone

1. On the phone: Settings → About phone → tap *Build number* 7 times; then Settings → System → Developer options → *USB debugging* on.
2. Plug the phone into the PC and accept the "Allow USB debugging" prompt.
3. Double-click `instalar.cmd`. It builds the APK, installs it and opens the app.

Requirements on the PC: Android Studio (its bundled JDK and the Android SDK).

## Build details

- Kotlin, Android views + Material 3, minSdk 29, targetSdk 36.
- Engine: [youtubedl-android](https://github.com/JunkFood02/youtubedl-android) 0.18.1 (embedded Python, yt-dlp and ffmpeg).
- One APK per ABI: `app-arm64-v8a-release.apk` (phones, ~64 MB) and `app-x86_64-release.apk` (emulator).
- Release builds are signed with the local debug key so they install over USB with no keystore setup.

## Tests

`gradlew testDebugUnitTest` runs the logic tests on the PC: link batches and mirror normalization, X photo links and sizes, Instagram carousel items. `gradlew connectedDebugAndroidTest` runs the media tests on a connected phone or emulator: clip repair, GIF conversion, photos over a song, and Instagram short codes.

## Code map

| File | Role |
| --- | --- |
| `MainActivity.kt`, `Controls.kt` | Navigation, sharing, accounts, download choices and settings |
| `Queue.kt` | Persistent queue and download preferences |
| `Library.kt`, `ViewerActivity.kt` | Search, filtering, collections and media playback |
| `Preview.kt` | Extractor metadata and multi-item selection |
| `ShareActivity.kt` | Receives shared links and opens review for batches |
| `DownloadService.kt` | Foreground queue, progress notification, retry after update, saving |
| `Engine.kt` | yt-dlp setup, update, download options, error classification |
| `Cookies.kt` | WebView sessions → Netscape `cookies.txt` for yt-dlp |
| `LoginActivity.kt` | In-app sign-in for X and Instagram |
| `Mp4Fix.kt` | Repairs the clips X serves for GIFs so Android can read them |
| `GifMaker.kt` | Silent clip → looping GIF (own palette, frame differences) |
| `InstaPhotos.kt` | Instagram photo posts and their song through the signed-in web API |
| `TweetPhotos.kt` | Photo posts on X through the public tweet endpoint, at original size |
| `PhotoVideo.kt` | Photos over a song as an MP4, with the phone's own encoder |
| `Store.kt` | Shared state, MediaStore saving, download history |
| `Links.kt` | Extracts URLs from shared text and normalises mirror domains |
| `SourcesProvider.kt` | Read-only Android source list for the MCP bridge |

## Limits

- Login is available for X and Instagram only. Other sites depend on public access and extractor support. Some formats and posts require credentials or are unavailable.
- The photo fallbacks for X and Instagram run on direct downloads. A preview only lists the entries returned by the video extractor. A resolution target cannot resize a single fixed-format source.
- Photos on X come from X's public tweet endpoint; if X stops serving it, photo posts fail with "no video or photos". Mixed carousels on Instagram need the signed-in session to get their photos.
- GIFs are saved at up to 480 px wide and 20 frames per second, and are much larger than the clip they come from.
- No Play Store distribution: it is installed from the PC.
