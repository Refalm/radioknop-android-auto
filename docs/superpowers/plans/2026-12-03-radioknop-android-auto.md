# RADIOKNOP Android Auto & Mobile Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the official native Android and Android Auto media app for RADIOKNOP.NL (`nl.radioknop.auto`) with instant playback resumption, minimal-tap switching across recent stations and genres, live/voice search, and 24-hour disk caching of `api.php`.

**Architecture:** Single-module Android app (`:app`) cleanly split by responsibility into pure-Kotlin `domain`, persistence/network `data`, Media3 `playback` (`MediaLibraryService` + `ExoPlayer` + `ArtworkContentProvider`), and Jetpack Compose `ui`. Both Android Auto and the phone UI connect to the same `RadioknopMediaLibraryService` and shared `AppContainer` so playback state, recent history, search, and disk cache stay completely synchronized.

**Tech Stack:** Kotlin 2.1.10, Android Gradle Plugin 8.7.3 (Gradle 8.11.1, Amazon Corretto JDK 21), Jetpack Compose Material 3 (BOM `2025.02.00`), AndroidX Media3 `1.5.1` (`media3-exoplayer`, `media3-session`), AndroidX DataStore Preferences `1.1.2`, OkHttp `4.12.0`, Kotlinx Serialization JSON `1.8.0`, Kotlinx Coroutines `1.10.1`, JUnit 4 + Coroutines Test + Robolectric `4.14.1`.

**Spec:** [docs/superpowers/specs/2026-12-03-radioknop-android-auto-design.md](../specs/2026-12-03-radioknop-android-auto-design.md)

## Global Constraints

- Official app of `radioknop.nl`, display name **RADIOKNOP**, `applicationId = "nl.radioknop.auto"`, `ArtworkContentProvider` authority `"nl.radioknop.auto.artwork"`.
- SDK levels: `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, Java/Kotlin toolchain 17/21 (Corretto JDK 21 compatible).
- API endpoint: `https://www.radioknop.nl/api.php` with `User-Agent: RADIOKNOP_AndroidAuto/<versionName>`, 24-hour disk cache TTL in internal `filesDir`, stale-while-revalidate.
- Must support both `https://` and `http://` radio streams (38 stations in `api.php` use cleartext `http://`) while keeping API traffic strictly HTTPS.
- HIG priority: Android Auto (`developer.android.com/cars/` > elementary OS HIG > GNOME HIG); Phone (`developer.android.com/design/` Material 3 > elementary OS HIG > GNOME HIG).
- Google Play Android Auto Car App Quality compliance: audio-only, zero animations in car (`SA-1`), no text ads (`AD-1`), no login wall, mandatory Voice Search (`VC-1`), Playback Resumption, steering-wheel Next/Previous, static `content://` artwork URIs, Day/Night support.
- Phone UI: calm, static, zero decorative animations/motion, ≥ 48dp touch targets, TalkBack labels, Dutch (`values-nl`) and English (`values`) localization.
- Minimal permissions only: `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`. No analytics, no ads, no accounts.

## Review Focus

1. **Corrupted or truncated disk cache file** (e.g., interrupted write): `CatalogCacheStore` must ignore corrupt data safely without crashing and trigger a fresh fetch from `api.php` (tested in Task 3).
2. **Malformed station entries or duplicate stream URLs with trailing slashes/case differences** in `api.php`: `StationCatalogParser` must skip invalid entries without rejecting valid ones and normalize stream URLs so Recent and Search never show duplicates (tested in Task 2).
3. **Manual Stop vs cold-start auto-resume and empty first-run history on phone**: pressing Stop in the current session must not auto-restart playback on state re-emission or rotation; first-ever launch with no history must not auto-play or crash (tested in Task 7).
4. **Voice search / Android Auto search for a genre name vs partial station name vs no matches**: genre queries must resolve to a playable station in that genre, and unmatched queries must return an empty list cleanly without crashing (tested in Task 2 and Task 6).
5. **Previously played station removed from a later `api.php` refresh**: `RecentStationsStore` must retain the saved station snapshot (name, description, URL, genre) so Playback Resumption and Recent keep working without crashing when an old station disappears from the catalog (tested in Task 4 and Task 6).

---

## File Structure

- **Build & Project Config:**
  - `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties`, `gradlew`
  - `app/build.gradle.kts`, `app/proguard-rules.pro`
  - `app/src/main/AndroidManifest.xml`
  - `app/src/main/res/xml/automotive_app_desc.xml`, `app/src/main/res/xml/network_security_config.xml`
  - `app/src/main/res/values/strings.xml`, `app/src/main/res/values-nl/strings.xml`, `app/src/main/res/values/themes.xml`
  - `app/src/main/res/drawable/ic_radioknop_logo.xml`, `ic_tab_recent.xml`, `ic_tab_genres.xml`, `ic_genre_radio.xml`, `ic_launcher_foreground.xml`, `ic_launcher_background.xml`
  - `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`
  - `PRIVACY.md`, `README.md`
- **Domain (`app/src/main/java/nl/radioknop/auto/domain/`):**
  - `Station.kt` — `Station`, `Genre`, `StationCatalog`, `PlaybackContext`, URL normalization & display-name formatting.
  - `StationCatalogParser.kt` — JSON parsing of `api.php`, invalid-entry filtering, URL deduplication, alphabetical genre sorting.
  - `StationSearchEngine.kt` — ranked local search across station name, genre, description, plus voice-query resolution.
  - `RecentHistory.kt` — pure immutable history reducer (max 15, deduplicated) and Next/Previous station navigation.
