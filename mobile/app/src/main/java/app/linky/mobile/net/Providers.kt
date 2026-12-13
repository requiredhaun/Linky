package app.linky.mobile.net

import android.util.Base64
import app.linky.mobile.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object Providers {
    const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val inMemoryCookieJar = object : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            synchronized(list) {
                for (c in cookies) {
                    list.removeAll { it.name == c.name && it.path == c.path }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val list = store[url.host] ?: return emptyList()
            val now = System.currentTimeMillis()
            return synchronized(list) { list.filter { it.expiresAt >= now } }
        }
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(inMemoryCookieJar)
        .connectionPool(ConnectionPool(12, 60, TimeUnit.SECONDS))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // In-memory TTL caches for fast episode/dub switching
    private data class CachedPair<T>(val at: Long, val value: T)
    private val yaniCache = ConcurrentHashMap<String, CachedPair<Pair<JSONObject, List<JSONObject>>>>()
    private val alCache = ConcurrentHashMap<String, CachedPair<Pair<JSONObject, List<SeasonInfo>>>>()
    private val kodikEndpoints = ConcurrentHashMap<String, String>()

    private fun fixUrl(raw: String?): String {
        val s = raw?.trim().orEmpty()
        return when {
            s.startsWith("//") -> "https:$s"
            s.startsWith("http://") || s.startsWith("https://") -> s
            else -> ""
        }
    }

    private fun getText(url: String, headers: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url).header("User-Agent", UA)
        headers.forEach { (k, v) -> b.header(k, v) }
        httpClient.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("Источник недоступен (${resp.code})")
            return resp.body?.string().orEmpty()
        }
    }

    private fun getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject =
        JSONObject(getText(url, headers + ("Accept" to "application/json")))

    private fun cleanAnimeQuery(q: String): String {
        val words = q.trim().split(Regex("\\s+")).filter { w ->
            val low = w.lowercase()
            low !in setOf("аниме", "anime", "серия", "сезон", "смотреть", "онлайн", "озвучка")
        }
        return words.joinToString(" ").ifBlank { q.trim() }
    }

    // -------------------------------------------------------------------------
    // UNIFIED PARALLEL SEARCH
    // -------------------------------------------------------------------------
    suspend fun searchAll(
        query: String,
        prefs: AppPrefs,
        platformFilter: String = "Все",
        page: Int = 1
    ): Pair<List<Video>, List<String>> = coroutineScope {
        val active = if (platformFilter == "Все") prefs.enabledPlatforms else listOf(platformFilter)
        val errors = mutableListOf<String>()
        val jobs = active.map { plat ->
            plat to async(Dispatchers.IO) {
                runCatching { searchPlatform(plat, query, prefs, page) }
            }
        }
        val byPlat = linkedMapOf<String, List<Video>>()
        for ((plat, job) in jobs) {
            job.await().onSuccess { list ->
                if (list.isNotEmpty()) byPlat[plat] = list
            }.onFailure { e ->
                val raw = e.message.orEmpty()
                val friendly = when {
                    raw.contains("Unable to resolve host", true) || raw.contains("timeout", true) || raw.contains("reset", true) ->
                        "недоступен в текущей сети"
                    raw.contains("Too many follow-up", true) -> "требуются cookies или вход"
                    else -> raw.ifBlank { "недоступен" }
                }
                errors.add("$plat: $friendly")
            }
        }
        val orderedKeys = when (prefs.mixMode) {
            "Сначала выбранная" -> listOf(prefs.firstPlatform) + byPlat.keys.filter { it != prefs.firstPlatform }
            else -> byPlat.keys.toList()
        }
        val merged = mutableListOf<Video>()
        if (prefs.mixMode == "Чередовать") {
            val maxLen = byPlat.values.maxOfOrNull { it.size } ?: 0
            for (i in 0 until maxLen) {
                for (k in orderedKeys) {
                    byPlat[k]?.getOrNull(i)?.let(merged::add)
                }
            }
        } else {
            for (k in orderedKeys) {
                byPlat[k]?.let(merged::addAll)
            }
        }
        merged to errors
    }

    suspend fun searchPlatform(platform: String, query: String, prefs: AppPrefs, page: Int = 1): List<Video> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            val p = page.coerceAtLeast(1)
            val count = prefs.resultsPerPlatform.coerceIn(10, 40)

            // Direct URL support
            if (q.startsWith("http://") || q.startsWith("https://")) {
                if (p > 1) return@withContext emptyList()
                return@withContext parseDirectUrl(q)?.let { listOf(it) } ?: emptyList()
            }

            when (platform) {
                "Rutube" -> searchRutube(q, count, p, prefs)
                "Аниме" -> searchAnime(q, count, p)
                "YouTube" -> searchYouTube(q, count, p, prefs)
                "VK Видео" -> searchVk(q, count, p, prefs)
                else -> emptyList()
            }
        }

    fun parseDirectUrl(url: String): Video? {
        Regex("""rutube\.ru/(?:video|shorts|play/embed)/([a-fA-F0-9]{32})""").find(url)?.let { m ->
            val id = m.groupValues[1]
            return Video("Rutube", id, "https://rutube.ru/video/$id/", "Видео Rutube")
        }
        Regex("""(?:youtu\.be/|youtube\.com/(?:watch\?.*?v=|shorts/|embed/))([\w-]{11})""").find(url)?.let { m ->
            val id = m.groupValues[1]
            return Video("YouTube", id, "https://www.youtube.com/watch?v=$id", "Видео YouTube")
        }
        Regex("""(?:vkvideo\.ru|vk\.com|vk\.ru)/.*?video(-?\d+_\d+)""").find(url)?.let { m ->
            val id = m.groupValues[1]
            return Video("VK Видео", id, "https://vkvideo.ru/video$id", "Видео VK")
        }
        Regex("""aniliberty\.top/anime/releases/release/(\d+)""").find(url)?.let { m ->
            val id = m.groupValues[1]
            return Video("Аниме", "${id}_1", url, "Аниме AniLiberty", channelId = id)
        }
        return null
    }

    // -------------------------------------------------------------------------
    // RUTUBE
    // -------------------------------------------------------------------------
    private fun parseRutubeVideo(o: JSONObject): Video? {
        val id = o.optString("id", "").takeIf { it.length == 32 } ?: return null
        val dur = o.optDouble("duration", 0.0)
        if (dur <= 0.0) return null
        val author = o.optJSONObject("author")
        val aid = author?.opt("id")?.toString().orEmpty()
        val aurl = author?.optString("site_url", "").orEmpty().ifBlank {
            if (aid.isNotBlank()) "https://rutube.ru/channel/$aid/" else ""
        }
        return Video(
            platform = "Rutube",
            id = id,
            url = "https://rutube.ru/video/$id/",
            title = o.optString("title", "Без названия"),
            channel = author?.optString("name", "").orEmpty(),
            channelId = aid,
            channelUrl = aurl,
            channelAvatar = fixUrl(author?.optString("avatar_url", "")),
            thumbnail = fixUrl(o.optString("thumbnail_url", "")),
            duration = dur
        )
    }

    private fun searchRutube(query: String, count: Int, page: Int, prefs: AppPrefs): List<Video> {
        val url = "https://rutube.ru/api/search/video/".toHttpUrl().newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("format", "json")
            .addQueryParameter("adult", if (prefs.safeSearch) "false" else "true")
            .addQueryParameter("language", prefs.lang)
            .addQueryParameter("region", prefs.region)
            .addQueryParameter("page", "1")
            .build().toString()
        val res = getJson(url)
        val arr = res.optJSONArray("results") ?: return emptyList()
        val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseRutubeVideo) }
        val skip = (page - 1) * count
        return all.drop(skip).take(count)
    }

    private fun resolveRutube(id: String, prefs: AppPrefs): StreamData {
        val v = getJson("https://rutube.ru/api/play/options/$id/?format=json")
        val m3u8 = v.optJSONObject("video_balancer")?.optString("m3u8", "").orEmpty()
        if (m3u8.isBlank()) error("Rutube не предоставил поток")
        val author = v.optJSONObject("author")
        val aid = author?.opt("id")?.toString().orEmpty()
        val captions = v.optJSONArray("captions")
        var subUrl: String? = null
        val subList = mutableListOf<SubtitleTrackOption>()
        if (captions != null) {
            for (i in 0 until captions.length()) {
                val c = captions.optJSONObject(i) ?: continue
                val u = fixUrl(c.optString("url", c.optString("file", "")))
                val l = c.optString("lang", c.optString("language", ""))
                if (u.isNotBlank()) {
                    subList.add(SubtitleTrackOption("Субтитры ($l)", l, u))
                    if (subUrl == null && l == prefs.subLang) subUrl = u
                }
            }
        }
        return StreamData(
            hlsUrl = m3u8,
            referer = "https://rutube.ru/",
            subtitleUrl = subUrl,
            subtitlesList = subList,
            title = v.optString("title", "").ifBlank { null },
            channel = author?.optString("name", "")?.ifBlank { null },
            channelId = aid.ifBlank { null },
            channelUrl = author?.optString("site_url", "")?.ifBlank {
                if (aid.isNotBlank()) "https://rutube.ru/channel/$aid/" else null
            },
            channelAvatar = fixUrl(author?.optString("avatar_url", "")).ifBlank { null },
            thumbnail = fixUrl(v.optString("thumbnail_url", "")).ifBlank { null },
            description = v.optString("description", "").ifBlank { null },
            duration = (v.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0).let { d ->
                if (d > 36000.0) d / 1000.0 else d
            }
        )
    }

    // -------------------------------------------------------------------------
    // ANIME: YUMMYANIME (10,000+ titles) + ANILIBERTY + KODIK DIRECT HLS
    // -------------------------------------------------------------------------
    private fun yaniPoster(p: JSONObject?): String {
        if (p == null) return ""
        return listOf("big", "medium", "fullsize", "small")
            .firstNotNullOfOrNull { k -> p.optString(k, "").takeIf { it.isNotBlank() } }
            ?.let(::fixUrl).orEmpty()
    }

    private fun parseYaniCard(r: JSONObject): Video? {
        val aid = r.optLong("anime_id", 0L).takeIf { it > 0 } ?: return null
        val name = r.optString("title", "").trim().ifBlank { return null }
        val year = r.optInt("year", 0).takeIf { it > 0 }
        val typeObj = r.optJSONObject("type")
        val kind = typeObj?.optString("shortname", "")?.ifBlank { typeObj.optString("name", "") }.orEmpty()
        val title = when {
            year != null && kind.isNotBlank() -> "$name ($year) · $kind"
            year != null -> "$name ($year)"
            else -> name
        }
        val poster = yaniPoster(r.optJSONObject("poster"))
        val slug = r.optString("anime_url", "")
        val url = if (slug.isNotBlank()) "https://site.yummyani.me/catalog/item/$slug"
        else "https://site.yummyani.me/catalog/item/$aid"
        return Video(
            platform = "Аниме",
            id = "y${aid}_0",
            url = url,
            title = title,
            channel = name,
            channelId = "y$aid",
            channelUrl = url,
            channelAvatar = poster,
            thumbnail = poster,
            duration = 24.0 * 60.0
        )
    }

    private fun anilibertyImg(raw: String?): String {
        val s = raw?.trim().orEmpty()
        return when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            s.startsWith("/") -> "https://aniliberty.top$s"
            else -> ""
        }
    }

    private fun parseAniLibertyCard(r: JSONObject): Video? {
        val rid = r.optLong("id", 0L).takeIf { it > 0 } ?: return null
        val nameObj = r.optJSONObject("name")
        val main = nameObj?.optString("main", "")?.ifBlank { nameObj.optString("english", "") }
            ?.trim().orEmpty().ifBlank { return null }
        val year = r.optInt("year", 0).takeIf { it > 0 }
        val eps = r.optInt("episodes_total", 0).takeIf { it > 0 }
        val posterObj = r.optJSONObject("poster")
        val poster = anilibertyImg(
            posterObj?.optJSONObject("optimized")?.optString("src", "")
                ?.ifBlank { posterObj.optString("src", "") }
        )
        val url = "https://aniliberty.top/anime/releases/release/$rid"
        val title = buildString {
            append(main)
            if (year != null) append(" ($year)")
            if (eps != null) append(" · $eps сер.")
        }
        return Video(
            platform = "Аниме",
            id = "${rid}_1",
            url = url,
            title = title,
            channel = main,
            channelId = rid.toString(),
            channelUrl = url,
            channelAvatar = poster,
            thumbnail = poster,
            duration = (r.optDouble("average_duration_of_episode", 24.0)) * 60.0
        )
    }

    suspend fun animeCatalog(sort: String = "top", page: Int = 1, count: Int = 24): List<Video> =
        withContext(Dispatchers.IO) {
            val p = page.coerceAtLeast(1)
            val c = count.coerceIn(10, 40)
            if (sort == "aniliberty") {
                val res = getJson("https://aniliberty.top/api/v1/anime/catalog/releases?limit=$c&page=$p")
                val arr = res.optJSONArray("data") ?: return@withContext emptyList()
                return@withContext (0 until arr.length()).mapNotNull {
                    arr.optJSONObject(it)?.let(::parseAniLibertyCard)
                }
            }
            val offset = (p - 1) * c
            val builder = "https://api.yani.tv/anime".toHttpUrl().newBuilder()
                .addQueryParameter("offset", offset.toString())
                .addQueryParameter("limit", c.toString())
            when (sort) {
                "views" -> builder.addQueryParameter("sort", "views")
                "year" -> builder.addQueryParameter("sort", "year")
                "ongoing" -> {
                    builder.addQueryParameter("status", "ongoing")
                    builder.addQueryParameter("sort", "views")
                }
                else -> builder.addQueryParameter("sort", "top")
            }
            val res = getJson(builder.build().toString())
            val arr = res.optJSONArray("response") ?: return@withContext emptyList()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseYaniCard) }
                .filter { it.thumbnail.isNotBlank() }
        }

    private suspend fun searchAnime(query: String, count: Int, page: Int): List<Video> = coroutineScope {
        val cleaned = cleanAnimeQuery(query)
        val offset = (page - 1) * count
        val yaniJob = async(Dispatchers.IO) {
            runCatching {
                val u = "https://api.yani.tv/search".toHttpUrl().newBuilder()
                    .addQueryParameter("q", cleaned)
                    .addQueryParameter("limit", count.toString())
                    .addQueryParameter("offset", offset.toString())
                    .build().toString()
                val arr = getJson(u).optJSONArray("response") ?: JSONArray()
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseYaniCard) }
            }.getOrDefault(emptyList())
        }
        val alJob = async(Dispatchers.IO) {
            runCatching {
                val u = "https://aniliberty.top/api/v1/anime/catalog/releases".toHttpUrl().newBuilder()
                    .addQueryParameter("f[search]", cleaned)
                    .addQueryParameter("limit", count.toString())
                    .addQueryParameter("page", page.toString())
                    .build().toString()
                val arr = getJson(u).optJSONArray("data") ?: JSONArray()
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseAniLibertyCard) }
            }.getOrDefault(emptyList())
        }
        val seenIds = mutableSetOf<String>()
        val seenNames = mutableSetOf<String>()
        val out = mutableListOf<Video>()
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        for (card in yaniJob.await() + alJob.await()) {
            val nk = norm(card.channel)
            if (seenIds.add(card.id) && (nk.isEmpty() || seenNames.add(nk))) {
                out.add(card)
            }
        }
        out
    }

    private fun fetchYaniBundle(aid: String): Pair<JSONObject, List<JSONObject>> {
        val now = System.currentTimeMillis()
        yaniCache[aid]?.takeIf { now - it.at < 180_000 }?.let { return it.value }
        val detail = getJson("https://api.yani.tv/anime/$aid").optJSONObject("response")
            ?: error("Аниме не найдено")
        val videosArr = runCatching {
            getJson("https://api.yani.tv/anime/$aid/videos").optJSONArray("response")
        }.getOrNull() ?: JSONArray()
        val list = (0 until videosArr.length()).mapNotNull { videosArr.optJSONObject(it) }
        val pair = detail to list
        if (list.isNotEmpty()) {
            if (yaniCache.size > 24) yaniCache.clear()
            yaniCache[aid] = CachedPair(now, pair)
        }
        return pair
    }

    private fun isKodikUrl(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("kodik") || low.contains("aniqit")
    }

    private fun parseEpNum(s: String): Double =
        Regex("""\d+(?:[.,]\d+)?""").find(s)?.value?.replace(',', '.')?.toDoubleOrNull() ?: 9999.0

    private fun collectYaniDubsAndEpisodes(
        videos: List<JSONObject>,
        aid: String,
        titleMain: String,
        poster: String,
        chUrl: String,
        wantedDub: String
    ): Triple<List<String>, String, List<Video>> {
        val byDub = mutableMapOf<String, MutableList<JSONObject>>()
        for (item in videos) {
            val iframe = fixUrl(item.optString("iframe_url", ""))
            if (iframe.isBlank()) continue
            val dub = item.optJSONObject("data")?.optString("dubbing", "Озвучка")?.trim()
                .orEmpty().ifBlank { "Озвучка" }
            byDub.getOrPut(dub) { mutableListOf() }.add(item)
        }
        val dubs = byDub.entries.sortedWith(
            compareByDescending<Map.Entry<String, MutableList<JSONObject>>> { e ->
                e.value.any { isKodikUrl(it.optString("iframe_url", "")) }
            }.thenByDescending { e ->
                e.value.map { it.optString("number", "") }.toSet().size
            }.thenBy { it.key }
        ).map { it.key }

        val activeDub = dubs.firstOrNull { it == wantedDub } ?: dubs.firstOrNull().orEmpty()
        val list = byDub[activeDub].orEmpty()
        val byEp = linkedMapOf<String, JSONObject>()
        for (item in list) {
            val num = item.optString("number", "1").trim()
            val prev = byEp[num]
            if (prev == null || (isKodikUrl(item.optString("iframe_url", "")) && !isKodikUrl(prev.optString("iframe_url", "")))) {
                byEp[num] = item
            }
        }
        val episodes = byEp.entries.sortedBy { parseEpNum(it.key) }.map { (num, item) ->
            val vid = item.optLong("video_id", 0L)
            Video(
                platform = "Аниме",
                id = "y${aid}_$vid",
                url = chUrl,
                title = "$titleMain — Серия $num",
                channel = titleMain,
                channelId = "y$aid",
                channelUrl = chUrl,
                channelAvatar = poster,
                thumbnail = poster,
                duration = item.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
            )
        }
        return Triple(dubs, activeDub, episodes)
    }

    private fun parseYaniSeasons(detail: JSONObject): List<SeasonInfo> {
        val arr = detail.optJSONArray("viewing_order") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optLong("anime_id", 0L).takeIf { it > 0 } ?: return@mapNotNull null
            val name = o.optString("title", "").trim().ifBlank { return@mapNotNull null }
            val year = o.optInt("year", 0).takeIf { it > 0 }
            val kind = o.optJSONObject("type")?.optString("shortname", "").orEmpty()
            SeasonInfo("y$id", name, year, kind)
        }
    }

    private fun decodeKodikSrc(src: String): String? {
        val trimmed = src.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        if (trimmed.startsWith("//")) return "https:$trimmed"
        for (shift in 0..25) {
            val rotated = buildString(trimmed.length) {
                for (c in trimmed) {
                    append(
                        when (c) {
                            in 'A'..'Z' -> ('A'.code + (c.code - 'A'.code + shift) % 26).toChar()
                            in 'a'..'z' -> ('a'.code + (c.code - 'a'.code + shift) % 26).toChar()
                            else -> c
                        }
                    )
                }
            }
            val decoded = runCatching {
                String(Base64.decode(rotated, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull() ?: continue
            if (decoded.contains(".m3u8") || decoded.contains("://") || decoded.startsWith("//")) {
                return fixUrl(decoded)
            }
        }
        return null
    }

    private fun extractKodikHls(iframeUrl: String): Triple<List<StreamOption>, String, String> {
        val url = fixUrl(iframeUrl)
        val parsed = url.toHttpUrl()
        val host = parsed.host
        val html = getText(url, mapOf("Referer" to "https://site.yummyani.me/"))
        val upRaw = Regex("""urlParams\s*=\s*'([^']+)'""").find(html)?.groupValues?.get(1)
            ?: error("Kodik не вернул параметры потока")
        val up = JSONObject(upRaw)
        fun grab(pat: String) = Regex(pat).find(html)?.groupValues?.get(1)
        val vtype = grab("""(?:vInfo|videoInfo)\.type\s*=\s*['"]([^'"]+)['"]""")
            ?: grab("""\btype\s*=\s*['"](seria|video)['"]""")
            ?: error("Нет типа видео Kodik")
        val vhash = grab("""(?:vInfo|videoInfo)\.hash\s*=\s*['"]([^'"]+)['"]""")
            ?: error("Нет хэша Kodik")
        val vid = grab("""(?:vInfo|videoInfo)\.id\s*=\s*['"]([^'"]+)['"]""")
            ?: grab("""\bvideoId\s*=\s*['"]([^'"]+)['"]""")
            ?: error("Нет ID видео Kodik")

        val jsPath = grab("""(/assets/js/app\.player_single\.[a-f0-9]+\.js)""").orEmpty()
        val cacheKey = "$host:$jsPath"
        var endpoint = kodikEndpoints[cacheKey] ?: "/ftor"

        val refDecoded = runCatching {
            URLDecoder.decode(up.optString("ref", ""), "UTF-8")
        }.getOrDefault(up.optString("ref", ""))

        fun buildPost(ep: String): Request {
            val form = FormBody.Builder()
                .add("d", up.optString("d", "site.yummyani.me"))
                .add("d_sign", up.optString("d_sign", ""))
                .add("pd", up.optString("pd", host))
                .add("pd_sign", up.optString("pd_sign", ""))
                .add("ref", refDecoded)
                .add("ref_sign", up.optString("ref_sign", ""))
                .add("bad_user", "false")
                .add("cdn_is_working", "true")
                .add("type", vtype)
                .add("hash", vhash)
                .add("id", vid)
                .build()
            return Request.Builder()
                .url("https://$host$ep")
                .header("User-Agent", UA)
                .header("Origin", "https://$host")
                .header("Referer", url)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(form)
                .build()
        }

        var respBody = ""
        httpClient.newCall(buildPost(endpoint)).execute().use { r ->
            if (r.code == 404 || r.code == 405) {
                if (jsPath.isNotBlank()) {
                    val js = runCatching { getText("https://$host$jsPath") }.getOrDefault("")
                    val b64 = Regex("""url:\s*atob\("([^"]+)"\)""").find(js)?.groupValues?.get(1)
                    val ep = b64?.let { runCatching { String(Base64.decode(it, Base64.DEFAULT)) }.getOrNull() }
                    if (ep != null && ep.startsWith("/")) {
                        endpoint = ep
                        kodikEndpoints[cacheKey] = ep
                    }
                }
            } else if (!r.isSuccessful) {
                error("Kodik недоступен (${r.code})")
            } else {
                respBody = r.body?.string().orEmpty()
            }
        }
        if (respBody.isBlank()) {
            httpClient.newCall(buildPost(endpoint)).execute().use { r ->
                if (!r.isSuccessful) error("Kodik недоступен (${r.code})")
                respBody = r.body?.string().orEmpty()
            }
        }
        val links = JSONObject(respBody).optJSONObject("links")
            ?: error("Kodik не вернул ссылки на видео")
        val levels = mutableListOf<StreamOption>()
        val keys = links.keys()
        while (keys.hasNext()) {
            val qStr = keys.next()
            val h = qStr.toIntOrNull() ?: continue
            val src = links.optJSONArray(qStr)?.optJSONObject(0)?.optString("src", "").orEmpty()
            val decoded = decodeKodikSrc(src) ?: continue
            if (decoded.isNotBlank()) levels.add(StreamOption(h, decoded, isHls = true))
        }
        levels.sortByDescending { it.height }
        val primary = levels.firstOrNull()?.url ?: error("Не удалось расшифровать поток Kodik")
        return Triple(levels, primary, "https://$host/")
    }

    private fun resolveYani(id: String): StreamData {
        val rest = id.removePrefix("y")
        val parts = rest.split('_')
        val aid = parts.getOrNull(0).orEmpty()
        val wantedVid = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        val (detail, videos) = fetchYaniBundle(aid)
        if (videos.isEmpty()) error("Серии для этого аниме пока недоступны")

        val titleMain = detail.optString("title", "Аниме")
        val poster = yaniPoster(detail.optJSONObject("poster"))
        val slug = detail.optString("anime_url", "")
        val chUrl = if (slug.isNotBlank()) "https://site.yummyani.me/catalog/item/$slug"
        else "https://site.yummyani.me/catalog/item/$aid"

        val chosen = if (wantedVid > 0) videos.firstOrNull { it.optLong("video_id", -1) == wantedVid } else null
        val wantedDub = chosen?.optJSONObject("data")?.optString("dubbing", "").orEmpty()
        val (dubs, activeDub, episodes) = collectYaniDubsAndEpisodes(videos, aid, titleMain, poster, chUrl, wantedDub)

        val target = chosen ?: episodes.firstOrNull()?.let { ep ->
            val fid = ep.id.substringAfter('_').toLongOrNull()
            videos.firstOrNull { it.optLong("video_id", -1) == fid }
        } ?: videos.first()

        val epNum = target.optString("number", "1").trim()
        val vidId = target.optLong("video_id", 0L)
        val iframeUrl = fixUrl(target.optString("iframe_url", ""))
        val kodikItem = if (isKodikUrl(iframeUrl)) target else videos.firstOrNull {
            it.optString("number", "").trim() == epNum &&
                it.optJSONObject("data")?.optString("dubbing", "") == activeDub &&
                isKodikUrl(it.optString("iframe_url", ""))
        } ?: videos.firstOrNull {
            it.optString("number", "").trim() == epNum &&
                isKodikUrl(it.optString("iframe_url", ""))
        }

        val (levels, primary, referer) = if (kodikItem != null) {
            extractKodikHls(kodikItem.optString("iframe_url", ""))
        } else {
            Triple(emptyList(), "", "https://site.yummyani.me/")
        }

        val skips = mutableListOf<SkipSegment>()
        val skipsObj = target.optJSONObject("skips")
        for ((field, cat) in listOf("opening" to "intro", "ending" to "outro")) {
            val so = skipsObj?.optJSONObject(field) ?: continue
            val t = so.optDouble("time", Double.NaN)
            val len = so.optDouble("length", Double.NaN)
            if (t.isFinite() && len.isFinite() && len > 2.0) skips.add(SkipSegment(t, t + len, cat))
        }

        val dubSwitches = dubs.mapNotNull { dn ->
            val same = videos.filter {
                it.optJSONObject("data")?.optString("dubbing", "")?.trim() == dn &&
                    it.optString("number", "").trim() == epNum
            }.maxByOrNull { isKodikUrl(it.optString("iframe_url", "")) }
            val fallback = videos.filter {
                it.optJSONObject("data")?.optString("dubbing", "")?.trim() == dn
            }.maxByOrNull { isKodikUrl(it.optString("iframe_url", "")) }
            val found = same ?: fallback ?: return@mapNotNull null
            val svid = found.optLong("video_id", 0L).takeIf { it > 0 } ?: return@mapNotNull null
            DubSwitch(dn, "y${aid}_$svid", same != null)
        }

        return StreamData(
            hlsUrl = primary.ifBlank { null },
            hlsLevels = levels,
            referer = referer,
            skipSegments = skips,
            episodes = episodes,
            seasons = parseYaniSeasons(detail),
            dubs = dubs,
            dubSwitches = dubSwitches,
            activeDub = activeDub,
            resolvedId = "y${aid}_$vidId",
            title = "$titleMain — Серия $epNum",
            channel = titleMain,
            channelId = "y$aid",
            channelUrl = chUrl,
            channelAvatar = poster,
            thumbnail = poster,
            description = detail.optString("description", "").ifBlank { null },
            duration = target.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            webFallbackUrl = if (primary.isBlank()) iframeUrl else null
        )
    }

    private fun fetchAniLibertyRelease(rid: String): Pair<JSONObject, List<SeasonInfo>> {
        val now = System.currentTimeMillis()
        alCache[rid]?.takeIf { now - it.at < 180_000 }?.let { return it.value }
        val rel = getJson("https://aniliberty.top/api/v1/anime/releases/$rid")
        val seasons = runCatching {
            val txt = getText("https://aniliberty.top/api/v1/anime/franchises/release/$rid")
            val arr = JSONArray(txt)
            val list = mutableListOf<SeasonInfo>()
            for (i in 0 until arr.length()) {
                val fr = arr.optJSONObject(i) ?: continue
                val frRels = fr.optJSONArray("franchise_releases") ?: continue
                for (j in 0 until frRels.length()) {
                    val r = frRels.optJSONObject(j)?.optJSONObject("release") ?: continue
                    val id = r.optLong("id", 0L).takeIf { it > 0 } ?: continue
                    val name = r.optJSONObject("name")?.optString("main", "").orEmpty().ifBlank { continue }
                    list.add(SeasonInfo(id.toString(), name, r.optInt("year", 0).takeIf { it > 0 }))
                }
            }
            list
        }.getOrDefault(emptyList())
        val pair = rel to seasons
        if (alCache.size > 24) alCache.clear()
        alCache[rid] = CachedPair(now, pair)
        return pair
    }

    private fun resolveAniLiberty(id: String): StreamData {
        val parts = id.split('_')
        val rid = parts.getOrNull(0).orEmpty()
        val wantedOrd = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val (rel, seasons) = fetchAniLibertyRelease(rid)
        val titleMain = rel.optJSONObject("name")?.optString("main", "")
            ?.ifBlank { rel.optJSONObject("name")?.optString("english", "Аниме") }.orEmpty().ifBlank { "Аниме" }
        val posterObj = rel.optJSONObject("poster")
        val poster = anilibertyImg(
            posterObj?.optJSONObject("optimized")?.optString("src", "")
                ?.ifBlank { posterObj.optString("src", "") }
        )
        val chUrl = "https://aniliberty.top/anime/releases/release/$rid"
        val epsArr = rel.optJSONArray("episodes") ?: JSONArray()
        val eps = (0 until epsArr.length()).mapNotNull { epsArr.optJSONObject(it) }
            .sortedBy { it.optDouble("ordinal", 0.0) }
        if (eps.isEmpty()) error("Серии пока недоступны")

        val ep = if (wantedOrd > 0) {
            eps.firstOrNull { abs(it.optDouble("ordinal", -1.0) - wantedOrd) < 0.01 } ?: eps.first()
        } else eps.first()

        fun ordStr(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        val epOrdStr = ordStr(ep.optDouble("ordinal", 1.0))
        val epName = ep.optString("name", "")
        val fullTitle = if (epName.isBlank()) "$titleMain — Серия $epOrdStr" else "$titleMain — Серия $epOrdStr: $epName"

        val levels = listOf(1080 to "hls_1080", 720 to "hls_720", 480 to "hls_480").mapNotNull { (h, k) ->
            val u = ep.optString(k, "").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            StreamOption(h, u.substringBefore("&country="), isHls = true)
        }
        val primary = levels.firstOrNull()?.url ?: error("Нет видеопотока для этой серии")
        val skips = mutableListOf<SkipSegment>()
        for ((f, cat) in listOf("opening" to "intro", "ending" to "outro")) {
            val so = ep.optJSONObject(f) ?: continue
            val s = so.optDouble("start", Double.NaN)
            val e = so.optDouble("stop", Double.NaN)
            if (s.isFinite() && e.isFinite() && e > s + 2.0) skips.add(SkipSegment(s, e, cat))
        }
        val queue = eps.map { e ->
            val os = ordStr(e.optDouble("ordinal", 1.0))
            val en = e.optString("name", "")
            val prevObj = e.optJSONObject("preview")
            val prev = anilibertyImg(
                prevObj?.optJSONObject("optimized")?.optString("src", "")
                    ?.ifBlank { prevObj.optString("src", "") }
            ).ifBlank { poster }
            Video(
                platform = "Аниме",
                id = "${rid}_$os",
                url = chUrl,
                title = if (en.isBlank()) "$titleMain — Серия $os" else "$titleMain — Серия $os: $en",
                channel = titleMain,
                channelId = rid,
                channelUrl = chUrl,
                channelAvatar = poster,
                thumbnail = prev,
                duration = e.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
            )
        }
        return StreamData(
            hlsUrl = primary,
            hlsLevels = levels,
            referer = "https://aniliberty.top/",
            skipSegments = skips,
            episodes = queue,
            seasons = seasons,
            resolvedId = "${rid}_$epOrdStr",
            title = fullTitle,
            channel = titleMain,
            channelId = rid,
            channelUrl = chUrl,
            channelAvatar = poster,
            thumbnail = poster,
            description = rel.optString("description", "").ifBlank { null },
            duration = ep.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
        )
    }

    // -------------------------------------------------------------------------
    // YOUTUBE (Native Innertube JSON API — no yt-dlp needed on Android!)
    // -------------------------------------------------------------------------
    private fun postYouTube(endpoint: String, payload: JSONObject, cookie: String): JSONObject {
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", UA)
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
            .post(body)
            .build()
        httpClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("YouTube недоступен (${r.code})")
            return JSONObject(r.body?.string().orEmpty())
        }
    }

    private fun parseDurationText(raw: String): Double {
        val parts = raw.trim().split(':').mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]).toDouble()
            2 -> (parts[0] * 60 + parts[1]).toDouble()
            else -> 0.0
        }
    }

    private fun searchYouTube(query: String, count: Int, page: Int, prefs: AppPrefs): List<Video> {
        if (page > 1) return emptyList()
        val ctx = JSONObject().put(
            "client",
            JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", "2.20250115.01.00")
                .put("hl", prefs.lang)
                .put("gl", prefs.region)
        )
        val res = postYouTube("search", JSONObject().put("context", ctx).put("query", query), prefs.ytCookie)
        val out = mutableListOf<Video>()
        fun walk(node: Any?) {
            if (out.size >= count || node == null) return
            when (node) {
                is JSONObject -> {
                    val vr = node.optJSONObject("videoRenderer")
                    if (vr != null) {
                        val vid = vr.optString("videoId", "")
                        if (vid.length == 11) {
                            val title = vr.optJSONObject("title")?.optJSONArray("runs")
                                ?.optJSONObject(0)?.optString("text", "").orEmpty()
                            val ownerRun = vr.optJSONObject("ownerText")?.optJSONArray("runs")?.optJSONObject(0)
                            val ch = ownerRun?.optString("text", "").orEmpty()
                            val cid = ownerRun?.optJSONObject("navigationEndpoint")
                                ?.optJSONObject("browseEndpoint")?.optString("browseId", "").orEmpty()
                            val durTxt = vr.optJSONObject("lengthText")?.optString("simpleText", "").orEmpty()
                            val thumb = vr.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                                ?.let { it.optJSONObject(it.length() - 1)?.optString("url", "") }.orEmpty()
                            val dur = parseDurationText(durTxt)
                            if (title.isNotBlank() && dur > 0) {
                                out.add(
                                    Video(
                                        platform = "YouTube",
                                        id = vid,
                                        url = "https://www.youtube.com/watch?v=$vid",
                                        title = title,
                                        channel = ch,
                                        channelId = cid,
                                        channelUrl = if (cid.isNotBlank()) "https://www.youtube.com/channel/$cid" else "",
                                        thumbnail = fixUrl(thumb),
                                        duration = dur
                                    )
                                )
                            }
                        }
                    } else {
                        val keys = node.keys()
                        while (keys.hasNext()) walk(node.opt(keys.next()))
                    }
                }
                is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i))
            }
        }
        walk(res)
        return out
    }

    private fun resolveYouTube(id: String, prefs: AppPrefs): StreamData {
        val clients = listOf(
            Triple("ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"),
            Triple("IOS", "20.03.02", "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_2_1 like Mac OS X;)"),
            Triple("ANDROID", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip")
        )
        var bestJson: JSONObject? = null
        var usedUa = UA
        for ((name, ver, ua) in clients) {
            val payload = JSONObject()
                .put("videoId", id)
                .put("contentCheckOk", true)
                .put("racyCheckOk", !prefs.safeSearch)
                .put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject()
                            .put("clientName", name)
                            .put("clientVersion", ver)
                            .put("hl", prefs.lang)
                            .put("gl", prefs.region)
                    )
                )
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", ua)
                .apply { if (prefs.ytCookie.isNotBlank()) header("Cookie", prefs.ytCookie) }
                .post(body)
                .build()
            val candidate = runCatching {
                httpClient.newCall(req).execute().use { r ->
                    if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null
                }
            }.getOrNull()
            val sd = candidate?.optJSONObject("streamingData")
            if (sd != null && (sd.has("hlsManifestUrl") || sd.has("adaptiveFormats") || sd.has("formats"))) {
                bestJson = candidate
                usedUa = ua
                break
            }
        }
        val root = bestJson ?: error("YouTube недоступен в текущей сети. Проверьте подключение или VPN.")
        val sd = root.optJSONObject("streamingData") ?: error("Нет доступных потоков YouTube")
        val vd = root.optJSONObject("videoDetails")

        val hlsManifest = sd.optString("hlsManifestUrl", "").takeIf { it.startsWith("http") }
        val adaptive = sd.optJSONArray("adaptiveFormats") ?: JSONArray()
        val formats = sd.optJSONArray("formats") ?: JSONArray()

        var bestAudio: String? = null
        for (i in 0 until adaptive.length()) {
            val f = adaptive.optJSONObject(i) ?: continue
            val mime = f.optString("mimeType", "")
            val u = f.optString("url", "")
            if (mime.startsWith("audio/mp4") && u.startsWith("http")) {
                bestAudio = u
            }
        }
        val byHeight = linkedMapOf<Int, StreamOption>()
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val h = f.optInt("height", 0)
            val u = f.optString("url", "")
            if (h > 0 && u.startsWith("http")) byHeight[h] = StreamOption(h, u)
        }
        if (bestAudio != null) {
            for (i in 0 until adaptive.length()) {
                val f = adaptive.optJSONObject(i) ?: continue
                val h = f.optInt("height", 0)
                val mime = f.optString("mimeType", "")
                val u = f.optString("url", "")
                if (h > 0 && mime.startsWith("video/") && u.startsWith("http") && h !in byHeight) {
                    byHeight[h] = StreamOption(h, u, audioUrl = bestAudio)
                }
            }
        }
        val streams = byHeight.values.sortedByDescending { it.height }

        // Subtitles
        val subList = mutableListOf<SubtitleTrackOption>()
        var primarySub: String? = null
        val capArr = root.optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks")
        if (capArr != null) {
            for (i in 0 until capArr.length()) {
                val t = capArr.optJSONObject(i) ?: continue
                val base = t.optString("baseUrl", "").takeIf { it.startsWith("http") } ?: continue
                val langCode = t.optString("languageCode", "")
                val vtt = if (base.contains("fmt=")) base else "$base&fmt=vtt"
                subList.add(SubtitleTrackOption("YouTube ($langCode)", langCode, vtt))
                if (primarySub == null && langCode.startsWith(prefs.subLang)) primarySub = vtt
            }
            if (primarySub == null && subList.isNotEmpty()) {
                val first = subList.first()
                val tr = "${first.url}&tlang=${prefs.subLang}"
                primarySub = tr
                subList.add(0, SubtitleTrackOption("Автоперевод (${prefs.subLang})", prefs.subLang, tr))
            }
        }

        val thumb = vd?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?.let { it.optJSONObject(it.length() - 1)?.optString("url", "") }.orEmpty()

        return StreamData(
            hlsUrl = hlsManifest,
            streams = streams,
            userAgent = usedUa,
            cookieHeader = prefs.ytCookie.ifBlank { null },
            subtitleUrl = primarySub,
            subtitlesList = subList,
            title = vd?.optString("title", "")?.ifBlank { null },
            channel = vd?.optString("author", "")?.ifBlank { null },
            channelId = vd?.optString("channelId", "")?.ifBlank { null },
            channelUrl = vd?.optString("channelId", "")?.takeIf { it.isNotBlank() }
                ?.let { "https://www.youtube.com/channel/$it" },
            thumbnail = fixUrl(thumb).ifBlank { null },
            description = vd?.optString("shortDescription", "")?.ifBlank { null },
            duration = vd?.optString("lengthSeconds", "0")?.toDoubleOrNull() ?: 0.0
        )
    }

    // -------------------------------------------------------------------------
    // VK VIDEO
    // -------------------------------------------------------------------------
    private fun searchVk(query: String, count: Int, page: Int, prefs: AppPrefs): List<Video> {
        if (page > 1) return emptyList()
        val u = "https://vkvideo.ru/".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .build().toString()
        val hdrs = mutableMapOf("Accept-Language" to "ru-RU,ru;q=0.9")
        if (prefs.vkCookie.isNotBlank()) hdrs["Cookie"] = prefs.vkCookie
        val html = getText(u, hdrs)
        val out = mutableListOf<Video>()
        val seen = mutableSetOf<String>()
        val rx = Regex("""href="/video(-?\d+_\d+)"[^>]*?(?:title="([^"]+)")?""")
        for (m in rx.findAll(html)) {
            if (out.size >= count) break
            val id = m.groupValues[1]
            if (!seen.add(id)) continue
            val title = m.groupValues[2].ifBlank { "VK Видео $id" }
            out.add(
                Video(
                    platform = "VK Видео",
                    id = id,
                    url = "https://vkvideo.ru/video$id",
                    title = title,
                    channel = "VK Видео",
                    channelId = id.substringBefore('_'),
                    duration = 0.0
                )
            )
        }
        return out
    }

    private fun resolveVk(id: String, prefs: AppPrefs): StreamData {
        val parts = id.split('_')
        if (parts.size != 2) error("Некорректный ID VK Видео")
        val extUrl = "https://vkvideo.ru/video_ext.php?oid=${parts[0]}&id=${parts[1]}&autoplay=0"
        val hdrs = mutableMapOf("Referer" to "https://vkvideo.ru/")
        if (prefs.vkCookie.isNotBlank()) hdrs["Cookie"] = prefs.vkCookie
        val html = runCatching { getText(extUrl, hdrs) }.getOrDefault("")
        fun unesc(s: String) = s.replace("\\/", "/").replace("\\u0026", "&")
        val hls = Regex(""""hls"\s*:\s*"(https?:[^"]+)"""").find(html)?.groupValues?.get(1)?.let(::unesc)
        val streams = listOf(1080, 720, 480, 360, 240).mapNotNull { h ->
            Regex(""""url$h"\s*:\s*"(https?:[^"]+)"""").find(html)?.groupValues?.get(1)
                ?.let { StreamOption(h, unesc(it)) }
        }
        val title = Regex(""""md_title"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)
        val author = Regex(""""md_author"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)
        return StreamData(
            hlsUrl = hls,
            streams = streams,
            referer = "https://vkvideo.ru/",
            cookieHeader = prefs.vkCookie.ifBlank { null },
            title = title,
            channel = author,
            channelId = parts[0],
            webFallbackUrl = if (hls == null && streams.isEmpty()) extUrl else null
        )
    }

    // -------------------------------------------------------------------------
    // RESOLVE STREAM, CHANNELS, SPONSORBLOCK & OPENSUBTITLES
    // -------------------------------------------------------------------------
    suspend fun resolveStream(video: Video, prefs: AppPrefs): StreamData = withContext(Dispatchers.IO) {
        when (video.platform) {
            "Rutube" -> resolveRutube(video.id, prefs)
            "Аниме" -> if (video.id.startsWith("y")) resolveYani(video.id) else resolveAniLiberty(video.id)
            "YouTube" -> resolveYouTube(video.id, prefs)
            "VK Видео" -> resolveVk(video.id, prefs)
            else -> error("Неизвестная платформа: ${video.platform}")
        }
    }

    suspend fun loadChannel(ref: ChannelRef, page: Int = 1, dubFilter: String = ""): ChannelPage =
        withContext(Dispatchers.IO) {
            when (ref.platform) {
                "Аниме" -> {
                    val rid = ref.id.ifBlank { ref.videoId.substringBefore('_') }
                    if (rid.startsWith("y")) {
                        val aid = rid.removePrefix("y")
                        val (detail, videos) = fetchYaniBundle(aid)
                        val name = detail.optString("title", ref.name)
                        val poster = yaniPoster(detail.optJSONObject("poster"))
                        val slug = detail.optString("anime_url", "")
                        val url = if (slug.isNotBlank()) "https://site.yummyani.me/catalog/item/$slug"
                        else "https://site.yummyani.me/catalog/item/$aid"
                        val (dubs, activeDub, eps) = collectYaniDubsAndEpisodes(videos, aid, name, poster, url, dubFilter)
                        ChannelPage(
                            platform = "Аниме",
                            id = "y$aid",
                            name = name,
                            url = url,
                            avatar = poster,
                            description = detail.optString("description", ""),
                            subscribers = detail.optLong("views", 0L).takeIf { it > 0 },
                            totalVideos = eps.size.toLong(),
                            videos = eps,
                            hasMore = false,
                            seasons = parseYaniSeasons(detail),
                            dubs = dubs,
                            activeDub = activeDub
                        )
                    } else {
                        val (rel, seasons) = fetchAniLibertyRelease(rid)
                        val name = rel.optJSONObject("name")?.optString("main", ref.name).orEmpty().ifBlank { ref.name }
                        val posterObj = rel.optJSONObject("poster")
                        val poster = anilibertyImg(
                            posterObj?.optJSONObject("optimized")?.optString("src", "")
                                ?.ifBlank { posterObj.optString("src", "") }
                        )
                        val url = "https://aniliberty.top/anime/releases/release/$rid"
                        val epsArr = rel.optJSONArray("episodes") ?: JSONArray()
                        val eps = (0 until epsArr.length()).mapNotNull { epsArr.optJSONObject(it) }
                            .sortedBy { it.optDouble("ordinal", 0.0) }
                            .map { e ->
                                val ord = e.optDouble("ordinal", 1.0)
                                val os = if (ord % 1.0 == 0.0) ord.toLong().toString() else ord.toString()
                                val en = e.optString("name", "")
                                val prevObj = e.optJSONObject("preview")
                                val prev = anilibertyImg(
                                    prevObj?.optJSONObject("optimized")?.optString("src", "")
                                        ?.ifBlank { prevObj.optString("src", "") }
                                ).ifBlank { poster }
                                Video(
                                    platform = "Аниме",
                                    id = "${rid}_$os",
                                    url = url,
                                    title = if (en.isBlank()) "$name — Серия $os" else "$name — Серия $os: $en",
                                    channel = name,
                                    channelId = rid,
                                    channelUrl = url,
                                    channelAvatar = poster,
                                    thumbnail = prev,
                                    duration = e.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
                                )
                            }
                        ChannelPage(
                            platform = "Аниме",
                            id = rid,
                            name = name,
                            url = url,
                            avatar = poster,
                            description = rel.optString("description", ""),
                            totalVideos = eps.size.toLong(),
                            videos = eps,
                            hasMore = false,
                            seasons = seasons
                        )
                    }
                }
                "Rutube" -> {
                    var cid = ref.id
                    if (cid.isBlank() && ref.videoId.isNotBlank()) {
                        cid = runCatching {
                            getJson("https://rutube.ru/api/video/${ref.videoId}/?format=json")
                                .optJSONObject("author")?.opt("id")?.toString().orEmpty()
                        }.getOrDefault("")
                    }
                    if (cid.isBlank()) error("Не удалось определить ID канала Rutube")
                    val profile = runCatching { getJson("https://rutube.ru/api/profile/user/$cid/?format=json") }.getOrNull()
                    val list = getJson("https://rutube.ru/api/video/person/$cid/?format=json&page=$page&ordering=-created_ts")
                    val arr = list.optJSONArray("results") ?: JSONArray()
                    val videos = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseRutubeVideo) }
                    ChannelPage(
                        platform = "Rutube",
                        id = cid,
                        name = profile?.optString("name", ref.name)?.ifBlank { ref.name } ?: ref.name,
                        url = "https://rutube.ru/channel/$cid/",
                        avatar = fixUrl(profile?.optString("avatar_url", ref.avatar)),
                        description = profile?.optString("description", "").orEmpty(),
                        subscribers = profile?.optLong("subscribers_count", 0L)?.takeIf { it > 0 },
                        totalVideos = list.optLong("count", videos.size.toLong()),
                        videos = videos,
                        hasMore = list.optBoolean("has_next", false)
                    )
                }
                else -> {
                    val found = searchPlatform(ref.platform, ref.name, AppPrefs(), page)
                    ChannelPage(
                        platform = ref.platform,
                        id = ref.id,
                        name = ref.name,
                        url = ref.url,
                        avatar = ref.avatar,
                        description = "",
                        videos = found,
                        hasMore = false
                    )
                }
            }
        }

    suspend fun sponsorSegments(videoId: String, categories: List<String>): List<SkipSegment> =
        withContext(Dispatchers.IO) {
            if (videoId.length != 11 || categories.isEmpty()) return@withContext emptyList()
            runCatching {
                val cats = JSONArray(categories).toString()
                val u = "https://sponsor.ajay.app/api/skipSegments".toHttpUrl().newBuilder()
                    .addQueryParameter("videoID", videoId)
                    .addQueryParameter("categories", cats)
                    .build().toString()
                val arr = JSONArray(getText(u))
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val seg = o.optJSONArray("segment") ?: return@mapNotNull null
                    SkipSegment(seg.optDouble(0), seg.optDouble(1), o.optString("category", "sponsor"))
                }
            }.getOrDefault(emptyList())
        }

    suspend fun searchOpenSubtitles(query: String, lang: String): List<SubtitleHit> =
        withContext(Dispatchers.IO) {
            val lang3 = when (lang) {
                "ru" -> "rus"
                "en" -> "eng"
                "de" -> "ger"
                "es" -> "spa"
                "fr" -> "fre"
                else -> "rus"
            }
            val clean = query.trim().replace(Regex("[^\\p{L}\\p{N}\\s-]"), " ").trim()
            if (clean.isBlank()) return@withContext emptyList()
            runCatching {
                val u = "https://rest.opensubtitles.org/search/query-${java.net.URLEncoder.encode(clean, "UTF-8")}/sublanguageid-$lang3"
                val arr = JSONArray(getText(u, mapOf("X-User-Agent" to "TemporaryUserAgent")))
                (0 until minOf(arr.length(), 15)).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val dl = o.optString("SubDownloadLink", "").takeIf { it.startsWith("http") } ?: return@mapNotNull null
                    SubtitleHit(
                        id = o.optString("IDSubtitleFile", i.toString()),
                        name = o.optString("SubFileName", o.optString("MovieName", "Субтитры")),
                        lang = o.optString("ISO639", lang),
                        format = o.optString("SubFormat", "srt"),
                        url = dl
                    )
                }
            }.getOrDefault(emptyList())
        }

    suspend fun downloadSubtitle(url: String): List<SubtitleCue> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext emptyList()
            val bytes = resp.body?.bytes() ?: return@withContext emptyList()
            val text = if (url.endsWith(".gz", ignoreCase = true) || (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())) {
                java.util.zip.GZIPInputStream(bytes.inputStream()).bufferedReader(Charsets.UTF_8).readText()
            } else {
                String(bytes, Charsets.UTF_8)
            }
            SubtitlesParser.parse(text)
        }
    }
}
