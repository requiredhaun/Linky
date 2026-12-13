package app.linky.mobile.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linky.mobile.R
import app.linky.mobile.data.*
import app.linky.mobile.net.Providers
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    state: LinkyState,
    onSearch: (String) -> Unit,
    onOpenVideo: (Video) -> Unit,
    onOpenChannel: (ChannelRef) -> Unit,
    onOpenAnimeCatalog: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onAddPlaylist: (Video) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var trendingAnime by remember { mutableStateOf<List<Video>>(emptyList()) }
    var loadingTrending by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        loadingTrending = true
        trendingAnime = runCatching { Providers.animeCatalog("top", 1, 12) }.getOrDefault(emptyList())
        loadingTrending = false
    }

    val continueList = remember(state.history) {
        state.history.filter { it.position > 5.0 && (it.video.duration <= 0 || it.position < it.video.duration - 15.0) }.take(8)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp)
    ) {
        // Expressive Asymmetric Hero Section with Ambient Glow + Halftone Dot Matrix
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, start = 18.dp, end = 18.dp)
            ) {
                HalftoneWaveCanvas(
                    enabled = state.prefs.dots && !state.prefs.ecoMode,
                    animate = !state.prefs.reducedMotion && !state.prefs.ecoMode,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(width = 210.dp, height = 190.dp)
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "ВИДЕО БЕЗ РЕКЛАМЫ",
                        fontFamily = UnboundedFamily,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = LinkyColors.Soft,
                        letterSpacing = 1.6.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = buildAnnotatedString {
                            append("Все видео\nв ")
                            withStyle(SpanStyle(color = LinkyColors.Mint)) { append("Linky") }
                        },
                        style = MaterialTheme.typography.displayLarge
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "YouTube, Rutube, VK Видео и 10 000+ аниме без рекламы и аккаунтов.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(0.86f)
                    )
                    Spacer(Modifier.height(18.dp))
                    LinkySearchBar(
                        value = query,
                        onValueChange = { query = it },
                        onSubmit = { if (query.isNotBlank()) onSearch(query) }
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinkyChip("Каталог Аниме", selected = true, onClick = onOpenAnimeCatalog)
                        listOf("Наруто", "Подкаст", "Игры", "Музыка", "Технологии").forEach { topic ->
                            LinkyChip(topic, selected = false, onClick = { onSearch(topic) })
                        }
                    }
                    if (state.searchHistory.isNotEmpty() && state.prefs.suggestions) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            state.searchHistory.take(6).forEach { recent ->
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(LinkyColors.Panel)
                                        .clickable { onSearch(recent) }
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(Icons.Rounded.History, null, tint = LinkyColors.Muted, modifier = Modifier.size(13.dp))
                                    Text(recent, style = MaterialTheme.typography.labelMedium, color = LinkyColors.Dim)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Continue watching
        if (continueList.isNotEmpty()) {
            item {
                Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                    SectionHeading("Продолжить", "просмотр")
                    Spacer(Modifier.height(12.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(continueList, key = { it.video.key }) { entry ->
                            val frac = if (entry.video.duration > 0) (entry.position / entry.video.duration).toFloat() else 0.1f
                            VideoCard(
                                video = entry.video,
                                progressFraction = frac,
                                dense = state.prefs.denseCards,
                                onClick = { onOpenVideo(entry.video) },
                                onChannelClick = { onOpenChannel(ChannelRef.fromVideo(entry.video)) },
                                onAddPlaylist = { onAddPlaylist(entry.video) },
                                modifier = Modifier.width(230.dp)
                            )
                        }
                    }
                }
            }
        }

        // Popular Anime strip
        item {
            Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                SectionHeading("Популярное", "аниме", actionLabel = "Каталог →", onAction = onOpenAnimeCatalog)
                Spacer(Modifier.height(12.dp))
                if (loadingTrending) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(4) { SkeletonBox(Modifier.size(width = 132.dp, height = 190.dp)) }
                    }
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(trendingAnime, key = { it.key }) { anime ->
                            AnimePosterCard(
                                video = anime,
                                onClick = { onOpenChannel(ChannelRef.fromVideo(anime)) },
                                modifier = Modifier.width(132.dp)
                            )
                        }
                    }
                }
            }
        }

        // Playlists preview
        if (state.playlists.isNotEmpty()) {
            item {
                Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                    SectionHeading("Ваши", "плейлисты")
                    Spacer(Modifier.height(12.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(state.playlists, key = { it.id }) { pl ->
                            Column(
                                modifier = Modifier
                                    .width(160.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(LinkyColors.Panel)
                                    .clickable { onOpenPlaylist(pl.id) }
                                    .padding(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(LinkyColors.Control),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val thumb = pl.items.firstOrNull()?.thumbnail
                                    if (!thumb.isNullOrBlank()) {
                                        AsyncImage(
                                            model = thumb,
                                            contentDescription = pl.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = LinkyColors.Mint, modifier = Modifier.size(28.dp))
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(pl.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${pl.items.size} видео", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // Recent history
        if (state.history.isNotEmpty()) {
            item {
                Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                    SectionHeading("Недавние")
                    Spacer(Modifier.height(12.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(state.history.take(10), key = { "rec-${it.video.key}" }) { entry ->
                            VideoCard(
                                video = entry.video,
                                dense = state.prefs.denseCards,
                                onClick = { onOpenVideo(entry.video) },
                                onChannelClick = { onOpenChannel(ChannelRef.fromVideo(entry.video)) },
                                onAddPlaylist = { onAddPlaylist(entry.video) },
                                modifier = Modifier.width(210.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SearchScreen(
    initialQuery: String,
    initialFilter: String,
    state: LinkyState,
    onOpenVideo: (Video) -> Unit,
    onOpenChannel: (ChannelRef) -> Unit,
    onAddPlaylist: (Video) -> Unit
) {
    var input by remember(initialQuery) { mutableStateOf(initialQuery) }
    var activeQuery by remember(initialQuery) { mutableStateOf(initialQuery) }
    var filter by remember(initialFilter) { mutableStateOf(initialFilter) }
    var results by remember { mutableStateOf<List<Video>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    fun runSearch(q: String, flt: String, p: Int, append: Boolean) {
        val clean = q.trim()
        if (clean.isBlank()) return
        scope.launch {
            if (append) loadingMore = true else {
                loading = true
                notice = ""
                hasMore = true
                state.recordSearch(clean)
            }
            val (items, errs) = Providers.searchAll(clean, state.prefs, flt, p)
            if (append) {
                val existing = results.map { it.key }.toSet()
                val fresh = items.filter { it.key !in existing }
                results = results + fresh
                hasMore = fresh.isNotEmpty()
            } else {
                results = items
                hasMore = items.isNotEmpty()
                if (errs.isNotEmpty()) notice = errs.joinToString(" · ")
            }
            page = p
            loading = false
            loadingMore = false
        }
    }

    LaunchedEffect(activeQuery, filter) {
        if (activeQuery.isNotBlank()) runSearch(activeQuery, filter, 1, false)
    }

    // Infinite scroll trigger
    val shouldLoadMore by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 4 && hasMore && !loading && !loadingMore
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore && activeQuery.isNotBlank()) {
            runSearch(activeQuery, filter, page + 1, true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        LinkySearchBar(
            value = input,
            onValueChange = { input = it },
            onSubmit = { activeQuery = input.trim() }
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Все", "Rutube", "Аниме", "YouTube", "VK Видео").forEach { plat ->
                LinkyChip(
                    label = plat,
                    selected = filter == plat,
                    onClick = { filter = plat }
                )
            }
        }
        if (notice.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                notice,
                style = MaterialTheme.typography.labelSmall,
                color = LinkyColors.Soft,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(LinkyColors.Panel)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }
        Spacer(Modifier.height(12.dp))

        if (loading) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(4) {
                    SkeletonBox(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                }
            }
        } else if (results.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (activeQuery.isBlank()) "Введите запрос или вставьте ссылку на видео"
                    else "Ничего не найдено по запросу «$activeQuery»",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                items(results, key = { it.key }) { vid ->
                    VideoCard(
                        video = vid,
                        dense = state.prefs.denseCards,
                        onClick = {
                            if (vid.platform == "Аниме") onOpenChannel(ChannelRef.fromVideo(vid))
                            else onOpenVideo(vid)
                        },
                        onChannelClick = { onOpenChannel(ChannelRef.fromVideo(vid)) },
                        onAddPlaylist = { onAddPlaylist(vid) }
                    )
                }
                if (loadingMore) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = LinkyColors.Mint, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }
}
