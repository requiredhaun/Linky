package app.linky.mobile.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linky.mobile.data.Video
import app.linky.mobile.data.formatDuration
import coil.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

@Composable
fun AmbientGlowLayer(
    enabled: Boolean,
    accent: Color = LinkyColors.Mint,
    modifier: Modifier = Modifier
) {
    if (!enabled) return
    Canvas(modifier = modifier.fillMaxSize()) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.13f), accent.copy(alpha = 0.03f), Color.Transparent),
                center = Offset(size.width * 0.85f, size.height * 0.12f),
                radius = size.width * 0.82f
            ),
            radius = size.width * 0.82f,
            center = Offset(size.width * 0.85f, size.height * 0.12f)
        )
    }
}

@Composable
fun HalftoneWaveCanvas(
    enabled: Boolean,
    animate: Boolean,
    modifier: Modifier = Modifier
) {
    if (!enabled) return
    val phaseState = if (animate) {
        val transition = rememberInfiniteTransition(label = "halftone")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 7200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "phase"
        )
    } else null

    Canvas(modifier = modifier) {
        val phase = phaseState?.value ?: 0.7f
        val step = 11.dp.toPx()
        var y = step
        while (y < size.height) {
            var x = step
            while (x < size.width) {
                val nx = x / size.width
                val ny = y / size.height
                val wave = (sin(nx * 4.8f + phase) * 0.5f + 0.5f) * (sin(ny * 3.2f - phase * 0.6f) * 0.5f + 0.5f)
                val edgeFade = (nx * 0.78f + (1f - ny) * 0.48f - 0.12f).coerceIn(0f, 1f)
                val radius = (wave * edgeFade * 3.6f).dp.toPx()
                if (radius > 0.7f) {
                    drawCircle(
                        color = LinkyColors.Mint.copy(alpha = (wave * edgeFade * 0.62f).coerceIn(0.06f, 0.62f)),
                        radius = radius,
                        center = Offset(x, y)
                    )
                }
                x += step
            }
            y += step
        }
    }
}

@Composable
fun LinkySearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    placeholder: String = "Название аниме или ссылка…",
    modifier: Modifier = Modifier
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(LinkyColors.Pop)
            .border(1.dp, LinkyColors.Line, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Rounded.Search,
            contentDescription = null,
            tint = LinkyColors.Dim,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = LinkyColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = ManropeFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    color = LinkyColors.Text
                ),
                cursorBrush = SolidColor(LinkyColors.Mint),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboardController?.hide()
                    focusManager.clearFocus()
                    onSubmit()
                }),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = { onValueChange("") }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Очистить", tint = LinkyColors.Dim, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
fun LinkyChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) LinkyColors.Mint else LinkyColors.Control)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontFamily = ManropeFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 12.5.sp,
            color = if (selected) LinkyColors.Base else LinkyColors.Text,
            maxLines = 1
        )
    }
}

@Composable
fun VideoCard(
    video: Video,
    progressFraction: Float? = null,
    dense: Boolean = false,
    onClick: () -> Unit,
    onChannelClick: (() -> Unit)? = null,
    onAddPlaylist: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(9.dp))
                .background(LinkyColors.Panel)
        ) {
            if (video.thumbnail.isNotBlank()) {
                AsyncImage(
                    model = video.thumbnail,
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = LinkyColors.Muted, modifier = Modifier.size(32.dp))
                }
            }
            // Platform pill top-left
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xCC0B0B0B))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    video.platform,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (video.platform == "Аниме") LinkyColors.Mint else LinkyColors.Text
                )
            }
            // Duration badge bottom-right
            if (video.duration > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0xD9000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        formatDuration(video.duration),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = LinkyColors.Text
                    )
                }
            }
            // Quick add-to-playlist icon top-right
            if (onAddPlaylist != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(28.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xCC111111))
                        .clickable(onClick = onAddPlaylist),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "В плейлист", tint = LinkyColors.Text, modifier = Modifier.size(16.dp))
                }
            }
            // Resume progress strip
            if (progressFraction != null && progressFraction > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color(0x66FFFFFF))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progressFraction.coerceIn(0f, 1f))
                            .background(LinkyColors.Mint)
                    )
                }
            }
        }
        Spacer(Modifier.height(if (dense) 6.dp else 8.dp))
        Text(
            text = video.title,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = if (dense) 13.5.sp else 14.5.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = video.channel.ifBlank { video.platform },
            style = MaterialTheme.typography.labelMedium,
            color = LinkyColors.Dim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (onChannelClick != null) Modifier.clickable(onClick = onChannelClick) else Modifier
        )
    }
}

@Composable
fun AnimePosterCard(
    video: Video,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.70f)
                .clip(RoundedCornerShape(9.dp))
                .background(LinkyColors.Panel)
        ) {
            if (video.thumbnail.isNotBlank()) {
                AsyncImage(
                    model = video.thumbnail,
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xCC0B0B0B))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    if (video.id.startsWith("y")) "Yummy" else "AniLiberty",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = LinkyColors.Mint
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = video.channel.ifBlank { video.title },
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = video.title.removePrefix(video.channel).trim().trimStart('·', ' '),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SkeletonBox(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "skel")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "alpha"
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(LinkyColors.Control.copy(alpha = alpha))
    )
}

@Composable
fun SectionHeading(
    title: String,
    accentWord: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineMedium)
            if (accentWord != null) {
                Spacer(Modifier.width(6.dp))
                Text(accentWord, style = MaterialTheme.typography.headlineMedium, color = LinkyColors.Mint)
            }
        }
        if (actionLabel != null && onAction != null) {
            Text(
                actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = LinkyColors.Mint,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}
