package com.zgl.tunenest

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebStorage
import java.util.concurrent.CountDownLatch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

private const val NETEASE = "https://music.163.com/"
private const val PAGE = 30
internal const val NO_FULL_TRACK = "网易云暂无可完整播放的版本，请检查登录状态或查看其他来源"
internal const val TRIAL_ONLY = "网易云仅提供试听，无法使用完整版本"
internal data class ArtistPage(val rows: List<Song>, val nextOffset: Int?)
private const val MAX_METADATA_BYTES = 8L * 1024 * 1024
/** Blocking gateway. The caller dispatches operations to IO. No media or account URL is persisted. */
class Sources(context: Context) {
    private val account = CloudAccount(context)
    companion object { const val LOGIN_URL = "https://music.163.com/#/login" }

    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS).followRedirects(false).build()

    private val bili = BiliSearch(BiliAccount(context)::searchCookie, { request ->
        readResponse(request, "B 站", 0)
    })

    private val writer = http.newBuilder().retryOnConnectionFailure(false).build()

    @Synchronized private fun cookies(): String = account.saved()?.header ?: runCatching { CookieManager.getInstance().getCookie(NETEASE) }
        .getOrNull().orEmpty().split(';').map { it.trim() }
        .filter { it.substringBefore('=') in setOf("MUSIC_U", "__csrf") && it.substringAfter('=', "").isNotBlank() }
        .joinToString("; ")

    // Local session presence only. The server remains authoritative for each request.
    fun loggedIn(): Boolean = cookies().split("; ").any { it.startsWith("MUSIC_U=") }

    fun accountLabel(): String? = account.saved()?.label ?: if (loggedIn()) "网易云账号" else null

    fun loginCookie(text: String): String {
        val header = CloudAccount.parse(text)
        val body = request("api/nuser/account/get", candidate = header)
        return account.accept(header, body)
    }

    // The app's only WebView is the official login. Never touch the system browser's data.
    @Synchronized fun logout() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台退出账号" }
        val jar = CookieManager.getInstance()
        val finished = CountDownLatch(1)
        var completed = false
        val failure = "退出未完成，请稍后重试"
        check(Handler(Looper.getMainLooper()).post {
            runCatching {
                WebStorage.getInstance().deleteAllData()
                jar.removeAllCookies { completed = true; finished.countDown() }
            }.onFailure { finished.countDown() }
        }) { failure }
        check(finished.await(5, TimeUnit.SECONDS) && completed) { failure }
        jar.flush()
        check(!jar.hasCookies()) { failure }
        account.clear()
    }

    private fun request(path: String, vararg args: Pair<String, String>, candidate: String? = null, form: Map<String,String>? = null): JSONObject {
        if (form != null) check(candidate != null && path in setOf(
            "api/playlist/create", "api/playlist/manipulate/tracks"))
        val url = NETEASE.toHttpUrl().newBuilder().addPathSegments(path)
        args.forEach { (key, value) -> url.addQueryParameter(key, value) }
        val builder = Request.Builder().url(url.build()).header("User-Agent", "TuneNest/1.0 (Android)")
            .header("Referer", NETEASE)
        // Searches, artwork lookups and public catalogue pages work anonymously.
        if (candidate != null) {
            check(form != null || path in setOf("api/nuser/account/get", "api/user/playlist", "api/v6/playlist/detail"))
            builder.header("Cookie",candidate)
        } else if (path in setOf("api/v6/playlist/detail", "api/song/lyric",
                "api/song/enhance/player/url", "api/song/enhance/download/url")) {
            cookies().takeIf { it.isNotEmpty() }?.let { builder.header("Cookie", it) }
        }
        if (form != null) {
            val fields = FormBody.Builder()
            form.forEach { (key, value) -> fields.add(key, value) }
            val csrf = candidate.orEmpty().split("; ").firstOrNull { it.startsWith("__csrf=") }?.substringAfter('=')
            if (!csrf.isNullOrEmpty()) fields.add("csrf_token", csrf)
            builder.post(fields.build())
        }
        return readResponse(builder.build(), "网易云音乐", 200, form != null, candidate != null)
    }

    private fun readResponse(request: Request, service: String, expectedCode: Int,
                             writing: Boolean = false, verifyingNetease: Boolean = false): JSONObject {
        val body = try {
            (if (writing) writer else http).newCall(request).execute().use { response ->
                if (!response.isSuccessful) sourceFailure(service, response.code)
                val payload = response.body ?: error("$service 没有返回有效资料，请稍后重试")
                // Check the decoded stream as well as Content-Length (gzip or chunked responses).
                check(payload.contentLength() <= MAX_METADATA_BYTES && !payload.source().request(MAX_METADATA_BYTES + 1)) {
                    "$service 返回的资料过大，请在官方页面查看"
                }
                JSONObject(payload.string())
            }
        } catch (_: SocketTimeoutException) {
            error("$service 连接超时，请重试")
        } catch (_: IOException) {
            error("无法连接$service，请检查网络后重试")
        } catch (_: JSONException) {
            error("$service 没有返回有效资料，请稍后重试")
        }
        val code = body.optInt("code", -1)
        if (verifyingNetease && code in listOf(301, 302, 401)) error("Cookie 已失效，请从网易云音乐重新复制")
        if (code != expectedCode) sourceFailure(service, code)
        return body
    }

    private fun sourceFailure(service: String, code: Int): Nothing = when (code) {
        301, 302, 401, -101 -> error("请先在${service}重新登录")
        403, -403, -412, -462, 412 -> error("$service 要求验证，请在官方页面查看")
        429, 460, -509 -> error("$service 请求过于频繁，请稍后再试")
        404 -> error("$service 暂时无法提供这项内容")
        else -> error("$service 暂时不可用，请稍后重试（$code）")
    }

    // Resolve the owner from the verified session, including sessions saved by older builds.
    internal fun myCatalogue(): Catalogue = catalogue(cookies())
    fun myPlaylists(): List<CloudPlaylist> = myCatalogue().lists

    internal fun exchange(): PlaylistExchange {
        val header = cookies()
        return PlaylistExchange({ catalogue(header) }) { path, fields ->
            check(header.isNotBlank() && header == cookies()) { "登录状态已变更，请重新打开歌单" }
            if (path == "api/v6/playlist/detail") request(path, *fields.toList().toTypedArray(), candidate = header)
            else request(path, candidate = header, form = fields)
        }
    }

    private fun catalogue(header: String): Catalogue {
        check(header.isNotBlank()) { "请先登录网易云音乐" }
        val identity = request("api/nuser/account/get", candidate = header)
        val uid = identity.optJSONObject("account")?.validId() ?: error("登录已失效，请重新登录网易云音乐")
        val lists = linkedMapOf<String, CloudPlaylist>()
        var offset = 0
        do {
            val page = request("api/user/playlist", "uid" to uid, "limit" to "100", "offset" to offset.toString(),
                "includeVideo" to "true", candidate = header)
            val rows = page.optJSONArray("playlist") ?: error("未能读取网易云歌单，请重试")
            val previous = lists.size
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: error("歌单列表不完整，请刷新重试")
                val id = row.validId() ?: error("歌单列表不完整，请刷新重试")
                val creator = row.optJSONObject("creator")
                val owner = row.text("userId").ifBlank { creator.text("userId") }
                val mine = if (owner.isNotBlank()) owner == uid else !row.optBoolean("subscribed", true)
                val liked = mine && row.optInt("specialType") == 5
                val name = if (liked) "我喜欢的音乐" else row.text("name").ifBlank { "未命名歌单" }
                lists[id] = CloudPlaylist(id, name, row.artwork(), mine, liked,
                    if (mine) "" else creator.text("nickname"), row.optInt("trackCount", -1), owner == uid && row.optInt("privacy", -1) == 10)
            }
            offset += rows.length()
            val more = page.optBoolean("more", rows.length() == 100)
            check(lists.size > previous || (!more && rows.length() == 0)) { "歌单列表不完整，请刷新重试" }
            if (!more) break
            check(header == cookies()) { "账号已更换，请刷新歌单" }
        } while (true)
        check(header == cookies()) { "账号已更换，请刷新歌单" }
        return Catalogue(uid, lists.values.sortedByDescending { it.liked })
    }

    fun search(query: String, type: String, page: Int): List<Hit> {
        if (query.isBlank()) return emptyList()
        require(page >= 0) { "页码无效" }
        if (type == "B站") return biliPage(query, page).rows
        val (kind, key) = when (type) {
            "歌曲" -> "1" to "songs"
            "歌手" -> "100" to "artists"
            "专辑" -> "10" to "albums"
            "歌单" -> "1000" to "playlists"
            else -> error("不支持此搜索类型")
        }
        val result = request("api/search/get/web", "s" to query.trim(), "type" to kind,
            "offset" to (page.toLong() * PAGE).toString(), "limit" to PAGE.toString())
            .optJSONObject("result") ?: error("网易云音乐未返回搜索结果，请重试")
        val count = result.optInt(key.dropLast(1) + "Count", -1)
        val array = result.optJSONArray(key)
        // Empty searches may return only the count, without an array.
        check(array != null || (count >= 0 && count <= page.toLong() * PAGE)) { "网易云音乐返回的搜索资料不完整，请重试" }
        val rows = array.objects()
        if (type == "歌曲") {
            val summaries = rows.mapNotNull { it.asSong() }.distinctBy { it.id }
            // The web search often omits artwork. One batched request, never one per row.
            val full = runCatching { songsById(summaries.filter { it.cover.isBlank() }.map { it.sourceId }) }
                .getOrDefault(emptyMap())
            return summaries.map { summary ->
                val song = full[summary.sourceId] ?: summary
                Hit(song.sourceId, song.title, subtitle(song.artist, song.album), song.cover, type, song)
            }
        }
        return rows.mapNotNull { row ->
            val id = row.validId() ?: return@mapNotNull null
            val title = row.text("name").ifBlank { return@mapNotNull null }
            val sub = when (type) {
                "歌手" -> subtitle(row.count("musicSize", "首歌曲"), row.count("albumSize", "张专辑"))
                "专辑" -> subtitle(row.optJSONObject("artist").text("name"), row.count("size", "首"))
                else -> subtitle(row.optJSONObject("creator").text("nickname"), row.count("trackCount", "首"))
            }
            Hit(id, title, sub, row.artwork(), type, musicCount = row.optInt("musicSize", -1))
        }.distinctBy { it.id }
    }

    private fun songsById(ids: List<String>): Map<String, Song> = ids.distinct().chunked(100).flatMap { batch ->
        val data = request("api/song/detail", "ids" to batch.joinToString(",", "[", "]"))
        data.optJSONArray("songs").objects().mapNotNull { it.asSong() }.filter { it.sourceId in batch }
    }.associateBy { it.sourceId }

    // Search musicSize and artist/songs.total may differ. Advance by raw rows, not rendered IDs.
    internal fun artistPage(artistId: String, offset: Int): ArtistPage {
        val page = request("api/v1/artist/songs", "id" to validNumber(artistId), "work_type" to "1",
            "order" to "hot", "offset" to offset.toString(), "limit" to "100")
        val raw = page.optJSONArray("songs") ?: error("网易云未返回歌手曲库，请重试")
        val next = offset + raw.length()
        val more = page.optBoolean("more", next < page.optInt("total"))
        val songs = raw.objects().mapNotNull { it.asSong() }
        check(songs.size == raw.length() && (!more || next > offset)) { "曲库资料不完整，请重试" }
        return ArtistPage(songs, next.takeIf { more })
    }

    fun details(hit: Hit): List<Song> {
        val id = validNumber(hit.id)
        val response = when (hit.type) {
            "歌曲" -> return listOfNotNull(songsById(listOf(id))[id] ?: hit.song)
            "专辑" -> request("api/v1/album/$id")
            "歌单" -> request("api/v6/playlist/detail", "id" to id, "n" to "500")
            else -> error("请在官方页面查看")
        }
        val entity = response.optJSONObject(when (hit.type) {
            "专辑" -> "album"
            else -> "playlist"
        })
        check(entity != null && entity.validId() == id) { "未能核对所选内容，请重新搜索" }
        if (hit.type == "歌单") return entity.playlistSongs(::songsById)
        val tracks = response.optJSONArray("songs") ?: entity.optJSONArray("songs") ?: error("暂无可查看的歌曲，请在网易云音乐查看")
        return tracks.objects().mapNotNull { it.asSong() }
    }

    fun enrich(song: Song): Song {
        if (song.source != "netease" || song.uri.isNotBlank()) return song
        val id = validNumber(song.sourceId)
        val detailed = if (song.cover.isEmpty() || song.album.isEmpty() || song.duration <= 0L)
            runCatching { songsById(listOf(id))[id] }.getOrNull() else null
        val lyrics = song.lyrics.ifBlank {
            runCatching {
                val payload = request("api/song/lyric", "id" to id, "lv" to "-1")
                payload.optJSONObject("lrc").text("lyric").lineSequence()
                    .filterNot { it.trimStart('\uFEFF', ' ').startsWith('{') }
                    .joinToString("\n").trim()
            }.getOrDefault("")
        }
        return song.copy(lyrics = lyrics,
            artist = song.artist.ifBlank { detailed?.artist.orEmpty() },
            album = song.album.ifBlank { detailed?.album.orEmpty() },
            cover = song.cover.ifBlank { detailed?.cover.orEmpty() },
            duration = song.duration.takeIf { it > 0 } ?: detailed?.duration ?: 0L,
            year = song.year.ifBlank { detailed?.year.orEmpty() },
            track = song.track.takeIf { it > 0 } ?: detailed?.track ?: 0)
    }

    /** Download is checked on its own endpoint. Never turn a playback URL into an export. */
    fun resolve(song: Song, download: Boolean, quality: AudioQuality = AudioQuality.BEST): Stream {
        check(song.source == "netease") { "请在来源应用中打开这首歌" }
        val id = validNumber(song.sourceId)
        val reply = if (download) request("api/song/enhance/download/url", "id" to id, "br" to quality.bitrate.toString())
            else request("api/song/enhance/player/url", "ids" to "[$id]", "br" to quality.bitrate.toString())
        return neteaseStream(reply, id, download, song.duration)
    }

    fun clearBiliCache() = bili.clear()

    internal fun biliPage(query: String, page: Int): BiliSearchPage = bili.page(query, page)

    fun candidates(song: Song): List<Hit> {
        val query = listOf(song.artist, song.title).filter(String::isNotBlank).joinToString(" ")
        return biliPage(query, 0).rows
    }
}

