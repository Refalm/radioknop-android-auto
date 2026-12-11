# App Settings Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a Material 3 Settings screen to the RADIOKNOP phone app with toggles for cold-start autoplay and privacy-respecting third-party artwork fetching (spanning both phone and Android Auto with immediate cache clearing), and move About RADIOKNOP into the bottom of Settings.

**Architecture:** Persist `AppSettings` in a dedicated Jetpack DataStore (`AppSettingsStore`) with a synchronous cold-start snapshot accessor for `ArtworkContentProvider`. Enforce `fetchArtwork` with defense-in-depth across the artwork repositories, `ArtworkContentProvider`, `TrackArtworkCoordinator`, `BrowseTreeBuilder`, `StopOnPauseForwardingPlayer`, `RadioknopMediaLibraryService`, and Compose UI, while gating cold-start autoplay via `MainViewModel`'s combined state flow.

**Tech Stack:** Kotlin, Jetpack Compose Material 3, Jetpack DataStore Preferences, AndroidX Media3 (`MediaLibraryService`, `ForwardingPlayer`), JUnit 4, Robolectric, `kotlinx-coroutines-test`.

**Spec:** `docs/superpowers/specs/2026-12-11-app-settings-design.md`

## Global Constraints

- Minimum SDK 26, Target SDK 35, Compile SDK 37, JVM target 17 (`app/build.gradle.kts`).
- No new third-party dependencies; use existing DataStore Preferences, Compose Material 3, and `material-icons-extended`.
- No tutorials, onboarding tooltips, or "Save" buttons; switches apply immediately.
- Both settings default to `true` (`autoPlayOnOpen = true`, `fetchArtwork = true`).
- Provide both English (`values/strings.xml`, European English spelling) and Dutch (`values-nl/strings.xml`) string resources.
- No animations in Android Auto (`SA-1`) and no blocking network calls on main thread.

## Review Focus

- **Cold-start autoplay race:** `MainViewModel` must wait for `settingsStore.settings` before evaluating cold-start resume so `autoPlayOnOpen = false` never briefly starts playback.
- **Cold-start `ArtworkContentProvider` leak:** Calling `openFile()` or `getType()` before the phone UI starts must read persisted `fetchArtwork` synchronously and fall back to the local logo without network or cached file access when disabled.
- **In-flight artwork race on toggle-off:** An already running favicon or track artwork fetch must not write to disk, update caches, or emit a track URI after `fetchArtwork` is switched off.
- **Active playback & Android Auto refresh on toggle-off:** Turning `fetchArtwork` off while playing must immediately clear the active album cover, replace favicon URIs with `KEY_LOGO` in `MediaMetadata`, clear memory & disk caches, and notify Android Auto browse children.
- **Toggling `autoPlayOnOpen` on inside Settings:** Enabling `autoPlayOnOpen` after launch must not abruptly start audio while the user is still in Settings.

---

### Task 1: `AppSettingsStore` (DataStore Persistence + Blocking Snapshot)

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/data/AppSettingsStore.kt`
- Test: `app/src/test/java/nl/radioknop/auto/data/AppSettingsStoreTest.kt`

**Interfaces:**

- Consumes: `androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>`
- Produces:
  - `data class AppSettings(val autoPlayOnOpen: Boolean = true, val fetchArtwork: Boolean = true)`
  - `class AppSettingsStore(private val dataStore: DataStore<Preferences>)`
  - `val settings: Flow<AppSettings>`
  - `suspend fun currentSettings(): AppSettings`
  - `fun currentSettingsBlocking(): AppSettings`
  - `suspend fun setAutoPlayOnOpen(enabled: Boolean)`
  - `suspend fun setFetchArtwork(enabled: Boolean)`

- [ ] **Step 1: Write the failing unit tests**

Create `app/src/test/java/nl/radioknop/auto/data/AppSettingsStoreTest.kt` asserting:

- `defaultsToAutoPlayAndFetchArtworkEnabled`: fresh DataStore emits `AppSettings(autoPlayOnOpen = true, fetchArtwork = true)` from `currentSettings()` and `currentSettingsBlocking()`.
- `persistsAutoPlayAndFetchArtworkUpdatesAcrossInstances`: `setAutoPlayOnOpen(false)` and `setFetchArtwork(false)` update `settings`, `currentSettings()`, `currentSettingsBlocking()`, and survive creating a new `AppSettingsStore` on the same DataStore (testing cold-start `currentSettingsBlocking()` before any Flow collection).
- `fallsBackToDefaultsOnIoException`: a `DataStore<Preferences>` whose `data` throws `IOException` emits default `AppSettings(true, true)`.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.data.AppSettingsStoreTest"`
Expected: FAIL with unresolved reference `AppSettingsStore`.

