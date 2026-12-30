package com.zgl.tunenest

import android.os.SystemClock
import android.text.Html
import android.util.LruCache
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.roundToLong

internal data class BiliSearchPage(val rows: List<Hit>, val hasMore: Boolean)

/** Shared by the version picker and direct search. Page numbers in the UI start at zero. */
internal class BiliSearch(
    private val cookie: () -> String?,
    private val load: (Request) -> JSONObject,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    private data class Key(val keyword: String, val page: Int)
    private data class Cached(val at: Long, val page: BiliSearchPage)
    private val cache = LruCache<Key, Cached>(12)
    private var session: ByteArray? = null
    private var generation = 0L

    @Synchronized fun clear() {
        generation++
        session = null
        cache.evictAll()
    }

    fun page(query: String, index: Int): BiliSearchPage {
        val keyword = query.trim()
        if (keyword.isEmpty()) return BiliSearchPage(emptyList(), false)
        require(keyword.length <= 500) { "搜索词太长，请缩短到 500 字以内" }
        require(index in 0 until Int.MAX_VALUE) { "搜索页码无效" }
        val key = Key(keyword, index)
        val header = cookie()?.takeIf(String::isNotBlank)
        // Keep neither session values nor search history on disk. Never share results across logins.
        val scope = header?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()) }
        val token = synchronized(this) {
            if (!scope.contentEquals(session)) {
                clear()
                session = scope
            }
            cache.get(key)?.let { if (clock() - it.at in 0L until 90_000L) return it.page }
            generation
        }
        val url = "https://api.bilibili.com/x/web-interface/search/type".toHttpUrl().newBuilder()
            .addQueryParameter("search_type", "video")
            .addQueryParameter("keyword", keyword)
            .addQueryParameter("page", (index + 1).toString())
            .build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "TuneNest/1.0 (Android)")
            .header("Referer", "https://www.bilibili.com/")
        if (header != null) request.header("Cookie", header)
        val data = load(request.build()).optJSONObject("data") ?: error("B 站未返回候选，请重试")
        val result = parsePage(data, index)
        check(header == cookie()?.takeIf(String::isNotBlank)) { "B 站账号已更换，请重新搜索" }
        synchronized(this) {
            check(token == generation) { "B 站搜索已更新，请重新搜索" }
            if (result.rows.isNotEmpty()) cache.put(key, Cached(clock(), result))
        }
        return result
    }
}

// Adapted from AlgerMusicPlayer's Android candidate rules (see docs/REUSE-SEARCH.md).
private val bvId = Regex("BV[A-Za-z0-9]{10}")
private val tags = Regex("<[^>]*>")
private val durationFormat = Regex("[0-9]{1,9}(?::[0-9]{1,2}){0,2}")

private fun cleanText(value: Any?): String {
    val text = (value as? String)?.take(4096)?.replace(tags, "") ?: return ""
    val decoded = if ('&' in text) Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT).toString() else text
    return decoded.trim().take(2000)
}

private fun durationLabel(value: Any?): String {
    val seconds = when (value) {
        is Number -> value.toDouble().takeIf { it.isFinite() && it > 0 }?.roundToLong() ?: return ""
        is String -> {
            if (!durationFormat.matches(value)) return ""
            val parts = value.split(':').map(String::toLong)
            if (parts.drop(1).any { it >= 60 }) return ""
            parts.fold(0L) { total, part -> total * 60 + part }
        }
        else -> return ""
    }
    return if (seconds <= 0) "" else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

private fun parsePage(data: JSONObject, index: Int): BiliSearchPage {
    val items = data.optJSONArray("result")
    if (items == null) {
        check(data.optInt("numResults", -1) == 0) { "B 站返回的候选资料不完整，请稍后重试" }
        return BiliSearchPage(emptyList(), false)
    }
    val seen = hashSetOf<String>()
    val rows = buildList {
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (!item.isNull("type") && item.optString("type") !in listOf("", "video")) continue
            val id = item.optString("bvid")
            if (!bvId.matches(id) || id in seen) continue
            val title = cleanText(item.opt("title"))
            if (title.isEmpty()) continue
            seen.add(id)
            val subtitle = listOf(cleanText(item.opt("author")), durationLabel(item.opt("duration")))
                .filter(String::isNotBlank).joinToString(" · ")
            add(Hit(id, title, subtitle, trustedUrl(item.optString("pic"), "hdslb.com"), "B站"))
        }
    }
    val pages = data.optInt("numPages", -1)
    val total = data.optLong("numResults", -1)
    val size = data.optInt("pagesize", -1)
    val more = rows.isNotEmpty() && when {
        pages >= 0 -> index + 1 < pages
        total >= 0 && size > 0 -> (index + 1L) * size < total
        else -> true // As in Alger, the UI also stops on a page with no new BV IDs.
    }
    return BiliSearchPage(rows, more)
}
