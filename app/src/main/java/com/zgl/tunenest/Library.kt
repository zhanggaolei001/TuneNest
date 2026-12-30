package com.zgl.tunenest

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** All public methods do blocking I/O. Only scans and file publications contend on the storage lock. */
class Library(context: Context) {
    private val app = context.applicationContext
    private val disk = MusicDocuments(app)
    private val db = Index(app)
    private val files = Any()
    private var scannedRoot: String? = null
    private val resolver get() = app.contentResolver

    private class Index(context: Context) : SQLiteOpenHelper(context, "music.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE recordings(id TEXT PRIMARY KEY, snapshot TEXT NOT NULL, preferred TEXT)")
            db.execSQL("CREATE TABLE assets(doc TEXT PRIMARY KEY, rid TEXT NOT NULL, path TEXT NOT NULL, body TEXT NOT NULL, present INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX by_recording ON assets(rid, present)")
            db.createPlaylistTables()
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion == 1 && newVersion == 2) db.upgradePlaylists()
            else throw IOException("当前版本无法升级曲库，请先保留数据并更新应用")
        }
    }

    private fun <T> write(block: SQLiteDatabase.() -> T): T {
        val sql = db.writableDatabase
        sql.beginTransaction()
        try { return block(sql).also { sql.setTransactionSuccessful() } }
        finally { sql.endTransaction() }
    }

    private fun SQLiteDatabase.remember(s: Song) {
        val snapshot = s.copy(lyrics = "").encode().toString()
        execSQL("INSERT OR IGNORE INTO recordings(id, snapshot) VALUES(?, ?)", arrayOf(s.id, snapshot))
        // Fill only unresolved cloud slots. Never overwrite a hand-picked local version or richer data.
        if (s.source == "netease" && s.title.isNotBlank() && s.title != "资料暂缺") {
            rawQuery("SELECT snapshot FROM recordings WHERE id=?", arrayOf(s.id)).use { rows ->
                if (rows.moveToFirst() && rows.getString(0).contains("资料暂缺")) {
                    val old = JSONObject(rows.getString(0)).decode()
                    if (old.title == "资料暂缺" && !old.available && old.sourceId == s.sourceId) {
                        execSQL("UPDATE recordings SET snapshot=? WHERE id=?",arrayOf(snapshot,s.id))
                    }
                }
            }
        }
    }

    private fun SQLiteDatabase.putFile(file: IndexedAudio, song: Song) {
        remember(song)
        execSQL("INSERT OR REPLACE INTO assets(doc,rid,path,body,present) VALUES(?,?,?,?,1)",
            arrayOf(file.key, song.id, file.path, song.encode().toString()))
        execSQL("UPDATE recordings SET preferred=? WHERE id=? AND preferred IS NULL", arrayOf(file.key, song.id))
    }

    private data class Stored(val doc: String, val path: String, val song: Song, val present: Boolean)
    private fun SQLiteDatabase.stored(all: Boolean = false): List<Stored> {
        val query = "SELECT doc,path,body,present FROM assets" + (if (all) "" else " WHERE present=1") + " ORDER BY path COLLATE NOCASE"
        return rawQuery(query, null).use { rows ->
            buildList { while (rows.moveToNext()) add(Stored(rows.getString(0), rows.getString(1),
                JSONObject(rows.getString(2)).decode(), rows.getInt(3) != 0)) }
        }
    }

    private fun SQLiteDatabase.snapshot(): Shelf {
        val active = stored().associateBy { it.doc }
        val selected = mutableMapOf<String, Song>()
        val local = mutableListOf<Song>()
        val replacements = mutableListOf<Song>()
        rawQuery("SELECT id,snapshot,preferred FROM recordings", null).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                val preferred = rows.getString(2)
                val original = JSONObject(rows.getString(1)).decode()
                val choice = active[preferred]?.song?.copy(id = id, source = original.source, sourceId = original.sourceId)
                if (choice != null) {
                    if (active[preferred]?.song?.id != id) replacements.add(choice) else local.add(choice)
                }
                selected[id] = choice ?: original.let {
                    if (preferred != null || it.uri.isNotEmpty() || it.source == "local") it.copy(available = false, uri = "") else it
                }
            }
        }
        val info = playlistIndex()
        val lists = info.keys.associateWith { mutableListOf<Song>() }
        val byId = info.entries.associate { it.value.id to lists.getValue(it.key) }
        val liked = mutableListOf<Song>()
        rawQuery("SELECT list,rid FROM entries ORDER BY list,position", null).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                val song = selected[rows.getString(1)] ?: continue
                if (id.isEmpty()) liked.add(song) else byId[id]?.add(song)
            }
        }
        // A recording can point at another file after an explicit version choice. Show each file once,
        // including the original when its replacement disappears. Keep independent likes and lists.
        val selectedIds = selected.keys.filterTo(hashSetOf()) { selected[it]?.uri?.isNotEmpty() == true }
        val missing = active.values.map { it.song }.filter { it.id !in selectedIds }
        return Shelf((replacements + local + missing).distinctBy { it.uri }.sortedBy { it.title.lowercase() }, liked, lists, info)
    }

    internal fun playbackFiles(): Map<String, Song> = db.readableDatabase.stored().associate { it.song.uri to it.song }

    fun shelf(): Shelf = write { snapshot() }

    fun scan(root: String): Shelf = synchronized(files) {
        val before = db.readableDatabase.stored(all = true).associateBy { it.doc }
        val tree = Uri.parse(root)
        val recovered = disk.recover(tree)
        val inventory = disk.scan(tree)
        if (Thread.currentThread().isInterrupted) throw IOException("扫描已取消")
        write {
            execSQL("UPDATE assets SET present=0")
            for (audio in inventory) {
                if (Thread.currentThread().isInterrupted) throw IOException("扫描已取消")
                val previous = before[audio.key]?.song ?: recovered?.takeIf { it.key == audio.key }?.song
                val result = if (previous == null) audio.song else audio.song.copy(id = previous.id,
                    source = previous.source, sourceId = previous.sourceId)
                putFile(audio, result)
            }
            snapshot()
        }.also {
            scannedRoot = root
            if (recovered != null) disk.finish(tree)
        }
    }

    fun like(song: Song, liked: Boolean) { if (liked) add("", song) else remove("", song) }

    private fun checkedName(name: String) = name.trim().also {
        require(it.length in 1..120) { "歌单名称需为 1 至 120 个字符" }
    }

    private fun SQLiteDatabase.appendSongs(id: String, songs: List<Song>): Boolean {
        for (song in songs) remember(song)
        return appendMembers(id, songs.map { it.id })
    }

    fun createPlaylist(name: String, songs: List<Song> = emptyList()) {
        val clean = checkedName(name)
        write { appendSongs(playlistId(clean) ?: insertPlaylist(clean), songs) }
    }

    fun saveCloudPlaylist(name: String, songs: List<Song>, link: PlaylistLink) {
        val clean = checkedName(name)
        write {
            require(playlistId(clean) == null) { "已有同名歌单，请换个名称" }
            val id = insertPlaylist(clean)
            setExchange(id, link, null)
            appendSongs(id, songs)
        }
    }

    fun playlistInfo(id: String): PlaylistInfo? = db.readableDatabase.readPlaylist(id)

    /** Revision advances only on changes to name, membership or order. The full comparison also
     * rejects a stale exchange after another operation replaced the link or pending request. */
    fun updatePlaylist(info: PlaylistInfo, link: PlaylistLink?, pending: String?,
                       additions: List<Song> = emptyList()): PlaylistInfo = write {
        check(readPlaylist(info.id) == info) { "本机歌单已变化，请重新核对" }
        setExchange(info.id, link, pending)
        appendSongs(info.id, additions)
        checkNotNull(readPlaylist(info.id))
    }

    fun renamePlaylist(name: String, newName: String) {
        require(name.isNotBlank())
        val clean = checkedName(newName)
        write {
            val id = requirePlaylist(name)
            if (name == clean) return@write
            require(playlistId(clean) == null) { "已存在同名歌单" }
            execSQL("UPDATE playlists SET name=? WHERE id=?",arrayOf(clean,id))
            bumpRevision(id)
        }
    }

    fun reorderPlaylist(name: String, ids: List<String>) {
        require(name.isNotBlank())
        write {
            val id = requirePlaylist(name)
            val old = memberIds(id)
            if (old == ids) return@write
            require(old.size == ids.size && old.toSet() == ids.toSet()) { "歌单歌曲已变化，请刷新后重新排序" }
            execSQL("DELETE FROM entries WHERE list=?", arrayOf(id))
            appendMembers(id,ids)
        }
    }

    fun deletePlaylist(name: String) {
        require(name.isNotBlank())
        write {
            val id = requirePlaylist(name)
            execSQL("DELETE FROM entries WHERE list=?", arrayOf(id))
            execSQL("DELETE FROM playlists WHERE id=?", arrayOf(id))
        }
    }

    fun add(name: String, song: Song): Boolean = write { appendSongs(requirePlaylist(name), listOf(song)) }

    fun remove(name: String, song: Song) {
        write {
            val id = requirePlaylist(name)
            compileStatement("DELETE FROM entries WHERE list=? AND rid=?").use {
                it.bindString(1,id)
                it.bindString(2,song.id)
                if (it.executeUpdateDelete() > 0) bumpRevision(id)
            }
        }
    }

    // Text and timing only suggest alternatives. Nothing changes until the user confirms a file.
    fun versions(song: Song): List<Song> = write {
        val preferred = rawQuery("SELECT preferred FROM recordings WHERE id=?", arrayOf(song.id)).use { if (it.moveToFirst()) it.getString(0) else null }
        stored().filter { file ->
            val other = file.song
            other.offline && (file.doc == preferred || other.id == song.id ||
                (song.artist.isNotBlank() && other.title.trim().equals(song.title.trim(), true) &&
                    other.artist.trim().equals(song.artist.trim(), true) && song.duration > 0 && other.duration > 0 &&
                    abs(other.duration - song.duration) <= 3000))
        }.sortedByDescending { it.doc == preferred }.map { it.song.copy(id = song.id, source = song.source, sourceId = song.sourceId) }
    }

    fun versionGroups(root: String): List<VersionGroup> = synchronized(files) {
        val tree = Uri.parse(root)
        val filesInTree = db.readableDatabase.stored().filter { disk.belongsTo(tree, it.song.uri) }
            .map { IndexedAudio(it.doc, it.path, it.song) }
        candidateSets(filesInTree).flatMap { rows ->
            val versions = rows.map { entry ->
                val uri = entry.song.uri
                VersionFile(entry.song, entry.path, disk.sha256(uri), app.audioCodec(uri))
            }
            val artist = versions.first().song.artist.trim()
            val buckets = if (artist.isEmpty() || artist in setOf("未知歌手","—","<unknown>") || versions.first().song.title.isBlank())
                versions.groupBy { it.digest }.values else listOf(versions)
            buckets.filter { it.size > 1 }.map(::sortedVersions)
        }.sortedByDescending { it.suggestions(false).size }
    }

    fun cleanVersions(root: String, choices: List<CleanupChoice>, protected: Set<String>): CleanupResult = synchronized(files) {
        val tree = Uri.parse(root)
        val all = choices.flatMap { it.remove + it.keep }
        require(all.map { disk.identity(Uri.parse(it.song.uri)) }.distinct().size == all.size) { "重复的选择，请重新检查" }
        val active = db.readableDatabase.stored().associateBy { it.song.uri }
        fun verify(file: VersionFile): String {
            val uri = file.song.uri
            val row = active[uri]
            check(row != null && row.song == file.song && row.path == file.path && row.song.offline &&
                disk.belongsTo(tree, uri) && disk.sha256(uri) == file.digest) { "文件已有变化，请重新检查" }
            return row.doc
        }
        val replaced = mutableMapOf<String,Song>()
        val skipped = mutableListOf<String>()
        for ((keep, remove) in choices) {
            for (old in remove) try {
                check(scannedRoot == root && old.song.uri !in protected) { "文件正在使用或目录已变化" }
                val target = verify(keep)
                val doc = verify(old)
                check(target != doc && (keep.digest == old.digest ||
                    candidateSets(listOf(IndexedAudio(doc,old.path,old.song), IndexedAudio(target,keep.path,keep.song))).isNotEmpty()))
                // Commit the replacement first: even a process death after unlink leaves likes playable.
                val moved = write {
                    val ids = rawQuery("SELECT id FROM recordings WHERE preferred=?", arrayOf(doc)).use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    }
                    execSQL("UPDATE recordings SET preferred=? WHERE preferred=?", arrayOf(target, doc))
                    ids
                }
                try {
                    check(app.deleteAudio(old.song.uri)) { "文件夹不允许删除" }
                } catch (error: Exception) {
                    if (disk.readable(old.song.uri)) write {
                        for (id in moved) execSQL("UPDATE recordings SET preferred=? WHERE id=? AND preferred=?", arrayOf(doc,id,target))
                    }
                    throw error
                }
                replaced[old.song.uri] = keep.song
                write { execSQL("DELETE FROM assets WHERE doc=?", arrayOf(doc)) }
            } catch (error: Exception) {
                skipped += old.path + " · " + error.safeText()
            }
        }
        CleanupResult(replaced, skipped)
    }

    fun prefer(song: Song) {
        require(song.offline) { "该版本已不可用" }
        val key = disk.identity(Uri.parse(song.uri))
        synchronized(files) {
            resolver.openFileDescriptor(Uri.parse(song.uri), "r")?.use { require(it.statSize != 0L) { "音频文件为空" } }
                ?: throw IOException("请重新授权音乐文件夹")
            write {
                require(rawQuery("SELECT 1 FROM assets WHERE doc=? AND present=1", arrayOf(key)).use { it.moveToFirst() }) { "请重新扫描音乐文件夹" }
                remember(song)
                execSQL("UPDATE recordings SET preferred=? WHERE id=?", arrayOf(key, song.id))
            }
        }
    }

    fun save(root: String, song: Song, file: File, ext: String, artwork: ByteArray?, requireNew: Boolean = false): Song = synchronized(files) {
        require(scannedRoot == null || scannedRoot == root) { "音乐文件夹已更改，请确认后重试" }
        val tree = Uri.parse(root)
        disk.recover(tree)?.let { recovered ->
            write { putFile(recovered, recovered.song) }
            disk.finish(tree)
        }
        val existing = db.readableDatabase.stored().firstOrNull { it.song.id == song.id && it.song.offline &&
            it.song.source == song.source && it.song.sourceId == song.sourceId && disk.belongsTo(tree, it.song.uri) }
        if (existing != null && disk.readable(existing.song.uri)) {
            check(!requireNew) { "这首歌已在本地音乐中，已保留原文件，未更改关联" }
            return@synchronized existing.song
        }
        disk.publish(tree, song, file, ext, artwork) { audio ->
            write {
                putFile(audio, audio.song)
                execSQL("UPDATE recordings SET preferred=? WHERE id=?", arrayOf(audio.key, song.id))
            }
        }
    }

    /** Only portable identities and relative paths. No local URI, token, streaming URL, image or audio. */
    fun exportTo(uri: String) = synchronized(files) {
        val target = Uri.parse(uri)
        require(target.scheme == "content" && resolver.getType(target)?.startsWith("audio/") != true) { "请选择一个新的 JSON 文件" }
        val assets = db.readableDatabase.stored(all = true)
        val targetKey = runCatching { disk.identity(target) }.getOrNull()
        require(assets.none { it.song.uri == uri || it.doc == targetKey }) { "不能将清单覆盖到音乐文件" }
        val index = assets.filter { it.present }.associateBy { it.doc }
        // Read the bytes once per export, outside the SQLite transaction and never during normal scans.
        val hashes = index.mapValues { (_, asset) -> disk.sha256(asset.song.uri) }
        val manifest = write {
            val records = JSONArray()
            val filesByOwner = index.values.groupBy { it.song.id }
            rawQuery("""SELECT id,snapshot,preferred FROM recordings
                WHERE id IN (SELECT rid FROM entries UNION SELECT rid FROM assets WHERE present=1)
                   OR preferred IN (SELECT doc FROM assets WHERE present=1)
                ORDER BY rowid""", null).use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getString(0)
                    val file = index[rows.getString(2)]
                    val original = JSONObject(rows.getString(1)).decode()
                    val song = file?.song?.copy(id = id, source = original.source, sourceId = original.sourceId) ?: original
                    val owned = JSONArray()
                    for (asset in filesByOwner[id].orEmpty()) {
                        owned.put(JSONObject().put("path", asset.path).put("size", asset.song.size).put("sha256", hashes[asset.doc]))
                    }
                    records.put(song.encode(portable = true).put("path", file?.path.orEmpty()).put("sha256", hashes[file?.doc]).put("files", owned))
                }
            }
            val lists = JSONObject().put("", JSONArray(memberIds("")))
            val localIds = JSONObject()
            rawQuery("SELECT id,name FROM playlists ORDER BY rowid", null).use { rows ->
                while (rows.moveToNext()) {
                    val name = rows.getString(1)
                    lists.put(name, JSONArray(memberIds(rows.getString(0))))
                    localIds.put(name, rows.getString(0))
                }
            }
            JSONObject().put("format", "TuneNest").put("version", 2).put("recordings", records)
                .put("lists", lists).put("playlistIds", localIds)
        }
        val encoded = manifest.toString()
        require(encoded.length <= 16 * 1024 * 1024) { "清单过大" }
        resolver.openOutputStream(target, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(encoded) }
            ?: throw IOException("无法写入清单")
    }

    /** Merge idempotently. Match only paths looked up in the current scan, never open a URI from JSON. */
    fun importFrom(uri: String) {
        val input = Uri.parse(uri)
        require(input.scheme == "content") { "请选择音栖导出的清单" }
        val json = resolver.openInputStream(input)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            val data = StringBuilder()
            val buf = CharArray(8192)
            while (true) {
                val n = reader.read(buf)
                if (n < 0) break
                require(data.length + n <= 16 * 1024 * 1024) { "清单过大" }
                data.append(buf, 0, n)
            }
            JSONObject(data.toString())
        } ?: throw IOException("无法读取清单")
        require(json.optString("format") == "TuneNest" && json.optInt("version") in 1..2) { "请选择音栖导出的清单" }
        val records = json.getJSONArray("recordings")
        val lists = json.getJSONObject("lists")
        synchronized(files) {
            val lookup = db.readableDatabase.stored().groupBy { it.path }
            val hashes = mutableMapOf<String, String>()
            val matches = mutableMapOf<JSONObject, Stored>()
            fun verify(row: JSONObject) {
                val asset = lookup[row.optString("path")]?.singleOrNull() ?: return
                if (row.optLong("size") > 0 && asset.song.size > 0 && asset.song.size != row.optLong("size")) return
                val expected = row.optString("sha256")
                // Legacy manifests without content proof restore the lists but never bind a lookalike.
                if (expected.length == 64 && hashes.getOrPut(asset.doc) { disk.sha256(asset.song.uri) } == expected) matches[row] = asset
            }
            for (i in 0 until records.length()) {
                val row = records.getJSONObject(i)
                verify(row)
                val owned = row.getJSONArray("files")
                for (j in 0 until owned.length()) verify(owned.getJSONObject(j))
            }
            write {
                val ids = (0 until records.length()).map { records.getJSONObject(it).getString("id") }.toSet()
                require(ids.size == records.length()) { "清单中有重复的歌曲标识" }
                val claimed = hashSetOf<String>()
                val protected = mutableSetOf<String>()
                rawQuery("SELECT rid FROM entries UNION SELECT id FROM recordings WHERE preferred IS NOT NULL AND NOT EXISTS(SELECT 1 FROM assets WHERE doc=preferred AND rid=recordings.id)", null)
                    .use { rows -> while (rows.moveToNext()) protected.add(rows.getString(0)) }
                for (i in 0 until records.length()) {
                    val row = records.getJSONObject(i)
                    val s = row.decode().copy(cover = "", uri = "", lyrics = "")
                    require(s.id.matches(Regex("[a-zA-Z0-9_:-]{1,256}")) && s.sourceId.matches(Regex("[a-zA-Z0-9_:-]{0,160}"))) { "清单中的歌曲标识无效" }
                    require(s.source in setOf("local", "import", "netease", "bilibili") && s.id.startsWith("${s.source}:") &&
                        (s.source != "netease" || s.sourceId.matches(Regex("[0-9]{1,20}")) && s.id == "netease:${s.sourceId}") &&
                        s.size >= 0 && s.duration >= 0 && s.track >= 0 && listOf(s.title, s.artist, s.album, s.year, s.quality).all { it.length <= 2048 }) { "清单中的歌曲资料无效" }
                    val path = row.optString("path")
                    val preferred = matches[row]
                    remember(s.copy(available = path.isEmpty() && s.source == "netease" && s.available))
                    if (preferred != null) execSQL("""UPDATE recordings SET preferred=? WHERE id=? AND
                        NOT EXISTS (SELECT 1 FROM assets WHERE doc=recordings.preferred AND present=1)""",
                        arrayOf(preferred.doc, s.id))
                    val owned = row.getJSONArray("files")
                    for (j in 0 until owned.length()) {
                        val match = matches[owned.getJSONObject(j)] ?: continue
                        require(claimed.add(match.doc)) { "清单中同一文件被重复登记" }
                        // Only adopt temporary scan IDs. A preferred version can belong to another recording.
                        if (match.song.id == s.id || match.song.source != "local" || match.song.id in ids || match.song.id in protected) continue
                        val restored = match.song.copy(id = s.id, source = s.source, sourceId = s.sourceId)
                        execSQL("UPDATE assets SET rid=?,body=? WHERE doc=?", arrayOf(s.id, restored.encode().toString(), match.doc))
                        execSQL("DELETE FROM recordings WHERE id=? AND NOT EXISTS(SELECT 1 FROM assets WHERE rid=?)", arrayOf(match.song.id, match.song.id))
                    }
                }
                val localIds = json.optJSONObject("playlistIds")
                val claimedLists = hashSetOf<String>()
                for (name in lists.keys()) {
                    val savedId = localIds?.optString(name)?.takeIf { it.isNotEmpty() }
                    require(savedId == null || claimedLists.add(savedId)) { "清单中有重复的歌单标识" }
                    val songs = lists.getJSONArray(name)
                    val members = List(songs.length()) { songs.getString(it) }
                    require(members.all { it in ids }) { "清单缺少对应歌曲" }
                    require(members.size == members.toSet().size) { "歌单中有重复的歌曲标识" }
                    restorePlaylist(name, savedId, members)
                }
            }
        }
    }
}

internal fun Song.encode(portable: Boolean = false): JSONObject = JSONObject()
    .put("id", id).put("title", title).put("artist", artist).put("album", album).put("duration", duration)
    .put("source", source).put("sourceId", sourceId.takeIf { !portable || it.matches(Regex("[a-zA-Z0-9_:-]{1,160}")) }.orEmpty())
    .put("quality", quality).put("size", size).put("year", year).put("track", track).put("available", available)
    .also { if (!portable) it.put("uri", uri).put("cover", cover).put("lyrics", lyrics) }

internal fun JSONObject.decode(): Song = Song(getString("id"), getString("title"), optString("artist"), optString("album"),
    optLong("duration"), optString("cover"), optString("uri"), optString("lyrics"), optString("source", "local"),
    optString("quality"), optString("sourceId"), optBoolean("available", true), optLong("size"), optString("year"), optInt("track"))
