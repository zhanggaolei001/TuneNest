package com.zgl.tunenest.qa

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract as Docs
import com.zgl.tunenest.*
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** Disposable emulator only. No request can pass the application interceptor to a socket. */
fun transferChecks(app: NestApplication, result: Bundle) {
    require(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk"))
    val root = checkNotNull(app.prefs.getString("root", null))
    require(Docs.getTreeDocumentId(Uri.parse(root)).endsWith("/TuneNestQA"))
    val fixture = app.library.scan(root).songs.single {
        it.title == "纯音" && it.artist == "音栖测试组" && it.album == "声场测试" && it.offline
    }
    val uri = Uri.parse(fixture.uri)
    require(Docs.getDocumentId(uri).endsWith("/TuneNestQA/B-纯音.mp3"))
    val bytes = checkNotNull(app.contentResolver.openInputStream(uri)).use { it.readBytes() }
    check(bytes.size > 8192)
    val queue = app.transfers
    require(queue.state.value.none { it.status == "下载中" || it.status == "等待中" })
    val title = "QA-" + UUID.randomUUID()
    val url = "https://transfer.invalid/$title.mp3"
    val entered = CountDownLatch(1); val fail = CountDownLatch(1)
    val partial = CountDownLatch(1); val resume = CountDownLatch(1)
    val calls = AtomicInteger()
    val tag = "\"$title\""
    val client = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        check(req.url.toString() == url)
        val response = Response.Builder().protocol(Protocol.HTTP_1_1).request(req).code(200).message("QA").header("ETag", tag)
        val audio = "audio/mpeg".toMediaType()
        when (calls.incrementAndGet()) {
            1 -> {
                entered.countDown(); check(fail.await(20, TimeUnit.SECONDS))
                response.body("not audio".toResponseBody("text/html".toMediaType()))
            }
            2 -> {
                val slow = object : ForwardingSource(Buffer().write(bytes)) {
                    var first = true
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (!first) { partial.countDown(); check(resume.await(20, TimeUnit.SECONDS)) }
                        first = false
                        return super.read(sink, minOf(8192L, byteCount))
                    }
                }
                response.body(slow.buffer().asResponseBody(audio, bytes.size.toLong()))
            }
            3 -> {
                check(req.header("Range") == "bytes=8192-" && req.header("If-Range") == tag)
                response.code(206).header("Content-Range", "bytes 8192-${bytes.lastIndex}/${bytes.size}")
                    .body(bytes.copyOfRange(8192, bytes.size).toResponseBody(audio))
            }
            else -> error("Unexpected request")
        }.build()
    }.build()
    val field = app.javaClass.getDeclaredField("http\$delegate").apply { isAccessible = true }
    val original = field.get(app)
    fun task() = queue.state.value.singleOrNull { it.song.title == title }
    fun awaitStatus(expected: String): Transfer {
        repeat(400) { task()?.takeIf { it.status == expected }?.let { return it }; Thread.sleep(50) }
        error("Transfer did not reach $expected")
    }
    try {
        field.set(app, lazyOf(client)); check(app.http === client)
        queue.importUrl(url, title, fixture.artist)
        check(entered.await(20, TimeUnit.SECONDS))
        val pending = awaitStatus("下载中")
        checkCache(app, pending, bytes, url, result)
        fail.countDown()
        queue.action(awaitStatus("失败"), "重试")
        check(partial.await(20, TimeUnit.SECONDS))
        result.putBoolean("transferManualRetry", true)
        queue.action(awaitStatus("下载中"), "暂停")
        val paused = awaitStatus("已暂停")
        check(paused.percent in 1..99)
        resume.countDown(); queue.action(paused, "继续")
        val done = awaitStatus("已完成")
        check(calls.get() == 3 && done.id == pending.id && done.song.offline && done.song.uri != fixture.uri)
        check(app.library.scan(root).songs.single { it.id == done.song.id }.title == title)
        result.putBoolean("transferPauseRangeResume", true)
    } finally {
        fail.countDown(); resume.countDown()
        try {
            task()?.let { row ->
                queue.action(row, "取消")
                if (row.status == "已完成") {
                    val saved = Uri.parse(row.song.uri)
                    val path = Docs.getDocumentId(saved)
                    check("/TuneNestQA/" in path && title in path && saved != uri)
                    check(Docs.deleteDocument(app.contentResolver, saved))
                    app.library.scan(root)
                }
            }
        } finally { field.set(app, original) }
    }
}

/** Exercise the worker's real cache-copy branch while its direct-link request is parked. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun checkCache(app: NestApplication, row: Transfer, bytes: ByteArray, url: String, result: Bundle) {
    val runId = JSONObject(checkNotNull(app.getSharedPreferences("transfers", Context.MODE_PRIVATE)
        .getString(row.id, null))).getString("run")
    val song = row.song.copy(source = "netease", sourceId = row.id)
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    val info = Stream(url, size = bytes.size.toLong(), checksum = AudioChecksum.fromSource(digest, ""))
    val key = checkNotNull(app.key(song, info))
    check(app.key(song, info.copy(checksum = null)) == null)
    val cache = app.audio
    val out = File.createTempFile("qa-cache-", ".part", app.cacheDir)
    val copy = Transfers::class.java.declaredMethods.single { it.name == "copyVerifiedCache" }.apply { isAccessible = true }
    fun reuse(data: ByteArray): Boolean {
        val lock = cache.startReadWrite(key, 0L, info.size)
        try {
            val file = cache.startFile(key, 0L, info.size)
            file.writeBytes(data)
            cache.commitFile(file, info.size)
        } finally { cache.releaseHoleSpan(lock) }
        return runBlocking {
            suspendCoroutineUninterceptedOrReturn<Boolean> { continuation ->
                copy.invoke(app.transfers, row.id, runId, out, info, key, continuation)
            }
        }
    }
    try {
        check(reuse(bytes) && out.readBytes().contentEquals(bytes))
        cache.removeResource(key)
        val wrong = bytes.clone().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        check(!reuse(wrong) && !out.exists() && !cache.isCached(key, 0L, info.size))
        result.putBoolean("transferCacheHitAndRejectCorruption", true)
    } finally {
        cache.removeResource(key)
        out.delete()
    }
}
