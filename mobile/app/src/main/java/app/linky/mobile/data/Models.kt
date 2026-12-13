package app.linky.mobile.data

import org.json.JSONArray
import org.json.JSONObject

data class Video(
    val platform: String,
    val id: String,
    val url: String = "",
    val title: String = "",
    val channel: String = "",
    val channelId: String = "",
    val channelUrl: String = "",
    val channelAvatar: String = "",
    val thumbnail: String = "",
    val duration: Double = 0.0
) {
    val key: String get() = "$platform:$id"

    fun toJson(): JSONObject = JSONObject().apply {
        put("platform", platform)
        put("id", id)
        put("url", url)
        put("title", title)
        put("channel", channel)
        put("channel_id", channelId)
        put("channel_url", channelUrl)
        put("channel_avatar", channelAvatar)
        put("thumbnail", thumbnail)
        put("duration", duration)
    }

    companion object {
        fun fromJson(o: JSONObject): Video = Video(
            platform = o.optString("platform", "Rutube"),
            id = o.optString("id", ""),
            url = o.optString("url", ""),
            title = o.optString("title", ""),
            channel = o.optString("channel", ""),
            channelId = o.optString("channel_id", ""),
            channelUrl = o.optString("channel_url", ""),
            channelAvatar = o.optString("channel_avatar", ""),
            thumbnail = o.optString("thumbnail", ""),
            duration = o.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
        )
    }
}

data class ChannelRef(
    val platform: String,
    val id: String,
    val name: String,
    val url: String = "",
    val avatar: String = "",
    val videoId: String = ""
) {
    val key: String get() = "$platform:${id.ifBlank { url.ifBlank { name } }}"

    fun toJson(): JSONObject = JSONObject().apply {
        put("platform", platform)
        put("id", id)
        put("name", name)
        put("url", url)
        put("avatar", avatar)
        put("videoId", videoId)
    }

    companion object {
        fun fromJson(o: JSONObject): ChannelRef = ChannelRef(
            platform = o.optString("platform", "Rutube"),
            id = o.optString("id", ""),
            name = o.optString("name", ""),
            url = o.optString("url", ""),
            avatar = o.optString("avatar", ""),
            videoId = o.optString("videoId", "")
        )

        fun fromVideo(v: Video): ChannelRef = ChannelRef(
            platform = v.platform,
            id = v.channelId.ifBlank {
                if (v.platform == "VK Видео") v.id.substringBefore("_") else ""
            },
            name = v.channel.ifBlank { v.platform },
            url = v.channelUrl,
            avatar = v.channelAvatar.ifBlank { v.thumbnail },
            videoId = v.id
        )
    }
}

data class SeasonInfo(
    val id: String,
    val name: String,
    val year: Int? = null,
    val kind: String = ""
)

data class DubSwitch(
    val dub: String,
    val id: String,
    val sameEpisode: Boolean = true
)

data class ChannelPage(
    val platform: String,
    val id: String,
    val name: String,
    val url: String,
    val avatar: String,
    val description: String,
    val subscribers: Long? = null,
    val totalVideos: Long? = null,
    val videos: List<Video> = emptyList(),
    val hasMore: Boolean = false,
    val seasons: List<SeasonInfo> = emptyList(),
    val dubs: List<String> = emptyList(),
    val activeDub: String = ""
)

data class StreamOption(
    val height: Int,
    val url: String,
    val audioUrl: String? = null,
    val isHls: Boolean = false
)

data class SkipSegment(
    val start: Double,
    val end: Double,
    val category: String
)

data class SubtitleTrackOption(
    val label: String,
    val lang: String,
    val url: String
)

data class SubtitleHit(
    val id: String,
    val name: String,
    val lang: String,
    val format: String,
    val url: String
)

data class SubtitleCue(
    val start: Double,
    val end: Double,
    val text: String
)

