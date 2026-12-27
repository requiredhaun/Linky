package app.linky.mobile.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linky.mobile.data.*
import app.linky.mobile.net.Providers
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@Composable
fun AnimeCatalogScreen(
    onOpenAnime: (ChannelRef) -> Unit,
    onSearchAnime: (String) -> Unit
) {
    var sort by remember { mutableStateOf("aniliberty") }
    var search by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<Video>>(emptyList()) }
    var page by remember { mutableIntStateOf(1) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    var generation by remember { mutableIntStateOf(0) }
    fun load(p: Int, append: Boolean) {
        if (append && (loading || loadingMore)) return
        val current = ++generation
        val category = sort
        scope.launch {
            if (append) loadingMore = true else loading = true
            val fetched = runCatching { Providers.animeCatalog(category, p, 24) }.getOrDefault(emptyList())
            if (generation != current) return@launch
            if (append) {
                val seen = items.map { it.key }.toSet()
                val fresh = fetched.filter { it.key !in seen }
                items = items + fresh
                hasMore = fresh.isNotEmpty()
            } else {
                items = fetched
                hasMore = fetched.isNotEmpty()
            }
            page = p
            loading = false
            loadingMore = false
        }
    }

    LaunchedEffect(sort) { load(1, false) }

    val loadMore by remember {
        derivedStateOf {
            val total = gridState.layoutInfo.totalItemsCount
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && last >= total - 6 && hasMore && !loading && !loadingMore
        }
    }
    LaunchedEffect(loadMore) { if (loadMore) load(page + 1, true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        SectionHeading("Каталог", "Аниме")
        Spacer(Modifier.height(10.dp))
        LinkySearchBar(
            value = search,
            onValueChange = { search = it },
            onSubmit = { if (search.isNotBlank()) onSearchAnime(search) },
            placeholder = "Найти аниме…"
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "top" to "Топ",
                "ongoing" to "Онгоинги",
                "released" to "Завершённые",
                "aniliberty" to "AniLiberty"
            ).forEach { (id, label) ->
                LinkyChip(label, selected = sort == id, onClick = { sort = id })
            }
        }
        Spacer(Modifier.height(12.dp))

        if (loading) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(6) { SkeletonBox(Modifier.fillMaxWidth().aspectRatio(0.70f)) }
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(bottom = 110.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(items, key = { it.key }) { v ->
                    AnimePosterCard(
                        video = v,
                        onClick = { onOpenAnime(ChannelRef.fromVideo(v)) }
                    )
                }
            }
        }
    }
}

