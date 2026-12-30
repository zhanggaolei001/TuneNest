package com.zgl.tunenest.qa

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import com.zgl.tunenest.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import com.zgl.tunenest.BiliAccess
import com.zgl.tunenest.BiliAccount
import com.zgl.tunenest.Hit
import com.zgl.tunenest.NestApplication
import com.zgl.tunenest.PersonalRecording
import com.zgl.tunenest.checkBiliAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.UUID
import kotlin.math.abs

/** Disposable app instance: no mutation of the host app's credentials, HTTP client or preview cache. */
internal suspend fun personalChecks(app: NestApplication, out: Bundle) = withContext(Dispatchers.IO) {
    val dir = Files.createTempDirectory(app.cacheDir.toPath(), "qa-personal-").toFile()
    try {
        lateinit var isolated: NestApplication
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = isolated
            override fun getCacheDir() = dir
            override fun getNoBackupFilesDir() = dir
        }
        isolated = Instrumentation.newApplication(NestApplication::class.java, context) as NestApplication
        check(isolated.applicationContext === isolated && isolated.noBackupFilesDir == dir && isolated.cacheDir == dir)
        val stub = RecordingStub(syntheticAacBytes(dir))
        isolated.javaClass.getDeclaredField("http\$delegate").apply {
            isAccessible = true
            set(isolated, lazyOf(stub.client))
        }
        check(isolated.http === stub.client)
        val account = BiliAccount(isolated) { cookie -> check(cookie == stub.cookie); stub.session() }
        check(!account.status().configured)
        try {
            account.login(stub.cookie)
            val selected = checkBiliAccess(isolated, stub.hit)
            check(selected is BiliAccess.Own && selected.cid == 888L && selected.durationMs == 2000L)
            stub.expect("nav", "view")
            val recording = PersonalRecording(stub.hit, selected)
            val cache = File(dir, "picked")
            val ready = recording.read(isolated)
            try {
                stub.expect("nav", "view", "playurl", "media")
                check(ready.file.extension == "m4a" && ready.file.length() > 0 && abs(ready.duration - 2048L) <= 32L)
                check(cache.listFiles()!!.single() == ready.file)
                out.putBoolean("personalOwnSingleReadNoCookie", true)
                val root = checkNotNull(app.prefs.getString("root", null))
                check(Uri.decode(root).endsWith("/TuneNestQA"))
                val key = "qa:${System.nanoTime()}"
                val song = Song("import:$key", "QA-录音-${System.nanoTime()}", "音栖测试组", "资料验证",
                    ready.duration, source = "import", sourceId = key)
                val saved = app.library.save(root, song, ready.file, "m4a", null, requireNew = true)
                check(Uri.decode(saved.uri).endsWith("${song.title}.m4a"))
                try {
                    val reader = MediaMetadataRetriever()
                    try {
                        reader.setDataSource(app, Uri.parse(saved.uri))
                        check(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) == song.title)
                        check(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) == song.artist)
                        check(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
                    } finally { reader.release() }
                    check(runCatching { app.library.save(root, song, ready.file, "m4a", null, requireNew = true) }
                        .exceptionOrNull()?.message?.contains("未更改关联") == true)
                    check(app.library.scan(root).songs.single { it.id == song.id }.uri == saved.uri)
                    stub.expect()
                    out.putBoolean("personalM4aTagsRescanNoSecondReadOrDuplicate", true)
                } finally {
                    check(DocumentsContract.deleteDocument(app.contentResolver, Uri.parse(saved.uri)))
                    app.library.scan(root)
                }
            } finally { check(ready.file.delete()) }

            suspend fun reject(reason: String, vararg calls: String) {
                val failure = runCatching { recording.read(isolated) }.exceptionOrNull()
                check(failure is IllegalStateException && reason in failure.message.orEmpty()) { "Expected rejection: $reason" }
                stub.expect(*calls)
                check(cache.listFiles()!!.isEmpty())
            }
            // The user confirmed an earlier lookup; changes must be detected before requesting audio.
            stub.detail.getJSONObject("owner").put("mid", 101)
            reject("不是当前", "nav", "view")
            stub.detail.getJSONObject("owner").put("mid", 100)
            stub.detail.getJSONObject("rights").put("ugc_pay_preview", 1)
            reject("限制", "nav", "view")
            stub.detail.getJSONObject("rights").put("ugc_pay_preview", 0)
            stub.play.put("is_preview", true)
            reject("试看", "nav", "view", "playurl")
            stub.play.remove("is_preview")
            stub.audio.put("is_drm", 1)
            reject("受限", "nav", "view", "playurl")
            stub.audio.remove("is_drm")
            stub.play.getJSONObject("dash").put("ugc_pay_preview", true)
            reject("受限", "nav", "view", "playurl")
            stub.play.getJSONObject("dash").remove("ugc_pay_preview")
            stub.audio.put("rights", JSONObject().put("arc_pay", 1))
            reject("受限", "nav", "view", "playurl")
            stub.audio.remove("rights")
            stub.play.put("timelength", 5000)
            reject("时长", "nav", "view", "playurl")
            stub.play.put("timelength", 2048)
            stub.audio.put("baseUrl", "https://qa.bilivideo.com.invalid/test.m4s")
            reject("AAC", "nav", "view", "playurl")
            out.putBoolean("personalRestrictedBeforeMedia", true)
            stub.audio.put("baseUrl", "https://qa.bilivideo.com/test.m4s")
            stub.block = true
            withTimeout(4000) {
                val pending = launch(Dispatchers.IO) { recording.read(isolated) }
                stub.started.await()
                pending.cancelAndJoin()
            }
            check(stub.cancelled && cache.listFiles()!!.isEmpty())
            stub.expect("nav", "view", "playurl", "media")
            out.putBoolean("personalCancelDisconnectAndClean", true)
            account.logout()
            reject("账号已变更")
            out.putBoolean("personalStaleSelectionRejected", true)
        } finally {
            if (account.status().configured) account.logout()
            check(!account.status().configured)
        }
    } finally { dir.deleteRecursively() }
}

