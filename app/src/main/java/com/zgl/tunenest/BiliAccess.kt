// Adapted from AlgerMusicPlayer 7d4bcc1, androidBilibili.ts: detail eligibility only.
package com.zgl.tunenest

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Response
import okhttp3.CookieJar
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Uploader/metadata check only. Own is not a grant to download or redistribute anything. */
internal sealed interface BiliAccess {
    data class Blocked(val reason: String) : BiliAccess
    data class Unknown(val reason: String) : BiliAccess
    data class Own(val cid: Long, val revision: Long, val durationMs: Long) : BiliAccess
}

private val incomplete = BiliAccess.Unknown("B 站资料不完整，无法确认权限")
private val changed = BiliAccess.Unknown("B 站账号已变更，请重新核对")
private val signIn = BiliAccess.Unknown("请在设置中登录 B 站后再核对")
private val challenge = BiliAccess.Unknown("请在 B 站完成安全验证后重试")
private val denied = BiliAccess.Blocked("当前账号没有该视频的访问权限")
private val unavailable = BiliAccess.Blocked("该 B 站视频已失效或不可用")
private val restricted = BiliAccess.Blocked("该视频有付费、试看或播放限制")
private val requiredRights = listOf("pay", "ugc_pay", "ugc_pay_preview", "arc_pay", "movie", "no_background", "is_stein_gate", "is_drm")
private val otherLimits = listOf("is_chargeable_season", "is_upower_exclusive", "is_upower_exclusive_with_qa",
    "is_upower_preview", "is_preview", "isPreview", "preview", "need_pay", "drm_tech_type", "drm", "is_pay", "contentProtection", "content_protection")
private val videoId = Regex("BV[A-Za-z0-9]{10}")

/** Called on IO. Cancellation closes a blocked socket, including during response body reads. */
internal suspend fun <T> Call.readForImport(read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    if (waiting.isActive) waiting.resumeWith(runCatching { execute().use(read) })
}

/** Blocking IO only; check the actual B 站 session, never the local nickname or the search uploader. */
internal suspend fun checkBiliAccess(context: Context, hit: Hit): BiliAccess {
    if (hit.type != "B站" || !videoId.matches(hit.id)) return incomplete
    val revision = BiliAccount.revision.value
    val cookie = BiliAccount(context).searchCookie() ?: return signIn
    val app = context.applicationContext as? NestApplication ?: return incomplete
    val http = app.http.newBuilder().cookieJar(CookieJar.NO_COOKIES).cache(null)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(12, TimeUnit.SECONDS).build()
    suspend fun metadata(path: String): JSONObject {
        val request = Request.Builder().url("https://api.bilibili.com/x/web-interface/$path")
            .header("Cookie", cookie).header("Referer", "https://www.bilibili.com/")
            .header("Cache-Control", "no-store").header("User-Agent", "TuneNest/1.0 (Android)").build()
        return http.newCall(request).readForImport { response ->
            if (response.code != 200) throw HttpFailure(response.code)
            val source = checkNotNull(response.body).source()
            check(!source.request(2L * 1024 * 1024 + 1))
            JSONObject(source.readUtf8())
        }
    }
    return verifyBiliAccess(hit.id, revision, { BiliAccount.revision.value },
        { metadata("nav") }, { metadata("view?bvid=${hit.id}") })
}

private class HttpFailure(val status: Int) : Exception()

private fun failure(code: Long): BiliAccess = when (code) {
    401L, -101L -> signIn
    403L, -403L, 62002L, 62012L -> denied
    404L, -404L, 410L -> unavailable
    412L, -412L, -352L, -462L -> challenge
    429L, -509L -> BiliAccess.Unknown("B 站请求过于频繁，请稍后再试")
    else -> BiliAccess.Unknown("B 站暂时无法核对权限，请稍后再试")
}

// JSON optLong silently rounds doubles. Never authorize on a rounded ID or a malformed flag.
private fun JSONObject.integer(name: String): Long? = when (val value = opt(name)) {
    is Int -> value.toLong()
    is Long -> value
    is String -> value.toLongOrNull()?.takeIf { it.toString() == value }
    else -> null
}

