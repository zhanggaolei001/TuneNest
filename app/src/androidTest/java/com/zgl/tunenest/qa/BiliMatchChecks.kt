package com.zgl.tunenest.qa

import android.os.Bundle
import com.zgl.tunenest.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

/** Metadata only: all requests stop in the interceptor. */
fun biliMatchChecks(result: Bundle) {
    val hit = Hit("BV0000000001", "【4K修复 无损音质】风铃《夜风》官方MV", "路人甲 · 6:30", type = "B站")
    check(biliQuery(hit, "风铃") == "风铃 夜风")
    check(biliQuery(hit, "") == "风铃 夜风")
    check(biliQuery(hit, "风铃 夜风") == "风铃 夜风")
    check(biliQuery(hit, "手动纠错 新曲") == "手动纠错 新曲")
    val studio = Song("1", "夜风", "风铃", "夜色", 301000)
    val live = studio.copy(id = "2", album = "城市演唱会", duration = 390000)
    val other = studio.copy(id = "3", artist = "路人甲")
    val rows = listOf(other,live,studio,studio)
    check(biliMatches(hit, "风铃 夜风", rows) == listOf(studio,live,other))
    check(biliMatches(hit.copy(title = "风铃《夜风》现场"), "夜风", rows).first() == live)
    check(rows.first() == other && rows.size == 4)
    result.putBoolean("biliEditableMatch",true)

    var calls = 0
    val client = OkHttpClient.Builder().addInterceptor { chain ->
        calls++
        val req = chain.request()
        check(req.url.host == "c.y.qq.com" && req.header("Cookie") == null && req.url.queryParameter("w") == "夜风")
        val json = """{"code":0,"data":{"song":{"list":[
            {"mid":"Song123","title":"<em>夜风</em>","singer":[{"name":"风铃"},{"name":"雨"}],"album":{"mid":"Album01","name":"A &amp; B"},"interval":301,"time_public":"2016-01-01","index_album":4},
            {"mid":"Song123","title":"重复"}, {"mid":"invalid/id","title":"无效"},
            {"songmid":"Legacy","songname":"旧版","albummid":"../../x","albumname":"夜色","cover":"https://invalid.example/a.jpg"}
        ]}}}"""
        Response.Builder().protocol(Protocol.HTTP_1_1).request(req).code(200).message("ok")
            .body(json.toResponseBody("application/json".toMediaType())).build()
    }.build()
    val qq = QqCatalogue(client)
    val songs = qq.search("夜风")
    check(songs.size == 2 && qq.search(" 夜风 ") == songs && calls == 1)
    qq.clear()
    check(qq.search("夜风") == songs && calls == 2)
    with(songs.first()) {
        check(title == "夜风" && album == "A & B" && artist == "风铃 / 雨" && duration == 301000L)
        check(id == "import:qq:Song123" && sourceId == "qq:Song123" && source == "import" && !offline)
        check(year == "2016" && track == 4 && cover == "https://y.gtimg.cn/music/photo_new/T002R500x500M000Album01.jpg")
    }
    check(songs.last().cover.isEmpty() && songs.last().album == "夜色")
    result.putBoolean("qqCatalogueOnly",true)
}