/** A successful search, a fee flag, or a playable preview is not authorization to save. */
internal fun neteaseStream(reply: JSONObject, id: String, download: Boolean, durationMs: Long = 0): Stream {
    val denied = if (download) "网易云未授权保存完整文件，请在网易云音乐查看"
        else NO_FULL_TRACK
    val entry = if (download) reply.optJSONObject("data")
        else reply.optJSONArray("data").objects().firstOrNull { it.validId() == id }
    check(reply.optInt("code") == 200 && entry != null && entry.validId() == id && entry.optInt("code") == 200) { denied }
    check(entry.isNull("freeTrialInfo") && entry.clearFlag("trial") && entry.clearFlag("isTrial")) {
        TRIAL_ONLY
    }
    check(entry.isNull("drmKey") && entry.clearFlag("isEncrypted") && entry.clearFlag("needPay")) { denied }
    // Some ordinary MP3 playback replies omit encryptType. Require a full-length match
    // against the catalogue in that case. Downloads still require explicit "none".
    if (!download && entry.isNull("encryptType")) {
        val length = entry.optLong("time")
        check(entry.text("type").equals("mp3", ignoreCase = true) && entry.text("fee") == "0" &&
            length > 0 && durationMs > 0 && kotlin.math.abs(length - durationMs) <= 3000) { denied }
    } else check(entry.text("encryptType").equals("none", ignoreCase = true)) { denied }
    val url = trustedUrl(entry.text("url"), "music.126.net")
    val size = entry.optLong("size")
    val ext = entry.text("type").lowercase(Locale.ROOT)
    check(url.isNotBlank() && size > 0L && ext in setOf("mp3", "flac", "m4a", "wav")) { denied }
    if (download) {
        // Subscription-only and paid streams do not establish permission for an independent file.
        check(entry.text("fee") == "0" && entry.clearFlag("canExtend") && entry.clearFlag("needRenew") &&
            (entry.isNull("expireTime") || entry.text("expireTime").toLongOrNull()?.let { it <= 0 } == true)) { denied }
    }
    val bitrate = entry.optLong("br") / 1000
    val quality = ext.uppercase(Locale.ROOT) + if (bitrate > 0) " · $bitrate kbps" else ""
    val checksum = AudioChecksum.fromSource(entry.text("sha256"), entry.text("md5"))
    return Stream(url, ext, quality, size, checksum = checksum)
}

