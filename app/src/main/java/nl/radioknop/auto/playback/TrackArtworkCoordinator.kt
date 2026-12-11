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
    private val onArtworkChanged: (Uri?) -> Unit,
    private val isFetchEnabled: () -> Boolean = { true }
) {
    private var activeStationId: String? = null
    private var activeStationName: String? = null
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
        activeStationName = stationName
        activeTitle = rawTitle

        if (lastEmittedUri != null) {
            lastEmittedUri = null
            onArtworkChanged(null)
        }

        if (!isFetchEnabled() || stationId == null || rawTitle.isNullOrBlank()) {
            return
        }

        launchLookup(stationId, stationName, rawTitle)
    }

    fun onFetchEnabledChanged(enabled: Boolean) {
        if (!enabled || !isFetchEnabled()) {
            currentJob?.cancel()
            currentJob = null
            if (lastEmittedUri != null) {
                lastEmittedUri = null
                onArtworkChanged(null)
            }
            return
        }
        val stationId = activeStationId ?: return
        val title = activeTitle?.takeIf { it.isNotBlank() } ?: return
        if (currentJob == null && lastEmittedUri == null) {
            launchLookup(stationId, activeStationName, title)
        }
    }

    fun clear() {
        currentJob?.cancel()
        currentJob = null
        activeStationId = null
        activeStationName = null
        activeTitle = null
        if (lastEmittedUri != null) {
            lastEmittedUri = null
            onArtworkChanged(null)
        }
    }

    private fun launchLookup(targetStationId: String, targetStationName: String?, targetTitle: String) {
        val launchedJob = scope.launch {
            val hash = try {
                resolveHash(targetTitle, targetStationName)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (!isActive || !isFetchEnabled()) return@launch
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
}
