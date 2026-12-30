package com.zgl.tunenest

/** Recording identity is independent of the currently selected physical file. Durations are milliseconds. */
data class Song(
    val id: String, val title: String, val artist: String = "", val album: String = "",
    val duration: Long = 0L, val cover: String = "", val uri: String = "", val lyrics: String = "",
    val source: String = "local", val quality: String = "", val sourceId: String = "",
    val available: Boolean = true, val size: Long = 0L, val year: String = "", val track: Int = 0
) { val offline: Boolean get() = available && uri.isNotBlank() }

data class Hit(val id: String, val title: String, val subtitle: String = "", val cover: String = "", val type: String = "歌曲", val song: Song? = null, val musicCount: Int = -1)
data class Stream(
    val url: String, val ext: String = "mp3", val quality: String = "", val size: Long = 0L,
    val headers: Map<String,String> = emptyMap(), val checksum: AudioChecksum? = null
)

/** File identity supplied by the source over HTTPS, never evidence of permission to download. */
class AudioChecksum private constructor(val algorithm: String, val hex: String) {
    companion object {
        fun fromSource(sha256: String, md5: String): AudioChecksum? {
            val value = sha256.ifBlank { md5 }.lowercase(java.util.Locale.ROOT)
            val strong = sha256.isNotBlank()
            if (value.length != (if (strong) 64 else 32) || value.any { it !in "0123456789abcdef" } ||
                value.all { it == '0' }) return null
            // Some providers publish only MD5 for accidental file corruption detection.
            return AudioChecksum(if (strong) "SHA-256" else "MD5", value)
        }
    }
}
/** Device-local exchange state. Never exported as part of a portable music manifest. */
data class PlaylistLink(
    val owner: String, val remoteId: String, val title: String,
    val localBase: List<String>, val remoteBase: List<String>, val writable: Boolean = false
)
data class PlaylistInfo(
    val id: String, val revision: Long, val link: PlaylistLink? = null, val pending: String? = null
)
data class Shelf(
    val songs: List<Song> = emptyList(), val likes: List<Song> = emptyList(),
    val playlists: Map<String,List<Song>> = emptyMap(), val playlistInfo: Map<String,PlaylistInfo> = emptyMap()
)
data class Transfer(val id: String, val song: Song, val status: String, val percent: Int = 0, val error: String = "")