- [ ] **Step 3: Implement `AppSettingsStore` in `app/src/main/java/nl/radioknop/auto/data/AppSettingsStore.kt`**

Use `booleanPreferencesKey("auto_play_on_open")` and `booleanPreferencesKey("fetch_artwork")`, maintain `AtomicReference<AppSettings?>(null)` updated in `settings.onEach { ... }` and immediately after each `dataStore.edit { ... }`, and implement `currentSettingsBlocking()` as `cachedSettings.get() ?: runBlocking { currentSettings() }`.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.data.AppSettingsStoreTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/data/AppSettingsStore.kt app/src/test/java/nl/radioknop/auto/data/AppSettingsStoreTest.kt
git commit -m "feat(data): add AppSettingsStore for autoplay and artwork preferences"
```

---

### Task 2: Privacy Gating & Cache Clearing in Artwork Repositories and `ArtworkBitmapLoader`

**Files:**

- Modify: `app/src/main/java/nl/radioknop/auto/artwork/StationFaviconRepository.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/artwork/TrackArtworkRepository.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/ui/ArtworkBitmapLoader.kt`
- Test: `app/src/test/java/nl/radioknop/auto/artwork/StationFaviconRepositoryTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/artwork/TrackArtworkRepositoryTest.kt`

**Interfaces:**

- Consumes: `() -> Boolean` gate lambda
- Produces:
  - `StationFaviconRepository(..., private val isFetchEnabled: () -> Boolean = { true })`
  - `suspend fun StationFaviconRepository.clearCache()`
  - `TrackArtworkRepository(..., private val isFetchEnabled: () -> Boolean = { true })`
  - `suspend fun TrackArtworkRepository.clearCache()`
  - `internal fun clearCoverBitmapMemoryCache()` in `ArtworkBitmapLoader.kt`

- [ ] **Step 1: Write the failing unit tests**

Add tests to `StationFaviconRepositoryTest.kt`:

- `disabledFetchNeverCallsNetworkAndHidesCachedFiles`: when `isFetchEnabled` returns `false`, `resolveFaviconFile`, `loadFaviconBitmap`, `cachedFileIfFreshOrUsable`, and `getMemoryBitmap` all return `null` and make zero fetcher calls even when a valid cached PNG exists on disk.
- `clearCacheDeletesDiskAndMemoryCacheAndDropsInFlightWrites`: after caching a favicon, `clearCache()` removes the disk directory and memory bitmap; and if `isFetchEnabled` turns `false` while a fetch is in flight, nothing is written to disk and `resolveFaviconFile` returns `null`.

Add tests to `TrackArtworkRepositoryTest.kt`:

- `disabledFetchNeverCallsNetworkAndHidesCachedTrackFiles`: when `isFetchEnabled` returns `false`, `resolveTrackArtworkHash` and `getCachedTrackFile` return `null` with zero fetcher calls even when a cached track JPEG exists on disk.
- `clearCacheDeletesDiskAndNegativeCacheAndDropsInFlightWrites`: `clearCache()` removes cached `.jpg` files and clears the negative cache (so re-enabling retries a previously missed track); disabling `isFetchEnabled` mid-flight prevents disk writes and returns `null`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.artwork.StationFaviconRepositoryTest" --tests "nl.radioknop.auto.artwork.TrackArtworkRepositoryTest"`
Expected: FAIL (missing `isFetchEnabled` / `clearCache`).

- [ ] **Step 3: Implement gating and `clearCache()` in `StationFaviconRepository`, `TrackArtworkRepository`, and `ArtworkBitmapLoader`**

