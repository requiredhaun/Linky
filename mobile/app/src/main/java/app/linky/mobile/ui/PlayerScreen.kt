package app.linky.mobile.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.linky.mobile.data.*
import app.linky.mobile.net.Providers
import app.linky.mobile.net.SubtitlesParser
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    initialVideo: Video,
    startSec: Double?,
    playlistId: String?,
    inPipMode: Boolean,
    isFullscreen: Boolean,
    state: LinkyState,
    onBack: () -> Unit,
    onToggleFullscreen: (Boolean) -> Unit,
    onRequestPip: () -> Unit,
    onPlayingChanged: (Boolean) -> Unit,
    onOpenVideo: (Video, Double?, String?) -> Unit,
    onOpenChannel: (ChannelRef) -> Unit,
    onAddPlaylist: (Video) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentVideo by remember(initialVideo.key) { mutableStateOf(initialVideo) }
    var streamData by remember(initialVideo.key) { mutableStateOf<StreamData?>(null) }
    var loading by remember(initialVideo.key) { mutableStateOf(true) }
    var errorMsg by remember(initialVideo.key) { mutableStateOf("") }

    var selectedQuality by remember(initialVideo.key) { mutableStateOf(state.prefs.quality) }
    var playbackSpeed by remember { mutableFloatStateOf(state.prefs.speed) }
    var muted by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf((initialVideo.duration * 1000.0).toLong()) }
    var controlsVisible by remember { mutableStateOf(true) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var seekFeedback by remember { mutableStateOf("") }

    var activeCues by remember(initialVideo.key) { mutableStateOf<List<SubtitleCue>>(emptyList()) }
    var subsVisible by remember { mutableStateOf(state.prefs.subsEnabled) }
    var subsDialogOpen by remember { mutableStateOf(false) }
    var qualityMenuOpen by remember { mutableStateOf(false) }
    var speedMenuOpen by remember { mutableStateOf(false) }
    var dubMenuOpen by remember { mutableStateOf(false) }
    var seasonMenuOpen by remember { mutableStateOf(false) }
    var descExpanded by remember { mutableStateOf(false) }

    var skipSegments by remember(initialVideo.key) { mutableStateOf<List<SkipSegment>>(emptyList()) }
    val skippedSegments = remember(initialVideo.key) { mutableStateListOf<Double>() }
    var activeSkipPrompt by remember { mutableStateOf<SkipSegment?>(null) }
    var resumePositionPending by remember(initialVideo.key) {
        mutableStateOf(
            startSec ?: if (state.prefs.rememberPosition) state.savedPosition(initialVideo).takeIf { it > 3.0 } else null
        )
    }

    // Queue: playlist items, or anime episodes, or cached channel feed
    val queue: List<Video> = remember(playlistId, streamData, state.playlists, currentVideo.key) {
        when {
            playlistId != null -> state.playlists.firstOrNull { it.id == playlistId }?.items.orEmpty()
            !streamData?.episodes.isNullOrEmpty() -> streamData!!.episodes
            else -> state.getChannelFeed(ChannelRef.fromVideo(currentVideo))
        }
    }
    val currentIndex = remember(queue, currentVideo.key) {
        queue.indexOfFirst { it.key == currentVideo.key }
    }
    val nextVideo = remember(queue, currentIndex) {
        if (currentIndex >= 0 && currentIndex + 1 < queue.size) queue[currentIndex + 1] else null
    }
    val prevVideo = remember(queue, currentIndex) {
        if (currentIndex > 0) queue[currentIndex - 1] else null
    }

    // Local subtitle file picker (.srt / .vtt)
    val subFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                    activeCues = SubtitlesParser.parse(raw)
                    subsVisible = activeCues.isNotEmpty()
                    state.notify("Загружено ${activeCues.size} реплик субтитров")
                }.onFailure {
                    state.notify("Не удалось прочитать файл субтитров", isError = true)
                }
            }
        }
    }

    // Create ExoPlayer once for this PlayerScreen instance
    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = true
            playbackParameters = PlaybackParameters(playbackSpeed)
        }
    }

    // Prepare media source on ExoPlayer
    fun loadIntoPlayer(sd: StreamData, qualityPref: String, seekSec: Double?) {
        val headers = mutableMapOf<String, String>()
        sd.referer?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
        sd.cookieHeader?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
        val ua = sd.userAgent?.ifBlank { Providers.UA } ?: Providers.UA

        val dataSourceFactory = OkHttpDataSource.Factory(Providers.httpClient)
            .setUserAgent(ua)
            .setDefaultRequestProperties(headers)

        val targetHeight = qualityPref.removeSuffix("p").toIntOrNull()

        val chosenHls: StreamOption? = if (sd.hlsLevels.isNotEmpty()) {
            if (targetHeight != null) {
                sd.hlsLevels.filter { it.height <= targetHeight }.maxByOrNull { it.height }
                    ?: sd.hlsLevels.minByOrNull { it.height }
            } else sd.hlsLevels.maxByOrNull { it.height }
        } else null

        val chosenDirect: StreamOption? = if (sd.streams.isNotEmpty()) {
            if (targetHeight != null) {
                sd.streams.filter { it.height <= targetHeight }.maxByOrNull { it.height }
                    ?: sd.streams.minByOrNull { it.height }
            } else sd.streams.maxByOrNull { it.height }
        } else null

        val mediaSource = when {
            chosenHls != null -> HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(MediaItem.fromUri(chosenHls.url))
            !sd.hlsUrl.isNullOrBlank() -> HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(MediaItem.fromUri(sd.hlsUrl))
            chosenDirect != null && !chosenDirect.audioUrl.isNullOrBlank() -> {
                val vidSrc = ProgressiveMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(MediaItem.fromUri(chosenDirect.url))
                val audSrc = ProgressiveMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(MediaItem.fromUri(chosenDirect.audioUrl))
                MergingMediaSource(vidSrc, audSrc)
            }
            chosenDirect != null -> ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(chosenDirect.url))
            else -> null
        }

        if (mediaSource != null) {
            exoPlayer.setMediaSource(mediaSource)
            exoPlayer.prepare()
            if (seekSec != null && seekSec > 1.0) {
                exoPlayer.seekTo((seekSec * 1000.0).toLong())
            }
            exoPlayer.playWhenReady = true
            exoPlayer.playbackParameters = PlaybackParameters(playbackSpeed)
            exoPlayer.volume = if (muted) 0f else 1f
        }
    }

    // Resolve stream when video changes
    LaunchedEffect(initialVideo.key) {
        loading = true
        errorMsg = ""
        streamData = null
        activeCues = emptyList()
        skipSegments = emptyList()
        activeSkipPrompt = null
        exoPlayer.stop()
        exoPlayer.clearMediaItems()

        runCatching { Providers.resolveStream(initialVideo, state.prefs) }
            .onSuccess { sd ->
                streamData = sd
                val enriched = initialVideo.copy(
                    id = sd.resolvedId ?: initialVideo.id,
                    title = sd.title ?: initialVideo.title,
                    channel = sd.channel ?: initialVideo.channel,
                    channelId = sd.channelId ?: initialVideo.channelId,
                    channelUrl = sd.channelUrl ?: initialVideo.channelUrl,
                    channelAvatar = sd.channelAvatar ?: initialVideo.channelAvatar,
                    thumbnail = sd.thumbnail ?: initialVideo.thumbnail,
                    duration = if (sd.duration > 0) sd.duration else initialVideo.duration
                )
                currentVideo = enriched
                state.recordHistory(enriched, resumePositionPending ?: 0.0, done = false)

                if (sd.webFallbackUrl == null) {
                    loadIntoPlayer(sd, selectedQuality, resumePositionPending)
                }

                // Collect skip segments (OP/ED + SponsorBlock for YouTube)
                val segs = sd.skipSegments.toMutableList()
                if (state.prefs.sponsorBlock && enriched.platform == "YouTube") {
                    segs.addAll(Providers.sponsorSegments(enriched.id, state.prefs.sponsorCategories))
                }
                skipSegments = segs

                // Auto-load subtitle track if available & enabled
                val autoSub = sd.subtitleUrl
                if (autoSub != null && state.prefs.subsEnabled) {
                    scope.launch {
                        activeCues = runCatching { Providers.downloadSubtitle(autoSub) }.getOrDefault(emptyList())
                        if (activeCues.isNotEmpty()) subsVisible = true
                    }
                }
            }
            .onFailure { e ->
                errorMsg = e.message ?: "Не удалось загрузить видеопоток"
            }
        loading = false
    }

    // Player listener & lifecycle cleanup
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                onPlayingChanged(playing)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY && exoPlayer.duration > 0) {
                    durationMs = exoPlayer.duration
                }
                if (playbackState == Player.STATE_ENDED) {
                    state.recordHistory(currentVideo, (durationMs / 1000.0), done = true)
                    if (state.prefs.autoplayNext && nextVideo != null) {
                        onOpenVideo(nextVideo, 0.0, playlistId)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                errorMsg = "Ошибка воспроизведения: ${error.errorCodeName}"
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            val sec = exoPlayer.currentPosition / 1000.0
            if (sec > 2.0) state.recordHistory(currentVideo, sec, done = false)
            onPlayingChanged(false)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    // Periodic position tick, history save, SponsorBlock / OP-ED check, auto-hide controls
    LaunchedEffect(exoPlayer, skipSegments, state.prefs.sponsorBlock, state.prefs.sponsorAutoSkip) {
        var tick = 0
        while (true) {
            delay(350)
            if (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING) {
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                if (exoPlayer.duration > 0) durationMs = exoPlayer.duration
            }
            val posSec = positionMs / 1000.0

            // Check skip segments
            if (state.prefs.sponsorBlock && skipSegments.isNotEmpty() && isPlaying) {
                val hit = skipSegments.firstOrNull { posSec >= it.start && posSec < it.end - 0.5 }
                if (hit != null && hit.start !in skippedSegments) {
                    if (state.prefs.sponsorAutoSkip) {
                        skippedSegments.add(hit.start)
                        exoPlayer.seekTo((hit.end * 1000.0).toLong())
                        val catLabel = when (hit.category) {
                            "intro" -> "Пропущено интро"
                            "outro" -> "Пропущен эндинг"
                            "selfpromo" -> "Пропущена самореклама"
                            else -> "Пропущена интеграция"
                        }
                        state.notify(catLabel)
                        activeSkipPrompt = null
                    } else {
                        activeSkipPrompt = hit
                    }
                } else if (hit == null) {
                    activeSkipPrompt = null
                }
            }

            // Auto-hide controls after 2.8s while playing
            if (controlsVisible && isPlaying && System.currentTimeMillis() - lastInteraction > 2800L) {
                controlsVisible = false
            }

            tick++
            if (tick % 14 == 0 && posSec > 3.0 && state.prefs.rememberPosition) {
                state.recordHistory(currentVideo, posSec, done = false)
            }
        }
    }

    // Clear double-tap seek indicator
    LaunchedEffect(seekFeedback) {
        if (seekFeedback.isNotEmpty()) {
            delay(750)
            seekFeedback = ""
        }
    }

    val activeSubtitleText = remember(activeCues, positionMs, subsVisible) {
        if (subsVisible) SubtitlesParser.cueAt(activeCues, positionMs / 1000.0) else ""
    }

    // Video Surface Composable (shared between normal, fullscreen, and PiP!)
    @Composable
    fun VideoViewport(modifier: Modifier) {
        val sd = streamData
        Box(
            modifier = modifier
                .background(Color.Black)
                .pointerInput(state.prefs.skipSeconds, isPlaying) {
                    detectTapGestures(
                        onTap = {
                            if (!inPipMode) {
                                controlsVisible = !controlsVisible
                                lastInteraction = System.currentTimeMillis()
                            }
                        },
                        onDoubleTap = { offset ->
                            if (!inPipMode && sd?.webFallbackUrl == null) {
                                val deltaMs = state.prefs.skipSeconds * 1000L
                                if (offset.x < size.width / 2f) {
                                    exoPlayer.seekTo((exoPlayer.currentPosition - deltaMs).coerceAtLeast(0L))
                                    seekFeedback = "-${state.prefs.skipSeconds}с"
                                } else {
                                    exoPlayer.seekTo((exoPlayer.currentPosition + deltaMs).coerceAtMost(durationMs.coerceAtLeast(0L)))
                                    seekFeedback = "+${state.prefs.skipSeconds}с"
                                }
                                lastInteraction = System.currentTimeMillis()
                            }
                        }
                    )
                }
        ) {
            if (sd?.webFallbackUrl != null) {
                WebFallbackPlayer(sd.webFallbackUrl, sd.referer, Modifier.fillMaxSize())
            } else {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            keepScreenOn = true
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    },
                    update = { pv -> if (pv.player !== exoPlayer) pv.player = exoPlayer },
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (loading || isBuffering) {
                CircularProgressIndicator(
                    color = LinkyColors.Mint,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                )
            }

            if (errorMsg.isNotBlank() && !loading) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(errorMsg, color = LinkyColors.Danger, fontSize = 13.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { onOpenVideo(currentVideo, positionMs / 1000.0, playlistId) },
                        colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Повторить", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            // Seek gesture feedback badge
            if (seekFeedback.isNotEmpty() && !inPipMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xCC0B0B0B))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(seekFeedback, color = LinkyColors.Mint, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                }
            }

            // Subtitle overlay (renders even in PiP!)
            if (activeSubtitleText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = 12.dp,
                            end = 12.dp,
                            bottom = if (inPipMode) 6.dp else if (controlsVisible) 58.dp else 14.dp
                        )
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xC2000000))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        activeSubtitleText,
                        color = Color.White,
                        fontSize = (if (inPipMode) 11 else state.prefs.subSize).sp,
                        lineHeight = (if (inPipMode) 14 else state.prefs.subSize + 4).sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Manual skip segment prompt (when sponsorAutoSkip == false)
            val prompt = activeSkipPrompt
            if (prompt != null && !inPipMode) {
                val label = when (prompt.category) {
                    "intro" -> "Пропустить опенинг"
                    "outro" -> "Пропустить эндинг"
                    else -> "Пропустить интеграцию"
                }
                Button(
                    onClick = {
                        skippedSegments.add(prompt.start)
                        exoPlayer.seekTo((prompt.end * 1000.0).toLong())
                        activeSkipPrompt = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 12.dp, bottom = if (controlsVisible) 60.dp else 16.dp)
                ) {
                    Icon(Icons.Rounded.FastForward, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(label, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            // Custom Linky Minimalist HUD Controls
            AnimatedVisibility(
                visible = controlsVisible && !inPipMode && sd?.webFallbackUrl == null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xB3000000), Color.Transparent, Color.Transparent, Color(0xCC000000))
                            )
                        )
                ) {
                    // Top bar inside player
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            if (isFullscreen) onToggleFullscreen(false) else onBack()
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", tint = Color.White)
                        }
                        Text(
                            currentVideo.title,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { subsDialogOpen = true }) {
                            Icon(
                                Icons.Rounded.ClosedCaption,
                                "Субтитры",
                                tint = if (subsVisible) LinkyColors.Mint else Color.White
                            )
                        }
                        IconButton(onClick = onRequestPip) {
                            Icon(Icons.Rounded.PictureInPictureAlt, "Мини-плеер", tint = Color.White)
                        }
                    }

                    // Center transport controls
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                lastInteraction = System.currentTimeMillis()
                                if (prevVideo != null) onOpenVideo(prevVideo, 0.0, playlistId)
                                else exoPlayer.seekTo((exoPlayer.currentPosition - state.prefs.skipSeconds * 1000L).coerceAtLeast(0L))
                            },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0x66000000))
                        ) {
                            Icon(
                                if (prevVideo != null) Icons.Rounded.SkipPrevious else Icons.Rounded.Replay10,
                                null,
                                tint = Color.White
                            )
                        }
                        IconButton(
                            onClick = {
                                lastInteraction = System.currentTimeMillis()
                                if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                            },
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(LinkyColors.Mint)
                        ) {
                            Icon(
                                if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                "Пауза / Плей",
                                tint = LinkyColors.Base,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                lastInteraction = System.currentTimeMillis()
                                if (nextVideo != null) onOpenVideo(nextVideo, 0.0, playlistId)
                                else exoPlayer.seekTo((exoPlayer.currentPosition + state.prefs.skipSeconds * 1000L).coerceAtMost(durationMs.coerceAtLeast(0L)))
                            },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0x66000000))
                        ) {
                            Icon(
                                if (nextVideo != null) Icons.Rounded.SkipNext else Icons.Rounded.Forward10,
                                null,
                                tint = Color.White
                            )
                        }
                    }

                    // Bottom scrubber + time + fullscreen
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        val maxMs = durationMs.coerceAtLeast(1L)
                        Slider(
                            value = (positionMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f),
                            onValueChange = { frac ->
                                lastInteraction = System.currentTimeMillis()
                                val target = (frac * maxMs).toLong()
                                positionMs = target
                                exoPlayer.seekTo(target)
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = LinkyColors.Mint,
                                activeTrackColor = LinkyColors.Mint,
                                inactiveTrackColor = Color(0x55FFFFFF)
                            ),
                            modifier = Modifier.height(26.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${formatDuration(positionMs / 1000.0)} / ${formatDuration(durationMs / 1000.0)}",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        muted = !muted
                                        exoPlayer.volume = if (muted) 0f else 1f
                                        lastInteraction = System.currentTimeMillis()
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                        "Звук",
                                        tint = Color.White,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        lastInteraction = System.currentTimeMillis()
                                        onToggleFullscreen(!isFullscreen)
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                                        "Во весь экран",
                                        tint = Color.White,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // PiP or Fullscreen -> render ONLY the video viewport!
    if (inPipMode || isFullscreen) {
        VideoViewport(Modifier.fillMaxSize())
        return
    }

    // Standard portrait watch page
    val sd = streamData
    val liked = state.isLiked(currentVideo)
    val channelRef = remember(currentVideo.key) { ChannelRef.fromVideo(currentVideo) }
    val followed = state.isFollowed(channelRef)

    Column(modifier = Modifier.fillMaxSize().background(LinkyColors.Base)) {
        VideoViewport(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        )

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top-left Anime Dubbing & Season selectors + Quality & Speed pills
            item {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Anime Dub switcher (preserving timestamp!)
                    if (!sd?.dubSwitches.isNullOrEmpty()) {
                        Box {
                            LinkyChip(
                                label = "${sd.activeDub.ifBlank { "Озвучка" }} ▾",
                                selected = true,
                                onClick = { dubMenuOpen = true }
                            )
                            DropdownMenu(
                                expanded = dubMenuOpen,
                                onDismissRequest = { dubMenuOpen = false },
                                containerColor = LinkyColors.Pop
                            ) {
                                sd.dubSwitches.forEach { ds ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                ds.dub,
                                                color = if (ds.dub == sd.activeDub) LinkyColors.Mint else LinkyColors.Text
                                            )
                                        },
                                        onClick = {
                                            dubMenuOpen = false
                                            val keepTime = if (ds.sameEpisode) positionMs / 1000.0 else 0.0
                                            onOpenVideo(currentVideo.copy(id = ds.id), keepTime, playlistId)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Anime Season switcher
                    if ((sd?.seasons?.size ?: 0) > 1) {
                        Box {
                            LinkyChip(label = "Сезоны ▾", selected = false, onClick = { seasonMenuOpen = true })
                            DropdownMenu(
                                expanded = seasonMenuOpen,
                                onDismissRequest = { seasonMenuOpen = false },
                                containerColor = LinkyColors.Pop
                            ) {
                                sd!!.seasons.forEachIndexed { idx, s ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "${idx + 1}. ${s.name}${s.year?.let { " ($it)" } ?: ""}",
                                                color = if (s.id == currentVideo.channelId) LinkyColors.Mint else LinkyColors.Text
                                            )
                                        },
                                        onClick = {
                                            seasonMenuOpen = false
                                            onOpenChannel(ChannelRef("Аниме", s.id, s.name, avatar = currentVideo.thumbnail))
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Quality switcher
                    val qualities = remember(sd) {
                        val heights = (sd?.hlsLevels.orEmpty() + sd?.streams.orEmpty())
                            .map { "${it.height}p" }.distinct()
                        listOf("Авто") + heights
                    }
                    if (qualities.size > 1) {
                        Box {
                            LinkyChip(label = selectedQuality, selected = false, onClick = { qualityMenuOpen = true })
                            DropdownMenu(
                                expanded = qualityMenuOpen,
                                onDismissRequest = { qualityMenuOpen = false },
                                containerColor = LinkyColors.Pop
                            ) {
                                qualities.forEach { q ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(q, color = if (q == selectedQuality) LinkyColors.Mint else LinkyColors.Text)
                                        },
                                        onClick = {
                                            qualityMenuOpen = false
                                            selectedQuality = q
                                            sd?.let { loadIntoPlayer(it, q, positionMs / 1000.0) }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Speed switcher
                    Box {
                        LinkyChip(label = "${playbackSpeed}x", selected = false, onClick = { speedMenuOpen = true })
                        DropdownMenu(
                            expanded = speedMenuOpen,
                            onDismissRequest = { speedMenuOpen = false },
                            containerColor = LinkyColors.Pop
                        ) {
                            listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { sp ->
                                DropdownMenuItem(
                                    text = { Text("${sp}x", color = if (sp == playbackSpeed) LinkyColors.Mint else LinkyColors.Text) },
                                    onClick = {
                                        speedMenuOpen = false
                                        playbackSpeed = sp
                                        exoPlayer.playbackParameters = PlaybackParameters(sp)
                                    }
                                )
                            }
                        }
                    }

                    // Subtitles button
                    LinkyChip(
                        label = if (subsVisible) "Субтитры: вкл" else "Субтитры",
                        selected = subsVisible,
                        onClick = { subsDialogOpen = true }
                    )
                }
            }

            // Video title + platform badge
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(currentVideo.title, style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "${currentVideo.platform} · ${formatDuration(durationMs / 1000.0)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = LinkyColors.Mint
                    )
                }
            }

            // Channel card
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(LinkyColors.Panel)
                        .clickable { onOpenChannel(channelRef) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(LinkyColors.Control),
                        contentAlignment = Alignment.Center
                    ) {
                        val av = currentVideo.channelAvatar.ifBlank { currentVideo.thumbnail }
                        if (av.isNotBlank()) {
                            AsyncImage(model = av, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Text((currentVideo.channel.firstOrNull() ?: 'L').uppercase(), color = LinkyColors.Mint, fontWeight = FontWeight.Bold)
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            currentVideo.channel.ifBlank { currentVideo.platform },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text("Открыть канал / все серии →", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(
                        onClick = { state.toggleFollow(channelRef) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (followed) LinkyColors.Control else LinkyColors.Mint,
                            contentColor = if (followed) LinkyColors.Mint else LinkyColors.Base
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(if (followed) "Подписан" else "Подписаться", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            // Action strip: Like, Playlist, PiP, Open source, Share
            item {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ActionPill(
                        icon = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        label = if (liked) "Нравится" else "Лайк",
                        active = liked,
                        onClick = { state.toggleLike(currentVideo) }
                    )
                    ActionPill(
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        label = "В плейлист",
                        onClick = { onAddPlaylist(currentVideo) }
                    )
                    ActionPill(
                        icon = Icons.Rounded.PictureInPictureAlt,
                        label = "Мини-плеер",
                        onClick = onRequestPip
                    )
                    if (currentVideo.url.startsWith("http")) {
                        ActionPill(
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            label = "Источник",
                            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentVideo.url))) } }
                        )
                        ActionPill(
                            icon = Icons.Rounded.Share,
                            label = "Поделиться",
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, "${currentVideo.title}\n${currentVideo.url}")
                                }
                                context.startActivity(Intent.createChooser(send, "Поделиться"))
                            }
                        )
                    }
                }
            }

            // Description
            val descText = sd?.description
            if (!descText.isNullOrBlank()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(LinkyColors.Panel)
                            .clickable { descExpanded = !descExpanded }
                            .padding(12.dp)
                    ) {
                        Text(
                            descText,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (descExpanded) 60 else 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (descExpanded) "Свернуть" else "Показать полностью",
                            style = MaterialTheme.typography.labelSmall,
                            color = LinkyColors.Mint
                        )
                    }
                }
            }

            // Episodes / Queue
            if (queue.isNotEmpty()) {
                item {
                    SectionHeading(
                        if (currentVideo.platform == "Аниме") "Серии" else "Далее в очереди",
                        "(${queue.size})"
                    )
                }
                if (currentVideo.platform == "Аниме" && playlistId == null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            queue.chunked(4).forEach { row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    row.forEach { ep ->
                                        val isCur = ep.key == currentVideo.key
                                        val epNum = Regex("""Серия\s+([\d.]+)""").find(ep.title)?.groupValues?.get(1) ?: ep.id.substringAfter('_')
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(40.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isCur) LinkyColors.Mint else LinkyColors.Panel)
                                                .clickable { if (!isCur) onOpenVideo(ep, 0.0, null) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                epNum,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isCur) LinkyColors.Base else LinkyColors.Text,
                                                fontSize = 13.5.sp
                                            )
                                        }
                                    }
                                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                } else {
                    itemsIndexed(queue, key = { idx, v -> "${idx}_${v.key}" }) { _, item ->
                        val isCur = item.key == currentVideo.key
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (isCur) LinkyColors.Control else LinkyColors.Panel)
                                .clickable { if (!isCur) onOpenVideo(item, 0.0, playlistId) }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AsyncImage(
                                model = item.thumbnail,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 88.dp, height = 50.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(LinkyColors.Control)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.sp),
                                    color = if (isCur) LinkyColors.Mint else LinkyColors.Text,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(item.channel, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }

    // Subtitles modal (built-in tracks + OpenSubtitles search + local SRT/VTT picker)
    if (subsDialogOpen) {
        SubtitlesModal(
            videoTitle = currentVideo.title,
            builtIn = sd?.subtitlesList.orEmpty(),
            subLang = state.prefs.subLang,
            subsVisible = subsVisible,
            onToggleVisible = { subsVisible = !subsVisible },
            onSelectUrl = { url ->
                subsDialogOpen = false
                scope.launch {
                    val parsed = runCatching { Providers.downloadSubtitle(url) }.getOrDefault(emptyList())
                    if (parsed.isNotEmpty()) {
                        activeCues = parsed
                        subsVisible = true
                        state.notify("Субтитры подключены (${parsed.size} строк)")
                    } else {
                        state.notify("Не удалось загрузить субтитры", isError = true)
                    }
                }
            },
            onPickLocal = {
                subsDialogOpen = false
                subFileLauncher.launch(arrayOf("text/*", "application/x-subrip", "*/*"))
            },
            onDismiss = { subsDialogOpen = false }
        )
    }
}

@Composable
private fun ActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) LinkyColors.Mint else LinkyColors.Control)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, null, tint = if (active) LinkyColors.Base else LinkyColors.Text, modifier = Modifier.size(16.dp))
        Text(
            label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) LinkyColors.Base else LinkyColors.Text
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebFallbackPlayer(url: String, referer: String?, modifier: Modifier = Modifier) {
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier = modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (failed) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(18.dp)) {
                Text(
                    "Внешний плеер не ответил в текущей сети",
                    color = LinkyColors.Danger,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Попробуйте выбрать другую озвучку сверху или открыть серию позже",
                    color = LinkyColors.Dim,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.userAgentString = Providers.UA
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) failed = true
                            }
                        }
                        val hdrs = if (!referer.isNullOrBlank()) mapOf("Referer" to referer) else emptyMap()
                        loadUrl(url, hdrs)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun SubtitlesModal(
    videoTitle: String,
    builtIn: List<SubtitleTrackOption>,
    subLang: String,
    subsVisible: Boolean,
    onToggleVisible: () -> Unit,
    onSelectUrl: (String) -> Unit,
    onPickLocal: () -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf(videoTitle.substringBefore("—").trim()) }
    var hits by remember { mutableStateOf<List<SubtitleHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LinkyColors.Pop,
        shape = RoundedCornerShape(14.dp),
        title = { Text("Субтитры", style = MaterialTheme.typography.headlineMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Отображать субтитры", style = MaterialTheme.typography.bodyLarge)
                    Switch(
                        checked = subsVisible,
                        onCheckedChange = { onToggleVisible() },
                        colors = SwitchDefaults.colors(checkedTrackColor = LinkyColors.Mint, checkedThumbColor = LinkyColors.Base)
                    )
                }

                if (builtIn.isNotEmpty()) {
                    Text("Встроенные дорожки", style = MaterialTheme.typography.labelMedium, color = LinkyColors.Mint)
                    builtIn.take(5).forEach { track ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(LinkyColors.Control)
                                .clickable { onSelectUrl(track.url) }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(track.label, fontSize = 13.sp, color = LinkyColors.Text)
                        }
                    }
                }

                Text("Поиск OpenSubtitles", style = MaterialTheme.typography.labelMedium, color = LinkyColors.Mint)
                LinkySearchBar(
                    value = query,
                    onValueChange = { query = it },
                    onSubmit = {
                        scope.launch {
                            searching = true
                            hits = Providers.searchOpenSubtitles(query, subLang)
                            searching = false
                        }
                    },
                    placeholder = "Название для поиска субтитров…"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            scope.launch {
                                searching = true
                                hits = Providers.searchOpenSubtitles(query, subLang)
                                searching = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Mint, contentColor = LinkyColors.Base),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Найти", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Button(
                        onClick = onPickLocal,
                        colors = ButtonDefaults.buttonColors(containerColor = LinkyColors.Control, contentColor = LinkyColors.Text),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Файл .srt/.vtt", fontSize = 12.sp)
                    }
                }

                if (searching) {
                    CircularProgressIndicator(color = LinkyColors.Mint, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                } else if (hits.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 180.dp)) {
                        hits.take(5).forEach { h ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(LinkyColors.Panel)
                                    .clickable { onSelectUrl(h.url) }
                                    .padding(8.dp)
                            ) {
                                Text(h.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть", color = LinkyColors.Mint) }
        }
    )
}
