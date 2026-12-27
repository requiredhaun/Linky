package app.linky.mobile.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linky.mobile.R
import app.linky.mobile.data.*
import kotlinx.coroutines.delay
import java.util.UUID

data class ToastItem(val id: String, val message: String, val isError: Boolean)

data class TabSession(
    val id: String,
    val backStack: List<NavRoute>,
    val pinned: Boolean = false
) {
    val current: NavRoute get() = backStack.lastOrNull() ?: NavRoute.Home
    val title: String
        get() = when (val r = current) {
            NavRoute.Home -> "Главная"
            is NavRoute.Search -> if (r.query.isBlank()) "Поиск" else "Поиск: ${r.query}"
            NavRoute.AnimeCatalog -> "Каталог Аниме"
            NavRoute.Library -> "Медиатека"
            is NavRoute.PlaylistDetail -> "Плейлист"
            NavRoute.Subscriptions -> "Подписки"
            is NavRoute.Channel -> r.ref.name
            is NavRoute.Watch -> r.video.title
            NavRoute.Settings -> "Настройки"
        }
}

@Stable
class LinkyState(context: Context) {
    private val db = LinkyDatabase(context.applicationContext)
    init { db.preserveLibrary() }
    var prefs by mutableStateOf(db.loadPrefs())
        private set
    var history by mutableStateOf(db.loadHistory().filter { it.video.platform == "Аниме" })
        private set
    var likes by mutableStateOf(db.loadLikes().filter { it.platform == "Аниме" })
        private set
    var playlists by mutableStateOf(db.loadPlaylists().mapNotNull { list ->
        val anime = list.items.filter { it.platform == "Аниме" }
        if (anime.isEmpty() && list.items.isNotEmpty()) null else list.copy(items = anime)
    })
        private set
    var channels by mutableStateOf(db.loadChannels().filter { it.platform == "Аниме" })
        private set
    var searchHistory by mutableStateOf(db.loadSearchHistory())
        private set

    var tabs by mutableStateOf(listOf(TabSession(UUID.randomUUID().toString(), listOf(NavRoute.Home))))
        private set
    var activeTabId by mutableStateOf(tabs.first().id)
        private set

    var toasts by mutableStateOf<List<ToastItem>>(emptyList())
        private set

    private val channelFeedMap = mutableMapOf<String, List<Video>>()

    val activeTab: TabSession
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    val currentRoute: NavRoute
        get() = activeTab.current

    fun navigate(route: NavRoute) {
        if (route is NavRoute.Watch && route.video.id.endsWith("_0")) {
            navigate(NavRoute.Channel(ChannelRef.fromVideo(route.video)))
            return
        }
        tabs = tabs.map { t ->
            if (t.id == activeTabId) {
                val top = t.backStack.lastOrNull()
                if (top == route) t else t.copy(backStack = (t.backStack + route).takeLast(25))
            } else t
        }
    }

    fun switchRoot(route: NavRoute) {
        tabs = tabs.map { t ->
            if (t.id == activeTabId) t.copy(backStack = listOf(route)) else t
        }
    }

    fun goBack(): Boolean {
        val cur = activeTab
        if (cur.backStack.size > 1) {
            tabs = tabs.map { t ->
                if (t.id == cur.id) t.copy(backStack = t.backStack.dropLast(1)) else t
            }
            return true
        }
        if (cur.current != NavRoute.Home) {
            switchRoot(NavRoute.Home)
            return true
        }
        return false
    }

    fun newTab(route: NavRoute = NavRoute.Home) {
        val t = TabSession(UUID.randomUUID().toString(), listOf(route))
        tabs = tabs + t
        activeTabId = t.id
    }

    fun selectTab(id: String) {
        if (tabs.any { it.id == id }) activeTabId = id
    }

    fun closeTab(id: String) {
        val target = tabs.firstOrNull { it.id == id } ?: return
        if (target.pinned) return
        val next = tabs.filter { it.id != id }
        if (next.isEmpty()) {
            val fresh = TabSession(UUID.randomUUID().toString(), listOf(NavRoute.Home))
            tabs = listOf(fresh)
            activeTabId = fresh.id
        } else {
            tabs = next
            if (activeTabId == id) activeTabId = next.last().id
        }
    }

    fun togglePinTab(id: String) {
        tabs = tabs.map { if (it.id == id) it.copy(pinned = !it.pinned) else it }
            .sortedByDescending { it.pinned }
    }

