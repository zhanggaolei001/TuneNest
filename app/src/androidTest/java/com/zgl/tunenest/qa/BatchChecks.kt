package com.zgl.tunenest.qa

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract as Docs
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.zgl.tunenest.*
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Keep the real Library code, but isolate its SQLite index and all private files. */
private class BatchContext(app: NestApplication, private val dir: File) : ContextWrapper(app) {
    override fun getApplicationContext(): Context = this
    override fun getFilesDir() = dir
    override fun getNoBackupFilesDir() = dir
    override fun getCacheDir() = dir
    override fun getDatabasePath(name: String) = File(dir, "batch.db")
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, handler: DatabaseErrorHandler?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, handler)
}

/** QA-09. Invoke from the instrumentation thread, in a disposable, unauthenticated emulator only. */
fun batchChecks(app: NestApplication, result: Bundle) {
    require(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk"))
    val root = checkNotNull(app.prefs.getString("root", null))
    val tree = Uri.parse(root)
    require(tree.authority == "com.android.externalstorage.documents" && Docs.getTreeDocumentId(tree).endsWith("/TuneNestQA"))
    require(!android.webkit.CookieManager.getInstance().hasCookies()) { "Use a clean guest emulator" }
    require(app.transfers.state.value.none { it.status == "等待中" || it.status == "下载中" })
    val token = "QA09-${UUID.randomUUID()}"
    val dir = File(app.cacheDir, token)
    check(dir.mkdir())
    try {
        runFixtureBatch(app, result, root, token, dir)
    } finally {
        app.deleteSharedPreferences(token)
        check(dir.deleteRecursively())
    }
}

private fun runFixtureBatch(app: NestApplication, result: Bundle, root: String, token: String, dir: File) {
    val tree = Uri.parse(root)
    val library = Library(BatchContext(app, dir))
    val initial = library.scan(root)
    check(initial.songs.none { it.title.startsWith(token) || Uri.parse(it.uri).lastPathSegment.orEmpty().contains(token) })
    val local = initial.songs.single { it.title == "纯音" && it.artist == "音栖测试组" && it.offline }
    val fixture = Uri.parse(local.uri)
    require(Docs.getDocumentId(fixture).endsWith("/TuneNestQA/B-纯音.mp3"))
    val bytes = checkNotNull(app.contentResolver.openInputStream(fixture)).use { it.readBytes() }
    check(bytes.size > 8192)
    val base = System.currentTimeMillis() * 100
    val songs = (1..52).map { index ->
        val id = (base + index).toString()
        Song("netease:$id", "$token-$index", duration = local.duration, source = "netease", sourceId = id)
    }
    val ids = songs.map { it.sourceId }.toSet()
    val trial = songs.last()
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    val cached = songs.first()
    val expectedDownloads = (ids - trial.sourceId - cached.sourceId).associateWith { 1 }
    val cache = app.audio
    val seeded = mutableListOf<String>()
    fun seed(song: Song, kbps: Int) {
        // Identical synthetic bytes isolate the quality field as the only cache-key difference.
        val info = Stream("https://qa09.music.126.net/${song.sourceId}.mp3", quality = "MP3 · $kbps kbps",
            size = bytes.size.toLong(), checksum = AudioChecksum.fromSource(digest, ""))
        val key = checkNotNull(app.key(song, info))
        require(key !in cache.keys && cache.cacheSpace + info.size < 256L * 1024 * 1024)
        val hole = cache.startReadWrite(key, 0L, info.size)
        try {
            seeded.add(key)
            val file = cache.startFile(key, 0L, info.size)
            file.writeBytes(bytes)
            cache.commitFile(file, info.size)
            check(cache.isCached(key, 0L, info.size))
        } finally { cache.releaseHoleSpan(hole) }
    }
    val downloads = ConcurrentHashMap<String, Int>()
    val permissions = ConcurrentHashMap<String, Int>()
    // Both the resolution gateway and file fetcher terminate at this interceptor. No proceed(), no DNS.
    val mock = OkHttpClient.Builder().dns(object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> = error("DNS is disabled in QA-09")
    }).addInterceptor { chain ->
        val req = chain.request()
        val url = req.url
        val payload = when (url.host) {
            "music.163.com" -> {
                val json = JSONObject().put("code", 200)
                when (url.encodedPath) {
                    "/api/song/enhance/download/url" -> {
                        val id = requireNotNull(url.queryParameter("id"))
                        check(id in ids)
                        permissions.merge(id, 1, Int::plus)
                        val entry = JSONObject().put("id", id).put("code", 200).put("type", "mp3").put("fee", 0)
                            .put("url", "https://qa09.music.126.net/$id.mp3").put("encryptType", "none").put("size", bytes.size)
                            .put("br", 320000).put("sha256", digest)
                        if (id == trial.sourceId) entry.put("freeTrialInfo", JSONObject().put("end", 5))
                        json.put("data", entry)
                    }
                    "/api/song/detail", "/api/song/lyric" -> Unit // No added cover, album, lyric, or sidecar files.
                    else -> error("Unexpected catalogue path")
                }
                json.toString().toResponseBody("application/json".toMediaType())
            }
            "qa09.music.126.net" -> {
                val id = url.pathSegments.single().removeSuffix(".mp3")
                check(id in ids)
                downloads.merge(id, 1, Int::plus)
                check(id != trial.sourceId)
                bytes.toResponseBody("audio/mpeg".toMediaType())
            }
            else -> error("Unexpected QA-09 endpoint")
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("QA-09").body(payload).build()
    }.build()
    val sources = Sources(app)
    Sources::class.java.getDeclaredField("http").apply {
        isAccessible = true
        set(sources, mock)
        check(get(sources) === mock)
    }
    // Isolate the queue's persistence too: a killed test process must never resume test URLs in the app.
    val queue = Transfers(app)
    val prefs = app.getSharedPreferences(token, Context.MODE_PRIVATE)
    Transfers::class.java.getDeclaredField("store").apply {
        isAccessible = true
        set(queue, prefs)
        check(get(queue) === prefs)
    }
    val store = ViewModelStore()
    val originals = mutableMapOf<java.lang.reflect.Field, Any>()
    fun bind(name: String, value: Any) {
        val field = app.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        originals[field] = checkNotNull(field.get(app))
        field.set(app, lazyOf(value))
    }
    fun tasks() = queue.state.value.filter { it.song.sourceId in ids && it.song.title.startsWith("$token-") }
    fun await(timeout: Long, done: () -> Boolean) = runBlocking {
        withTimeout(timeout) { while (!done()) delay(100) }
    }
    fun <T> main(action: () -> T) = runBlocking(Dispatchers.Main.immediate) { action() }
    try {
        bind("sources", sources); bind("http", mock); bind("library", library); bind("transfers", queue)
        check(app.sources === sources && app.http === mock && app.library === library && app.transfers === queue)
        seed(cached, 320)
        seed(songs[1], 128)
        library.like(local, true)
        songs.forEach { library.like(it, true) }
        val vm = main {
            ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[NestViewModel::class.java].also { it.resume() }
        }
        await(15_000) { main { vm.authorized && vm.shelf.likes.size == 53 } }
        fun fill() {
            val launched = main {
                val scope = vm.viewModelScope.coroutineContext.job
                val prior = scope.children.toSet()
                vm.fillMissing()
                scope.children.filterNot { it in prior }.toList()
            }
            runBlocking { withTimeout(30_000) { launched.joinAll() } }
        }
        fill()
        check(tasks().size == 52)
        await(180_000) { tasks().all { it.status == "已完成" || it.status == "失败" } }
        val rows = tasks()
        check(rows.single { it.status == "失败" }.let { it.song.id == trial.id && "试听" in it.error })
        check(rows.single { it.song.id == songs[50].id }.let { it.status == "已完成" && it.song.offline })
        check(permissions == ids.associateWith { 1 } && downloads == expectedDownloads)
        val scanned = library.scan(root)
        check(scanned.likes.size == 53 && scanned.likes.count { it.offline } == 52)
        check(scanned.likes.single { !it.offline }.id == trial.id && scanned.likes.first().uri == local.uri)
        check(scanned.likes[51].id == songs[50].id && scanned.likes[51].offline)
        check(scanned.songs.count { it.title.startsWith("$token-") } == 51)
        result.putInt("batchOfflineOf53", 52)
        result.putInt("batchAudioRequests", downloads.size)
        result.putBoolean("batchCorrectQualityReuse", true)
        result.putBoolean("batch51SavedAndTrialSkipped", true)
        await(15_000) { main { vm.shelf.likes.count { it.offline } == 52 } }
        fill()
        check(tasks().map { it.id }.toSet() == rows.map { it.id }.toSet())
        check(permissions == ids.associateWith { 1 } && downloads == expectedDownloads)
        result.putBoolean("batchRepeatNoDownload", true)
    } finally {
        try {
            main { store.clear() }
            await(30_000) {
                tasks().forEach { task -> runCatching { queue.action(task, "取消") } }
                tasks().isEmpty()
            }
            val names = songs.map { it.title + ".mp3" }.toSet()
            val folder = Docs.getTreeDocumentId(tree)
            val children = Docs.buildChildDocumentsUriUsingTree(tree, folder)
            val files = checkNotNull(app.contentResolver.query(children, arrayOf(Docs.Document.COLUMN_DOCUMENT_ID), null, null, null)).use { c ->
                buildList { while (c.moveToNext()) {
                    val id = c.getString(0)
                    if (id.substringBeforeLast('/') == folder && id.substringAfterLast('/') in names) add(Docs.buildDocumentUriUsingTree(tree, id))
                } }
            }
            files.forEach { check(Docs.deleteDocument(app.contentResolver, it)) }
        } finally {
            originals.entries.toList().asReversed().forEach { (field, value) -> field.set(app, value) }
            seeded.forEach { cache.removeResource(it) }

        }
    }
}

/** Only documents created below are ever deletion targets. Isolate likes and playlists. */
fun cleanupChecks(app: NestApplication, result: Bundle) {
    val root = requireNotNull(app.prefs.getString("root",null))
    val tree = Uri.parse(root)
    require(tree.authority == "com.android.externalstorage.documents" && Docs.getTreeDocumentId(tree).endsWith("/TuneNestQA"))
    val dir = File(app.cacheDir,"QA12-${UUID.randomUUID()}")
    check(dir.mkdir())
    val library = Library(BatchContext(app,dir))
    val source = library.scan(root).songs.single { Uri.decode(it.uri).endsWith("/TuneNestQA/B-纯音.mp3") }
    val parent = Docs.buildDocumentUriUsingTree(tree,Docs.getTreeDocumentId(tree))
    val bytes = requireNotNull(app.contentResolver.openInputStream(Uri.parse(source.uri))).use { it.readBytes() }
    val copies = mutableListOf<Uri>()
    try {
        repeat(2) { index ->
            val tmp = requireNotNull(Docs.createDocument(app.contentResolver,parent,"audio/mpeg","${dir.name}-$index.mp3"))
            require(Docs.getDocumentId(tmp).contains(dir.name))
            copies += tmp
            requireNotNull(app.contentResolver.openOutputStream(tmp)).use { it.write(bytes) }
        }
        library.scan(root)
        val groups = library.versionGroups(root)
        val same = groups.single { g -> g.files.any { it.song.uri == source.uri } }
        val keep = same.files.single { it.song.uri == source.uri }
        val redundant = copies.map { tmp -> same.files.single { it.song.uri == tmp.toString() } }
        check(same.suggestions(false).size >= 2)
        val flac = keep.copy(digest="f",codec="audio/flac",song=keep.song.copy(id="different",album="Same"))
        val mp3 = keep.copy(song=keep.song.copy(album="Same"))
        check(VersionGroup(listOf(flac,mp3)).suggestions(false).isEmpty())
        check(VersionGroup(listOf(flac,mp3)).suggestions(true)==listOf(mp3))
        check(!flac.beats(mp3.copy(song=mp3.song.copy(lyrics="unique"))))
        check(!flac.beats(flac.copy(digest="other")))
        result.putBoolean("protectDistinctLosslessAndTags",true)
        val remove = redundant.first()
        library.like(remove.song,true)
        library.createPlaylist("QA12",listOf(remove.song))
        val decision = listOf(CleanupChoice(keep,redundant))
        check(library.cleanVersions(root,decision,redundant.map { it.song.uri }.toSet()).skipped.size==2)
        check(library.cleanVersions(root,listOf(CleanupChoice(keep.copy(digest="stale"),redundant)),emptySet()).skipped.size==2)
        result.putBoolean("protectedAndStaleKeeper",true)
        requireNotNull(app.contentResolver.openOutputStream(copies[1],"wt")).use { it.write(bytes); it.write(0) }
        val summary = library.cleanVersions(root,decision,emptySet())
        check(summary.replaced.keys==setOf(remove.song.uri) && summary.skipped.size==1)
        copies.removeAt(0)
        val shelf = library.scan(root)
        check(shelf.likes.single().uri == source.uri && shelf.playlists.getValue("QA12").single().uri==source.uri)
        check(app.contentResolver.openInputStream(copies.single())!!.use { it.readBytes().size } == bytes.size+1)
        result.putBoolean("deleteOnlyUnchangedCopy",true)
        result.putBoolean("likesAndPlaylistAfterRescan",true)
    } finally {
        copies.forEach { Docs.deleteDocument(app.contentResolver,it) }
        check(dir.deleteRecursively())
    }
}
