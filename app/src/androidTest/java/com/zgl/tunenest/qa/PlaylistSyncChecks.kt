package com.zgl.tunenest.qa

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import com.zgl.tunenest.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** Reopen the real SQLite file between attempts, without touching the user's database. */
private class SyncTestContext(app: NestApplication, private val dir: File) : ContextWrapper(app) {
    private val connections = mutableListOf<SQLiteDatabase>()
    override fun getApplicationContext(): Context = this
    override fun getFilesDir() = dir
    override fun getNoBackupFilesDir() = dir
    override fun getDatabasePath(name: String) = File(dir, "sync.db")
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory).also { connections.add(it) }
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                                      errorHandler: DatabaseErrorHandler?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler).also { connections.add(it) }
    fun closeAll() {
        connections.forEach { if (it.isOpen) it.close() }
        connections.clear()
    }
}

private fun syncTrack(id: String) = Song("netease:$id", "曲目$id", source = "netease", sourceId = id)

/** The gateway commits first, so a lost reply cannot be mistaken for a failed write. */
private class SyncRemote {
    var owner = "25"
    var visible = true
    var list = CloudPlaylist("23", "云端歌单", "", true, false, "", 0, true)
    val ids = linkedSetOf<String>()
    val batches = mutableListOf<List<String>>()
    var creates = 0
    var afterCreate: () -> Unit = {}
    var afterBatch: () -> Unit = {}
    fun catalogue() = Catalogue(owner, if (visible) listOf(list.copy(count = ids.size)) else emptyList())
    fun sync(db: Library) = PlaylistSync(db, ::exchange, ::catalogue) { selected ->
        check(visible && selected.id == list.id)
        ids.map(::syncTrack)
    }
    private fun exchange() = PlaylistExchange(::catalogue) { path, fields ->
        val reply = JSONObject().put("code", 200)
        when (path) {
            "api/playlist/create" -> {
                check(!visible && fields["privacy"] == "10")
                list = list.copy(title = fields.getValue("name"))
                visible = true
                creates++
                afterCreate()
                reply.put("id", list.id.toLong())
            }
            "api/v6/playlist/detail" -> {
                check(visible && fields["id"] == list.id)
                val refs = JSONArray()
                ids.forEach { refs.put(JSONObject().put("id", it.toLong())) }
                reply.put("playlist", JSONObject().put("id", list.id.toLong()).put("userId", 25)
                    .put("name", list.title).put("privacy", if (list.privateOwned) 10 else 0)
                    .put("trackCount", ids.size).put("trackIds", refs))
            }
            "api/playlist/manipulate/tracks" -> {
                check(visible && fields["op"] == "add" && fields["pid"] == list.id)
                val refs = JSONArray(fields.getValue("trackIds"))
                check(refs.length() in 1..50)
                val batch = (0 until refs.length()).map { refs.getString(it) }
                batch.forEach { check(ids.add(it)) { "重复发送曲目 $it" } }
                batches.add(batch)
                afterBatch()
                reply
            }
            else -> error("非预期请求 $path")
        }
    }
}

