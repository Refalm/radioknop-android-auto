# Ontwerpdocument: Zender-favicons en live albumhoezen (RADIOKNOP)

**Datum:** 2026-12-06  
**Project:** `radioknop-android-auto`  
**Status:** Goedgekeurd

---

## 1. Doel en aanleiding

In de huidige versie van RADIOKNOP toont elke radiozender in de overzichten hetzelfde generieke icoon, en heeft de speler tijdens het afspelen geen albumhoes bij het huidige nummer.

Dit ontwerp voegt twee visuele verbeteringen toe **zonder dat de beheerder van `radioknop.nl` zelf afbeeldingen hoeft te hosten of `api.php` hoeft aan te passen**:

1. **Zender-favicons in de overzichten:** elke zender in *Recent*, *Genres* en *Zoeken* (zowel in Android Auto als op de telefoon) krijgt zijn eigen herkenbare logo op basis van het bestaande `website`-veld uit `api.php`.
2. **Live albumhoezen (track-artwork) in de afspeelpreviews:** zodra een radiostream artiest en titel meestuurt, zoekt de app op de achtergrond de bijbehorende albumhoes op en toont deze als hoofdafbeelding in Android Auto, in de Android-mediamelding/vergrendelscherm en als compacte cover in de onderbalk op de telefoon.

Uit een controle op de actuele `api.php` (2026-12-06) blijkt dat **100% van de 669 unieke streams** een geldig `website`-veld heeft, verdeeld over slechts **287 unieke domeinen** (omdat netwerken als `www.1.fm`, `www.radiorecord.ru`, `somafm.com` en `www.concertzender.nl` een domein delen). Cachen per domein is daardoor zeer licht en snel.

---

## 2. Doelen, buiten scope en anti-doelen

### Doelen

- **Herkenbare zenderlijsten:** zenders tonen hun eigen favicon in *Recent*, *Genres → zenders* en *Zoeken* in zowel Android Auto als de telefoon-app.
- **Albumhoes in afspeelpreviews:** zodra een nummer herkend wordt uit live stream-metadata, verschijnt de albumhoes in:
  - het Android Auto-hoofdscherm (*Nu aan het spelen*) en de Android Auto-dashboardkaart;
  - de Android systeem-mediamelding, Snelle instellingen en het vergrendelscherm;
  - de compacte vaste onderbalk (`NowPlayingBar`) van de telefoon-app.
- **Nul eigen hosting:** alle afbeeldingen komen direct van betrouwbare publieke HTTPS-diensten en worden lokaal op het apparaat gecachet.
- **Rustige, betrouwbare fallbacks:** als een albumhoes niet gevonden wordt (of bij nieuws/jingles/zenderwissel), valt de preview terug op de zender-favicon; als een favicon ontbreekt of kwalitatief te slecht is, valt de app terug op het eigen RADIOKNOP-icoon.
- **Beveiligde `ContentProvider`:** geen misbruik mogelijk via de geëxporteerde `ArtworkContentProvider` (geen SSRF, geen path traversal, geen OOM door kwaadaardige afbeeldingen).

### Buiten scope

- Zelf hosten van afbeeldingen of aanpassingen aan `https://www.radioknop.nl/api.php`.
- Een apart groot "Nu aan het spelen"-scherm of uitklapbare speler op de telefoon (de telefoon houdt zijn huidige rustige onderbalk met een compacte cover-thumbnail).
- Externe afbeeldingen voor genres (genres behouden hun statische lokale icoon).
- Audio-fingerprinting (zoals Shazam of ACRCloud) voor zenders die geen tekst-metadata meesturen.
- Instellingenschermen of schakelaars om artwork-bronnen per gebruiker te kiezen.

### Anti-doelen

