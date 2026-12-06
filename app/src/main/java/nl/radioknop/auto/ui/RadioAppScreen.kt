package nl.radioknop.auto.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nl.radioknop.auto.R
import nl.radioknop.auto.artwork.StationFaviconRepository
import nl.radioknop.auto.data.CatalogState
import nl.radioknop.auto.domain.Genre
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.Station

private const val COMPACT_RECENT_COUNT = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioAppScreen(
    uiState: MainUiState,
    onSelectStation: (Station, PlaybackContext) -> Unit,
    onSelectGenre: (String) -> Unit,
    onToggleShowAllRecent: () -> Unit,
    onOpenSearch: () -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onClearSearch: () -> Unit,
    onNavigateBack: () -> Unit,
    onTogglePlayStop: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onRetry: () -> Unit,
    faviconRepository: StationFaviconRepository? = null
) {
    val catalog = (uiState.catalogState as? CatalogState.Ready)?.catalog
    val selectedGenre = uiState.selectedGenreId?.let { catalog?.genreById(it) }

    Scaffold(
        topBar = {
            RadioknopTopBar(
                isSearchOpen = uiState.isSearchOpen,
                searchQuery = uiState.searchQuery,
                selectedGenre = selectedGenre,
                onOpenSearch = onOpenSearch,
                onSearchQueryChanged = onSearchQueryChanged,
                onClearSearch = onClearSearch,
                onNavigateBack = onNavigateBack
            )
        },
        bottomBar = {
            val activeStation = uiState.playback.activeStation
            if (activeStation != null) {
                NowPlayingBar(
                    playback = uiState.playback,
                    station = activeStation,
                    faviconRepository = faviconRepository,
                    onTogglePlayStop = onTogglePlayStop,
                    onSkipPrevious = onSkipPrevious,
                    onSkipNext = onSkipNext
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when {
                uiState.isSearchOpen -> {
                    SearchResultsList(
                        query = uiState.searchQuery,
                        results = uiState.searchResults,
                        activeStationId = uiState.playback.activeStation?.id,
                        isPlaying = uiState.playback.isPlaying,
                        faviconRepository = faviconRepository,
                        onSelectStation = { station ->
                            onSelectStation(station, PlaybackContext.Recent)
                        }
                    )
                }

                uiState.catalogState is CatalogState.Error && uiState.recentStations.isEmpty() -> {
                    OfflineErrorView(onRetry = onRetry)
                }

                uiState.catalogState is CatalogState.Loading && uiState.recentStations.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.status_connecting),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                selectedGenre != null -> {
                    GenreStationsList(
                        genre = selectedGenre,
                        activeStationId = uiState.playback.activeStation?.id,
                        isPlaying = uiState.playback.isPlaying,
                        faviconRepository = faviconRepository,
                        onSelectStation = { station ->
                            onSelectStation(station, PlaybackContext.GenreContext(selectedGenre.id))
                        }
                    )
                }

                else -> {
                    HomeBrowseList(
                        recentStations = uiState.recentStations,
                        showAllRecent = uiState.showAllRecent,
                        genres = catalog?.genres.orEmpty(),
                        isCatalogError = uiState.catalogState is CatalogState.Error,
                        activeStationId = uiState.playback.activeStation?.id,
                        isPlaying = uiState.playback.isPlaying,
                        faviconRepository = faviconRepository,
                        onSelectRecentStation = { station ->
                            onSelectStation(station, PlaybackContext.Recent)
                        },
                        onToggleShowAllRecent = onToggleShowAllRecent,
                        onSelectGenre = onSelectGenre,
                        onRetry = onRetry
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadioknopTopBar(
    isSearchOpen: Boolean,
    searchQuery: String,
    selectedGenre: Genre?,
    onOpenSearch: () -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onClearSearch: () -> Unit,
    onNavigateBack: () -> Unit
) {
    if (isSearchOpen) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            navigationIcon = {
                IconButton(onClick = onNavigateBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.navigate_back)
                    )
                }
            },
            title = {
                TextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChanged,
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            },
            actions = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = onClearSearch) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.clear_search)
                        )
                    }
                }
            }
        )
    } else {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            navigationIcon = {
                if (selectedGenre != null) {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.navigate_back)
                        )
                    }
                }
            },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectedGenre == null) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_radioknop_logo),
                            contentDescription = null,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(6.dp))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Text(
                        text = selectedGenre?.displayName ?: stringResource(R.string.app_name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            actions = {
                IconButton(onClick = onOpenSearch) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = stringResource(R.string.search_action)
                    )
                }
            }
        )
    }
}