data class StreamData(
    val hlsUrl: String? = null,
    val hlsLevels: List<StreamOption> = emptyList(),
    val streams: List<StreamOption> = emptyList(),
    val referer: String? = null,
    val cookieHeader: String? = null,
    val userAgent: String? = null,
    val skipSegments: List<SkipSegment> = emptyList(),
    val episodes: List<Video> = emptyList(),
    val seasons: List<SeasonInfo> = emptyList(),
    val dubs: List<String> = emptyList(),
    val dubSwitches: List<DubSwitch> = emptyList(),
    val activeDub: String = "",
    val resolvedId: String? = null,
    val subtitleUrl: String? = null,
    val subtitlesList: List<SubtitleTrackOption> = emptyList(),
    val title: String? = null,
    val channel: String? = null,
    val channelId: String? = null,
    val channelUrl: String? = null,
    val channelAvatar: String? = null,
    val thumbnail: String? = null,
    val description: String? = null,
    val duration: Double = 0.0,
    val webFallbackUrl: String? = null
)

data class HistoryEntry(
    val video: Video,
    val time: Long,
    val position: Double
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("video", video.toJson())
        put("time", time)
        put("position", position)
    }

    companion object {
        fun fromJson(o: JSONObject): HistoryEntry = HistoryEntry(
            video = Video.fromJson(o.getJSONObject("video")),
            time = o.optLong("time", System.currentTimeMillis()),
            position = o.optDouble("position", 0.0).takeIf { !it.isNaN() } ?: 0.0
        )
    }
}

data class Playlist(
    val id: String,
    val title: String,
    val items: List<Video> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("items", JSONArray().apply { items.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): Playlist {
            val arr = o.optJSONArray("items") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let(Video::fromJson)
            }
            return Playlist(
                id = o.optString("id", ""),
                title = o.optString("title", "Плейлист"),
                items = list
            )
        }
    }
}

data class AppPrefs(
    val quality: String = "Авто",
    val codec: String = "Авто",
    val speed: Float = 1.0f,
    val autoplayNext: Boolean = true,
    val rememberPosition: Boolean = true,
    val skipSeconds: Int = 10,
    val subsEnabled: Boolean = false,
    val subLang: String = "ru",
    val subSize: Int = 18,
    val sponsorBlock: Boolean = true,
    val sponsorAutoSkip: Boolean = true,
    val sponsorCategories: List<String> = listOf("sponsor", "selfpromo", "intro", "outro"),
    val enabledPlatforms: List<String> = listOf("YouTube", "Rutube", "VK Видео", "Аниме"),
    val mixMode: String = "Чередовать",
    val firstPlatform: String = "YouTube",
    val resultsPerPlatform: Int = 20,
    val region: String = "RU",
    val lang: String = "ru",
    val safeSearch: Boolean = true,
    val saveSearchHistory: Boolean = true,
    val suggestions: Boolean = true,
    val ytCookie: String = "",
    val vkCookie: String = "",
    val glow: Boolean = true,
    val dots: Boolean = true,
    val ecoMode: Boolean = false,
    val reducedMotion: Boolean = false,
    val denseCards: Boolean = false,
    val historyDays: Int = 0,
    val autoAppUpdate: Boolean = true
)

sealed class NavRoute {
    data object Home : NavRoute()
    data class Search(val query: String = "", val filter: String = "Все") : NavRoute()
    data object AnimeCatalog : NavRoute()
    data object Library : NavRoute()
    data class PlaylistDetail(val playlistId: String) : NavRoute()
    data object Subscriptions : NavRoute()
    data class Channel(val ref: ChannelRef) : NavRoute()
    data class Watch(val video: Video, val startSec: Double? = null, val playlistId: String? = null) : NavRoute()
    data object Settings : NavRoute()
}

data class BrowserTab(
    val id: String,
    val route: NavRoute,
    val title: String,
    val pinned: Boolean = false
)

fun formatDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "0:00"
    val total = seconds.toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
