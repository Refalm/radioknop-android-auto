package nl.radioknop.auto.ui

import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import nl.radioknop.auto.data.CatalogState
import nl.radioknop.auto.domain.Genre
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalog
import nl.radioknop.auto.ui.theme.RadioknopTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RadioAppScreenTest {

    private fun layoutView(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 1080, 1920)
    }

    private fun pumpFrames(vararg views: View?) {
        Snapshot.sendApplyNotifications()
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            views.filterNotNull().forEach(::layoutView)
        }
    }

    @Test
    fun stationInfoSheetSurvivesLiveTrackTitleTransitionAfterStationSwitch() {
        val uncaughtExceptions = mutableListOf<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            uncaughtExceptions.add(throwable)
        }
        try {
            val station = Station(
                id = "cream",
                name = "CREAM",
                description = "Van allesennogwatzender, maar geen top 40.",
                streamUrl = "https://example.nl/cream.mp3",
                website = "https://creamradio.nl",
                genreId = "pop"
            )
            val catalog = StationCatalog(
                genres = listOf(Genre(id = "pop", displayName = "Pop", stations = listOf(station))),
                uniqueStations = listOf(station),
                stationsById = mapOf(station.id to station)
            )
            val uiState = mutableStateOf(
                MainUiState(
                    catalogState = CatalogState.Ready(catalog),
                    recentStations = listOf(station),
                    isStationInfoOpen = true,
                    playback = PlaybackUiState(
                        activeStation = station,
                        liveTrackTitle = null,
                        isPlaying = false,
                        isConnecting = true
                    )
                )
            )

            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity = controller.get()
            activity.setContent {
                RadioknopTheme(dynamicColor = false) {
                    RadioAppScreen(
                        uiState = uiState.value,
                        onSelectStation = { _, _ -> },
                        onSelectGenre = {},
                        onToggleShowAllRecent = {},
                        onOpenSearch = {},
                        onSearchQueryChanged = {},
                        onClearSearch = {},
                        onNavigateBack = {},
                        onTogglePlayStop = {},
                        onSkipPrevious = {},
                        onSkipNext = {},
                        onRetry = {}
                    )
                }
            }
            pumpFrames(activity.window.decorView)
            val dialog = ShadowDialog.getLatestDialog()
            assertTrue("Expected ModalBottomSheet dialog to be shown", dialog != null && dialog.isShowing)
            val dialogDecor = dialog.window?.decorView
            pumpFrames(activity.window.decorView, dialogDecor)

            // Stream finishes connecting and delivers a live track title while the sheet is open.
            uiState.value = uiState.value.copy(
                playback = uiState.value.playback.copy(
                    liveTrackTitle = "Tom Petty & The Heartbreakers - Learning To Fly",
                    isPlaying = true,
                    isConnecting = false
                )
            )
            pumpFrames(activity.window.decorView, dialogDecor)

            // Switching again resets the title back to null while the sheet remains open.
            uiState.value = uiState.value.copy(
                playback = uiState.value.playback.copy(
                    liveTrackTitle = null,
                    isPlaying = false,
                    isConnecting = true
                )
            )
            pumpFrames(activity.window.decorView, dialogDecor)

            uncaughtExceptions.firstOrNull()?.let { throw AssertionError("Uncaught crash during recomposition", it) }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }
}
