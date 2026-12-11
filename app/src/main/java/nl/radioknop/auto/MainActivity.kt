package nl.radioknop.auto

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nl.radioknop.auto.ui.MainViewModel
import nl.radioknop.auto.ui.RadioAppScreen
import nl.radioknop.auto.ui.theme.RadioknopTheme

class MainActivity : ComponentActivity() {

    private val appContainer
        get() = (application as RadioknopApplication).container

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory(
            repository = appContainer.stationRepository,
            recentStore = appContainer.recentStationsStore,
            settingsStore = appContainer.appSettingsStore,
            searchEngine = appContainer.searchEngine,
            playbackGateway = appContainer.playbackGateway,
            onRegisterStations = appContainer.faviconHostRegistry::registerStations,
            onClearArtworkCache = appContainer::clearArtworkCaches
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState == null && intent?.action == Intent.ACTION_APPLICATION_PREFERENCES) {
            viewModel.onOpenSettings()
        }

        setContent {
            RadioknopTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                BackHandler(
                    enabled = uiState.isSearchOpen || uiState.selectedGenreId != null || uiState.isSettingsOpen
                ) {
                    viewModel.onNavigateBack()
                }

                RadioAppScreen(
                    uiState = uiState,
                    onSelectStation = viewModel::onSelectStation,
                    onSelectGenre = viewModel::onSelectGenre,
                    onToggleShowAllRecent = viewModel::onToggleShowAllRecent,
                    onOpenSearch = viewModel::onOpenSearch,
                    onSearchQueryChanged = viewModel::onSearchQueryChanged,
                    onClearSearch = viewModel::onClearSearch,
                    onNavigateBack = { viewModel.onNavigateBack() },
                    onTogglePlayStop = viewModel::onTogglePlayStop,
                    onSkipPrevious = viewModel::onSkipPrevious,
                    onSkipNext = viewModel::onSkipNext,
                    onOpenStationInfo = viewModel::onOpenStationInfo,
                    onDismissStationInfo = viewModel::onDismissStationInfo,
                    onOpenSettings = viewModel::onOpenSettings,
                    onSetAutoPlayOnOpen = viewModel::onSetAutoPlayOnOpen,
                    onSetFetchArtwork = viewModel::onSetFetchArtwork,
                    onOpenAbout = viewModel::onOpenAbout,
                    onDismissAbout = viewModel::onDismissAbout,
                    onRetry = viewModel::onRetryCatalogLoad,
                    faviconRepository = appContainer.stationFaviconRepository
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_APPLICATION_PREFERENCES) {
            viewModel.onOpenSettings()
        }
    }

    override fun onStart() {
        super.onStart()
        appContainer.playbackGateway.connect()
    }

    override fun onStop() {
        appContainer.playbackGateway.release()
        super.onStop()
    }
}
