package com.zgl.tunenest

import androidx.compose.runtime.*
import kotlinx.coroutines.*

data class CloudPlaylist(
    val id: String, val title: String, val cover: String, val mine: Boolean, val liked: Boolean,
    val creator: String, val count: Int, val privateOwned: Boolean = false
)

/** Session-only data. A cloud list never becomes a writable local playlist by opening it. */
class CloudPlaylists(private val scope: CoroutineScope, private val source: Sources, private val library: Library,
                     private val note: (String) -> Unit, private val refreshShelf: suspend () -> Unit) {
    var lists by mutableStateOf<List<CloudPlaylist>?>(null); private set
    var owner by mutableStateOf<String?>(null); private set
    var selected by mutableStateOf<CloudPlaylist?>(null); private set
    var songs by mutableStateOf<List<Song>?>(null); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf(""); private set
    private var task: Job? = null

    private val sync = PlaylistSync(library, source::exchange, source::myCatalogue) {
        source.details(Hit(it.id, it.title, type = "歌单"))
    }
    private val sending = mutableStateMapOf<String, Pair<String, Job>>()
    val uploading get() = sending.isNotEmpty()
    fun isSending(name: String) = sending.values.any { it.first == name }
    fun isSendingId(id: String) = id in sending
    fun stop(id: String) { sending.remove(id)?.second?.cancel() }

    private fun change(action: () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                refreshShelf()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { note(e.safeText()) }
        }
    }

    fun discard(info: PlaylistInfo) {
        stop(info.id)
        change {
            val latest = library.playlistInfo(info.id) ?: return@change
            library.updatePlaylist(latest, latest.link, null)
        }
    }

    fun save(name: String, detail: CloudPlaylist, rows: List<Song>) {
        val account = owner ?: return note("请刷新网易云歌单")
        val ids = rows.map { it.sourceId }
        change {
            library.saveCloudPlaylist(name, rows, PlaylistLink(account, detail.id, detail.title, ids, ids))
        }
        closeDetail()
    }

    internal suspend fun catalogue() = withContext(Dispatchers.IO) { source.myCatalogue() }
    internal suspend fun preview(info: PlaylistInfo, rows: List<Song>, title: String, target: String?, direction: Direction, account: Catalogue) =
        withContext(Dispatchers.IO) { sync.review(info, rows, title, target, direction, account) }

    internal fun upload(name: String, review: PlaylistReview) {
        val id = review.info.id
        if (isSendingId(id)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withContext(Dispatchers.IO) { sync.apply(review) { isActive } }
                note("已更新 · 手机新增 ${review.incoming.size} 首，网易云新增 ${review.outgoing.size} 首")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive) note("本机歌单已保留。${e.safeText()}") }
            finally {
                val current = coroutineContext[Job]
                try { withContext(NonCancellable) { refreshShelf() } }
                finally {
                    if (sending[id]?.second === current) {
                        sending.remove(id)
                        if (selected == null) { task?.cancel(); loading = false; lists = null }
                    }
                }
            }
        }
        sending[id] = name to job
        job.start()
    }

    fun clear() {
        sending.values.toList().forEach { it.second.cancel() }
        sending.clear()
        owner = null
        closeDetail()
        lists = null
    }

    fun closeDetail() {
        task?.cancel()
        selected = null
        songs = null
        loading = false
        error = ""
    }

    fun open(list: CloudPlaylist) {
        selected = list
        songs = null
        refresh()
    }

    fun refresh() {
        task?.cancel()
        error = ""
        loading = true
        val list = selected
        task = scope.launch {
            try {
                if (list == null) {
                    val account = catalogue()
                    owner = account.owner
                    lists = account.lists
                } else {
                    val tracks = withContext(Dispatchers.IO) {
                        source.details(Hit(list.id, list.title, type = "歌单"))
                    }
                    songs = tracks
                    // The summary count can omit personal cloud tracks. Use the actual detail count.
                    lists = lists?.map { if (it.id == list.id) it.copy(count = tracks.size) else it }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (isActive) error = e.safeText() }
            finally { if (isActive) loading = false }
        }
    }
}
