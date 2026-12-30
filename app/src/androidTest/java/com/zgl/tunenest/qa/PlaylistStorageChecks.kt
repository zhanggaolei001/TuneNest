package com.zgl.tunenest.qa

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import com.zgl.tunenest.*
import java.io.File
import java.util.UUID

/** Own database only: no network, no folder grant, no writes to the user's library. */
private class PlaylistContext(app: NestApplication, private val dir: File) : ContextWrapper(app) {
    val connections = mutableListOf<SQLiteDatabase>()
    override fun getApplicationContext(): Context = this
    override fun getFilesDir() = dir
    override fun getNoBackupFilesDir() = dir
    override fun getDatabasePath(name: String) = File(dir, "qa.db")
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name),factory).also { connections.add(it) }
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                                      errorHandler: DatabaseErrorHandler?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path,factory,errorHandler).also { connections.add(it) }
}

internal fun playlistStorageChecks(app: NestApplication, out: Bundle) {
    val sandbox = File(app.cacheDir, "playlist-check-${UUID.randomUUID()}")
    check(sandbox.mkdir())
    val context = PlaylistContext(app,sandbox)
    fun track(id: Int) = Song("netease:$id", "曲目$id", source = "netease", sourceId = "$id")
    val a = track(1)
    val b = track(2)
    val c = track(3)
    try {
        context.openOrCreateDatabase("qa",0,null).use { db ->
            db.execSQL("CREATE TABLE recordings(id TEXT PRIMARY KEY, snapshot TEXT NOT NULL, preferred TEXT)")
            db.execSQL("CREATE TABLE assets(doc TEXT PRIMARY KEY, rid TEXT NOT NULL, path TEXT NOT NULL, body TEXT NOT NULL, present INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE playlists(name TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE entries(list TEXT NOT NULL,rid TEXT NOT NULL,UNIQUE(list, rid))")
            for (song in listOf(a,b)) db.execSQL("INSERT INTO recordings(id,snapshot) VALUES(?,?)",arrayOf(song.id,song.encode().toString()))
            db.execSQL("INSERT INTO playlists(name) VALUES('原单'),('空单')")
            db.execSQL("INSERT INTO entries(list,rid) VALUES('原单','netease:2'),('','netease:1'),('原单','netease:1')")
            db.execSQL("UPDATE recordings SET preferred='file-a' WHERE id='netease:1'")
            db.execSQL("INSERT INTO assets VALUES('file-a','netease:1','test.wav',?,1)",arrayOf(a.copy(uri="content://qa/a").encode().toString()))
            db.version = 1
        }
        val library = Library(context)
        val before = library.shelf()
        check(before.playlists.keys.toList() == listOf("原单","空单") && before.playlists.getValue("空单").isEmpty())
        check(before.likes.single().uri == "content://qa/a")
        check(before.playlists.getValue("原单").map { it.id } == listOf(b.id,a.id))
        val old = before.playlistInfo.getValue("原单")
        check(old.link == null && old.pending == null)
        library.renamePlaylist("原单","新单")
        check(!library.add("新单",a))
        check(runCatching { library.renamePlaylist("新单","空单") }.isFailure)
        check(runCatching { library.reorderPlaylist("新单",listOf(a.id,a.id)) }.isFailure)
        library.reorderPlaylist("新单",listOf(a.id,b.id))
        val renamed = library.shelf().playlistInfo.getValue("新单")
        check(renamed == old.copy(revision = old.revision + 2))
        check(Library(context).shelf().playlists.getValue("新单").map { it.id } == listOf(a.id,b.id))
        out.putBoolean("playlistV1AndOrder",true)

        val link = PlaylistLink("25","23","异名",listOf("3"),listOf("3"))
        val placeholder = c.copy(title = "资料暂缺",available = false)
        library.saveCloudPlaylist("复制",listOf(placeholder),link)
        check(runCatching { library.saveCloudPlaylist("另一个",listOf(a),link) }.isFailure)
        check(runCatching { library.saveCloudPlaylist("复制",listOf(a),link.copy(owner = "26")) }.isFailure)
        check("另一个" !in library.shelf().playlists)
        val saved = library.shelf().playlistInfo.getValue("复制")
        val started = library.updatePlaylist(saved,link.copy(writable = true),"qa-pending",listOf(c))
        check(started.revision == saved.revision)
        val reopened = Library(context)
        check(reopened.playlistInfo(saved.id) == started && reopened.shelf().playlists.getValue("复制").single() == c)
        check(runCatching { library.updatePlaylist(saved,null,null,listOf(a)) }.isFailure)
        check(reopened.add("复制",b))
        check(runCatching { library.updatePlaylist(started,null,null,listOf(a)) }.isFailure)
        val changed = checkNotNull(library.playlistInfo(saved.id))
        check(changed.revision == started.revision + 1 && changed.pending == started.pending)
        check(library.shelf().playlists.getValue("复制").map { it.id } == listOf(c.id,b.id))
        out.putBoolean("playlistCasAndPlaceholder",true)

        // A different backup snapshot cannot merge into a currently linked playlist.
        val sql = context.openOrCreateDatabase("qa", 0, null)
        repeat(2) { sql.restorePlaylist("复制",saved.id,listOf(a.id)) }
        val restored = library.shelf()
        check(restored.playlists.size == 4 && restored.playlists.getValue("复制（恢复）").single().id == a.id)
        val detached = restored.playlistInfo.getValue("复制（恢复）")
        check(detached.id != saved.id && detached.link == null && detached.pending == null)
        check(restored.playlistInfo.getValue("复制") == changed)
        library.deletePlaylist("复制")
        library.createPlaylist("复制")
        check(reopened.playlistInfo(saved.id) == null && reopened.shelf().playlistInfo.getValue("复制").id != saved.id)
        check(runCatching { library.updatePlaylist(changed,link,null,listOf(b)) }.isFailure)
        out.putBoolean("playlistRestoreAndDeleteIsolation",true)
    } finally {
        context.connections.filter { it.isOpen }.forEach { it.close() }
        check(sandbox.deleteRecursively())
    }
}
