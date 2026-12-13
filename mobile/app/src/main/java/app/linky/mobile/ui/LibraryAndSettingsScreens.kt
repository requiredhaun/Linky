package app.linky.mobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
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
import app.linky.mobile.BuildConfig
import app.linky.mobile.data.*
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

// -----------------------------------------------------------------------------
// LIBRARY (Playlists, Likes, History, Subscriptions)
// -----------------------------------------------------------------------------
@Composable
fun LibraryScreen(
    state: LinkyState,
    onOpenVideo: (Video) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenChannel: (ChannelRef) -> Unit,
    onAddPlaylist: (Video) -> Unit
) {
    var tab by remember { mutableStateOf("playlists") }
    var newPlDialog by remember { mutableStateOf(false) }
    var newPlName by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionHeading("Медиатека")
            if (tab == "playlists") {
                Button(
                    onClick = { newPlDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Создать", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "playlists" to "Плейлисты (${state.playlists.size})",
                "likes" to "Понравившиеся (${state.likes.size})",
                "history" to "История (${state.history.size})",
                "subs" to "Подписки (${state.channels.size})"
            ).forEach { (id, label) ->
                LinkyChip(label, selected = tab == id, onClick = { tab = id })
            }
        }
        Spacer(Modifier.height(14.dp))

        when (tab) {
            "playlists" -> {
                if (state.playlists.isEmpty()) {
                    EmptyHint("Создайте первый смешанный плейлист из видео с любых платформ")
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 110.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(LinkyColors.Panel)
                                    .clickable { onOpenPlaylist(pl.id) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 86.dp, height = 50.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(LinkyColors.Control),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val thumb = pl.items.firstOrNull()?.thumbnail
                                    if (!thumb.isNullOrBlank()) {
                                        AsyncImage(model = thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                    } else {
                                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = LinkyColors.Mint)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pl.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${pl.items.size} видео", style = MaterialTheme.typography.labelSmall)
                                }
                                IconButton(onClick = { state.deletePlaylist(pl.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, "Удалить", tint = LinkyColors.Muted)
                                }
                            }
                        }
                    }
                }
            }
            "likes" -> {
                if (state.likes.isEmpty()) {
                    EmptyHint("Здесь появятся отмеченные вами видео")
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 110.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(state.likes, key = { it.key }) { v ->
                            VideoCard(
                                video = v,
                                dense = state.prefs.denseCards,
                                onClick = { onOpenVideo(v) },
                                onChannelClick = { onOpenChannel(ChannelRef.fromVideo(v)) },
                                onAddPlaylist = { onAddPlaylist(v) }
                            )
                        }
                    }
                }
            }
            "history" -> {
                if (state.history.isEmpty()) {
                    EmptyHint("История просмотров пуста")
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 110.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        item {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { state.clearHistory() }) {
                                    Text("Очистить историю", color = LinkyColors.Danger, fontSize = 12.5.sp)
                                }
                            }
                        }
                        items(state.history, key = { "${it.time}_${it.video.key}" }) { h ->
                            val frac = if (h.video.duration > 0) (h.position / h.video.duration).toFloat() else null
                            VideoCard(
                                video = h.video,
                                progressFraction = frac,
                                dense = state.prefs.denseCards,
                                onClick = { onOpenVideo(h.video) },
                                onChannelClick = { onOpenChannel(ChannelRef.fromVideo(h.video)) },
                                onAddPlaylist = { onAddPlaylist(h.video) }
                            )
                        }
                    }
                }
            }
            "subs" -> {
                if (state.channels.isEmpty()) {
                    EmptyHint("Подпишитесь на каналы или аниме, чтобы быстро возвращаться к новым сериям")
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 110.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.channels, key = { it.key }) { ch ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(LinkyColors.Panel)
                                    .clickable { onOpenChannel(ch) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(LinkyColors.Control),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (ch.avatar.isNotBlank()) {
                                        AsyncImage(model = ch.avatar, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                    } else {
                                        Text((ch.name.firstOrNull() ?: 'L').uppercase(), color = LinkyColors.Mint, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ch.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(ch.platform, style = MaterialTheme.typography.labelSmall, color = LinkyColors.Mint)
                                }
                                IconButton(onClick = { state.toggleFollow(ch) }) {
                                    Icon(Icons.Rounded.Close, "Отписаться", tint = LinkyColors.Muted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (newPlDialog) {
        AlertDialog(
            onDismissRequest = { newPlDialog = false },
            containerColor = LinkyColors.Pop,
            shape = RoundedCornerShape(14.dp),
            title = { Text("Новый плейлист", style = MaterialTheme.typography.headlineMedium) },
            text = {
                OutlinedTextField(
                    value = newPlName,
                    onValueChange = { newPlName = it },
                    placeholder = { Text("Название плейлиста") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = LinkyColors.Mint,
                        unfocusedBorderColor = LinkyColors.Line,
                        focusedTextColor = LinkyColors.Text,
                        unfocusedTextColor = LinkyColors.Text
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newPlName.isNotBlank()) {
                            state.createPlaylist(newPlName.trim())
                            newPlName = ""
                            newPlDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base)
                ) { Text("Создать", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { newPlDialog = false }) { Text("Отмена", color = LinkyColors.Dim) }
            }
        )
    }
}

@Composable
fun PlaylistDetailScreen(
    playlistId: String,
    state: LinkyState,
    onBack: () -> Unit,
    onPlayVideo: (Video, String) -> Unit
) {
    val pl = state.playlists.firstOrNull { it.id == playlistId }
    var renameOpen by remember { mutableStateOf(false) }
    var renameText by remember(pl?.title) { mutableStateOf(pl?.title.orEmpty()) }

    if (pl == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Плейлист не найден", color = LinkyColors.Dim)
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(LinkyColors.Control)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", tint = LinkyColors.Text, modifier = Modifier.size(19.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(pl.title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${pl.items.size} видео", style = MaterialTheme.typography.labelSmall)
            }
            IconButton(onClick = { renameOpen = true }) {
                Icon(Icons.Rounded.Edit, "Переименовать", tint = LinkyColors.Dim)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (pl.items.isNotEmpty()) {
            Button(
                onClick = { onPlayVideo(pl.items.first(), pl.id) },
                colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                shape = RoundedCornerShape(9.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Воспроизвести всё", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
        }
        if (pl.items.isEmpty()) {
            EmptyHint("Добавляйте видео в этот плейлист кнопкой «+» на карточке")
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(pl.items, key = { idx, v -> "${idx}_${v.key}" }) { idx, v ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(LinkyColors.Panel)
                            .clickable { onPlayVideo(v, pl.id) }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AsyncImage(
                            model = v.thumbnail,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(width = 84.dp, height = 48.dp).clip(RoundedCornerShape(6.dp)).background(LinkyColors.Control)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(v.title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${v.platform} · ${v.channel}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        if (idx > 0) {
                            IconButton(onClick = { state.moveInPlaylist(pl.id, idx, idx - 1) }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Rounded.KeyboardArrowUp, "Выше", tint = LinkyColors.Dim, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(onClick = { state.removeFromPlaylist(pl.id, v.key) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, "Убрать", tint = LinkyColors.Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }

    if (renameOpen) {
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            containerColor = LinkyColors.Pop,
            shape = RoundedCornerShape(14.dp),
            title = { Text("Переименовать", style = MaterialTheme.typography.headlineMedium) },
            text = {
                OutlinedTextField(value = renameText, onValueChange = { renameText = it }, singleLine = true)
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameText.isNotBlank()) state.renamePlaylist(pl.id, renameText.trim())
                        renameOpen = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base)
                ) { Text("Готово", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { renameOpen = false }) { Text("Отмена", color = LinkyColors.Dim) } }
        )
    }
}

@Composable
private fun EmptyHint(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = LinkyColors.Dim)
    }
}

// -----------------------------------------------------------------------------
// 8-SECTION SETTINGS (Instant SQLite persistence, zero Save button!)
// -----------------------------------------------------------------------------
@Composable
fun SettingsScreen(state: LinkyState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = state.prefs

    val sections = listOf(
        "playback" to "Воспроизведение",
        "search" to "Поиск и платформы",
        "cookies" to "Аккаунты и cookies",
        "ui" to "Интерфейс",
        "storage" to "Хранилище",
        "updates" to "Обновления",
        "gestures" to "Жесты",
        "about" to "О программе"
    )
    var section by remember { mutableStateOf("playback") }
    var resetConfirm by remember { mutableStateOf(false) }

    var checkingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<ApkUpdateInfo?>(null) }
    var downloadingProgress by remember { mutableStateOf<Float?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        SectionHeading("Настройки")
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            sections.forEach { (id, label) ->
                LinkyChip(label, selected = section == id, onClick = { section = id })
            }
        }
        Spacer(Modifier.height(14.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 110.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (section) {
                "playback" -> {
                    item {
                        SettingChoiceRow(
                            "Качество по умолчанию",
                            listOf("Авто", "2160p", "1440p", "1080p", "720p", "480p", "360p"),
                            p.quality
                        ) { v -> state.updatePrefs { it.copy(quality = v) } }
                    }
                    item {
                        SettingChoiceRow(
                            "Скорость по умолчанию",
                            listOf("0.5", "0.75", "1.0", "1.25", "1.5", "2.0"),
                            p.speed.toString()
                        ) { v -> state.updatePrefs { it.copy(speed = v.toFloatOrNull() ?: 1.0f) } }
                    }
                    item {
                        SettingChoiceRow(
                            "Шаг перемотки (двойной тап)",
                            listOf("5", "10", "15", "30"),
                            p.skipSeconds.toString(),
                            suffix = "с"
                        ) { v -> state.updatePrefs { it.copy(skipSeconds = v.toIntOrNull() ?: 10) } }
                    }
                    item {
                        SettingSwitchRow("Автовоспроизведение следующего видео", p.autoplayNext) { v ->
                            state.updatePrefs { it.copy(autoplayNext = v) }
                        }
                    }
                    item {
                        SettingSwitchRow("Запоминать позицию воспроизведения", p.rememberPosition) { v ->
                            state.updatePrefs { it.copy(rememberPosition = v) }
                        }
                    }
                    item {
                        SettingSwitchRow("Включать субтитры по умолчанию", p.subsEnabled) { v ->
                            state.updatePrefs { it.copy(subsEnabled = v) }
                        }
                    }
                    item {
                        SettingChoiceRow(
                            "Язык субтитров",
                            listOf("ru", "en", "de", "es", "fr"),
                            p.subLang
                        ) { v -> state.updatePrefs { it.copy(subLang = v) } }
                    }
                    item {
                        SettingSwitchRow("SponsorBlock и пропуск OP/ED", p.sponsorBlock) { v ->
                            state.updatePrefs { it.copy(sponsorBlock = v) }
                        }
                    }
                    item {
                        SettingSwitchRow("Пропускать автоматически (без кнопки)", p.sponsorAutoSkip) { v ->
                            state.updatePrefs { it.copy(sponsorAutoSkip = v) }
                        }
                    }
                    item {
                        ResetSectionButton {
                            val d = AppPrefs()
                            state.updatePrefs {
                                it.copy(
                                    quality = d.quality, speed = d.speed, skipSeconds = d.skipSeconds,
                                    autoplayNext = d.autoplayNext, rememberPosition = d.rememberPosition,
                                    subsEnabled = d.subsEnabled, subLang = d.subLang,
                                    sponsorBlock = d.sponsorBlock, sponsorAutoSkip = d.sponsorAutoSkip
                                )
                            }
                        }
                    }
                }
                "search" -> {
                    item {
                        Text("Включённые источники", style = MaterialTheme.typography.labelMedium, color = LinkyColors.Mint)
                    }
                    listOf("YouTube", "Rutube", "VK Видео", "Аниме").forEach { plat ->
                        item {
                            val on = plat in p.enabledPlatforms
                            SettingSwitchRow(plat, on) { checked ->
                                state.updatePrefs { cur ->
                                    val next = if (checked) (cur.enabledPlatforms + plat).distinct()
                                    else cur.enabledPlatforms.filter { it != plat }.ifEmpty { listOf(plat) }
                                    cur.copy(enabledPlatforms = next)
                                }
                            }
                        }
                    }
                    item {
                        SettingChoiceRow(
                            "Порядок смешивания",
                            listOf("Чередовать", "По релевантности", "Сначала выбранная"),
                            p.mixMode
                        ) { v -> state.updatePrefs { it.copy(mixMode = v) } }
                    }
                    item {
                        SettingChoiceRow(
                            "Результатов на платформу",
                            listOf("10", "20", "30"),
                            p.resultsPerPlatform.toString()
                        ) { v -> state.updatePrefs { it.copy(resultsPerPlatform = v.toIntOrNull() ?: 20) } }
                    }
                    item {
                        SettingSwitchRow("Безопасный поиск", p.safeSearch) { v ->
                            state.updatePrefs { it.copy(safeSearch = v) }
                        }
                    }
                    item {
                        SettingSwitchRow("Сохранять историю поиска", p.saveSearchHistory) { v ->
                            state.updatePrefs { it.copy(saveSearchHistory = v) }
                        }
                    }
                    item {
                        Button(
                            onClick = { state.clearSearchHistory() },
                            colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Control, contentColor = LinkyColors.Text),
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("Очистить историю поиска") }
                    }
                }
                "cookies" -> {
                    item {
                        Text(
                            "Cookies нужны для видео с возрастным ограничением или закрытых записей VK. Хранятся только локально в SQLite и никогда не экспортируются.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    item {
                        CookieEditorCard(
                            title = "YouTube",
                            current = p.ytCookie,
                            onSave = { v -> state.updatePrefs { it.copy(ytCookie = v) } }
                        )
                    }
                    item {
                        CookieEditorCard(
                            title = "VK Видео",
                            current = p.vkCookie,
                            onSave = { v -> state.updatePrefs { it.copy(vkCookie = v) } }
                        )
                    }
                }
                "ui" -> {
                    item {
                        SettingSwitchRow("Ambient-свечение фона", p.glow) { v -> state.updatePrefs { it.copy(glow = v) } }
                    }
                    item {
                        SettingSwitchRow("Halftone точечная графика", p.dots) { v -> state.updatePrefs { it.copy(dots = v) } }
                    }
                    item {
                        SettingSwitchRow("Режим «Экономия ресурсов»", p.ecoMode) { v -> state.updatePrefs { it.copy(ecoMode = v) } }
                    }
                    item {
                        SettingSwitchRow("Уменьшение движения", p.reducedMotion) { v -> state.updatePrefs { it.copy(reducedMotion = v) } }
                    }
                    item {
                        SettingSwitchRow("Компактные карточки", p.denseCards) { v -> state.updatePrefs { it.copy(denseCards = v) } }
                    }
                }
                "storage" -> {
                    item {
                        val cacheMb = remember {
                            val bytes = context.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                            "%.1f МБ".format(bytes / (1024.0 * 1024.0))
                        }
                        SettingCard {
                            Text("Локальное хранилище SQLite", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text("Размер кэша превью: $cacheMb", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                                        state.notify("Кэш очищен")
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Control, contentColor = LinkyColors.Text),
                                    shape = RoundedCornerShape(8.dp)
                                ) { Text("Очистить кэш") }
                                Button(
                                    onClick = {
                                        val json = state.exportBackupJson()
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/json"
                                            putExtra(Intent.EXTRA_TEXT, json)
                                            putExtra(Intent.EXTRA_SUBJECT, "linky-backup.json")
                                        }
                                        context.startActivity(Intent.createChooser(send, "Экспорт JSON"))
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                                    shape = RoundedCornerShape(8.dp)
                                ) { Text("Экспорт JSON", fontWeight = FontWeight.Bold) }
                            }
                        }
                    }
                    item {
                        Button(
                            onClick = { resetConfirm = true },
                            colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Panel, contentColor = LinkyColors.Danger),
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("Сбросить все данные") }
                    }
                }
                "updates" -> {
                    item {
                        SettingSwitchRow("Проверять обновления при запуске", p.autoAppUpdate) { v ->
                            state.updatePrefs { it.copy(autoAppUpdate = v) }
                        }
                    }
                    item {
                        SettingCard {
                            Text("Linky Android v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text("Репозиторий: github.com/requiredhaun/Linky", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(10.dp))
                            val info = updateInfo
                            if (info != null) {
                                Text(
                                    if (info.hasUpdate) "Доступна новая версия v${info.latest}!"
                                    else "У вас установлена актуальная версия (${info.current}).",
                                    color = if (info.hasUpdate) LinkyColors.Mint else LinkyColors.Dim,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                            if (downloadingProgress != null) {
                                LinearProgressIndicator(
                                    progress = { downloadingProgress ?: 0f },
                                    color = LinkyColors.Mint,
                                    trackColor = LinkyColors.Control,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !checkingUpdate,
                                    onClick = {
                                        scope.launch {
                                            checkingUpdate = true
                                            runCatching { AppUpdateManager.checkLatest() }
                                                .onSuccess { updateInfo = it }
                                                .onFailure { state.notify(it.message ?: "Ошибка проверки", isError = true) }
                                            checkingUpdate = false
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Control, contentColor = LinkyColors.Text),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(if (checkingUpdate) "Проверка…" else "Проверить обновление")
                                }
                                if (info?.hasUpdate == true && info.downloadUrl.isNotBlank()) {
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                downloadingProgress = 0f
                                                runCatching {
                                                    AppUpdateManager.downloadAndInstall(context, info.downloadUrl) {
                                                        downloadingProgress = it
                                                    }
                                                }.onFailure {
                                                    state.notify(it.message ?: "Ошибка загрузки APK", isError = true)
                                                }
                                                downloadingProgress = null
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                                        shape = RoundedCornerShape(8.dp)
                                    ) { Text("Обновить APK", fontWeight = FontWeight.Bold) }
                                }
                            }
                        }
                    }
                }
                "gestures" -> {
                    item {
                        SettingCard {
                            val pairs = listOf(
                                "Тап по видео" to "Показать / скрыть панель управления",
                                "Двойной тап слева / справа" to "Перемотка на ±${p.skipSeconds} секунд",
                                "Кнопка Home во время просмотра" to "Переход в мини-плеер (PiP)",
                                "Иконка вкладок сверху" to "Переключение, создание и закрепление вкладок",
                                "Поделиться ссылкой в Linky" to "Открыть видео напрямую из других приложений"
                            )
                            pairs.forEachIndexed { idx, (k, v) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(k, color = LinkyColors.Mint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.45f))
                                    Spacer(Modifier.width(8.dp))
                                    Text(v, color = LinkyColors.Dim, fontSize = 12.5.sp, modifier = Modifier.weight(0.55f))
                                }
                                if (idx < pairs.lastIndex) HorizontalDivider(color = LinkyColors.Line)
                            }
                        }
                    }
                }
                "about" -> {
                    item {
                        SettingCard {
                            Text("Linky", style = MaterialTheme.typography.headlineLarge, color = LinkyColors.Mint)
                            Spacer(Modifier.height(4.dp))
                            Text("Версия ${BuildConfig.VERSION_NAME} (Android)", style = MaterialTheme.typography.bodyLarge)
                            Text("Локальный видеоклиент без рекламы: YouTube, Rutube, VK Видео и Аниме.", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        val diag = "Linky Mobile v${BuildConfig.VERSION_NAME}\nAndroid ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\nDevice: ${Build.MANUFACTURER} ${Build.MODEL}"
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("Linky Diagnostics", diag))
                                        state.notify("Диагностика скопирована")
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                                    shape = RoundedCornerShape(8.dp)
                                ) { Text("Копировать диагностику", fontWeight = FontWeight.Bold, fontSize = 12.5.sp) }
                                Button(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/requiredhaun/Linky")))
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Control, contentColor = LinkyColors.Text),
                                    shape = RoundedCornerShape(8.dp)
                                ) { Text("GitHub", fontSize = 12.5.sp) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (resetConfirm) {
        AlertDialog(
            onDismissRequest = { resetConfirm = false },
            containerColor = LinkyColors.Pop,
            shape = RoundedCornerShape(14.dp),
            title = { Text("Сбросить всё?", style = MaterialTheme.typography.headlineMedium) },
            text = { Text("Будут удалены плейлисты, история, подписки и все настройки.", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(
                    onClick = {
                        state.resetAll()
                        resetConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Danger, contentColor = LinkyColors.Base)
                ) { Text("Сбросить", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { resetConfirm = false }) { Text("Отмена", color = LinkyColors.Dim) } }
        )
    }
}

@Composable
private fun SettingCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(LinkyColors.Panel)
            .padding(14.dp),
        content = content
    )
}

@Composable
private fun SettingSwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(LinkyColors.Panel)
            .clickable { onChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = LinkyColors.Mint,
                checkedThumbColor = LinkyColors.Base,
                uncheckedTrackColor = LinkyColors.Control,
                uncheckedThumbColor = LinkyColors.Dim
            )
        )
    }
}

@Composable
private fun SettingChoiceRow(
    title: String,
    options: List<String>,
    selected: String,
    suffix: String = "",
    onSelect: (String) -> Unit
) {
    SettingCard {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { opt ->
                LinkyChip("$opt$suffix", selected = opt == selected, onClick = { onSelect(opt) })
            }
        }
    }
}

@Composable
private fun CookieEditorCard(title: String, current: String, onSave: (String) -> Unit) {
    var draft by remember(current) { mutableStateOf(current) }
    val connected = current.isNotBlank()
    SettingCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                if (connected) "Подключено" else "Не подключено",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (connected) LinkyColors.Mint else LinkyColors.Muted
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = { Text("Вставьте строку Cookie (например, remixsid=...)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = LinkyColors.Mint,
                unfocusedBorderColor = LinkyColors.Line,
                focusedTextColor = LinkyColors.Text,
                unfocusedTextColor = LinkyColors.Text
            )
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onSave(draft.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                shape = RoundedCornerShape(8.dp)
            ) { Text("Применить", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
            if (connected) {
                Button(
                    onClick = { draft = ""; onSave("") },
                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Control, contentColor = LinkyColors.Danger),
                    shape = RoundedCornerShape(8.dp)
                ) { Text("Отключить", fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun ResetSectionButton(onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text("Сбросить раздел", color = LinkyColors.Dim, fontSize = 12.5.sp)
    }
}
