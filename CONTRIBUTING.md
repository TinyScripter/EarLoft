# Contributing to EarLoft

Bug reports and ideas are welcome in the
[issue tracker](https://github.com/TinyScripter/EarLoft/issues). For code changes, please open an issue first
to discuss them and make sure unit tests pass (see [Tests](#tests)).

This page is for developers: tech stack, architecture, project structure and how to build EarLoft. What the app does
and how to use it is described on the [website](https://earloft.kleinabersmart.de).

## Tech stack

The exact versions are in [`gradle/libs.versions.toml`](gradle/libs.versions.toml).

| Area | Technology |
|---|---|
| Language / build | Kotlin, Gradle (wrapper), Android Gradle Plugin, version catalog, convention plugins in `build-logic` |
| Phone UI | Jetpack Compose, Material 3, Navigation 3, MaterialKolor |
| Wear UI | Compose for Wear OS Material 3 |
| Playback | Media3: ExoPlayer, `MediaLibraryService`, `OkHttpDataSource`, `SimpleCache`, Cast |
| Database | Room with FTS4 search and auto-migrations |
| Network / images | OkHttp, kotlinx.serialization, Coil; Subsonic, Jellyfin/Emby, Plex, Audiobookshelf, gpodder, Google Drive (REST, app folder) and RSS/Atom (own XML parser) |
| DI | Hilt |
| Background work | WorkManager (sync queue, downloads, offline images, sync between devices) |
| Secrets / sign-in | Android Keystore (AES-GCM) + DataStore; Auth Tab (AndroidX Browser) with PKCE for the Audiobookshelf OpenID sign-in; Google Play services Authorization API (`drive.appdata`) for Google Drive |
| Widget | Jetpack Glance |
| Phone ↔ watch | Wearable Data Layer (`DataClient`, `MessageClient`, `ChannelClient`) |

SDK levels: `minSdk` 26 (phone) and 30 (watch), `compileSdk` / `targetSdk` 37, Java 17.

## Architecture in short

- **Local database as single source of truth.** The UI only reads from Room; network access runs in the background.
- **Logical song vs. physical source.** A `songs` row is the song the user sees; each file or server entry is a
  `song_sources` row. A merge resolver (MusicBrainz IDs, then normalized artist/album/title) joins them across sources.
- **Sources are resolved at load time.** Queue items only carry `earloft://song/<id>`; a `ResolvingDataSource` decides
  between local file, download and stream when playback starts, so queues survive downloads finishing or servers
  going offline.
- **One `OkHttpClient`.** Interceptors add the server authentication (Subsonic, Jellyfin/Emby, Plex, Audiobookshelf), so
  stream and cover URLs stay stable and cacheable and contain no secrets. An expired Audiobookshelf access token is
  renewed once, even when several requests fail at the same time.
- **Offline changes** (favorites, playlists, scrobbles) go through a sync queue that coalesces actions and retries
  with backoff.
- **Images are kept offline.** After each library change a worker loads missing covers, podcast and author pictures
  over Wi-Fi into app storage (outside the cache) and removes the ones no longer needed.
- **Audiobooks and podcast episodes share one model.** Both are `books` rows (`kind = BOOK` or `EPISODE`) with files, chapters
  and a progress entry; a position in the whole audiobook is converted to a file and offset when playback starts. The same
  player service, download workers and "continue listening" logic serve both.
- **Sync between devices through a ledger.** Everything that syncs is kept in `sync_records` under a key that is the
  same on every device (feed address and episode GUID instead of database IDs). Channels exchange the changes since
  their last run: Google Drive as one compressed file per device in the app folder (plus one per device and month for the
  music listening history, which only ever grows), gpodder through its API. The newer
  change wins, deletions travel as tombstones, and none are applied before a channel's first exchange is complete.
  Listening time is a sum: each device publishes its own share, the others add it up.
- **Browse tree for Android Auto and the system media controls** comes from one `MediaLibraryService`, split by area
  (music, podcasts, audiobooks). The watch app has its own player and database and talks to the phone over the Wearable
  Data Layer.

## Project structure

```text
:app                  Phone UI, navigation, widget, Cast, notifications, DI wiring
:wear                 Wear OS app (standalone downloads and playback, remote control of the phone)
:core:model           Plain Kotlin data classes
:core:common          Dispatchers, normalization, shared helpers
:core:database        Room entities, DAOs, FTS, migrations
:core:network         OkHttp client, Subsonic / Jellyfin / Emby / Plex / Audiobookshelf APIs (incl. OpenID), gpodder and Drive APIs, podcast feed parser
:core:datasource      Local (MediaStore: music, Audiobooks, Podcasts), Subsonic, Jellyfin/Emby and Plex data sources
:core:data            Repositories (music, books, podcasts), library syncer, merge resolver, sync queue, sync between devices, search, offline images
:core:download        Download workers (songs, books, episodes), resumable transfers, storage
:core:playback        Media library service, ReplayGain, source resolution, book/episode playback, Auto browse tree
:core:designsystem    Theme and shared phone components
:core:wearsync        Phone ↔ watch protocol
build-logic/          Convention plugins
```

## Building from source

### Prerequisites

- A recent **Android Studio** that supports the Android Gradle Plugin version in
  [`gradle/libs.versions.toml`](gradle/libs.versions.toml).
- **JDK 17 or newer** (the build targets Java 17; the Gradle wrapper downloads Gradle itself).
- **Android SDK Platform 37** and current build tools (Android Studio offers to install them).
- For the watch: a Wear OS device or emulator (API 30+). For the phone: Android 8.0+ (API 26+).

### Build

```bash
git clone https://github.com/TinyScripter/EarLoft.git
cd EarLoft

./gradlew :app:assembleDebug      # phone APK  -> app/build/outputs/apk/debug/
./gradlew :wear:assembleDebug     # watch APK  -> wear/build/outputs/apk/debug/
```

Install on a connected device or emulator:

```bash
./gradlew :app:installDebug
./gradlew :wear:installDebug
```

Phone and watch app share the application ID, so with both a phone and a watch connected, choose the device with
`ANDROID_SERIAL` (for example `ANDROID_SERIAL=emulator-5554 ./gradlew :app:installDebug`); otherwise Gradle installs
the phone app on the watch too.

If Gradle cannot find the SDK, create `local.properties` in the project root with `sdk.dir=/path/to/Android/Sdk`
(Android Studio does this for you).

The release builds come with a Podcast Index key. In your own build, the podcast directory Podcast Index is only offered
if you add your own [Podcast Index API key](https://api.podcastindex.org) to `local.properties` (`podcastindex.key` and
`podcastindex.secret`); otherwise it is missing from the settings. fyyd needs no key and is offered in every build
(`fyyd.enabled=false` leaves it out).

The sync via Google Drive only works in builds signed with a key that is registered for Google Drive access, which is
the case for the release builds. For your own build, create an OAuth client of type *Android* in a Google Cloud project
(with the Google Drive API and the `drive.appdata` scope) for the application ID and the SHA-1 of your signing key;
otherwise turning it on reports that Google Drive is not available. The gpodder sync works in every build.

### Tests

```bash
./gradlew testDebugUnitTest :core:model:test :core:common:test   # unit tests of all modules
```

### Release build and signing

Release builds are optimized with R8. To sign them, create `keystore.properties` in the project root (it is not
checked in):

```properties
storeFile=/path/to/your.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without this file `release` builds still run, but the APK stays unsigned.

Phone and watch share one version, set in [`gradle.properties`](gradle.properties) (`VERSION_MAJOR`, `VERSION_MINOR`,
`VERSION_PATCH`, `VERSION_TYPE` = `beta`, `rc` or `release`, `VERSION_BUILD_NUM`). The build derives `versionName`
(for example `1.5.0-beta01`) and `versionCode` from it; the first digit of the `versionCode` is `1` for the phone and
`2` for the watch, so both can be published in the same store listing.

```bash
./gradlew :app:assembleRelease :wear:assembleRelease
```

### Trying it with a local Navidrome (or Audiobookshelf)

Any Navidrome instance works. For an emulator, start Navidrome on your computer and forward the port, so the app can
use `http://127.0.0.1:4533`:

```bash
adb reverse tcp:4533 tcp:4533
```

Audiobookshelf works the same way, with its own port (by default `13378`).