    fun updatePrefs(transform: (AppPrefs) -> AppPrefs) {
        prefs = transform(prefs)
        db.savePrefs(prefs)
    }

    fun recordSearch(q: String) {
        if (!prefs.saveSearchHistory) return
        val clean = q.trim()
        if (clean.isBlank()) return
        searchHistory = (listOf(clean) + searchHistory.filterNot { it.equals(clean, ignoreCase = true) }).take(24)
        db.saveSearchHistory(searchHistory)
    }

    fun clearSearchHistory() {
        searchHistory = emptyList()
        db.saveSearchHistory(emptyList())
        notify("История поиска очищена")
    }

    fun isLiked(video: Video): Boolean = likes.any { it.key == video.key }

    fun toggleLike(video: Video) {
        likes = if (isLiked(video)) {
            notify("Убрано из понравившихся")
            likes.filterNot { it.key == video.key }
        } else {
            notify("Добавлено в понравившиеся")
            listOf(video) + likes
        }
        db.saveLikes(likes)
    }

    fun isFollowed(ref: ChannelRef): Boolean = channels.any { it.key == ref.key }

    fun toggleFollow(ref: ChannelRef) {
        channels = if (isFollowed(ref)) {
            notify("Вы отписались от ${ref.name}")
            channels.filterNot { it.key == ref.key }
        } else {
            notify("Вы подписались на ${ref.name}")
            listOf(ref) + channels
        }
        db.saveChannels(channels)
    }

    fun recordHistory(video: Video, posSec: Double, done: Boolean) {
        val pos = if (done) 0.0 else posSec.coerceAtLeast(0.0)
        val entry = HistoryEntry(video, System.currentTimeMillis(), pos)
        history = (listOf(entry) + history.filterNot { it.video.key == video.key }).take(120)
        db.saveHistory(history)
    }

    fun savedPosition(video: Video): Double =
        history.firstOrNull { it.video.key == video.key }?.position ?: 0.0

    fun clearHistory() {
        history = emptyList()
        db.saveHistory(emptyList())
        notify("История просмотров очищена")
    }

    fun createPlaylist(title: String): Playlist {
        val pl = Playlist(UUID.randomUUID().toString(), title, emptyList())
        playlists = listOf(pl) + playlists
        db.savePlaylists(playlists)
        notify("Создан плейлист «$title»")
        return pl
    }

    fun renamePlaylist(id: String, title: String) {
        playlists = playlists.map { if (it.id == id) it.copy(title = title) else it }
        db.savePlaylists(playlists)
    }

    fun deletePlaylist(id: String) {
        playlists = playlists.filterNot { it.id == id }
        db.savePlaylists(playlists)
        notify("Плейлист удалён")
    }

    fun addToPlaylist(playlistId: String, video: Video) {
        playlists = playlists.map { pl ->
            if (pl.id == playlistId && pl.items.none { it.key == video.key }) {
                notify("Добавлено в «${pl.title}»")
                pl.copy(items = pl.items + video)
            } else pl
        }
        db.savePlaylists(playlists)
    }

    fun removeFromPlaylist(playlistId: String, videoKey: String) {
        playlists = playlists.map { pl ->
            if (pl.id == playlistId) pl.copy(items = pl.items.filterNot { it.key == videoKey }) else pl
        }
        db.savePlaylists(playlists)
    }

    fun moveInPlaylist(playlistId: String, from: Int, to: Int) {
        playlists = playlists.map { pl ->
            if (pl.id == playlistId && from in pl.items.indices && to in pl.items.indices) {
                val mut = pl.items.toMutableList()
                val item = mut.removeAt(from)
                mut.add(to, item)
                pl.copy(items = mut)
            } else pl
        }
        db.savePlaylists(playlists)
    }

    fun cacheChannelFeed(ref: ChannelRef, videos: List<Video>) {
        if (videos.isNotEmpty()) channelFeedMap[ref.key] = videos
    }

    fun getChannelFeed(ref: ChannelRef): List<Video> = channelFeedMap[ref.key].orEmpty()

    fun exportBackupJson(): String = db.exportJson(prefs, likes, playlists, channels)

    fun resetAll() {
        db.resetAll()
        prefs = AppPrefs()
        history = emptyList()
        likes = emptyList()
        playlists = emptyList()
        channels = emptyList()
        searchHistory = emptyList()
        notify("Все данные сброшены")
    }