- **Data (`app/src/main/java/nl/radioknop/auto/data/`):**
  - `CatalogCacheStore.kt` — atomic file cache in `filesDir` with 24-hour TTL check and corruption resilience.
  - `RadioknopApiClient.kt` — HTTPS OkHttp client for `https://www.radioknop.nl/api.php`.
  - `StationRepository.kt` — stale-while-revalidate `StateFlow<CatalogState>` coordinator.
  - `RecentStationsStore.kt` — Preferences DataStore persistence for ordered recent station snapshots (max 15) and `PlaybackContext`.
- **Playback & Android Auto (`app/src/main/java/nl/radioknop/auto/playback/`):**
  - `ArtworkContentProvider.kt` — `ContentProvider` (`nl.radioknop.auto.artwork`) serving static PNG artwork via `content://` URIs.
  - `BrowseTreeBuilder.kt` — Android Auto Media3 browse tree (`ROOT`, `RECENT`, `GENRES`, `genre:<id>`, `station:<id>`).
  - `LiveRadioPlayer.kt` — fast-start `ExoPlayer` factory + `StopOnPauseForwardingPlayer` (live stop-on-pause, steering-wheel Next/Previous, ICY metadata, bounded reconnect backoff).
  - `RadioknopMediaLibraryService.kt` — Media3 `MediaLibraryService` implementing browse, playback resumption, search, and voice commands.
  - `app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt` — lightweight `AppContainer` shared by service and activity.
- **Phone UI (`app/src/main/java/nl/radioknop/auto/ui/`):**
  - `theme/Theme.kt` — Material 3 light/dark theme with high-contrast RADIOKNOP fallback palette.
  - `MainViewModel.kt` — `MediaController` bridge, cold-start auto-resume with manual-stop guard, search, genre navigation, playback state.
  - `RadioAppScreen.kt` — calm Material 3 phone UI (inline search bar, Recent, Genres, Station list, fixed bottom NowPlayingBar, offline/retry states).
  - `app/src/main/java/nl/radioknop/auto/MainActivity.kt` — Compose entry point.

---

### Task 1: Android Gradle Scaffold, Manifest, Auto Metadata & Localization

**Files:**

- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties`, `gradlew`
- Create: `app/build.gradle.kts`, `app/proguard-rules.pro`
- Create: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/xml/automotive_app_desc.xml`, `app/src/main/res/xml/network_security_config.xml`
- Create: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-nl/strings.xml`, `app/src/main/res/values/themes.xml`
- Create: `app/src/main/res/drawable/ic_radioknop_logo.xml`, `app/src/main/res/drawable/ic_tab_recent.xml`, `app/src/main/res/drawable/ic_tab_genres.xml`, `app/src/main/res/drawable/ic_genre_radio.xml`, `app/src/main/res/drawable/ic_launcher_foreground.xml`, `app/src/main/res/drawable/ic_launcher_background.xml`
- Create: `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`, `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`
- Create: `PRIVACY.md`
- Test: `app/src/test/java/nl/radioknop/auto/BuildConfigSmokeTest.kt`

**Interfaces:**

- Produces: Gradle Android module `:app` with `applicationId = "nl.radioknop.auto"`, `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, `BuildConfig.VERSION_NAME`, localized string resources (`app_name`, `tab_recent`, `tab_genres`, `search_hint`, `search_action`, `no_recent_stations`, `no_search_results`, `error_network_title`, `error_stream_failed`, `retry_action`, `action_play`, `action_stop`, `action_previous`, `action_next`, `status_connecting`, `status_playing`, `status_stopped`, `show_all_recent`, `show_less_recent`, `station_count`), and static vector drawables.

- **Prerequisite for running Gradle commands:** Amazon Corretto JDK (17 or 21) and Android SDK (`ANDROID_HOME` with Platform 35 and Build-Tools 35) installed locally (see Bazzite setup).
- [ ] **Step 1: Create Gradle configuration, version catalog (`gradle/libs.versions.toml`), Gradle wrapper (`gradlew`, `gradle/wrapper/gradle-wrapper.properties`, `gradle/wrapper/gradle-wrapper.jar`), and `:app` build file**

  Configure `gradle/libs.versions.toml` with AGP `8.7.3`, Kotlin `2.1.10`, Compose BOM `2025.02.00`, Media3 `1.5.1`, DataStore `1.1.2`, OkHttp `4.12.0`, Kotlinx Serialization JSON `1.8.0`, Coroutines `1.10.1`, Core-KTX `1.15.0`, Activity-Compose `1.10.0`, Lifecycle `2.8.7`, JUnit `4.13.2`, Robolectric `4.14.1`. Enable `buildConfig = true`, `compose = true`, `testOptions.unitTests.isIncludeAndroidResources = true`, `isMinifyEnabled = true` on `release`, and `applicationIdSuffix = ".debug"` on `debug`.

- [ ] **Step 2: Create `AndroidManifest.xml`, `automotive_app_desc.xml`, `network_security_config.xml`, resources (NL + EN), vector icons, and `PRIVACY.md`**

  - `AndroidManifest.xml`: declare only `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`; set `android:networkSecurityConfig="@xml/network_security_config"`; add `<meta-data android:name="com.google.android.gms.car.application" android:resource="@xml/automotive_app_desc" />` (components `ArtworkContentProvider`, `RadioknopMediaLibraryService`, `RadioknopApplication`, and `MainActivity` are registered in Tasks 5, 6, and 7 when each class is created so Task 1 builds cleanly on its own).
  - `automotive_app_desc.xml`: `<automotiveApp><uses name="media" /></automotiveApp>`.
  - `network_security_config.xml`: allow cleartext traffic for third-party radio streams (`cleartextTrafficPermitted="true"` on `<base-config>`), and enforce HTTPS (`cleartextTrafficPermitted="false"`) specifically for `radioknop.nl` and `www.radioknop.nl`.
  - `PRIVACY.md`: concise privacy policy confirming zero data collection, zero tracking, zero accounts, and network access limited to `radioknop.nl` and user-selected radio streams.