- **Geen vertraging op geluid of lijsten:** het opzoeken of downloaden van afbeeldingen mag het starten/wisselen van een stream of het openen van de telefoon-app nooit blokkeren.
- **Geen korrelige of onzichtbare logo's:** Google's standaard 16×16 wereldbolletje of piepkleine favicons mogen niet opgeblazen getoond worden, en zwarte transparante logo's mogen niet wegvallen tegen donkere Android Auto-achtergronden.
- **Geen achterblijvende hoezen:** na wisselen van zender, pauzeren/stoppen of een lege/nieuws-titel mag nooit de albumhoes van het vorige nummer of vorige station blijven staan.
- **Geen animaties in Android Auto (`SA-1`):** alle geleverde afbeeldingen zijn statische bitmaps.

---

## 3. Zender-favicons

### Domein-normalisatie en sleutel

- De hostnaam wordt afgeleid uit `Station.website` door:
  1. witruimte te trimmen en het schema zo nodig als `https://` te parsen;
  2. de hostnaam naar kleine letters (`Locale.ROOT`) te converteren;
  3. geldigheid te controleren (niet leeg, geen IP-adres of localhost, bevat ten minste één punt).
- De cache- en URI-sleutel is de eerste 32 hex-tekens (128 bits) van `SHA-256(normalizedHost)` in kleine letters.
- Zenders die hetzelfde domein delen (zoals alle kanalen van `www.1.fm`) delen daardoor één cache-bestand en één netwerkaanroep.

### Ophaalketen en kwaliteitsdrempel

*(Keuze ontwerper: specifieke fallback-volgorde, kwaliteitsdrempel en contrasttegel)*

1. **Primaire bron (HTTPS):** `https://www.google.com/s2/favicons?domain=<host>&sz=128`
2. **Secundaire bron (HTTPS, bij fout, timeout of afkeuring):** `https://icons.duckduckgo.com/ip3/<host>.ico`
3. **Kwaliteitsdrempel:** gedecodeerde afbeeldingen met `min(width, height) < 32` px worden afgewezen. Dit filtert automatisch onscherpe 16×16 icoontjes én Google's standaard 16×16 grijze wereldbol (die Google met HTTP 200 retourneert wanneer een domein geen favicon heeft).
4. **Contrasttegel (`256×256` PNG):** een goedgekeurde favicon wordt met behoud van beeldverhouding en een kleine marge (~14% rondom) gecentreerd getekend op een rustig, licht neutraal vierkant vlak (`#F2F5F7`), zodat ook donkere/zwarte transparante logo's op donkere Android Auto-schermen en in donkere modus goed leesbaar blijven.
5. **Fallback:** als beide bronnen falen of onder de drempel vallen (of `Station.website` geen geldig domein bevat), gebruikt de app het bestaande lokale RADIOKNOP-icoon (`KEY_LOGO`).

### Caching en deduplicatie

