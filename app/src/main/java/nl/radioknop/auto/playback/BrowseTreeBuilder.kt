package nl.radioknop.auto.playback

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.Genre
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalog

object BrowseIds {
    const val ROOT = "root"
    const val RECENT_ROOT = "recent_root"
    const val TAB_RECENT = "tab:recent"
    const val TAB_GENRES = "tab:genres"

    private const val GENRE_PREFIX = "genre:"
    private const val STATION_PREFIX = "station:"

    fun genreId(id: String): String = "$GENRE_PREFIX$id"

    fun stationId(id: String): String = "$STATION_PREFIX$id"

    fun parseGenreId(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(GENRE_PREFIX) }?.removePrefix(GENRE_PREFIX)?.takeIf { it.isNotEmpty() }

    fun parseStationId(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(STATION_PREFIX) }?.removePrefix(STATION_PREFIX)?.takeIf { it.isNotEmpty() }
}

@OptIn(UnstableApi::class)
class BrowseTreeBuilder(
    private val artworkAuthority: String,
    private val recentTabTitle: String,
    private val genresTabTitle: String,
    private val recentTabIconUri: Uri = resourceDrawableUri(
        packageName = artworkAuthority.removeSuffix(".artwork"),
        drawableName = DRAWABLE_TAB_RECENT
    ),
    private val genresTabIconUri: Uri = resourceDrawableUri(
        packageName = artworkAuthority.removeSuffix(".artwork"),
        drawableName = DRAWABLE_TAB_GENRES
    ),
    private val isArtworkFetchEnabled: () -> Boolean = { true }
) {
    fun buildRootItem(isRecentRequest: Boolean): MediaItem {
        val id = if (isRecentRequest) BrowseIds.RECENT_ROOT else BrowseIds.ROOT
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setTitle("RADIOKNOP")
                    .setArtworkUri(ArtworkContentProvider.uriForIcon(artworkAuthority, ArtworkContentProvider.KEY_LOGO))
                    .build()
            )
            .build()
    }

    fun buildRootHintsExtras(): Bundle = Bundle().apply {
        putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
        putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        )
        putInt(
            MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        )
        putBoolean(EXTRA_SEARCH_SUPPORTED, true)
    }

    fun buildRootChildren(hasRecent: Boolean): List<MediaItem> = buildList {
        if (hasRecent) {
            add(buildRecentTabItem())
        }
        add(buildGenresTabItem())
    }

    fun buildRecentTabItem(): MediaItem = buildBrowsableTab(
        mediaId = BrowseIds.TAB_RECENT,
        title = recentTabTitle,
        iconUri = recentTabIconUri
    )

    fun buildGenresTabItem(): MediaItem = buildBrowsableTab(
        mediaId = BrowseIds.TAB_GENRES,
        title = genresTabTitle,
        iconUri = genresTabIconUri
    )

    fun buildRecentChildren(recent: List<Station>): List<MediaItem> =
        recent.map { station -> buildPlayableStationItem(station, contextGenreId = null) }

    fun buildGenreListChildren(catalog: StationCatalog): List<MediaItem> =
        catalog.genres.map(::buildGenreItem)

    fun buildGenreItem(genre: Genre): MediaItem {
        val extras = Bundle().apply {
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
        }
        return MediaItem.Builder()
            .setMediaId(BrowseIds.genreId(genre.id))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(genre.displayName)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .setArtworkUri(
                        ArtworkContentProvider.uriForIcon(
                            artworkAuthority,
                            ArtworkContentProvider.KEY_GENRE_RADIO
                        )
                    )
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    fun buildGenreStationChildren(genre: Genre): List<MediaItem> =
        genre.stations.map { station ->
            buildPlayableStationItem(station, contextGenreId = genre.id)
        }

    fun buildPlayableStationItem(station: Station, contextGenreId: String? = null): MediaItem {
        val streamUri = Uri.parse(station.streamUrl)
        val normalizedHost = if (isArtworkFetchEnabled()) {
            FaviconHostNormalizer.normalize(station.website)
        } else {
            null
        }
        val artworkUri = if (normalizedHost != null) {
            ArtworkContentProvider.uriForFavicon(artworkAuthority, normalizedHost.hash)
        } else {
            ArtworkContentProvider.uriForIcon(artworkAuthority, ArtworkContentProvider.KEY_LOGO)
        }
        val extras = Bundle().apply {
            putString(EXTRA_STATION_ID, station.id)
            putString(EXTRA_STATION_URL, station.streamUrl)
            putString(EXTRA_STATION_GENRE_ID, station.genreId)
            if (station.website.isNotBlank()) {
                putString(EXTRA_STATION_WEBSITE, station.website)
            }
            if (contextGenreId != null) {
                putString(EXTRA_CONTEXT_GENRE_ID, contextGenreId)
            }
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(station.name)
            .setSubtitle(station.description.ifBlank { null })
            .setArtist(station.description.ifBlank { null })
            .setStation(station.name)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .setArtworkUri(artworkUri)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(BrowseIds.stationId(station.id))
            .setUri(streamUri)
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setMediaUri(streamUri)
                    .build()
            )
            .setMediaMetadata(metadata)
            .build()
    }

    private fun buildBrowsableTab(mediaId: String, title: String, iconUri: Uri): MediaItem {
        val extras = Bundle().apply {
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
            )
        }
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .setArtworkUri(iconUri)
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    companion object {
        const val EXTRA_CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
        const val EXTRA_STATION_ID = "nl.radioknop.auto.EXTRA_STATION_ID"
        const val EXTRA_STATION_URL = "nl.radioknop.auto.EXTRA_STATION_URL"
        const val EXTRA_STATION_GENRE_ID = "nl.radioknop.auto.EXTRA_STATION_GENRE_ID"
        const val EXTRA_STATION_WEBSITE = "nl.radioknop.auto.EXTRA_STATION_WEBSITE"
        const val EXTRA_CONTEXT_GENRE_ID = "nl.radioknop.auto.EXTRA_CONTEXT_GENRE_ID"

        private const val DRAWABLE_TAB_RECENT = "ic_tab_recent"
        private const val DRAWABLE_TAB_GENRES = "ic_tab_genres"

        fun resourceDrawableUri(context: Context, @DrawableRes drawableResId: Int): Uri {
            val resources = context.resources
            return Uri.Builder()
                .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority(context.packageName)
                .appendPath(resources.getResourceTypeName(drawableResId))
                .appendPath(resources.getResourceEntryName(drawableResId))
                .build()
        }

        private fun resourceDrawableUri(packageName: String, drawableName: String): Uri =
            Uri.Builder()
                .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority(packageName)
                .appendPath("drawable")
                .appendPath(drawableName)
                .build()
    }
}
