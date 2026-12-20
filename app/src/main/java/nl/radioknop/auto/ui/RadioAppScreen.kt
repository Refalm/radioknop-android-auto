package nl.radioknop.auto.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nl.radioknop.auto.BuildConfig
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
    onOpenStationInfo: () -> Unit = {},
    onDismissStationInfo: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onSetAutoPlayOnOpen: (Boolean) -> Unit = {},
    onSetFetchArtwork: (Boolean) -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onDismissAbout: () -> Unit = {},
    onRetry: () -> Unit,
    faviconRepository: StationFaviconRepository? = null
) {
    val catalog = (uiState.catalogState as? CatalogState.Ready)?.catalog
    val selectedGenre = uiState.selectedGenreId?.let { catalog?.genreById(it) }
    val activeStation = uiState.playback.activeStation
    val effectiveFaviconRepository = if (uiState.fetchArtwork) faviconRepository else null

    Scaffold(
        topBar = {
            RadioknopTopBar(
                isSettingsOpen = uiState.isSettingsOpen,
                isSearchOpen = uiState.isSearchOpen,
                searchQuery = uiState.searchQuery,
                selectedGenre = selectedGenre,
                onOpenSearch = onOpenSearch,
                onOpenSettings = onOpenSettings,
                onSearchQueryChanged = onSearchQueryChanged,
                onClearSearch = onClearSearch,
                onNavigateBack = onNavigateBack
            )
        },
        bottomBar = {
            if (!uiState.isSettingsOpen && activeStation != null) {
                NowPlayingBar(
                    playback = uiState.playback,
                    station = activeStation,
                    faviconRepository = effectiveFaviconRepository,
                    onOpenStationInfo = onOpenStationInfo,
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
                uiState.isSettingsOpen -> {
                    SettingsContent(
                        autoPlayOnOpen = uiState.autoPlayOnOpen,
                        fetchArtwork = uiState.fetchArtwork,
                        onSetAutoPlayOnOpen = onSetAutoPlayOnOpen,
                        onSetFetchArtwork = onSetFetchArtwork,
                        onOpenAbout = onOpenAbout
                    )
                }

                uiState.isSearchOpen -> {
                    SearchResultsList(
                        query = uiState.searchQuery,
                        results = uiState.searchResults,
                        activeStationId = uiState.playback.activeStation?.id,
                        isPlaying = uiState.playback.isPlaying,
                        faviconRepository = effectiveFaviconRepository,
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
                        faviconRepository = effectiveFaviconRepository,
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
                        faviconRepository = effectiveFaviconRepository,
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

    if (uiState.isStationInfoOpen && activeStation != null) {
        StationInfoBottomSheet(
            playback = uiState.playback,
            station = activeStation,
            faviconRepository = effectiveFaviconRepository,
            onDismiss = onDismissStationInfo
        )
    }

    if (uiState.isAboutOpen) {
        AboutAppBottomSheet(onDismiss = onDismissAbout)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadioknopTopBar(
    isSettingsOpen: Boolean,
    isSearchOpen: Boolean,
    searchQuery: String,
    selectedGenre: Genre?,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onClearSearch: () -> Unit,
    onNavigateBack: () -> Unit
) {
    if (isSettingsOpen) {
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
                Text(
                    text = stringResource(R.string.settings_title),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold
                )
            }
        )
        return
    }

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
                if (selectedGenre == null) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = stringResource(R.string.settings_action)
                        )
                    }
                }
            }
        )
    }
}

