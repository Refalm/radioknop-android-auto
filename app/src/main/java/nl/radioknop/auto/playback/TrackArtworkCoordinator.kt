package nl.radioknop.auto.playback

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nl.radioknop.auto.domain.FaviconHostNormalizer

/**
 * Coordinates asynchronous track cover lookups for the currently playing live track,
 * clearing stale artwork immediately on track or station changes and discarding late results.
 */
class TrackArtworkCoordinator(
    private val scope: CoroutineScope,
    private val artworkAuthority: String,
    private val resolveHash: suspend (rawTitle: String, stationName: String?) -> String?,
    private val onArtworkChanged: (Uri?) -> Unit
) {
    private var activeStationId: String? = null
    private var activeTitle: String? = null
    private var currentJob: Job? = null
    private var lastEmittedUri: Uri? = null

    fun onLiveTrackChanged(stationId: String?, stationName: String?, rawTitle: String?) {
        if (activeStationId == stationId && activeTitle == rawTitle) {
            return
        }
        currentJob?.cancel()
        currentJob = null
        activeStationId = stationId
        activeTitle = rawTitle

        if (lastEmittedUri != null) {
            lastEmittedUri = null
            onArtworkChanged(null)
        }

        if (stationId == null || rawTitle.isNullOrBlank()) {
            return
        }

        val targetStationId = stationId
        val targetTitle = rawTitle
        val launchedJob = scope.launch {
            val hash = try {
                resolveHash(targetTitle, stationName)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (!isActive) return@launch
            if (activeStationId != targetStationId || activeTitle != targetTitle) return@launch
            if (hash == null || !FaviconHostNormalizer.isValidHash(hash)) return@launch

            val uri = ArtworkContentProvider.uriForTrack(artworkAuthority, hash)
            if (lastEmittedUri != uri) {
                lastEmittedUri = uri
                onArtworkChanged(uri)
            }
        }
        if (activeStationId == targetStationId && activeTitle == targetTitle && launchedJob.isActive) {
            currentJob = launchedJob
        }
    }

    fun clear() {
        currentJob?.cancel()
        currentJob = null
        activeStationId = null
        activeTitle = null
        if (lastEmittedUri != null) {
            lastEmittedUri = null
            onArtworkChanged(null)
        }
    }
}
