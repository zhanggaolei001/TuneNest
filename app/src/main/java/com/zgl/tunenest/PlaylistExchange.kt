package com.zgl.tunenest

import org.json.JSONArray
import org.json.JSONObject

internal data class Catalogue(val owner: String, val lists: List<CloudPlaylist>)
internal data class UploadPlan(
    val owner: String, val title: String, val target: String?,
    val pending: List<String>, val existing: Int, val skipped: List<Song>,
    val incoming: List<String> = emptyList(), val localIds: List<String> = emptyList(),
    val remoteIds: List<String> = emptyList()
)

// One verified session for the whole transaction. No credentials in the plan or the library.
internal class PlaylistExchange(
    private val catalogue: () -> Catalogue,
    private val call: (String, Map<String, String>) -> JSONObject
) {
    private fun Catalogue.privateList(id: String): CloudPlaylist {
        val list = lists.singleOrNull { it.id == id }
        check(list != null && list.mine && !list.liked && list.privateOwned) {
            "目标已不在你的私密歌单中，请重新选择"
        }
        return list
    }

    // A lost create response must never turn a same-name result into implicit write permission.
    private fun Catalogue.checkNewName(title: String) {
        check(lists.none { it.mine && it.title == title }) {
            "网易云已有同名歌单，请选择已有私密歌单或换个名称"
        }
    }

    private fun read(owner: String, id: String, title: String): List<String> {
        val list = call("api/v6/playlist/detail", mapOf("id" to id, "n" to "500")).optJSONObject("playlist")
        check(list != null && list.optString("id") == id && list.optString("userId") == owner &&
            list.optString("name") == title && list.optInt("privacy", -1) == 10 && list.optInt("specialType") != 5) {
            "无法确认是你的私密歌单，请刷新后重试"
        }
        return list.playlistIds()
    }

    fun preview(title: String, songs: List<Song>, link: PlaylistLink? = null, targetId: String? = null): UploadPlan {
        val target = link?.remoteId ?: targetId
        if (target == null && songs.none { it.exchangeable() }) return UploadPlan("", title, null, emptyList(), 0, songs)
        val account = catalogue()
        if (link != null) {
            check(link.writable && link.owner == account.owner && (targetId == null || targetId == link.remoteId)) {
                "关联账号或歌单已变更，请重新核对"
            }
        }
        val name = if (target == null) {
            require(title.isNotBlank()) { "请填写歌单名称" }
            account.checkNewName(title)
            title
        } else account.privateList(target).title
        val remote = target?.let { read(account.owner, it, name) }.orEmpty()
        return planChanges(account.owner, name, target, songs, remote, link)
    }

    fun upload(plan: UploadPlan, onCreating: () -> Unit = {}, onCreated: (String) -> Unit = {},
               active: () -> Boolean): String {
        require(plan.target != null || plan.pending.isNotEmpty()) { "没有可保存到网易云的歌曲" }
        fun checkActive() = check(active()) { "上传已停止" }
        checkActive()
        val now = catalogue()
        check(now.owner == plan.owner) { "账号已变化，请重新核对" }
        val id = if (plan.target != null) {
            check(now.privateList(plan.target).title == plan.title) { "歌单名称已变化，请重新核对" }
            plan.target
        } else {
            now.checkNewName(plan.title)
            checkActive()
            onCreating()
            checkActive()
            val reply = call("api/playlist/create", mapOf("name" to plan.title, "privacy" to "10", "type" to "NORMAL"))
            val created = (reply.optJSONObject("playlist") ?: reply).optString("id")
            check((created.toLongOrNull() ?: 0) > 0) { "未确认创建结果，请刷新网易云歌单" }
            created.also(onCreated)
        }
        val expected = plan.remoteIds.toHashSet()
        val remaining = plan.pending.toCollection(linkedSetOf())
        var awaitingReadback = false
        while (true) {
            checkActive()
            var present = read(plan.owner, id, plan.title).toHashSet()
            if (awaitingReadback && !present.containsAll(expected)) {
                // The write can become visible a little later. Retry only the read, never the POST.
                checkActive()
                Thread.sleep(300)
                checkActive()
                present = read(plan.owner, id, plan.title).toHashSet()
            }
            check(present.containsAll(expected)) { "网易云歌单已变化或写入尚未确认，请重新核对" }
            // Concurrent additions are allowed. Never send a song twice or restore a concurrent deletion.
            for (song in remaining) if (song in present) expected.add(song)
            remaining.removeAll(present)
            if (remaining.isEmpty()) {
                checkActive()
                return id
            }
            val batch = remaining.take(50)
            checkActive()
            call("api/playlist/manipulate/tracks", mapOf("op" to "add", "pid" to id,
                "trackIds" to JSONArray(batch).toString(), "imme" to "true"))
            awaitingReadback = true
            expected.addAll(batch)
            remaining.removeAll(batch.toSet())
        }
    }
}

internal fun Song.exchangeable() = source == "netease" && sourceId.toLongOrNull()?.takeIf { it > 0 }?.toString() == sourceId && id == "netease:$sourceId"

internal fun planChanges(owner: String, name: String, target: String?, songs: List<Song>,
                         remote: List<String>, link: PlaylistLink?): UploadPlan {
        val (known, skipped) = songs.partition { it.exchangeable() }
        val ids = known.map { it.sourceId }.distinct()
        val localSet = ids.toHashSet()
        val remoteSet = remote.toHashSet()
        // A song still present on the other side is not a new addition after a local removal.
        val localBase = link?.localBase.orEmpty().toHashSet()
        val remoteBase = link?.remoteBase.orEmpty().toHashSet()
        val pending = ids.filter { it !in localBase && it !in remoteSet }
        val incoming = remote.filter { it !in remoteBase && it !in localSet }
        return UploadPlan(owner, name, target, pending, ids.count(remoteSet::contains), skipped,
            incoming, ids, remote)
    }
