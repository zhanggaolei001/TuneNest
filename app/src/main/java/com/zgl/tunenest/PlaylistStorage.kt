package com.zgl.tunenest

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Helpers are called inside Library's transaction, except for the single-row readiness read. */
internal fun SQLiteDatabase.createPlaylistTables() {
    execSQL("""CREATE TABLE playlists(
        id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL UNIQUE, revision INTEGER NOT NULL DEFAULT 0,
        owner TEXT, remote TEXT, link TEXT, pending TEXT, UNIQUE(owner,remote))""")
    // The empty list ID remains the reserved, device-local Likes collection.
    execSQL("""CREATE TABLE entries(list TEXT NOT NULL,rid TEXT NOT NULL,position INTEGER NOT NULL,
        PRIMARY KEY(list,rid),UNIQUE(list,position))""")
}

/** SQLiteOpenHelper owns the transaction. Keep original rowids as the initial relative order. */
internal fun SQLiteDatabase.upgradePlaylists() {
    execSQL("ALTER TABLE playlists RENAME TO old_lists")
    execSQL("ALTER TABLE entries RENAME TO old_entries")
    createPlaylistTables()
    rawQuery("SELECT name FROM old_lists ORDER BY rowid", null).use { rows ->
        while (rows.moveToNext()) insertPlaylist(rows.getString(0))
    }
    execSQL("""INSERT INTO entries(list,rid,position)
        SELECT CASE WHEN e.list='' THEN '' ELSE p.id END,e.rid,e.rowid
        FROM old_entries e LEFT JOIN playlists p ON p.name=e.list""")
    execSQL("DROP TABLE old_entries")
    execSQL("DROP TABLE old_lists")
}

internal fun SQLiteDatabase.insertPlaylist(name: String, id: String = UUID.randomUUID().toString()): String {
    execSQL("INSERT INTO playlists(id,name) VALUES(?,?)", arrayOf(id, name))
    return id
}

private fun PlaylistLink.encodeLink(): String {
    fun validId(value: String) = (value.toLongOrNull() ?: 0L) > 0 && value.all { it in '0'..'9' }
    require(validId(owner) && validId(remoteId) && localBase.all(::validId) && remoteBase.all(::validId)) {
        "网易云歌单关联信息无效，请重新核对"
    }
    return JSONObject().put("owner",owner).put("remoteId",remoteId).put("title",title)
        .put("localBase",JSONArray(localBase)).put("remoteBase",JSONArray(remoteBase))
        .put("writable",writable).toString()
}

private fun decodeLink(json: String): PlaylistLink {
    val link = JSONObject(json)
    fun ids(key: String) = link.getJSONArray(key).let { rows -> List(rows.length()) { rows.getString(it) } }
    return PlaylistLink(link.getString("owner"),link.getString("remoteId"),link.getString("title"),
        ids("localBase"),ids("remoteBase"),link.getBoolean("writable"))
}

private fun Cursor.info() = PlaylistInfo(getString(0),getLong(1),getString(2)?.let(::decodeLink),getString(3))

internal fun SQLiteDatabase.readPlaylist(id: String): PlaylistInfo? =
    rawQuery("SELECT id,revision,link,pending FROM playlists WHERE id=?", arrayOf(id)).use {
        if (it.moveToFirst()) it.info() else null
    }

internal fun SQLiteDatabase.playlistIndex(): Map<String,PlaylistInfo> =
    rawQuery("SELECT id,revision,link,pending,name FROM playlists ORDER BY rowid", null).use { rows ->
        buildMap { while (rows.moveToNext()) put(rows.getString(4),rows.info()) }
    }

internal fun SQLiteDatabase.playlistId(name: String): String? = if (name.isEmpty()) "" else
    rawQuery("SELECT id FROM playlists WHERE name=?",arrayOf(name)).use { if (it.moveToFirst()) it.getString(0) else null }

internal fun SQLiteDatabase.requirePlaylist(name: String) = requireNotNull(playlistId(name)) { "歌单不存在" }

internal fun SQLiteDatabase.setExchange(id: String, link: PlaylistLink?, pending: String?) {
    // Reserve the target during a write, but grant no new link or permission until read-back.
    val attempt = if (link == null) pending?.let(PlaylistAttempt::decode) else null
    val owner = link?.owner ?: attempt?.owner
    val remote = link?.remoteId ?: attempt?.target
    if (owner != null && remote != null) {
        rawQuery("SELECT 1 FROM playlists WHERE owner=? AND remote=? AND id<>?",arrayOf(owner,remote,id)).use {
            require(!it.moveToFirst()) { "这张网易云歌单已关联其他本机歌单" }
        }
    }
    execSQL("UPDATE playlists SET owner=?,remote=?,link=?,pending=? WHERE id=?",
        arrayOf(owner,remote,link?.encodeLink(),pending,id))
}

internal fun SQLiteDatabase.memberIds(id: String): List<String> =
    rawQuery("SELECT rid FROM entries WHERE list=? ORDER BY position",arrayOf(id)).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

internal fun SQLiteDatabase.appendMembers(id: String, ids: List<String>): Boolean {
    if (ids.isEmpty()) return false
    var changed = false
    compileStatement("""INSERT OR IGNORE INTO entries(list,rid,position)
        VALUES(?1,?2, (SELECT COALESCE(MAX(position),-1)+1 FROM entries WHERE list=?1))""").use { sql ->
        sql.bindString(1,id)
        for (rid in ids) {
            sql.bindString(2,rid)
            if (sql.executeInsert() != -1L) changed = true
        }
    }
    if (changed) bumpRevision(id)
    return changed
}

internal fun SQLiteDatabase.bumpRevision(id: String) {
    if (id.isNotEmpty()) execSQL("UPDATE playlists SET revision=revision+1 WHERE id=?",arrayOf(id))
}

/** The optional v2 extension contains just portable local IDs, never a remote target or task.
 * A different snapshot is kept separate: restoring a backup must not mutate an active exchange. */
internal fun SQLiteDatabase.restorePlaylist(name: String, savedId: String?, songs: List<String>) {
    if (name.isEmpty()) {
        appendMembers("", songs)
        return
    }
    require(name == name.trim() && name.length in 1..120) { "歌单名称无效" }
    if (savedId != null) {
        require(runCatching { UUID.fromString(savedId).toString() }.getOrNull() == savedId) { "歌单标识无效" }
        if (readPlaylist(savedId) != null && memberIds(savedId) == songs) return
    }
    val sameId = savedId != null && readPlaylist(savedId) != null
    var candidate = name
    var serial = 0
    while (true) {
        val current = playlistId(candidate)
        if (current == null && (!sameId || serial > 0)) break
        if (current != null && memberIds(current) == songs && (serial > 0 || savedId == null)) return
        serial++
        val suffix = if (serial == 1) "（恢复）" else "（恢复 $serial）"
        candidate = name.take(120 - suffix.length).dropLastWhile { it.isHighSurrogate() } + suffix
    }
    val id = if (savedId != null && !sameId) insertPlaylist(candidate, savedId) else insertPlaylist(candidate)
    appendMembers(id,songs)
}
