package nl.radioknop.auto.playback

import android.content.Context
import androidx.media3.session.MediaConstants
import androidx.test.core.app.ApplicationProvider
import nl.radioknop.auto.R
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.Genre
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalog
import nl.radioknop.auto.domain.stationIdFromUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowseTreeBuilderTest {

    private val builder = BrowseTreeBuilder(
        artworkAuthority = "nl.radioknop.auto.artwork",
        recentTabTitle = "Recent",
        genresTabTitle = "Genres"
    )

    private val station = Station(
        id = stationIdFromUrl("https://stream.example.nl/radio1"),
        name = "NPO Radio 1",
        description = "Nieuws en sport.",
        streamUrl = "https://stream.example.nl/radio1",
        website = "https://nporadio1.nl",
        genreId = "nieuws"
    )

    private val genre = Genre(
        id = "nieuws",
        displayName = "Nieuws",
        stations = listOf(station)
    )

    private val catalog = StationCatalog(
        genres = listOf(genre),
        uniqueStations = listOf(station),
        stationsById = mapOf(station.id to station)
    )

    @Test
    fun rootChildrenShowsRecentFirstWhenHistoryExistsAndGenresFirstWhenEmpty() {
        val withRecent = builder.buildRootChildren(hasRecent = true)
        assertEquals(listOf(BrowseIds.TAB_RECENT, BrowseIds.TAB_GENRES), withRecent.map { it.mediaId })

        val withoutRecent = builder.buildRootChildren(hasRecent = false)
        assertEquals(listOf(BrowseIds.TAB_GENRES), withoutRecent.map { it.mediaId })
    }

    @Test
    fun setsListContentStyleHintsAndContentProviderArtworkUris() {
        val hints = builder.buildRootHintsExtras()
        assertTrue(hints.getBoolean(BrowseTreeBuilder.EXTRA_CONTENT_STYLE_SUPPORTED))
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            hints.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE)
        )
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            hints.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE)
        )
        assertTrue(hints.getBoolean(BrowseTreeBuilder.EXTRA_SEARCH_SUPPORTED))

        val contentItems = builder.buildGenreListChildren(catalog) +
            builder.buildGenreStationChildren(genre)
        assertTrue(contentItems.all { item ->
            item.mediaMetadata.artworkUri.toString().startsWith("content://nl.radioknop.auto.artwork/")
        })
    }

    @Test
    fun topLevelTabsUseAndroidResourceVectorDrawableUris() {
        val tabs = builder.buildRootChildren(hasRecent = true)
        assertEquals(2, tabs.size)
        assertEquals(
            "android.resource://nl.radioknop.auto/drawable/ic_tab_recent",
            tabs[0].mediaMetadata.artworkUri.toString()
        )
        assertEquals(
            "android.resource://nl.radioknop.auto/drawable/ic_tab_genres",
            tabs[1].mediaMetadata.artworkUri.toString()
        )
    }

    @Test
    fun resourceDrawableUriUsesContextPackageNameAndDrawableEntryName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recentUri = BrowseTreeBuilder.resourceDrawableUri(context, R.drawable.ic_tab_recent)
        val genresUri = BrowseTreeBuilder.resourceDrawableUri(context, R.drawable.ic_tab_genres)

        assertEquals(
            "android.resource://${context.packageName}/drawable/ic_tab_recent",
            recentUri.toString()
        )
        assertEquals(
            "android.resource://${context.packageName}/drawable/ic_tab_genres",
            genresUri.toString()
        )
    }

    @Test
    fun playableStationItemSetsPlayableTrueBrowsableFalseAndStreamUri() {
        val item = builder.buildPlayableStationItem(station, contextGenreId = "nieuws")

        assertEquals(BrowseIds.stationId(station.id), item.mediaId)
        assertEquals(true, item.mediaMetadata.isPlayable)
        assertEquals(false, item.mediaMetadata.isBrowsable)
        assertEquals("NPO Radio 1", item.mediaMetadata.title)
        assertEquals("Nieuws en sport.", item.mediaMetadata.subtitle)
        assertEquals("https://stream.example.nl/radio1", item.requestMetadata.mediaUri.toString())
        assertEquals("nieuws", item.mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_CONTEXT_GENRE_ID))
    }

    @Test
    fun genreChildrenSetBrowsableTruePlayableFalse() {
        val items = builder.buildGenreListChildren(catalog)
        assertEquals(1, items.size)
        val item = items.first()
        assertEquals("genre:nieuws", item.mediaId)
        assertEquals("Nieuws", item.mediaMetadata.title)
        assertTrue(item.mediaMetadata.isBrowsable == true)
        assertFalse(item.mediaMetadata.isPlayable == true)
    }

    @Test
    fun playableStationItemUsesFaviconUriWhenWebsiteValidAndFallsBackToLogoOtherwise() {
        val authority = "nl.radioknop.auto.artwork"
        val validItem = builder.buildPlayableStationItem(station)
        assertEquals(
            ArtworkContentProvider.uriForFavicon(authority, FaviconHostNormalizer.hashForHost("nporadio1.nl")),
            validItem.mediaMetadata.artworkUri
        )
        assertEquals(
            "https://nporadio1.nl",
            validItem.mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE)
        )

        val noWebsiteStation = station.copy(website = "")
        val fallbackItem = builder.buildPlayableStationItem(noWebsiteStation)
        assertEquals(
            ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_LOGO),
            fallbackItem.mediaMetadata.artworkUri
        )
        assertNull(fallbackItem.mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE))

        val invalidWebsiteStation = station.copy(website = "http://localhost")
        val invalidFallbackItem = builder.buildPlayableStationItem(invalidWebsiteStation)
        assertEquals(
            ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_LOGO),
            invalidFallbackItem.mediaMetadata.artworkUri
        )
    }

    @Test
    fun usesLogoArtworkUriWhenArtworkFetchIsDisabled() {
        val authority = "nl.radioknop.auto.artwork"
        val privateBuilder = BrowseTreeBuilder(
            artworkAuthority = authority,
            recentTabTitle = "Recent",
            genresTabTitle = "Genres",
            isArtworkFetchEnabled = { false }
        )

        val item = privateBuilder.buildPlayableStationItem(station)
        assertEquals(
            ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_LOGO),
            item.mediaMetadata.artworkUri
        )
        assertEquals(
            "https://nporadio1.nl",
            item.mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE)
        )
    }
}
