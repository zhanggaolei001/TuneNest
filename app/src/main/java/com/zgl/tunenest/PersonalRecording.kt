// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from AlgerMusicPlayer 7d4bcc1: only the connected user's own original recordings.
package com.zgl.tunenest

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** A single confirmed item, not a URL importer. Re-check uploader and recording after the dialog. */
internal class PersonalRecording(val hit: Hit, private val selected: BiliAccess.Own) {
    private fun unchanged() = check(selected.revision == BiliAccount.revision.value) { "B 站账号已变更，请重新选择" }

    suspend fun read(app: NestApplication): PickedAudio {
        unchanged()
        when (val fresh = checkBiliAccess(app, hit)) {
            is BiliAccess.Blocked -> error(fresh.reason)
            is BiliAccess.Unknown -> error(fresh.reason)
            is BiliAccess.Own -> check(fresh == selected) { "投稿已更新，请重新选择" }
        }
        val cookie = checkNotNull(BiliAccount(app).searchCookie()) { "请重新登录 B 站" }
        unchanged()
        val scope = currentCoroutineContext()
        scope.ensureActive()
        val client = app.http.newBuilder().cookieJar(CookieJar.NO_COOKIES).cache(null)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(90, TimeUnit.SECONDS).build()
        fun request() = Request.Builder().header("User-Agent", "TuneNest/1.0 (Android)")
            .header("Cache-Control", "no-store").header("Referer", "https://www.bilibili.com/video/${hit.id}/")
        val info = request().url("https://api.bilibili.com/x/player/playurl?bvid=${hit.id}&cid=${selected.cid}&fnval=16")
            .header("Cookie", cookie).build()
        val source = client.newCall(info).readForImport { response ->
            check(response.code == 200) { "B 站暂未提供此投稿的音频，请选择原文件" }
            val body = checkNotNull(response.body).source()
            check(!body.request(2L * 1024 * 1024 + 1))
            val json = JSONObject(body.readUtf8())
            check(json.opt("code") == 0 && json.biliRestriction() == null) { "无法读取此投稿，请在 B 站检查账号或选择原文件" }
            checkNotNull(json.optJSONObject("data")) { "投稿资料不完整" }
        }
        val url = ownTrack(source)
        unchanged()
        scope.ensureActive()
        val dir = File(app.cacheDir, "picked")
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "无法创建试听缓存" }
        val input = File.createTempFile("personal-", ".mp4", dir)
        try {
            // A fresh request: the B 站 account is never sent to a media host.
            client.newCall(request().url(url).header("Accept-Encoding", "identity").build()).readForImport { response ->
                check(response.code == 200 && response.header("Content-Range") == null) { "投稿音频不可用，请重新选择" }
                val body = checkNotNull(response.body)
                val size = body.contentLength()
                check(size > 0 && size < dir.usableSpace / 2) { "无法确认文件大小或手机空间不足" }
                body.byteStream().use { stream -> input.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        scope.ensureActive(); unchanged()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                } }
                check(input.length() == size) { "音频未下载完整，请重试" }
            }
            val ready = prepareOwnAac(app, input, selected.durationMs)
            try {
                unchanged(); scope.ensureActive()
                return ready.copy(name = "我的 B 站投稿")
            } catch (e: Throwable) { ready.file.delete(); throw e }
        } finally { input.delete() }
    }

    private fun ownTrack(info: JSONObject): okhttp3.HttpUrl {
        fun clear(item: JSONObject) = item.biliRestriction() == null &&
            (!item.has("rights") || item.optJSONObject("rights")?.let { it.biliRestriction() == null } == true)
        val dash = info.optJSONObject("dash")
        val restricted = "投稿音频受限或仅提供试看，请在 B 站查看"
        check(clear(info) && !Regex("试看|preview", RegexOption.IGNORE_CASE).containsMatchIn(info.optString("accept_description"))) { restricted }
        check(dash == null || clear(dash)) { restricted }
        check(dash != null) { "没有可用的完整音轨，请选择原文件" }
        val duration = info.optLong("timelength", 0)
        check(duration > 0 && abs(duration - selected.durationMs) <= 2000) { "音轨与投稿时长不一致，可能仅提供试看" }
        val tracks = checkNotNull(dash.optJSONArray("audio")) { "投稿中没有可用的音频" }
        val candidates = (0 until tracks.length()).mapNotNull(tracks::optJSONObject)
        check(candidates.all(::clear)) { restricted }
        return candidates.filter { track ->
            track.optString("codecs").startsWith("mp4a.") &&
                track.optString("mimeType", track.optString("mime_type")) in setOf("audio/mp4", "audio/x-m4a")
        }.sortedByDescending { it.optLong("bandwidth") }.firstNotNullOfOrNull { track ->
            track.optString("baseUrl", track.optString("base_url")).toHttpUrlOrNull()?.takeIf { url ->
                url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                    listOf("bilivideo.com", "bilivideo.cn", "hdslb.com").any { url.host == it || url.host.endsWith(".$it") }
            }
        } ?: error("没有支持的 AAC 音轨，请选择原文件")
    }
}
