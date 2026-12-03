package nl.radioknop.auto.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nl.radioknop.auto.domain.StationCatalog
import nl.radioknop.auto.domain.StationCatalogParser

sealed interface CatalogState {
    data object Loading : CatalogState
    data class Ready(val catalog: StationCatalog, val isRefreshing: Boolean = false) : CatalogState
    data class Error(val message: String) : CatalogState
}

class StationRepository(
    private val api: RadioknopApi,
    private val cacheStore: CatalogCacheStore,
    private val parser: StationCatalogParser = StationCatalogParser(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val _state = MutableStateFlow<CatalogState>(CatalogState.Loading)
    val state: StateFlow<CatalogState> = _state.asStateFlow()

    private val loadMutex = Mutex()
    private val refreshMutex = Mutex()

    fun currentCatalogOrNull(): StationCatalog? = (_state.value as? CatalogState.Ready)?.catalog

    suspend fun loadInitial() {
        val shouldRefresh = loadMutex.withLock {
            val cachedPayload = withContext(ioDispatcher) { cacheStore.read() }
            val cachedCatalog = cachedPayload?.let { payload ->
                runCatching { parser.parse(payload.rawJson) }.getOrNull()
            }

            if (cachedPayload != null && cachedCatalog != null && cachedCatalog.uniqueStations.isNotEmpty()) {
                val fresh = cacheStore.isFresh(cachedPayload, clockMillis())
                if (currentCatalogOrNull() == null) {
                    _state.value = CatalogState.Ready(catalog = cachedCatalog, isRefreshing = !fresh)
                }
                !fresh
            } else {
                if (currentCatalogOrNull() == null) {
                    _state.value = CatalogState.Loading
                }
                true
            }
        }

        if (shouldRefresh) {
            refreshIfNeeded()
        }
    }

    private suspend fun refreshIfNeeded() {
        refresh(force = false)
    }

    suspend fun refresh(force: Boolean = true): Result<StationCatalog> = refreshMutex.withLock {
        if (!force) {
            val freshPayload = withContext(ioDispatcher) { cacheStore.read() }
            if (freshPayload != null && cacheStore.isFresh(freshPayload, clockMillis())) {
                val existing = currentCatalogOrNull()
                if (existing != null) {
                    _state.value = CatalogState.Ready(catalog = existing, isRefreshing = false)
                    return Result.success(existing)
                }
            }
        }
        val existingCatalog = currentCatalogOrNull()
        if (existingCatalog != null) {
            _state.value = CatalogState.Ready(catalog = existingCatalog, isRefreshing = true)
        }

        return try {
            val rawJson = api.fetchCatalogJson()
            val parsed = parser.parse(rawJson)
            if (parsed.uniqueStations.isEmpty()) {
                throw IllegalStateException("Catalog response contained no valid stations")
            }
            withContext(ioDispatcher) {
                runCatching { cacheStore.write(rawJson, clockMillis()) }
            }
            _state.value = CatalogState.Ready(catalog = parsed, isRefreshing = false)
            Result.success(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (existingCatalog != null) {
                _state.value = CatalogState.Ready(catalog = existingCatalog, isRefreshing = false)
            } else {
                _state.value = CatalogState.Error(e.message ?: "Network error")
            }
            Result.failure(e)
        }
    }
}
