package app.linky.mobile.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.linky.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class ApkUpdateInfo(
    val current: String,
    val latest: String,
    val hasUpdate: Boolean,
    val downloadUrl: String,
    val assetSize: Long,
    val releaseUrl: String
)

object AppUpdateManager {
    private const val REPO = "requiredhaun/Linky"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun parseVersion(raw: String): Triple<Int, Int, Int> {
        val clean = raw.trim().trimStart('v', 'V')
        val nums = clean.split('.', '-', '+').mapNotNull { it.toIntOrNull() }
        return Triple(nums.getOrElse(0) { 0 }, nums.getOrElse(1) { 0 }, nums.getOrElse(2) { 0 })
    }

    private fun isNewer(latest: String, current: String): Boolean {
        val a = parseVersion(latest)
        val b = parseVersion(current)
        if (a.first != b.first) return a.first > b.first
        if (a.second != b.second) return a.second > b.second
        return a.third > b.third
    }

    suspend fun checkLatest(): ApkUpdateInfo = withContext(Dispatchers.IO) {
        val current = BuildConfig.VERSION_NAME
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Linky-Android/$current")
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 404) {
                return@withContext ApkUpdateInfo(current, current, false, "", 0, "https://github.com/$REPO/releases")
            }
            if (!resp.isSuccessful) error("GitHub вернул ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            val tag = json.optString("tag_name", current)
            val latest = tag.trimStart('v', 'V')
            val assets = json.optJSONArray("assets")
            var apkUrl = ""
            var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "")
                        apkSize = a.optLong("size", 0L)
                        break
                    }
                }
            }
            ApkUpdateInfo(
                current = current,
                latest = latest,
                hasUpdate = isNewer(latest, current) && apkUrl.isNotBlank(),
                downloadUrl = apkUrl,
                assetSize = apkSize,
                releaseUrl = json.optString("html_url", "https://github.com/$REPO/releases")
            )
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        url: String,
        onProgress: (Float) -> Unit
    ) = withContext(Dispatchers.IO) {
        require(
            url.startsWith("https://github.com/$REPO/") ||
                url.startsWith("https://objects.githubusercontent.com/")
        ) { "Недопустимый источник обновления" }

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val dst = File(dir, "Linky-Update.apk")
        val req = Request.Builder().url(url).header("User-Agent", "Linky-Android").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Не удалось скачать APK (${resp.code})")
            val body = resp.body ?: error("Пустой ответ")
            val total = body.contentLength().coerceAtLeast(1L)
            body.byteStream().use { input ->
                dst.outputStream().use { output ->
                    val buf = ByteArray(32 * 1024)
                    var readTotal = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        readTotal += n
                        onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                }
            }
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dst)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