@Composable
fun ChannelScreen(
    initialRef: ChannelRef,
    state: LinkyState,
    onBack: () -> Unit,
    onOpenVideo: (Video) -> Unit,
    onAddPlaylist: (Video) -> Unit
) {
    val context = LocalContext.current
    var ref by remember(initialRef.key) { mutableStateOf(initialRef) }
    var pageData by remember { mutableStateOf<ChannelPage?>(null) }
    var dubFilter by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var descExpanded by remember { mutableStateOf(false) }
    var dubMenuOpen by remember { mutableStateOf(false) }
    var seasonMenuOpen by remember { mutableStateOf(false) }
    val isAnime = ref.platform == "Аниме"
    val followed = state.isFollowed(ref)

    LaunchedEffect(ref.key, dubFilter) {
        loading = true
        error = ""
        runCatching { Providers.loadChannel(ref, 1, dubFilter) }
            .onSuccess {
                pageData = it
                state.cacheChannelFeed(ref, it.videos)
            }
            .onFailure { error = it.message ?: "Не удалось загрузить страницу" }
        loading = false
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top bar with Back + compact top-left Anime Dubbing & Season pickers!
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(LinkyColors.Control)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад", tint = LinkyColors.Text, modifier = Modifier.size(19.dp))
                }

                if (isAnime && pageData != null) {
                    val pd = pageData!!
                    if (pd.dubs.isNotEmpty()) {
                        Box {
                            Row(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(LinkyColors.Panel)
                                    .clickable { dubMenuOpen = true }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.Mic, null, tint = LinkyColors.Mint, modifier = Modifier.size(15.dp))
                                Text(
                                    pd.activeDub.ifBlank { "Озвучка" },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 140.dp)
                                )
                                Icon(Icons.Rounded.ArrowDropDown, null, tint = LinkyColors.Dim, modifier = Modifier.size(18.dp))
                            }
                            DropdownMenu(
                                expanded = dubMenuOpen,
                                onDismissRequest = { dubMenuOpen = false },
                                containerColor = LinkyColors.Pop
                            ) {
                                pd.dubs.forEach { d ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                d,
                                                color = if (d == pd.activeDub) LinkyColors.Mint else LinkyColors.Text,
                                                fontWeight = if (d == pd.activeDub) FontWeight.Bold else FontWeight.Medium
                                            )
                                        },
                                        onClick = {
                                            dubMenuOpen = false
                                            dubFilter = d
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (pd.seasons.size > 1) {
                        Box {
                            Row(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(LinkyColors.Panel)
                                    .clickable { seasonMenuOpen = true }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("Сезон", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = LinkyColors.Mint)
                                Icon(Icons.Rounded.ArrowDropDown, null, tint = LinkyColors.Dim, modifier = Modifier.size(18.dp))
                            }
                            DropdownMenu(
                                expanded = seasonMenuOpen,
                                onDismissRequest = { seasonMenuOpen = false },
                                containerColor = LinkyColors.Pop
                            ) {
                                pd.seasons.forEachIndexed { idx, s ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "${idx + 1}. ${s.name}${s.year?.let { " ($it)" } ?: ""}",
                                                color = if (s.id == pd.id) LinkyColors.Mint else LinkyColors.Text
                                            )
                                        },
                                        onClick = {
                                            seasonMenuOpen = false
                                            dubFilter = ""
                                            ref = ChannelRef("Аниме", s.id, s.name, avatar = pd.avatar)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Header
        item {
            val pd = pageData
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(width = if (isAnime) 96.dp else 72.dp, height = if (isAnime) 136.dp else 72.dp)
                        .clip(if (isAnime) RoundedCornerShape(10.dp) else CircleShape)
                        .background(LinkyColors.Panel),
                    contentAlignment = Alignment.Center
                ) {
                    val av = pd?.avatar?.ifBlank { ref.avatar } ?: ref.avatar
                    if (av.isNotBlank()) {
                        AsyncImage(model = av, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Text((ref.name.firstOrNull() ?: 'L').uppercase(), style = MaterialTheme.typography.headlineLarge, color = LinkyColors.Mint)
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(if (isAnime) "Аниме · серии и озвучки" else ref.platform, style = MaterialTheme.typography.labelSmall, color = LinkyColors.Mint)
                    Spacer(Modifier.height(4.dp))
                    Text(pd?.name ?: ref.name, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    val countTxt = pd?.totalVideos?.let { if (isAnime) "$it серий" else "$it видео" }.orEmpty()
                    if (countTxt.isNotBlank()) {
                        Text(countTxt, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (!pd?.description.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    pd.description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (descExpanded) 30 else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { descExpanded = !descExpanded }
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val firstEp = pd?.videos?.firstOrNull()
                if (firstEp != null) {
                    Button(
                        onClick = { onOpenVideo(firstEp) },
                        colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                        shape = RoundedCornerShape(9.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isAnime) "Смотреть с 1 серии" else "Смотреть", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
                Button(
                    onClick = { state.toggleFollow(pd?.let { ChannelRef(it.platform, it.id, it.name, it.url, it.avatar) } ?: ref) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (followed) LinkyColors.Panel else LinkyColors.Control,
                        contentColor = if (followed) LinkyColors.Mint else LinkyColors.Text
                    ),
                    shape = RoundedCornerShape(9.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(if (followed) "В подписках" else "Подписаться", fontSize = 13.sp)
                }
                val extUrl = pd?.url?.ifBlank { ref.url } ?: ref.url
                if (extUrl.startsWith("http")) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(LinkyColors.Control)
                            .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(extUrl))) } },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Открыть на сайте", tint = LinkyColors.Text, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        if (loading) {
            item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = LinkyColors.Mint, strokeWidth = 2.dp)
                }
            }
        } else if (error.isNotBlank()) {
            item {
                Text(error, color = LinkyColors.Danger, style = MaterialTheme.typography.bodyLarge)
            }
        } else if (isAnime) {
            // Compact episode grid!
            val eps = pageData?.videos.orEmpty()
            item {
                SectionHeading("Серии", "(${eps.size})")
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    eps.chunked(4).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            row.forEachIndexed { idx, ep ->
                                val epNum = Regex("""Серия\s+([\d.]+)""").find(ep.title)?.groupValues?.get(1) ?: "${idx + 1}"
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(LinkyColors.Panel)
                                        .clickable { onOpenVideo(ep) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(epNum, fontWeight = FontWeight.Bold, color = LinkyColors.Text, fontSize = 14.sp)
                                }
                            }
                            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        } else {
            items(pageData?.videos.orEmpty(), key = { it.key }) { vid ->
                VideoCard(
                    video = vid,
                    dense = state.prefs.denseCards,
                    onClick = { onOpenVideo(vid) },
                    onAddPlaylist = { onAddPlaylist(vid) }
                )
            }
        }
    }
}