@Composable
private fun SettingsContent(
    autoPlayOnOpen: Boolean,
    fetchArtwork: Boolean,
    onSetAutoPlayOnOpen: (Boolean) -> Unit,
    onSetFetchArtwork: (Boolean) -> Unit,
    onOpenAbout: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(vertical = 8.dp)
    ) {
        SwitchSettingsItem(
            title = stringResource(R.string.settings_autoplay_title),
            summary = stringResource(R.string.settings_autoplay_summary),
            checked = autoPlayOnOpen,
            onCheckedChange = onSetAutoPlayOnOpen
        )
        SwitchSettingsItem(
            title = stringResource(R.string.settings_artwork_title),
            summary = stringResource(R.string.settings_artwork_summary),
            checked = fetchArtwork,
            onCheckedChange = onSetFetchArtwork
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        ListItem(
            headlineContent = {
                Text(
                    text = stringResource(R.string.about_action),
                    style = MaterialTheme.typography.bodyLarge
                )
            },
            supportingContent = {
                Text(
                    text = stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            leadingContent = {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onOpenAbout)
        )
    }
}

@Composable
private fun SwitchSettingsItem(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge
            )
        },
        supportingContent = {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = null
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
    )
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
    onOpenStationInfo: () -> Unit,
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
                        .clickable(
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.station_info_open),
                            onClick = onOpenStationInfo
                        )
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.station_info_open),
                            onClick = onOpenStationInfo
                        )
                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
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
                    Column(modifier = Modifier.weight(1f)) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StationInfoBottomSheet(
    playback: PlaybackUiState,
    station: Station,
    faviconRepository: StationFaviconRepository?,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val copiedMessage = stringResource(R.string.copied_to_clipboard)
    val titleLabel = stringResource(R.string.station_info_now_playing_label)
    val streamUrlLabel = stringResource(R.string.station_info_stream_url_label)
    val websiteLabel = stringResource(R.string.station_info_website_label)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                StationInfoArtwork(
                    artworkUri = playback.artworkUri,
                    website = station.website,
                    faviconRepository = faviconRepository,
                    badgeBorderColor = MaterialTheme.colorScheme.surface
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = 2.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = station.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (station.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        SelectionContainer {
                            Text(
                                text = station.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            val liveTitle = playback.liveTrackTitle?.takeIf { it.isNotBlank() }
            val fallbackStatus = stringResource(
                when {
                    playback.isConnecting -> R.string.status_connecting
                    playback.isPlaying -> R.string.status_playing
                    else -> R.string.status_stopped
                }
            )
            val titleDisplayText = liveTitle ?: fallbackStatus
            StationInfoCard(
                label = titleLabel,
                value = titleDisplayText,
                isValueMuted = liveTitle == null,
                selectable = liveTitle != null,
                actions = {
                    if (liveTitle != null) {
                        IconButton(
                            onClick = {
                                copyToClipboard(
                                    context = context,
                                    label = titleLabel,
                                    text = liveTitle,
                                    copiedMessage = copiedMessage
                                )
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = stringResource(R.string.action_copy_title),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            )

            StationInfoCard(
                label = streamUrlLabel,
                value = station.streamUrl,
                monospace = true,
                selectable = true,
                actions = {
                    IconButton(
                        onClick = {
                            copyToClipboard(
                                context = context,
                                label = streamUrlLabel,
                                text = station.streamUrl,
                                copiedMessage = copiedMessage
                            )
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.action_copy_stream_url),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )

            val website = station.website.trim()
            if (website.isNotEmpty()) {
                val canOpenWebsite = remember(website) { parseSafeWebsiteUri(website) != null }
                StationInfoCard(
                    label = websiteLabel,
                    value = website,
                    isLink = canOpenWebsite,
                    selectable = !canOpenWebsite,
                    onValueClick = if (canOpenWebsite) {
                        { openWebsiteInBrowser(context, website) }
                    } else {
                        null
                    },
                    onValueClickLabel = if (canOpenWebsite) {
                        stringResource(R.string.action_open_website)
                    } else {
                        null
                    },
                    actions = {
                        if (canOpenWebsite) {
                            IconButton(
                                onClick = { openWebsiteInBrowser(context, website) }
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = stringResource(R.string.action_open_website),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                copyToClipboard(
                                    context = context,
                                    label = websiteLabel,
                                    text = website,
                                    copiedMessage = copiedMessage
                                )
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = stringResource(R.string.action_copy_website),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutAppBottomSheet(
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val copiedMessage = stringResource(R.string.copied_to_clipboard)
    val websiteLabel = stringResource(R.string.station_info_website_label)
    val telegramLabel = stringResource(R.string.about_telegram_label)
    val githubLabel = stringResource(R.string.about_github_label)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_radioknop_logo),
                    contentDescription = null,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            StationInfoCard(
                label = websiteLabel,
                value = RADIOKNOP_WEBSITE_URL,
                isLink = true,
                onValueClick = { openWebsiteInBrowser(context, RADIOKNOP_WEBSITE_URL) },
                onValueClickLabel = stringResource(R.string.action_open_website),
                actions = {
                    IconButton(
                        onClick = { openWebsiteInBrowser(context, RADIOKNOP_WEBSITE_URL) }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.action_open_website),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            copyToClipboard(
                                context = context,
                                label = websiteLabel,
                                text = RADIOKNOP_WEBSITE_URL,
                                copiedMessage = copiedMessage
                            )
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.action_copy_website),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )

            StationInfoCard(
                label = telegramLabel,
                value = RADIOKNOP_TELEGRAM_URL,
                isLink = true,
                onValueClick = { openWebsiteInBrowser(context, RADIOKNOP_TELEGRAM_URL) },
                onValueClickLabel = stringResource(R.string.action_open_telegram),
                actions = {
                    IconButton(
                        onClick = { openWebsiteInBrowser(context, RADIOKNOP_TELEGRAM_URL) }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.action_open_telegram),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            copyToClipboard(
                                context = context,
                                label = telegramLabel,
                                text = RADIOKNOP_TELEGRAM_URL,
                                copiedMessage = copiedMessage
                            )
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.action_copy_telegram),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )

            StationInfoCard(
                label = githubLabel,
                value = RADIOKNOP_GITHUB_URL,
                isLink = true,
                onValueClick = { openWebsiteInBrowser(context, RADIOKNOP_GITHUB_URL) },
                onValueClickLabel = stringResource(R.string.action_open_github),
                actions = {
                    IconButton(
                        onClick = { openWebsiteInBrowser(context, RADIOKNOP_GITHUB_URL) }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.action_open_github),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            copyToClipboard(
                                context = context,
                                label = githubLabel,
                                text = RADIOKNOP_GITHUB_URL,
                                copiedMessage = copiedMessage
                            )
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.action_copy_github),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun StationInfoCard(
    label: String,
    value: String,
    isValueMuted: Boolean = false,
    monospace: Boolean = false,
    isLink: Boolean = false,
    selectable: Boolean = false,
    onValueClick: (() -> Unit)? = null,
    onValueClickLabel: String? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (onValueClick != null) {
                            Modifier.clickable(
                                role = Role.Button,
                                onClickLabel = onValueClickLabel,
                                onClick = onValueClick
                            )
                        } else {
                            Modifier
                        }
                    )
                    .padding(end = 6.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(2.dp))
                val valueTextColor = when {
                    isLink -> MaterialTheme.colorScheme.primary
                    isValueMuted -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                }
                val valueStyle = if (monospace) {
                    MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                } else {
                    MaterialTheme.typography.bodyMedium
                }
                val renderValue: @Composable () -> Unit = {
                    Text(
                        text = value,
                        style = valueStyle,
                        color = valueTextColor,
                        textDecoration = if (isLink) TextDecoration.Underline else TextDecoration.None
                    )
                }
                if (selectable) {
                    SelectionContainer { renderValue() }
                } else {
                    renderValue()
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = actions
            )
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