private fun JSONObject.id(name: String) = integer(name)?.takeIf { it > 0 }
private fun JSONObject.challengePresent() = listOf("v_voucher", "voucher", "gaia_res_type").any {
    has(it) && opt(it) !in listOf<Any?>("", 0, 0L, "0", false)
}

/** Null means no restriction was found at this level, never proof of ownership. */
internal fun JSONObject.biliRestriction(requireFlags: Boolean = false): BiliAccess? {
    if (challengePresent()) return challenge
    var unclear = false
    for (name in requiredRights + otherLimits) {
        if (!has(name) && (!requireFlags || name !in requiredRights)) continue
        when (opt(name)) {
            0, 0L, false, "0", "false" -> Unit
            1, 1L, true, "1", "true" -> return restricted
            else -> if (name == "drm_tech_type" && id(name) != null) return restricted else unclear = true
        }
    }
    return if (unclear) incomplete else null
}

/** Two separate fetches so an invalid session, an account change or a challenge stops the flow. */
internal suspend fun verifyBiliAccess(bvid: String, revision: Long, current: () -> Long,
                              nav: suspend () -> JSONObject, view: suspend () -> JSONObject): BiliAccess {
    if (!videoId.matches(bvid)) return incomplete
    try {
        if (revision != current()) return changed
        val session = nav()
        if (revision != current()) return changed
        val navCode = session.integer("code") ?: return incomplete
        if (navCode != 0L) return failure(navCode)
        val account = session.optJSONObject("data") ?: return incomplete
        if (session.challengePresent() || account.challengePresent()) return challenge
        if (account.opt("isLogin") == false) return signIn
        if (account.opt("isLogin") != true) return incomplete
        val uid = account.id("mid") ?: return incomplete
        val result = view()
        if (revision != current()) return changed
        val code = result.integer("code") ?: return incomplete
        if (code != 0L) return failure(code)
        val detail = result.optJSONObject("data") ?: return incomplete
        if (result.challengePresent() || detail.challengePresent()) return challenge
        if (detail.opt("bvid") != bvid) return incomplete
        if (detail.has("redirect_url") && detail.opt("redirect_url") != "") return restricted
        // A known playback restriction takes precedence over ambiguous authorship or incomplete fields.
        val rights = detail.optJSONObject("rights")
        val pages = detail.optJSONArray("pages")
        val page = pages?.optJSONObject(0)
        var unclear = rights == null
        for (scope in listOfNotNull(result, rights, detail, page)) {
            when (scope.biliRestriction(scope === rights)) {
                is BiliAccess.Blocked -> return restricted
                is BiliAccess.Unknown -> unclear = true
                else -> Unit
            }
        }
        if ((detail.integer("state") ?: return incomplete) != 0L) return unavailable
        val owner = detail.optJSONObject("owner")?.id("mid") ?: return incomplete
        if (owner != uid) return BiliAccess.Unknown("该视频不是当前 B 站账号上传的作品")
        when (detail.integer("copyright")) {
            1L -> Unit
            2L -> return BiliAccess.Unknown("该视频为转载作品，无法确认归属")
            else -> return incomplete
        }
        if ((pages?.length() ?: 0) > 1 || (detail.integer("videos") ?: 0L) > 1L)
            return BiliAccess.Unknown("多分 P 视频无法确定对应的单曲")
        if (unclear || page == null || detail.has("videos") && detail.integer("videos") != 1L) return incomplete
        if (page.challengePresent()) return challenge
        if (page.has("page") && page.integer("page") != 1L) return incomplete
        val cid = page.id("cid") ?: return incomplete
        if (detail.has("cid") && detail.id("cid") != cid) return incomplete
        val seconds = if (detail.has("duration")) detail.id("duration") else page.id("duration")
        if (seconds == null || seconds > Long.MAX_VALUE / 1000L) return incomplete
        if (page.has("duration") && page.id("duration") != seconds) return incomplete
        return if (revision == current()) BiliAccess.Own(cid, revision, seconds * 1000L) else changed
    } catch (e: CancellationException) { throw e
    } catch (e: HttpFailure) {
        return failure(e.status.toLong())
    } catch (_: IOException) {
        return BiliAccess.Unknown("无法连接 B 站，请检查网络后重试")
    } catch (_: Exception) {
        return incomplete
    }
}
