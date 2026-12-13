package app.linky.mobile.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class LinkyDatabase(context: Context) : SQLiteOpenHelper(context, "linky.sqlite", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS library (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun setSetting(key: String, value: String) {
        writableDatabase.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun getAllSettings(): Map<String, String> {
        val out = mutableMapOf<String, String>()
        readableDatabase.rawQuery("SELECT key, value FROM settings", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
        }
        return out
    }

    fun savePrefs(p: AppPrefs) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            fun put(k: String, v: String) {
                db.insertWithOnConflict(
                    "settings",
                    null,
                    ContentValues().apply {
                        put("key", k)
                        put("value", v)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            put("quality", p.quality)
            put("codec", p.codec)
            put("speed", p.speed.toString())
            put("autoplayNext", p.autoplayNext.toString())
            put("rememberPosition", p.rememberPosition.toString())
            put("skipSeconds", p.skipSeconds.toString())
            put("subsEnabled", p.subsEnabled.toString())
            put("subLang", p.subLang)
            put("subSize", p.subSize.toString())
            put("sponsorBlock", p.sponsorBlock.toString())
            put("sponsorAutoSkip", p.sponsorAutoSkip.toString())
            put("sponsorCategories", JSONArray(p.sponsorCategories).toString())
            put("enabledPlatforms", JSONArray(p.enabledPlatforms).toString())
            put("mixMode", p.mixMode)
            put("firstPlatform", p.firstPlatform)
            put("resultsPerPlatform", p.resultsPerPlatform.toString())
            put("region", p.region)
            put("lang", p.lang)
            put("safeSearch", p.safeSearch.toString())
            put("saveSearchHistory", p.saveSearchHistory.toString())
            put("suggestions", p.suggestions.toString())
            put("ytCookie", p.ytCookie)
            put("vkCookie", p.vkCookie)
            put("glow", p.glow.toString())
            put("dots", p.dots.toString())
            put("ecoMode", p.ecoMode.toString())
            put("reducedMotion", p.reducedMotion.toString())
            put("denseCards", p.denseCards.toString())
            put("historyDays", p.historyDays.toString())
            put("autoAppUpdate", p.autoAppUpdate.toString())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadPrefs(): AppPrefs {
        val m = getAllSettings()
        if (m.isEmpty()) return AppPrefs()
        fun strList(key: String, def: List<String>): List<String> = runCatching {
            val arr = JSONArray(m[key] ?: return def)
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrDefault(def)

        val d = AppPrefs()
        return AppPrefs(
            quality = m["quality"] ?: d.quality,
            codec = m["codec"] ?: d.codec,
            speed = m["speed"]?.toFloatOrNull() ?: d.speed,
            autoplayNext = m["autoplayNext"]?.toBooleanStrictOrNull() ?: d.autoplayNext,
            rememberPosition = m["rememberPosition"]?.toBooleanStrictOrNull() ?: d.rememberPosition,
            skipSeconds = m["skipSeconds"]?.toIntOrNull() ?: d.skipSeconds,
            subsEnabled = m["subsEnabled"]?.toBooleanStrictOrNull() ?: d.subsEnabled,
            subLang = m["subLang"] ?: d.subLang,
            subSize = m["subSize"]?.toIntOrNull() ?: d.subSize,
            sponsorBlock = m["sponsorBlock"]?.toBooleanStrictOrNull() ?: d.sponsorBlock,
            sponsorAutoSkip = m["sponsorAutoSkip"]?.toBooleanStrictOrNull() ?: d.sponsorAutoSkip,
            sponsorCategories = strList("sponsorCategories", d.sponsorCategories),
            enabledPlatforms = strList("enabledPlatforms", d.enabledPlatforms).ifEmpty { d.enabledPlatforms },
            mixMode = m["mixMode"] ?: d.mixMode,
            firstPlatform = m["firstPlatform"] ?: d.firstPlatform,
            resultsPerPlatform = m["resultsPerPlatform"]?.toIntOrNull() ?: d.resultsPerPlatform,
            region = m["region"] ?: d.region,
            lang = m["lang"] ?: d.lang,
            safeSearch = m["safeSearch"]?.toBooleanStrictOrNull() ?: d.safeSearch,
            saveSearchHistory = m["saveSearchHistory"]?.toBooleanStrictOrNull() ?: d.saveSearchHistory,
            suggestions = m["suggestions"]?.toBooleanStrictOrNull() ?: d.suggestions,
            ytCookie = m["ytCookie"] ?: "",
            vkCookie = m["vkCookie"] ?: "",
            glow = m["glow"]?.toBooleanStrictOrNull() ?: d.glow,
            dots = m["dots"]?.toBooleanStrictOrNull() ?: d.dots,
            ecoMode = m["ecoMode"]?.toBooleanStrictOrNull() ?: d.ecoMode,
            reducedMotion = m["reducedMotion"]?.toBooleanStrictOrNull() ?: d.reducedMotion,
            denseCards = m["denseCards"]?.toBooleanStrictOrNull() ?: d.denseCards,
            historyDays = m["historyDays"]?.toIntOrNull() ?: d.historyDays,
            autoAppUpdate = m["autoAppUpdate"]?.toBooleanStrictOrNull() ?: d.autoAppUpdate
        )
    }

    private fun putLib(key: String, raw: String) {
        writableDatabase.insertWithOnConflict(
            "library",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", raw)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun getLib(key: String): String? {
        readableDatabase.rawQuery("SELECT value FROM library WHERE key = ?", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun saveHistory(items: List<HistoryEntry>) {
        putLib("history", JSONArray().apply { items.forEach { put(it.toJson()) } }.toString())
    }

    fun loadHistory(): List<HistoryEntry> = runCatching {
        val arr = JSONArray(getLib("history") ?: return emptyList())
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(HistoryEntry::fromJson) }
    }.getOrDefault(emptyList())

    fun saveLikes(items: List<Video>) {
        putLib("likes", JSONArray().apply { items.forEach { put(it.toJson()) } }.toString())
    }

    fun loadLikes(): List<Video> = runCatching {
        val arr = JSONArray(getLib("likes") ?: return emptyList())
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Video::fromJson) }
    }.getOrDefault(emptyList())

    fun savePlaylists(items: List<Playlist>) {
        putLib("playlists", JSONArray().apply { items.forEach { put(it.toJson()) } }.toString())
    }

    fun loadPlaylists(): List<Playlist> = runCatching {
        val arr = JSONArray(getLib("playlists") ?: return emptyList())
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Playlist::fromJson) }
    }.getOrDefault(emptyList())

    fun saveChannels(items: List<ChannelRef>) {
        putLib("channels", JSONArray().apply { items.forEach { put(it.toJson()) } }.toString())
    }

    fun loadChannels(): List<ChannelRef> = runCatching {
        val arr = JSONArray(getLib("channels") ?: return emptyList())
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(ChannelRef::fromJson) }
    }.getOrDefault(emptyList())

    fun saveSearchHistory(items: List<String>) {
        putLib("queries", JSONArray(items).toString())
    }

    fun loadSearchHistory(): List<String> = runCatching {
        val arr = JSONArray(getLib("queries") ?: return emptyList())
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    fun exportJson(prefs: AppPrefs, likes: List<Video>, playlists: List<Playlist>, channels: List<ChannelRef>): String {
        val root = JSONObject().apply {
            put("app", "Linky")
            put("version", "0.4.1")
            put("likes", JSONArray().apply { likes.forEach { put(it.toJson()) } })
            put("lists", JSONArray().apply { playlists.forEach { put(it.toJson()) } })
            put("channels", JSONArray().apply { channels.forEach { put(it.toJson()) } })
            // Never export cookies!
            put("prefs", JSONObject().apply {
                put("quality", prefs.quality)
                put("speed", prefs.speed)
                put("skipSeconds", prefs.skipSeconds)
                put("sponsorBlock", prefs.sponsorBlock)
                put("mixMode", prefs.mixMode)
                put("glow", prefs.glow)
                put("dots", prefs.dots)
                put("ecoMode", prefs.ecoMode)
            })
        }
        return root.toString(2)
    }

    fun resetAll() {
        writableDatabase.delete("settings", null, null)
        writableDatabase.delete("library", null, null)
    }
}
