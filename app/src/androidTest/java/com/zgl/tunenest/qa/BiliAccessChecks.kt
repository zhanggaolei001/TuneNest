package com.zgl.tunenest.qa

import android.os.Bundle
import com.zgl.tunenest.BiliAccess
import com.zgl.tunenest.verifyBiliAccess
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Synthetic nav and detail payloads; no saved credentials, requests or media. */
internal suspend fun biliAccessChecks(out: Bundle) {
    val bv = "BV1234567890"
    val flags = listOf("pay", "ugc_pay", "ugc_pay_preview", "arc_pay", "movie", "no_background", "is_stein_gate", "is_drm")
    fun ok(data: JSONObject) = JSONObject().put("code", 0).put("data", data)
    fun session() = ok(JSONObject().put("mid", 100L).put("isLogin", true))
    fun detail() = JSONObject().put("bvid", bv).put("state", 0).put("copyright", 1)
        .put("owner", JSONObject().put("mid", 100L))
        .put("rights", JSONObject().apply { flags.forEach { put(it, 0) } })
        .put("videos", 1).put("cid", 888L).put("duration", 180)
        .put("pages", JSONArray().put(JSONObject().put("page", 1).put("cid", 888L).put("duration", 180)))
    fun JSONObject.part() = getJSONArray("pages").getJSONObject(0)
    suspend fun assess(edit: JSONObject.() -> Unit) = verifyBiliAccess(bv, 7L, { 7L }, ::session, { ok(detail().apply(edit)) })
    check(assess {} == BiliAccess.Own(888L, 7L, 180000L))
    check(assess { getJSONObject("owner").put("mid", 101) } is BiliAccess.Unknown)
    check(assess { put("copyright", 2) } is BiliAccess.Unknown)
    check(assess { put("videos", 2) } is BiliAccess.Unknown)
    check(assess { getJSONArray("pages").put(JSONObject().put("cid", 889)) } is BiliAccess.Unknown)
    check(assess { put("state", -4) } is BiliAccess.Blocked)
    check(assess { put("bvid", "BV1234567891") } is BiliAccess.Unknown)
    check(assess { getJSONObject("owner").put("mid", 100.2) } is BiliAccess.Unknown)
    out.putBoolean("biliAccessIdentity", true)

    for (flag in flags) {
        check(assess { getJSONObject("rights").put(flag, 1) } is BiliAccess.Blocked)
        check(assess { getJSONObject("rights").remove(flag) } is BiliAccess.Unknown)
    }
    check(assess { put("copyright", 2); getJSONObject("rights").put("pay", 1) } is BiliAccess.Blocked)
    check(assess { getJSONObject("owner").put("mid", 101); put("is_upower_preview", true) } is BiliAccess.Blocked)
    check(assess { remove("rights"); put("videos", 2); put("drm_tech_type", 2) } is BiliAccess.Blocked)
    check(assess { part().put("is_preview", true) } is BiliAccess.Blocked)
    check(assess { put("redirect_url", "restricted") } is BiliAccess.Blocked)
    check(assess { getJSONObject("rights").put("pay", "?") } is BiliAccess.Unknown)
    check(assess { remove("rights") } is BiliAccess.Unknown)
    out.putBoolean("biliAccessLimits", true)

    check(assess { remove("duration"); part().remove("duration") } is BiliAccess.Unknown)
    check(assess { put("duration", 0); part().put("duration", 0) } is BiliAccess.Unknown)
    check(assess { put("duration", Long.MAX_VALUE); part().put("duration", Long.MAX_VALUE) } is BiliAccess.Unknown)
    check(assess { part().put("duration", 181) } is BiliAccess.Unknown)
    check(assess { part().put("cid", 888.4) } is BiliAccess.Unknown)
    check(assess { part().put("cid", 889) } is BiliAccess.Unknown)
    check(assess { part().remove("cid") } is BiliAccess.Unknown)
    check(assess { put("cid", 0); part().put("cid", 0) } is BiliAccess.Unknown)
    out.putBoolean("biliAccessSinglePart", true)

    var requests = 0
    suspend fun navOnly(nav: suspend () -> JSONObject) = verifyBiliAccess(bv, 7L, { 7L }, nav, { requests++; ok(detail()) })
    val expired = navOnly { JSONObject().put("code", -101) }
    check(expired is BiliAccess.Unknown && expired.reason.contains("登录"))
    check(navOnly { ok(JSONObject().put("isLogin", false)) } == expired)
    check(navOnly { ok(JSONObject().put("isLogin", true).put("mid", 0)) } is BiliAccess.Unknown)
    check(navOnly { JSONObject().put("code", -352) } is BiliAccess.Unknown)
    check(assess { put("v_voucher", "challenge") } is BiliAccess.Unknown)
    val network = navOnly { throw IOException("synthetic-private-data") }
    check(network is BiliAccess.Unknown && network != expired && !network.reason.contains("synthetic-private-data"))
    check(requests == 0)
    out.putBoolean("biliAccessSession", true)

    var revision = 8L
    suspend fun verify(nav: suspend () -> JSONObject, view: suspend () -> JSONObject) = verifyBiliAccess(bv, 7L, { revision }, nav, view)
    check(verify({ requests++; session() }, { requests++; ok(detail()) }) is BiliAccess.Unknown)
    revision = 7L
    check(verify({ revision++; session() }, { requests++; ok(detail()) }) is BiliAccess.Unknown)
    check(requests == 0)
    revision = 7L
    check(verify(::session, { revision++; ok(detail()) }) is BiliAccess.Unknown)
    out.putBoolean("biliAccessRevision", true)
}
