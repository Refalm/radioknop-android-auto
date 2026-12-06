# Station Favicons & Live Track Artwork Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add per-station favicons in all Android Auto and phone browse lists and live song album artwork in all playback previews (Android Auto Now Playing & dashboard card, Android media notification/lockscreen, and the phone's compact `NowPlayingBar`) with zero self-hosted images.

**Architecture:** Pure-Kotlin domain helpers normalize station website hosts, parse/filter live ICY/ID3/Vorbis track titles, and match iTunes/Deezer results. A dedicated `artwork` package implements bounded HTTPS-only fetching, safe bitmap decoding/contrast-card rendering, an allowlisted `FaviconHostRegistry`, and disk+memory LRU repositories (`StationFaviconRepository` and `TrackArtworkRepository`) shared between `ArtworkContentProvider` (for Android Auto & system previews via `content://` URIs) and Compose (for the phone UI). A lifecycle-safe `TrackArtworkCoordinator` bridges live stream metadata in `RadioknopMediaLibraryService` to `StopOnPauseForwardingPlayer` so stale covers never leak across station changes or stops.

**Tech Stack:** Kotlin (JVM 17), AndroidX Media3 (`MediaLibraryService`, `ForwardingPlayer`), Jetpack Compose (Material 3), OkHttp 5, `kotlinx.serialization.json` (`parseToJsonElement`), `kotlinx.coroutines`, JUnit 4 + Robolectric + `kotlinx-coroutines-test`. No new third-party dependencies.

**Spec:** [docs/superpowers/specs/2026-12-06-station-favicons-and-track-artwork-design.md](../specs/2026-12-06-station-favicons-and-track-artwork-design.md)

## Global Constraints

- Zero new Gradle dependencies (no Coil, Glide, or MockWebServer required; build on existing OkHttp, `kotlinx.serialization`, `BitmapFactory`, `LruCache`, and clean injectable interfaces).
- `minSdk = 26`, `targetSdk = 35`, JVM target 17; verify with `./gradlew testDebugUnitTest` and `./gradlew assembleDebug`.
- All artwork network requests and downloaded image URLs MUST be strictly `https://` (reject `http://` and HTTPS-to-HTTP redirects, even though `network_security_config.xml` allows cleartext for radio streams).
- HTTP response size caps: max `256 * 1024` bytes for JSON search responses, max `2 * 1024 * 1024` bytes for image downloads; reject images whose decoded bounds exceed `4096×4096` px before full pixel allocation.
- `ArtworkContentProvider` is `android:exported="true"`: strictly validate `/favicon/<32-hex>` and `/track/<32-hex>` (`^[0-9a-f]{32}$`), never fetch an unregistered favicon host (SSRF protection), and never perform network I/O from `/track/<hash>`.
- Android Auto `SA-1` compliance: all served artwork and UI indicators are strictly static (no animations).
- No separate full-screen Now Playing view on the phone; keep the compact `NowPlayingBar` with a `48.dp` rounded cover thumbnail.
- Positive favicon TTL = **180 days**, negative favicon TTL = **24 hours**, favicon disk cap = **15 MB** (`cacheDir/artwork/favicons/v1/`), track disk cap = **50 MB** / **7 days** (`cacheDir/artwork/tracks/v1/`), track negative cache = **200 entries** in memory.
- Positive favicon quality gate: `min(width, height) >= 32` px; render centered with ~14% margin onto a `256×256` `#F2F5F7` PNG card.
- All user-visible network/cache changes documented transparently in `PRIVACY.md`.

## Review Focus

1. **HTTPS-to-HTTP redirect or oversized/malicious image payload** — an external artwork host redirects to `http://`, streams >2 MB, or returns a >4096×4096 decompression bomb → must reject cleanly without OOM or cleartext fetch, falling back safely. *(Pinned in Task 2.)*
2. **Google 16×16 globe placeholder & dark transparent favicons** — Google returns HTTP 200 with a 16×16 globe for unknown domains, or a dark transparent logo disappears on dark Android Auto screens → <32×32 rejects and falls back to DuckDuckGo then `KEY_LOGO` + 24h negative cache; valid favicons render centered on a `256×256` `#F2F5F7` card. *(Pinned in Tasks 2 & 3.)*
3. **Stale track artwork race condition during fast zapping or ad breaks** — user switches stations, pauses/stops, enters connecting state, or stream emits an ad/empty title while an iTunes/Deezer lookup is in flight → in-flight lookup is cancelled and late results never overwrite the active station's favicon/artwork. *(Pinned in Task 6.)*
4. **SSRF, path traversal, or evicted cache file on exported `ArtworkContentProvider`** — external caller requests an unregistered favicon hash, a traversal path, or a track hash whose cache file was evicted → malformed paths throw `FileNotFoundException`, unregistered favicon hashes and missing track files trigger zero network I/O and safely return `KEY_LOGO`. *(Pinned in Task 5.)*
5. **Shared-host thundering herd & offline expired favicon resilience** — 20 `www.1.fm` rows request the same favicon concurrently, or a 181-day-old cached favicon is opened while offline → in-flight deduplication makes exactly 1 HTTP request, and an expired cached favicon remains served when refresh fails offline. *(Pinned in Task 3.)*

---

## File Structure

- **Create:**
  - `app/src/main/java/nl/radioknop/auto/domain/FaviconHostNormalizer.kt` — Pure Kotlin hostname extraction, validation, and 32-hex SHA-256 hashing.
  - `app/src/main/java/nl/radioknop/auto/domain/TrackArtworkQuery.kt` — Pure Kotlin `TrackQuery` parser, noise filter, cache hashing, and iTunes/Deezer JSON matching (`TrackArtworkMatcher`).
  - `app/src/main/java/nl/radioknop/auto/artwork/ArtworkHttpClient.kt` — `ArtworkHttpFetcher` interface + `OkHttpArtworkFetcher` (HTTPS-only, byte limits, timeouts, `User-Agent`).
  - `app/src/main/java/nl/radioknop/auto/artwork/ArtworkImageProcessor.kt` — Safe `BitmapFactory` decoding, `256×256` `#F2F5F7` favicon card renderer, max-`512×512` track resizer, atomic file writes, and disk LRU trimmer.
  - `app/src/main/java/nl/radioknop/auto/artwork/FaviconHostRegistry.kt` — Thread-safe `hostHash -> normalizedHost` allowlist populated from catalog/recent stations.
  - `app/src/main/java/nl/radioknop/auto/artwork/StationFaviconRepository.kt` — Favicon lookup (Google → DuckDuckGo), >=32px check, 180d/24h disk cache, 15 MB LRU, in-flight deduplication, memory `LruCache`.
  - `app/src/main/java/nl/radioknop/auto/artwork/TrackArtworkRepository.kt` — Track artwork lookup (iTunes → Deezer), match validation, 7d/50 MB disk LRU, 200-entry negative memory LRU, in-flight deduplication.
  - `app/src/main/java/nl/radioknop/auto/playback/TrackArtworkCoordinator.kt` — Lifecycle-safe lookup coordinator bound to `serviceScope` with race/cancellation guards.
  - `app/src/main/java/nl/radioknop/auto/ui/ArtworkBitmapLoader.kt` — Compose helpers loading station favicons and `content://` preview covers asynchronously on `Dispatchers.IO`.