*(Keuze ontwerper: TTL's en schijflimieten)*

- **Schijfcache:** `cacheDir/artwork/favicons/v1/<hostHash>.png`, atomair weggeschreven via tijdelijk bestand + hernoemen. Maximale schijfgrootte: **15 MB** (LRU-opruiming op laatst gebruikt).
- **Positieve TTL:** **180 dagen** *(voorkeur opdrachtgever)*. Na 180 dagen mag de cache ververst worden (bij netwerkfout blijft het bestaande bestand bruikbaar).
- **Negatieve cache:** wanneer beide bronnen voor een domein geen bruikbaar icoon opleveren, wordt dit **24 uur** vastgelegd (bijv. via een lichtgewicht marker-bestand of kleine index in `cacheDir/artwork/favicons/v1/`), zodat ontbrekende of 16×16 favicons niet bij elke browse-actie opnieuw bevraagd worden.
- **In-flight deduplicatie:** gelijktijdige aanvragen voor dezelfde `hostHash` (bijv. bij openen van een genre met meerdere `1.fm`-zenders) delen één lopend HTTP-verzoek.
- **In-memory cache:** een gedeelde `LruCache<String, Bitmap>` houdt recent gebruikte iconen direct klaar voor soepel scrollen in Compose.

### Weergave in overzichten

- **Android Auto (`BrowseTreeBuilder`):**
  - `buildPlayableStationItem()` zet `artworkUri` op `content://nl.radioknop.auto.artwork/favicon/<hostHash>` zodra `station.website` een geldig domein heeft, en anders op `KEY_LOGO`.
  - Dit voorziet automatisch *Recent*, *Genres → zenders*, *Zoeken* en de afspeelwachtrij van zender-favicons.
  - `BrowseTreeBuilder` voegt `EXTRA_STATION_WEBSITE` toe aan de `MediaMetadata`-extras en `RadioknopLibraryCallback.extractStationFromItem()` + `MediaControllerPlaybackGateway.itemToStation()` lezen dit veld mee uit, zodat ook gereconstrueerde `Station`-objecten hun `website` behouden.
- **Telefoon-app (`RadioAppScreen`):**
  - In `StationRow` vervangt een vierkant zendericoon (`40.dp`, `RoundedCornerShape(8.dp)`) het huidige generieke `PlayArrow`/`Radio`-icoon aan de linkerkant.
  - Tijdens het asynchroon ophalen toont de rij direct het lokale RADIOKNOP-icoon (geen verspringende layout).
  - De actieve/spelende zender blijft duidelijk herkenbaar aan de bestaande gemarkeerde rij-achtergrond (`primaryContainer`), vetgedrukte zendernaam en een subtiel statisch radio-icoontje aan de rechterkant wanneer deze speelt (zonder animatie).

---

## 4. Live albumhoezen (track-artwork)

### Wanneer wel en niet zoeken

Zodra `StopOnPauseForwardingPlayer` een nieuwe `StreamMetadataResult.Title(text)` ontvangt (via ICY, ID3 of Vorbis), beoordeelt een pure domein-parser (`TrackQueryParser`) of de tekst een zoekbaar nummer is:

*(Keuze ontwerper: ruisfilter-regels en query-opschoning)*

- **Acceptatie:** de tekst moet splitsbaar zijn in een niet-lege **artiest** en **titel** op een gangbaar scheidingsteken (` - `, ` – `, ` — `, of ` | `), waarbij beide delen ten minste 2 alfanumerieke tekens bevatten.
- **Ruisfilter (afwijzen):**
  - gelijk aan (of overwegend overlappend met) de huidige zendernaam;
  - bevat een URL (`http://`, `https://`, `www.`) of e-mailadres;
  - duidelijke radio-meldingen/non-track termen in artiest of titel zoals `reclame`, `commercial`, `advertentie`, `nieuws`, `news`, `verkeer`, `traffic`, `weerbericht`, `jingle`, `station id`, `unknown`, `onbekend`.
- **Opschoning vóór zoekopdracht:** overbodige radio-toevoegingen aan het einde van de titel tussen haakjes/blokhaken (zoals `(Radio Edit)`, `(Live)`, `[Remix]` alleen als secundaire poging of opschoning van `feat.`/`ft.`-variaties) en genormaliseerde spaties.
- **Cache-sleutel:** eerste 32 hex-tekens van `SHA-256(normalizedArtist + "|" + normalizedTitle)`.

### Zoekketen en match-validatie

*(Keuze ontwerper: specifieke API-volgorde en match-controle)*

1. **iTunes Search API (HTTPS):**
   - `https://itunes.apple.com/search?term=<urlEncoded(artist + " " + title)>&media=music&entity=song&limit=5`
   - Selecteer het eerste resultaat waarvan zowel `artistName` als `trackName` een geloofwaardige token-overeenkomst heeft met de gevraagde artiest en titel (voorkomt willekeurige foute hoezen bij vage hits).
   - Vervang het resolutie-suffix in `artworkUrl100` (bijv. `100x100bb`) door `512x512bb` (alleen als de URL `https://` is).
2. **Deezer Search API (HTTPS, fallback bij fout of geen match):**
   - `https://api.deezer.com/search?q=<urlEncoded(artist + " " + title)>&limit=5`
   - Zelfde token-overeenkomstcontrole op `artist.name` en `title`.
   - Gebruik `album.cover_big` (500×500) met terugval op `album.cover_medium` (250×250) (alleen `https://`).
3. **Download & opslag:** de gevonden afbeelding wordt gedownload, gevalideerd, zo nodig geschaald naar max. `512×512` px en als PNG/JPEG atomair opgeslagen in `cacheDir/artwork/tracks/v1/<trackHash>.img`.

### Levenscyclus en race-condition-preventie

De track-artwork-lookup draait op de achtergrond in `RadioknopMediaLibraryService` (gekoppeld aan `serviceScope`, op `Dispatchers.IO`) en rapporteert terug naar `StopOnPauseForwardingPlayer`:

1. **Bij zenderwissel, stoppen, pauzeren, verbindingsfout (`connectingAfterError`) of `StreamMetadataResult.Cleared`:**
   - Annuleer eventuele lopende lookup-coroutine direct.
   - Zet `activeTrackArtworkUri = null` en meld metadata-wijziging aan listeners zodat de hoes direct terugvalt op de zender-favicon.
2. **Bij een nieuwe `StreamMetadataResult.Title`:**
   - Annuleer de vorige lookup.
   - Wis `activeTrackArtworkUri` direct (tijdens het zoeken staat de zender-favicon zichtbaar, nooit de oude hoes).
   - Start nieuwe lookup voor `(stationId, rawTrackTitle)`.
   - Alleen als de speler bij afronding nog op **dezelfde `stationId` én dezelfde `rawTrackTitle`** staat en niet gestopt/in foutstatus is, wordt `activeTrackArtworkUri = content://nl.radioknop.auto.artwork/track/<trackHash>` gezet en `notifyListenersMetadataChanged()` aangeroepen.

### Caching

*(Keuze ontwerper: cache-grootte en negatieve cache)*

- **Schijfcache:** `cacheDir/artwork/tracks/v1/`, maximaal **50 MB** en maximale leeftijd **7 dagen** (LRU-opruiming op laatst gebruikt).
- **Negatieve cache:** in-memory LRU (bijv. laatste 200 niet-gevonden track-sleutels) zodat herhaalde jingles of onbekende nummers binnen een sessie niet steeds opnieuw bevraagd worden.

### Weergave in previews

- **Metadata-prioriteit in `StopOnPauseForwardingPlayer.transformMediaMetadata()`:**
  `activeTrackArtworkUri ?: stationMeta.artworkUri ?: rawMetadata.artworkUri`
  - Zodra `activeTrackArtworkUri` gezet is, ontvangen **Android Auto** (hoofdscherm *Nu aan het spelen* en dashboard-mediakaart) én het **Android-systeem** (mediamelding, Snelle instellingen, vergrendelscherm) automatisch de albumhoes.
  - Zonder match (of bij nieuws/praatradio) staat `stationMeta.artworkUri` (de zender-favicon, en anders `KEY_LOGO`) op die plekken.
- **Telefoon-app (`MainViewModel` + `RadioAppScreen`):**
  - `PlaybackUiState` wordt uitgebreid met `artworkUri: Uri?`, rechtstreeks gesynchroniseerd uit `player.mediaMetadata.artworkUri` via `MediaControllerPlaybackGateway` (één bron van waarheid).
  - `NowPlayingBar` toont links een compacte vierkante cover (`48.dp`, `RoundedCornerShape(8.dp)`) op basis van `playback.artworkUri`, met directe fallback op het lokale RADIOKNOP-icoon. Er komt geen apart groot afspeelscherm bij.

---

## 5. `ArtworkContentProvider`, beveiliging en netwerkgedrag

Omdat `ArtworkContentProvider` in [AndroidManifest.xml](file:///home/niek/Ontwikkeling/radioknop-android-auto/app/src/main/AndroidManifest.xml#L39-L44) `android:exported="true"` heeft (vereist voor Android Auto), gelden strikte beveiligingsregels:

### URI-structuur

Onder authority `nl.radioknop.auto.artwork`:

- `/<staticKey>` — bestaande allowlist (`logo`, `tab_recent`, `tab_genres`, `genre_radio`).
- `/favicon/<hostHash>` — exact 2 padsegmenten; `hostHash` moet strikt voldoen aan `^[0-9a-f]{32}$`.
- `/track/<trackHash>` — exact 2 padsegmenten; `trackHash` moet strikt voldoen aan `^[0-9a-f]{32}$`.

Elke andere URI of schrijfpoging (`mode != "r"`) wordt geweigerd met `FileNotFoundException`.

### Bescherming tegen SSRF, path traversal en OOM

- **Geen willekeurige domeinen (anti-SSRF):** een in-memory `FaviconHostRegistry` (gedeeld in `AppContainer`) registreert uitsluitend `hostHash -> normalizedHost` vanuit de door de app geladen `StationCatalog` en `RecentStationsStore`. Een externe app die een willekeurige hash opvraagt kan nooit een netwerkverzoek uitlokken; onbekende hashes vallen zonder netwerkverzoek terug op `KEY_LOGO`.
- **Track-endpoint doet nooit netwerkverzoeken:** `/track/<trackHash>` leest uitsluitend een reeds door de service opgeslagen bestand uit `cacheDir/artwork/tracks/v1/`. Als dat bestand niet (meer) bestaat, valt de provider direct terug op `KEY_LOGO`.
- **Favicon cache-miss in Android Auto:** wanneer Android Auto `/favicon/<hostHash>` opvraagt voor een geregistreerd domein dat nog niet op schijf staat, mag `openFile()` (dat op een achtergrond-binderthread draait) één gebonden synchrone lookup doen via `StationFaviconRepository` met een krappe totale timeout (**2,5 seconden**). Bij timeout, fout of negatieve cache serveert de provider direct `KEY_LOGO`. Hierdoor toont Android Auto zonder lijst-flikkering direct de echte favicon, terwijl een trage site de interface nooit blokkeert.
- **Alleen HTTPS:** alle artwork-API-verzoeken én gedownloade afbeeldings-URL's moeten strikt `https://` zijn (`http://` wordt geweigerd, ook al laat `network_security_config.xml` cleartext toe voor radiostreams).
- **Grootte- en decode-limieten:**
  - HTTP-responsgrootte begrensd op **256 KB** voor JSON-zoekresultaten en **2 MB** voor afbeeldingsdownloads.
  - Voor elke gedownloade afbeelding worden eerst alleen de dimensies gecontroleerd (`BitmapFactory.Options(inJustDecodeBounds = true)`); afbeeldingen groter dan `4096×4096` worden geweigerd of via `inSampleSize` veilig neergeschaald vóór volledige decodering.
- **Geen zware externe image-bibliotheek:** *(Keuze ontwerper)* we bouwen op de bestaande `OkHttpClient`, `kotlinx.serialization`, `BitmapFactory` en `LruCache` zodat de APK klein blijft en Android Auto + Compose exact dezelfde lokale bestanden en fallback-regels delen.
- **Korte HTTP-timeouts:** aparte `OkHttpClient`-instantie afgeleid van `sharedHttpClient` met korte timeouts (favicons: 2s connect / 2,5s call-timeout; track-artwork: 3s connect / 5s read / 6s call-timeout) en herkenbare `User-Agent` (`RADIOKNOP_AndroidAuto/<versie>`).

---

## 6. Privacybeleid (`PRIVACY.md`)

[PRIVACY.md](file:///home/niek/Ontwikkeling/radioknop-android-auto/PRIVACY.md) wordt bijgewerkt zodat het volledig transparant en Play Store-conform blijft:

- Onder **Local Storage on Your Device:** vermelden dat gedownloade zender-favicons en albumhoezen tijdelijk in de lokale app-cache op het apparaat worden opgeslagen (en verwijderd worden bij cache wissen of de-installeren).
- Onder **Network Connections:** vermelden dat de app over HTTPS verbinding maakt met:
  - Google (`www.google.com`) en eventueel DuckDuckGo (`icons.duckduckgo.com`) met alleen het openbare website-domein van een radiozender om de zender-favicon op te halen;
  - Apple (`itunes.apple.com`) en eventueel Deezer (`api.deezer.com`) met alleen de openbare artiest- en nummertitel uit de live stream om de bijbehorende albumhoes op te halen.
- Nadrukkelijk behouden dat er geen gebruikersaccounts, tracking, analytics, advertentie-ID's of locatiegegevens worden verzameld of verstuurd.

---

## 7. Architectuur en testbaarheid

De nieuwe functionaliteit sluit aan op de bestaande lagen in `nl.radioknop.auto`:

- **`domain` (puur Kotlin, 100% JVM-unit-testbaar):**
  - `FaviconHostNormalizer`: domein-extractie, validatie en SHA-256-hashing.
  - `TrackQueryParser`: opschonen, splitsen in `(artist, title)`, ruisfiltering en track-hashing.
  - `TrackArtworkMatcher`: scoren/valideren van iTunes- en Deezer-zoekresultaten tegen de gevraagde `(artist, title)`.
- **`data` / `artwork` (netwerk + schijfcache):**
  - `FaviconHostRegistry`: thread-safe allowlist `hostHash -> host`, gevoed door `StationRepository` en `RecentStationsStore`.
  - `StationFaviconRepository`: Google → DuckDuckGo, kwaliteitsdrempel, contrasttegel, 180d/24u-cache, 15 MB LRU, in-flight deduplicatie.
  - `TrackArtworkRepository`: iTunes → Deezer, match-validatie, max. 512×512 opslag, 50 MB / 7d LRU, in-memory negatieve cache.
- **`playback`:**
  - `ArtworkContentProvider`: uitgebreid voor `/favicon/<hostHash>` en `/track/<trackHash>` met strenge validatie en fallback op `KEY_LOGO`.
  - `BrowseTreeBuilder`: zender-favicon-URI's + `EXTRA_STATION_WEBSITE`.
  - `StopOnPauseForwardingPlayer` & `RadioknopMediaLibraryService`: koppeling tussen live track-titel, annuleerbare track-artwork-lookup en metadata-updates.
- **`ui`:**
  - `PlaybackUiState` + `MediaControllerPlaybackGateway`: `artworkUri` doorgeven vanuit `MediaMetadata`.
  - `RadioAppScreen`: zender-favicons in `StationRow` (met subtiele actieve status) en compacte cover in `NowPlayingBar`.

---

## 8. Ruimte voor de bouwer

De volgende implementatiedetails mag de bouwer zelf verstandig invullen tijdens het plannen en bouwen:

- Exacte packaging (bijv. een eigen `artwork`-package naast `data`/`playback` of opname in `data`/`playback`).
- Exacte visuele afwerking van de favicon-contrasttegel (marge tussen 10%–16%, subtiele hoekradius of tint binnen het Material 3-palet) en exacte positie van de subtiele speelindicator in `StationRow`.
- Exacte grootte van de in-memory `LruCache` (bijv. 4–8 MB) en of track-bestanden als PNG of JPEG (kwaliteit 90) worden opgeslagen.
- Precieze implementatie van de token-overeenkomst in `TrackArtworkMatcher` en het LRU-opruimmechanisme op schijf.
- Eventuele pre-warming van de paar recente zender-favicons in de achtergrond (mits niet-blokkerend en beperkt tot *Recent*, nooit alle 287 domeinen tegelijk).