- [ ] **Step 3: Write the smoke test `BuildConfigSmokeTest.kt`**

```kotlin
package nl.radioknop.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildConfigSmokeTest {
    @Test
    fun applicationIdMatchesOfficialNamespace() {
        assertTrue(BuildConfig.APPLICATION_ID.startsWith("nl.radioknop.auto"))
        assertEquals("1.0.0", BuildConfig.VERSION_NAME)
    }
}
```

- [ ] **Step 4: Run Gradle unit test to verify project compiles and test passes**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.BuildConfigSmokeTest"`
  Expected: `BUILD SUCCESSFUL` with 1 test passed.

- [ ] **Step 5: Commit**

```bash
git add settings.gradle.kts build.gradle.kts gradle.properties gradle/ gradlew app/ PRIVACY.md
git commit -m "build: scaffold Android Auto project, manifest, resources, and privacy policy"
```

---

### Task 2: Domain Models, `api.php` Parser, Search Engine & Recent History

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/domain/Station.kt`
- Create: `app/src/main/java/nl/radioknop/auto/domain/StationCatalogParser.kt`
- Create: `app/src/main/java/nl/radioknop/auto/domain/StationSearchEngine.kt`
- Create: `app/src/main/java/nl/radioknop/auto/domain/RecentHistory.kt`
- Test: `app/src/test/java/nl/radioknop/auto/domain/StationCatalogParserTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/domain/StationSearchEngineTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/domain/RecentHistoryTest.kt`

**Interfaces:**

- Produces:
  - `data class Station(val id: String, val name: String, val description: String, val streamUrl: String, val website: String, val genreId: String)`
  - `data class Genre(val id: String, val displayName: String, val stations: List<Station>)`
  - `data class StationCatalog(val genres: List<Genre>, val uniqueStations: List<Station>, val stationsById: Map<String, Station>)`
  - `sealed interface PlaybackContext { data object Recent : PlaybackContext; data class GenreContext(val genreId: String) : PlaybackContext }`
  - `fun normalizeStreamUrl(rawUrl: String): String` and `fun stationIdFromUrl(rawUrl: String): String` and `fun formatGenreDisplayName(genreId: String): String`
  - `class StationCatalogParser { fun parse(rawJson: String): StationCatalog }`
  - `class StationSearchEngine { fun search(catalog: StationCatalog, query: String, limit: Int = 50): List<Station>; fun resolveVoiceQuery(catalog: StationCatalog, query: String): Station? }`
  - `object RecentHistory { const val MAX_RECENT = 15; fun recordPlay(current: List<Station>, played: Station, maxSize: Int = MAX_RECENT): List<Station>; fun adjacentStation(currentStationId: String, context: PlaybackContext, recent: List<Station>, catalog: StationCatalog, offset: Int): Station? }`

- [ ] **Step 1: Write failing unit tests for parser, search, and recent history**

  Create `StationCatalogParserTest.kt`, `StationSearchEngineTest.kt`, and `RecentHistoryTest.kt` asserting:
  - `StationCatalogParserTest`:
    - `parsesValidApiJsonAndSortsGenresAlphabetically`: parses 2 genres, capitalizes display names (`"hollands"` -> `"Hollands"`), preserves `name`/`description`/`url`/`website`.
    - `skipsMalformedEntriesWithoutFailingCatalog` *(Review Focus #2)*: skips stations with blank `url`, unsupported scheme (e.g. `javascript:`), or blank `name`, while keeping valid stations in the same genre; drops empty genres.
    - `deduplicatesStationsAcrossGenresByNormalizedUrl` *(Review Focus #2)*: `https://Example.com/stream/` and `https://example.com/stream` produce the same `Station.id` and appear once in `uniqueStations` while remaining listed under both genres.
    - `allowsBothHttpAndHttpsStreams`: preserves both `http://` and `https://` station URLs.
  - `StationSearchEngineTest`:
    - `ranksExactAndPrefixNameMatchesAboveContainsAndDescription`: exact/prefix match on `name` comes before substring match on `name`, which comes before genre match, which comes before description match; results are deduplicated.
    - `returnsEmptyListForBlankOrUnmatchedQuery` *(Review Focus #4)*: blank or unknown query returns `emptyList()`.
    - `resolveVoiceQueryMatchesStationNameFirstAndFallsBackToGenre` *(Review Focus #4)*: `"NPO Radio 1"` resolves to station; `"jazz"` resolves to first station in genre `"jazz"`; `"nonexistent"` returns `null`.
  - `RecentHistoryTest`:
    - `movesPlayedStationToFrontWithoutDuplicatesAndCapsAtFifteen`: playing an existing station moves it to index 0; playing 20 distinct stations keeps only the 15 most recent.
    - `adjacentStationCyclesWithinRecentOrGenreContext`: `offset = +1` and `offset = -1` wrap around cleanly in both `PlaybackContext.Recent` and `PlaybackContext.GenreContext`; returns `null` when list has ≤ 1 item.

- [ ] **Step 2: Run domain unit tests to verify they fail**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.domain.*"`
  Expected: FAIL (unresolved references to domain classes).

- [ ] **Step 3: Implement `Station.kt`, `StationCatalogParser.kt`, `StationSearchEngine.kt`, and `RecentHistory.kt`**

  - `normalizeStreamUrl`: trim whitespace, lowercase scheme and host, strip trailing `/` from non-root path when no query is affected; `stationIdFromUrl`: stable SHA-256 hex (first 16 chars) of `normalizeStreamUrl(rawUrl)`.
  - `StationCatalogParser`: uses `kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }` parsing `JsonObject` map of genre -> array of station objects; accepts only `http://` or `https://` URLs with non-blank `name`.
  - `StationSearchEngine`: case-insensitive substring/prefix ranking over `catalog.uniqueStations` plus genre lookup; `resolveVoiceQuery` strips common Dutch/English filler words (`"radio"`, `"zender"`, `"muziek"`, `"music"`, `"station"`) only as secondary fallback if raw query finds no match.
  - `RecentHistory`: pure functions with wrap-around modulo arithmetic for `adjacentStation`.

- [ ] **Step 4: Run domain unit tests to verify they pass**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.domain.*"`
  Expected: PASS (all domain tests green).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/domain/ app/src/test/java/nl/radioknop/auto/domain/
git commit -m "feat(domain): add catalog parser, search engine, and recent history logic"
```

---

### Task 3: Atomic Disk Cache, HTTPS API Client & Stale-While-Revalidate Repository

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/data/CatalogCacheStore.kt`
- Create: `app/src/main/java/nl/radioknop/auto/data/RadioknopApiClient.kt`
- Create: `app/src/main/java/nl/radioknop/auto/data/StationRepository.kt`
- Test: `app/src/test/java/nl/radioknop/auto/data/CatalogCacheStoreTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/data/StationRepositoryTest.kt`

**Interfaces:**

- Consumes: `StationCatalog`, `StationCatalogParser` from Task 2.
- Produces:
  - `data class CachedCatalogPayload(val rawJson: String, val savedAtMillis: Long)`
  - `class CatalogCacheStore(private val directory: File, private val ttlMillis: Long = 24L * 60L * 60L * 1000L) { fun read(): CachedCatalogPayload?; fun write(rawJson: String, nowMillis: Long); fun isFresh(payload: CachedCatalogPayload, nowMillis: Long): Boolean }`
  - `interface RadioknopApi { suspend fun fetchCatalogJson(): String }`
  - `class RadioknopApiClient(private val httpClient: OkHttpClient, private val apiUrl: String = "https://www.radioknop.nl/api.php", private val userAgent: String) : RadioknopApi`
  - `sealed interface CatalogState { data object Loading : CatalogState; data class Ready(val catalog: StationCatalog, val isRefreshing: Boolean = false) : CatalogState; data class Error(val message: String) : CatalogState }`
  - `class StationRepository(private val api: RadioknopApi, private val cacheStore: CatalogCacheStore, private val parser: StationCatalogParser, private val clockMillis: () -> Long = System::currentTimeMillis) { val state: StateFlow<CatalogState>; suspend fun loadInitial(); suspend fun refresh(): Result<StationCatalog>; fun currentCatalogOrNull(): StationCatalog? }`

- [ ] **Step 1: Write failing unit tests for `CatalogCacheStore` and `StationRepository`**

  - `CatalogCacheStoreTest`:
    - `writesAndReadsPayloadAtomically`: writes payload, verifies `.tmp` file is cleaned up, reads identical JSON and timestamp.
    - `returnsNullForCorruptedCacheMetadataOrJson` *(Review Focus #1)*: corrupt/truncated file on disk returns `null` without throwing.
    - `evaluatesTwentyFourHourTtlAccurately`: fresh at `23h59m`, stale at `24h01m`.
  - `StationRepositoryTest`:
    - `emitsFreshCacheImmediatelyWithoutNetworkCall`: when cache is < 24h old, `loadInitial()` emits `CatalogState.Ready` and never calls `api.fetchCatalogJson()`.
    - `emitsStaleCacheImmediatelyAndRefreshesInBackground`: when cache is > 24h old, emits cached catalog first, then updates to fresh network catalog and persists new cache.
    - `keepsStaleCacheWhenBackgroundRefreshFails`: when stale cache exists and API throws `IOException`, state stays `CatalogState.Ready` with cached catalog (never overwrites with `Error`).
    - `recoversFromCorruptedCacheByFetchingFromNetwork` *(Review Focus #1)*: when cache file contains invalid JSON, falls back to network fetch and succeeds.
    - `emitsErrorOnFirstStartWithoutNetworkAndRecoversOnRetry`: when cache is empty and API fails, emits `CatalogState.Error`; calling `refresh()` once network returns transitions to `CatalogState.Ready`.

- [ ] **Step 2: Run data tests to verify they fail**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.data.*"`
  Expected: FAIL (unresolved references).

- [ ] **Step 3: Implement `CatalogCacheStore.kt`, `RadioknopApiClient.kt`, and `StationRepository.kt`**

  - `CatalogCacheStore`: stores `radioknop_cache.json` + timestamp header or wrapper JSON (`savedAtMillis`, `payload`) via write to `radioknop_cache.json.tmp` -> `fsync`/flush -> atomic rename (`renameTo`). Catches `IOException` / `SerializationException` on read and returns `null`.
  - `RadioknopApiClient`: OkHttp `GET` with `User-Agent` header, 5s connect timeout, 10s read timeout, verifies `response.isSuccessful` and non-empty body on `Dispatchers.IO`.
  - `StationRepository`: parses cached JSON immediately (if parse throws, treats cache as corrupt/missing and fetches); runs network refresh safely via `Mutex` to avoid duplicate concurrent fetches.

- [ ] **Step 4: Run data tests to verify they pass**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.data.*"`
  Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/data/CatalogCacheStore.kt app/src/main/java/nl/radioknop/auto/data/RadioknopApiClient.kt app/src/main/java/nl/radioknop/auto/data/StationRepository.kt app/src/test/java/nl/radioknop/auto/data/
git commit -m "feat(data): add atomic 24h cache, HTTPS API client, and stale-while-revalidate repository"
```

---

### Task 4: Persistent Recent Stations & Resumption Snapshot Store

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/data/RecentStationsStore.kt`
- Test: `app/src/test/java/nl/radioknop/auto/data/RecentStationsStoreTest.kt`

**Interfaces:**

- Consumes: `Station`, `PlaybackContext`, `RecentHistory` from Task 2.
- Produces:
  - `data class RecentStationsState(val recentStations: List<Station> = emptyList(), val lastContext: PlaybackContext = PlaybackContext.Recent) { val lastPlayed: Station? get() = recentStations.firstOrNull() }`
  - `class RecentStationsStore(private val dataStore: DataStore<Preferences>) { val state: Flow<RecentStationsState>; suspend fun recordPlayed(station: Station, context: PlaybackContext); suspend fun currentState(): RecentStationsState }`

- [ ] **Step 1: Write failing unit tests in `RecentStationsStoreTest.kt`**

  Assert using a real temporary `PreferenceDataStoreFactory.create`:
  - `persistsPlayedStationsInMostRecentOrderUpToFifteen`: recording 17 stations persists 15, with the latest at `lastPlayed`.
  - `persistsPlaybackContextAcrossReads`: saving with `PlaybackContext.GenreContext("jazz")` reads back `GenreContext("jazz")`.
  - `preservesFullStationSnapshotIndependentOfCatalog` *(Review Focus #5)*: saved station retains `id`, `name`, `description`, `streamUrl`, `website`, and `genreId` even when read by a brand-new `RecentStationsStore` instance with no catalog loaded.
  - `returnsEmptyStateOnCorruptedStoredJson`: malformed stored JSON string returns `RecentStationsState()` without crashing.

- [ ] **Step 2: Run test to verify it fails**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.data.RecentStationsStoreTest"`
  Expected: FAIL.

- [ ] **Step 3: Implement `RecentStationsStore.kt`**

  Serialize list of full station snapshots + context descriptor into Preferences DataStore keys using Kotlinx Serialization; apply `RecentHistory.recordPlay()` inside `dataStore.edit {}` so duplicates move to index 0 and list stays capped at `RecentHistory.MAX_RECENT` (15).

- [ ] **Step 4: Run test to verify it passes**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.data.RecentStationsStoreTest"`
  Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/data/RecentStationsStore.kt app/src/test/java/nl/radioknop/auto/data/RecentStationsStoreTest.kt
git commit -m "feat(data): persist recent station snapshots and playback context"
```

---

### Task 5: Static Artwork ContentProvider & Android Auto Browse Tree

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/playback/ArtworkContentProvider.kt`
- Create: `app/src/main/java/nl/radioknop/auto/playback/BrowseTreeBuilder.kt`
- Modify: `app/src/main/AndroidManifest.xml` (register `ArtworkContentProvider` with `android:authorities="${applicationId}.artwork"` and `android:exported="true"`)
- Test: `app/src/test/java/nl/radioknop/auto/playback/BrowseTreeBuilderTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/playback/ArtworkContentProviderTest.kt`

**Interfaces:**

- Consumes: `Station`, `Genre`, `StationCatalog` from Task 2.
- Produces:
  - `class ArtworkContentProvider : ContentProvider` with companion helper `fun uriForIcon(authority: String, iconKey: String): Uri` supporting keys `"logo"`, `"tab_recent"`, `"tab_genres"`, `"genre_radio"`.
  - `object BrowseIds { const val ROOT = "root"; const val RECENT_ROOT = "recent_root"; const val TAB_RECENT = "tab:recent"; const val TAB_GENRES = "tab:genres"; fun genreId(id: String): String; fun stationId(id: String): String; fun parseGenreId(mediaId: String): String?; fun parseStationId(mediaId: String): String? }`
  - `class BrowseTreeBuilder(private val artworkAuthority: String, private val recentTabTitle: String, private val genresTabTitle: String) { fun buildRootItem(isRecentRequest: Boolean): MediaItem; fun buildRootChildren(hasRecent: Boolean): List<MediaItem>; fun buildRecentChildren(recent: List<Station>): List<MediaItem>; fun buildGenreListChildren(catalog: StationCatalog): List<MediaItem>; fun buildGenreStationChildren(genre: Genre): List<MediaItem>; fun buildPlayableStationItem(station: Station, contextGenreId: String? = null): MediaItem; fun buildRootHintsExtras(): Bundle }`

- [ ] **Step 1: Write failing unit tests for `BrowseTreeBuilder` and `ArtworkContentProvider`**

  - `BrowseTreeBuilderTest` (Robolectric):
    - `rootChildrenShowsRecentFirstWhenHistoryExistsAndGenresFirstWhenEmpty`: when `hasRecent = true`, order is `[TAB_RECENT, TAB_GENRES]`; when `hasRecent = false`, `[TAB_GENRES]` so first-time users never hit an empty dead end.
    - `setsListContentStyleHintsAndContentProviderArtworkUris`: root hints include `CONTENT_STYLE_SUPPORTED = true` and `CONTENT_STYLE_BROWSABLE_HINT` / `CONTENT_STYLE_PLAYABLE_HINT` set to list style; every item's `artworkUri` starts with `content://nl.radioknop.auto.artwork/`.
    - `playableStationItemSetsPlayableTrueBrowsableFalseAndStreamUri`: `MediaItem` sets `isPlayable = true`, `isBrowsable = false`, `title = station.name`, `subtitle = station.description`, and `requestMetadata.mediaUri = station.streamUrl`.
    - `genreChildrenSetBrowsableTruePlayableFalse`: every genre item has `isBrowsable = true`, `isPlayable = false`, and `mediaId = "genre:<id>"`.
  - `ArtworkContentProviderTest` (Robolectric):
    - `opensValidPngDescriptorForKnownIconKeysAndRejectsUnknown`: returns `image/png` MIME type and readable PNG bytes for `"logo"`, `"tab_recent"`, `"tab_genres"`, `"genre_radio"`; throws `FileNotFoundException` for unknown or path-traversal keys (`"../secret"`).

- [ ] **Step 2: Run playback tree & artwork tests to verify they fail**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.BrowseTreeBuilderTest" --tests "nl.radioknop.auto.playback.ArtworkContentProviderTest"`
  Expected: FAIL.

- [ ] **Step 3: Implement `ArtworkContentProvider.kt` and `BrowseTreeBuilder.kt`**

  - `ArtworkContentProvider`: allowlist map of `iconKey -> @DrawableRes`, renders static 256×256 PNG into `context.cacheDir/artwork/<key>.png` on demand and returns `ParcelFileDescriptor.open(..., MODE_READ_ONLY)`. Rejects any key not in allowlist.
  - `BrowseTreeBuilder`: sets `MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE` and `EXTRAS_KEY_CONTENT_STYLE_PLAYABLE` to `CONTENT_STYLE_LIST_ITEM_HINT_VALUE`, sets `EXTRAS_KEY_SEARCH_SUPPORTED = true` in root hints extras, and tags each playable `MediaItem` with `station.genreId` in metadata extras when launched from a genre.

- [ ] **Step 4: Run tests to verify they pass**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.BrowseTreeBuilderTest" --tests "nl.radioknop.auto.playback.ArtworkContentProviderTest"`
  Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/playback/ArtworkContentProvider.kt app/src/main/java/nl/radioknop/auto/playback/BrowseTreeBuilder.kt app/src/test/java/nl/radioknop/auto/playback/
git commit -m "feat(playback): add static artwork ContentProvider and Android Auto browse tree"
```

---

### Task 6: Live Radio Player & Media3 `MediaLibraryService`

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/playback/LiveRadioPlayer.kt`
- Create: `app/src/main/java/nl/radioknop/auto/playback/RadioknopMediaLibraryService.kt`
- Create: `app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt`
- Modify: `app/src/main/AndroidManifest.xml` (register `RadioknopApplication` and `RadioknopMediaLibraryService` with `androidx.media3.session.MediaLibraryService` + `android.media.browse.MediaBrowserService` intent filters and `foregroundServiceType="mediaPlayback"`)
- Test: `app/src/test/java/nl/radioknop/auto/playback/LiveRadioPlayerTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/playback/RadioknopMediaLibraryCallbackTest.kt`

**Interfaces:**

- Consumes: `StationCatalog`, `StationSearchEngine`, `RecentHistory` (Task 2), `StationRepository` (Task 3), `RecentStationsStore` (Task 4), `BrowseTreeBuilder`, `BrowseIds` (Task 5).
- Produces:
  - `object LiveRadioPlayerFactory { fun createLoadControl(): DefaultLoadControl; fun createExoPlayer(context: Context): ExoPlayer }`
  - `class ReconnectBackoff(private val delaysMs: List<Long> = listOf(1_500L, 3_000L, 6_000L)) { fun nextDelayOrNull(): Long?; fun reset() }`
  - `class StopOnPauseForwardingPlayer(player: Player, private val onSkipStation: (offset: Int) -> Unit) : ForwardingPlayer(player)` — overrides `pause()` to call `stop()`, overrides `play()` to call `prepare()` if `playbackState == STATE_IDLE` before `play()`, advertises `COMMAND_SEEK_TO_NEXT` / `COMMAND_SEEK_TO_PREVIOUS` and delegates `seekToNext()` / `seekToPrevious()` to `onSkipStation(+1)` / `onSkipStation(-1)`.
  - `class RadioknopLibraryCallback(private val repository: StationRepository, private val recentStore: RecentStationsStore, private val searchEngine: StationSearchEngine, private val browseTreeBuilder: BrowseTreeBuilder, private val scope: CoroutineScope) : MediaLibrarySession.Callback`
  - `class RadioknopMediaLibraryService : MediaLibraryService`
  - `class RadioknopApplication : Application { lateinit var container: AppContainer }`

- [ ] **Step 1: Write failing unit tests for `LiveRadioPlayer` and `RadioknopLibraryCallback`**

  - `LiveRadioPlayerTest` (Robolectric):
    - `pauseStopsLiveStreamAndPlayPreparesFromIdle`: calling `pause()` calls underlying `stop()`; calling `play()` when `STATE_IDLE` calls `prepare()` then `play()`.
    - `steeringWheelNextAndPreviousInvokeSkipCallback`: `seekToNext()` invokes callback with `+1`; `seekToPrevious()` invokes callback with `-1`; `availableCommands` includes both `COMMAND_SEEK_TO_NEXT` and `COMMAND_SEEK_TO_PREVIOUS`.
    - `reconnectBackoffReturnsBoundedDelaysAndResets`: yields 3 bounded delays then `null`; after `reset()` yields from start again.
  - `RadioknopMediaLibraryCallbackTest` (Robolectric + Coroutines Test):
    - `onGetLibraryRootWithIsRecentReturnsRecentRoot`: `LibraryParams.Builder().setRecent(true).build()` returns `BrowseIds.RECENT_ROOT` with `CONTENT_STYLE` and `SEARCH_SUPPORTED` extras.
    - `onPlaybackResumptionReturnsSavedLastStationEvenIfRemovedFromCatalog` *(Review Focus #5)*: when `RecentStationsStore` has a saved station not present in current catalog, `onPlaybackResumption` returns that saved station as playable `MediaItemsWithStartPosition`.
    - `onSearchAndOnGetSearchResultReturnRankedMatchesAndHandleNoMatch` *(Review Focus #4)*: searching `"jazz"` returns matching stations; searching `"unknown-xyz"` returns empty list with `RESULT_SUCCESS`.
    - `onSetMediaItemsWithSearchQueryResolvesVoiceCommandForGenreAndStation` *(Review Focus #4)*: `MediaItem` with `requestMetadata.searchQuery = "jazz"` resolves to a playable station in `"jazz"` with stream URI populated.
    - `onAddMediaItemsHydratesStreamUriAndRecordsRecentHistory`: passing a browse `MediaItem` with `mediaId = "station:<id>"` resolves full `streamUrl`, metadata, and records playback in `RecentStationsStore`.

- [ ] **Step 2: Run playback unit tests to verify they fail**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.LiveRadioPlayerTest" --tests "nl.radioknop.auto.playback.RadioknopMediaLibraryCallbackTest"`
  Expected: FAIL.

- [ ] **Step 3: Implement `LiveRadioPlayer.kt`, `RadioknopMediaLibraryService.kt`, and `RadioknopApplication.kt`**

  - `LiveRadioPlayerFactory`: `DefaultLoadControl` with `minBufferMs = 1500`, `maxBufferMs = 15000`, `bufferForPlaybackMs = 1000`, `bufferForPlaybackAfterRebufferMs = 1500`; `ExoPlayer` with `AudioAttributes(USAGE_MEDIA, CONTENT_TYPE_MUSIC)`, `handleAudioFocus = true`, `setHandleAudioBecomingNoisy(true)`, `setWakeMode(C.WAKE_MODE_NETWORK)`.
  - `RadioknopMediaLibraryService`: attaches ICY metadata listener (`onMediaMetadataChanged`) to update now-playing subtitle without replacing station title, attaches `Player.Listener.onPlayerError` using `ReconnectBackoff` for `PlaybackException.ERROR_CODE_IO_*` errors (resetting backoff on `STATE_READY`), exposes `notifyChildrenChanged(BrowseIds.TAB_RECENT)` whenever recent history updates, and registers `RadioknopApplication` in `AndroidManifest.xml`.

- [ ] **Step 4: Run playback unit tests to verify they pass**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.*"`
  Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/playback/ app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt app/src/main/AndroidManifest.xml app/src/test/java/nl/radioknop/auto/playback/
git commit -m "feat(playback): add Media3 MediaLibraryService, fast live player, voice search, and resumption"
```

---

### Task 7: Phone UI State (`MainViewModel`) & Calm Material 3 Compose Interface

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/ui/theme/Theme.kt`
- Create: `app/src/main/java/nl/radioknop/auto/ui/MainViewModel.kt`
- Create: `app/src/main/java/nl/radioknop/auto/ui/RadioAppScreen.kt`
- Create: `app/src/main/java/nl/radioknop/auto/MainActivity.kt`
- Modify: `app/src/main/AndroidManifest.xml` (register launcher `MainActivity`)
- Test: `app/src/test/java/nl/radioknop/auto/ui/MainViewModelTest.kt`

**Interfaces:**

- Consumes: `Station`, `Genre`, `PlaybackContext`, `StationSearchEngine` (Task 2), `StationRepository`, `CatalogState` (Task 3), `RecentStationsStore` (Task 4), `RadioknopMediaLibraryService` (Task 6).
- Produces:
  - `interface PlaybackGateway { val playbackState: StateFlow<PlaybackUiState>; fun playStation(station: Station, context: PlaybackContext); fun togglePlayStop(); fun stop(); fun skipNext(); fun skipPrevious() }`
  - `data class PlaybackUiState(val activeStation: Station? = null, val liveTrackTitle: String? = null, val isPlaying: Boolean = false, val isConnecting: Boolean = false, val errorMessage: String? = null)`
  - `data class MainUiState(val catalogState: CatalogState = CatalogState.Loading, val recentStations: List<Station> = emptyList(), val showAllRecent: Boolean = false, val selectedGenreId: String? = null, val isSearchOpen: Boolean = false, val searchQuery: String = "", val searchResults: List<Station> = emptyList(), val playback: PlaybackUiState = PlaybackUiState())`
  - `class MainViewModel(private val repository: StationRepository, private val recentStore: RecentStationsStore, private val searchEngine: StationSearchEngine, private val playbackGateway: PlaybackGateway) : ViewModel`

- [ ] **Step 1: Write failing unit tests in `MainViewModelTest.kt`**

  Assert using fake `PlaybackGateway`:
  - `coldStartAutoResumesLastPlayedStationWhenIdle`: when `recentStore` has a last played station and playback is idle, `MainViewModel` calls `playStation(lastPlayed, lastContext)` once.
  - `manualStopDoesNotAutoResumeOnSubsequentStateUpdates` *(Review Focus #3)*: after `onTogglePlayStop()` stops playback, emitting a new catalog/recent update does NOT call `playStation()` again in the same session.
  - `firstLaunchWithEmptyHistoryDoesNotAutoPlay` *(Review Focus #3)*: when `recentStations` is empty, `playStation()` is never invoked automatically.
  - `liveSearchFiltersStationsAndOneTapPlaysImmediately`: opening search and typing `"ambient"` populates `searchResults`; calling `onSelectStation(station)` plays it immediately and preserves clean navigation.
  - `genreSelectionAndBackNavigationWorkInMinimalClicks`: `onSelectGenre("rock")` sets `selectedGenreId = "rock"`; `onNavigateBack()` clears `selectedGenreId` (or closes search if open).

- [ ] **Step 2: Run UI ViewModel tests to verify they fail**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.ui.MainViewModelTest"`
  Expected: FAIL.

- [ ] **Step 3: Implement `Theme.kt`, `MainViewModel.kt`, `RadioAppScreen.kt`, and `MainActivity.kt`**

  - `Theme.kt`: Material 3 light/dark color scheme (Dynamic Color on API 31+ with clean high-contrast RADIOKNOP fallback palette).
  - `MainViewModel.kt`: tracks `hasAttemptedColdStartResume` and `userStoppedManually` flags; exposes `MediaControllerPlaybackGateway` bridging to `RadioknopMediaLibraryService` via `MediaController.Builder`.
  - `RadioAppScreen.kt`:
    - Single calm `Scaffold`: top bar (`RADIOKNOP` + Search icon button, or inline `TextField` with back & clear buttons when searching), main `LazyColumn` (Recent section at top showing 5 items + expand toggle to 15 when > 5, Genres list directly below with station count; or selected Genre's stations with simple back arrow; or live Search results), fixed bottom `NowPlayingBar` (station name, optional ICY subtitle, static status text/icon, Previous / Play-Stop / Next icon buttons ≥ 48dp with TalkBack `contentDescription`).
    - Zero decorative animations (no `AnimatedContent` transitions, no pulsing spinners/carousels).
    - Calm non-blocking snackbar/inline banner on stream error; full-screen calm error + Retry button only on first-launch network failure with empty cache.
  - `MainActivity.kt`: connects `MediaController` asynchronously in `onStart` / releases in `onStop`, hosts `RadioAppScreen` with `BackHandler` for closing search or returning from genre list.

- [ ] **Step 4: Run ViewModel unit tests to verify they pass**

  Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.ui.MainViewModelTest"`
  Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/ui/ app/src/main/java/nl/radioknop/auto/MainActivity.kt app/src/test/java/nl/radioknop/auto/ui/
git commit -m "feat(ui): add calm Material 3 phone UI and MediaController ViewModel"
```

---

### Task 8: ProGuard Rules, Documentation, Android Lint & Full Build Verification

**Files:**

- Modify: `app/proguard-rules.pro`
- Modify: `README.md`

**Interfaces:**

- Consumes: All modules from Tasks 1–7.
- Produces: Release-safe R8/ProGuard rules, complete `README.md` (Bazzite Corretto JDK + Android SDK setup, `./gradlew` build/test commands, Android Auto Desktop Head Unit testing steps, Google Play Internal Test Track & Play Store release checklist), and verified passing test + lint + APK build.

- [ ] **Step 1: Verify `app/proguard-rules.pro` keeps Kotlinx Serialization models and `ArtworkContentProvider`**

  Ensure `@Serializable` classes in `nl.radioknop.auto.data.*` and `nl.radioknop.auto.domain.*` plus `ArtworkContentProvider` and `RadioknopMediaLibraryService` are preserved under R8 minification.

- [ ] **Step 2: Update `README.md`**

  Document:
  - Project overview & HIG priorities (Android Auto / Material 3 > elementary OS > GNOME).
  - Bazzite setup (Amazon Corretto JDK 21 via `rpm-ostree` or Fedora `distrobox`, Android Studio/SDK via Flatpak, `ANDROID_HOME` in `~/.zshrc`).
  - Build & test commands (`./gradlew testDebugUnitTest`, `./gradlew assembleDebug`, `./gradlew lintDebug`, `./gradlew bundleRelease`).
  - Testing Android Auto on desktop using Google's **Desktop Head Unit (DHU)** (`adb forward tcp:5277 tcp:5277` + `desktop-head-unit`).
  - Distribution notes for Phase 1 (Google Play Internal Test Track vs sideloaded APK with Android Auto *Unknown sources*) and Phase 2 (Google Play Car App review checklist).

- [ ] **Step 3: Run full unit test suite, Android Lint, and debug APK build**

  Run: `./gradlew testDebugUnitTest lintDebug assembleDebug`
  Expected: `BUILD SUCCESSFUL` with all unit tests passing, zero lint errors, and `app/build/outputs/apk/debug/app-debug.apk` produced.

- [ ] **Step 4: Commit**

```bash
git add app/proguard-rules.pro README.md
git commit -m "docs: add Bazzite build guide, DHU test steps, and finalize release rules"
```