- **Modify:**
  - `app/src/main/java/nl/radioknop/auto/playback/ArtworkContentProvider.kt`
  - `app/src/main/java/nl/radioknop/auto/playback/BrowseTreeBuilder.kt`
  - `app/src/main/java/nl/radioknop/auto/playback/LiveRadioPlayer.kt`
  - `app/src/main/java/nl/radioknop/auto/playback/RadioknopMediaLibraryService.kt`
  - `app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt`
  - `app/src/main/java/nl/radioknop/auto/ui/MainViewModel.kt`
  - `app/src/main/java/nl/radioknop/auto/ui/RadioAppScreen.kt`
  - `app/src/main/java/nl/radioknop/auto/MainActivity.kt`
  - `PRIVACY.md`

---

### Task 1: Domain Host Normalization & Track Artwork Query/Matcher

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/domain/FaviconHostNormalizer.kt`
- Create: `app/src/main/java/nl/radioknop/auto/domain/TrackArtworkQuery.kt`
- Test: `app/src/test/java/nl/radioknop/auto/domain/FaviconHostNormalizerTest.kt`
- Test: `app/src/test/java/nl/radioknop/auto/domain/TrackArtworkQueryTest.kt`

**Interfaces:**

- Consumes: `kotlinx.serialization.json.Json` (existing dependency), standard `java.net.URI` and `java.security.MessageDigest`.
- Produces:
  - `data class NormalizedHost(val host: String, val hash: String)`
  - `object FaviconHostNormalizer { fun normalize(rawWebsite: String?): NormalizedHost?; fun hashForHost(normalizedHost: String): String; fun isValidHash(candidate: String): Boolean }`
  - `data class TrackQuery(val artist: String, val title: String, val searchTerm: String, val cacheHash: String)`
  - `object TrackQueryParser { fun parse(rawTitle: String?, stationName: String? = null): TrackQuery? }`
  - `object TrackArtworkMatcher { fun findItunesArtworkUrl(rawJson: String, query: TrackQuery): String?; fun findDeezerArtworkUrl(rawJson: String, query: TrackQuery): String? }`

- [ ] **Step 1: Write failing unit tests for `FaviconHostNormalizer` and `TrackArtworkQuery`**

Create `app/src/test/java/nl/radioknop/auto/domain/FaviconHostNormalizerTest.kt`:

```kotlin
package nl.radioknop.auto.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaviconHostNormalizerTest {

    @Test
    fun normalizesValidWebsitesWithOrWithoutSchemeAndProduces32HexHash() {
        val withHttps = FaviconHostNormalizer.normalize("https://WWW.1.FM/station/ambient?ref=1")
        val withoutScheme = FaviconHostNormalizer.normalize("www.1.fm/other")
        assertNotNull(withHttps)
        assertEquals("www.1.fm", withHttps!!.host)
        assertEquals(withHttps.hash, withoutScheme?.hash)
        assertTrue(FaviconHostNormalizer.isValidHash(withHttps.hash))
        assertEquals(32, withHttps.hash.length)
    }

    @Test
    fun rejectsBlankLocalhostIpLiteralsAndInvalidHosts() {
        val invalid = listOf(
            null, "", "   ", "not-a-domain", "http://localhost/radio",
            "https://127.0.0.1/stream", "https://192.168.1.10", "https://[::1]/",
            "https://user@pass:bad host/", "javascript:alert(1)"
        )
        for (input in invalid) {
            assertNull("Expected null for '$input'", FaviconHostNormalizer.normalize(input))
        }
        assertFalse(FaviconHostNormalizer.isValidHash("not-hex"))
        assertFalse(FaviconHostNormalizer.isValidHash("a".repeat(31)))
        assertFalse(FaviconHostNormalizer.isValidHash("A".repeat(32)))
    }
}
```

Create `app/src/test/java/nl/radioknop/auto/domain/TrackArtworkQueryTest.kt`:

```kotlin
package nl.radioknop.auto.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrackArtworkQueryTest {

    @Test
    fun parsesArtistAndTitleAcrossCommonSeparatorsAndCleansSuffixes() {
        val q1 = TrackQueryParser.parse("Queen - Bohemian Rhapsody (Radio Edit)", "NPO Radio 2")
        val q2 = TrackQueryParser.parse("queen – Bohemian Rhapsody [Live]", "NPO Radio 2")
        assertNotNull(q1)
        assertEquals("Queen", q1!!.artist)
        assertEquals("Bohemian Rhapsody", q1.title)
        assertEquals("Queen Bohemian Rhapsody", q1.searchTerm)
        assertEquals(q1.cacheHash, q2?.cacheHash)
        assertEquals(32, q1.cacheHash.length)
    }

    @Test
    fun rejectsNonTrackMetadataNoiseUrlsAndStationNames() {
        val rejected = listOf(
            null, "", "   ", "Just A Single Phrase",
            "NPO Radio 1 - Nieuws", "Verkeer - A1 file", "Reclame - Koop nu",
            "Commercial - Promo", "Station ID - Jingle", "Unknown - Onbekend",
            "NPO Radio 2 - NPO Radio 2", "Visit https://www.1.fm - Chill",
            "www.radioknop.nl - Listen live", "A - B"
        )
        for (raw in rejected) {
            assertNull("Expected null for '$raw'", TrackQueryParser.parse(raw, "NPO Radio 2"))
        }
    }

    @Test
    fun matchesItunesResultUpscalesTo512AndRejectsNonHttpsOrMismatch() {
        val query = TrackQueryParser.parse("Queen - Bohemian Rhapsody")!!
        val json = """
            {
              "resultCount": 2,
              "results": [
                {
                  "artistName": "Totally Different Band",
                  "trackName": "Unrelated Song",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/wrong/100x100bb.jpg"
                },
                {
                  "artistName": "Queen",
                  "trackName": "Bohemian Rhapsody (Remastered 2011)",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/right/100x100bb.jpg"
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/right/512x512bb.jpg",
            TrackArtworkMatcher.findItunesArtworkUrl(json, query)
        )

        val httpOnly = """{"results":[{"artistName":"Queen","trackName":"Bohemian Rhapsody","artworkUrl100":"http://insecure.example/100x100bb.jpg"}]}"""
        assertNull(TrackArtworkMatcher.findItunesArtworkUrl(httpOnly, query))
    }

    @Test
    fun matchesDeezerResultPrefersCoverBigAndFallsBackToMedium() {
        val query = TrackQueryParser.parse("Daft Punk - Get Lucky")!!
        val json = """
            {
              "data": [
                {
                  "title": "Get Lucky (feat. Pharrell Williams)",
                  "artist": { "name": "Daft Punk" },
                  "album": {
                    "cover_big": "https://e-cdns-images.dzcdn.net/images/cover/abc/500x500.jpg",
                    "cover_medium": "https://e-cdns-images.dzcdn.net/images/cover/abc/250x250.jpg"
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://e-cdns-images.dzcdn.net/images/cover/abc/500x500.jpg",
            TrackArtworkMatcher.findDeezerArtworkUrl(json, query)
        )
    }
}
```

- [ ] **Step 2: Run unit tests to verify they fail**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.domain.FaviconHostNormalizerTest" --tests "nl.radioknop.auto.domain.TrackArtworkQueryTest"`
Expected: FAIL with unresolved references (`FaviconHostNormalizer`, `TrackQueryParser`, `TrackArtworkMatcher`).

- [ ] **Step 3: Implement `FaviconHostNormalizer.kt` and `TrackArtworkQuery.kt`**

In `app/src/main/java/nl/radioknop/auto/domain/FaviconHostNormalizer.kt`:

- Parse `rawWebsite` (prepend `https://` when no `://` is present; reject non-http/https schemes such as `javascript:`).
- Extract `URI.host?.lowercase(Locale.ROOT)?.trimEnd('.')`, reject blank, `localhost`, IPv4/IPv6 literals, hosts without a dot, or characters outside `[a-z0-9.-]`.
- `hashForHost` computes lowercase SHA-256 and takes the first 32 hex chars (`digest.take(16)` formatted `%02x`). `isValidHash` validates `^[0-9a-f]{32}$`.

In `app/src/main/java/nl/radioknop/auto/domain/TrackArtworkQuery.kt`:

- `TrackQueryParser.parse(rawTitle, stationName)`: split on first `" - "`, `" – "`, `" — "`, or `" | "`; reject if either side has fewer than 2 alphanumeric chars, matches `stationName` (case-insensitive), contains URL/email markers (`http://`, `https://`, `www.`, `@`), or contains blocked non-track words (`reclame`, `commercial`, `advertentie`, `nieuws`, `news`, `verkeer`, `traffic`, `weerbericht`, `jingle`, `station id`, `unknown`, `onbekend`) as whole words.
- Strip trailing parenthesized/bracketed radio tags (e.g., `(Radio Edit)`, `[Live]`, `(Remix)`, `(Explicit)`, `(Remastered...)`) from the title, normalize whitespace, and compute `cacheHash = SHA-256("${normalizeKey(artist)}|${normalizeKey(title)}")` (first 32 lowercase hex chars).
- `TrackArtworkMatcher`: parse JSON with `Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(...)` (no `@Serializable` DTOs needed). Require both `artist` and `title` to pass normalized token overlap (at least half of query tokens ≥2 chars present in candidate, with minimum 1 matching token per field), strictly require `https://` URLs, and replace `\d+x\d+bb` with `512x512bb` for iTunes.

- [ ] **Step 4: Run unit tests to verify they pass**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.domain.FaviconHostNormalizerTest" --tests "nl.radioknop.auto.domain.TrackArtworkQueryTest"`
Expected: PASS (all tests green).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/domain/FaviconHostNormalizer.kt \
        app/src/main/java/nl/radioknop/auto/domain/TrackArtworkQuery.kt \
        app/src/test/java/nl/radioknop/auto/domain/FaviconHostNormalizerTest.kt \
        app/src/test/java/nl/radioknop/auto/domain/TrackArtworkQueryTest.kt
git commit -m "feat(artwork): add favicon host normalizer and track query matcher"
```

---

### Task 2: Bounded HTTPS Fetcher, Safe Image Processor & Favicon Host Registry

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/artwork/ArtworkHttpClient.kt`
- Create: `app/src/main/java/nl/radioknop/auto/artwork/ArtworkImageProcessor.kt`
- Create: `app/src/main/java/nl/radioknop/auto/artwork/FaviconHostRegistry.kt`
- Test: `app/src/test/java/nl/radioknop/auto/artwork/ArtworkInfrastructureTest.kt`

**Interfaces:**

- Consumes: `FaviconHostNormalizer`, `NormalizedHost`, `Station`, `StationCatalog` from `nl.radioknop.auto.domain`; `OkHttpClient`.
- Produces:
  - `interface ArtworkHttpFetcher { suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? }`
  - `class OkHttpArtworkFetcher(baseClient: OkHttpClient, userAgent: String) : ArtworkHttpFetcher`
  - `object ArtworkImageProcessor { const val FAVICON_MIN_DIM_PX = 32; const val FAVICON_CARD_SIZE_PX = 256; const val TRACK_MAX_DIM_PX = 512; const val MAX_DECODE_DIM_PX = 4096; fun decodeAndRenderFaviconCard(bytes: ByteArray): ByteArray?; fun decodeAndResizeTrackArtwork(bytes: ByteArray): ByteArray?; fun writeAtomically(target: File, bytes: ByteArray); fun enforceDiskLru(dir: File, maxBytes: Long, maxAgeMs: Long?, nowMs: Long) }`
  - `class FaviconHostRegistry { fun registerStations(stations: Iterable<Station>); fun hostForHash(hostHash: String): String?; fun normalizedHostFor(website: String?): NormalizedHost? }`

- [ ] **Step 1: Write failing tests covering HTTPS/redirect guard, size caps, image decode safety, contrast card, LRU eviction, and host allowlist**

Create `app/src/test/java/nl/radioknop/auto/artwork/ArtworkInfrastructureTest.kt`:

```kotlin
package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.test.runTest
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.Station
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArtworkInfrastructureTest {

    @Test
    fun rejectsNonHttpsUrlsHttpsToHttpRedirectsAndOversizedBodies() = runTest {
        val redirectingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.toString()) {
                    "https://example.com/downgrade" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "http://insecure.example.com/icon.png")
                        .body(ByteArray(0).toResponseBody())
                        .build()
                    "https://example.com/huge" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(1024).toResponseBody())
                        .build()
                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(byteArrayOf(1, 2, 3).toResponseBody())
                        .build()
                }
            }
            .build()

        val fetcher = OkHttpArtworkFetcher(redirectingClient, "RADIOKNOP_Test/1.0")
        assertNull(fetcher.fetchBytes("http://example.com/icon.png", maxBytes = 1024, callTimeoutMs = 2_000))
        assertNull(fetcher.fetchBytes("https://example.com/downgrade", maxBytes = 1024, callTimeoutMs = 2_000))
        assertNull(fetcher.fetchBytes("https://example.com/huge", maxBytes = 512, callTimeoutMs = 2_000))
        assertEquals(3, fetcher.fetchBytes("https://example.com/ok", maxBytes = 512, callTimeoutMs = 2_000)?.size)
    }

    @Test
    fun faviconProcessorRejectsTinyIconsAndRendersDarkLogoOnLightNeutral256Card() {
        val tinyPng = encodeSolidPng(16, 16, Color.BLACK)
        assertNull(ArtworkImageProcessor.decodeAndRenderFaviconCard(tinyPng))

        val darkLogoPng = encodeSolidPng(64, 64, Color.BLACK)
        val rendered = ArtworkImageProcessor.decodeAndRenderFaviconCard(darkLogoPng)
        assertNotNull(rendered)

        val decoded = BitmapFactory.decodeByteArray(rendered!!, 0, rendered.size)
        assertEquals(256, decoded.width)
        assertEquals(256, decoded.height)
        // Corner pixel is the neutral card background #F2F5F7, center pixel is the dark logo
        assertEquals(Color.parseColor("#F2F5F7"), decoded.getPixel(2, 2))
        assertEquals(Color.BLACK, decoded.getPixel(128, 128))
    }

    @Test
    fun trackProcessorRejectsDecompressionBombBoundsAndDownscalesLargeCoversTo512() {
        val largePng = encodeSolidPng(1024, 1024, Color.BLUE)
        val resized = ArtworkImageProcessor.decodeAndResizeTrackArtwork(largePng)
        assertNotNull(resized)
        val decoded = BitmapFactory.decodeByteArray(resized!!, 0, resized.size)
        assertTrue(decoded.width <= 512 && decoded.height <= 512)
        assertTrue(decoded.width >= 256)

        // Synthetic 5000x5000 PNG IHDR header (fails bounds check before allocating pixels)
        assertNull(ArtworkImageProcessor.decodeAndResizeTrackArtwork(syntheticPngHeader(5000, 5000)))
    }

    @Test
    fun diskLruEvictsExpiredAndOldestFilesAboveCap() {
        val dir = Files.createTempDirectory("artwork_lru").toFile()
        try {
            val expired = File(dir, "a.png").apply { writeBytes(ByteArray(100)); setLastModified(1_000L) }
            val oldest = File(dir, "b.png").apply { writeBytes(ByteArray(600)); setLastModified(9_000L) }
            val newest = File(dir, "c.png").apply { writeBytes(ByteArray(600)); setLastModified(10_000L) }

            ArtworkImageProcessor.enforceDiskLru(dir, maxBytes = 700L, maxAgeMs = 5_000L, nowMs = 11_000L)

            assertFalse(expired.exists())
            assertFalse(oldest.exists())
            assertTrue(newest.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun hostRegistryOnlyExposesRegisteredCatalogHosts() {
        val registry = FaviconHostRegistry()
        val station = Station("id1", "1.FM", "", "https://s.1.fm/a", "https://www.1.fm/chill", "ambient")
        registry.registerStations(listOf(station))

        val expectedHash = FaviconHostNormalizer.hashForHost("www.1.fm")
        assertEquals("www.1.fm", registry.hostForHash(expectedHash))
        assertNull(registry.hostForHash(FaviconHostNormalizer.hashForHost("evil.example.com")))
    }

    private fun encodeSolidPng(width: Int, height: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    private fun syntheticPngHeader(width: Int, height: Int): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        (width shr 24).toByte(), (width shr 16).toByte(), (width shr 8).toByte(), width.toByte(),
        (height shr 24).toByte(), (height shr 16).toByte(), (height shr 8).toByte(), height.toByte(),
        8, 6, 0, 0, 0, 0, 0, 0, 0
    )
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.artwork.ArtworkInfrastructureTest"`
Expected: FAIL with unresolved references.

- [ ] **Step 3: Implement `ArtworkHttpClient.kt`, `ArtworkImageProcessor.kt`, and `FaviconHostRegistry.kt`**

- `OkHttpArtworkFetcher`: derive from `baseClient.newBuilder().followRedirects(true).followSslRedirects(false)` (rejects HTTPS→HTTP downgrade automatically!) and verify `url.startsWith("https://")` and `response.request.url.scheme == "https"`. Stream response body in chunks, aborting and returning `null` as soon as bytes exceed `maxBytes`. Apply `callTimeout(callTimeoutMs, MILLISECONDS)` and `User-Agent` header.
- `ArtworkImageProcessor`:
  - Check bounds first (`BitmapFactory.Options().apply { inJustDecodeBounds = true }`). Reject if `outWidth <= 0 || outHeight <= 0 || outWidth > 4096 || outHeight > 4096`.
  - `decodeAndRenderFaviconCard`: reject if `min(outWidth, outHeight) < 32`. Decode (with `inSampleSize` if >512), render centered with ~14% margin (fit inside `184×184` centered on `256×256`, preserving aspect ratio) onto `Color.parseColor("#F2F5F7")`, encode as PNG.
  - `decodeAndResizeTrackArtwork`: decode with `inSampleSize` so decoded size is close to `512`, scale down preserving aspect ratio if `max(width, height) > 512`, encode as **JPEG (quality 90)**.
  - `writeAtomically`: write to sibling `.tmp` file with unique counter, flush, rename/copy+delete.
  - `enforceDiskLru`: skip `.tmp` files; delete files older than `maxAgeMs` (if non-null), then sort remaining by `lastModified()` ascending and delete until total size `<= maxBytes`.
- `FaviconHostRegistry`: `ConcurrentHashMap<String, String>` mapping `hostHash -> normalizedHost`.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.artwork.ArtworkInfrastructureTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/artwork/ArtworkHttpClient.kt \
        app/src/main/java/nl/radioknop/auto/artwork/ArtworkImageProcessor.kt \
        app/src/main/java/nl/radioknop/auto/artwork/FaviconHostRegistry.kt \
        app/src/test/java/nl/radioknop/auto/artwork/ArtworkInfrastructureTest.kt
git commit -m "feat(artwork): add HTTPS fetcher, safe image processor, and host allowlist"
```

---

### Task 3: `StationFaviconRepository` (Google → DuckDuckGo, 180d/24h Cache, Deduplication)

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/artwork/StationFaviconRepository.kt`
- Test: `app/src/test/java/nl/radioknop/auto/artwork/StationFaviconRepositoryTest.kt`

**Interfaces:**

- Consumes: `ArtworkHttpFetcher`, `ArtworkImageProcessor`, `FaviconHostRegistry`, `FaviconHostNormalizer`.
- Produces:
  - `class StationFaviconRepository(cacheDir: File, registry: FaviconHostRegistry, fetcher: ArtworkHttpFetcher, clockMillis: () -> Long = System::currentTimeMillis, ioDispatcher: CoroutineDispatcher = Dispatchers.IO)`
  - `fun cachedFileIfFreshOrUsable(hostHash: String): File?`
  - `fun getMemoryBitmap(hostHash: String): Bitmap?`
  - `suspend fun resolveFaviconFile(hostHash: String, timeoutMs: Long = 2_500L): File?`
  - `suspend fun loadFaviconBitmap(website: String): Bitmap?`
  - `fun resolveFaviconFileBlocking(hostHash: String, timeoutMs: Long = 2_500L): File?` (for `ArtworkContentProvider.openFile` binder thread)

- [ ] **Step 1: Write failing tests for fallback chain, 180d/24h TTLs, offline expired retention, and shared-host deduplication**

Create `app/src/test/java/nl/radioknop/auto/artwork/StationFaviconRepositoryTest.kt`:

```kotlin
package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.Station
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StationFaviconRepositoryTest {

    @Test
    fun fallsBackFromGoogle16x16GlobeToDuckDuckGoAndCachesFor180Days() = runTest {
        val dir = Files.createTempDirectory("fav_repo_1").toFile()
        try {
            var now = 1_000_000L
            val calls = mutableListOf<String>()
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    calls.add(url)
                    return when {
                        url.contains("google.com") -> encodePng(16, 16, Color.GRAY)
                        url.contains("duckduckgo.com") -> encodePng(64, 64, Color.RED)
                        else -> null
                    }
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://www.1.fm", "g")))
            }
            val repo = StationFaviconRepository(dir, registry, fetcher, clockMillis = { now })
            val hash = FaviconHostNormalizer.hashForHost("www.1.fm")

            val file1 = repo.resolveFaviconFile(hash)
            assertNotNull(file1)
            assertTrue(file1!!.exists())
            assertEquals(2, calls.size)

            // 179 days later: served directly from cache with zero new network calls
            now += 179L * 24 * 60 * 60 * 1000
            val file2 = repo.resolveFaviconFile(hash)
            assertEquals(file1.absolutePath, file2?.absolutePath)
            assertEquals(2, calls.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun negativeCacheSuppressesRetriesFor24HoursAndExpiredCacheSurvivesOffline() = runTest {
        val dir = Files.createTempDirectory("fav_repo_2").toFile()
        try {
            var now = 10_000_000L
            var online = true
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    if (!online) return null
                    return if (url.contains("good.nl")) encodePng(64, 64, Color.BLUE) else encodePng(16, 16, Color.GRAY)
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(
                    listOf(
                        Station("1", "Bad", "", "https://s/1", "https://bad.nl", "g"),
                        Station("2", "Good", "", "https://s/2", "https://good.nl", "g")
                    )
                )
            }
            val repo = StationFaviconRepository(dir, registry, fetcher, clockMillis = { now })
            val badHash = FaviconHostNormalizer.hashForHost("bad.nl")
            val goodHash = FaviconHostNormalizer.hashForHost("good.nl")

            assertNull(repo.resolveFaviconFile(badHash))
            val afterFirstFail = fetchCount.get()
            assertEquals(2, afterFirstFail)

            // 12h later: negative cache prevents retry
            now += 12L * 60 * 60 * 1000
            assertNull(repo.resolveFaviconFile(badHash))
            assertEquals(afterFirstFail, fetchCount.get())

            // Cache good.nl, then advance 181 days offline -> still returns existing cached file
            assertNotNull(repo.resolveFaviconFile(goodHash))
            online = false
            now += 181L * 24 * 60 * 60 * 1000
            val staleOffline = repo.resolveFaviconFile(goodHash)
            assertNotNull("Expected stale cached file to remain usable offline", staleOffline)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deduplicatesConcurrentRequestsForSameSharedHost() = runTest {
        val dir = Files.createTempDirectory("fav_repo_3").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray {
                    fetchCount.incrementAndGet()
                    delay(100)
                    return encodePng(64, 64, Color.GREEN)
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "1.FM", "", "https://s/1", "https://www.1.fm", "g")))
            }
            val repo = StationFaviconRepository(dir, registry, fetcher, ioDispatcher = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher)
            val hash = FaviconHostNormalizer.hashForHost("www.1.fm")

            val results = (1..20).map { async { repo.resolveFaviconFile(hash) } }.awaitAll()
            assertTrue(results.all { it != null && it.exists() })
            assertEquals("Expected single HTTP fetch across 20 concurrent requests", 1, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun encodePng(w: Int, h: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.artwork.StationFaviconRepositoryTest"`
Expected: FAIL with unresolved `StationFaviconRepository`.

- [ ] **Step 3: Implement `StationFaviconRepository.kt`**

- Directory: `File(cacheDir, "artwork/favicons/v1")`, positive file `<hostHash>.png`, negative marker `<hostHash>.miss` (stores epoch ms or uses file mtime vs `clockMillis()`).
- Constants: `POSITIVE_TTL_MS = 180L * 24 * 60 * 60 * 1000`, `NEGATIVE_TTL_MS = 24L * 60 * 60 * 1000`, `MAX_DISK_BYTES = 15L * 1024 * 1024`, `MAX_IMAGE_BYTES = 2 * 1024 * 1024`.
- Reject invalid `hostHash` or unregistered hosts (`registry.hostForHash(hostHash) == null`) immediately without network I/O (only serve an already-existing valid file if present on disk? No — unregistered hashes return `null` immediately unless already valid, and never trigger network I/O!).
- In-flight deduplication via `ConcurrentHashMap<String, CompletableDeferred<File?>>` so all concurrent callers for the same `hostHash` await the single running fetch.
- Try Google (`https://www.google.com/s2/favicons?domain=<urlEncodedHost>&sz=128`), then DuckDuckGo (`https://icons.duckduckgo.com/ip3/<urlEncodedHost>.ico`) within the remaining timeout budget; pass bytes through `ArtworkImageProcessor.decodeAndRenderFaviconCard`; on success write atomically, set `lastModified(clockMillis())`, delete any `.miss` file, and run `ArtworkImageProcessor.enforceDiskLru(dir, MAX_DISK_BYTES, maxAgeMs = null, nowMs = clockMillis())`. On failure: if a stale `.png` already exists on disk, return it (offline resilience!); otherwise write `.miss` marker and return `null`.
- Memory cache: `LruCache<String, Bitmap>` (e.g. 6 MB cap sized by `bitmap.allocationByteCount / 1024`).

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.artwork.StationFaviconRepositoryTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/artwork/StationFaviconRepository.kt \
        app/src/test/java/nl/radioknop/auto/artwork/StationFaviconRepositoryTest.kt
git commit -m "feat(artwork): add StationFaviconRepository with 180d cache and deduplication"
```

---

### Task 4: `TrackArtworkRepository` (iTunes → Deezer, 512px Storage, 7d/50MB Cache)

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/artwork/TrackArtworkRepository.kt`
- Test: `app/src/test/java/nl/radioknop/auto/artwork/TrackArtworkRepositoryTest.kt`

**Interfaces:**

- Consumes: `TrackQuery`, `TrackQueryParser`, `TrackArtworkMatcher`, `ArtworkHttpFetcher`, `ArtworkImageProcessor`.
- Produces:
  - `class TrackArtworkRepository(cacheDir: File, fetcher: ArtworkHttpFetcher, clockMillis: () -> Long = System::currentTimeMillis, ioDispatcher: CoroutineDispatcher = Dispatchers.IO)`
  - `suspend fun resolveTrackArtworkHash(rawTitle: String?, stationName: String?): String?` (downloads & persists `cacheDir/artwork/tracks/v1/<trackHash>.jpg`, returns `trackHash` on success or `null`)
  - `fun getCachedTrackFile(trackHash: String): File?` (disk-only lookup for `ArtworkContentProvider`, validates `FaviconHostNormalizer.isValidHash(trackHash)`)

- [ ] **Step 1: Write failing tests for iTunes → Deezer fallback, disk caching, and 200-entry in-memory negative cache**

Create `app/src/test/java/nl/radioknop/auto/artwork/TrackArtworkRepositoryTest.kt`:

```kotlin
package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrackArtworkRepositoryTest {

    @Test
    fun fallsBackFromItunesMissToDeezerDownloadsCoverAndCachesOnDisk() = runTest {
        val dir = Files.createTempDirectory("track_repo_1").toFile()
        try {
            val urls = mutableListOf<String>()
            val coverBytes = encodePng(600, 600, Color.MAGENTA)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    urls.add(url)
                    return when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"resultCount":0,"results":[]}""".toByteArray()
                        url.startsWith("https://api.deezer.com/search") ->
                            """{"data":[{"title":"Get Lucky","artist":{"name":"Daft Punk"},"album":{"cover_big":"https://cdn.deezer.test/cover.jpg"}}]}""".toByteArray()
                        url == "https://cdn.deezer.test/cover.jpg" -> coverBytes
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)

            val hash1 = repo.resolveTrackArtworkHash("Daft Punk - Get Lucky", "NPO Radio 2")
            assertNotNull(hash1)
            val file = repo.getCachedTrackFile(hash1!!)
            assertNotNull(file)
            assertTrue(file!!.exists())
            assertEquals(3, urls.size)

            // Second lookup hits disk cache with zero network calls
            val hash2 = repo.resolveTrackArtworkHash("Daft Punk - Get Lucky", "NPO Radio 2")
            assertEquals(hash1, hash2)
            assertEquals(3, urls.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remembersNegativeMatchesInMemoryAndSkipsNoiseWithoutNetworkCalls() = runTest {
        val dir = Files.createTempDirectory("track_repo_2").toFile()
        try {
            var networkCalls = 0
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray {
                    networkCalls++
                    return """{"results":[],"data":[]}""".toByteArray()
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)

            assertNull(repo.resolveTrackArtworkHash("NPO Radio 1 - Nieuws", "NPO Radio 1"))
            assertEquals(0, networkCalls)

            assertNull(repo.resolveTrackArtworkHash("Obscure Artist - Unknown Track", "Test"))
            assertEquals(2, networkCalls) // iTunes + Deezer

            // Repeated miss hits in-memory negative LRU
            assertNull(repo.resolveTrackArtworkHash("Obscure Artist - Unknown Track", "Test"))
            assertEquals(2, networkCalls)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun encodePng(w: Int, h: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.artwork.TrackArtworkRepositoryTest"`
Expected: FAIL with unresolved `TrackArtworkRepository`.

- [ ] **Step 3: Implement `TrackArtworkRepository.kt`**

- Directory: `File(cacheDir, "artwork/tracks/v1")`, file `<trackHash>.jpg`.
- Constants: `MAX_JSON_BYTES = 256 * 1024`, `MAX_IMAGE_BYTES = 2 * 1024 * 1024`, `MAX_DISK_BYTES = 50L * 1024 * 1024`, `MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000`, `NEGATIVE_CACHE_SIZE = 200`, `CALL_TIMEOUT_MS = 6_000L`.
- Parse with `TrackQueryParser.parse(rawTitle, stationName)`; if `null`, return `null` immediately.
- Check disk cache (and not older than 7 days) → touch `lastModified(clockMillis())` and return `query.cacheHash`.
- Check synchronized in-memory 200-entry `LinkedHashMap` (access-order LRU) of negative `cacheHash`es → return `null`.
- Deduplicate concurrent lookups per `query.cacheHash`.
- Query iTunes (`https://itunes.apple.com/search?term=<encoded>&media=music&entity=song&limit=5`), validate with `TrackArtworkMatcher.findItunesArtworkUrl`; if `null`, query Deezer (`https://api.deezer.com/search?q=<encoded>&limit=5`), validate with `TrackArtworkMatcher.findDeezerArtworkUrl`.
- Download image bytes (`MAX_IMAGE_BYTES`), resize via `ArtworkImageProcessor.decodeAndResizeTrackArtwork`, write atomically to `<trackHash>.jpg`, run `enforceDiskLru(dir, MAX_DISK_BYTES, MAX_AGE_MS, clockMillis())`, return `query.cacheHash`. If no match or download fails, insert into negative LRU and return `null`.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.artwork.TrackArtworkRepositoryTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/artwork/TrackArtworkRepository.kt \
        app/src/test/java/nl/radioknop/auto/artwork/TrackArtworkRepositoryTest.kt
git commit -m "feat(artwork): add TrackArtworkRepository with iTunes and Deezer lookup"
```

---

### Task 5: `ArtworkContentProvider` & `BrowseTreeBuilder` Integration

**Files:**

- Modify: `app/src/main/java/nl/radioknop/auto/playback/ArtworkContentProvider.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/BrowseTreeBuilder.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt`
- Modify: `app/src/test/java/nl/radioknop/auto/playback/ArtworkContentProviderTest.kt`
- Modify: `app/src/test/java/nl/radioknop/auto/playback/BrowseTreeBuilderTest.kt`

**Interfaces:**

- Consumes: `FaviconHostNormalizer`, `FaviconHostRegistry`, `StationFaviconRepository`, `TrackArtworkRepository`.
- Produces:
  - `ArtworkContentProvider.uriForFavicon(authority: String, hostHash: String): Uri` → `content://<authority>/favicon/<hostHash>`
  - `ArtworkContentProvider.uriForTrack(authority: String, trackHash: String): Uri` → `content://<authority>/track/<trackHash>`
  - `BrowseTreeBuilder.EXTRA_STATION_WEBSITE = "nl.radioknop.auto.EXTRA_STATION_WEBSITE"`
  - `AppContainer.faviconHostRegistry`, `AppContainer.stationFaviconRepository`, `AppContainer.trackArtworkRepository`

- [ ] **Step 1: Add failing tests in `ArtworkContentProviderTest.kt` and `BrowseTreeBuilderTest.kt`**

Add to `ArtworkContentProviderTest.kt`:

- `servesCachedFaviconAndTrackArtworkAndFallsBackToLogoWithoutNetworkForUnknownOrEvictedHashes`:
  - `getType` returns `"image/png"` for `/favicon/<validHash>` and `"image/jpeg"` when `cacheDir/artwork/tracks/v1/<validHash>.jpg` exists (or `"image/png"` when falling back to `KEY_LOGO`).
  - When `cacheDir/artwork/tracks/v1/<hash>.jpg` exists, `openFile` returns its exact bytes.
  - When `/track/<otherValidHexHash>` does NOT exist on disk (evicted), `openFile` returns the fallback `KEY_LOGO` PNG bytes (no exception, zero network calls).
  - When `/favicon/<unregisteredValidHexHash>` is requested, `openFile` returns the fallback `KEY_LOGO` PNG bytes without triggering any network fetch.
  - When `/favicon/not-a-hash`, `/track/../logo`, or `/favicon/a/b` is requested, `openFile` throws `FileNotFoundException`.
  - When `mode != "r"` (e.g. `"w"`), `openFile` throws `FileNotFoundException`.

Add to `BrowseTreeBuilderTest.kt`:

- `playableStationItemUsesFaviconUriWhenWebsiteValidAndFallsBackToLogoOtherwise`:
  - Station with `website = "https://nporadio1.nl"` gets `artworkUri == ArtworkContentProvider.uriForFavicon(authority, FaviconHostNormalizer.hashForHost("nporadio1.nl"))` and `extras.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE) == "https://nporadio1.nl"`.
  - Station with blank or invalid `website = ""` gets `artworkUri == ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_LOGO)`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.ArtworkContentProviderTest" --tests "nl.radioknop.auto.playback.BrowseTreeBuilderTest"`
Expected: FAIL with unresolved `uriForFavicon`, `uriForTrack`, `EXTRA_STATION_WEBSITE`.

- [ ] **Step 3: Wire repositories into `AppContainer` and update `ArtworkContentProvider` & `BrowseTreeBuilder`**

- In `RadioknopApplication.kt` (`AppContainer`): instantiate `artworkFetcher = OkHttpArtworkFetcher(sharedHttpClient, "RADIOKNOP_AndroidAuto/${BuildConfig.VERSION_NAME}")`, `faviconHostRegistry`, `stationFaviconRepository`, and `trackArtworkRepository`.
- In `ArtworkContentProvider.kt`:
  - Add `const val MIME_JPEG = "image/jpeg"`.
  - Parse 1-segment static keys as before (`v2` cache).
  - Parse 2-segment `favicon/<hash>` and `track/<hash>` where `FaviconHostNormalizer.isValidHash(hash)` is true (otherwise throw `FileNotFoundException`).
  - For `track/<hash>`: check `container?.trackArtworkRepository?.getCachedTrackFile(hash)` (falling back to checking `File(ctx.cacheDir, "artwork/tracks/v1/$hash.jpg")` directly); if file exists and `length() > 0`, `getType` returns `MIME_JPEG` and `openFile` returns read-only `ParcelFileDescriptor`; otherwise `getType` returns `MIME_PNG` and `openFile` serves rendered `KEY_LOGO` PNG.
  - For `favicon/<hash>`: `getType` returns `MIME_PNG`; if `container` is available, `openFile` calls `stationFaviconRepository.resolveFaviconFileBlocking(hash, timeoutMs = 2_500L)` and returns it if non-null, otherwise serves rendered `KEY_LOGO` PNG.
  - Update `cleanupLegacyCacheLocked` to preserve `CACHE_VERSION`, `"favicons"`, and `"tracks"` subdirectories!
- In `BrowseTreeBuilder.kt`:
  - Add `EXTRA_STATION_WEBSITE = "nl.radioknop.auto.EXTRA_STATION_WEBSITE"`.
  - In `buildPlayableStationItem`: store `station.website` in `extras` when non-blank; resolve `FaviconHostNormalizer.normalize(station.website)?.hash` to set `uriForFavicon(artworkAuthority, hash)` or fall back to `uriForIcon(artworkAuthority, KEY_LOGO)`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.ArtworkContentProviderTest" --tests "nl.radioknop.auto.playback.BrowseTreeBuilderTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/RadioknopApplication.kt \
        app/src/main/java/nl/radioknop/auto/playback/ArtworkContentProvider.kt \
        app/src/main/java/nl/radioknop/auto/playback/BrowseTreeBuilder.kt \
        app/src/test/java/nl/radioknop/auto/playback/ArtworkContentProviderTest.kt \
        app/src/test/java/nl/radioknop/auto/playback/BrowseTreeBuilderTest.kt
git commit -m "feat(auto): serve allowlisted favicons and cached track artwork via ContentProvider"
```

---

### Task 6: Live Track Artwork Lifecycle (`TrackArtworkCoordinator`, `StopOnPauseForwardingPlayer`, `RadioknopMediaLibraryService`)

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/playback/TrackArtworkCoordinator.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/LiveRadioPlayer.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/playback/RadioknopMediaLibraryService.kt`
- Test: `app/src/test/java/nl/radioknop/auto/playback/TrackArtworkCoordinatorTest.kt`
- Modify: `app/src/test/java/nl/radioknop/auto/playback/LiveRadioPlayerTest.kt`

**Interfaces:**

- Consumes: `TrackArtworkRepository`, `ArtworkContentProvider.uriForTrack`, `FaviconHostRegistry`, `BrowseTreeBuilder.EXTRA_STATION_WEBSITE`.
- Produces:
  - `class TrackArtworkCoordinator(scope: CoroutineScope, artworkAuthority: String, resolveHash: suspend (rawTitle: String, stationName: String?) -> String?, onArtworkChanged: (Uri?) -> Unit)`
  - `fun onLiveTrackChanged(stationId: String?, stationName: String?, rawTitle: String?)`
  - `fun clear()`
  - `StopOnPauseForwardingPlayer`: optional `onLiveTrackChanged: (stationId: String?, stationName: String?, rawTitle: String?) -> Unit = { _, _, _ -> }` constructor param + `fun setActiveTrackArtworkUri(uri: Uri?)`.

- [ ] **Step 1: Write failing tests for coordinator race conditions and `StopOnPauseForwardingPlayer` artwork priority/clearing**

Create `app/src/test/java/nl/radioknop/auto/playback/TrackArtworkCoordinatorTest.kt`:

```kotlin
package nl.radioknop.auto.playback

import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrackArtworkCoordinatorTest {

    @Test
    fun emitsTrackUriWhenLookupMatchesAndClearsImmediatelyOnNewTrackOrStationSwitch() = runTest {
        val emitted = mutableListOf<Uri?>()
        val firstLookup = CompletableDeferred<String?>()
        val secondLookup = CompletableDeferred<String?>()
        val coordinator = TrackArtworkCoordinator(
            scope = this,
            artworkAuthority = "nl.radioknop.auto.artwork",
            resolveHash = { title, _ ->
                if (title.contains("Queen")) firstLookup.await() else secondLookup.await()
            },
            onArtworkChanged = { emitted.add(it) }
        )

        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        firstLookup.complete("a".repeat(32))
        advanceUntilIdle()
        assertEquals(
            "content://nl.radioknop.auto.artwork/track/${"a".repeat(32)}",
            emitted.last()?.toString()
        )

        // Switching to a new track clears previous cover immediately before new lookup finishes
        coordinator.onLiveTrackChanged("st1", "Radio 2", "ABBA - Waterloo")
        assertNull(emitted.last())

        // Station switch before ABBA finishes cancels/ignores ABBA's late completion
        coordinator.onLiveTrackChanged("st2", "Radio 1", null)
        secondLookup.complete("b".repeat(32))
        advanceUntilIdle()
        assertNull(emitted.last())
    }
}
```

Add to `LiveRadioPlayerTest.kt`:

- `activeTrackArtworkOverridesStationFaviconAndClearsOnStopPauseConnectingOrStationChange`:
  - Station item has `artworkUri = content://nl.radioknop.auto.artwork/favicon/<hash>`.
  - Calling `setActiveTrackArtworkUri(trackUri)` updates `forwardingPlayer.mediaMetadata.artworkUri == trackUri` and triggers `onMediaMetadataChanged`.
  - Calling `pause()`, `stop()`, `emitSourceError()`, `setMediaItem(...)`, or emitting `StreamMetadataResult.Cleared` immediately clears `activeTrackArtworkUri` back to `stationMeta.artworkUri` and notifies `onLiveTrackChanged(..., null)`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.TrackArtworkCoordinatorTest" --tests "nl.radioknop.auto.playback.LiveRadioPlayerTest"`
Expected: FAIL with unresolved `TrackArtworkCoordinator` / `setActiveTrackArtworkUri`.

- [ ] **Step 3: Implement `TrackArtworkCoordinator.kt`, update `LiveRadioPlayer.kt` and `RadioknopMediaLibraryService.kt`**

- `TrackArtworkCoordinator`:
  - Maintain `activeStationId`, `activeTitle`, `currentJob: Job?`, and `lastEmittedUri: Uri?`.
  - On `onLiveTrackChanged(stationId, stationName, rawTitle)`: if `(stationId, rawTitle)` equals current active pair, do nothing. Otherwise cancel `currentJob`, update active pair, immediately emit `null` if `lastEmittedUri != null`. If `stationId == null || rawTitle.isNullOrBlank()`, return.
  - Launch coroutine on `scope`: call `resolveHash(rawTitle, stationName)`; if still matching `(activeStationId, activeTitle)` and result is a valid 32-hex hash, emit `ArtworkContentProvider.uriForTrack(artworkAuthority, hash)`.
- `StopOnPauseForwardingPlayer`:
  - Add `private var activeTrackArtworkUri: Uri? = null`, `fun setActiveTrackArtworkUri(uri: Uri?)` (updates + calls `notifyListenersMetadataChanged()` if changed), and `onLiveTrackChanged` callback.
  - Clear `activeTrackArtworkUri = null` and invoke `onLiveTrackChanged(currentStationId(), currentStationName(), null)` whenever `liveStreamTitle` is cleared (station change, `stop()`, `stopLiveToPaused()`, `enterConnectingState()`, `setMediaItem*`, `clearMediaItems()`, or `StreamMetadataResult.Cleared`).
  - Invoke `onLiveTrackChanged(currentStationId(), currentStationName(), newTitle)` in `updateLiveStreamTitle` when `liveStreamTitle` changes.
  - In `transformMediaMetadata`: `.setArtworkUri(activeTrackArtworkUri ?: stationMeta.artworkUri ?: rawMetadata.artworkUri)`.
- `RadioknopMediaLibraryService`:
  - Keep `container.faviconHostRegistry` populated whenever `stationRepository.state` emits `CatalogState.Ready` and whenever `recentStationsStore.state` emits `recentStations` (and synchronously when `ensureCatalogLoaded` / `recordPlayed` runs).
  - Preserve `EXTRA_STATION_WEBSITE` in `RadioknopLibraryCallback.extractStationFromItem`.
  - Instantiate `TrackArtworkCoordinator` wired to `container.trackArtworkRepository::resolveTrackArtworkHash` and `forwardingPlayer::setActiveTrackArtworkUri`; cancel/clear in `onDestroy()`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.playback.TrackArtworkCoordinatorTest" --tests "nl.radioknop.auto.playback.LiveRadioPlayerTest" --tests "nl.radioknop.auto.playback.RadioknopMediaLibraryCallbackTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/playback/TrackArtworkCoordinator.kt \
        app/src/main/java/nl/radioknop/auto/playback/LiveRadioPlayer.kt \
        app/src/main/java/nl/radioknop/auto/playback/RadioknopMediaLibraryService.kt \
        app/src/test/java/nl/radioknop/auto/playback/TrackArtworkCoordinatorTest.kt \
        app/src/test/java/nl/radioknop/auto/playback/LiveRadioPlayerTest.kt
git commit -m "feat(playback): coordinate live track artwork updates with cancellation guards"
```

---

### Task 7: Phone UI — Station Favicons in Lists & Cover Thumbnail in `NowPlayingBar`

**Files:**

- Create: `app/src/main/java/nl/radioknop/auto/ui/ArtworkBitmapLoader.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/ui/MainViewModel.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/ui/RadioAppScreen.kt`
- Modify: `app/src/main/java/nl/radioknop/auto/MainActivity.kt`
- Modify: `app/src/test/java/nl/radioknop/auto/ui/MainViewModelTest.kt`

**Interfaces:**

- Consumes: `StationFaviconRepository.loadFaviconBitmap`, `StationFaviconRepository.getMemoryBitmap`, `FaviconHostNormalizer`, `BrowseTreeBuilder.EXTRA_STATION_WEBSITE`.
- Produces:
  - `PlaybackUiState(..., val artworkUri: Uri? = null)`
  - `@Composable fun StationFaviconImage(website: String, faviconRepository: StationFaviconRepository?, modifier: Modifier)`
  - `@Composable fun PreviewCoverImage(artworkUri: Uri?, fallbackWebsite: String, faviconRepository: StationFaviconRepository?, modifier: Modifier)`

- [ ] **Step 1: Add failing test in `MainViewModelTest.kt` for `artworkUri` propagation and `website` preservation**

Read `app/src/test/java/nl/radioknop/auto/ui/MainViewModelTest.kt` to follow its existing test harness, then add a test verifying:

- When `PlaybackGateway` emits `PlaybackUiState(activeStation = station, liveTrackTitle = "Queen - Radio Ga Ga", artworkUri = Uri.parse("content://nl.radioknop.auto.artwork/track/..."))`, `MainViewModel.uiState.value.playback.artworkUri` exposes that URI unchanged.
- When `playback.activeStation` is `null` (cold start before playback) and `recentState.lastPlayed` has `website = "https://www.1.fm"`, `uiState.value.playback.activeStation?.website` is `"https://www.1.fm"`.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.ui.MainViewModelTest"`
Expected: FAIL because `PlaybackUiState` does not yet have `artworkUri`.

- [ ] **Step 3: Implement `ArtworkBitmapLoader.kt` and update `MainViewModel.kt`, `RadioAppScreen.kt`, and `MainActivity.kt`**

- `MainViewModel.kt`:
  - Add `val artworkUri: Uri? = null` to `PlaybackUiState`.
  - In `MediaControllerPlaybackGateway.syncFromPlayer`: populate `artworkUri = meta.artworkUri` and in `itemToStation` read `extras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE).orEmpty()` for `website`. Also in `playStation`, clear `artworkUri = null` until the service publishes the new station/track artwork.
  - Add an optional `onRegisterStations: (Iterable<Station>) -> Unit = {}` parameter to `MainViewModel` (default no-op so existing tests stay green), wired to `appContainer.faviconHostRegistry::registerStations` in `MainActivity.kt`, and call it whenever `catalog.uniqueStations` or `recentState.recentStations` arrives so phone-only launch populates `FaviconHostRegistry` before `RadioknopMediaLibraryService` starts.
- `ArtworkBitmapLoader.kt`:
  - `StationFaviconImage`: checks `faviconRepository?.getMemoryBitmap(hostHash)` synchronously via `remember(hostHash)` to avoid flicker on recomposition; launches `LaunchedEffect(website)` calling `faviconRepository.loadFaviconBitmap(website)` and updates state; renders `Image(bitmap = bmp.asImageBitmap(), contentScale = ContentScale.Crop)` or falls back immediately to `painterResource(R.drawable.ic_radioknop_logo)`.
  - `PreviewCoverImage`: if `artworkUri` is a `/track/<hash>` or `/favicon/<hash>` content URI, loads bitmap asynchronously on `Dispatchers.IO` via `context.contentResolver.openInputStream(uri)` + `BitmapFactory.decodeStream` (with a small in-memory `LruCache<String, Bitmap>` keyed by URI string); while loading or on failure falls back to `StationFaviconImage(fallbackWebsite, ...)` → `R.drawable.ic_radioknop_logo`.
- `RadioAppScreen.kt` & `MainActivity.kt`:
  - Pass `faviconRepository: StationFaviconRepository? = null` into `RadioAppScreen` from `MainActivity` (`appContainer.stationFaviconRepository`).
  - In `StationRow`: replace the leading `PlayArrow`/`Radio` icon with `StationFaviconImage(station.website, faviconRepository, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))`. Keep active row tint (`primaryContainer`) and bold station name, and show a subtle static `Icons.Filled.Radio` (`20.dp`, `primary` tint) at the trailing edge when `isPlaying`.
  - In `NowPlayingBar`: add `PreviewCoverImage(artworkUri = playback.artworkUri, fallbackWebsite = station.website, faviconRepository = faviconRepository, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))` at the start of the row, with `10.dp` spacing before the station/track text column.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew testDebugUnitTest --tests "nl.radioknop.auto.ui.MainViewModelTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/nl/radioknop/auto/ui/ArtworkBitmapLoader.kt \
        app/src/main/java/nl/radioknop/auto/ui/MainViewModel.kt \
        app/src/main/java/nl/radioknop/auto/ui/RadioAppScreen.kt \
        app/src/main/java/nl/radioknop/auto/MainActivity.kt \
        app/src/test/java/nl/radioknop/auto/ui/MainViewModelTest.kt
git commit -m "feat(ui): display station favicons in lists and live cover in NowPlayingBar"
```

---

### Task 8: Privacy Policy Update & Full Verification Pass

**Files:**

- Modify: `PRIVACY.md`

**Interfaces:**

- Consumes: All tasks 1–7.
- Produces: Updated `PRIVACY.md` matching the spec and verified full test + debug build.

- [ ] **Step 1: Update `PRIVACY.md`**

Update `PRIVACY.md`:

- Under **Local Storage on Your Device**, add a third bullet explaining that downloaded station favicons and song album covers are stored temporarily in the local app cache on the device (and removed when cache/storage is cleared or the app is uninstalled).
- Under **Network Connections**, document HTTPS connections to:
  - Google (`www.google.com`) and, as a fallback, DuckDuckGo (`icons.duckduckgo.com`) with only the public website domain of a radio station to fetch its station icon.
  - Apple (`itunes.apple.com`) and, as a fallback, Deezer (`api.deezer.com`) with only the public artist and track title broadcast by the radio stream to fetch album cover art.
- Keep the existing statement that no accounts, analytics, advertising identifiers, or location data are collected or shared.

- [ ] **Step 2: Run the full unit test suite and debug build**

Run: `./gradlew testDebugUnitTest assembleDebug`
Expected: `BUILD SUCCESSFUL`, all unit tests pass, zero compilation or resource errors.

- [ ] **Step 3: Commit**

```bash
git add PRIVACY.md
git commit -m "docs(privacy): document HTTPS artwork lookups and local image cache"
```
