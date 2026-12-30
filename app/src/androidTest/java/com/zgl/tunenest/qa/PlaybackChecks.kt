package com.zgl.tunenest.qa

import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.zgl.tunenest.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Guest emulator only. All catalogue and audio requests end in the interceptor. */
fun playbackChecks(app: NestApplication, result: Bundle) {
    val root = checkNotNull(app.prefs.getString("root", null))
    require(Uri.decode(root).endsWith("/TuneNestQA"))
    val fixture = app.library.scan(root).songs.single { it.artist == "音栖测试组" && it.title == "纯音" }
    require(Uri.decode(fixture.uri).endsWith("/TuneNestQA/B-纯音.mp3"))
    val bytes = checkNotNull(app.contentResolver.openInputStream(Uri.parse(fixture.uri))).use { it.readBytes() }
    val id = "990000005"
    val song = Song("netease:$id", "播放验证", duration = 295392, source = "netease", sourceId = id)
    fun entry() = JSONObject().put("id", id).put("code", 200).put("type", "MP3").put("time", 295448)
        .put("size", bytes.size).put("br", 320027).put("fee", 0).put("url", "https://qa.music.126.net/fixture.mp3")
    fun reply(row: JSONObject) = JSONObject().put("code", 200).put("data", JSONArray().put(row))
    fun accepts(row: JSONObject) = try { neteaseStream(reply(row), id, false, song.duration); true }
        catch (_: IllegalStateException) { false }
    check(accepts(entry()) && accepts(entry().put("encryptType", JSONObject.NULL)))
    check(accepts(entry().put("encryptType", "none").put("type", "flac")))
    for ((key,value) in listOf("id" to 1, "code" to 403, "freeTrialInfo" to JSONObject(), "trial" to 1,
        "isTrial" to true, "needPay" to 1, "isEncrypted" to 1, "drmKey" to "mock", "encryptType" to "unknown",
        "encryptType" to "", "time" to 30000, "fee" to 1, "type" to "other", "size" to 0, "url" to "https://invalid.example/")) {
        check(!accepts(entry().put(key, value)))
    }
    check(runCatching { neteaseStream(JSONObject().put("code",200).put("data",entry()), id, true, song.duration) }
        .exceptionOrNull() is IllegalStateException)
    result.putBoolean("metadataChecks",true)
    val requested = AtomicReference("")
    val mode = AtomicReference("trial")
    val reads = AtomicInteger()
    val attempts = AtomicInteger()
    val searches = AtomicInteger()
    val mock = OkHttpClient.Builder().dns(object : Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> = error("No network in playback QA")
    }).addInterceptor { chain ->
        val request = chain.request()
        val payload = when (request.url.host) {
            "music.163.com" -> {
                val json = if (request.url.encodedPath == "/api/song/enhance/player/url") {
                    check(request.url.queryParameter("ids") == "[$id]")
                    requested.set(request.url.queryParameter("br"))
                    attempts.incrementAndGet()
                    when (mode.get()) {
                        "trial" -> reply(entry().put("freeTrialInfo", JSONObject()))
                        "blocked" -> reply(entry().put("isEncrypted", true))
                        "expired" -> JSONObject().put("code",301)
                        else -> reply(entry())
                    }
                } else if (request.url.encodedPath == "/api/song/enhance/download/url") {
                    check(request.url.queryParameter("br") == "320000")
                    JSONObject().put("code",200).put("data",entry().put("encryptType","none"))
                } else if (request.url.encodedPath == "/api/v1/artist/songs") {
                    val first = request.url.queryParameter("offset")=="0"
                    check(request.url.queryParameter("id")=="123")
                    if(!first) check(request.url.queryParameter("offset")=="2")
                    fun row(n:Int) = JSONObject().put("id",n).put("name","歌曲$n")
                    JSONObject().put("code",200).put("more",first).put("total",4)
                        .put("songs",JSONArray().put(row(if(first)1 else 2)).put(row(if(first)2 else 3)))
                } else JSONObject().put("code",200)
                json.toString().toResponseBody("application/json".toMediaType())
            }
            "api.bilibili.com" -> {
                searches.incrementAndGet()
                check(request.header("Cookie")==null && request.url.queryParameter("keyword")==song.title)
                """{"code":0,"data":{"result":[{"bvid":"BV0000000001","title":"播放验证 动态鼓谱","duration":"4:55"},{"bvid":"BV0000000002","title":"播放验证 官方MV","duration":"6:30"},{"bvid":"BV0000000003","title":"长视频","duration":"9:1"},{"bvid":"BV1234567890","title":"测试视频","duration":"4:56"}]}}""".toResponseBody("application/json".toMediaType())
            }
            "qa.music.126.net" -> {
                reads.incrementAndGet()
                bytes.toResponseBody("audio/mpeg".toMediaType())
            }
            else -> error("Unexpected host")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Test").body(payload).build()
    }.build()
    Sources::class.java.getDeclaredField("http").apply { isAccessible = true; set(app.sources, mock) }
    app.javaClass.getDeclaredField("http\$delegate").apply { isAccessible = true; set(app, lazyOf(mock)) }
    val store = ViewModelStore()
    fun <T> main(action: () -> T) = runBlocking(Dispatchers.Main.immediate) { action() }
    fun await(done: () -> Boolean) = runBlocking { withTimeout(12000) { while (!main(done)) delay(80) } }
    val vm = main { ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[NestViewModel::class.java] }
    val controller = vm.javaClass.getDeclaredField("player").apply { isAccessible = true }
    val originalPlay = vm.playbackQuality
    val originalDownload = vm.downloadQuality
    try {
        await { controller.get(vm) != null }
        main { vm.details(Hit("123","测试",type="歌手",musicCount=5)) }
        await { !vm.searching }
        check(vm.results.map { it.sourceId } == listOf("1","2","3"))
        main { vm.closeDetails() }
        result.putBoolean("pagedArtistDedup",true)
        main { vm.choosePlaybackQuality(AudioQuality.STANDARD); vm.chooseDownloadQuality(AudioQuality.HIGH); vm.play(song) }
        check(app.sources.resolve(song,true,AudioQuality.saved(app.prefs,"downloadQuality")).size == bytes.size.toLong())
        await { vm.playbackNotice == TRIAL_ONLY && !vm.playing }
        fun checkStopped(expected: Int) {
            main {
                check(vm.original == null && vm.candidates.isEmpty() && vm.playbackError == null)
                vm.dismissPlaybackNotice()
                check(vm.playbackNotice == null)
            }
            check(reads.get() == 0 && attempts.get() == expected && searches.get() == 0)
        }
        checkStopped(1)
        mode.set("blocked")
        main { vm.pauseResume() }
        await { vm.playbackNotice == NO_FULL_TRACK && !vm.playing }
        checkStopped(2)
        result.putBoolean("restrictedNoticeNoSearchOrMedia",true)
        main { vm.fallback(song) }
        await { vm.original?.id==song.id && vm.candidates.size==4 }
        check(vm.candidates.map { it.id } == listOf("BV0000000001", "BV0000000002", "BV0000000003", "search"))
        check(vm.candidates[1].subtitle == "6:30" && vm.candidates[2].subtitle == "9:01")
        result.putBoolean("providerOrderIncludingLongMv",true)
        main { vm.pick(null) }
        result.putBoolean("manualAlternatives",true)
        result.putBoolean("trialNoAudio",true)
        mode.set("expired")
        main { vm.pauseResume() }
        await { vm.playbackError?.contains("重新登录") == true }
        check(reads.get() == 0 && attempts.get() == 3 && vm.original == null && vm.playbackNotice == null)
        result.putBoolean("expiredNoAudio",true)
        mode.set("ok")
        main { vm.pauseResume() }
        await { vm.playing && vm.position > 500 && vm.playbackError == null && vm.current?.id == song.id }
        check(reads.get() > 0)
        result.putBoolean("retryPlaysSyntheticMp3",true)
        check(requested.get() == "128000" && main { vm.current?.quality == "MP3 · 320 kbps" })
        result.putBoolean("independentAndActualQuality",true)
        main { vm.pauseResume() }
        await { !vm.playing }
        val before = main { vm.position }
        main { vm.choosePlaybackQuality(AudioQuality.BEST) }
        await { requested.get()=="999000" && vm.current?.quality=="MP3 · 320 kbps" }
        check(main { !vm.playing && kotlin.math.abs(vm.position-before)<500 && vm.queue.single().id==song.id })
        main { vm.pauseResume() }
        await { vm.playing && vm.position > before+300 }
        result.putBoolean("switchRetainsPauseAndPosition",true)
        main { vm.pauseResume(); vm.resume() }
        await { vm.authorized && !vm.playing }
        val testId = System.currentTimeMillis().toString()
        val title = "QA-MV-$testId"
        val target = song.copy(id="netease:$testId", sourceId=testId, title=title, duration=fixture.duration-8000)
        check(target.duration > 0)
        val video = Hit("BV0000000099", "4K 测试 MV", type="B站")
        fun pickFile() {
            main { vm.attachAudio(target,video); vm.finishAttach(Uri.parse(fixture.uri)) }
            await { vm.importReview?.song?.id == target.id }
        }
        pickFile()
        main { vm.importReview!!.respond(false) }
        await { vm.importReview == null }
        check(app.library.shelf().songs.none { it.id==target.id })
        check(main { vm.linkedSong(video)==null })
        pickFile()
        main { vm.importReview!!.respond(true) }
        await { vm.shelf.songs.any { it.id==target.id && it.offline } }
        val saved=vm.shelf.songs.single { it.id==target.id && it.offline }
        check(Uri.decode(saved.uri).endsWith("/TuneNestQA/$title.mp3") && fixture.uri != saved.uri)
        try {
            check(saved.title==title && kotlin.math.abs(saved.duration-fixture.duration)<1000)
            val reader=android.media.MediaMetadataRetriever()
            try {
                reader.setDataSource(app, Uri.parse(saved.uri))
                check(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)==title)
            } finally { reader.release() }
            val indexed=app.library.scan(root).songs.single { it.uri==saved.uri }
            check(indexed.id==target.id && indexed.title==title && indexed.title!=fixture.title)
            result.putBoolean("cleanTitleOnDiskAndRescan",true)
            result.putBoolean("longMvCancelThenImport",true)
            check(main { vm.linkedSong(video)?.uri == saved.uri })
            main { vm.linkSong(video,null) }
            check(main { vm.linkedSong(video)==null })
            check(app.library.shelf().songs.any { it.uri==saved.uri })
            result.putBoolean("linkOnSuccessAndDetachWithoutDeleting",true)
        } finally {
            check(android.provider.DocumentsContract.deleteDocument(app.contentResolver,Uri.parse(saved.uri)))
            app.library.scan(root)
        }
        val qq = Song("import:qq:$testId", "QA-QQ-$testId", "音栖测试组", "资料验证", fixture.duration,
            source="import",sourceId="qq:$testId")
        main { vm.imports.foreground = true; vm.attachAudio(qq, video, true); vm.finishAttach(Uri.parse(fixture.uri)) }
        await { (vm.imports.preview?.position ?: 0) > 350 }
        val listening = main { checkNotNull(vm.imports.preview) }
        check(listening.audio.file.isFile && main { vm.linkedSong(video) == null && vm.queue.none { it.id == qq.id } })
        check(app.library.shelf().songs.none { it.id == qq.id })
        main { listening.seek(listening.audio.duration - 180) }
        await { !listening.playing && listening.position == listening.audio.duration }
        main { listening.toggle() }
        await { listening.playing && listening.position in 200..2000 }
        main { vm.imports.save(); vm.imports.save() }
        await { vm.imports.preview == null && !vm.imports.busy }
        check(!listening.audio.file.exists())
        result.putBoolean("previewIsolatedReplaySaveAndClean", true)
        await { vm.linkedSong(video)?.id == qq.id }
        val savedQq = main { checkNotNull(vm.linkedSong(video)) }
        check(savedQq.uri != fixture.uri && Uri.decode(savedQq.uri).endsWith("/音栖测试组/资料验证/音栖测试组 - ${qq.title}.mp3"))
        try {
            val indexed = app.library.scan(root).songs.single { it.uri==savedQq.uri }
            check(indexed.artist==qq.artist && indexed.album==qq.album && indexed.title==qq.title && indexed.id==qq.id)
            val key = "qa-cache-$testId"
            val hole = app.audio.startReadWrite(key, 0L, 128L)
            try {
                val sample = app.audio.startFile(key, 0L, 128L)
                sample.writeBytes(bytes.copyOf(128))
                app.audio.commitFile(sample, 128L)
            } finally { app.audio.releaseHoleSpan(hole) }
            check(app.audio.isCached(key, 0L, 128L))
            main { vm.clearCache() }
            await { !app.audio.isCached(key, 0L, 128L) }
            val networkBefore = reads.get()
            main { vm.play(savedQq, listOf(savedQq)) }
            await { vm.playing && vm.position>350 && vm.current?.id==qq.id }
            main { vm.pauseResume(); vm.linkSong(video,null) }
            check(reads.get() == networkBefore)
            result.putBoolean("localAfterFullCacheClear", true)
            result.putBoolean("qqTagsPathRescanLocalPlayback",true)
        } finally {
            check(android.provider.DocumentsContract.deleteDocument(app.contentResolver,Uri.parse(savedQq.uri)))
            app.library.scan(root)
        }
    } finally {
        main {
            (controller.get(vm) as? androidx.media3.common.Player)?.apply { stop(); clearMediaItems() }
            vm.choosePlaybackQuality(originalPlay); vm.chooseDownloadQuality(originalDownload)
            store.clear()
        }
    }
}