- Guard all read/resolve/load entry points with `if (!isFetchEnabled()) return null`.
- Re-check `if (!isFetchEnabled()) return null` inside `fetchAndStoreFavicon` and `fetchAndStoreTrackArtwork` right before writing files or negative markers.
- Implement `suspend fun clearCache()` on both repositories (evict memory/negative cache, complete and clear `inFlight` deferreds with `null`, delete cache dir under `diskLruLock` on `ioDispatcher`).
- Add `fun clear()` to `CoverBitmapMemoryCache` and top-level `fun clearCoverBitmapMemoryCache()` in `ArtworkBitmapLoader.kt`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.artwork.StationFaviconRepositoryTest" --tests "nl.radioknop.auto.artwork.TrackArtworkRepositoryTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/artwork/StationFaviconRepository.kt app/src/main/java/nl/radioknop/auto/artwork/TrackArtworkRepository.kt app/src/main/java/nl/radioknop/auto/ui/ArtworkBitmapLoader.kt app/src/test/java/nl/radioknop/auto/artwork/StationFaviconRepositoryTest.kt app/src/test/java/nl/radioknop/auto/artwork/TrackArtworkRepositoryTest.kt
git commit -m "feat(artwork): gate fetches by setting and add cache clearing"
```

---

### Task 3: Privacy Gating in `ArtworkContentProvider`, `BrowseTreeBuilder`, `TrackArtworkCoordinator`, `StopOnPauseForwardingPlayer`, `AppContainer`, and `RadioknopMediaLibraryService`

**Files:**

- Modify: `app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/ArtworkContentProvider.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/BrowseTreeBuilder.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/TrackArtworkCoordinator.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/LiveRadioPlayer.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/RadioknopMediaLibraryService.kt`
- Test: `app/src/test/java/nl/radioknop/auto/playback/ArtworkContentProviderTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/playback/BrowseTreeBuilderTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/playback/TrackArtworkCoordinatorTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/playback/LiveRadioPlayerTest.kt`

**Interfaces:**

- Consumes: `AppSettingsStore`, `StationFaviconRepository.clearCache()`, `TrackArtworkRepository.clearCache()`, `clearCoverBitmapMemoryCache()`
- Produces:
  - `AppContainer.appSettingsStore: AppSettingsStore`
  - `suspend fun AppContainer.clearArtworkCaches()`
  - `BrowseTreeBuilder(..., private val isArtworkFetchEnabled: () -> Boolean = { true })`
  - `TrackArtworkCoordinator(..., private val isFetchEnabled: () -> Boolean = { true })` and `fun onFetchEnabledChanged(enabled: Boolean)`
  - `StopOnPauseForwardingPlayer(..., private val isArtworkFetchEnabled: () -> Boolean = { true }, private val fallbackArtworkUri: Uri? = null)` and `fun refreshMetadata()`

- [ ] **Step 1: Write the failing unit tests**

- In `BrowseTreeBuilderTest.kt`: `usesLogoArtworkUriWhenArtworkFetchIsDisabled` — with `isArtworkFetchEnabled = { false }`, `buildPlayableStationItem(station)` sets `artworkUri` to `content://nl.radioknop.auto.artwork/logo` even when `station.website` is valid.
- In `TrackArtworkCoordinatorTest.kt`:
  - `skipsLookupWhenFetchIsDisabledAndResolvesWhenReEnabled` — when `isFetchEnabled` returns `false`, `onLiveTrackChanged` makes zero calls to `resolveHash`; when toggled to `true` and `onFetchEnabledChanged(true)` is called, it resolves the active track.
  - `disablingFetchCancelsInFlightAndClearsActiveArtwork` — disabling mid-flight or after emission cancels/ignores the result and emits `null`.
