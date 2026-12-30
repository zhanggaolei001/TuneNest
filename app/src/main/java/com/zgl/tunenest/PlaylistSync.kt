package com.zgl.tunenest

import org.json.JSONObject
import org.json.JSONArray

/** Only a recovery hint. It cannot be replayed without a fresh preview and confirmation. */
internal data class PlaylistAttempt(val owner: String, val title: String, val creating: Boolean,
    val direction: Direction = Direction.CLOUD, val target: String? = null, val common: List<String> = emptyList()) {
    fun encode() = JSONObject().put("owner", owner).put("title", title).put("creating", creating)
        .put("direction", direction.name).put("target", target).put("common", JSONArray(common)).toString()
    companion object {
        fun read(info: PlaylistInfo) = info.pending?.let(::decode)
        fun decode(json: String): PlaylistAttempt {
            val data = JSONObject(json)
            val common = data.getJSONArray("common")
            return PlaylistAttempt(data.getString("owner"), data.getString("title"), data.getBoolean("creating"),
                Direction.valueOf(data.getString("direction")), data.optString("target").ifBlank { null },
                List(common.length()) { common.getString(it) })
        }
    }
}

internal enum class Direction(val label: String, val send: Boolean, val receive: Boolean) {
    PHONE("只补到手机", false, true), CLOUD("只补到网易云", true, false), BOTH("双向补充", true, true)
}

internal data class PlaylistReview(val info: PlaylistInfo, val plan: UploadPlan, val remote: List<Song>,
                                   val direction: Direction, val canSend: Boolean) {
    val incoming = if (direction.receive) plan.incoming else emptyList()
    val outgoing = if (direction.send) plan.pending else emptyList()
    // Older one-sided members are hidden from the default additions, but can be restored explicitly.
    fun removed(fromPhone: Boolean): List<String> {
        val origin = if (fromPhone) plan.remoteIds else plan.localIds
        val excluded = if (fromPhone) plan.localIds + plan.incoming else plan.remoteIds + plan.pending
        return origin - excluded.toHashSet()
    }

    fun select(mode: Direction, restore: Set<String>): PlaylistReview {
        require(!mode.send || canSend)
        if (restore.isEmpty()) return copy(direction = mode)
        fun selected(fromPhone: Boolean): List<String> {
            val source = if (fromPhone) plan.remoteIds else plan.localIds
            val normal = if (fromPhone) plan.incoming else plan.pending
            val chosen = normal.toHashSet().apply { addAll(removed(fromPhone).filter(restore::contains)) }
            return source.filter(chosen::contains)
        }
        return copy(direction = mode, plan = plan.copy(incoming = selected(true), pending = selected(false)))
    }

    val canApply = outgoing.isNotEmpty() || incoming.isNotEmpty() || plan.existing > 0 || info.link != null
}

/** A single reviewed snapshot. Only confirmed common members advance the opposite baseline. */
internal class PlaylistSync(private val db: Library, private val exchange: () -> PlaylistExchange,
                            private val catalogue: () -> Catalogue, private val details: (CloudPlaylist) -> List<Song>) {
    fun review(info: PlaylistInfo, songs: List<Song>, title: String, target: String?, direction: Direction,
               account: Catalogue = catalogue()): PlaylistReview {
        val attempt = PlaylistAttempt.read(info)
        val link = info.link
        check((link == null || link.owner == account.owner && link.remoteId == target) &&
            (attempt == null || attempt.owner == account.owner)) { "请切换回原网易云账号后再更新" }
        check(attempt?.target == null || attempt.target == target) { "请先取消上次更新再更换目标" }
        check(attempt?.creating != true || target != null) { "请先选择已创建的私密歌单" }
        val list = target?.let { id -> account.lists.singleOrNull { it.id == id } ?: error("找不到原歌单，请刷新后重试") }
        val canSend = list == null || list.mine && list.privateOwned && !list.liked
        check(canSend || link != null && !direction.send) { "这张歌单只能补到手机" }
        if (list == null) {
            check(direction == Direction.CLOUD && title.isNotBlank()) { "请填写歌单名称" }
            check(account.lists.none { it.mine && it.title == title }) { "已有同名歌单，请选择已有私密歌单或换个名称" }
        }
        val remote = list?.let(details).orEmpty()
        val baseline = if (attempt?.target != null) PlaylistLink(account.owner, attempt.target, attempt.title,
            link?.localBase.orEmpty() + attempt.common, link?.remoteBase.orEmpty() + attempt.common) else link
        val plan = planChanges(account.owner, list?.title ?: title, target, songs, remote.map { it.sourceId }, baseline)
        return PlaylistReview(info, plan, remote, direction, canSend)
    }

    fun apply(review: PlaylistReview, active: () -> Boolean) {
        val (info, plan, remote, direction, canSend) = review
        check(review.canApply && (!direction.send || canSend)) { "没有可以保存的歌曲" }
        val localIds = plan.localIds.toHashSet()
        val remoteIds = plan.remoteIds.toHashSet()
        val common = localIds.intersect(remoteIds)
        val previous = PlaylistAttempt.read(info)?.common.orEmpty()
        val old = info.link
        // Preserve knowledge of unchanged members on retry, including items removed on the other side.
        val localBase = (old?.localBase.orEmpty() + previous).filter { it in localIds } + common
        val remoteBase = (old?.remoteBase.orEmpty() + previous).filter { it in remoteIds } + common
        fun link(id: String) = PlaylistLink(plan.owner, id, plan.title, localBase.distinct(), remoteBase.distinct(),
            direction.send || old?.writable == true && canSend)
        var current = info
        fun valid() = active() && db.playlistInfo(info.id) == current
        check(valid()) { "歌单已变更，请重新核对" }
        val id = if (direction.send) {
            val attempt = PlaylistAttempt(plan.owner, plan.title, false, direction, plan.target, (previous + common).distinct())
            current = db.updatePlaylist(info, old, attempt.encode())
            exchange().upload(plan, onCreating = {
                current = db.updatePlaylist(current, null, attempt.copy(creating = true).encode())
            }, onCreated = { created ->
                current = db.updatePlaylist(current, null, attempt.copy(target = created).encode())
            }, active = ::valid)
        } else {
            val account = catalogue()
            val list = account.lists.singleOrNull { it.id == plan.target && it.title == plan.title }
            check(account.owner == plan.owner && list != null && details(list).map { it.sourceId } == plan.remoteIds) {
                "账号或歌单有变化，请重新核对"
            }
            list.id
        }
        check(valid()) { "本机歌单有变化，请重新核对" }
        val additions = review.incoming.toHashSet()
        val updated = link(id).copy(
            localBase = ((if (direction.send) plan.localIds else localBase) + review.incoming).distinct(),
            remoteBase = ((if (direction.receive) plan.remoteIds else remoteBase) + review.outgoing).distinct())
        db.updatePlaylist(current, updated, null, remote.filter { it.sourceId in additions || it.sourceId in localIds })
    }
}