// Use the detail response, never the summary count. Personal cloud tracks can exceed trackCount.
internal fun JSONObject.playlistIds(): List<String> {
    val failure = "网易云曲目编号不完整，请刷新后重试"
    val count = optInt("trackCount", -1)
    val refs = optJSONArray("trackIds") ?: JSONArray().takeIf { isNull("trackIds") && count == 0 }
    check(refs != null && refs.length() >= count && (refs.length() > 0 || count == 0)) { failure }
    val ids = linkedSetOf<String>()
    for (index in 0 until refs.length()) {
        val id = refs.optJSONObject(index)?.validId()
        check(id != null && ids.add(id)) { failure }
    }
    check(optJSONArray("tracks").objects().all { it.validId()?.let(ids::contains) != false }) { failure }
    return ids.toList()
}

internal fun JSONObject.playlistSongs(lookup: (List<String>) -> Map<String, Song>): List<Song> {
    val order = playlistIds()
    val known = optJSONArray("tracks").objects().mapNotNull { it.asSong() }.associateBy { it.sourceId }.toMutableMap()
    for (batch in order.filterNot(known::containsKey).chunked(100)) {
        // A failed optional metadata lookup must not erase valid ordered membership.
        val extra = try { lookup(batch) }
        catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (_: IllegalStateException) { break }
        known.putAll(extra)
    }
    return order.map { id -> known[id] ?: Song("netease:$id", "资料暂缺", source = "netease", sourceId = id, available = false) }
}

