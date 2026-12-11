# Ontwerpdocument: App-instellingen (RADIOKNOP)

**Datum:** 2026-12-11\
**Project:** `radioknop-android-auto`\
**Status:** Goedgekeurd

---

## 1. Doel en aanleiding

In de huidige versie van RADIOKNOP staan twee functies altijd vast ingeschakeld:

1. Bij het openen van de telefoon-app wordt de laatst beluisterde radiozender automatisch hervat.
2. De app haalt voor radiozenders iconen (favicons) op via Google/DuckDuckGo en voor live nummers albumhoezen via Apple iTunes/Deezer.

Met name gebruikers met strikte privacywensen willen kunnen voorkomen dat de app verbinding maakt met externe partijen voor afbeeldingen, en willen zelf kunnen bepalen of de telefoon-app direct begint te spelen bij openen. Dit ontwerp voegt een overzichtelijk Android/Material 3-instellingenscherm toe met precies deze twee schakelaars, zonder onboarding-tutorials of extra rommel.

---

## 2. Doelen, buiten scope en anti-doelen

### Doelen

- **Instelbaar automatisch afspelen bij openen (telefoon-app):** standaard **aan**. Wanneer uit, opent de app rustig met de laatst beluisterde zender klaar in de onderbalk (`NowPlayingBar`), maar start pas audio wanneer de gebruiker op Afspelen of een zender tikt.
- **Instelbaar ophalen van zendericonen en albumhoezen (telefoon-app én Android Auto):** één gezamenlijke schakelaar, standaard **aan**. Wanneer uit:
  - doet de app nul netwerkverzoeken naar externe artwork-diensten (Google, DuckDuckGo, Apple iTunes, Deezer);
  - valt de weergave direct overal terug op het lokale RADIOKNOP-logo (zenderlijsten, `NowPlayingBar`, `StationInfoBottomSheet`, systeem-mediamelding en Android Auto);
  - wordt de lokale schijf- en geheugencache voor favicons en albumhoezen direct gewist.
- **Idiomatische Android / Material 3-navigatie (Optie 2):**
  - Bovenbalk op het hoofdscherm behoudt maximaal 2 acties: Zoeken (`Search`) en Instellingen (`Settings`-tandwiel, in plaats van het losse `Info`-icoon).
  - Het instellingenscherm is een volledig eigen scherm met `TopAppBar`, terugpijl en Material 3 `ListItem`-rijen met `Switch`.
  - *Over RADIOKNOP* verhuist als onderste rij naar het instellingenscherm (met versienummer als subtitel) en opent het bestaande `AboutAppBottomSheet`.
  - Ondersteuning voor `Intent.ACTION_APPLICATION_PREFERENCES` zodat Android App-info direct naar de app-instellingen kan springen.
- **Transparante privacy-uitleg:** korte toelichting onder de artwork-schakelaar over de externe diensten en cache-wissing, en bijgewerkte `PRIVACY.md`.

### Buiten scope

- Onboarding, tooltips of tutorials die de gebruiker op de instellingen wijzen.
- Losse schakelaars voor favicons versus albumhoezen of het kiezen van individuele artwork-providers.
- Een eigen instellingenscherm op het Android Auto-autoscherm (instellingen worden beheerd op de telefoon en werken direct door in Android Auto).
- Aanpassen van Android Auto's eigen automatische hervat-instelling (`onPlaybackResumption`).

### Anti-doelen

- **Geen cold-start privacy-lek:** als het ophalen van iconen/hoezen uitstaat, mag de app bij koude start (via telefoon óf Android Auto/`ArtworkContentProvider`) geen enkel verzoek sturen voordat de instelling uit DataStore is geladen.
- **Geen cold-start audio-lek:** als automatisch afspelen uitstaat, mag de telefoon-app bij koude start niet kortstondig gaan spelen voordat DataStore is gelezen.
- **Geen ongevraagd starten tijdens instellen:** het weer aanzetten van automatisch afspelen in het instellingenscherm mag niet direct audio starten; het werkt pas bij de volgende app-start.

---

## 3. Persistentie en architectuur

### `AppSettingsStore`

Nieuwe Jetpack DataStore-opslag (`radioknop_settings`) in `nl.radioknop.auto.data`:

- `AppSettings(autoPlayOnOpen: Boolean = true, fetchArtwork: Boolean = true)`
- `val settings: Flow<AppSettings>` (vangt `IOException` op met `emptyPreferences()`, werkt een in-memory `AtomicReference<AppSettings?>` bij)
- `suspend fun currentSettings(): AppSettings`
- `fun currentSettingsBlocking(): AppSettings` (retourneert gecachte snapshot of leest eenmalig blokkerend op cold start zodat `ArtworkContentProvider` nooit lekt)
- `suspend fun setAutoPlayOnOpen(enabled: Boolean)`
- `suspend fun setFetchArtwork(enabled: Boolean)`

### Automatisch afspelen (`MainViewModel`)

- `MainViewModel` combineert `repository.state`, `recentStore.state`, `playbackGateway.playbackState` én `settingsStore.settings`.
- Omdat `combine` pas uitvoert zodra alle vier de flows hun eerste waarde hebben geleverd, is `settings.autoPlayOnOpen` op het moment van de eenmalige cold-start controle (`!hasAttemptedColdStartResume`) gegarandeerd geladen.
- Alleen wanneer `settings.autoPlayOnOpen && lastPlayed != null && !alreadyActive && !userStoppedManually` wordt `playbackGateway.playStation(...)` aangeroepen.

### Privacy-gate en cache-wissing voor artwork

Verdediging in de diepte op elke laag:

