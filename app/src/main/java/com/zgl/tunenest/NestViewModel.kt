package com.zgl.tunenest

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.*
import androidx.media3.session.*
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NestViewModel(application:Application) : AndroidViewModel(application), NestModel {
    private val app = application as NestApplication
    private val lib = app.library
    private val src = app.sources
    override val cloud = CloudPlaylists(viewModelScope, src, lib, ::note, ::refresh)
    private val prefs = app.prefs
    private val gson = Gson()
    private val edits = Mutex()
    var request: ((String)->Unit)? = null
    override var shelf by mutableStateOf(Shelf()); private set
    override var root by mutableStateOf(prefs.getString("root",null).orEmpty()); private set
    override var authorized by mutableStateOf(false); private set
    override var scanning by mutableStateOf(false); private set
    override var recent by mutableStateOf(emptyList<Song>()); private set
    override var current by mutableStateOf<Song?>(null); private set
    override var playbackError by mutableStateOf<String?>(null); private set
    override var playbackNotice by mutableStateOf<String?>(null); private set
    override fun dismissPlaybackNotice() { playbackNotice = null }
    override var playing by mutableStateOf(false); private set
    override var position by mutableLongStateOf(0L); private set
    override var duration by mutableLongStateOf(0L); private set
    override var queue by mutableStateOf(emptyList<Song>()); private set
    override val searchBiliFirst get() = prefs.getBoolean("biliFirst", false)
    override var canSearchMore by mutableStateOf(false); private set
    override fun saveSearchSource(bili: Boolean) { prefs.edit().putBoolean("biliFirst",bili).apply() }
    private val qqCatalogue by lazy { QqCatalogue() }
    // Only a confirmed BV → library recording ID persists; video titles and uploader names stay out of tags.
    private val links = app.getSharedPreferences("biliCatalogue", 0)
    private val catalogueLinks = mutableStateMapOf<String, String>().apply {
        links.all.forEach { (bv, id) -> if (id is String) put(bv, id) }
    }
    override fun linkedSong(hit: Hit): Song? {
        val id = catalogueLinks[hit.id] ?: return null
        return local[id]
    }
    override fun linkSong(hit: Hit, song: Song?) {
        if (hit.type != "B站" || !hit.id.matches(Regex("BV[A-Za-z0-9]{10}"))) return
        if (song == null) {
            catalogueLinks.remove(hit.id)
            links.edit().remove(hit.id).apply()
        } else if (song.offline && local[song.id]?.uri == song.uri) {
            catalogueLinks[hit.id] = song.id
            links.edit().putString(hit.id, song.id).apply()
        }
    }
    override suspend fun catalogueMatches(hit: Hit, query: String, qq: Boolean): List<Song> {
        val matches = io {
            val songs = if (qq) qqCatalogue.search(query) else src.search(query,"歌曲",0).mapNotNull { it.song }
            biliMatches(hit,query,songs)
        }
        return matches.map { local[it.id] ?: it }
    }
    override var hits by mutableStateOf(emptyList<Hit>()); private set
    override var results by mutableStateOf(emptyList<Song>()); private set
    override var searching by mutableStateOf(false); private set
    override var searchError by mutableStateOf(""); private set
    override var downloads by mutableStateOf(emptyList<Transfer>()); private set
    override var candidates by mutableStateOf(emptyList<Hit>()); private set
    override var original by mutableStateOf<Song?>(null); private set
    override var versions by mutableStateOf(emptyList<Song>()); private set
    override var accountName by mutableStateOf<String?>(null); private set
    override var playbackQuality by mutableStateOf(AudioQuality.saved(prefs, "playbackQuality")); private set
    override var downloadQuality by mutableStateOf(AudioQuality.saved(prefs, "downloadQuality")); private set
    override var autoSave by mutableStateOf(prefs.getBoolean("autoSave",false)); private set
    override var mode by mutableStateOf(prefs.getString("mode",null) ?: "列表循环"); private set
    private val future = MediaController.Builder(app, SessionToken(app,ComponentName(app,ListeningService::class.java))).buildAsync()
    private var player:MediaController?=null
    private var queryTask: Job? = null
    private var versionTask: Job? = null
    private var fallbackTask: Job? = null
    private var checking: Job? = null
    private var page=0
    private var currentToken=""
    private var lastMessage: Toast? = null
    private var local by mutableStateOf(emptyMap<String,Song>())
    private val listener = object:Player.Listener {
        override fun onEvents(player:Player, events:Player.Events) {
            syncPlayer(player,events.contains(Player.EVENT_TIMELINE_CHANGED))
        }
        override fun onPlayerError(error:PlaybackException) {
            player?.pause()
            val token = player?.currentMediaItem?.mediaId ?: return
            val reason = app.playbackMessage(token,error)
            if (reason == NO_FULL_TRACK || reason == TRIAL_ONLY) {
                playbackNotice = reason
                return
            }
            note(reason)
        }
    }
    init {
        future.addListener({ runCatching {
            val controller=future.get()
            player=controller
            controller.addListener(listener)
            setMode(controller)
            syncPlayer(controller,true)
        }.onFailure { note("播放器连接失败，请重新打开音栖") } },ContextCompat.getMainExecutor(app))
        viewModelScope.launch {
            while(isActive){
                val p=player
                if(p?.isPlaying==true) position=p.currentPosition.coerceAtLeast(0)
                delay(if(playing) 250 else 700)
            }
        }
        launchAction {
            val saved=io { runCatching { gson.fromJson(prefs.getString("recent","[]"),Array<Song>::class.java).toList() }.getOrDefault(emptyList()) }
            if(recent.isEmpty()) recent=saved
            refresh()
        }
        viewModelScope.launch {
            var complete = emptySet<String>()
            app.transfers.state.collectLatest { rows ->
                downloads=rows
                val now=rows.filter { it.status=="已完成" }.map { it.id }.toSet()
                if(now!=complete) refresh()
                complete=now
            }
        }
    }
    fun note(text:String) {
        lastMessage?.cancel()
        lastMessage=Toast.makeText(app,text,Toast.LENGTH_SHORT).also { it.show() }
    }
    private suspend fun <T> io(block:()->T):T = withContext(Dispatchers.IO) { block() }
    private fun launchAction(block:suspend ()->Unit):Job = viewModelScope.launch {
        try { block() } catch (e:CancellationException){ throw e } catch(e:Exception){ note(e.safeText()) }
    }
    private suspend fun refresh() = edits.withLock { applyShelf(io { lib.shelf() }) }
    private fun applyShelf(next:Shelf) {
        shelf=next
        local=(next.songs+next.playlists.values.flatten()+next.likes).filter { it.offline }.associateBy{it.id}
        val byUri=next.songs.associateBy { it.uri }
        recent=recent.map { old -> local[old.id] ?: byUri[old.uri]?.copy(id=old.id) ?:
            if(old.offline) old.copy(available=false,uri="") else old }
        current?.let { live -> if(live.offline) byUri[live.uri]?.let { current=it.copy(id=live.id) } }
    }
    private fun edit(done:String="",block:()->Unit) {
        launchAction { edits.withLock { applyShelf(io { block(); lib.shelf() }) }; if(done.isNotEmpty()) note(done) }
    }
    private fun canRead(raw:String):Boolean = runCatching {
        if(raw.isEmpty()) return false
        val tree=Uri.parse(raw)
        val uri=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
        app.contentResolver.query(uri,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)?.use { it.moveToFirst() }==true
    }.getOrDefault(false)
    fun resume(){
        checking?.cancel()
        checking=launchAction {
            val label=io { src.accountLabel() }
            if (label != accountName) cloud.clear()
            accountName=label
            val checked=root
            val ok=io { canRead(checked) }
            if(root==checked && !scanning) authorized=ok
        }
    }
    override fun chooseFolder() { if(!scanning) request?.invoke("folder") }
    fun changeRoot(uri:String){
        if(scanning)return
        checking?.cancel()
        scanning=true
        launchAction {
            try {
                edits.withLock {
                    val next=io { lib.scan(uri) }
                    root=uri
                    prefs.edit().putString("root",root).apply()
                    authorized=true
                    applyShelf(next)
                }
                note("找到 ${shelf.songs.size} 首音乐")
            } finally { scanning=false; resume() }
        }
    }
    override fun scan(){ if(root.isBlank() || !authorized) chooseFolder() else changeRoot(root) }
    private fun syncPlayer(p: Player, timeline:Boolean=false) {
        playing=p.isPlaying
        position=p.currentPosition.coerceAtLeast(0)
        val token=p.currentMediaItem?.mediaId.orEmpty()
        val failure = p.playerError?.let { app.playbackMessage(token, it) }
        // Only the error event opens the dialog. Later player updates cannot reopen it.
        if (failure != playbackNotice) playbackNotice = null
        playbackError = failure?.takeUnless { it == NO_FULL_TRACK || it == TRIAL_ONLY }
        if(timeline) queue=(0 until p.mediaItemCount).mapNotNull { app.tracks[p.getMediaItemAt(it).mediaId] }
        if(token!=currentToken) {
            if(original != null && original?.id == current?.id) pick(null)
            currentToken=token
            current=app.tracks[token]
            current?.let { s ->
                if(!s.offline && s.source=="netease") launchAction {
                    val enriched=io { runCatching { src.enrich(s) }.getOrDefault(s) }
                    if(currentToken==token) current=enriched.copy(quality=app.tracks[token]?.quality.orEmpty())
                }
            }
        }
        current?.takeUnless { it.offline }?.let { active ->
            val actual = app.tracks[token]?.quality.orEmpty()
            if (actual != active.quality) current = active.copy(quality = actual)
        }
        val song=current
        if(p.isPlaying && song!=null && recent.firstOrNull()?.id!=song.id){
            recent=(listOf(song)+recent.filterNot { it.id==song.id }).take(40)
            val items=recent.map { it.copy(lyrics="",quality=if(it.offline) it.quality else "") }
            viewModelScope.launch(Dispatchers.IO) { prefs.edit().putString("recent",gson.toJson(items)).apply() }
        }
        duration=p.duration.takeIf{it>0} ?: song?.duration ?: 0
    }
    override fun play(song:Song,list:List<Song>){
        val p=player ?: return note("播放器正在连接，请稍后重试")
        val actual=local[song.id] ?: song
        if(!actual.available || (actual.source=="local" && !actual.offline)) return note("找不到文件，请刷新本地音乐")
        if(actual.offline && !authorized) return chooseFolder()
        val items=list.map { local[it.id] ?: it }.filter { it.available && (it.offline || it.source=="netease") }.toMutableList()
        var start=items.indexOfFirst { it.id==song.id }
        if(start<0) { items.add(0,actual); start=0 }
        loadQueue(p,items,start,0L)
        p.prepare(); p.play()
    }
    override fun chooseDownloadQuality(quality: AudioQuality) {
        prefs.edit().putString("downloadQuality", quality.name).apply()
        downloadQuality = quality
    }
    override fun choosePlaybackQuality(quality: AudioQuality) {
        if (quality == playbackQuality) return
        prefs.edit().putString("playbackQuality", quality.name).apply()
        playbackQuality = quality
        val p = player ?: return
        if (current?.offline != false || p.currentMediaItemIndex !in queue.indices) return
        // Fresh media IDs invalidate any prefetched bytes. setMediaItems keeps playWhenReady.
        val prepared = p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING
        loadQueue(p, queue, p.currentMediaItemIndex, p.currentPosition.coerceAtLeast(0))
        if (prepared) p.prepare()
    }
    private fun loadQueue(p: Player, items: List<Song>, start: Int, offset: Long) {
        val media=items.map { app.item(it) }
        p.setMediaItems(media,start,offset)
        val keep=media.mapTo(HashSet()){it.mediaId}
        if(app.tracks.size>keep.size*2+100) app.tracks.keys.removeAll { it !in keep }
    }
    override fun pauseResume(){ player?.let {
        if(it.isPlaying) it.pause() else {
            if(it.playbackState==Player.STATE_ENDED) it.seekTo(0L)
            if(it.playbackState==Player.STATE_IDLE) it.prepare()
            it.play()
        }
    } }
    override fun seek(ms:Long){ player?.seekTo(ms.coerceIn(0L,duration)) }
    override fun next(){ player?.apply { if(hasNextMediaItem()) seekToNextMediaItem() else seekTo(0,0L); prepare();play() } }
    override fun previous(){ player?.apply { if(hasPreviousMediaItem()) seekToPreviousMediaItem() else seekTo(0L); prepare();play() } }
    override fun changeMode(){
        mode=when(mode){ "列表循环"->"随机播放"; "随机播放"->"单曲循环"; else->"列表循环" }
        prefs.edit().putString("mode",mode).apply()
        player?.let { setMode(it) }
    }
    private fun setMode(p:Player){ p.repeatMode=if(mode=="单曲循环") Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_ALL; p.shuffleModeEnabled=mode=="随机播放" }
    override fun like(song:Song){
        launchAction {
            edits.withLock {
                val add=shelf.likes.none { it.id==song.id }
                applyShelf(io { lib.like(song,add); lib.shelf() })
                if(add && autoSave && !song.offline && authorized) download(song)
            }
        }
    }
    override fun createPlaylist(name:String, songs:List<Song>)=edit("已保存到本地歌单") { lib.createPlaylist(name, songs) }
    override fun renamePlaylist(name:String,newName:String)=edit { lib.renamePlaylist(name,newName) }
    override fun reorderPlaylist(name:String,ids:List<String>)=edit { lib.reorderPlaylist(name,ids) }
    override fun unlinkPlaylist(name:String) {
        val info=shelf.playlistInfo[name] ?: return
        cloud.stop(info.id)
        edit("已解除关联，本机和网易云歌单均已保留") { lib.updatePlaylist(lib.playlistInfo(info.id) ?: error("歌单不存在"),null,null) }
    }
    override fun deletePlaylist(name:String) {
        shelf.playlistInfo[name]?.let { cloud.stop(it.id) }
        edit { lib.deletePlaylist(name) }
    }
    override fun add(name:String,song:Song) {
        launchAction {
            val added=edits.withLock { io { lib.add(name,song) }.also { applyShelf(io { lib.shelf() }) } }
            note(if(added) "已添加到歌单" else "已在歌单中")
        }
    }
    override fun remove(name:String,song:Song)=edit { lib.remove(name,song) }
    private fun online(block:suspend ()->Unit) {
        queryTask?.cancel()
        searching=true; searchError=""
        queryTask=viewModelScope.launch {
            try { block() } catch(e:CancellationException){ throw e } catch(e:Exception){ searchError=e.safeText() }
            finally { if(isActive) searching=false }
        }
    }
    private var lastQuery = "" to ""
    override fun biliSessionChanged() {
        imports.accountChanged()
        src.clearBiliCache()
        if (lastQuery.second == "B站") search("", "B站")
        if (original != null) pick(null)
    }
    override fun search(query:String,type:String,more:Boolean){
        val key = query.trim() to type
        if (more && (key != lastQuery || searching || !canSearchMore)) return
        if(!more){ hits=emptyList(); results=emptyList(); page=0;canSearchMore=false;lastQuery=key }
        if(query.isBlank()){ queryTask?.cancel(); searching=false; searchError=""; return }
        val target=if(more) page+1 else 0
        online {
            val bili = if (type == "B站") io { src.biliPage(key.first, target) } else null
            val found = bili?.rows ?: io { src.search(key.first,type,target) }
            val updated=(hits+found).distinctBy { it.id }
            canSearchMore = updated.size > hits.size && bili?.hasMore != false
            page=target
            hits=updated.map { hit -> hit.copy(song=local[hit.song?.id] ?: hit.song) }
        }
    }
    override fun details(hit:Hit){
        results=emptyList()
        online {
            if (hit.type != "歌手") {
                results=io { src.details(hit) }.map { local[it.id] ?: it }
                return@online
            }
            val seen = hashSetOf<String>()
            var offset = 0
            while (true) {
                val batch = io { src.artistPage(hit.id,offset) }
                val fresh = batch.rows.filter { seen.add(it.id) }
                check(fresh.isNotEmpty() || batch.nextOffset == null) { "曲库分页重复，请重试" }
                results = results + fresh.map { local[it.id] ?: it }
                offset = batch.nextOffset ?: break
            }
        }
    }
    override fun closeDetails() {
        queryTask?.cancel(); searching=false; searchError=""; results=emptyList()
    }
    override fun download(song:Song) {
        if(song.offline || local.containsKey(song.id))return note("已在本地音乐中")
        if(!authorized) return chooseFolder()
        if(song.source!="netease")return note("请确认原文件的位置")
        launchAction { io { app.transfers.enqueue(listOf(song)) } }
    }
    override var importReview by mutableStateOf<ImportReview?>(null); private set
    private suspend fun confirmLength(song: Song, name: String, duration: Long) = withContext(Dispatchers.Main.immediate) {
        check(importReview == null) { "请先核对上一首歌曲" }
        val choice = CompletableDeferred<Boolean>()
        importReview = ImportReview(song, name, duration) { choice.complete(it) }
        try { choice.await() } finally { importReview = null }
    }
    override val imports = AudioImports(app, viewModelScope, { player?.pause() }, ::publishAudio)
    private data class Selection(val song: Song, val video: Hit?, val preview: Boolean)
    private var attaching: Selection? = null
    override fun attachAudio(song: Song, video: Hit?, preview: Boolean) {
        if (!authorized && !preview) return chooseFolder()
        if (local.containsKey(song.id)) return note("已在本地音乐中")
        if (imports.busy || attaching != null) return note("请先完成上一次导入")
        attaching = Selection(song, video, preview)
        request?.invoke("audio")
    }
    fun finishAttach(uri: Uri?) {
        val selection = attaching ?: return
        attaching = null
        if (uri != null) imports.pick(selection.song, selection.video, uri, selection.preview)
    }
    private suspend fun publishAudio(song: Song, video: Hit?, audio: PickedAudio): Boolean {
        val destination = root
        check(!local.containsKey(song.id)) { "这首歌已在本地音乐中，未更改关联" }
        check(authorized) { "请选择音乐文件夹" }
        if (song.duration > 0 && kotlin.math.abs(song.duration - audio.duration) > 3000 &&
            !confirmLength(song, audio.name, audio.duration)) return false
        val data = io { runCatching { src.enrich(song) }.getOrDefault(song) }
        val cover = io { app.loadCover(data) }
        edits.withLock {
            check(authorized && destination == root) { "音乐文件夹已更改，请重试" }
            io { lib.save(destination, data.copy(duration = audio.duration), audio.file, audio.file.extension, cover, requireNew = true) }
            applyShelf(io { lib.shelf() })
        }
        val saved = checkNotNull(local[song.id]) { "音乐已保存，请刷新本地音乐" }
        if (video != null) linkSong(video, saved)
        val p = player
        // A late import must not interrupt a different track.
        if (p != null && current?.id == song.id && p.playerError != null && p.currentMediaItemIndex in queue.indices) {
            loadQueue(p, queue.map { if (it.id == song.id) saved else it }, p.currentMediaItemIndex, 0L)
            p.prepare()
        }
        note("已另存到本地音乐")
        return true
    }
    override fun fillMissing() = fill(shelf.likes)
    override fun fillPlaylist(name:String) = fill(shelf.playlists[name].orEmpty())
    private fun fill(rows:List<Song>){
        if(!authorized)return chooseFolder()
        val missing=rows.filter { !it.offline && it.source=="netease" && !local.containsKey(it.id) && (it.available || it.title!="资料暂缺") }
        if(missing.isEmpty())return note("没有可补下载的歌曲，请检查本地文件")
        launchAction { io { missing.chunked(50).forEach { app.transfers.enqueue(it) } };note("已加入下载队列") }
    }
    override fun importUrl(url:String,title:String,artist:String){
        if(!authorized)return chooseFolder()
        launchAction { io { app.transfers.importUrl(url.trim(),title.trim(),artist.trim()) } }
    }
    override fun transfer(task:Transfer,action:String){
        launchAction { io { app.transfers.action(task,action) } }
    }
    override fun fallback(song:Song){
        fallbackTask?.cancel()
        candidates=emptyList(); original=song
        fallbackTask=launchAction {
            try {
                val found=io { runCatching { src.candidates(song) }.getOrDefault(emptyList()) }
                candidates=found.take(3) + Hit("search","去 B 站搜索",listOf(song.artist,song.title).joinToString(" "),type="B站")
            } catch (e:CancellationException){ throw e } catch(e:Exception) { original=null; throw e }
        }
    }
    override fun pick(hit:Hit?){
        fallbackTask?.cancel(); original=null; candidates=emptyList()
        if(hit!=null && hit.id.matches(Regex("BV[A-Za-z0-9]{10}")))request?.invoke("https://www.bilibili.com/video/${hit.id}")
    }
    override fun showVersions(song:Song?){
        versionTask?.cancel();versions=emptyList()
        if(song!=null) versionTask=launchAction {
            versions=io { lib.versions(song) }
            if(versions.isEmpty()) note("本地还没有匹配的版本")
        }
    }
    override fun prefer(song:Song){ versions=emptyList();edit("已设为首选版本"){lib.prefer(song)} }
    override var cleaning by mutableStateOf(false); private set
    override var cleaned by mutableStateOf<CleanupResult?>(null); private set
    override fun dismissCleanup() { cleaned = null }
    override suspend fun detectVersions(): List<VersionGroup> = edits.withLock {
        check(authorized && !scanning) { "请先完成音乐文件夹授权和扫描" }
        val folder = root
        io { lib.scan(folder) }.also(::applyShelf)
        io { lib.versionGroups(folder) }
    }
    override fun cleanVersions(choices: List<CleanupChoice>) {
        if (cleaning || choices.isEmpty()) return
        val folder = root
        cleaning = true
        launchAction {
            try {
                edits.withLock {
                    check(authorized && !scanning && folder == root) { "请重新检查音乐文件夹" }
                    val protected = setOfNotNull(current?.uri)
                    val result = io { lib.cleanVersions(folder,choices,protected) }
                    fun replacement(s:Song) = result.replaced[s.uri]?.copy(id=s.id,source=s.source,sourceId=s.sourceId) ?: s
                    recent = recent.map(::replacement).distinctBy { it.uri.ifEmpty { it.id } }
                    player?.let { p ->
                        for (index in 0 until p.mediaItemCount) {
                            val track = app.tracks[p.getMediaItemAt(index).mediaId] ?: continue
                            if (track.uri in result.replaced) p.replaceMediaItem(index,app.item(replacement(track)))
                        }
                    }
                    val history = recent.map { it.copy(lyrics="") }
                    io {
                        prefs.edit().putString("recent",gson.toJson(history)).apply()
                        app.transfers.forgetRemoved(result.replaced.keys)
                    }
                    applyShelf(io { lib.shelf() })
                    cleaned = result
                }
            } finally { cleaning = false }
        }
    }
    override suspend fun loginCookie(value:String) {
        val verified=io { src.loginCookie(value) }
        checking?.cancel()
        cloud.clear()
        accountName=verified
        note("网易云音乐登录成功")
    }
    override fun login(){ cloud.clear(); request?.invoke("login") }
    override fun logout(){ launchAction { io { src.logout() };checking?.cancel();cloud.clear();accountName=null; results=emptyList();note("已退出网易云音乐") } }
    override fun enableAutoSave(enabled:Boolean){ autoSave=enabled;prefs.edit().putBoolean("autoSave",enabled).apply();if(enabled&&!authorized)chooseFolder() }
    override fun exportLibrary(){request?.invoke("export")}
    override fun importLibrary(){if(!authorized)chooseFolder() else request?.invoke("import")}
    fun export(uri:Uri){launchAction { io { lib.exportTo(uri.toString()) };note("已导出清单，不包含音频文件") } }
    fun restore(uri: Uri)=edit("已导入收藏与歌单"){ lib.importFrom(uri.toString()) }
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    override fun clearCache(){
        launchAction {
            io {
                src.clearBiliCache()
                qqCatalogue.clear()
                for(key in app.audio.keys) app.audio.removeResource(key)
                coil.Coil.imageLoader(app).diskCache?.clear()
            }
            coil.Coil.imageLoader(app).memoryCache?.clear(); note("已清理播放、图片和搜索缓存")
        }
    }
    override fun onCleared(){ imports.release(); player?.removeListener(listener); MediaController.releaseFuture(future);super.onCleared() }
}

internal fun Throwable.safeText():String = when(this){
    is SecurityException -> "无法访问文件夹，请重新授权"
    is java.net.SocketTimeoutException -> "网络超时，请稍后重试"
    is java.net.UnknownHostException -> "当前无法联网，请检查网络"
    else -> message?.takeIf { it.any { c -> c in '\u4e00'..'\u9fff' } && !it.contains("://") && it.length<=100 } ?: "操作未完成，请检查网络或文件后重试"
}