- In `LiveRadioPlayerTest.kt`: `masksArtworkUriToFallbackLogoWhenArtworkFetchDisabledAndRefreshesMetadata` — verifies `transformMediaMetadata` returns `fallbackArtworkUri` when `isArtworkFetchEnabled()` flips to `false` and `refreshMetadata()` notifies listeners.
- In `ArtworkContentProviderTest.kt`: `fallsBackToLogoForFaviconAndTrackWhenArtworkFetchIsDisabled` — even when cached favicon `.png` and track `.jpg` exist on disk, setting `appSettingsStore.setFetchArtwork(false)` makes `openFile` for both `/favicon/<hash>` and `/track/<hash>` return the local logo PNG and `getType` for `/track/<hash>` return `image/png`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.playback.BrowseTreeBuilderTest" --tests "nl.radioknop.auto.playback.TrackArtworkCoordinatorTest" --tests "nl.radioknop.auto.playback.LiveRadioPlayerTest" --tests "nl.radioknop.auto.playback.ArtworkContentProviderTest"`
Expected: FAIL on missing parameters/methods.

- [ ] **Step 3: Implement wiring across `AppContainer` and playback classes**

- In `RadioknopApplication.kt`: add `radioknop_settings` DataStore, expose `appSettingsStore` in `AppContainer`, pass `isFetchEnabled = { appSettingsStore.currentSettingsBlocking().fetchArtwork }` into `StationFaviconRepository`, `TrackArtworkRepository`, and `MediaControllerPlaybackGateway`, and add `suspend fun clearArtworkCaches()` (clears both repositories + `clearCoverBitmapMemoryCache()`).
- In `ArtworkContentProvider.kt`: check `container?.appSettingsStore?.currentSettingsBlocking()?.fetchArtwork == false` in `openFile` (Favicon & Track branches) and at the top of `resolveCachedTrackFile` (before the `directFile` fallback).
- In `BrowseTreeBuilder.kt`: gate favicon URI selection on `isArtworkFetchEnabled()`.
- In `TrackArtworkCoordinator.kt`: store `activeStationName`, gate `onLiveTrackChanged` on `isFetchEnabled()`, and implement `onFetchEnabledChanged(enabled: Boolean)`.
- In `LiveRadioPlayer.kt`: add `isArtworkFetchEnabled`, `fallbackArtworkUri`, and `refreshMetadata()` to `StopOnPauseForwardingPlayer`.
- In `RadioknopMediaLibraryService.kt`: pass `isArtworkFetchEnabled` to `BrowseTreeBuilder`, `TrackArtworkCoordinator`, and `StopOnPauseForwardingPlayer` (with `fallbackArtworkUri = ArtworkContentProvider.uriForIcon(artworkAuthority, ArtworkContentProvider.KEY_LOGO)`), and collect `container.appSettingsStore.settings.map { it.fetchArtwork }.distinctUntilChanged()` to call `trackArtworkCoordinator.onFetchEnabledChanged(enabled)`, `forwardingPlayer.refreshMetadata()`, and `mediaLibrarySession?.notifyChildrenChanged(...)` for `TAB_RECENT` and loaded genres.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.playback.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt app/src/main/java/nl/radioknop/auto/playback/ArtworkContentProvider.kt app/src/main/java/nl/radioknop/auto/playback/BrowseTreeBuilder.kt app/src/main/java/nl/radioknop/auto/playback/TrackArtworkCoordinator.kt app/src/main/java/nl/radioknop/auto/playback/LiveRadioPlayer.kt app/src/main/java/nl/radioknop/auto/playback/RadioknopMediaLibraryService.kt app/src/test/java/nl/radioknop/auto/playback/ArtworkContentProviderTest.kt app/src/test/java/nl/radioknop/auto/playback/BrowseTreeBuilderTest.kt app/src/test/java/nl/radioknop/auto/playback/TrackArtworkCoordinatorTest.kt app/src/test/java/nl/radioknop/auto/playback/LiveRadioPlayerTest.kt
git commit -m "feat(playback): enforce artwork privacy setting across Android Auto and provider"
```

---

### Task 4: `MainViewModel` Settings State, Autoplay Gate, and Navigation

**Files:**

- Modify: `app/src/main/java/nl/radioknop/auto/ui/MainViewModel.kt`
- Test: `app/src/test/java/nl/radioknop/auto/ui/MainViewModelTest.kt`

**Interfaces:**

- Consumes: `AppSettingsStore`, `onClearArtworkCache: suspend () -> Unit`
- Produces:
  - `MainUiState` fields: `isSettingsOpen: Boolean = false`, `autoPlayOnOpen: Boolean = true`, `fetchArtwork: Boolean = true`
  - `MainViewModel` methods: `onOpenSettings()`, `onCloseSettings()`, `onSetAutoPlayOnOpen(enabled: Boolean)`, `onSetFetchArtwork(enabled: Boolean)`
  - `MediaControllerPlaybackGateway(appContext: Context, isArtworkFetchEnabled: () -> Boolean = { true })`

- [ ] **Step 1: Write the failing unit tests**

Update existing `MainViewModelTest` fixtures to supply an `AppSettingsStore`, and add tests:

- `coldStartDoesNotAutoResumeWhenAutoPlaySettingIsDisabled`: with `setAutoPlayOnOpen(false)` and a saved `lastPlayed` station, `gateway.playedCalls` stays empty while `uiState.value.playback.activeStation` still exposes the last played station ready to play; toggling `onSetAutoPlayOnOpen(true)` later does NOT auto-start playback.
- `disablingFetchArtworkMasksArtworkUriAndClearsCache`: when `onSetFetchArtwork(false)` is called, `uiState.value.fetchArtwork` becomes `false`, `uiState.value.playback.artworkUri` becomes `null` even while gateway holds a track URI, and `onClearArtworkCache` is invoked once; re-enabling restores `artworkUri`.
- `settingsAndAboutBackNavigationReturnsFromAboutToSettingsToHome`: opening Settings, then opening About from Settings, pressing `onNavigateBack()` closes About while keeping `isSettingsOpen == true`; pressing `onNavigateBack()` again closes Settings; pressing `onNavigateBack()` once more returns `false`.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.ui.MainViewModelTest"`
Expected: FAIL on missing fields/methods.