1. **`StationFaviconRepository` & `TrackArtworkRepository`:** krijgen een `isFetchEnabled: () -> Boolean = { true }` gate en een `suspend fun clearCache()`. Bij `isFetchEnabled() == false` geven alle lookup- en laadmethoden direct `null` terug zonder netwerk- of schijftoegang, en lopende requests schrijven niets meer weg. `clearCache()` wist de in-memory cache, annuleert/beëindigt in-flight lookups met `null`, wist negatieve caches en verwijdert de schijfcache-mappen (`artwork/favicons/v1` en `artwork/tracks/v1`).
2. **`ArtworkContentProvider`:** controleert `appSettingsStore.currentSettingsBlocking().fetchArtwork` vóór favicon- en track-routes (inclusief `resolveCachedTrackFile` en `getType`). Wanneer uit, valt de provider direct terug op het statische lokale `KEY_LOGO`.
3. **`TrackArtworkCoordinator`:** krijgt `isFetchEnabled: () -> Boolean` en `onFetchEnabledChanged(enabled: Boolean)`. Bij uitschakelen worden lopende lookups geannuleerd en wordt de actieve hoes direct gewist (`onArtworkChanged(null)`). Bij weer inschakelen wordt voor een eventueel lopend live nummer direct opnieuw gezocht.
4. **`BrowseTreeBuilder` & `StopOnPauseForwardingPlayer` & `RadioknopMediaLibraryService`:**
   - `BrowseTreeBuilder` gebruikt direct `KEY_LOGO` als `artworkUri` voor zenders wanneer `isArtworkFetchEnabled()` `false` is.
   - `StopOnPauseForwardingPlayer` krijgt `isArtworkFetchEnabled: () -> Boolean`, `fallbackArtworkUri: Uri?` en `refreshMetadata()`, zodat bij uitschakelen ook de reeds spelende zender direct `KEY_LOGO` in `MediaMetadata` krijgt.
   - `RadioknopMediaLibraryService` observeert `settingsStore.settings.map { it.fetchArtwork }.distinctUntilChanged()`, schakelt `trackArtworkCoordinator`, roept `forwardingPlayer.refreshMetadata()` aan en notificeert Android Auto (`TAB_RECENT` en geladen genres) bij wijzigingen.
5. **Telefoon-UI (`ArtworkBitmapLoader`, `MainViewModel`, `RadioAppScreen`):**
   - `CoverBitmapMemoryCache` krijgt `clearCoverBitmapMemoryCache()`.
   - `AppContainer.clearArtworkCaches()` wist favicon-cache, track-cache en `CoverBitmapMemoryCache`.
   - `MainViewModel` maskeert `playback.artworkUri` naar `null` zodra `fetchArtwork == false`, en roept bij uitschakelen direct `onClearArtworkCache()` aan.
   - `RadioAppScreen` geeft `faviconRepository = if (uiState.fetchArtwork) faviconRepository else null` door aan alle zenderlijsten, `NowPlayingBar` en `StationInfoBottomSheet`, zodat Compose direct het lokale RADIOKNOP-logo toont.

---

## 4. UI-specificatie (Material 3 / Android HIG)

### Bovenbalk hoofdscherm

- Links: RADIOKNOP-logo + titel `RADIOKNOP`
- Rechts:
  1. Zoeken (`Icons.Filled.Search`)
  2. Instellingen (`Icons.Outlined.Settings`, contentDescription: `Instellingen` / `Settings`)

### Instellingenscherm (`isSettingsOpen == true`)

- Volledig scherm binnen de hoofd-`Scaffold`, zonder `NowPlayingBar` onderaan (afspelen loopt ongestoord door op de achtergrond).
- `TopAppBar` met terugpijl (`ArrowBack`) en titel `Instellingen` / `Settings`.
- Lijst met:
  1. **Automatisch afspelen bij openen** (`Switch`, gehele rij klikbaar met `Modifier.toggleable(..., role = Role.Switch)`):
     - NL subtitel: `Hervat direct de laatst beluisterde zender wanneer je de app opent`
     - EN subtitel: `Automatically resume the last played station when opening the app`
  2. **Zendericonen en albumhoezen ophalen** (`Switch`, gehele rij klikbaar met `Modifier.toggleable(..., role = Role.Switch)`):
     - NL subtitel: `Haalt iconen en hoezen op via externe diensten (Google, DuckDuckGo, Apple en Deezer) voor telefoon en Android Auto. Bij uitschakelen wordt de lokale cache gewist.`
     - EN subtitel: `Fetches icons and covers from external services (Google, DuckDuckGo, Apple and Deezer) for phone and Android Auto. Turning this off clears the local cache.`
  3. `HorizontalDivider()`
  4. **Over RADIOKNOP** (`ListItem` met `Icons.Outlined.Info`, klikbaar met `Role.Button`):
     - Titel: `Over RADIOKNOP` / `About RADIOKNOP`
     - Subtitel: `Versie %1$s` / `Version %1$s`
     - Opent het bestaande `AboutAppBottomSheet`; terugkeren uit het sheet blijft op het instellingenscherm.

### Terug-navigatie

Volgorde in `MainViewModel.onNavigateBack()`:

1. `isStationInfoOpen` → sluit zenderinfo-sheet
2. `isAboutOpen` → sluit over-sheet (blijft op Instellingen)
3. `isSettingsOpen` → sluit Instellingen (terug naar hoofdscherm)
4. `isSearchOpen` → sluit zoeken
5. `selectedGenreId != null` → terug uit genre

`MainActivity` activeert `BackHandler` ook wanneer `uiState.isSettingsOpen` `true` is.