/** Application interceptor always terminates every call locally. No request proceeds to transport. */
private class RecordingStub(bytes: ByteArray) {
    val started = CompletableDeferred<Unit>()
    @Volatile var block = false
    @Volatile var cancelled = false
    val cookie = "SESSDATA=${UUID.randomUUID()}"
    val hit = Hit("BV1234567890", "自制测试", type = "B站")
    private val media = "https://qa.bilivideo.com/test.m4s"
    private val calls = mutableListOf<String>()
    val detail = JSONObject("""{
        "bvid":"${hit.id}","state":0,"copyright":1,"owner":{"mid":100},"videos":1,
        "cid":888,"duration":2,"pages":[{"page":1,"cid":888,"duration":2}],
        "rights":{"pay":0,"ugc_pay":0,"ugc_pay_preview":0,"arc_pay":0,"movie":0,
                  "no_background":0,"is_stein_gate":0,"is_drm":0}
    }""")
    val play = JSONObject("""{"timelength":2048,"dash":{"audio":[{
        "codecs":"mp4a.40.2","mimeType":"audio/mp4","baseUrl":"$media","bandwidth":64000
    }]}}""")
    val audio: JSONObject = play.getJSONObject("dash").getJSONArray("audio").getJSONObject(0)
    fun session() = ok(JSONObject("""{"isLogin":true,"mid":100,"uname":"QA"}"""))
    private fun ok(data: JSONObject) = JSONObject().put("code", 0).put("data", data)
    fun expect(vararg paths: String) {
        check(calls == paths.toList()) { "Unexpected call sequence: $calls" }
        calls.clear()
    }

    val client = OkHttpClient.Builder().dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = error("No network in recording QA")
    }).addInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        check(request.method == "GET" && url.isHttps)
        val body = if (url.toString() == media) {
            calls.add("media")
            check(request.headers("Cookie").isEmpty() && request.header("Authorization") == null)
            if (block) {
                started.complete(Unit)
                val deadline = android.os.SystemClock.elapsedRealtime() + 6000
                while (!chain.call().isCanceled() && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(10)
                cancelled = chain.call().isCanceled()
                throw java.io.IOException("test cancellation")
            }
            bytes.toResponseBody("audio/mp4".toMediaType())
        } else {
            check(url.host == "api.bilibili.com" && request.headers("Cookie") == listOf(cookie))
            calls.add(url.pathSegments.last())
            val json = when (url.encodedPath) {
                "/x/web-interface/nav" -> session()
                "/x/web-interface/view" -> {
                    check(url.queryParameter("bvid") == hit.id)
                    ok(detail)
                }
                "/x/player/playurl" -> {
                    check(url.queryParameter("bvid") == hit.id && url.queryParameter("cid") == "888")
                    ok(play)
                }
                else -> error("Unexpected recording QA request")
            }
            json.toString().toResponseBody("application/json".toMediaType())
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("QA").body(body).build()
    }.build()
}
