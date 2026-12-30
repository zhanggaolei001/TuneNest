package com.zgl.tunenest.qa

import android.os.Bundle
import com.zgl.tunenest.BiliSearch
import org.json.JSONObject

/** Direct and fallback search use the same parser; no network or account access in this check. */
fun biliSearchChecks(out: Bundle) {
    val keyword = "测试 / A&B + C"
    var session: String? = null
    var now = 0L
    var count = 0
    var switchDuringRequest = false
    val search = BiliSearch({ session }, { req ->
        count++
        check(req.url.isHttps && req.url.host == "api.bilibili.com" && req.url.encodedPath == "/x/web-interface/search/type")
        check(req.url.queryParameter("search_type") == "video" && req.url.queryParameter("keyword") == keyword)
        check(req.header("Cookie") == session && req.url.queryParameter("order") == null)
        if (switchDuringRequest) session = null
        when (req.url.queryParameter("page")) {
            "1" -> JSONObject("""{"data":{"numPages":2,"result":[
                {"bvid":"BV0000000001","title":"<em>甲</em> &amp; 乙","author":"<b>阿&#39;明</b>","duration":"1:01:02","pic":"//i0.hdslb.com/img.jpg"},
                {"bvid":"BV0000000001","title":"重复"},
                {"bvid":"BV0000000002","type":"article","title":"文章"},
                {"bvid":"BVbad","title":"错误"},
                {"bvid":"BV0000000003","title":"<em></em>"},
                {"bvid":"BV0000000003","type":"video","title":"第三条","duration":305,"pic":"https://hdslb.com.invalid/"}
            ]}}""")
            "2" -> JSONObject("""{"data":{"numPages":2,"result":[{"bvid":"BV0000000004","title":"末条","duration":"4:60"}]}}""")
            "3" -> JSONObject("""{"data":{"numResults":0}}""")
            else -> JSONObject("""{"data":{"numResults":3}}""")
        }
    }, { now })
    check(search.page(" ", 0).rows.isEmpty() && count == 0)
    val first = search.page(" $keyword ", 0)
    check(first.hasMore && first.rows.map { it.id } == listOf("BV0000000001", "BV0000000003"))
    check(first.rows.first().let { it.title == "甲 & 乙" && it.subtitle == "阿'明 · 61:02" && it.cover == "https://i0.hdslb.com/img.jpg" })
    check(first.rows.last().let { it.subtitle == "5:05" && it.cover.isEmpty() && it.type == "B站" })
    check(search.page(keyword, 0) == first && count == 1)
    check(search.page(keyword, 1).let { !it.hasMore && it.rows.single().subtitle.isEmpty() })
    check(!search.page(keyword, 2).hasMore)
    repeat(2) { check(runCatching { search.page(keyword, 3) }.isFailure) }
    check(count == 5)
    out.putBoolean("biliOrderPaginationAndParsing", true)
    now += 90_000L
    check(search.page(keyword, 0) == first && count == 6)
    session = "mock=one"
    check(search.page(keyword, 0) == first && count == 7)
    session = "mock=two"
    check(search.page(keyword, 0) == first && count == 8)
    search.clear()
    switchDuringRequest = true
    check(runCatching { search.page(keyword, 0) }.isFailure && count == 9)
    switchDuringRequest = false
    check(search.page(keyword, 0) == first && count == 10)
    out.putBoolean("biliCacheSessionIsolation", true)
}
