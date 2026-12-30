package com.zgl.tunenest.qa

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract as Docs
import com.zgl.tunenest.Library
import com.zgl.tunenest.NestApplication
import com.zgl.tunenest.Shelf
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Give the exporting and receiving instances fresh indexes, artwork and publication journals. */
private class QaLibraryContext(app: NestApplication, val dir: File) : ContextWrapper(app) {
    override fun getApplicationContext(): Context = this
    override fun getFilesDir() = dir
    override fun getNoBackupFilesDir() = dir
    override fun getDatabasePath(name: String) = File(dir, "index.db")
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                                      errorHandler: DatabaseErrorHandler?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
}

/** Called on Probe's instrumentation thread. No account, network, or production database access. */
fun libraryChecks(app: NestApplication, result: Bundle) {
    val root = requireNotNull(app.prefs.getString("root", null))
    val tree = Uri.parse(root)
    require(tree.scheme == "content" && Docs.isTreeUri(tree) && Docs.getTreeDocumentId(tree).endsWith("/TuneNestQA"))
    val parent = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))
    val resolver = app.contentResolver
    val token = UUID.randomUUID().toString()
    val sandbox = File(app.cacheDir, "library-check-$token")
    check(sandbox.mkdir())
    fun fresh(name: String): Library {
        val dir = File(sandbox, name)
        check(dir.mkdir())
        return Library(QaLibraryContext(app, dir))
    }
    val created = mutableListOf<Uri>()
    fun create(ext: String, mime: String): Uri {
        val label = "QA-$token.$ext"
        val uri = checkNotNull(Docs.createDocument(resolver, parent, mime, label))
        check(resolver.query(uri, arrayOf(Docs.Document.COLUMN_DISPLAY_NAME, Docs.Document.COLUMN_SIZE), null, null, null)?.use {
            it.moveToFirst() && it.getString(0) == label && it.getLong(1) == 0L
        } == true)
        created.add(uri)
        return uri
    }
    try {
        val source = fresh("source")
        val first = source.scan(root).songs
        val a = first.single { it.title == "晨光" && it.album == "声场测试" }
        val b = first.single { it.title == "纯音" && it.album == "声场测试" }
        val c = first.single { it.title == "晨光" && it.album == "第二版录音" }
        check(listOf(a, b, c).all { it.artist == "音栖测试组" && it.offline })
        check(a.id != c.id && source.versions(a).none { it.uri == c.uri })
        val duplicate = create("flac", "audio/flac")
        checkNotNull(resolver.openInputStream(Uri.parse(a.uri))).use { input ->
            checkNotNull(resolver.openOutputStream(duplicate)).use { output -> input.copyTo(output) }
        }
        val rescanned = source.scan(root)
        check(rescanned.songs.size == first.size + 1 && rescanned.songs.single { it.uri == a.uri }.id == a.id)
        val alternate = source.versions(a).single { it.uri == duplicate.toString() }
        check(alternate.id == a.id && alternate.offline)
        result.putBoolean("distinctRecordings", true)

        val name = "顺序验证"
        source.createPlaylist(name)
        source.add(name, b)
        source.add(name, c)
        source.remove(name, c)
        repeat(2) { source.add(name, a); source.like(a, true) }
        source.like(b, true)
        fun verify(shelf: Shelf, expected: String) {
            val list = shelf.playlists.getValue(name)
            check(list.map { it.id } == listOf(b.id, a.id))
            check(shelf.likes.map { it.id } == listOf(a.id, b.id))
            check(list.last().uri == expected && shelf.likes.first().uri == expected)
            check(list.all { it.offline } && list.first().uri == b.uri)
            check(shelf.songs.map { it.uri }.distinct().size == shelf.songs.size)
        }
        verify(source.shelf(), a.uri)
        result.putBoolean("playlistCrudAndOrder", true)
        source.prefer(alternate)
        verify(source.scan(root), alternate.uri)
        source.prefer(source.versions(a).single { it.uri == a.uri })
        verify(source.shelf(), a.uri)
        source.prefer(alternate)
        result.putBoolean("preferredVersionRoundTrip", true)

        val manifest = create("json", "application/json")
        source.exportTo(manifest.toString())
        val text = checkNotNull(resolver.openInputStream(manifest)).bufferedReader().use { it.readText() }
        check(listOf("content://", "file://", "http://", "https://").none { text.replace("\\/", "/").contains(it) })
        val json = JSONObject(text)
        check(json.getString("format") == "TuneNest" && json.getInt("version") == 2)
        val records = json.getJSONArray("recordings")
        check((0 until records.length()).map { records.getJSONObject(it) }.single { it.getString("id") == a.id }
            .getString("sha256").length == 64)
        source.deletePlaylist(name)
        source.like(a, false)
        check(name !in source.shelf().playlists && source.shelf().likes.single().id == b.id)

        val receiver = fresh("receiver")
        val blank = receiver.scan(root)
        check(blank.likes.isEmpty() && blank.playlists.isEmpty() && blank.songs.none { it.id == a.id })
        repeat(2) {
            receiver.importFrom(manifest.toString())
            verify(receiver.scan(root), alternate.uri)
        }
        val original = receiver.versions(a).single { it.uri == a.uri }
        check(original.lyrics == a.lyrics && original.cover.isNotBlank())
        receiver.prefer(original)
        verify(receiver.shelf(), a.uri)
        result.putBoolean("manifestFreshIndexImportTwice", true)
    } finally {
        val removed = created.asReversed().map { runCatching { Docs.deleteDocument(resolver, it) }.getOrDefault(false) }
        check(sandbox.deleteRecursively() && removed.all { it }) { "QA temporary files could not be removed" }
    }
}