    fun notify(message: String, isError: Boolean = false) {
        val item = ToastItem(UUID.randomUUID().toString(), message, isError)
        toasts = (toasts + item).takeLast(3)
    }

    fun dismissToast(id: String) {
        toasts = toasts.filterNot { it.id == id }
    }
}

@Composable
fun LinkyApp(
    state: LinkyState,
    inPipMode: Boolean,
    isFullscreen: Boolean,
    pendingDeepLink: Video?,
    onDeepLinkConsumed: () -> Unit,
    onToggleFullscreen: (Boolean) -> Unit,
    onRequestPip: () -> Unit,
    onPlayingStateChange: (Boolean) -> Unit
) {
    var tabsModalOpen by remember { mutableStateOf(false) }
    var playlistTargetVideo by remember { mutableStateOf<Video?>(null) }

    // Open incoming shared/deep-linked video automatically
    LaunchedEffect(pendingDeepLink) {
        if (pendingDeepLink != null) {
            if (pendingDeepLink.id.endsWith("_0")) state.navigate(NavRoute.Channel(ChannelRef.fromVideo(pendingDeepLink)))
            else state.navigate(NavRoute.Watch(pendingDeepLink))
            onDeepLinkConsumed()
        }
    }

    // Silent GitHub release check on startup
    LaunchedEffect(Unit) {
        if (state.prefs.autoAppUpdate) {
            delay(15000)
            runCatching { AppUpdateManager.checkLatest() }.onSuccess { info ->
                if (info.hasUpdate) {
                    state.notify("Доступно обновление Linky v${info.latest} (см. Настройки → Обновления)")
                }
            }
        }
    }

    // Auto-dismiss non-error toasts
    LaunchedEffect(state.toasts) {
        val firstNonErr = state.toasts.firstOrNull { !it.isError }
        if (firstNonErr != null) {
            delay(3800)
            state.dismissToast(firstNonErr.id)
        }
    }

    val route = state.currentRoute
    val isWatch = route is NavRoute.Watch

    BackHandler(enabled = isFullscreen || state.activeTab.backStack.size > 1 || route != NavRoute.Home) {
        if (isFullscreen) onToggleFullscreen(false)
        else state.goBack()
    }

    // Reset playing state when leaving Watch screen
    LaunchedEffect(isWatch) {
        if (!isWatch) {
            onPlayingStateChange(false)
            if (isFullscreen) onToggleFullscreen(false)
        }
    }

    val glowAccent = when (route) {
        NavRoute.AnimeCatalog -> Color(0xFFA2F5DC)
        NavRoute.Settings -> LinkyColors.Soft
        else -> LinkyColors.Mint
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LinkyColors.Base)
    ) {
        // Subtle Ambient Glow behind all non-fullscreen screens
        if (!inPipMode && !isFullscreen) {
            AmbientGlowLayer(
                enabled = state.prefs.glow && !state.prefs.ecoMode,
                accent = glowAccent
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (!inPipMode && !isFullscreen) Modifier.statusBarsPadding() else Modifier)
        ) {
            // Compact Top Bar with Tab Switcher (hidden in Watch, Fullscreen & PiP)
            if (!isWatch && !inPipMode && !isFullscreen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.clickable { state.switchRoot(NavRoute.Home) }
                    ) {
                        Image(
                            painter = painterResource(R.drawable.linky_logo),
                            contentDescription = "Linky",
                            modifier = Modifier.size(24.dp).clip(RoundedCornerShape(6.dp))
                        )
                        Text(
                            "Linky",
                            fontFamily = UnboundedFamily,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                            color = LinkyColors.Text
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        // Tabs button [N]
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .widthIn(min = 34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(LinkyColors.Panel)
                                .border(1.dp, LinkyColors.Line, RoundedCornerShape(8.dp))
                                .clickable { tabsModalOpen = true }
                                .padding(horizontal = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "${state.tabs.size}",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = LinkyColors.Mint
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(LinkyColors.Panel)
                                .border(1.dp, LinkyColors.Line, RoundedCornerShape(8.dp))
                                .clickable { state.newTab(NavRoute.Search()) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Add, "Новая вкладка", tint = LinkyColors.Text, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Active Route Content
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (route) {
                    NavRoute.Home -> HomeScreen(
                        state = state,
                        onSearch = { q -> state.navigate(NavRoute.Search(q)) },
                        onOpenVideo = { v -> state.navigate(NavRoute.Watch(v)) },
                        onOpenChannel = { c -> state.navigate(NavRoute.Channel(c)) },
                        onOpenAnimeCatalog = { state.switchRoot(NavRoute.AnimeCatalog) },
                        onOpenPlaylist = { id -> state.navigate(NavRoute.PlaylistDetail(id)) },
                        onAddPlaylist = { v -> playlistTargetVideo = v }
                    )
                    is NavRoute.Search -> SearchScreen(
                        initialQuery = route.query,
                        initialFilter = route.filter,
                        state = state,
                        onOpenVideo = { v -> state.navigate(NavRoute.Watch(v)) },
                        onOpenChannel = { c -> state.navigate(NavRoute.Channel(c)) },
                        onAddPlaylist = { v -> playlistTargetVideo = v }
                    )
                    NavRoute.AnimeCatalog -> AnimeCatalogScreen(
                        onOpenAnime = { ref -> state.navigate(NavRoute.Channel(ref)) },
                        onSearchAnime = { q -> state.navigate(NavRoute.Search(q, "Аниме")) }
                    )
                    NavRoute.Library -> LibraryScreen(
                        state = state,
                        onOpenVideo = { v -> state.navigate(NavRoute.Watch(v)) },
                        onOpenPlaylist = { id -> state.navigate(NavRoute.PlaylistDetail(id)) },
                        onOpenChannel = { c -> state.navigate(NavRoute.Channel(c)) },
                        onAddPlaylist = { v -> playlistTargetVideo = v }
                    )
                    is NavRoute.PlaylistDetail -> PlaylistDetailScreen(
                        playlistId = route.playlistId,
                        state = state,
                        onBack = { state.goBack() },
                        onPlayVideo = { v, plId -> state.navigate(NavRoute.Watch(v, 0.0, plId)) }
                    )
                    NavRoute.Subscriptions -> LibraryScreen(
                        state = state,
                        onOpenVideo = { v -> state.navigate(NavRoute.Watch(v)) },
                        onOpenPlaylist = { id -> state.navigate(NavRoute.PlaylistDetail(id)) },
                        onOpenChannel = { c -> state.navigate(NavRoute.Channel(c)) },
                        onAddPlaylist = { v -> playlistTargetVideo = v }
                    )
                    is NavRoute.Channel -> ChannelScreen(
                        initialRef = route.ref,
                        state = state,
                        onBack = { state.goBack() },
                        onOpenVideo = { v -> state.navigate(NavRoute.Watch(v)) },
                        onAddPlaylist = { v -> playlistTargetVideo = v }
                    )
                    is NavRoute.Watch -> PlayerScreen(
                        initialVideo = route.video,
                        startSec = route.startSec,
                        playlistId = route.playlistId,
                        inPipMode = inPipMode,
                        isFullscreen = isFullscreen,
                        state = state,
                        onBack = { state.goBack() },
                        onToggleFullscreen = onToggleFullscreen,
                        onRequestPip = onRequestPip,
                        onPlayingChanged = onPlayingStateChange,
                        onOpenVideo = { v, sec, pl -> state.navigate(NavRoute.Watch(v, sec, pl)) },
                        onOpenChannel = { c -> state.navigate(NavRoute.Channel(c)) },
                        onAddPlaylist = { v -> playlistTargetVideo = v }
                    )
                    NavRoute.Settings -> SettingsScreen(state = state)
                }
            }

            // Bottom Navigation Rail (#000000 matching desktop sidebar!)
            if (!inPipMode && !isFullscreen) {
                LinkyBottomBar(
                    current = route,
                    onSelect = { target -> state.switchRoot(target) }
                )
            }
        }

        // Toast notifications stack
        if (!inPipMode && state.toasts.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (isFullscreen) 18.dp else 76.dp, start = 16.dp, end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.toasts.forEach { t ->
                    AnimatedVisibility(visible = true, enter = fadeIn(), exit = fadeOut()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(LinkyColors.Pop)
                                .border(1.dp, if (t.isError) LinkyColors.Danger else LinkyColors.Line, RoundedCornerShape(10.dp))
                                .clickable { state.dismissToast(t.id) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                t.message,
                                fontSize = 13.sp,
                                color = if (t.isError) LinkyColors.Danger else LinkyColors.Mint,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(Icons.Rounded.Close, null, tint = LinkyColors.Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }

    // Browser Tabs Modal
    if (tabsModalOpen) {
        AlertDialog(
            onDismissRequest = { tabsModalOpen = false },
            containerColor = LinkyColors.Pop,
            shape = RoundedCornerShape(14.dp),
            title = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Вкладки (${state.tabs.size})", style = MaterialTheme.typography.headlineMedium)
                    IconButton(onClick = {
                        state.newTab(NavRoute.Home)
                        tabsModalOpen = false
                    }) {
                        Icon(Icons.Rounded.Add, "Новая вкладка", tint = LinkyColors.Mint)
                    }
                }
            },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 320.dp)) {
                    items(state.tabs, key = { it.id }) { tab ->
                        val active = tab.id == state.activeTabId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (active) LinkyColors.Control else LinkyColors.Panel)
                                .border(1.dp, if (active) LinkyColors.Mint else LinkyColors.Line, RoundedCornerShape(9.dp))
                                .clickable {
                                    state.selectTab(tab.id)
                                    tabsModalOpen = false
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                tab.title,
                                color = if (active) LinkyColors.Mint else LinkyColors.Text,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { state.togglePinTab(tab.id) }, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    Icons.Rounded.PushPin,
                                    "Закрепить",
                                    tint = if (tab.pinned) LinkyColors.Mint else LinkyColors.Muted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            if (!tab.pinned) {
                                IconButton(onClick = { state.closeTab(tab.id) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Rounded.Close, "Закрыть", tint = LinkyColors.Muted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { tabsModalOpen = false }) { Text("Закрыть", color = LinkyColors.Mint) }
            }
        )
    }

    // Add-to-Playlist Modal
    val targetVid = playlistTargetVideo
    if (targetVid != null) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { playlistTargetVideo = null },
            containerColor = LinkyColors.Pop,
            shape = RoundedCornerShape(14.dp),
            title = { Text("Добавить в плейлист", style = MaterialTheme.typography.headlineMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.playlists.forEach { pl ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(LinkyColors.Panel)
                                .clickable {
                                    state.addToPlaylist(pl.id, targetVid)
                                    playlistTargetVideo = null
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text("${pl.title} (${pl.items.size})", color = LinkyColors.Text, fontSize = 13.5.sp)
                        }
                    }
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text("Или новый плейлист…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                if (newName.isNotBlank()) {
                    Button(
                        onClick = {
                            val pl = state.createPlaylist(newName.trim())
                            state.addToPlaylist(pl.id, targetVid)
                            playlistTargetVideo = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base)
                    ) { Text("Создать и добавить", fontWeight = FontWeight.Bold) }
                } else {
                    TextButton(onClick = { playlistTargetVideo = null }) { Text("Закрыть", color = LinkyColors.Mint) }
                }
            }
        )
    }
}

private data class NavItem(val route: NavRoute, val label: String, val icon: ImageVector)

@Composable
private fun LinkyBottomBar(current: NavRoute, onSelect: (NavRoute) -> Unit) {
    val items = listOf(
        NavItem(NavRoute.Home, "Главная", Icons.Rounded.Home),
        NavItem(NavRoute.Search(), "Поиск", Icons.Rounded.Search),
        NavItem(NavRoute.AnimeCatalog, "Аниме", Icons.Rounded.LocalMovies),
        NavItem(NavRoute.Library, "Медиатека", Icons.Rounded.VideoLibrary),
        NavItem(NavRoute.Settings, "Настройки", Icons.Rounded.Settings)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(LinkyColors.Rail)
            .navigationBarsPadding()
            .height(60.dp)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceAround,
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEach { item ->
            val selected = when {
                item.route is NavRoute.Home && current is NavRoute.Home -> true
                item.route is NavRoute.Search && current is NavRoute.Search -> true
                item.route is NavRoute.AnimeCatalog && current is NavRoute.AnimeCatalog -> true
                item.route is NavRoute.Library && (current is NavRoute.Library || current is NavRoute.PlaylistDetail) -> true
                item.route is NavRoute.Settings && current is NavRoute.Settings -> true
                else -> false
            }
            Box(
                modifier = Modifier
                    .size(width = 56.dp, height = 42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) LinkyColors.Pop else Color.Transparent)
                    .clickable { onSelect(item.route) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    item.icon,
                    contentDescription = item.label,
                    tint = if (selected) LinkyColors.Mint else LinkyColors.Muted,
                    modifier = Modifier.size(23.dp)
                )
            }
        }
    }
}