- [ ] **Step 3: Implement `MainViewModel` updates**

- Combine `repository.state`, `recentStore.state`, `playbackGateway.playbackState`, and `settingsStore.settings` (4-flow `combine`).
- Gate cold-start resume on `settings.autoPlayOnOpen`.
- Mask `playback.artworkUri` to `null` when `!settings.fetchArtwork`.
- Implement `onOpenSettings()`, `onCloseSettings()`, `onSetAutoPlayOnOpen(enabled)`, `onSetFetchArtwork(enabled)` (persists via `settingsStore`, invokes `onClearArtworkCache()` when `enabled == false`).
- Keep `isSettingsOpen` unchanged when `onOpenAbout()` is called; update `onNavigateBack()` priority to `isStationInfoOpen` -> `isAboutOpen` -> `isSettingsOpen` -> `isSearchOpen` -> `selectedGenreId`.
- Pass `isArtworkFetchEnabled` into `MediaControllerPlaybackGateway`'s `BrowseTreeBuilder`.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "nl.radioknop.auto.ui.MainViewModelTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/ui/MainViewModel.kt app/src/test/java/nl/radioknop/auto/ui/MainViewModelTest.kt
git commit -m "feat(ui): wire autoplay and artwork settings into MainViewModel"
```

---

### Task 5: Material 3 Settings Screen, Top App Bar Update, `MainActivity`, Strings, and `PRIVACY.md`

**Files:**

- Modify: `app/src/main/java/nl/radioknop/auto/ui/RadioAppScreen.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/MainActivity.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/res/values/strings.xml`
- Modify: `app/src/main/res/values-nl/strings.xml`
- Modify: `PRIVACY.md`

**Interfaces:**

- Consumes: `MainUiState` (`isSettingsOpen`, `autoPlayOnOpen`, `fetchArtwork`), `MainViewModel` callbacks (`onOpenSettings`, `onSetAutoPlayOnOpen`, `onSetFetchArtwork`, `onOpenAbout`, `onDismissAbout`, `onNavigateBack`)
- Produces: Material 3 `SettingsScreen` composable inside `RadioAppScreen.kt` (or dedicated `SettingsScreen.kt` if cleaner), gear icon in `RadioknopTopBar`, `APPLICATION_PREFERENCES` intent handling in `MainActivity` & `AndroidManifest.xml`.

- [ ] **Step 1: Add English and Dutch string resources**

In `app/src/main/res/values/strings.xml`:

- `settings_action`: `Settings`
- `settings_title`: `Settings`
- `settings_autoplay_title`: `Autoplay on open`
- `settings_autoplay_summary`: `Automatically resume the last played station when opening the app`
- `settings_artwork_title`: `Fetch station icons and album covers`
- `settings_artwork_summary`: `Fetches icons and covers from external services (Google, DuckDuckGo, Apple and Deezer) for phone and Android Auto. Turning this off clears the local cache.`

In `app/src/main/res/values-nl/strings.xml`:

- `settings_action`: `Instellingen`
- `settings_title`: `Instellingen`
- `settings_autoplay_title`: `Automatisch afspelen bij openen`
- `settings_autoplay_summary`: `Hervat direct de laatst beluisterde zender wanneer je de app opent`
- `settings_artwork_title`: `Zendericonen en albumhoezen ophalen`
- `settings_artwork_summary`: `Haalt iconen en hoezen op via externe diensten (Google, DuckDuckGo, Apple en Deezer) voor telefoon en Android Auto. Bij uitschakelen wordt de lokale cache gewist.`

- [ ] **Step 2: Implement Settings UI and Top App Bar update in `RadioAppScreen.kt`**

- Replace the home TopAppBar `Icons.Outlined.Info` action with `Icons.Outlined.Settings` calling `onOpenSettings`.
- When `uiState.isSettingsOpen`:
  - Render Settings `TopAppBar` (back arrow + `settings_title`, no trailing actions).
  - Hide `NowPlayingBar` in `Scaffold.bottomBar`.
  - Render scrollable `SettingsContent` using Material 3 `ListItem` rows:
    1. `SwitchSettingsItem` for `autoPlayOnOpen` using `Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)` with `Switch(checked = checked, onCheckedChange = null)`.
    2. `SwitchSettingsItem` for `fetchArtwork` with the same accessible toggleable pattern.
    3. `HorizontalDivider()`.
    4. `ListItem` for About RADIOKNOP (`Icons.Outlined.Info`, `about_action`, `about_version`) with `Modifier.clickable(role = Role.Button, onClick = onOpenAbout)`.
- Compute `val effectiveFaviconRepository = if (uiState.fetchArtwork) faviconRepository else null` and pass `effectiveFaviconRepository` to `NowPlayingBar`, `SearchResultsList`, `GenreStationsList`, `HomeBrowseList`, and `StationInfoBottomSheet`.

- [ ] **Step 3: Wire `MainActivity.kt` and `AndroidManifest.xml`**

- Pass `settingsStore = appContainer.appSettingsStore` and `onClearArtworkCache = appContainer::clearArtworkCaches` into `MainViewModel.Factory`.
- Wire `onOpenSettings`, `onSetAutoPlayOnOpen`, and `onSetFetchArtwork` into `RadioAppScreen`.
- Update `BackHandler` to `enabled = uiState.isSearchOpen || uiState.selectedGenreId != null || uiState.isSettingsOpen`.
- Handle `Intent.ACTION_APPLICATION_PREFERENCES` in `MainActivity.onCreate` (when `savedInstanceState == null`) and `onNewIntent`, and add the `<intent-filter>` to `AndroidManifest.xml`.

- [ ] **Step 4: Update `PRIVACY.md`**

Add a concise sentence in `PRIVACY.md` under Local Storage / Network Connections noting that station icon and album cover fetching can be disabled in Settings, which stops all third-party artwork requests and clears the local artwork cache.

- [ ] **Step 5: Run full unit test suite and assemble debug APK**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL, all tests pass, zero warnings/errors in modified files.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/ui/RadioAppScreen.kt app/src/main/java/nl/radioknop/auto/MainActivity.kt app/src/main/AndroidManifest.xml app/src/main/res/values/strings.xml app/src/main/res/values-nl/strings.xml PRIVACY.md
git commit -m "feat(ui): add Material 3 settings screen and move about into settings"
```
