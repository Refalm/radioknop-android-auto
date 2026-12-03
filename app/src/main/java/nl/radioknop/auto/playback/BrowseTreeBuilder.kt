package nl.radioknop.auto.playback

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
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
    private val genresTabTitle: String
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
            add(
                buildBrowsableTab(
                    mediaId = BrowseIds.TAB_RECENT,
                    title = recentTabTitle,
                    iconKey = ArtworkContentProvider.KEY_TAB_RECENT
                )
            )
        }
        add(
            buildBrowsableTab(
                mediaId = BrowseIds.TAB_GENRES,
                title = genresTabTitle,
                iconKey = ArtworkContentProvider.KEY_TAB_GENRES
            )
        )
    }

    fun buildRecentChildren(recent: List<Station>): List<MediaItem> =
        recent.map { station -> buildPlayableStationItem(station, contextGenreId = null) }

    fun buildGenreListChildren(catalog: StationCatalog): List<MediaItem> =
        catalog.genres.map { genre ->
            val extras = Bundle().apply {
                putInt(
                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
                )
            }
            MediaItem.Builder()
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
        val extras = Bundle().apply {
            putString(EXTRA_STATION_ID, station.id)
            putString(EXTRA_STATION_URL, station.streamUrl)
            putString(EXTRA_STATION_GENRE_ID, station.genreId)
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
            .setArtworkUri(ArtworkContentProvider.uriForIcon(artworkAuthority, ArtworkContentProvider.KEY_LOGO))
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

    private fun buildBrowsableTab(mediaId: String, title: String, iconKey: String): MediaItem {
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
                    .setArtworkUri(ArtworkContentProvider.uriForIcon(artworkAuthority, iconKey))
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
        const val EXTRA_CONTEXT_GENRE_ID = "nl.radioknop.auto.EXTRA_CONTEXT_GENRE_ID"
    }
}
