package nl.radioknop.auto

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import nl.radioknop.auto.artwork.ArtworkHttpFetcher
import nl.radioknop.auto.artwork.FaviconHostRegistry
import nl.radioknop.auto.artwork.OkHttpArtworkFetcher
import nl.radioknop.auto.artwork.StationFaviconRepository
import nl.radioknop.auto.artwork.TrackArtworkRepository
import nl.radioknop.auto.data.AppSettingsStore
import nl.radioknop.auto.data.CatalogCacheStore
import nl.radioknop.auto.data.RadioknopApiClient
import nl.radioknop.auto.data.RecentStationsStore
import nl.radioknop.auto.data.StationRepository
import nl.radioknop.auto.domain.StationCatalogParser
import nl.radioknop.auto.domain.StationSearchEngine
import nl.radioknop.auto.ui.MediaControllerPlaybackGateway
import nl.radioknop.auto.ui.clearCoverBitmapMemoryCache
import okhttp3.OkHttpClient

private val Context.recentStationsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radioknop_recent"
)

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "radioknop_settings"
)

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val sharedHttpClient: OkHttpClient = OkHttpClient()
    val searchEngine = StationSearchEngine()
    val catalogParser = StationCatalogParser()
    val cacheStore = CatalogCacheStore(appContext.filesDir)
    val apiClient = RadioknopApiClient(
        httpClient = RadioknopApiClient.defaultHttpClient(sharedHttpClient),
        userAgent = "RADIOKNOP_AndroidAuto/${BuildConfig.VERSION_NAME}"
    )
    val stationRepository = StationRepository(
        api = apiClient,
        cacheStore = cacheStore,
        parser = catalogParser
    )
    val recentStationsStore = RecentStationsStore(appContext.recentStationsDataStore)
    val appSettingsStore = AppSettingsStore(appContext.appSettingsDataStore)
    val isArtworkFetchEnabled: () -> Boolean = { appSettingsStore.currentSettingsBlocking().fetchArtwork }
    val playbackGateway = MediaControllerPlaybackGateway(
        appContext = appContext,
        isArtworkFetchEnabled = isArtworkFetchEnabled
    )
    val artworkFetcher: ArtworkHttpFetcher = OkHttpArtworkFetcher(
        baseClient = sharedHttpClient,
        userAgent = "RADIOKNOP_AndroidAuto/${BuildConfig.VERSION_NAME}"
    )
    val faviconHostRegistry = FaviconHostRegistry()
    val stationFaviconRepository = StationFaviconRepository(
        cacheDir = appContext.cacheDir,
        registry = faviconHostRegistry,
        fetcher = artworkFetcher,
        isFetchEnabled = isArtworkFetchEnabled
    )
    val trackArtworkRepository = TrackArtworkRepository(
        cacheDir = appContext.cacheDir,
        fetcher = artworkFetcher,
        isFetchEnabled = isArtworkFetchEnabled
    )

    suspend fun clearArtworkCaches() {
        clearCoverBitmapMemoryCache()
        stationFaviconRepository.clearCache()
        trackArtworkRepository.clearCache()
    }
}

class RadioknopApplication : Application() {
    lateinit var container: AppContainer
        private set

    internal fun containerOrNull(): AppContainer? =
        if (::container.isInitialized) container else null

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