private fun validNumber(id: String): String = id.toLongOrNull()?.takeIf { it > 0 }?.toString()
    ?: error("歌曲标识无效，请重新搜索")
// JSONObject.optBoolean silently treats numeric 1 and unrecognised flags as false.
private fun JSONObject.clearFlag(key: String) = isNull(key) || text(key).lowercase(Locale.ROOT) in setOf("0", "false")
private fun JSONObject.validId() = text("id").toLongOrNull()?.takeIf { it > 0 }?.toString()
private fun JSONObject?.text(key: String) = if (this == null || isNull(key)) "" else optString(key).trim()
private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else
    (0 until length()).mapNotNull { optJSONObject(it) }
private fun JSONObject.count(key: String, unit: String) = optInt(key, -1).takeIf { it >= 0 }?.let { "$it $unit" }.orEmpty()
private fun subtitle(vararg parts: String) = parts.filter(String::isNotBlank).joinToString(" · ")

internal fun trustedUrl(raw: String, domain: String): String {
    val url = (if (raw.startsWith("//")) "https:$raw" else raw).toHttpUrlOrNull() ?: return ""
    if (url.host != domain && !url.host.endsWith(".$domain")) return ""
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.port != (if (url.isHttps) 443 else 80)) return ""
    return url.newBuilder().scheme("https").port(443).build().toString()
}

private fun JSONObject.artwork(): String = sequenceOf("picUrl", "coverImgUrl", "img1v1Url", "blurPicUrl")
    .map { trustedUrl(text(it), "music.126.net") }.firstOrNull { it.isNotBlank() }.orEmpty()

private fun JSONObject.asSong(): Song? {
    val id = validId() ?: return null
    val title = text("name").ifBlank { return null }
    val album = optJSONObject("album") ?: optJSONObject("al")
    val artists = (optJSONArray("artists") ?: optJSONArray("ar")).objects()
        .map { it.text("name") }.filter { it.isNotBlank() }.joinToString(" / ")
    val year = album?.optLong("publishTime")?.takeIf { it > 0 }?.let { stamp ->
        SimpleDateFormat("yyyy", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }.format(Date(stamp))
    }.orEmpty()
    return Song(id = "netease:$id", title = title, artist = artists, album = album.text("name"),
        duration = optLong("duration", optLong("dt")).coerceAtLeast(0L), cover = album?.artwork().orEmpty(),
        source = "netease", sourceId = id, track = optInt("no").coerceAtLeast(0), year = year)
}