internal fun playlistSyncChecks(app: NestApplication, out: Bundle) {
    val sandbox = File(app.cacheDir, "playlist-sync-${UUID.randomUUID()}")
    check(sandbox.mkdir())
    val context = SyncTestContext(app, sandbox)
    val name = "本机歌单"
    var db = Library(context)
    var remote = SyncRemote()
    fun restart() {
        context.closeAll()
        db = Library(context)
    }
    fun info() = db.shelf().playlistInfo.getValue(name)
    fun rows() = db.shelf().playlists.getValue(name)
    fun review(direction: Direction, target: String? = remote.list.id) =
        remote.sync(db).review(info(), rows(), name, target, direction)
    fun confirm(preview: PlaylistReview) = remote.sync(db).apply(preview) { true }
    fun rejected(action: () -> Unit) = check(runCatching(action).exceptionOrNull() is IllegalStateException)
    fun lostReply(action: () -> Unit) = check(runCatching(action).exceptionOrNull() is IOException)
    try {
        val base = listOf("1", "2")
        db.saveCloudPlaylist(name, base.map(::syncTrack), PlaylistLink("25", "23", remote.list.title, base, base))
        db.remove(name, syncTrack("1"))
        db.add(name, syncTrack("3"))
        remote.ids.addAll(listOf("1", "4")) // Cloud removed 2; phone removed 1.
        val phone = review(Direction.PHONE)
        check(phone.incoming == listOf("4") && phone.outgoing.isEmpty())
        confirm(phone)
        restart()
        check(rows().map { it.sourceId } == listOf("2", "3", "4") && remote.batches.isEmpty())
        val cloud = review(Direction.CLOUD)
        check(cloud.outgoing == listOf("3") && cloud.incoming.isEmpty())
        confirm(cloud)
        check(remote.ids.toList() == listOf("1", "4", "3"))
        db.add(name, syncTrack("5"))
        remote.ids.add("6")
        val both = review(Direction.BOTH)
        check(both.incoming == listOf("6") && both.outgoing == listOf("5"))
        confirm(both)
        restart()
        check(rows().map { it.sourceId } == listOf("2", "3", "4", "5", "6"))
        check(remote.ids.toList() == listOf("1", "4", "3", "6", "5"))
        check(review(Direction.BOTH).let { it.incoming.isEmpty() && it.outgoing.isEmpty() })
        out.putBoolean("playlistDirectionsAndRemovals", true)
        val diff = review(Direction.BOTH)
        check(diff.removed(true) == listOf("1") && diff.removed(false) == listOf("2"))
        val picked = diff.select(Direction.BOTH, setOf("1", "2", "99"))
        check(picked.incoming == listOf("1") && picked.outgoing == listOf("2"))
        confirm(picked)
        restart()
        check(rows().last().sourceId == "1" && remote.ids.last() == "2")
        out.putBoolean("playlistExplicitRestore", true)

        val original = remote.list
        for (readOnly in listOf(original.copy(mine = false), original.copy(privateOwned = false), original.copy(liked = true))) {
            remote.list = readOnly
            check(!review(Direction.PHONE).canSend)
            rejected { review(Direction.CLOUD) }
            rejected { review(Direction.BOTH) }
        }
        remote.list = original
        remote.owner = "26"
        rejected { review(Direction.PHONE) }
        remote.owner = "25"
        val staleCloud = review(Direction.PHONE)
        remote.ids.add("7")
        rejected { confirm(staleCloud) }
        val stalePhone = review(Direction.BOTH)
        db.add(name, syncTrack("8"))
        rejected { confirm(stalePhone) }
        check(rows().none { it.sourceId == "7" } && "8" !in remote.ids && info().pending == null)
        out.putBoolean("playlistSyncPermissionsAndStaleReview", true)

        db.deletePlaylist(name)
        remote = SyncRemote().apply { visible = false }
        val ids = (1..109).map { it.toString() }
        val local = Song("local:only", "曲目1")
        db.createPlaylist(name, ids.map(::syncTrack) + local)
        val create = review(Direction.CLOUD, null)
        check(create.plan.skipped.single().id == local.id)
        remote.afterCreate = { throw IOException("创建回复丢失") }
        lostReply { confirm(create) }
        restart()
        check(info().link == null && PlaylistAttempt.read(info()) == PlaylistAttempt("25", name, true))
        remote.visible = false // A temporarily stale catalogue must not authorize a second create.
        rejected { review(Direction.CLOUD, null) }
        remote.visible = true
        remote.owner = "26"
        rejected { review(Direction.CLOUD) }
        remote.owner = "25"
        val selected = review(Direction.CLOUD)
        check(selected.outgoing == ids && remote.creates == 1 && remote.batches.isEmpty())
        remote.afterBatch = { throw IOException("写入已提交，回复丢失") }
        lostReply { confirm(selected) }
        restart()
        check(info().link == null && PlaylistAttempt.read(info())?.target == "23")
        check(PlaylistAttempt.read(info())?.direction == Direction.CLOUD)
        rejected { review(Direction.CLOUD, null) }
        rejected { confirm(selected) }
        val retry = review(Direction.CLOUD)
        check(retry.outgoing == ids.drop(50) && remote.batches.single() == ids.take(50))
        remote.afterBatch = {}
        confirm(retry)
        restart()
        check(remote.creates == 1 && remote.batches == ids.chunked(50))
        check(info().pending == null && info().link?.writable == true)
        check(rows().map { it.id } == ids.map { "netease:$it" } + local.id)
        check(review(Direction.BOTH).let { it.incoming.isEmpty() && it.outgoing.isEmpty() })
        out.putBoolean("playlistSyncReconfirmAfterLostReply", true)
    } finally {
        context.closeAll()
        sandbox.deleteRecursively()
    }
}
