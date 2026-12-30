package com.zgl.tunenest.qa

import android.os.Bundle
import com.zgl.tunenest.*
import org.json.JSONArray
import org.json.JSONObject

internal fun playlistChecks(app: NestApplication, out: Bundle) {
    val name = "TN-QA-交换"
    val songs = (1..109).map { Song("netease:$it", "曲目$it", source = "netease", sourceId = "$it") }
    val rows = songs + Song("local:qa", "同名本地录音")
    val db = app.library
    check(name !in db.shelf().playlists)
    try {
        db.createPlaylist(name, rows.take(60))
        db.createPlaylist(name, rows)
        fun checkLocal() = check(Library(app).shelf().playlists[name]?.map { it.id } == rows.map { it.id })
        checkLocal()
        out.putBoolean("localMergeAndReopen", true)
        var owner = "25"
        var created = 0
        var privateList = true
        val remote = linkedSetOf<String>()
        var interrupt = true
        var title = name
        var afterBatch: () -> Unit = {}
        var loseCreation = false
        var createdId: String? = null
        var creating = false
        val gateway = PlaylistExchange({
            Catalogue(owner, if (created == 0) emptyList() else listOf(
                CloudPlaylist("23", title, "", true, false, "", remote.size, privateList)))
        }) { path, fields ->
            val answer = JSONObject().put("code",200)
            when (path) {
                "api/playlist/create" -> {
                    check(fields["privacy"] == "10" && fields["name"] == name)
                    check(creating)
                    created++
                    if (loseCreation) throw java.io.IOException()
                    answer.put("id", 23)
                }
                "api/v6/playlist/detail" -> {
                    check(fields["id"] == "23")
                    val ids = JSONArray()
                    remote.forEach { ids.put(JSONObject().put("id", it.toLong())) }
                    answer.put("playlist", JSONObject().put("userId",25).put("id",23).put("name",title)
                        .put("privacy",if (privateList) 10 else 0).put("trackIds",ids).put("trackCount",ids.length()))
                }
                "api/playlist/manipulate/tracks" -> {
                    check(fields["pid"] == "23" && fields["op"] == "add")
                    val ids = JSONArray(fields.getValue("trackIds"))
                    check(ids.length() in 1..50)
                    for (i in 0 until ids.length()) check(remote.add(ids.getString(i)))
                    check(createdId == "23")
                    afterBatch()
                    if (interrupt) throw java.io.IOException()
                    answer
                }
                else -> error("unexpected route")
            }
        }
        val plan = gateway.preview(name, rows)
        check(plan.pending.size == 109 && plan.skipped.single() == rows.last() && created == 0)
        owner = "26"
        check(runCatching { gateway.upload(plan) { true } }.isFailure && created == 0)
        owner = "25"
        val failure = runCatching {
            gateway.upload(plan, onCreating = { creating = true }, onCreated = { createdId = it }) { true }
        }.exceptionOrNull()
        check(failure is java.io.IOException && createdId == "23")
        checkLocal()
        check(remote.size == 50)
        interrupt = false
        // Never use the same title as proof of identity, even after a partial write.
        check(runCatching { gateway.preview(name, rows) }.isFailure)
        val again = gateway.preview(name, rows, targetId = createdId)
        check(again.pending.size == 59 && again.existing == 50)
        check(gateway.upload(again) { true } == "23")
        check(remote.toList() == songs.map { it.sourceId } && created == 1)
        val unchanged = gateway.preview(name, rows, targetId = "23")
        check(unchanged.pending.isEmpty() && unchanged.incoming.isEmpty())
        check(gateway.upload(unchanged) { true } == "23")
        out.putBoolean("resumeAndDedup", true)
        privateList = false
        check(runCatching { gateway.preview(name, rows, targetId = "23") }.isFailure)
        check(gateway.preview(name, listOf(rows.last())).pending.isEmpty())
        privateList = true
        val link = PlaylistLink(owner, "23", name, listOf("1", "2"), listOf("1", "2"), writable = true)
        check(runCatching { gateway.preview(name, rows, link.copy(owner = "26")) }.isFailure)
        check(runCatching { gateway.preview(name, rows, link.copy(writable = false)) }.isFailure)
        check(runCatching { gateway.preview(name, rows, link.copy(remoteId = "24")) }.isFailure)
        out.putBoolean("ownerPrivacyAndLocalOnly", true)

        remote.clear()
        remote.addAll(listOf("1", "4"))
        title = "改名后的目标"
        // Phone removed 1, cloud removed 2. Neither may be restored by ordinary exchange.
        val delta = gateway.preview(name, listOf(songs[1], songs[2]), link)
        check(delta.title == title && delta.pending == listOf("3") && delta.incoming == listOf("4"))
        check(delta.existing == 0 && delta.localIds == listOf("2", "3") && delta.remoteIds == listOf("1", "4"))
        check(gateway.upload(delta) { true } == "23" && remote.toList() == listOf("1", "4", "3"))
        val pull = gateway.preview(name, emptyList(), targetId = "23")
        check(pull.pending.isEmpty() && pull.incoming == remote.toList())
        out.putBoolean("deltaAndRename", true)

        remote.clear()
        remote.add("1")
        val stale = gateway.preview(name, songs.take(2), targetId = "23")
        remote.clear()
        check(runCatching { gateway.upload(stale) { true } }.isFailure && remote.isEmpty())
        remote.add("1")
        afterBatch = { remote.remove("1") }
        check(runCatching { gateway.upload(stale) { true } }.isFailure && remote == setOf("2"))
        remote.clear()
        val many = gateway.preview(name, rows, targetId = "23")
        afterBatch = { privateList = false }
        check(runCatching { gateway.upload(many) { true } }.isFailure && remote.size == 50)
        privateList = true
        afterBatch = {}
        out.putBoolean("concurrentRemovalAndPrivacy", true)

        created = 0
        title = name
        remote.clear()
        creating = false
        createdId = null
        loseCreation = true
        val lost = runCatching {
            gateway.upload(plan, onCreating = { creating = true }, onCreated = { createdId = it }) { true }
        }.exceptionOrNull()
        check(lost is java.io.IOException && creating && createdId == null && created == 1)
        check(runCatching { gateway.upload(plan) { true } }.isFailure && created == 1 && remote.isEmpty())
        out.putBoolean("uncertainCreate", true)
        playlistDetailChecks()
        out.putBoolean("orderedMissingMetadata", true)
    } finally { db.deletePlaylist(name) }
}

private fun playlistDetailChecks() {
    val ids = JSONArray().put(JSONObject().put("id", 2)).put(JSONObject().put("id", 1))
    val detail = JSONObject().put("trackCount", 1).put("trackIds", ids)
        .put("tracks", JSONArray().put(JSONObject().put("id", 1).put("name", "一")))
    val result = detail.playlistSongs { missing ->
        require(missing == listOf("2"))
        emptyMap()
    }
    check(result.map { it.id } == listOf("netease:2", "netease:1"))
    check(result.first().title == "资料暂缺" && !result.first().available && result.last().title == "一")
    check(detail.playlistSongs { error("metadata unavailable") } == result)
    check(runCatching { detail.put("trackCount", 3).playlistIds() }.isFailure)
    detail.put("trackCount", 2)
    ids.put(0, JSONObject().put("id", 1))
    check(runCatching { detail.playlistIds() }.isFailure)
    ids.put(0, JSONObject())
    check(runCatching { detail.playlistIds() }.isFailure)
    check(runCatching { detail.remove("trackIds"); detail.playlistIds() }.isFailure)
    check(JSONObject().put("trackCount", 0).playlistIds().isEmpty())
}