@Composable
private fun HomeBrowseList(
    recentStations: List<Station>,
    showAllRecent: Boolean,
    genres: List<Genre>,
    isCatalogError: Boolean,
    activeStationId: String?,
    isPlaying: Boolean,
    faviconRepository: StationFaviconRepository?,
    onSelectRecentStation: (Station) -> Unit,
    onToggleShowAllRecent: () -> Unit,
    onSelectGenre: (String) -> Unit,
    onRetry: () -> Unit
) {
    val visibleRecent = if (showAllRecent) recentStations else recentStations.take(COMPACT_RECENT_COUNT)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        if (recentStations.isNotEmpty()) {
            item(key = "header_recent") {
                SectionHeader(title = stringResource(R.string.tab_recent))
            }
            items(visibleRecent, key = { "recent_${it.id}" }) { station ->
                StationRow(
                    station = station,
                    isActive = station.id == activeStationId,
                    isPlaying = station.id == activeStationId && isPlaying,
                    faviconRepository = faviconRepository,
                    onClick = { onSelectRecentStation(station) }
                )
            }
            if (recentStations.size > COMPACT_RECENT_COUNT) {
                item(key = "toggle_recent") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        TextButton(onClick = onToggleShowAllRecent) {
                            Text(
                                text = if (showAllRecent) {
                                    stringResource(R.string.show_less_recent)
                                } else {
                                    stringResource(R.string.show_all_recent, recentStations.size)
                                }
                            )
                        }
                    }
                }
            }
            item(key = "divider_sections") {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            }
        }

        if (genres.isNotEmpty()) {
            item(key = "header_genres") {
                SectionHeader(title = stringResource(R.string.tab_genres))
            }
            items(genres, key = { "genre_${it.id}" }) { genre ->
                GenreRow(
                    genre = genre,
                    onClick = { onSelectGenre(genre.id) }
                )
            }
        } else if (isCatalogError) {
            item(key = "catalog_error_inline") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.error_network_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = onRetry) {
                        Text(text = stringResource(R.string.retry_action))
                    }
                }
            }
        }
    }
}

@Composable
private fun GenreStationsList(
    genre: Genre,
    activeStationId: String?,
    isPlaying: Boolean,
    faviconRepository: StationFaviconRepository?,
    onSelectStation: (Station) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        items(genre.stations, key = { "station_${genre.id}_${it.id}" }) { station ->
            StationRow(
                station = station,
                isActive = station.id == activeStationId,
                isPlaying = station.id == activeStationId && isPlaying,
                faviconRepository = faviconRepository,
                onClick = { onSelectStation(station) }
            )
        }
    }
}

@Composable
private fun SearchResultsList(
    query: String,
    results: List<Station>,
    activeStationId: String?,
    isPlaying: Boolean,
    faviconRepository: StationFaviconRepository?,
    onSelectStation: (Station) -> Unit
) {
    if (query.isBlank()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Text(
                text = stringResource(R.string.search_hint),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    if (results.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Text(
                text = stringResource(R.string.no_search_results),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        items(results, key = { "search_${it.id}" }) { station ->
            StationRow(
                station = station,
                isActive = station.id == activeStationId,
                isPlaying = station.id == activeStationId && isPlaying,
                faviconRepository = faviconRepository,
                onClick = { onSelectStation(station) }
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    )
}

@Composable
private fun StationRow(
    station: Station,
    isActive: Boolean,
    isPlaying: Boolean,
    faviconRepository: StationFaviconRepository?,
    onClick: () -> Unit
) {
    val backgroundColor = if (isActive) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        Color.Transparent
    }
    val playingLabel = stringResource(R.string.status_playing)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(backgroundColor)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics {
                if (isPlaying) {
                    contentDescription = "${station.name}, $playingLabel"
                }
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        StationFaviconImage(
            website = station.website,
            faviconRepository = faviconRepository,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = station.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (station.description.isNotBlank()) {
                Text(
                    text = station.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (isPlaying) {
            Spacer(modifier = Modifier.width(12.dp))
            Icon(
                imageVector = Icons.Filled.Radio,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun GenreRow(
    genre: Genre,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = genre.displayName,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = pluralStringResource(R.plurals.station_count, genre.stations.size, genre.stations.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun NowPlayingBar(
    playback: PlaybackUiState,
    station: Station,
    faviconRepository: StationFaviconRepository?,
    onTogglePlayStop: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit
) {
    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 4.dp,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!playback.errorMessage.isNullOrBlank()) {
                Text(
                    text = playback.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PreviewCoverImage(
                    artworkUri = playback.artworkUri,
                    fallbackWebsite = station.website,
                    faviconRepository = faviconRepository,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = station.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when {
                        playback.isConnecting -> stringResource(R.string.status_connecting)
                        !playback.liveTrackTitle.isNullOrBlank() -> playback.liveTrackTitle
                        playback.isPlaying -> stringResource(R.string.status_playing)
                        else -> stringResource(R.string.status_stopped)
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = onSkipPrevious,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipPrevious,
                        contentDescription = stringResource(R.string.action_previous)
                    )
                }
                IconButton(
                    onClick = onTogglePlayStop,
                    modifier = Modifier.size(48.dp)
                ) {
                    val active = playback.isPlaying || playback.isConnecting
                    Icon(
                        imageVector = if (active) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (active) R.string.action_stop else R.string.action_play
                        )
                    )
                }
                IconButton(
                    onClick = onSkipNext,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = stringResource(R.string.action_next)
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineErrorView(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.error_network_title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(onClick = onRetry) {
            Text(text = stringResource(R.string.retry_action))
        }
    }
}
