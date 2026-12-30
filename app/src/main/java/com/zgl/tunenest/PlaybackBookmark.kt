package com.zgl.tunenest

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** The service owns the bookmark even if the activity is gone. No audio URL or credentials. */
internal class PlaybackBookmark(private val app: NestApplication, private val player: Player) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val entries by lazy { app.getSharedPreferences("queue.v1", Context.MODE_PRIVATE) }
    private val cursor by lazy { app.getSharedPreferences("cursor.v1", Context.MODE_PRIVATE) }
    private var generation: String? = null
    private var closed = false
    private val tick = object : Runnable {
        override fun run() {
            if (player.isPlaying) {
                checkpoint()
                main.postDelayed(this, 10_000)
            }
        }
    }

    fun attach() {
        player.addListener(this)
        writes.launch {
            val saved = runCatching { read() }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                if (closed || generation != null || player.mediaItemCount != 0 || player.playWhenReady) return@withContext
                // Leave the player idle: only an explicit Play should prepare audio.
                player.setMediaItems(saved.songs.map(app::item), saved.index, saved.position)
            }
        }
    }

    private data class Resume(val songs: List<Song>, val index: Int, val position: Long)
    private fun read(): Resume? {
        val key = entries.getString("key", null) ?: return null
        if (key != cursor.getString("key", null)) return null
        val rows = JSONArray(entries.getString("items", "[]"))
        val index = cursor.getInt("index", -1)
        if (index !in 0 until rows.length()) return null
        val root = Uri.parse(app.prefs.getString("root", "").orEmpty())
        val disk = MusicDocuments(app)
        val local by lazy {
            if (app.contentResolver.persistedUriPermissions.any { it.uri == root && it.isReadPermission })
                app.library.playbackFiles() else emptyMap()
        }
        val songs = mutableListOf<Song>()
        var start = -1
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val uri = row.optString("uri")
            val song = if (uri.isNotEmpty()) {
                local[uri]?.takeIf { disk.belongsTo(root, uri) }?.copy(id = row.getString("id"),
                    source = row.getString("source"), sourceId = row.getString("sourceId"))
            } else row.decode().takeIf { it.source == "netease" && it.sourceId.isNotBlank() }
            if (i == index) {
                if (song == null || (song.offline && !disk.readable(song.uri))) return null
                start = songs.size
            }
            if (song != null) songs.add(song)
        }
        val position = cursor.getLong("ms", 0).coerceAtLeast(0)
        val duration = songs[start].duration
        return Resume(songs, start, if (duration > 0 && position >= duration) 0 else position)
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
        val songs = (0 until player.mediaItemCount).map { app.tracks[player.getMediaItemAt(it).mediaId] }
        val key = if (songs.isEmpty()) null else java.util.UUID.randomUUID().toString()
        generation = key
        writes.launch {
            if (key == null || songs.any { it == null }) {
                entries.edit().clear().apply()
                return@launch
            }
            val rows = JSONArray()
            songs.filterNotNull().forEach { song ->
                rows.put(if (song.offline) JSONObject().put("id", song.id).put("uri", song.uri)
                    .put("source", song.source).put("sourceId", song.sourceId)
                else song.copy(lyrics = "").encode())
            }
            entries.edit().putString("key", key).putString("items", rows.toString()).apply()
        }
        checkpoint()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
            main.removeCallbacks(tick)
            if (player.isPlaying) main.postDelayed(tick, 10_000)
        }
        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_MEDIA_ITEM_TRANSITION)) checkpoint()
    }

    private fun checkpoint() {
        val key = generation ?: return
        val index = player.currentMediaItemIndex
        val ms = player.currentPosition
        writes.launch { cursor.edit().putString("key", key).putInt("index", index).putLong("ms", ms).apply() }
    }

    fun detach() {
        closed = true
        main.removeCallbacks(tick)
        player.removeListener(this)
        checkpoint()
    }

    companion object {
        // Serialize the old service's final checkpoint and the next service's restore.
        private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }
}
