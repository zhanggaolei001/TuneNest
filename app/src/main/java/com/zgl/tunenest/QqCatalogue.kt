package com.zgl.tunenest

import android.os.SystemClock
import android.text.Html
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Public catalogue metadata only. Adapted from Alger androidQqMetadata.ts; see docs/REUSE-MATCH.md. */
class QqCatalogue(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
    .callTimeout(12, TimeUnit.SECONDS).followRedirects(false).build()) {
    private val cache = LinkedHashMap<String, Pair<Long,List<Song>>>()

    private var epoch = 0L

    fun clear() = synchronized(cache) {
        cache.clear()
        epoch += 1
    }

    fun search(query: String): List<Song> {
        val text = query.trim().take(300)
        if (text.isEmpty()) return emptyList()
        val requestEpoch = synchronized(cache) {
            cache[text]?.let { (time, songs) -> if (SystemClock.elapsedRealtime() - time < 300_000) return songs }
            epoch
        }
        val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
            .addQueryParameter("w", text).addQueryParameter("p", "1").addQueryParameter("n", "8")
            .addQueryParameter("format", "json").addQueryParameter("new_json", "1").build()
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0")
            .header("Referer", "https://y.qq.com/").build()
        val songs = http.newCall(request).execute().use { response ->
            val body = response.body
            check(response.code == 200 && body != null && !body.source().request(2_097_153L)) {
                "QQ 音乐资料暂不可用，请稍后再试"
            }
            val json = runCatching { JSONObject(body.string()) }.getOrNull()
            check(json != null && json.optInt("code", -1) == 0) { "QQ 音乐资料查询失败，请稍后再试" }
            val list = json.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
                ?: error("QQ 音乐资料格式已变化")
            (0 until minOf(8, list.length())).mapNotNull { list.optJSONObject(it)?.asQqSong() }.distinctBy { it.id }
        }
        synchronized(cache) {
            if (epoch != requestEpoch) return songs
            cache[text] = SystemClock.elapsedRealtime() to songs
            if (cache.size > 48) cache.remove(cache.keys.first())
        }
        return songs
    }
}

private val qqMid = Regex("[a-zA-Z0-9]{1,64}")
private val qqYear = Regex("""^(\d{4})(?:-|$)""")
private fun JSONObject.field(vararg names: String): String = names.firstNotNullOfOrNull { name ->
    (opt(name) as? String)?.trim()?.takeIf(String::isNotEmpty)
}.orEmpty()
private fun String.asText() = Html.fromHtml(take(2048), Html.FROM_HTML_MODE_COMPACT).toString().trim()

private fun JSONObject.asQqSong(): Song? {
    val mid = field("mid", "songmid").takeIf(qqMid::matches) ?: return null
    val title = field("title", "name", "songname").asText().ifBlank { return null }
    val artists = optJSONArray("singer")?.let { singers ->
        (0 until minOf(32, singers.length())).mapNotNull {
            singers.optJSONObject(it)?.field("name")?.asText()?.takeIf(String::isNotBlank)
        }.joinToString(" / ")
    }.orEmpty()
    val album = optJSONObject("album")
    val albumName = album?.field("name", "title").orEmpty().ifBlank { field("albumname") }.asText()
    val albumMid = album?.field("mid").orEmpty().ifBlank { field("albummid") }
    val cover = if (qqMid.matches(albumMid)) "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg" else ""
    val date = field("time_public").ifBlank { album?.field("time_public").orEmpty() }
    val year = qqYear.find(date)?.groupValues?.get(1)?.takeUnless { it == "0000" }.orEmpty()
    val track = optInt("index_album").takeIf { it in 1..65535 } ?: optInt("belongCD").takeIf { it in 1..65535 } ?: 0
    val seconds = optLong("interval").takeIf { it in 1..86_400L } ?: 0L
    return Song("import:qq:$mid", title, artists, albumName, seconds * 1000L, cover,
        source = "import", sourceId = "qq:$mid", year = year, track = track)
}
