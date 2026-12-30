package com.zgl.tunenest

enum class AudioQuality(val label: String, val bitrate: Int) {
    BEST("最高可用 · 无损优先", 999000),
    HIGH("高品质 · 320 kbps", 320000),
    STANDARD("标准 · 128 kbps", 128000);

    companion object {
        fun saved(prefs: android.content.SharedPreferences, key: String): AudioQuality {
            val name = prefs.getString(key, null)
            return entries.firstOrNull { it.name == name } ?: BEST
        }
    }
}

// Public UI contract, delegated to the Android ViewModel.
data class ImportReview(val song: Song, val name: String, val duration: Long, val respond: (Boolean) -> Unit)

interface NestModel {
    val importReview: ImportReview?
    val shelf: Shelf
    val root: String
    val authorized: Boolean
    val scanning: Boolean
    val recent: List<Song>
    val current: Song?
    val playing: Boolean
    val playbackError: String?
    val playbackNotice: String?
    fun dismissPlaybackNotice()
    val position: Long
    val duration: Long
    val queue: List<Song>
    val searchBiliFirst: Boolean
    val canSearchMore: Boolean
    fun saveSearchSource(bili: Boolean)
    fun biliSessionChanged()
    suspend fun catalogueMatches(hit: Hit, query: String, qq: Boolean): List<Song>
    fun linkedSong(hit: Hit): Song?
    fun linkSong(hit: Hit, song: Song?)
    val hits: List<Hit>
    val results: List<Song>
    val searching: Boolean
    val searchError: String
    val downloads: List<Transfer> // 等待中、下载中、已暂停、失败、已完成
    val candidates: List<Hit>
    val original: Song?
    val versions: List<Song>
    val cloud: CloudPlaylists
    val accountName: String?
    val loggedIn: Boolean get() = accountName != null
    suspend fun loginCookie(value:String)
    val playbackQuality: AudioQuality
    val downloadQuality: AudioQuality
    fun choosePlaybackQuality(quality: AudioQuality)
    fun chooseDownloadQuality(quality: AudioQuality)
    val autoSave: Boolean
    val mode: String // 列表循环、随机播放、单曲循环
    fun chooseFolder()
    fun scan()
    fun play(song: Song, list: List<Song> = listOf(song))
    fun pauseResume()
    fun next()
    fun previous()
    fun seek(ms: Long)
    fun changeMode()
    fun like(song: Song)
    fun createPlaylist(name: String, songs: List<Song> = emptyList())
    fun renamePlaylist(name: String, newName: String)
    fun reorderPlaylist(name: String, ids: List<String>)
    fun unlinkPlaylist(name: String)
    fun fillPlaylist(name: String)
    fun deletePlaylist(name: String)
    fun add(name: String, song: Song)
    fun remove(name: String, song: Song)
    fun search(query: String, type: String, more: Boolean = false) // 歌曲、歌手、专辑、歌单
    fun details(hit: Hit)
    fun closeDetails()
    fun download(song: Song)
    val imports: AudioImports
    fun attachAudio(song: Song, video: Hit? = null, preview: Boolean = false)
    fun fillMissing()
    fun transfer(task: Transfer, action: String) // 暂停、继续、重试、取消、删除记录
    fun fallback(song: Song)
    fun pick(hit: Hit?) // null关闭，非空打开官方页面
    fun showVersions(song: Song?) // null关闭
    fun prefer(song: Song)
    suspend fun detectVersions(): List<VersionGroup>
    val cleaning: Boolean
    val cleaned: CleanupResult?
    fun cleanVersions(choices: List<CleanupChoice>)
    fun dismissCleanup()
    fun login()
    fun logout()
    fun enableAutoSave(enabled: Boolean)
    fun exportLibrary()
    fun importLibrary()
    fun importUrl(url: String, title: String, artist: String)
    fun clearCache()
}

