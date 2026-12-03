# Ontwerpdocument: RADIOKNOP.NL voor Android Auto & Android

**Datum:** 2026-12-03  
**Project:** `radioknop-android-auto`  
**Status:** Concept (wacht op goedkeuring)

---

## 1. Doel en aanleiding

Dit project bouwt de officiële, snelle, rustige en toegankelijke Android-applicatie van [RADIOKNOP.NL](https://www.radioknop.nl), primair ontworpen voor **Android Auto** en daarnaast volledig bruikbaar als zelfstandige **telefoon-app**.

Het ideale gebruiksmoment: je stapt in de auto, start de app en hoort direct de laatst gekozen radiozender. Wil je wisselen, dan tik je met zo min mogelijk handelingen een van je recent afgespeelde zenders aan, kies je een genre of gebruik je zoeken/spraakbesturing — zonder wachttijd, zonder drukke beweging en zonder onnodige tussenstappen.

De app wordt eerst getest met vrienden en is vanaf het begin ontworpen om te voldoen aan de officiële Google Play-eisen voor Android Auto-media-apps, met als doel uiteindelijke publicatie in de Google Play Store.

---

## 2. Doelen, buiten scope en anti-doelen

### Doelen

- **Direct geluid:** Bij openen start de app zo snel mogelijk en hervat de laatst gekozen radiozender.
- **Minimaal aantal tikken:** Recent afgespeelde zenders staan direct vooraan (1 tik = direct spelen); genres volgen meteen daarop (1 tik genre, 1 tik zender = direct spelen).
- **Directe zoekfunctie:** Zowel op de telefoon (zoekknop met directe filtering) als in Android Auto (ingebouwd zoeken en verplichte spraakbesturing).
- **Volledige Android Auto-naleving:** Voldoen aan de *Car App Quality Guidelines* van Google Play vanaf versie 1.
- **Betrouwbare caching:** Lokale schijfcache voor `api.php` (24 uur geldig, direct laden uit cache bij start) zodat opstarten en bladeren vrijwel instantaan zijn.
- **Tweetalig:** Nederlands en Engels, in lijn met `radioknop-ncurses`.

### Buiten scope (voor versie 1)

- Favorietenlijsten, eigen zenders toevoegen of cloud-synchronisatie tussen apparaten.
- Gebruikersaccounts, inloggen of profielen.
- Podcasts, on-demand audio, opnames maken of een equalizer.
- Android Automotive OS (AAOS) als losse auto-installatie (focus ligt op Android Auto vanaf de telefoon; door Media3 blijft latere uitbreiding naar AAOS wel eenvoudig mogelijk).

### Anti-doelen (dit mag absoluut niet gebeuren)

- **Te veel beweging:** Geen drukke animaties, carrousels, stuiterende overgangen of visuele opsmuk (op Android Auto zelfs verboden onder `SA-1`).
- **Traag omschakelen:** Geen lange pauzes bij het wisselen tussen zenders en geen netwerk-wachttijd bij het openen van de app.
- **Virtuele hoepels:** Geen bevestigingsdialogen, geen verplicht "Nu aan het spelen"-tussenscherm dat de lijst verbergt, geen uitgebreide instellingenwizard en geen advertenties.

---

## 3. Randvoorwaarden en ontwerpprincipes

### HIG-volgorde (door opdrachtgever vastgesteld)

Voor **Android Auto** geldt bij conflicten de volgende prioriteit:

1. [Android for Cars / Android Auto Design & Quality Guidelines](https://developer.android.com/cars/)
2. [elementary OS Human Interface Guidelines](https://docs.elementary.io/hig)
3. [GNOME Human Interface Guidelines](https://developer.gnome.org/hig/)

Voor de **telefoonmodus (Android mobiel)** geldt:

1. [Android Design / Material Design 3](https://developer.android.com/design/)
2. [elementary OS Human Interface Guidelines](https://docs.elementary.io/hig)
3. [GNOME Human Interface Guidelines](https://developer.gnome.org/hig/)

In de praktijk betekent dit: de officiële Android Auto- en Material 3-patronen vormen de basis, terwijl elementary OS en GNOME richting geven aan rust, terughoudendheid, duidelijke hiërarchie, zo min mogelijk configuratie-opties en directe bediening zonder omwegen.

### Technische randvoorwaarden

- **Platform & taal:** Native Android in **Kotlin**, met **Jetpack Compose (Material 3)** voor de telefoon-UI en **AndroidX Media3** (`MediaLibraryService` + `ExoPlayer`) voor audio en Android Auto.
- **Ontwikkelomgeving (Bazzite):** Bouwbaar met **Amazon Corretto JDK** (JDK 21) en standaard Gradle-wrapper (`./gradlew`).
- **Eigenaarschap & naamgeving:** Officiële app van de eigenaar van `radioknop.nl`, onder de merknaam **RADIOKNOP**.
- **Package-naam (`applicationId`):** `nl.radioknop.auto` (definitief; inclusief `ArtworkContentProvider`-authority `nl.radioknop.auto.artwork`).
- **SDK-niveaus:** `minSdk = 26` (Android 8.0), `compileSdk = 35`, `targetSdk = 35` *(keuze ontwerper — voldoet aan actuele Google Play-eisen; Android Auto vereist in de praktijk Android 9+ op de telefoon)*.

---

## 4. Gegevensbron en caching (`api.php`)

### API-contract

De zenderlijst wordt opgehaald van `https://www.radioknop.nl/api.php` (met een herkenbare `User-Agent`, bijv. `RADIOKNOP_AndroidAuto/<versie>`).

De API retourneert een JSON-object waarbij elke sleutel een genrenaam is (momenteel 28 genres) en de waarde een lijst met zenders (momenteel 688 vermeldingen):

```json
{
  "ambient": [
    {
      "name": "1.FM Ambient Psychill",
      "description": "Psychedelische chill.",
      "url": "https://strm112.1.fm/ambientpsy_mobile_mp3",
      "website": "https://www.1.fm"
    }
  ]
}
```

Belangrijke eigenschappen van de echte data:

- **Geen zenderlogo's** in de API.
- **38 zenders gebruiken `http://`** (cleartext) in plaats van `https://`. De app moet `http://`-streams expliciet toestaan (via `network_security_config.xml` voor streams, terwijl de API-aanroep zelf altijd over `https://` verloopt).
- **40 zenders komen in meerdere genres voor.** Voor de lijst *Recent* en voor *Zoeken* worden zenders gededupliceerd op basis van hun genormaliseerde stream-URL (stabiele zender-ID).
- **Streamformaten:** MP3, AAC, AAC+, Ogg, FLAC en Icecast/Shoutcast-mountpoints zonder bestandsextensie. Allemaal direct ondersteund door Media3 ExoPlayer.

### Cachingstrategie (*stale-while-revalidate*)

*(Keuze ontwerper op basis van `radioknop-ncurses` en de eis voor direct opstarten)*

1. De ruwe JSON-respons van `api.php` wordt lokaal opgeslagen in de interne app-opslag (`filesDir` of `cacheDir`, voorkeur `filesDir` zodat het besturingssysteem de lijst niet onverwacht wist bij weinig opslagruimte) met een tijdstempel.
2. **Cache-duur (TTL):** 24 uur (gelijk aan `radioknop-ncurses`).
3. **Bij opstarten:** Als er een lokale cache bestaat (zelfs als deze ouder is dan 24 uur), wordt die **direct** geladen zonder te wachten op het netwerk.
4. **Verversen op de achtergrond:** Is de cache ouder dan 24 uur (of nog afwezig), dan haalt de app stil op de achtergrond nieuwe data op en werkt de lokale cache atomair bij (schrijven naar tijdelijk bestand, daarna hernoemen). Bij een netwerkfout blijft de bestaande cache gewoon bruikbaar.
5. **Eerste start zonder netwerk:** Als er nog geen cache is en ophalen mislukt, toont de app een rustige foutmelding met een directe knop *Opnieuw proberen*.

---

## 5. Afspeelgedrag en snelle zenderwissel

### Direct hervatten bij opstarten

- **Android Auto:** Implementatie van officiële Android Auto **Playback Resumption** via Media3 `MediaLibrarySession.Callback.onPlaybackResumption()` en `onGetLibraryRoot()` met ondersteuning voor `LibraryParams.isRecent`. Wanneer de bestuurder instapt of Android Auto de app hervat, wordt de laatst gekozen zender direct klaargezet en afgespeeld conform de Android Auto-audiofocusregels.
- **Telefoon-app:** Wanneer de gebruiker de app op de telefoon opent en er nog niets speelt, wordt de laatst afgespeelde zender direct hervat *(keuze ontwerper: als de gebruiker in de afgelopen sessie expliciet op Stop heeft gedrukt terwijl de app open bleef, speelt hij niet ongevraagd opnieuw; bij koud opstarten van de app hervat hij de laatst gekozen zender direct)*.
- **Allereerste keer (geen geschiedenis):** Er wordt niets automatisch afgespeeld; de gebruiker ziet direct de genres en kan met één tik op een genre en één tik op een zender luisteren.

### Snelle wissel en live-streamgedrag

- **Snelle opstartbuffer:** `ExoPlayer` wordt geconfigureerd met een op live radio afgestemde `DefaultLoadControl` (korte minimale buffer vóór afspelen, bijv. 1 tot 1,5 seconde) zodat wisselen van zender merkbaar sneller gaat dan met standaard video-instellingen.
- **Stop-bij-pauze voor live radio:** Net als `StopEnforcer` in `stream-player` stopt een pauze-opdracht de live stream (in plaats van eindeloos in het geheugen te bufferen), en hervat opnieuw op de live positie bij opnieuw afspelen. Zo loopt een radiozender nooit minuten achter na een telefoongesprek of verkeersmelding.
- **Audiofocus & ruisbeveiliging:** Automatische audiofocusafhandeling via ExoPlayer (`handleAudioFocus = true`) en direct pauzeren/stoppen bij loskoppelen van Bluetooth of koptelefoon (`handleAudioBecomingNoisy = true`).
- **Live metadata (ICY):** Indien een stream ICY-metadata meestuurt (huidig nummer en artiest), toont de speler dit als subtitel naast de zendernaam (zonder de zenderwissel te vertragen).
- **Stuurknoppen (Volgende / Vorige):** Verplicht voor Android Auto. *Volgende* en *Vorige* schakelen direct naar de volgende/vorige zender in de actieve context (de *Recent*-lijst als vanuit Recent is gestart, of de zenders binnen het gekozen genre als vanuit een genre is gestart), zodat de bestuurder zonder het scherm aan te raken kan zappen.
- **Verbindingsherstel:** Bij kort wegvallend mobiel internet (bijv. in een tunnel) probeert de speler met beperkte backoff automatisch te herverbinden zonder de interface te bevriezen.

---

## 6. Android Auto-ervaring

De Android Auto-interface wordt volledig gerenderd door de ingebouwde, rijveilige media-template van Android Auto via onze `MediaLibraryService` en `res/xml/automotive_app_desc.xml` (`<uses name="media" />`).

### Browse-structuur (maximaal 2 stappen diep)

Bovenaan in Android Auto verschijnen twee heldere hoofdtabs:

1. **Recent** *(standaard eerste tab als er historie is)*
   - Toont de laatst afgespeelde zenders, meest recent bovenaan *(keuze ontwerper: maximaal 15 zenders)*.
   - **1 tik** op een zender start direct met afspelen.
   - Als er nog geen recente zenders zijn, toont deze tab een korte, duidelijke lege status of worden de populairste/eerste genres direct aangeboden zonder dood spoor *(keuze ontwerper: bij lege historie krijgt de tab Genres automatisch prioriteit of toont Recent een directe link/instructie)*.
2. **Genres**
   - Alfabetische lijst van de genres uit `api.php` (met nette hoofdletter, bijv. *Ambient*, *Hollands*, *Nieuws*, *Rock*, *Twente*).
   - **1 tik** op een genre opent de zenders in dat genre (met zendernaam en korte omschrijving uit `api.php`).
   - **1 tik** op een zender start direct met afspelen.

### Zoeken en spraakbesturing (verplicht voor Google Play `VC-1`)

- De `MediaLibrarySession` ondersteunt `onSearch()`, `onGetSearchResult()` en `onAddMediaItems()` / `onSetMediaItems()` voor zoekopdrachten.
- Hierdoor verschijnt automatisch de **Zoekknop** in Android Auto én werken spraakopdrachten via Google Assistant / Gemini (zoals *"Speel NPO Radio 1 op RADIOKNOP"* of *"Speel jazz op RADIOKNOP"*).
- **Zoeklogica:** Lokale, directe overeenkomst op zendernaam, genrenaam en zenderomschrijving (hoofdletterongevoelig, met prioriteit voor exacte/prefix-overeenkomsten op zendernaam en daarna genre). Bij een spraakopdracht op een genrenaam start de eerste passende zender in dat genre.

### Visuele middelen en Play Store-naleving

- **Statische iconen via `ContentProvider`:** Android Auto vereist `content://`-URI's voor tab- en item-artwork. We leveren scherpe, rustige vector-naar-bitmap iconen (voor *Recent*, *Genres*, genre-categorieën en het RADIOKNOP-zendericoon) via een eigen `ContentProvider` — volledig statisch, zonder animaties (`SA-1`).
- **Content-stijl:** Lijstweergave (`CONTENT_STYLE_LIST_ITEM_HINT_VALUE`) voor zowel zenders als genres zodat zendernamen en korte omschrijvingen altijd direct leesbaar zijn zonder afgekapte tegels.
- **Play Store-checklist ingebakken:**
  - Geen animaties of video (`SA-1`).
  - Geen tekstadvertenties (`AD-1`).
  - Geen inlogmuur (volledig bruikbaar voor Google Play-reviewers zonder testaccount).
  - Laadtijd ruim onder 10 seconden door directe lokale schijfcache.
  - Dag- en nachtthema automatisch gevolgd door het Android Auto-systeem.

---

## 7. Telefoon-ervaring (Android mobiel)

De telefoon-app volgt Material Design 3 met de soberheid en rust van elementary OS HIG en GNOME HIG: één helder venster, geen drukke beweging, geen overbodige instellingen.

### Schermindeling en bediening

- **Rustige bovenbalk:** Toont de app-naam (*RADIOKNOP*) en een directe **Zoekknop** (vergrootglas). Tikken op de zoekknop opent direct een rustig zoekveld in de bovenbalk dat bij elke toetsaanslag lokaal filtert op zendernaam, genre en omschrijving. Eén tik op een zoekresultaat start de zender direct.
- **Hoofdoverzicht (één directe pagina):**
  1. **Recent** (alleen zichtbaar zodra er minstens één zender is afgespeeld): compacte lijst van de laatst afgespeelde zenders *(keuze ontwerper: standaard direct de laatste 5 zichtbaar met optie om de rest van de max. 15 te tonen, of direct een compacte lijst)*. Eén tik speelt meteen.
  2. **Genres:** Heldere, goed leesbare lijst van alle genres (met aantal zenders). Eén tik op een genre opent de zenderlijst van dat genre; één tik op een zender speelt meteen (geen extra "info"-tussenscherm).
- **Vaste minispeler onderaan:** Altijd rustig aanwezig zodra er een zender gekozen is. Toont zendernaam, eventuele ICY-trackinfo, een verbindingsindicator (statisch of minimaal zonder drukke beweging) en directe knoppen voor **Vorige**, **Afspelen/Stoppen** en **Volgende**.
- **Visuele rust:**
  - Geen overbodige overgangsanimaties, geen zwevende knoppen die inhoud blokkeren, geen pop-updialogen bij zenderwissel.
  - Automatische ondersteuning voor licht en donker thema (Material 3 met hoog contrast en duidelijke aanraakvlakken van minimaal 48dp).
  - Volledige TalkBack-labels voor schermlezers.

---

## 8. Lokalisatie

*(Keuze ontwerper op basis van `radioknop-ncurses`)*

- Alle UI-teksten (zowel op de telefoon als in Android Auto-tabs, zoekmeldingen en foutmeldingen) worden geleverd in:
  - **Nederlands (`values-nl/strings.xml`)**
  - **Engels (`values/strings.xml` als standaard terugvaltaal)**
- Genrenamen en zenderomschrijvingen komen rechtstreeks uit `api.php` (waarbij de eerste letter van genrenamen netjes met een hoofdletter wordt weergegeven).

---

## 9. Architectuur en gegevensopslag

De app gebruikt een heldere scheiding tussen domeinlogica, gegevensopslag, afspeelservice en gebruikersinterface, zodat zowel Android Auto als de telefoon-UI dezelfde kern delen zonder dubbele logica:

- **Domeinlaag (`domain`):** Pure Kotlin-modellen (`Station`, `Genre`, `StationCatalog`) en zoek-/filter-/deduplicatielogica — volledig unit-testbaar op de JVM zonder Android-emulator.
- **Gegevenslaag (`data`):**
  - `RadioknopApiClient`: haalt `https://www.radioknop.nl/api.php` op met redelijke timeouts (bijv. 5s connect, 10s read).
  - `CatalogCacheStore`: atomaire JSON-schijfcache met 24-uurs TTL en *stale-while-revalidate*.
  - `RecentStationsStore`: persistente opslag (Preferences DataStore) van de laatst afgespeelde zenders (volgorde + laatste actieve zender + context voor volgende/vorige).
- **Afspeellaag (`playback`):**
  - `RadioknopMediaLibraryService`: de gedeelde achtergrondservice (`MediaLibraryService`) waarop zowel Android Auto als de telefoon-UI (via `MediaController`) aansluiten.
  - `BrowseTreeBuilder`, `StationSearchEngine` en `ArtworkContentProvider`.
- **UI-laag (`ui`):** Jetpack Compose-schermen voor de telefoon, verbonden met dezelfde `MediaController` zodat telefoon en Android Auto altijd exact synchroon lopen.

### Permissies en privacy

- Minimale permissies: `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`.
- Geen tracking, geen advertentie-SDK's, geen persoonsgegevens verstuurd naar derden (alleen verzoeken naar `radioknop.nl` en de door de gebruiker gekozen radiostream).
- Een beknopte `PRIVACY.md` wordt meegenomen voor Google Play Store-publicatie.

---

## 10. Testen en verspreiding

- **Unit-tests:** Volledige JVM-tests voor JSON-parsing, deduplicatie, cache-TTL/fallback, zoekranking en recente-zenderhistorie.
- **Android Auto-test op desktop:** Compatibel met Google's officiële **Android Auto Desktop Head Unit (DHU)** via USB + `adb`.
- **Fase 1 (vrienden):** Ondertekende release-APK (of Google Play Interne Testtrack — voordeel van de Interne Testtrack is dat vrienden géén *Onbekende bronnen* in Android Auto-ontwikkelaarsopties hoeven aan te zetten).
- **Fase 2 (Google Play Store):** Android App Bundle (`.aab`) met volledige Android Auto-reviewondersteuning.

---

## 11. Ruimte voor de bouwer

De volgende details mag de bouwer zelf verstandig invullen tijdens het plannen en bouwen:

- Exacte keuze van HTTP- en JSON-bibliotheken (bijv. OkHttp + Kotlinx Serialization of Gson/Moshi), zolang ze lichtgewicht zijn en goed met R8/ProGuard werken.
- Exacte kleurenpalet-details voor het RADIOKNOP-accent binnen Material 3 (zolang contrast voldoet aan WCAG AA en Android Auto-leesbaarheid).
- Exacte structuur van Gradle-modules (single-module `:app` met duidelijke packages is prima voor deze omvang).
- Exacte backoff-parameters bij tijdelijk streamverlies en exacte `DefaultLoadControl`-milliseconden, mits getest op snelle omschakeltijd en stabiel luisteren.
- Exacte vector-iconen voor de genres en de standaard zenderafbeelding.
