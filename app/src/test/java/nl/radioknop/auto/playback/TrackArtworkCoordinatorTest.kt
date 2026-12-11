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

    @Test
    fun deduplicatesIdenticalPairsAndClearCancelsPendingAndResetsEmittedUri() = runTest {
        val emitted = mutableListOf<Uri?>()
        var resolveCalls = 0
        val pending = CompletableDeferred<String?>()
        val coordinator = TrackArtworkCoordinator(
            scope = this,
            artworkAuthority = "nl.radioknop.auto.artwork",
            resolveHash = { title, _ ->
                resolveCalls++
                if (title.contains("Queen")) "c".repeat(32) else pending.await()
            },
            onArtworkChanged = { emitted.add(it) }
        )

        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        advanceUntilIdle()
        assertEquals(1, resolveCalls)
        assertEquals(1, emitted.size)
        assertEquals(
            "content://nl.radioknop.auto.artwork/track/${"c".repeat(32)}",
            emitted.last()?.toString()
        )

        coordinator.onLiveTrackChanged("st1", "Radio 2", "ABBA - Waterloo")
        assertNull(emitted.last())
        coordinator.clear()
        pending.complete("d".repeat(32))
        advanceUntilIdle()
        assertNull(emitted.last())
    }

    @Test
    fun ignoresInvalidHashFromLookup() = runTest {
        val emitted = mutableListOf<Uri?>()
        val coordinator = TrackArtworkCoordinator(
            scope = this,
            artworkAuthority = "nl.radioknop.auto.artwork",
            resolveHash = { _, _ -> "../invalid-hash" },
            onArtworkChanged = { emitted.add(it) }
        )

        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        advanceUntilIdle()

        assertEquals(emptyList<Uri?>(), emitted)
    }

    @Test
    fun reResolvesSameTrackAfterClear() = runTest {
        val emitted = mutableListOf<Uri?>()
        var resolveCalls = 0
        val coordinator = TrackArtworkCoordinator(
            scope = this,
            artworkAuthority = "nl.radioknop.auto.artwork",
            resolveHash = { _, _ ->
                resolveCalls++
                "e".repeat(32)
            },
            onArtworkChanged = { emitted.add(it) }
        )

        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        advanceUntilIdle()
        assertEquals(1, resolveCalls)
        assertEquals(
            "content://nl.radioknop.auto.artwork/track/${"e".repeat(32)}",
            emitted.last()?.toString()
        )

        coordinator.clear()
        assertNull(emitted.last())

        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        advanceUntilIdle()
        assertEquals(2, resolveCalls)
        assertEquals(
            "content://nl.radioknop.auto.artwork/track/${"e".repeat(32)}",
            emitted.last()?.toString()
        )
    }

    @Test
    fun skipsLookupWhenFetchIsDisabledAndResolvesWhenReEnabled() = runTest {
        var fetchEnabled = false
        var resolveCalls = 0
        val emitted = mutableListOf<Uri?>()
        val coordinator = TrackArtworkCoordinator(
            scope = this,
            artworkAuthority = "nl.radioknop.auto.artwork",
            resolveHash = { _, _ ->
                resolveCalls++
                "f".repeat(32)
            },
            onArtworkChanged = { emitted.add(it) },
            isFetchEnabled = { fetchEnabled }
        )

        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        advanceUntilIdle()
        assertEquals(0, resolveCalls)
        assertEquals(emptyList<Uri?>(), emitted)

        // Re-enabling resolves the currently playing live track immediately
        fetchEnabled = true
        coordinator.onFetchEnabledChanged(true)
        advanceUntilIdle()
        assertEquals(1, resolveCalls)
        assertEquals(
            "content://nl.radioknop.auto.artwork/track/${"f".repeat(32)}",
            emitted.last()?.toString()
        )
    }

    @Test
    fun disablingFetchCancelsInFlightAndClearsActiveArtwork() = runTest {
        var fetchEnabled = true
        val emitted = mutableListOf<Uri?>()
        val pending = CompletableDeferred<String?>()
        val coordinator = TrackArtworkCoordinator(
            scope = this,
            artworkAuthority = "nl.radioknop.auto.artwork",
            resolveHash = { title, _ ->
                if (title.contains("Queen")) "a".repeat(32) else pending.await()
            },
            onArtworkChanged = { emitted.add(it) },
            isFetchEnabled = { fetchEnabled }
        )

        coordinator.onLiveTrackChanged("st1", "Radio 2", "Queen - Radio Ga Ga")
        advanceUntilIdle()
        assertEquals(
            "content://nl.radioknop.auto.artwork/track/${"a".repeat(32)}",
            emitted.last()?.toString()
        )

        // Disabling while track artwork is shown clears it immediately
        fetchEnabled = false
        coordinator.onFetchEnabledChanged(false)
        assertNull(emitted.last())

        // Re-enable, start slow lookup, then disable mid-flight -> late completion must be ignored
        fetchEnabled = true
        coordinator.onFetchEnabledChanged(true)
        coordinator.onLiveTrackChanged("st1", "Radio 2", "ABBA - Waterloo")
        fetchEnabled = false
        coordinator.onFetchEnabledChanged(false)
        pending.complete("b".repeat(32))
        advanceUntilIdle()
        assertNull(emitted.last())
    }
}
